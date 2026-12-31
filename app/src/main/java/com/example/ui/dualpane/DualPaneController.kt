package com.example.ui.dualpane

import android.net.Uri
import com.example.data.BreadcrumbItem
import com.example.data.FileItem
import com.example.data.FileListSorter
import com.example.data.SavedFolderRoot
import com.example.data.TransferMode
import com.example.data.UserPreferences
import com.example.data.analysis.DirectoryComparator
import com.example.data.analysis.SafeSyncPlan
import com.example.data.analysis.SyncActionType
import com.example.data.storage.OtgVolumeEngine
import com.example.data.storage.StorageAccessCoordinator
import com.example.data.storage.StorageCapabilities
import com.example.data.transfer.ConflictPolicy
import com.example.data.transfer.TransferEngine
import com.example.data.transfer.TransferRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/**
 * Self-contained controller managing independent Left & Right panes for Dual-Pane mode,
 * cross-pane transfers via [TransferEngine], Directory Comparison, and previewed Safe Sync.
 */
class DualPaneController(
    private val volumeEngine: OtgVolumeEngine,
    private val storageCoordinator: StorageAccessCoordinator,
    private val transferEngine: TransferEngine,
    private val preferences: StateFlow<UserPreferences>,
    private val scope: CoroutineScope,
    private val onPersistSafRoot: (Uri, Boolean) -> Unit,
    private val onNotice: (String) -> Unit
) {
    private data class RawPaneState(
        val side: PaneSide,
        val activeRoot: SavedFolderRoot? = null,
        val breadcrumbs: List<BreadcrumbItem> = emptyList(),
        val rawEntries: List<FileItem> = emptyList(),
        val selectedUris: Set<String> = emptySet(),
        val capabilities: StorageCapabilities? = null,
        val isLoading: Boolean = false,
        val errorMessage: String? = null
    )

    private val _activeSide = MutableStateFlow(PaneSide.LEFT)
    private val _leftRaw = MutableStateFlow(RawPaneState(PaneSide.LEFT))
    private val _rightRaw = MutableStateFlow(RawPaneState(PaneSide.RIGHT))

    private val _compareState = MutableStateFlow<DirectoryCompareUiState?>(null)
    val compareState: StateFlow<DirectoryCompareUiState?> = _compareState.asStateFlow()

    private var leftLoadJob: Job? = null
    private var rightLoadJob: Job? = null

    val state: StateFlow<DualPaneUiState> = combine(
        _activeSide,
        _leftRaw,
        _rightRaw,
        preferences
    ) { activeSide, left, right, prefs ->
        DualPaneUiState(
            activeSide = activeSide,
            left = left.toUiSlot(prefs),
            right = right.toUiSlot(prefs)
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = DualPaneUiState()
        )

    private fun RawPaneState.toUiSlot(prefs: UserPreferences): DualPaneSlotUiState {
        val visible = if (prefs.showHiddenFiles) rawEntries else rawEntries.filterNot { it.isHidden }
        val sorted = FileListSorter.sort(visible, prefs.sortField, prefs.sortDirection, prefs.foldersFirst)
        return DualPaneSlotUiState(
            side = side,
            activeRoot = activeRoot,
            breadcrumbs = breadcrumbs,
            items = sorted,
            selectedUris = selectedUris,
            capabilities = capabilities,
            isLoading = isLoading,
            errorMessage = errorMessage
        )
    }

    fun seedIfEmpty(defaultLeft: SavedFolderRoot?, defaultRight: SavedFolderRoot?) {
        if (_leftRaw.value.activeRoot == null && defaultLeft != null) {
            openRoot(PaneSide.LEFT, defaultLeft)
        }
        if (_rightRaw.value.activeRoot == null && defaultRight != null) {
            openRoot(PaneSide.RIGHT, defaultRight)
        }
    }

    fun setActiveSide(side: PaneSide) {
        _activeSide.value = side
    }

    fun openRoot(side: PaneSide, root: SavedFolderRoot) {
        val initialCrumb = BreadcrumbItem(root.displayName, root.treeUri)
        updateRaw(side) {
            it.copy(
                activeRoot = root,
                breadcrumbs = listOf(initialCrumb),
                selectedUris = emptySet(),
                errorMessage = null
            )
        }
        loadPaneDirectory(side, root.treeUri)
    }

    fun onSafTreePicked(side: PaneSide, treeUri: Uri) {
        scope.launch {
            volumeEngine.takePersistablePermission(treeUri)
            val resolved = volumeEngine.resolveSavedRoot(treeUri)
            if (resolved != null) {
                onPersistSafRoot(treeUri, resolved.isRemovableUsb)
                openRoot(side, resolved)
                onNotice("Mounted \"${resolved.displayName}\" in ${side.label}")
            } else {
                onNotice("Unable to mount selected directory in ${side.label}.")
            }
        }
    }

    fun openSubfolder(side: PaneSide, item: FileItem) {
        if (!item.isDirectory) return
        updateRaw(side) {
            it.copy(
                breadcrumbs = it.breadcrumbs + BreadcrumbItem(item.name, item.uri),
                selectedUris = emptySet(),
                errorMessage = null
            )
        }
        loadPaneDirectory(side, item.uri)
    }

    fun navigateBreadcrumb(side: PaneSide, index: Int) {
        val current = rawFor(side)
        if (index !in current.breadcrumbs.indices) return
        val trimmed = current.breadcrumbs.take(index + 1)
        updateRaw(side) { it.copy(breadcrumbs = trimmed, selectedUris = emptySet()) }
        loadPaneDirectory(side, trimmed.last().uri)
    }

    fun navigateUp(side: PaneSide): Boolean {
        val crumbs = rawFor(side).breadcrumbs
        if (crumbs.size <= 1) return false
        navigateBreadcrumb(side, crumbs.lastIndex - 1)
        return true
    }

    fun handleBack(): Boolean {
        val side = _activeSide.value
        val current = rawFor(side)
        if (current.selectedUris.isNotEmpty()) {
            clearSelection(side)
            return true
        }
        return navigateUp(side)
    }

    fun refreshPane(side: PaneSide) {
        val uri = rawFor(side).breadcrumbs.lastOrNull()?.uri ?: return
        loadPaneDirectory(side, uri)
    }

    fun refreshBothIfMounted() {
        refreshPane(PaneSide.LEFT)
        refreshPane(PaneSide.RIGHT)
    }

    fun swapPanes() {
        val prevLeft = _leftRaw.value
        val prevRight = _rightRaw.value
        _leftRaw.value = prevRight.copy(side = PaneSide.LEFT)
        _rightRaw.value = prevLeft.copy(side = PaneSide.RIGHT)
        _activeSide.value = _activeSide.value.opposite()
        onNotice("Swapped Left and Right panes")
    }

    fun toggleSelection(side: PaneSide, item: FileItem) {
        updateRaw(side) { raw ->
            val next = if (item.uriString in raw.selectedUris) {
                raw.selectedUris - item.uriString
            } else {
                raw.selectedUris + item.uriString
            }
            raw.copy(selectedUris = next)
        }
    }

    fun selectAll(side: PaneSide) {
        val visibleUris = state.value.slot(side).items.map { it.uriString }.toSet()
        updateRaw(side) { it.copy(selectedUris = visibleUris) }
    }

    fun clearSelection(side: PaneSide) {
        updateRaw(side) { it.copy(selectedUris = emptySet()) }
    }

    fun createFolder(side: PaneSide, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val slot = state.value.slot(side)
        val dirUri = slot.breadcrumbs.lastOrNull()?.uri ?: slot.activeRoot?.treeUri
        if (dirUri == null) {
            onNotice("Mount a folder in ${side.label} first.")
            return
        }
        if (!slot.canWrite) {
            onNotice("${side.label} is read-only — cannot create folder.")
            return
        }
        scope.launch {
            volumeEngine.createDirectory(dirUri, trimmed).fold(
                onSuccess = { created ->
                    onNotice("Created folder \"$created\" in ${side.label}")
                    refreshBothIfMounted()
                },
                onFailure = { err ->
                    onNotice(storageCoordinator.explainStorageError(err, dirUri.toString()))
                }
            )
        }
    }

    fun createTextFile(side: PaneSide, name: String, content: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val slot = state.value.slot(side)
        val dirUri = slot.breadcrumbs.lastOrNull()?.uri ?: slot.activeRoot?.treeUri
        if (dirUri == null) {
            onNotice("Mount a folder in ${side.label} first.")
            return
        }
        if (!slot.canWrite) {
            onNotice("${side.label} is read-only — cannot create file.")
            return
        }
        scope.launch {
            volumeEngine.createFile(dirUri, trimmed, content).fold(
                onSuccess = { created ->
                    onNotice("Created \"$created\" in ${side.label}")
                    refreshBothIfMounted()
                },
                onFailure = { err ->
                    onNotice(storageCoordinator.explainStorageError(err, dirUri.toString()))
                }
            )
        }
    }

    fun renameItem(side: PaneSide, item: FileItem, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || trimmed == item.name) return
        val slot = state.value.slot(side)
        if (!slot.canWrite) {
            onNotice("${side.label} is read-only — cannot rename.")
            return
        }
        scope.launch {
            volumeEngine.rename(item.uri, trimmed).fold(
                onSuccess = {
                    onNotice("Renamed to \"$trimmed\"")
                    clearSelection(side)
                    refreshBothIfMounted()
                },
                onFailure = { err ->
                    onNotice(storageCoordinator.explainStorageError(err, item.uriString))
                }
            )
        }
    }

    fun deleteItems(side: PaneSide, items: List<FileItem>) {
        if (items.isEmpty()) return
        val slot = state.value.slot(side)
        if (!slot.canWrite) {
            onNotice("${side.label} is read-only — cannot delete.")
            return
        }
        scope.launch {
            volumeEngine.delete(items).fold(
                onSuccess = { count ->
                    onNotice("Deleted $count item(s) from ${side.label}")
                    clearSelection(side)
                    refreshBothIfMounted()
                },
                onFailure = { err ->
                    onNotice(storageCoordinator.explainStorageError(err))
                    refreshBothIfMounted()
                }
            )
        }
    }

    fun getSelectedItems(side: PaneSide): List<FileItem> {
        val slot = state.value.slot(side)
        return slot.items.filter { it.uriString in slot.selectedUris }
    }

    fun transferSelected(fromSide: PaneSide, mode: TransferMode) {
        val selectedItems = getSelectedItems(fromSide)
        if (selectedItems.isEmpty()) {
            onNotice("Select one or more items in ${fromSide.label} first.")
            return
        }
        transferItems(fromSide, selectedItems, mode)
    }

    fun transferItems(fromSide: PaneSide, items: List<FileItem>, mode: TransferMode) {
        if (items.isEmpty()) return
        val sourceSlot = state.value.slot(fromSide)
        val destSlot = state.value.slot(fromSide.opposite())
        val destUri = destSlot.breadcrumbs.lastOrNull()?.uri ?: destSlot.activeRoot?.treeUri

        if (destUri == null) {
            onNotice("Mount a folder in ${fromSide.opposite().label} first.")
            return
        }
        if (!destSlot.canWrite) {
            onNotice("${fromSide.opposite().label} is read-only.")
            return
        }
        if (mode == TransferMode.MOVE && !sourceSlot.canWrite) {
            onNotice("${fromSide.label} is read-only — cannot move items out.")
            return
        }

        clearSelection(fromSide)
        val prefs = preferences.value
        transferEngine.enqueue(
            TransferRequest(
                items = items,
                destinationDirUri = destUri,
                destinationLabel = destSlot.currentLabel,
                mode = mode,
                conflictPolicy = prefs.conflictPolicy,
                verifySha256 = prefs.verifyTransfersSha256
            )
        )
    }

    fun pasteInto(side: PaneSide, items: List<FileItem>, mode: TransferMode): Boolean {
        if (items.isEmpty()) return false
        val destSlot = state.value.slot(side)
        val destUri = destSlot.breadcrumbs.lastOrNull()?.uri ?: destSlot.activeRoot?.treeUri
        if (destUri == null) {
            onNotice("Mount a folder in ${side.label} first to paste.")
            return false
        }
        if (!destSlot.canWrite) {
            onNotice("${side.label} is read-only — cannot paste here.")
            return false
        }
        val prefs = preferences.value
        transferEngine.enqueue(
            TransferRequest(
                items = items,
                destinationDirUri = destUri,
                destinationLabel = destSlot.currentLabel,
                mode = mode,
                conflictPolicy = prefs.conflictPolicy,
                verifySha256 = prefs.verifyTransfersSha256
            )
        )
        return true
    }

    fun openDirectoryCompare() {
        val leftSlot = state.value.left
        val rightSlot = state.value.right
        if (leftSlot.activeRoot == null || rightSlot.activeRoot == null) {
            onNotice("Mount both Left and Right panes to compare directories.")
            return
        }
        val report = DirectoryComparator.compare(
            leftLabel = leftSlot.currentLabel,
            rightLabel = rightSlot.currentLabel,
            leftItems = leftSlot.items,
            rightItems = rightSlot.items
        )
        _compareState.value = DirectoryCompareUiState(
            report = report,
            leftCanWrite = leftSlot.canWrite,
            rightCanWrite = rightSlot.canWrite
        )
    }

    fun closeDirectoryCompare() {
        _compareState.value = null
    }

    fun executeSafeSyncPlan(plan: SafeSyncPlan) {
        if (plan.actions.isEmpty()) {
            onNotice("Directories are already in sync.")
            return
        }
        val leftSlot = state.value.left
        val rightSlot = state.value.right
        val leftDirUri = leftSlot.breadcrumbs.lastOrNull()?.uri ?: return
        val rightDirUri = rightSlot.breadcrumbs.lastOrNull()?.uri ?: return

        val leftByUri = leftSlot.items.associateBy { it.uriString }
        val rightByUri = rightSlot.items.associateBy { it.uriString }
        val verifySha = preferences.value.verifyTransfersSha256

        // Group copy & update actions cleanly by destination + conflict policy
        val copyL2R = plan.actions
            .filter { it.type == SyncActionType.COPY_LEFT_TO_RIGHT }
            .mapNotNull { it.sourceUriString?.let(leftByUri::get) }
        val updateL2R = plan.actions
            .filter { it.type == SyncActionType.UPDATE_LEFT_TO_RIGHT }
            .mapNotNull { it.sourceUriString?.let(leftByUri::get) }
        val copyR2L = plan.actions
            .filter { it.type == SyncActionType.COPY_RIGHT_TO_LEFT }
            .mapNotNull { it.sourceUriString?.let(rightByUri::get) }
        val updateR2L = plan.actions
            .filter { it.type == SyncActionType.UPDATE_RIGHT_TO_LEFT }
            .mapNotNull { it.sourceUriString?.let(rightByUri::get) }

        val skippedReasons = mutableListOf<String>()
        if ((copyL2R.isNotEmpty() || updateL2R.isNotEmpty()) && !rightSlot.canWrite) {
            skippedReasons.add("${rightSlot.currentLabel} is read-only")
        } else {
            if (copyL2R.isNotEmpty()) {
                transferEngine.enqueue(
                    TransferRequest(
                        items = copyL2R,
                        destinationDirUri = rightDirUri,
                        destinationLabel = "Sync → ${rightSlot.currentLabel}",
                        mode = TransferMode.COPY,
                        conflictPolicy = ConflictPolicy.SKIP,
                        verifySha256 = verifySha
                    )
                )
            }
            if (updateL2R.isNotEmpty()) {
                transferEngine.enqueue(
                    TransferRequest(
                        items = updateL2R,
                        destinationDirUri = rightDirUri,
                        destinationLabel = "Sync Update → ${rightSlot.currentLabel}",
                        mode = TransferMode.COPY,
                        conflictPolicy = ConflictPolicy.REPLACE,
                        verifySha256 = verifySha
                    )
                )
            }
        }
        if ((copyR2L.isNotEmpty() || updateR2L.isNotEmpty()) && !leftSlot.canWrite) {
            skippedReasons.add("${leftSlot.currentLabel} is read-only")
        } else {
            if (copyR2L.isNotEmpty()) {
                transferEngine.enqueue(
                    TransferRequest(
                        items = copyR2L,
                        destinationDirUri = leftDirUri,
                        destinationLabel = "Sync → ${leftSlot.currentLabel}",
                        mode = TransferMode.COPY,
                        conflictPolicy = ConflictPolicy.SKIP,
                        verifySha256 = verifySha
                    )
                )
            }
            if (updateR2L.isNotEmpty()) {
                transferEngine.enqueue(
                    TransferRequest(
                        items = updateR2L,
                        destinationDirUri = leftDirUri,
                        destinationLabel = "Sync Update → ${leftSlot.currentLabel}",
                        mode = TransferMode.COPY,
                        conflictPolicy = ConflictPolicy.REPLACE,
                        verifySha256 = verifySha
                    )
                )
            }
        }

        // Only execute deletions when explicitly opted-in, confirmed, and target pane is writable
        if (plan.includeDeletions && plan.deleteActions.isNotEmpty()) {
            val toDelete = plan.deleteActions.mapNotNull { act ->
                when (act.type) {
                    SyncActionType.DELETE_EXTRA_RIGHT ->
                        if (rightSlot.canWrite) act.targetUriString?.let(rightByUri::get) else null
                    SyncActionType.DELETE_EXTRA_LEFT ->
                        if (leftSlot.canWrite) act.targetUriString?.let(leftByUri::get) else null
                    else -> null
                }
            }
            if (toDelete.size < plan.deleteActions.size) {
                skippedReasons.add("skipped extra-file deletion on read-only pane")
            }
            if (toDelete.isNotEmpty()) {
                scope.launch {
                    volumeEngine.delete(toDelete).fold(
                        onSuccess = { count ->
                            onNotice("Sync deleted $count extra item(s)")
                            refreshBothIfMounted()
                        },
                        onFailure = { err ->
                            onNotice("Sync delete failed: ${storageCoordinator.explainStorageError(err)}")
                            refreshBothIfMounted()
                        }
                    )
                }
            }
        }
        if (skippedReasons.isNotEmpty()) {
            onNotice("Safe Sync partially skipped: ${skippedReasons.distinct().joinToString("; ")}.")
        }
    }

    fun cancelJobs() {
        leftLoadJob?.cancel()
        rightLoadJob?.cancel()
    }

    private fun loadPaneDirectory(side: PaneSide, dirUri: Uri) {
        val job = scope.launch {
            updateRaw(side) { it.copy(isLoading = true, errorMessage = null) }
            val caps = runCatching { volumeEngine.detectCapabilities(dirUri) }.getOrNull()
            val listing = volumeEngine.listFiles(dirUri)
            coroutineContext.ensureActive()
            listing.fold(
                onSuccess = { items ->
                    updateRaw(side) {
                        it.copy(
                            rawEntries = items,
                            capabilities = caps,
                            isLoading = false,
                            errorMessage = null
                        )
                    }
                },
                onFailure = { err ->
                    updateRaw(side) {
                        it.copy(
                            rawEntries = emptyList(),
                            capabilities = caps,
                            isLoading = false,
                            errorMessage = storageCoordinator.explainStorageError(err, dirUri.toString())
                        )
                    }
                }
            )
        }
        if (side == PaneSide.LEFT) {
            leftLoadJob?.cancel()
            leftLoadJob = job
        } else {
            rightLoadJob?.cancel()
            rightLoadJob = job
        }
    }

    private fun rawFor(side: PaneSide): RawPaneState =
        if (side == PaneSide.LEFT) _leftRaw.value else _rightRaw.value

    private fun updateRaw(side: PaneSide, block: (RawPaneState) -> RawPaneState) {
        if (side == PaneSide.LEFT) _leftRaw.update(block)
        else _rightRaw.update(block)
    }
}

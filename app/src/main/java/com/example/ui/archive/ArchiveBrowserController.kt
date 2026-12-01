package com.example.ui.archive

import android.net.Uri
import com.example.data.FileItem
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.WorkspaceTab
import com.example.data.archive.ArchiveEngine
import com.example.data.archive.ArchiveFormat
import com.example.data.archive.CompressionLevel
import com.example.data.storage.StorageAccessCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Focused coordinator owning archive inspection, selection, integrity testing,
 * archive creation, and extraction lifecycles.
 */
class ArchiveBrowserController(
    private val archiveEngine: ArchiveEngine,
    private val storageCoordinator: StorageAccessCoordinator,
    private val scope: CoroutineScope,
    private val progressSink: MutableStateFlow<TransferProgressState>,
    private val ensureCurrentDirWritable: () -> Boolean,
    private val currentDirUri: () -> Uri?,
    private val clearBrowserSelection: () -> Unit,
    private val refreshCurrentDir: () -> Unit,
    private val refreshTabIfMounted: (WorkspaceTab) -> Unit,
    private val onNotice: (String) -> Unit
) {
    private val _state = MutableStateFlow<ArchiveBrowserUiState?>(null)
    val state: StateFlow<ArchiveBrowserUiState?> = _state.asStateFlow()

    private var inspectJob: Job? = null
    private var integrityJob: Job? = null
    private var archiveOpJob: Job? = null

    fun hasActiveOperation(): Boolean = archiveOpJob?.isActive == true

    fun cancelActiveOperation(reason: String = "Cancelled by user") {
        archiveOpJob?.cancel(CancellationException(reason))
        progressSink.value = TransferProgressState(isActive = false)
    }

    fun cancelAll() {
        inspectJob?.cancel()
        integrityJob?.cancel()
        archiveOpJob?.cancel()
    }

    fun openArchiveBrowser(item: FileItem) {
        inspectJob?.cancel()
        integrityJob?.cancel()
        _state.value = ArchiveBrowserUiState(item = item, isLoading = true)
        inspectJob = scope.launch {
            val inspection = archiveEngine.inspectArchive(item)
            _state.update { current ->
                if (current?.item?.uriString == item.uriString) {
                    current.copy(isLoading = false, inspection = inspection)
                } else current
            }
        }
    }

    fun closeArchiveBrowser() {
        inspectJob?.cancel()
        integrityJob?.cancel()
        _state.value = null
    }

    fun toggleEntrySelection(entryPath: String) {
        _state.update { current ->
            if (current == null) return@update null
            val next = if (entryPath in current.selectedEntryPaths) {
                current.selectedEntryPaths - entryPath
            } else {
                current.selectedEntryPaths + entryPath
            }
            current.copy(selectedEntryPaths = next)
        }
    }

    fun selectAllEntries() {
        _state.update { current ->
            val allPaths = current?.inspection?.entries?.map { it.path }?.toSet() ?: return@update current
            current.copy(selectedEntryPaths = allPaths)
        }
    }

    fun clearEntrySelection() {
        _state.update { it?.copy(selectedEntryPaths = emptySet()) }
    }

    fun testOpenArchiveIntegrity() {
        val current = _state.value ?: return
        val format = current.inspection?.format ?: return
        if (current.isTestingIntegrity) return
        _state.update { it?.copy(isTestingIntegrity = true, integrityReport = null) }
        integrityJob?.cancel()
        integrityJob = scope.launch {
            val report = archiveEngine.testIntegrity(current.item, format)
            _state.update { latest ->
                if (latest?.item?.uriString == current.item.uriString) {
                    latest.copy(isTestingIntegrity = false, integrityReport = report)
                } else latest
            }
        }
    }

    fun extractFromArchiveBrowser(
        extractIntoSubfolder: Boolean,
        selectedOnly: Boolean,
        password: CharArray? = null
    ) {
        val current = _state.value
        val format = current?.inspection?.format
        val destUri = if (current != null && format != null && ensureCurrentDirWritable()) currentDirUri() else null
        if (current == null || format == null || destUri == null) {
            password?.fill('\u0000')
            return
        }
        val selection = if (selectedOnly && current.selectedEntryPaths.isNotEmpty()) current.selectedEntryPaths else null
        closeArchiveBrowser()
        executeArchiveExtract(current.item, format, destUri, extractIntoSubfolder, selection, password)
    }

    fun createArchive(
        items: List<FileItem>,
        archiveName: String,
        format: ArchiveFormat = ArchiveFormat.ZIP,
        compressionLevel: CompressionLevel = CompressionLevel.NORMAL
    ) {
        if (!ensureCurrentDirWritable()) return
        val destUri = currentDirUri() ?: return
        if (items.isEmpty()) return
        archiveOpJob?.cancel()
        clearBrowserSelection()
        var currentJob: Job? = null
        currentJob = scope.launch {
            try {
                progressSink.value = TransferProgressState(
                    isActive = true,
                    mode = TransferMode.ZIP_COMPRESS,
                    currentFileName = archiveName,
                    totalFiles = items.size
                )
                archiveEngine.createArchive(
                    items = items,
                    destinationDirUri = destUri,
                    archiveRawName = archiveName,
                    format = format,
                    compressionLevel = compressionLevel,
                    onProgress = { progressSink.value = it }
                ).fold(
                    onSuccess = { createdName ->
                        onNotice("Created ${format.primaryExtension.uppercase().removePrefix(".")} archive \"$createdName\"")
                        refreshCurrentDir()
                    },
                    onFailure = { err ->
                        onNotice(
                            if (err is CancellationException) "Archive creation cancelled"
                            else "Archive creation failed: ${storageCoordinator.explainStorageError(err)}"
                        )
                        refreshCurrentDir()
                    }
                )
            } finally {
                if (archiveOpJob === currentJob) {
                    progressSink.value = TransferProgressState(isActive = false)
                }
            }
        }
        archiveOpJob = currentJob
    }

    fun extractZipToCurrentFolder(zipItem: FileItem) {
        if (!ensureCurrentDirWritable()) return
        val destUri = currentDirUri() ?: return
        executeZipExtract(zipItem, destUri)
    }

    fun executeZipExtract(zipItem: FileItem, destUri: Uri) {
        val detectedFormat = ArchiveFormat.fromFileName(zipItem.name) ?: ArchiveFormat.ZIP
        executeArchiveExtract(zipItem, detectedFormat, destUri, extractIntoSubfolder = true, selectedPaths = null)
    }

    private fun executeArchiveExtract(
        archiveItem: FileItem,
        format: ArchiveFormat,
        destUri: Uri,
        extractIntoSubfolder: Boolean,
        selectedPaths: Set<String>?,
        password: CharArray? = null
    ) {
        archiveOpJob?.cancel()
        clearBrowserSelection()
        var currentJob: Job? = null
        currentJob = scope.launch {
            try {
                progressSink.value = TransferProgressState(
                    isActive = true,
                    mode = TransferMode.ZIP_EXTRACT,
                    currentFileName = archiveItem.name,
                    totalFiles = selectedPaths?.size ?: 1
                )
                archiveEngine.extractArchive(
                    item = archiveItem,
                    format = format,
                    destinationDirUri = destUri,
                    extractIntoSubfolder = extractIntoSubfolder,
                    selectedPaths = selectedPaths,
                    password = password,
                    onProgress = { progressSink.value = it }
                ).fold(
                    onSuccess = { res ->
                        val skippedNote = if (res.skippedUnsafeEntries > 0) " (${res.skippedUnsafeEntries} unsafe skipped)" else ""
                        onNotice("Extracted ${res.extractedFiles} file(s) to \"${res.targetFolderName}\"$skippedNote")
                        refreshTabIfMounted(WorkspaceTab.OTG_DRIVE)
                        refreshTabIfMounted(WorkspaceTab.LOCAL_STORAGE)
                    },
                    onFailure = { err ->
                        onNotice(
                            if (err is CancellationException) "Extraction cancelled"
                            else "Extraction failed: ${storageCoordinator.explainStorageError(err)}"
                        )
                        refreshCurrentDir()
                    }
                )
            } finally {
                password?.fill('\u0000')
                if (archiveOpJob === currentJob) {
                    progressSink.value = TransferProgressState(isActive = false)
                }
            }
        }
        archiveOpJob = currentJob
    }
}

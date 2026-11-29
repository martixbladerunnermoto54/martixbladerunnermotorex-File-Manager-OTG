package com.example.ui.utilities

import android.net.Uri
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.TextDocumentIO
import com.example.data.TextEncoding
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.analysis.DuplicateDetector
import com.example.data.archive.ArchiveEngine
import com.example.data.search.FileSearchEngine
import com.example.data.search.SearchQuerySpec
import com.example.data.storage.FileSplitJoinCore
import com.example.data.storage.FileSplitJoinEngine
import com.example.data.storage.OtgVolumeEngine
import com.example.data.storage.StorageAccessCoordinator
import com.example.ui.ImageViewerState
import com.example.ui.InspectorUiState
import com.example.ui.TextViewerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Focused coordinator managing File Inspector, Built-in Image/Text Viewers + Atomic Editor,
 * Recursive Search, Duplicate File Detector, and FAT32 Split/Join operations.
 */
class FileUtilitiesController(
    private val volumeEngine: OtgVolumeEngine,
    private val archiveEngine: ArchiveEngine,
    private val storageCoordinator: StorageAccessCoordinator,
    private val fileSearchEngine: FileSearchEngine,
    private val duplicateDetector: DuplicateDetector,
    private val splitJoinEngine: FileSplitJoinEngine,
    private val textDocumentIO: TextDocumentIO,
    private val scope: CoroutineScope,
    private val progressSink: MutableStateFlow<TransferProgressState>,
    private val ensureCurrentDirWritable: () -> Boolean,
    private val currentDirUri: () -> Uri?,
    private val currentBrowserItems: () -> List<FileItem>,
    private val resolveScanRoot: () -> Pair<Uri, String>?,
    private val refreshCurrentDir: () -> Unit,
    private val onNotice: (String) -> Unit
) {
    private val _inspectorState = MutableStateFlow<InspectorUiState?>(null)
    val inspectorState: StateFlow<InspectorUiState?> = _inspectorState.asStateFlow()

    private val _textViewerState = MutableStateFlow<TextViewerState?>(null)
    val textViewerState: StateFlow<TextViewerState?> = _textViewerState.asStateFlow()

    private val _imageViewerState = MutableStateFlow<ImageViewerState?>(null)
    val imageViewerState: StateFlow<ImageViewerState?> = _imageViewerState.asStateFlow()

    private val _recursiveSearchState = MutableStateFlow<RecursiveSearchUiState?>(null)
    val recursiveSearchState: StateFlow<RecursiveSearchUiState?> = _recursiveSearchState.asStateFlow()

    private val _duplicateFinderState = MutableStateFlow<DuplicateFinderUiState?>(null)
    val duplicateFinderState: StateFlow<DuplicateFinderUiState?> = _duplicateFinderState.asStateFlow()

    private var recursiveSearchJob: Job? = null
    private var duplicateScanJob: Job? = null
    private var splitJoinJob: Job? = null
    private var imageLoadJob: Job? = null
    private var textLoadJob: Job? = null

    fun hasActiveOperation(): Boolean = splitJoinJob?.isActive == true

    fun cancelActiveOperation(reason: String = "Cancelled by user") {
        splitJoinJob?.cancel(CancellationException(reason))
        progressSink.value = TransferProgressState(isActive = false)
    }

    fun cancelAll() {
        recursiveSearchJob?.cancel()
        duplicateScanJob?.cancel()
        splitJoinJob?.cancel()
        imageLoadJob?.cancel()
        textLoadJob?.cancel()
    }

    // Inspector: Magic-Byte Classification + Folder Size Analyzer + MD5/SHA-1/SHA-256 Checksums
    fun openInspector(item: FileItem) {
        _inspectorState.value = InspectorUiState(item = item)
        if (!item.isDirectory) {
            scope.launch {
                val classification = archiveEngine.classifyFile(item)
                _inspectorState.update { current ->
                    if (current?.item?.uriString == item.uriString) {
                        current.copy(classification = classification)
                    } else current
                }
            }
        }
    }

    fun closeInspector() {
        _inspectorState.value = null
    }

    fun computeInspectorHashes() {
        val state = _inspectorState.value ?: return
        if (state.item.isDirectory || state.isCalculatingHashes) return
        _inspectorState.update { it?.copy(isCalculatingHashes = true, error = null) }
        scope.launch {
            volumeEngine.computeChecksums(state.item.uri).fold(
                onSuccess = { hashes ->
                    _inspectorState.update { it?.copy(isCalculatingHashes = false, hashes = hashes) }
                },
                onFailure = { err ->
                    _inspectorState.update {
                        it?.copy(isCalculatingHashes = false, error = storageCoordinator.explainStorageError(err))
                    }
                }
            )
        }
    }

    fun calculateInspectorFolderSize() {
        val state = _inspectorState.value ?: return
        if (!state.item.isDirectory || state.isCalculatingFolderSize) return
        _inspectorState.update { it?.copy(isCalculatingFolderSize = true, error = null) }
        scope.launch {
            volumeEngine.calculateFolderSize(state.item.uri).fold(
                onSuccess = { stats ->
                    _inspectorState.update { it?.copy(isCalculatingFolderSize = false, folderSizeStats = stats) }
                },
                onFailure = { err ->
                    _inspectorState.update {
                        it?.copy(isCalculatingFolderSize = false, error = storageCoordinator.explainStorageError(err))
                    }
                }
            )
        }
    }

    // Built-in Text Viewer & Safe Atomic Text Editor (< 2 MB)
    fun openTextViewer(item: FileItem, encoding: TextEncoding = TextEncoding.UTF_8) {
        textLoadJob?.cancel()
        _textViewerState.value = TextViewerState(item = item, isLoading = true, encoding = encoding)
        textLoadJob = scope.launch {
            textDocumentIO.readText(item.uri, encoding = encoding).fold(
                onSuccess = { text ->
                    _textViewerState.update { current ->
                        if (current?.item?.uriString == item.uriString) {
                            current.copy(isLoading = false, content = text, encoding = encoding, error = null)
                        } else current
                    }
                },
                onFailure = { err ->
                    _textViewerState.update { current ->
                        if (current?.item?.uriString == item.uriString) {
                            current.copy(isLoading = false, error = storageCoordinator.explainStorageError(err))
                        } else current
                    }
                }
            )
        }
    }

    fun changeTextViewerEncoding(encoding: TextEncoding) {
        val current = _textViewerState.value ?: return
        openTextViewer(current.item, encoding)
    }

    fun saveTextViewerContent(newContent: String) {
        val current = _textViewerState.value ?: return
        if (!ensureCurrentDirWritable()) return
        _textViewerState.update { it?.copy(isSaving = true) }
        scope.launch {
            textDocumentIO.saveText(current.item.uri, newContent, current.encoding).fold(
                onSuccess = { bytes ->
                    _textViewerState.update {
                        it?.copy(
                            isSaving = false,
                            content = newContent,
                            item = it.item.copy(sizeBytes = bytes)
                        )
                    }
                    onNotice("Saved \"${current.item.name}\" (${FileFormatting.formatFileSize(bytes)})")
                    refreshCurrentDir()
                },
                onFailure = { err ->
                    _textViewerState.update { it?.copy(isSaving = false) }
                    onNotice("Save failed: ${storageCoordinator.explainStorageError(err)}")
                }
            )
        }
    }

    fun closeTextViewer() {
        textLoadJob?.cancel()
        _textViewerState.value = null
    }

    // Built-in Image Viewer with Sibling Navigation
    fun openImageViewer(item: FileItem) {
        val siblings = currentBrowserItems().filter { it.isImagePreviewable }
        val idx = siblings.indexOfFirst { it.uriString == item.uriString }.takeIf { it >= 0 } ?: 0
        val effectiveSiblings = if (siblings.any { it.uriString == item.uriString }) siblings else listOf(item)
        loadImageForViewer(item, effectiveSiblings, idx)
    }

    fun navigateImageViewerSibling(delta: Int) {
        val current = _imageViewerState.value ?: return
        if (current.siblingImages.size <= 1) return
        val nextIdx = (current.currentIndex + delta).coerceIn(0, current.siblingImages.lastIndex)
        if (nextIdx == current.currentIndex) return
        loadImageForViewer(current.siblingImages[nextIdx], current.siblingImages, nextIdx)
    }

    private fun loadImageForViewer(item: FileItem, siblings: List<FileItem>, index: Int) {
        imageLoadJob?.cancel()
        _imageViewerState.value = ImageViewerState(
            item = item,
            siblingImages = siblings,
            currentIndex = index,
            isLoading = true
        )
        imageLoadJob = scope.launch {
            val bmp = volumeEngine.loadDownsampledBitmap(item.uri, targetPx = 1800, useCache = false)
            _imageViewerState.update { current ->
                if (current?.item?.uriString != item.uriString) return@update current
                if (bmp != null) current.copy(isLoading = false, bitmap = bmp)
                else current.copy(isLoading = false, error = "Unable to decode image preview.")
            }
        }
    }

    fun closeImageViewer() {
        imageLoadJob?.cancel()
        _imageViewerState.value = null
    }

    // Recursive Search
    fun openRecursiveSearch() {
        val target = resolveScanRoot()
        if (target == null) {
            onNotice("Mount a folder or enable Internal Storage access first to run recursive search.")
            return
        }
        _recursiveSearchState.value = RecursiveSearchUiState(rootLabel = target.second)
    }

    fun runRecursiveSearch(spec: SearchQuerySpec) {
        val target = resolveScanRoot() ?: return
        recursiveSearchJob?.cancel()
        _recursiveSearchState.value = RecursiveSearchUiState(
            rootLabel = target.second,
            isSearching = true
        )
        recursiveSearchJob = scope.launch {
            fileSearchEngine.search(
                rootUri = target.first,
                rootLabel = target.second,
                spec = spec,
                onProgress = { scanned, matched ->
                    _recursiveSearchState.update {
                        it?.copy(scannedProgress = scanned, matchedProgress = matched)
                    }
                }
            ).fold(
                onSuccess = { report ->
                    _recursiveSearchState.update {
                        it?.copy(isSearching = false, report = report, error = null)
                    }
                },
                onFailure = { err ->
                    if (err is CancellationException) {
                        _recursiveSearchState.update { it?.copy(isSearching = false) }
                    } else {
                        _recursiveSearchState.update {
                            it?.copy(isSearching = false, error = storageCoordinator.explainStorageError(err))
                        }
                    }
                }
            )
        }
    }

    fun cancelRecursiveSearch() {
        recursiveSearchJob?.cancel()
        _recursiveSearchState.update { it?.copy(isSearching = false) }
    }

    fun closeRecursiveSearch() {
        recursiveSearchJob?.cancel()
        _recursiveSearchState.value = null
    }

    // Duplicate File Finder
    fun openDuplicateFinder() {
        val target = resolveScanRoot()
        if (target == null) {
            _duplicateFinderState.value = DuplicateFinderUiState(
                targetLabel = "Storage",
                isScanning = false,
                error = "No browsable storage root yet. Enable Internal Storage access or mount a folder via SAF first."
            )
            return
        }
        duplicateScanJob?.cancel()
        _duplicateFinderState.value = DuplicateFinderUiState(
            targetLabel = target.second,
            isScanning = true,
            progressLabel = "Scanning ${target.second}…"
        )
        duplicateScanJob = scope.launch {
            duplicateDetector.scanForDuplicates(
                rootUri = target.first,
                rootLabel = target.second,
                onProgress = { label, _ ->
                    _duplicateFinderState.update { it?.copy(progressLabel = label) }
                }
            ).fold(
                onSuccess = { report ->
                    _duplicateFinderState.update {
                        it?.copy(isScanning = false, report = report, error = null)
                    }
                },
                onFailure = { err ->
                    if (err is CancellationException) {
                        _duplicateFinderState.update { it?.copy(isScanning = false) }
                    } else {
                        _duplicateFinderState.update {
                            it?.copy(isScanning = false, error = storageCoordinator.explainStorageError(err))
                        }
                    }
                }
            )
        }
    }

    fun closeDuplicateFinder() {
        duplicateScanJob?.cancel()
        _duplicateFinderState.value = null
    }

    // File Split / Join (FAT32-safe .part001)
    fun findSiblingSplitParts(item: FileItem): List<FileItem> {
        val parsed = FileSplitJoinCore.parsePartName(item.name) ?: return emptyList()
        return currentBrowserItems()
            .mapNotNull { candidate ->
                if (candidate.isDirectory) return@mapNotNull null
                val p = FileSplitJoinCore.parsePartName(candidate.name) ?: return@mapNotNull null
                if (p.baseFileName.equals(parsed.baseFileName, ignoreCase = true)) {
                    p.partNumber to candidate
                } else null
            }
            .sortedBy { it.first }
            .map { it.second }
    }

    fun splitFile(item: FileItem, chunkSizeBytes: Long) {
        if (!ensureCurrentDirWritable()) return
        val destUri = currentDirUri() ?: return
        splitJoinJob?.cancel()
        splitJoinJob = scope.launch {
            progressSink.value = TransferProgressState(
                isActive = true,
                mode = TransferMode.COPY,
                currentFileName = "Splitting ${item.name}",
                totalFiles = FileSplitJoinCore.calculatePartCount(item.sizeBytes, chunkSizeBytes).coerceAtLeast(1),
                totalBytes = item.sizeBytes
            )
            splitJoinEngine.splitFile(
                source = item,
                destinationDirUri = destUri,
                chunkSizeBytes = chunkSizeBytes,
                onProgress = { part, bytes ->
                    progressSink.update {
                        it.copy(
                            currentFileName = FileSplitJoinCore.partFileName(item.name, part),
                            completedFiles = part,
                            bytesTransferred = bytes
                        )
                    }
                }
            ).fold(
                onSuccess = { parts ->
                    progressSink.value = TransferProgressState(isActive = false)
                    onNotice("Split \"${item.name}\" into $parts part(s)")
                    refreshCurrentDir()
                },
                onFailure = { err ->
                    progressSink.value = TransferProgressState(isActive = false)
                    onNotice(
                        if (err is CancellationException) "Split cancelled"
                        else "Split failed: ${storageCoordinator.explainStorageError(err)}"
                    )
                    refreshCurrentDir()
                }
            )
        }
    }

    fun joinSplitParts(parts: List<FileItem>, outputName: String) {
        if (!ensureCurrentDirWritable()) return
        val destUri = currentDirUri() ?: return
        val totalBytes = parts.sumOf { it.sizeBytes }
        splitJoinJob?.cancel()
        splitJoinJob = scope.launch {
            progressSink.value = TransferProgressState(
                isActive = true,
                mode = TransferMode.COPY,
                currentFileName = "Joining $outputName",
                totalFiles = parts.size,
                totalBytes = totalBytes
            )
            splitJoinEngine.joinParts(
                orderedParts = parts,
                outputFileName = outputName,
                destinationDirUri = destUri,
                onProgress = { part, bytes ->
                    progressSink.update {
                        it.copy(
                            currentFileName = "$outputName (part $part/${parts.size})",
                            completedFiles = part,
                            bytesTransferred = bytes
                        )
                    }
                }
            ).fold(
                onSuccess = { finalName ->
                    progressSink.value = TransferProgressState(isActive = false)
                    onNotice("Joined ${parts.size} parts into \"$finalName\"")
                    refreshCurrentDir()
                },
                onFailure = { err ->
                    progressSink.value = TransferProgressState(isActive = false)
                    onNotice(
                        if (err is CancellationException) "Join cancelled"
                        else "Join failed: ${storageCoordinator.explainStorageError(err)}"
                    )
                    refreshCurrentDir()
                }
            )
        }
    }
}

package com.example.ui.utilities

import android.net.Uri
import com.example.data.FileCategory
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.TextDocumentIO
import com.example.data.TextEncoding
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.analysis.ChecksumSidecarFormat
import com.example.data.analysis.ChecksumSidecarGenerator
import com.example.data.analysis.DuplicateDetector
import com.example.data.analysis.ExifPrivacyInspector
import com.example.data.analysis.MediaCodecInspector
import com.example.data.analysis.PdfAndApkInspector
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
    private val mediaCodecInspector: MediaCodecInspector,
    private val exifPrivacyInspector: ExifPrivacyInspector,
    private val pdfAndApkInspector: PdfAndApkInspector,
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
    private var textSaveJob: Job? = null
    private var inspectorClassifyJob: Job? = null
    private var inspectorHashJob: Job? = null
    private var inspectorFolderSizeJob: Job? = null
    private var inspectorExtraJob: Job? = null
    private var inspectorActionJob: Job? = null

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
        textSaveJob?.cancel()
        inspectorClassifyJob?.cancel()
        inspectorHashJob?.cancel()
        inspectorFolderSizeJob?.cancel()
        inspectorExtraJob?.cancel()
        inspectorActionJob?.cancel()
    }

    // Inspector: Magic-Byte Classification + Media Codec + EXIF + PDF/APK + Folder Size + Checksums + Sidecar
    fun openInspector(item: FileItem) {
        inspectorClassifyJob?.cancel()
        inspectorHashJob?.cancel()
        inspectorFolderSizeJob?.cancel()
        inspectorExtraJob?.cancel()

        val isMedia = !item.isDirectory && (item.category == FileCategory.VIDEOS || item.category == FileCategory.AUDIO)
        val isImage = !item.isDirectory && item.category == FileCategory.IMAGES
        val isPdf = !item.isDirectory && item.extension.equals("pdf", ignoreCase = true)
        val isApk = !item.isDirectory && item.extension.equals("apk", ignoreCase = true)

        _inspectorState.value = InspectorUiState(
            item = item,
            isLoadingMedia = isMedia,
            isLoadingExif = isImage,
            isLoadingPdf = isPdf,
            isLoadingApk = isApk
        )

        if (!item.isDirectory) {
            inspectorClassifyJob = scope.launch {
                val classification = archiveEngine.classifyFile(item)
                _inspectorState.update { current ->
                    if (current?.item?.uriString == item.uriString) {
                        current.copy(classification = classification)
                    } else current
                }
            }

            inspectorExtraJob = scope.launch {
                if (isMedia) {
                    mediaCodecInspector.inspect(item.uri, item.name).fold(
                        onSuccess = { report ->
                            _inspectorState.update { cur ->
                                if (cur?.item?.uriString == item.uriString) cur.copy(isLoadingMedia = false, mediaReport = report) else cur
                            }
                        },
                        onFailure = { err ->
                            if (err is CancellationException) throw err
                            _inspectorState.update { cur ->
                                if (cur?.item?.uriString == item.uriString) {
                                    cur.copy(isLoadingMedia = false, error = cur.error ?: storageCoordinator.explainStorageError(err))
                                } else cur
                            }
                        }
                    )
                }
                if (isImage) {
                    exifPrivacyInspector.readExif(item.uri).fold(
                        onSuccess = { exif ->
                            _inspectorState.update { cur ->
                                if (cur?.item?.uriString == item.uriString) cur.copy(isLoadingExif = false, exifReport = exif) else cur
                            }
                        },
                        onFailure = { err ->
                            if (err is CancellationException) throw err
                            _inspectorState.update { cur ->
                                if (cur?.item?.uriString == item.uriString) cur.copy(isLoadingExif = false) else cur
                            }
                        }
                    )
                }
                if (isPdf) {
                    pdfAndApkInspector.inspectPdf(item.uri, pageIndex = 0).fold(
                        onSuccess = { pdf ->
                            _inspectorState.update { cur ->
                                if (cur?.item?.uriString == item.uriString) cur.copy(isLoadingPdf = false, pdfReport = pdf) else cur
                            }
                        },
                        onFailure = { err ->
                            if (err is CancellationException) throw err
                            _inspectorState.update { cur ->
                                if (cur?.item?.uriString == item.uriString) {
                                    cur.copy(isLoadingPdf = false, error = cur.error ?: storageCoordinator.explainStorageError(err))
                                } else cur
                            }
                        }
                    )
                }
                if (isApk) {
                    pdfAndApkInspector.inspectApk(item.uri).fold(
                        onSuccess = { apk ->
                            _inspectorState.update { cur ->
                                if (cur?.item?.uriString == item.uriString) cur.copy(isLoadingApk = false, apkReport = apk) else cur
                            }
                        },
                        onFailure = { err ->
                            if (err is CancellationException) throw err
                            _inspectorState.update { cur ->
                                if (cur?.item?.uriString == item.uriString) {
                                    cur.copy(isLoadingApk = false, error = cur.error ?: storageCoordinator.explainStorageError(err))
                                } else cur
                            }
                        }
                    )
                }
            }
        }
    }

    fun loadInspectorPdfPage(pageIndex: Int) {
        val state = _inspectorState.value ?: return
        if (state.isLoadingPdf) return
        val targetUri = state.item.uriString
        _inspectorState.update { it?.copy(isLoadingPdf = true) }
        inspectorExtraJob?.cancel()
        inspectorExtraJob = scope.launch {
            val pdf = pdfAndApkInspector.inspectPdf(state.item.uri, pageIndex).getOrNull()
            _inspectorState.update { cur ->
                if (cur?.item?.uriString == targetUri) cur.copy(isLoadingPdf = false, pdfReport = pdf ?: cur.pdfReport) else cur
            }
        }
    }

    fun stripInspectorExifMetadata() {
        val state = _inspectorState.value ?: return
        if (state.isStrippingExif || !ensureCurrentDirWritable()) return
        val parentUri = currentDirUri() ?: run {
            onNotice("Open a writable folder first to save the EXIF-stripped copy.")
            return
        }
        val targetUri = state.item.uriString
        _inspectorState.update { it?.copy(isStrippingExif = true, error = null) }
        inspectorActionJob?.cancel()
        inspectorActionJob = scope.launch {
            exifPrivacyInspector.stripExifToCleanCopy(
                sourceUri = state.item.uri,
                sourceName = state.item.name,
                parentDirUri = parentUri
            ).fold(
                onSuccess = { cleanName ->
                    _inspectorState.update { cur ->
                        if (cur?.item?.uriString == targetUri) cur.copy(isStrippingExif = false) else cur
                    }
                    onNotice("Saved EXIF/GPS-free copy \"$cleanName\"")
                    refreshCurrentDir()
                },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    _inspectorState.update { cur ->
                        if (cur?.item?.uriString == targetUri) {
                            cur.copy(isStrippingExif = false, error = storageCoordinator.explainStorageError(err))
                        } else cur
                    }
                }
            )
        }
    }

    fun exportInspectorChecksumSidecar(format: ChecksumSidecarFormat) {
        val state = _inspectorState.value ?: return
        val hashes = state.hashes ?: return
        if (state.isWritingSidecar || !ensureCurrentDirWritable()) return
        val parentUri = currentDirUri() ?: run {
            onNotice("Open a writable folder first to write sidecar file.")
            return
        }
        val targetUri = state.item.uriString
        _inspectorState.update { it?.copy(isWritingSidecar = true, error = null) }
        inspectorActionJob?.cancel()
        inspectorActionJob = scope.launch {
            ChecksumSidecarGenerator.writeSidecarFile(
                volumeEngine = volumeEngine,
                parentDirUri = parentUri,
                originalFileName = state.item.name,
                hashes = hashes,
                format = format
            ).fold(
                onSuccess = { createdName ->
                    _inspectorState.update { cur ->
                        if (cur?.item?.uriString == targetUri) cur.copy(isWritingSidecar = false) else cur
                    }
                    onNotice("Saved checksum sidecar \"$createdName\"")
                    refreshCurrentDir()
                },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    _inspectorState.update { cur ->
                        if (cur?.item?.uriString == targetUri) {
                            cur.copy(isWritingSidecar = false, error = storageCoordinator.explainStorageError(err))
                        } else cur
                    }
                }
            )
        }
    }

    fun closeInspector() {
        inspectorClassifyJob?.cancel()
        inspectorHashJob?.cancel()
        inspectorFolderSizeJob?.cancel()
        inspectorExtraJob?.cancel()
        _inspectorState.value = null
    }

    fun computeInspectorHashes() {
        val state = _inspectorState.value ?: return
        if (state.item.isDirectory || state.isCalculatingHashes) return
        val targetUri = state.item.uriString
        _inspectorState.update { it?.copy(isCalculatingHashes = true, error = null) }
        inspectorHashJob?.cancel()
        inspectorHashJob = scope.launch {
            volumeEngine.computeChecksums(state.item.uri).fold(
                onSuccess = { hashes ->
                    _inspectorState.update { current ->
                        if (current?.item?.uriString == targetUri) {
                            current.copy(isCalculatingHashes = false, hashes = hashes)
                        } else current
                    }
                },
                onFailure = { err ->
                    _inspectorState.update { current ->
                        if (current?.item?.uriString == targetUri) {
                            current.copy(isCalculatingHashes = false, error = storageCoordinator.explainStorageError(err))
                        } else current
                    }
                }
            )
        }
    }

    fun calculateInspectorFolderSize() {
        val state = _inspectorState.value ?: return
        if (!state.item.isDirectory || state.isCalculatingFolderSize) return
        val targetUri = state.item.uriString
        _inspectorState.update { it?.copy(isCalculatingFolderSize = true, error = null) }
        inspectorFolderSizeJob?.cancel()
        inspectorFolderSizeJob = scope.launch {
            volumeEngine.calculateFolderSize(state.item.uri).fold(
                onSuccess = { stats ->
                    _inspectorState.update { current ->
                        if (current?.item?.uriString == targetUri) {
                            current.copy(isCalculatingFolderSize = false, folderSizeStats = stats)
                        } else current
                    }
                },
                onFailure = { err ->
                    _inspectorState.update { current ->
                        if (current?.item?.uriString == targetUri) {
                            current.copy(isCalculatingFolderSize = false, error = storageCoordinator.explainStorageError(err))
                        } else current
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
        if (current.isSaving) return
        if (!current.item.canWrite) {
            onNotice("\"${current.item.name}\" is read-only and cannot be saved in place.")
            return
        }
        val targetUri = current.item.uriString
        _textViewerState.update { it?.copy(isSaving = true) }
        textSaveJob?.cancel()
        textSaveJob = scope.launch {
            textDocumentIO.saveText(current.item.uri, newContent, current.encoding).fold(
                onSuccess = { bytes ->
                    _textViewerState.update { latest ->
                        if (latest?.item?.uriString == targetUri) {
                            latest.copy(
                                isSaving = false,
                                content = newContent,
                                item = latest.item.copy(sizeBytes = bytes)
                            )
                        } else latest
                    }
                    onNotice("Saved \"${current.item.name}\" (${FileFormatting.formatFileSize(bytes)})")
                    refreshCurrentDir()
                },
                onFailure = { err ->
                    _textViewerState.update { latest ->
                        if (latest?.item?.uriString == targetUri) latest.copy(isSaving = false) else latest
                    }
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
        var currentJob: Job? = null
        currentJob = scope.launch {
            try {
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
                        onNotice("Split \"${item.name}\" into $parts part(s)")
                        refreshCurrentDir()
                    },
                    onFailure = { err ->
                        onNotice(
                            if (err is CancellationException) "Split cancelled"
                            else "Split failed: ${storageCoordinator.explainStorageError(err)}"
                        )
                        refreshCurrentDir()
                    }
                )
            } finally {
                if (splitJoinJob === currentJob) {
                    progressSink.value = TransferProgressState(isActive = false)
                }
            }
        }
        splitJoinJob = currentJob
    }

    fun joinSplitParts(parts: List<FileItem>, outputName: String) {
        if (!ensureCurrentDirWritable()) return
        val destUri = currentDirUri() ?: return
        val totalBytes = parts.sumOf { it.sizeBytes }
        splitJoinJob?.cancel()
        var currentJob: Job? = null
        currentJob = scope.launch {
            try {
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
                        onNotice("Joined ${parts.size} parts into \"$finalName\"")
                        refreshCurrentDir()
                    },
                    onFailure = { err ->
                        onNotice(
                            if (err is CancellationException) "Join cancelled"
                            else "Join failed: ${storageCoordinator.explainStorageError(err)}"
                        )
                        refreshCurrentDir()
                    }
                )
            } finally {
                if (splitJoinJob === currentJob) {
                    progressSink.value = TransferProgressState(isActive = false)
                }
            }
        }
        splitJoinJob = currentJob
    }
}

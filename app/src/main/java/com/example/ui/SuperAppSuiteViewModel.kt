package com.example.ui

import android.app.Application
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppPreferencesRepository
import com.example.data.CsvDelimiterMode
import com.example.data.DecoderPreference
import com.example.data.EqualizerPreset
import com.example.data.ListDensity
import com.example.data.NodeSource
import com.example.data.PdfRenderQuality
import com.example.data.UnifiedNode
import com.example.data.ViewMode
import com.example.data.compat.PlatformCompat
import com.example.data.compat.PlatformCompatSnapshot
import com.example.data.media.CustomPlaylist
import com.example.data.media.CustomPlaylistStore
import com.example.data.media.MediaPlaybackController
import com.example.data.media.MediaPlaybackUiState
import com.example.data.media.SubtitleParser
import com.example.data.office.OfficeDocumentParser
import com.example.data.security.SafeVaultEngine
import com.example.data.security.VaultCrypto
import com.example.data.security.VaultEntry
import com.example.data.storage.MediaStoreCategoryRepository
import com.example.data.storage.MusicLibrarySnapshot
import com.example.data.storage.OtgStreamContentProvider
import com.example.data.storage.StorageAccessCoordinator
import com.example.data.storage.StorageSafetyHelpers
import com.example.data.storage.UsbBlockStorageEngine
import com.example.data.tools.AppManagerEngine
import com.example.data.tools.EmptyFolderScanner
import com.example.data.tools.InstalledAppSummary
import com.example.data.tools.RecycleBinEngine
import com.example.data.tools.TrashItem
import com.example.ui.media.MediaFolderGroup
import com.example.ui.office.OfficeReaderUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

data class SafeVaultUiState(
    val isSheetOpen: Boolean = false,
    val isUnlocked: Boolean = false,
    val entries: List<VaultEntry> = emptyList(),
    val isBusy: Boolean = false,
    val errorMessage: String? = null
)

data class AppManagerUiState(
    val isSheetOpen: Boolean = false,
    val isLoading: Boolean = false,
    val includeSystemApps: Boolean = false,
    val apps: List<InstalledAppSummary> = emptyList(),
    val exportingPackage: String? = null
)

data class MediaHubLibraryState(
    val isScanning: Boolean = false,
    val videos: List<UnifiedNode> = emptyList(),
    val musicLibrary: MusicLibrarySnapshot = MusicLibrarySnapshot(),
    val audioFolders: List<MediaFolderGroup> = emptyList()
)

/**
 * Modular, lazily-initialized Super-App Suite ViewModel owning:
 * - Universal Media3 Video & Audio Players + Music Library (Songs/Albums/Artists/Folders/Playlists)
 * - Offline Office (DOCX/XLSX/PPTX/ODF) & Paged PDF Reader
 * - AES-256-GCM Encrypted Safe Folder Vault
 * - Play-Compliant App Manager & Split-APK Exporter
 * - Recycle Bin, Empty Folder Cleaner & Searchable Settings Persistence
 */
class SuperAppSuiteViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefsRepo = AppPreferencesRepository(appContext)
    private val storageAccessCoordinator = StorageAccessCoordinator(appContext)
    private val mediaStoreRepo = MediaStoreCategoryRepository(appContext, storageAccessCoordinator)
    private val vaultEngine by lazy { SafeVaultEngine(appContext) }
    private val appManagerEngine by lazy { AppManagerEngine(appContext) }
    private val recycleBinEngine by lazy { RecycleBinEngine(appContext) }

    val compatSnapshot: PlatformCompatSnapshot = PlatformCompat.inspect(appContext)

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 10)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    val mediaController = MediaPlaybackController(
        context = appContext,
        scope = viewModelScope,
        streamUriResolver = ::resolveStreamableUri
    )
    val mediaState: StateFlow<MediaPlaybackUiState> = mediaController.state

    private val _mediaHubState = MutableStateFlow(MediaHubLibraryState())
    val mediaHubState: StateFlow<MediaHubLibraryState> = _mediaHubState.asStateFlow()

    private val _playlists = MutableStateFlow<List<CustomPlaylist>>(emptyList())
    val playlists: StateFlow<List<CustomPlaylist>> = _playlists.asStateFlow()

    private val _officeReaderState = MutableStateFlow(OfficeReaderUiState())
    val officeReaderState: StateFlow<OfficeReaderUiState> = _officeReaderState.asStateFlow()

    private val _vaultState = MutableStateFlow(SafeVaultUiState())
    val vaultState: StateFlow<SafeVaultUiState> = _vaultState.asStateFlow()

    private val _appManagerState = MutableStateFlow(AppManagerUiState())
    val appManagerState: StateFlow<AppManagerUiState> = _appManagerState.asStateFlow()

    private val _trashItems = MutableStateFlow<List<TrashItem>>(emptyList())
    val trashItems: StateFlow<List<TrashItem>> = _trashItems.asStateFlow()

    private val _isRecycleBinOpen = MutableStateFlow(false)
    val isRecycleBinOpen: StateFlow<Boolean> = _isRecycleBinOpen.asStateFlow()

    private val _emptyFolders = MutableStateFlow<List<File>>(emptyList())
    val emptyFolders: StateFlow<List<File>> = _emptyFolders.asStateFlow()

    private val _isScanningEmptyFolders = MutableStateFlow(false)
    val isScanningEmptyFolders: StateFlow<Boolean> = _isScanningEmptyFolders.asStateFlow()

    private var mediaScanJob: Job? = null
    private var pdfPageJob: Job? = null
    private val pdfPageRequestSeq = AtomicLong(0L)
    private val pdfLock = Any()
    private var pdfPfd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var pdfTempFile: File? = null
    private var lastPdfQuality: PdfRenderQuality = PdfRenderQuality.STANDARD

    init {
        refreshTrashAndVaultCount()
        viewModelScope.launch {
            prefsRepo.preferencesFlow.collect { prefs ->
                _playlists.value = CustomPlaylistStore.deserialize(prefs.customPlaylistsRaw)
            }
        }
    }

    private fun emitNotice(msg: String) {
        _snackbarEvents.tryEmit(msg)
    }

    @Volatile
    private var storageStreamOpener: ((Uri) -> InputStream?)? = null

    fun bindStorageStreamOpener(opener: (Uri) -> InputStream?) {
        storageStreamOpener = opener
    }

    private fun resolveStreamableUri(node: UnifiedNode): Uri? {
        val rawUri = node.uriString.toUri()
        return when (node.nodeSource) {
            NodeSource.USB_OTG -> {
                val parsed = UsbBlockStorageEngine.parseUsbUri(rawUri) ?: return null
                val opener = storageStreamOpener ?: return null
                OtgStreamContentProvider.registerStream(
                    packageName = appContext.packageName,
                    deviceId = parsed.deviceId,
                    displayName = node.name,
                    sizeBytes = node.sizeBytes,
                    streamOpener = {
                        opener(rawUri) ?: throw java.io.IOException("USB stream unavailable for ${node.name}")
                    }
                )
            }
            NodeSource.LOCAL -> {
                val path = rawUri.path ?: return rawUri
                val file = File(path)
                if (!file.exists()) return null
                runCatching {
                    FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
                }.getOrElse { rawUri }
            }
            else -> rawUri
        }
    }

    // =========================================================================
    // MEDIA HUB SCANNER & SUBTITLE LOADING
    // =========================================================================

    fun scanMediaLibraries(extraUsbNodes: List<UnifiedNode> = emptyList()) {
        mediaScanJob?.cancel()
        mediaScanJob = viewModelScope.launch(Dispatchers.IO) {
            _mediaHubState.update { it.copy(isScanning = true) }
            val extraVideos = extraUsbNodes.filter { it.isVideoPlayable }
            val extraAudio = extraUsbNodes.filter { it.isAudioPlayable }
            val musicSnapshot = mediaStoreRepo.loadMusicLibrary(extraUsbAudioNodes = extraAudio)
            val videos = mediaStoreRepo.loadVideoLibrary(extraUsbVideoNodes = extraVideos)
            val legacyFolderGroups = musicSnapshot.folders.map { bucket ->
                MediaFolderGroup(
                    folderName = bucket.folderName,
                    sourceLabel = bucket.sourceLabel,
                    items = bucket.tracks.map { it.node }
                )
            }
            _mediaHubState.value = MediaHubLibraryState(
                isScanning = false,
                videos = videos,
                musicLibrary = musicSnapshot,
                audioFolders = legacyFolderGroups
            )
        }
    }

    fun createPlaylist(name: String, initialTracks: List<UnifiedNode> = emptyList()) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = CustomPlaylistStore.createPlaylist(_playlists.value, name, initialTracks)
            prefsRepo.setCustomPlaylistsRaw(CustomPlaylistStore.serialize(updated))
            emitNotice("Created playlist \"${updated.lastOrNull()?.name ?: name}\"")
        }
    }

    fun deletePlaylist(playlistId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = CustomPlaylistStore.deletePlaylist(_playlists.value, playlistId)
            prefsRepo.setCustomPlaylistsRaw(CustomPlaylistStore.serialize(updated))
            emitNotice("Deleted playlist")
        }
    }

    fun addTrackToPlaylist(playlistId: String, track: UnifiedNode) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = CustomPlaylistStore.addTracksToPlaylist(_playlists.value, playlistId, listOf(track))
            prefsRepo.setCustomPlaylistsRaw(CustomPlaylistStore.serialize(updated))
            emitNotice("Added \"${track.name.substringBeforeLast('.')}\" to playlist")
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackUriString: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = CustomPlaylistStore.removeTrackFromPlaylist(_playlists.value, playlistId, trackUriString)
            prefsRepo.setCustomPlaylistsRaw(CustomPlaylistStore.serialize(updated))
            emitNotice("Removed track from playlist")
        }
    }

    fun loadExternalSubtitleUri(uri: Uri, encodingName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            StorageSafetyHelpers.runSuspendCatching {
                val charset = runCatching { Charset.forName(encodingName) }.getOrDefault(Charsets.UTF_8)
                val displayName = queryDisplayName(uri) ?: "subtitles.srt"
                val ext = displayName.substringAfterLast('.', "srt")
                val maxSubtitleBytes = 10 * 1024 * 1024
                val text = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    val bos = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = stream.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > maxSubtitleBytes) {
                            throw IOException("Subtitle file exceeds safe 10 MB limit.")
                        }
                        bos.write(buf, 0, read)
                    }
                    bos.toByteArray().toString(charset)
                } ?: throw IllegalStateException("Could not open subtitle file.")
                val cues = SubtitleParser.parse(text, ext)
                withContext(Dispatchers.Main) {
                    if (cues.isEmpty()) {
                        emitNotice("No valid subtitle cues found in $displayName")
                    } else {
                        mediaController.loadExternalSubtitles(cues, displayName)
                        emitNotice("Loaded ${cues.size} subtitle cues from $displayName")
                    }
                }
            }.onFailure { err ->
                emitNotice("Subtitle error: ${err.message}")
            }
        }
    }

    // =========================================================================
    // OFFLINE OFFICE (DOCX/XLSX/PPTX/ODF) & PAGED PDF READER
    // =========================================================================

    fun openOfficeOrPdfDocument(
        node: UnifiedNode,
        openStream: suspend (Uri) -> InputStream?,
        pdfQuality: PdfRenderQuality
    ) {
        lastPdfQuality = pdfQuality
        closePdfResources()
        _officeReaderState.value = OfficeReaderUiState(
            isOpen = true,
            node = node,
            isLoading = true,
            isPdfMode = node.isPdfDocument
        )

        viewModelScope.launch(Dispatchers.IO) {
            StorageSafetyHelpers.runSuspendCatching {
                val uri = node.uriString.toUri()
                if (node.isPdfDocument) {
                    val maxPdfBytes = 512L * 1024L * 1024L // 512 MB cap for temp cache copy
                    suspend fun openPdfFromTempStream(): Triple<ParcelFileDescriptor, PdfRenderer, File> {
                        if (appContext.cacheDir.usableSpace < 16L * 1024L * 1024L) {
                            throw IOException("Not enough temporary device storage to open PDF.")
                        }
                        val temp = File(appContext.cacheDir, "pdf_view_${System.currentTimeMillis()}.pdf")
                        try {
                            val stream = openStream(uri)
                                ?: appContext.contentResolver.openInputStream(uri)
                                ?: throw IllegalStateException("Unable to read PDF stream.")
                            stream.use { input ->
                                FileOutputStream(temp).use { out ->
                                    val buf = ByteArray(128 * 1024)
                                    var total = 0L
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val read = input.read(buf)
                                        if (read <= 0) break
                                        total += read
                                        if (total > maxPdfBytes) {
                                            throw IllegalStateException("PDF exceeds safe 512 MB viewer limit.")
                                        }
                                        out.write(buf, 0, read)
                                    }
                                }
                            }
                            val tempPfd = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
                            val tempRenderer = try {
                                PdfRenderer(tempPfd)
                            } catch (e: Exception) {
                                runCatching { tempPfd.close() }
                                throw e
                            }
                            return Triple(tempPfd, tempRenderer, temp)
                        } catch (e: Throwable) {
                            runCatching { temp.delete() }
                            throw e
                        }
                    }

                    val directFile = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                        File(uri.path.orEmpty()).takeIf { it.exists() && it.canRead() }
                    } else null

                    val (pfd, renderer, createdTemp) = if (directFile != null) {
                        val directPfd = ParcelFileDescriptor.open(directFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        val directRenderer = try {
                            PdfRenderer(directPfd)
                        } catch (e: Exception) {
                            runCatching { directPfd.close() }
                            throw e
                        }
                        Triple(directPfd, directRenderer, null)
                    } else if (uri.scheme == "content") {
                        val contentPfd = runCatching {
                            appContext.contentResolver.openFileDescriptor(uri, "r")
                        }.getOrNull()
                        if (contentPfd != null) {
                            val directAttempt = runCatching { PdfRenderer(contentPfd) }
                            if (directAttempt.isSuccess) {
                                Triple(contentPfd, directAttempt.getOrThrow(), null)
                            } else {
                                // Non-seekable pipe provider (e.g. OTG stream or cloud SAF): cleanly stream to seekable cache file
                                runCatching { contentPfd.close() }
                                openPdfFromTempStream()
                            }
                        } else {
                            openPdfFromTempStream()
                        }
                    } else {
                        openPdfFromTempStream()
                    }
                    val (count, firstBmp) = synchronized(pdfLock) {
                        closePdfResourcesLocked()
                        pdfPfd = pfd
                        pdfRenderer = renderer
                        pdfTempFile = createdTemp
                        val c = renderer.pageCount
                        val bmp = if (c > 0) renderPdfPageInternal(renderer, 0, pdfQuality) else null
                        c to bmp
                    }
                    _officeReaderState.value = OfficeReaderUiState(
                        isOpen = true,
                        node = node,
                        isLoading = false,
                        isPdfMode = true,
                        pdfPageCount = count,
                        pdfCurrentPage = 0,
                        pdfPageBitmap = firstBmp
                    )
                } else {
                    val stream = openStream(uri)
                        ?: appContext.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Unable to read document stream.")
                    val maxOfficeBytes = 48 * 1024 * 1024 // 48 MB stream cap to prevent OOM
                    val bytes = stream.use { input ->
                        val bos = ByteArrayOutputStream()
                        val buf = ByteArray(32 * 1024)
                        var total = 0
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > maxOfficeBytes) {
                                throw IllegalStateException("Document exceeds safe 48 MB offline reader limit.")
                            }
                            bos.write(buf, 0, read)
                        }
                        bos.toByteArray()
                    }
                    val parsed = OfficeDocumentParser.parseOfficeBytes(node.name, bytes).getOrThrow()
                    _officeReaderState.value = OfficeReaderUiState(
                        isOpen = true,
                        node = node,
                        isLoading = false,
                        parsedDocument = parsed,
                        isPdfMode = false
                    )
                }
            }.onFailure { err ->
                _officeReaderState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: "Unsupported or damaged document file."
                    )
                }
            }
        }
    }

    fun selectPdfPage(pageIndex: Int) {
        val reqId = pdfPageRequestSeq.incrementAndGet()
        pdfPageJob?.cancel()
        pdfPageJob = viewModelScope.launch(Dispatchers.IO) {
            val result = synchronized(pdfLock) {
                if (reqId != pdfPageRequestSeq.get()) return@synchronized null
                val renderer = pdfRenderer ?: return@synchronized null
                val safePage = pageIndex.coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0))
                val bmp = runCatching { renderPdfPageInternal(renderer, safePage, lastPdfQuality) }.getOrNull()
                safePage to bmp
            } ?: return@launch
            if (reqId != pdfPageRequestSeq.get()) return@launch
            val (safePage, bmp) = result
            _officeReaderState.update {
                if (reqId == pdfPageRequestSeq.get()) {
                    it.copy(pdfCurrentPage = safePage, pdfPageBitmap = bmp ?: it.pdfPageBitmap)
                } else {
                    it
                }
            }
        }
    }

    private fun renderPdfPageInternal(renderer: PdfRenderer, pageIndex: Int, quality: PdfRenderQuality): Bitmap {
        renderer.openPage(pageIndex).use { page ->
            val maxDim = compatSnapshot.memoryBudget.maxPdfBitmapDimensionPx
            val scale = quality.scaleMultiplier
            val rawW = (page.width * scale).toInt().coerceAtLeast(240)
            val rawH = (page.height * scale).toInt().coerceAtLeast(240)
            val ratio = minOf(1f, maxDim.toFloat() / maxOf(rawW, rawH).toFloat())
            val w = (rawW * ratio).toInt().coerceAtLeast(200)
            val h = (rawH * ratio).toInt().coerceAtLeast(200)
            val bitmap = createBitmap(w, h)
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bitmap
        }
    }

    fun closeOfficeReader() {
        pdfPageRequestSeq.incrementAndGet()
        pdfPageJob?.cancel()
        closePdfResources()
        _officeReaderState.value = OfficeReaderUiState()
    }

    private fun closePdfResources() {
        synchronized(pdfLock) {
            closePdfResourcesLocked()
        }
    }

    private fun closePdfResourcesLocked() {
        runCatching { pdfRenderer?.close() }
        runCatching { pdfPfd?.close() }
        runCatching { pdfTempFile?.delete() }
        pdfRenderer = null
        pdfPfd = null
        pdfTempFile = null
    }

    // =========================================================================
    // ENCRYPTED AES-256-GCM SAFE FOLDER VAULT
    // =========================================================================

    fun openSafeVaultSheet() {
        _vaultState.update { it.copy(isSheetOpen = true, errorMessage = null) }
        viewModelScope.launch {
            val entries = vaultEngine.listEntries()
            _vaultState.update { it.copy(entries = entries) }
        }
    }

    fun closeSafeVaultSheet() {
        _vaultState.update { it.copy(isSheetOpen = false, errorMessage = null) }
    }

    fun createVaultPin(pin: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val salt = VaultCrypto.generateSaltHex()
            val hash = VaultCrypto.hashPin(pin, salt)
            prefsRepo.setVaultPinCredentials(hash, salt)
            val entries = vaultEngine.listEntries()
            _vaultState.update {
                it.copy(isUnlocked = true, entries = entries, errorMessage = null)
            }
            emitNotice("Safe Folder Vault PIN configured with AES-256-GCM")
        }
    }

    fun unlockVault(pin: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val prefs = prefsRepo.preferencesFlow.first()
            val ok = VaultCrypto.verifyPin(pin, prefs.vaultPinSalt, prefs.vaultPinHash)
            if (ok) {
                val entries = vaultEngine.listEntries()
                _vaultState.update { it.copy(isUnlocked = true, entries = entries, errorMessage = null) }
            } else {
                _vaultState.update { it.copy(errorMessage = "Incorrect PIN. Try again.") }
            }
        }
    }

    fun lockVaultNow() {
        _vaultState.update { it.copy(isUnlocked = false, errorMessage = null) }
        emitNotice("Safe Folder locked")
    }

    fun lockContentUriIntoVault(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _vaultState.update { it.copy(isBusy = true, errorMessage = null) }
            val name = queryDisplayName(uri) ?: "private_file_${System.currentTimeMillis()}"
            val knownSize = queryFileSize(uri)
            val mime = appContext.contentResolver.getType(uri) ?: "application/octet-stream"
            val stream = appContext.contentResolver.openInputStream(uri)
            if (stream == null) {
                _vaultState.update { it.copy(isBusy = false, errorMessage = "Unable to read selected file.") }
                return@launch
            }
            val res = vaultEngine.lockFile(
                sourceStream = stream,
                displayName = name,
                mimeType = mime,
                originalSizeBytes = knownSize,
                originalUriString = uri.toString()
            )
            val entries = vaultEngine.listEntries()
            _vaultState.update { it.copy(isBusy = false, entries = entries) }
            res.onSuccess { emitNotice("Encrypted \"$name\" inside Safe Folder") }
                .onFailure { emitNotice("Vault encryption failed: ${it.message}") }
        }
    }

    fun restoreVaultEntry(entry: VaultEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            _vaultState.update { it.copy(isBusy = true) }
            val outDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "BladeRunnerVaultRestored"
            ).let { dir ->
                if (dir.exists() || dir.mkdirs()) dir
                else File(appContext.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "VaultRestored").apply { mkdirs() }
            }
            val destFile = StorageSafetyHelpers.resolveUniqueLocalFile(outDir, entry.originalName)
            val res = vaultEngine.decryptToOutputStream(entry, FileOutputStream(destFile))
            if (res.isFailure) {
                runCatching { destFile.delete() }
            }
            _vaultState.update { it.copy(isBusy = false) }
            res.onSuccess {
                emitNotice("Decrypted to ${destFile.parentFile?.name}/${destFile.name}")
            }.onFailure {
                emitNotice("Restore failed: ${it.message}")
            }
        }
    }

    fun deleteVaultEntry(entry: VaultEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            vaultEngine.deleteEntry(entry)
            val entries = vaultEngine.listEntries()
            _vaultState.update { it.copy(entries = entries) }
            emitNotice("Removed \"${entry.originalName}\" from Safe Folder")
        }
    }

    // =========================================================================
    // APP MANAGER & SPLIT-APK (.APK / .APKS) BACKUP
    // =========================================================================

    fun openAppManagerSheet() {
        _appManagerState.update { it.copy(isSheetOpen = true) }
        if (_appManagerState.value.apps.isEmpty()) {
            reloadInstalledApps(_appManagerState.value.includeSystemApps)
        }
    }

    fun closeAppManagerSheet() {
        _appManagerState.update { it.copy(isSheetOpen = false) }
    }

    fun reloadInstalledApps(includeSystem: Boolean) {
        viewModelScope.launch {
            _appManagerState.update { it.copy(isLoading = true, includeSystemApps = includeSystem) }
            val list = appManagerEngine.loadLaunchableApps(includeSystem)
            _appManagerState.update { it.copy(isLoading = false, apps = list) }
        }
    }

    fun exportAppToLocal(app: InstalledAppSummary) {
        viewModelScope.launch(Dispatchers.IO) {
            _appManagerState.update { it.copy(exportingPackage = app.packageName) }
            val safeBase = app.appName.replace(Regex("""[^A-Za-z0-9._-]"""), "_").take(40)
            val fileName = "${safeBase}_v${app.versionName}.${app.exportExtension}"
            val targetDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "BladeRunnerApks"
            ).let { dir ->
                if (dir.exists() || dir.mkdirs()) dir
                else File(appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "BladeRunnerApks").apply { mkdirs() }
            }
            val destFile = StorageSafetyHelpers.resolveUniqueLocalFile(targetDir, fileName)
            val res = appManagerEngine.exportAppToStream(app, FileOutputStream(destFile))
            if (res.isFailure) {
                runCatching { destFile.delete() }
            }
            _appManagerState.update { it.copy(exportingPackage = null) }
            res.onSuccess {
                emitNotice("Backed up ${app.appName} -> ${targetDir.name}/${destFile.name}")
            }.onFailure {
                emitNotice("APK backup failed: ${it.message}")
            }
        }
    }

    fun exportAppToCustomStream(
        app: InstalledAppSummary,
        writeToTarget: suspend (fileName: String, tempFile: File) -> Boolean
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            _appManagerState.update { it.copy(exportingPackage = app.packageName) }
            val safeBase = app.appName.replace(Regex("""[^A-Za-z0-9._-]"""), "_").take(40)
            val fileName = "${safeBase}_v${app.versionName}.${app.exportExtension}"
            val requiredCacheBytes = app.totalApkSizeBytes.coerceAtLeast(0L) + 32L * 1024L * 1024L
            if (appContext.cacheDir.usableSpace < requiredCacheBytes) {
                emitNotice("Not enough temporary device storage to stage ${app.appName} export.")
                _appManagerState.update { it.copy(exportingPackage = null) }
                return@launch
            }
            val tempFile = File(appContext.cacheDir, fileName)
            try {
                appManagerEngine.exportAppToStream(app, FileOutputStream(tempFile)).getOrThrow()
                val ok = writeToTarget(fileName, tempFile)
                emitNotice(if (ok) "Exported $fileName to USB OTG" else "Could not write $fileName to USB OTG")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                emitNotice("USB APK backup failed: ${e.message}")
            } finally {
                tempFile.delete()
                _appManagerState.update { it.copy(exportingPackage = null) }
            }
        }
    }

    fun buildSystemAppInfoIntent(packageName: String): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = "package:$packageName".toUri()
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    // =========================================================================
    // RECYCLE BIN & EMPTY FOLDERS CLEANER
    // =========================================================================

    fun refreshTrashAndVaultCount() {
        viewModelScope.launch {
            _trashItems.value = recycleBinEngine.listTrashItems()
            _vaultState.update { it.copy(entries = vaultEngine.listEntries()) }
        }
    }

    fun openRecycleBinSheet() {
        refreshTrashAndVaultCount()
        _isRecycleBinOpen.value = true
    }

    fun closeRecycleBinSheet() {
        _isRecycleBinOpen.value = false
    }

    fun restoreTrashItem(item: TrashItem) {
        viewModelScope.launch {
            val res = recycleBinEngine.restoreItem(item)
            _trashItems.value = recycleBinEngine.listTrashItems()
            res.onSuccess { emitNotice("Restored \"${item.originalName}\"") }
                .onFailure { emitNotice("Restore failed: ${it.message}") }
        }
    }

    fun deleteTrashItemPermanently(item: TrashItem) {
        viewModelScope.launch {
            recycleBinEngine.deletePermanently(item)
            _trashItems.value = recycleBinEngine.listTrashItems()
            emitNotice("Permanently erased \"${item.originalName}\"")
        }
    }

    fun emptyTrash() {
        viewModelScope.launch {
            val count = recycleBinEngine.emptyTrash()
            _trashItems.value = emptyList()
            emitNotice("Emptied $count item(s) from Recycle Bin")
        }
    }

    fun scanEmptyFolders() {
        viewModelScope.launch {
            _isScanningEmptyFolders.value = true
            val root = Environment.getExternalStorageDirectory()
            val found = EmptyFolderScanner.scanEmptyDirectories(root)
            _emptyFolders.value = found
            _isScanningEmptyFolders.value = false
            emitNotice(if (found.isEmpty()) "No empty folders found" else "Found ${found.size} empty folder(s)")
        }
    }

    fun deleteScannedEmptyFolders() {
        viewModelScope.launch(Dispatchers.IO) {
            var deleted = 0
            for (dir in _emptyFolders.value.sortedByDescending { it.absolutePath.length }) {
                if (dir.exists() && dir.isDirectory && dir.listFiles()?.isEmpty() == true) {
                    if (dir.delete()) deleted++
                }
            }
            _emptyFolders.value = emptyList()
            emitNotice("Cleaned $deleted empty folder(s)")
        }
    }

    // =========================================================================
    // EXPANDED SUPER-APP SETTINGS MUTATORS
    // =========================================================================

    fun setDynamicColorEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setDynamicColorEnabled(enabled) } }
    fun setViewMode(mode: ViewMode) { viewModelScope.launch { prefsRepo.setViewMode(mode) } }
    fun setGridColumns(cols: Int) { viewModelScope.launch { prefsRepo.setGridColumns(cols) } }
    fun setListDensity(density: ListDensity) { viewModelScope.launch { prefsRepo.setListDensity(density) } }
    fun setThumbnailCacheLimitMb(mb: Int) { viewModelScope.launch { prefsRepo.setThumbnailCacheLimitMb(mb) } }
    fun clearThumbnailCache() {
        viewModelScope.launch(Dispatchers.IO) {
            appContext.cacheDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("pdf_view_") || f.name.startsWith("thumb_")) f.deleteRecursively()
            }
            emitNotice("Preview & thumbnail cache cleared")
        }
    }
    fun setQueueConcurrency(c: Int) { viewModelScope.launch { prefsRepo.setQueueConcurrency(c) } }
    fun setArchiveAutoOpen(enabled: Boolean) { viewModelScope.launch { prefsRepo.setArchiveAutoOpen(enabled) } }
    fun setRecycleBinEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setRecycleBinEnabled(enabled) } }
    fun setShizukuAssistEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setShizukuAssistEnabled(enabled) } }
    fun setUseBuiltInMediaPlayers(enabled: Boolean) { viewModelScope.launch { prefsRepo.setUseBuiltInMediaPlayers(enabled) } }
    fun setPreferredDecoderMode(mode: DecoderPreference) { viewModelScope.launch { prefsRepo.setPreferredDecoderMode(mode) } }
    fun setDefaultPlaybackSpeed(speed: Float) { viewModelScope.launch { prefsRepo.setDefaultPlaybackSpeed(speed) } }
    fun setDoubleTapSeekSeconds(sec: Int) { viewModelScope.launch { prefsRepo.setDoubleTapSeekSeconds(sec) } }
    fun setSubtitleEncoding(enc: String) { viewModelScope.launch { prefsRepo.setSubtitleEncoding(enc) } }
    fun setSubtitleFontScale(scale: Float) { viewModelScope.launch { prefsRepo.setSubtitleFontScale(scale) } }
    fun setAudioGaplessEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setAudioGaplessEnabled(enabled) } }
    fun setEqualizerPreset(preset: EqualizerPreset) {
        viewModelScope.launch { prefsRepo.setEqualizerPreset(preset) }
        mediaController.applyEqualizerPreset(preset)
    }
    fun setDefaultTextEncoding(enc: String) { viewModelScope.launch { prefsRepo.setDefaultTextEncoding(enc) } }
    fun setEditorWordWrap(enabled: Boolean) { viewModelScope.launch { prefsRepo.setEditorWordWrap(enabled) } }
    fun setEditorFontSizeSp(sp: Int) { viewModelScope.launch { prefsRepo.setEditorFontSizeSp(sp) } }
    fun setCsvDelimiterMode(mode: CsvDelimiterMode) { viewModelScope.launch { prefsRepo.setCsvDelimiterMode(mode) } }
    fun setPdfRenderQuality(quality: PdfRenderQuality) { viewModelScope.launch { prefsRepo.setPdfRenderQuality(quality) } }
    fun setOfficeNightInvert(enabled: Boolean) { viewModelScope.launch { prefsRepo.setOfficeNightInvert(enabled) } }
    fun setVaultAutoLockSeconds(sec: Int) { viewModelScope.launch { prefsRepo.setVaultAutoLockSeconds(sec) } }
    fun setVaultBiometricEnabled(enabled: Boolean) { viewModelScope.launch { prefsRepo.setVaultBiometricEnabled(enabled) } }

    fun setCustomThemeColors(primaryArgb: Long, secondaryArgb: Long) {
        viewModelScope.launch { prefsRepo.setCustomThemeColors(primaryArgb, secondaryArgb) }
    }

    fun setGlassBlurIntensity(intensity: Float) {
        viewModelScope.launch { prefsRepo.setGlassBlurIntensity(intensity) }
    }

    fun setCornerStyle(style: com.example.ui.theme.CornerStyle) {
        viewModelScope.launch { prefsRepo.setCornerStyle(style) }
    }

    fun setAnimationStyle(style: com.example.ui.theme.AnimationStyle) {
        viewModelScope.launch { prefsRepo.setAnimationStyle(style) }
    }

    fun resetCustomTheme() {
        viewModelScope.launch {
            prefsRepo.setCustomThemeColors(0L, 0L)
            prefsRepo.setGlassBlurIntensity(0.72f)
            prefsRepo.setCornerStyle(com.example.ui.theme.CornerStyle.BALANCED)
            prefsRepo.setAnimationStyle(com.example.ui.theme.AnimationStyle.SMOOTH)
            emitNotice("Custom theme, blur & animation restored to default")
        }
    }

    fun setGithubUpdateRepoUrl(url: String) {
        viewModelScope.launch {
            prefsRepo.setGithubUpdateRepoUrl(url)
            emitNotice("Saved GitHub Releases repository link")
        }
    }

    fun captureAndSaveVideoSnapshot() {
        val bmp = mediaController.captureCurrentVideoFrame()
        if (bmp == null) {
            emitNotice("Play a video frame first to capture a snapshot")
            return
        }
        val baseTitle = mediaState.value.activeVideoNode?.name?.substringBeforeLast('.')
            ?.replace(Regex("""[^A-Za-z0-9._-]"""), "_")?.take(32) ?: "video"
        val fileName = "${baseTitle}_${System.currentTimeMillis()}.png"
        viewModelScope.launch(Dispatchers.IO) {
            val savedLabel = try {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val values = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                            put(
                                MediaStore.Images.Media.RELATIVE_PATH,
                                "${Environment.DIRECTORY_PICTURES}/BladeRunner_Snapshots"
                            )
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                        val resolver = appContext.contentResolver
                        val inserted = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        if (inserted != null) {
                            val written = runCatching {
                                resolver.openOutputStream(inserted)?.use { out ->
                                    bmp.compress(Bitmap.CompressFormat.PNG, 96, out)
                                } ?: false
                            }.getOrDefault(false)
                            if (written) {
                                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                                runCatching { resolver.update(inserted, done, null, null) }
                                return@runCatching "Pictures/BladeRunner_Snapshots/$fileName"
                            } else {
                                runCatching { resolver.delete(inserted, null, null) }
                            }
                        }
                    }
                    val fallbackDir = File(appContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Snapshots")
                        .apply { mkdirs() }
                    val file = File(fallbackDir, fileName)
                    FileOutputStream(file).use { fos ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 96, fos)
                    }
                    "${fallbackDir.name}/$fileName"
                }
            } finally {
                runCatching { if (!bmp.isRecycled) bmp.recycle() }
            }
            savedLabel.onSuccess { label ->
                emitNotice("Saved frame snapshot -> $label")
            }.onFailure { err ->
                emitNotice("Snapshot failed: ${err.message}")
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun queryFileSize(uri: Uri): Long {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).coerceAtLeast(0L) else 0L
            }
        }.getOrNull() ?: 0L
    }

    override fun onCleared() {
        mediaScanJob?.cancel()
        pdfPageJob?.cancel()
        mediaController.releaseAll()
        closePdfResources()
        super.onCleared()
    }
}

package com.example.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.CancellationException
import com.example.data.AppMode
import com.example.data.AppPreferencesRepository
import com.example.data.BreadcrumbItem
import com.example.data.FileCategory
import com.example.data.FileHashes
import com.example.data.FileItem
import com.example.data.FileListSorter
import com.example.data.FolderSizeStats
import com.example.data.RecentLocation
import com.example.data.RecentLocationsTracker
import com.example.data.SavedFolderRoot
import com.example.data.SortDirection
import com.example.data.SortField
import com.example.data.StorageUsageInfo
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.UserPreferences
import com.example.data.ViewMode
import com.example.data.WorkspaceTab
import com.example.data.analysis.StorageAnalysisReport
import com.example.data.storage.BrowseCategoryKind
import com.example.data.storage.DeviceBrowseSnapshot
import com.example.data.storage.DiscoveredExternalVolume
import com.example.data.storage.InternalDeviceStorageSummary
import com.example.data.storage.MediaStoreCategoryRepository
import com.example.data.storage.MountedUsbPartitionSummary
import com.example.data.storage.OtgVolumeEngine
import com.example.data.storage.StorageAccessCoordinator
import com.example.data.storage.StorageAccessSnapshot
import com.example.data.storage.StorageCapabilities
import com.example.data.storage.StorageProviderRegistry
import com.example.ui.home.CategoryBrowserUiState
import com.example.data.transfer.ConflictPolicy
import com.example.data.transfer.ConflictPrompt
import com.example.data.transfer.ConflictResolution
import com.example.data.transfer.InterruptedTransferCheckpoint
import com.example.data.transfer.TransferEngine
import com.example.data.transfer.TransferHistoryEntry
import com.example.data.transfer.TransferJobSnapshot
import com.example.data.transfer.TransferRecoveryStore
import com.example.data.transfer.TransferRequest
import com.example.data.analysis.SafeSyncPlan
import com.example.data.BatchRenameEntryInput
import com.example.data.BatchRenamePlanner
import com.example.data.BatchRenameRule
import com.example.data.FileTypeClassification
import com.example.data.TextDocumentIO
import com.example.data.TextEncoding
import com.example.data.analysis.ApkPackageReport
import com.example.data.analysis.ChecksumSidecarFormat
import com.example.data.analysis.DuplicateDetector
import com.example.data.analysis.ExifMetadataReport
import com.example.data.analysis.ExifPrivacyInspector
import com.example.data.analysis.MediaCodecInspector
import com.example.data.analysis.MediaCodecReport
import com.example.data.analysis.PdfAndApkInspector
import com.example.data.analysis.PdfPreviewReport
import com.example.data.apk.ApkXapkConverterEngine
import com.example.data.archive.ArchiveEngine
import com.example.data.archive.ArchiveFormat
import com.example.data.archive.CompressionLevel
import com.example.data.search.FileSearchEngine
import com.example.data.search.SearchQuerySpec
import com.example.data.storage.FileSplitJoinEngine
import com.example.data.storage.StorageDiagnosticMapper
import com.example.data.storage.UsbBlockStorageEngine
import com.example.data.storage.WriteRouteKind
import com.example.data.storage.WriteRouteResolution
import com.example.data.storage.WriteRouteResolver
import com.example.data.diagnostics.OtgStorageHealthChecker
import com.example.data.usb.DeviceDiagnosticExporter
import com.example.data.usb.UsbHardwareTelemetry
import com.example.data.usb.parentPathOf
import com.example.ui.diagnostics.OtgHealthCheckUiState
import java.io.ByteArrayInputStream
import com.example.ui.archive.ArchiveBrowserController
import com.example.ui.archive.ArchiveBrowserUiState
import com.example.ui.dualpane.DirectoryCompareUiState
import com.example.ui.dualpane.DualPaneController
import com.example.ui.dualpane.DualPaneUiState
import com.example.ui.dualpane.PaneSide
import com.example.ui.storage.StorageDiscoveryController
import com.example.ui.theme.AppearanceMode
import com.example.ui.theme.ThemeMode
import com.example.ui.utilities.DuplicateFinderUiState
import com.example.ui.utilities.FileUtilitiesController
import com.example.ui.utilities.RecursiveSearchUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class TabBrowserState(
    val activeRoot: SavedFolderRoot? = null,
    val breadcrumbs: List<BreadcrumbItem> = emptyList(),
    val storageUsage: StorageUsageInfo? = null,
    val rawEntries: List<FileItem> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

data class BrowserUiState(
    val activeTab: WorkspaceTab = WorkspaceTab.OTG_DRIVE,
    val activeRoot: SavedFolderRoot? = null,
    val otherTabRoot: SavedFolderRoot? = null,
    val breadcrumbs: List<BreadcrumbItem> = emptyList(),
    val storageUsage: StorageUsageInfo? = null,
    val items: List<FileItem> = emptyList(),
    val totalRawCount: Int = 0,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val selectedCategory: FileCategory = FileCategory.ALL,
    val selectedUris: Set<String> = emptySet(),
    val isMultiSelectActive: Boolean = false
)

data class PendingExternalTransfer(
    val items: List<FileItem>,
    val mode: TransferMode,
    val saveAsOtherTab: WorkspaceTab? = null
)

data class FileClipboardState(
    val items: List<FileItem>,
    val mode: TransferMode,
    val sourceLabel: String
)

data class InspectorUiState(
    val item: FileItem,
    val classification: FileTypeClassification? = null,
    val isCalculatingHashes: Boolean = false,
    val hashes: FileHashes? = null,
    val isWritingSidecar: Boolean = false,
    val isCalculatingFolderSize: Boolean = false,
    val folderSizeStats: FolderSizeStats? = null,
    val isLoadingMedia: Boolean = false,
    val mediaReport: MediaCodecReport? = null,
    val isLoadingExif: Boolean = false,
    val exifReport: ExifMetadataReport? = null,
    val isStrippingExif: Boolean = false,
    val isLoadingPdf: Boolean = false,
    val pdfReport: PdfPreviewReport? = null,
    val isLoadingApk: Boolean = false,
    val apkReport: ApkPackageReport? = null,
    val error: String? = null
)

data class TextViewerState(
    val item: FileItem,
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val encoding: TextEncoding = TextEncoding.UTF_8,
    val content: String = "",
    val error: String? = null
)

data class ImageViewerState(
    val item: FileItem,
    val siblingImages: List<FileItem> = emptyList(),
    val currentIndex: Int = 0,
    val isLoading: Boolean = true,
    val bitmap: Bitmap? = null,
    val error: String? = null
)

enum class AppDestination {
    HOME,
    CATEGORY_BROWSER,
    BROWSER,
    CLOUD_OTHER,
    DUAL_PANE,
    CLEAN_TOOLS,
    MEDIA_HUB,
    SETTINGS
}

data class FavoriteFolder(
    val label: String,
    val uriString: String
)

data class StorageAnalysisUiState(
    val targetLabel: String,
    val isScanning: Boolean = false,
    val report: StorageAnalysisReport? = null,
    val error: String? = null
)

data class StorageRecoveryBannerState(
    val title: String,
    val message: String,
    val canRemountSaf: Boolean = true,
    val isUsbDisconnect: Boolean = false
)

class FileManagerViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val prefsRepo = AppPreferencesRepository(appContext)
    private val storageRegistry = StorageProviderRegistry(appContext)
    private val volumeEngine: OtgVolumeEngine = storageRegistry.router
    private val storageCoordinator = StorageAccessCoordinator(appContext)
    private val mediaStoreRepo = MediaStoreCategoryRepository(appContext, storageCoordinator)
    private val archiveEngine = ArchiveEngine(appContext, volumeEngine)
    private val fileSearchEngine = FileSearchEngine(volumeEngine)
    private val duplicateDetector = DuplicateDetector(appContext, volumeEngine)
    private val splitJoinEngine = FileSplitJoinEngine(
        context = appContext,
        openCustomInputStream = storageRegistry.router::openInputStream,
        usbBlockEngine = storageRegistry.router.usbEngine
    )
    private val textDocumentIO = TextDocumentIO(
        context = appContext,
        openCustomInputStream = storageRegistry.router::openInputStream,
        saveCustomBytes = { uri, bytes ->
            val parsed = UsbBlockStorageEngine.parseUsbUri(uri)
            if (parsed == null) {
                false
            } else {
                val parentPath = parentPathOf(parsed.path)
                val fileName = parsed.path.substringAfterLast('/')
                if (fileName.isBlank()) {
                    false
                } else {
                    val parentUri = UsbBlockStorageEngine.buildUsbUri(parsed.deviceId, parsed.partitionIndex, parentPath)
                    storageRegistry.router.usbEngine.writeStreamToUsb(
                        parentDirUri = parentUri,
                        fileName = fileName,
                        inputStream = ByteArrayInputStream(bytes),
                        expectedSizeBytes = bytes.size.toLong()
                    )
                    true
                }
            }
        }
    )
    private val mediaCodecInspector = MediaCodecInspector(appContext, storageRegistry.router::openInputStream)
    private val exifPrivacyInspector = ExifPrivacyInspector(appContext, storageRegistry.router::openInputStream)
    private val pdfAndApkInspector = PdfAndApkInspector(appContext, storageRegistry.router::openInputStream)
    private val writeRouteResolver = WriteRouteResolver(appContext, storageRegistry.router.usbEngine)
    private val apkXapkConverter = ApkXapkConverterEngine(appContext, storageRegistry.router)

    private val _activeWriteRouteKind = MutableStateFlow(WriteRouteKind.DIRECT_FILE_PATH)
    val activeWriteRouteKind: StateFlow<WriteRouteKind> = _activeWriteRouteKind.asStateFlow()

    private val _pendingWriteRoutePrompt = MutableStateFlow<WriteRouteResolution?>(null)
    val pendingWriteRoutePrompt: StateFlow<WriteRouteResolution?> = _pendingWriteRoutePrompt.asStateFlow()

    private val _dismissedNtfsBannerKeys = MutableStateFlow<Set<String>>(emptySet())
    val dismissedNtfsBannerKeys: StateFlow<Set<String>> = _dismissedNtfsBannerKeys.asStateFlow()

    private val _apkConversionProgress = MutableStateFlow<TransferProgressState?>(null)
    val apkConversionProgress: StateFlow<TransferProgressState?> = _apkConversionProgress.asStateFlow()
    private var apkConversionJob: Job? = null

    private val transferEngine: TransferEngine = TransferEngine(
        context = appContext,
        volumeEngine = volumeEngine,
        storageCoordinator = storageCoordinator,
        scope = viewModelScope,
        onJobTerminal = { _, historyEntry ->
            viewModelScope.launch {
                prefsRepo.recordTransferHistory(historyEntry)
            }
            refreshAfterMutation()
        },
        onNotice = { msg -> emitMessage(msg) },
        onCheckpointUpdate = { checkpoint ->
            viewModelScope.launch {
                prefsRepo.setActiveTransferCheckpoint(checkpoint)
            }
        }
    )

    private val _interruptedTransferCheckpoint = MutableStateFlow<InterruptedTransferCheckpoint?>(null)
    val interruptedTransferCheckpoint: StateFlow<InterruptedTransferCheckpoint?> =
        _interruptedTransferCheckpoint.asStateFlow()

    private val _clipboardState = MutableStateFlow<FileClipboardState?>(null)
    val clipboardState: StateFlow<FileClipboardState?> = _clipboardState.asStateFlow()

    private val storageDiscoveryController: StorageDiscoveryController = StorageDiscoveryController(
        context = appContext,
        volumeEngine = volumeEngine,
        usbBlockEngine = storageRegistry.router.usbEngine,
        storageCoordinator = storageCoordinator,
        scope = viewModelScope,
        onUsbDetachedCancelTransfers = {
            val hadAuxTransfer = archiveController.hasActiveOperation() ||
                utilitiesController.hasActiveOperation() ||
                apkConversionJob?.isActive == true
            val hadQueuedTransfer = transferEngine.hasActiveTransfer()
            if (hadAuxTransfer) {
                archiveController.cancelActiveOperation("USB OTG unplugged")
                utilitiesController.cancelActiveOperation("USB OTG unplugged")
                apkConversionJob?.cancel(CancellationException("USB OTG unplugged"))
                _apkConversionProgress.value = null
            }
            if (hadQueuedTransfer) {
                transferEngine.cancelActive("USB OTG unplugged")
            }
            hadAuxTransfer || hadQueuedTransfer
        },
        isViewingOtgTab = { _activeTab.value == WorkspaceTab.OTG_DRIVE },
        onRefreshActiveDirectory = {
            refreshCurrentDirectory()
            dualPaneController.refreshBothIfMounted()
        },
        onMountedUsbPartitionReady = { summary -> openMountedUsbPartition(summary) },
        onUsbStateChanged = {
            if (_healthCheckState.value != null) {
                runOtgHealthCheck()
            }
        },
        onNotice = { msg -> emitMessage(msg) }
    )

    private val _healthCheckState = MutableStateFlow<OtgHealthCheckUiState?>(null)
    val healthCheckState: StateFlow<OtgHealthCheckUiState?> = _healthCheckState.asStateFlow()
    private var healthCheckJob: Job? = null

    val storageRecoveryBanner: StateFlow<StorageRecoveryBannerState?> =
        storageDiscoveryController.storageRecoveryBanner
    val usbDevices: StateFlow<List<UsbHardwareTelemetry>> = storageDiscoveryController.usbDevices
    val isUsbHostSupported: Boolean = storageDiscoveryController.isUsbHostSupported
    val internalStorage: StateFlow<InternalDeviceStorageSummary?> = storageDiscoveryController.internalStorage
    val externalVolumes: StateFlow<List<DiscoveredExternalVolume>> = storageDiscoveryController.externalVolumes
    val mountedUsbPartitions: StateFlow<List<MountedUsbPartitionSummary>> =
        storageDiscoveryController.mountedUsbPartitions
    val isVirtualSandboxEnabled: StateFlow<Boolean> =
        storageDiscoveryController.isVirtualSandboxEnabled
    val storageAccess: StateFlow<StorageAccessSnapshot> = storageDiscoveryController.storageAccess
    val storageAnalysisState: StateFlow<StorageAnalysisUiState?> =
        storageDiscoveryController.storageAnalysisState

    val preferences: StateFlow<UserPreferences> = prefsRepo.preferencesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = prefsRepo.readInitialStartupPreferences()
    )

    val favorites: StateFlow<List<FavoriteFolder>> = preferences
        .map { prefs ->
            prefs.favoriteFolderEntries.mapNotNull { entry ->
                val sep = entry.indexOf('|')
                if (sep <= 0 || sep >= entry.lastIndex) null
                else FavoriteFolder(
                    label = entry.substring(0, sep),
                    uriString = entry.substring(sep + 1)
                )
            }.sortedBy { it.label.lowercase(Locale.US) }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val recentLocations: StateFlow<List<RecentLocation>> = preferences
        .map { prefs -> RecentLocationsTracker.deserialize(prefs.recentLocationsRaw) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val transferHistory: StateFlow<List<TransferHistoryEntry>> = preferences
        .map { prefs -> TransferRecoveryStore.deserialize(prefs.transferHistoryRaw) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val transferQueueJobs: StateFlow<List<TransferJobSnapshot>> = transferEngine.queueJobs
    val pendingConflict: StateFlow<ConflictPrompt?> = transferEngine.pendingConflict
    val isTransferPaused: StateFlow<Boolean> = transferEngine.isPaused

    private val dualPaneController: DualPaneController = DualPaneController(
        volumeEngine = volumeEngine,
        storageCoordinator = storageCoordinator,
        transferEngine = transferEngine,
        preferences = preferences,
        scope = viewModelScope,
        onPersistSafRoot = { treeUri, isRemovable ->
            viewModelScope.launch {
                prefsRepo.addSavedTreeUri(treeUri.toString(), isOtgSlot = isRemovable)
            }
        },
        onNotice = { msg -> emitMessage(msg) }
    )

    val dualPaneState: StateFlow<DualPaneUiState> = dualPaneController.state
    val directoryCompareState: StateFlow<DirectoryCompareUiState?> = dualPaneController.compareState

    private val _activeDestination = MutableStateFlow(AppDestination.HOME)
    val activeDestination: StateFlow<AppDestination> = _activeDestination.asStateFlow()

    private val _activeCapabilities = MutableStateFlow<StorageCapabilities?>(null)
    val activeCapabilities: StateFlow<StorageCapabilities?> = _activeCapabilities.asStateFlow()

    private val _activeTab = MutableStateFlow(WorkspaceTab.OTG_DRIVE)
    private val _otgTabState = MutableStateFlow(TabBrowserState())
    private val _localTabState = MutableStateFlow(TabBrowserState())

    private val _savedOtgRoots = MutableStateFlow<List<SavedFolderRoot>>(emptyList())
    val savedOtgRoots: StateFlow<List<SavedFolderRoot>> = _savedOtgRoots.asStateFlow()

    private val _savedLocalRoots = MutableStateFlow<List<SavedFolderRoot>>(emptyList())
    val savedLocalRoots: StateFlow<List<SavedFolderRoot>> = _savedLocalRoots.asStateFlow()

    private val _savedCloudRoots = MutableStateFlow<List<SavedFolderRoot>>(emptyList())
    val savedCloudRoots: StateFlow<List<SavedFolderRoot>> = _savedCloudRoots.asStateFlow()

    private val _browseSnapshot = MutableStateFlow(DeviceBrowseSnapshot(isIndexed = false))
    val browseSnapshot: StateFlow<DeviceBrowseSnapshot> = _browseSnapshot.asStateFlow()

    private val _categoryBrowserState = MutableStateFlow(CategoryBrowserUiState())
    val categoryBrowserState: StateFlow<CategoryBrowserUiState> = _categoryBrowserState.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    private val _isSearchActive = MutableStateFlow(false)
    private val _selectedCategory = MutableStateFlow(FileCategory.ALL)
    private val _selectedUris = MutableStateFlow<Set<String>>(emptySet())
    private val _isMultiSelectActive = MutableStateFlow(false)

    private val tabSnapshotFlow = combine(
        _activeTab,
        _otgTabState,
        _localTabState
    ) { tab, otg, local ->
        val current = if (tab == WorkspaceTab.OTG_DRIVE) otg else local
        val other = if (tab == WorkspaceTab.OTG_DRIVE) local else otg
        Triple(tab, current, other)
    }

    private val filterSnapshotFlow = combine(
        _searchQuery,
        _isSearchActive,
        _selectedCategory,
        _selectedUris,
        _isMultiSelectActive
    ) { q, searchOpen, cat, sel, multi ->
        FilterBundle(q, searchOpen, cat, sel, multi)
    }

    val browserState: StateFlow<BrowserUiState> = combine(
        tabSnapshotFlow,
        filterSnapshotFlow,
        preferences
    ) { (tab, current, other), filters, prefs ->
        val visibilityFiltered = if (prefs.showHiddenFiles) {
            current.rawEntries
        } else {
            current.rawEntries.filterNot { it.isHidden }
        }

        val categoryFiltered = when (filters.selectedCategory) {
            FileCategory.ALL -> visibilityFiltered
            FileCategory.LARGE_FILES -> visibilityFiltered.filter { it.isLargeFile }
            else -> visibilityFiltered.filter { it.isDirectory || it.category == filters.selectedCategory }
        }

        val q = filters.searchQuery.trim()
        val searchFiltered = if (q.isEmpty()) {
            categoryFiltered
        } else {
            categoryFiltered.filter {
                it.name.contains(q, ignoreCase = true) ||
                    it.extension.contains(q, ignoreCase = true)
            }
        }

        val sorted = FileListSorter.sort(searchFiltered, prefs.sortField, prefs.sortDirection, prefs.foldersFirst)

        BrowserUiState(
            activeTab = tab,
            activeRoot = current.activeRoot,
            otherTabRoot = other.activeRoot,
            breadcrumbs = current.breadcrumbs,
            storageUsage = current.storageUsage,
            items = sorted,
            totalRawCount = current.rawEntries.size,
            isLoading = current.isLoading,
            errorMessage = current.errorMessage,
            searchQuery = filters.searchQuery,
            isSearchActive = filters.isSearchActive,
            selectedCategory = filters.selectedCategory,
            selectedUris = filters.selectedUris,
            isMultiSelectActive = filters.isMultiSelectActive
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = BrowserUiState()
        )

    private val _zipTransferProgress = MutableStateFlow(TransferProgressState())
    val transferProgress: StateFlow<TransferProgressState> = combine(
        transferEngine.activeProgress,
        _zipTransferProgress,
        _apkConversionProgress
    ) { queueProg, zipProg, apkProg ->
        when {
            queueProg.isActive -> queueProg
            zipProg.isActive -> zipProg
            apkProg != null && apkProg.isActive -> apkProg
            else -> TransferProgressState()
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TransferProgressState()
    )

    private val archiveController: ArchiveBrowserController = ArchiveBrowserController(
        archiveEngine = archiveEngine,
        storageCoordinator = storageCoordinator,
        scope = viewModelScope,
        progressSink = _zipTransferProgress,
        ensureCurrentDirWritable = { resolveCurrentWritableDirUri() != null },
        currentDirUri = ::resolveCurrentWritableDirUri,
        clearBrowserSelection = ::clearSelection,
        refreshCurrentDir = ::refreshCurrentDirectory,
        refreshTabIfMounted = ::refreshTabIfMounted,
        onNotice = ::emitMessage
    )

    private val utilitiesController: FileUtilitiesController = FileUtilitiesController(
        volumeEngine = volumeEngine,
        archiveEngine = archiveEngine,
        storageCoordinator = storageCoordinator,
        fileSearchEngine = fileSearchEngine,
        duplicateDetector = duplicateDetector,
        splitJoinEngine = splitJoinEngine,
        textDocumentIO = textDocumentIO,
        mediaCodecInspector = mediaCodecInspector,
        exifPrivacyInspector = exifPrivacyInspector,
        pdfAndApkInspector = pdfAndApkInspector,
        scope = viewModelScope,
        progressSink = _zipTransferProgress,
        ensureCurrentDirWritable = { resolveCurrentWritableDirUri() != null },
        currentDirUri = ::resolveCurrentWritableDirUri,
        currentBrowserItems = { browserState.value.items },
        resolveScanRoot = ::resolveActiveScanRoot,
        refreshCurrentDir = ::refreshCurrentDirectory,
        onNotice = ::emitMessage
    )

    val inspectorState: StateFlow<InspectorUiState?> = utilitiesController.inspectorState
    val textViewerState: StateFlow<TextViewerState?> = utilitiesController.textViewerState
    val imageViewerState: StateFlow<ImageViewerState?> = utilitiesController.imageViewerState
    val archiveBrowserState: StateFlow<ArchiveBrowserUiState?> = archiveController.state
    val recursiveSearchState: StateFlow<RecursiveSearchUiState?> = utilitiesController.recursiveSearchState
    val duplicateFinderState: StateFlow<DuplicateFinderUiState?> = utilitiesController.duplicateFinderState

    private val _pendingExternalTransfer = MutableStateFlow<PendingExternalTransfer?>(null)
    val pendingExternalTransfer: StateFlow<PendingExternalTransfer?> = _pendingExternalTransfer.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 10)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    private var otgLoadJob: Job? = null
    private var localLoadJob: Job? = null
    private var capabilitiesJob: Job? = null
    private var browseOverviewJob: Job? = null
    private var categoryLoadJob: Job? = null

    init {
        storageDiscoveryController.start()
        refreshBrowseOverview()
        viewModelScope.launch {
            val initialPrefs = prefsRepo.preferencesFlow.first()
            if (!transferEngine.hasActiveTransfer()) {
                TransferRecoveryStore.deserializeCheckpoint(initialPrefs.activeTransferCheckpointRaw)?.let {
                    _interruptedTransferCheckpoint.value = it
                }
            }
        }
        viewModelScope.launch {
            preferences.collect { prefs ->
                refreshSavedRootsForTab(WorkspaceTab.OTG_DRIVE, prefs.savedOtgTreeUris)
                refreshSavedRootsForTab(WorkspaceTab.LOCAL_STORAGE, prefs.savedLocalTreeUris)
                refreshSavedCloudRoots(prefs.savedCloudTreeUris)
            }
        }
    }

    override fun onCleared() {
        capabilitiesJob?.cancel()
        otgLoadJob?.cancel()
        localLoadJob?.cancel()
        browseOverviewJob?.cancel()
        categoryLoadJob?.cancel()
        healthCheckJob?.cancel()
        apkConversionJob?.cancel()
        storageDiscoveryController.stop()
        transferEngine.shutdown()
        dualPaneController.cancelJobs()
        archiveController.cancelAll()
        utilitiesController.cancelAll()
        super.onCleared()
    }

    fun dismissInterruptedTransferCheckpoint() {
        _interruptedTransferCheckpoint.value = null
        viewModelScope.launch {
            prefsRepo.setActiveTransferCheckpoint(null)
        }
    }

    fun openInterruptedTransferDestination() {
        val cp = _interruptedTransferCheckpoint.value ?: return
        dismissInterruptedTransferCheckpoint()
        val uri = runCatching { cp.destinationUriString.toUri() }.getOrNull()
        if (uri == null) {
            emitMessage("Interrupted transfer destination URI is no longer valid.")
            return
        }
        val isRemovable = uri.scheme != "file" &&
            !cp.destinationUriString.contains("primary%3A", ignoreCase = true) &&
            !cp.destinationUriString.contains("primary:", ignoreCase = true)
        val tab = if (isRemovable) WorkspaceTab.OTG_DRIVE else WorkspaceTab.LOCAL_STORAGE
        openDirectVolumeUri(uri, cp.destinationLabel.ifBlank { "Destination" }, tab, isRemovable = isRemovable)
        _activeDestination.value = AppDestination.BROWSER
    }

    fun cleanupInterruptedTransferTempFiles() {
        val cp = _interruptedTransferCheckpoint.value ?: return
        dismissInterruptedTransferCheckpoint()
        val uri = runCatching { cp.destinationUriString.toUri() }.getOrNull()
        if (uri == null) {
            emitMessage("Interrupted destination is no longer accessible.")
            return
        }
        viewModelScope.launch {
            val entries = volumeEngine.listFiles(uri).getOrElse { emptyList() }
            val tempItems = entries.filter { item ->
                !item.isDirectory && (
                    item.name.endsWith(".br_tmp", ignoreCase = true) ||
                        item.name.endsWith(".bladerunner_tmp", ignoreCase = true) ||
                        item.name.endsWith(".br_arc_tmp", ignoreCase = true)
                    )
            }
            if (tempItems.isEmpty()) {
                emitMessage("No partial temporary files found in \"${cp.destinationLabel}\".")
            } else {
                volumeEngine.delete(tempItems).fold(
                    onSuccess = { count ->
                        emitMessage("Cleaned up $count partial temporary file(s) in \"${cp.destinationLabel}\".")
                        refreshCurrentDirectory()
                    },
                    onFailure = { err ->
                        emitMessage("Cleanup failed: ${storageCoordinator.explainStorageError(err)}")
                    }
                )
            }
        }
    }

    fun exportDeviceDiagnosticReport() {
        viewModelScope.launch {
            DeviceDiagnosticExporter.exportToLocalFile(
                context = appContext,
                storageAccess = storageAccess.value,
                internalStorage = internalStorage.value,
                externalVolumes = externalVolumes.value,
                usbDevices = usbDevices.value,
                mountedUsbPartitions = mountedUsbPartitions.value,
                virtualSandboxEnabled = isVirtualSandboxEnabled.value
            ).fold(
                onSuccess = { file ->
                    emitMessage("Exported offline diagnostic report: ${file.name}")
                },
                onFailure = { err ->
                    emitMessage("Diagnostic export failed: ${storageCoordinator.explainStorageError(err)}")
                }
            )
        }
    }

    fun openOtgHealthCheck() {
        if (_healthCheckState.value == null) {
            _healthCheckState.value = OtgHealthCheckUiState(isRunning = true)
        }
        runOtgHealthCheck()
    }

    fun runOtgHealthCheck() {
        healthCheckJob?.cancel()
        val prevReport = _healthCheckState.value?.report
        _healthCheckState.value = OtgHealthCheckUiState(isRunning = true, report = prevReport)
        storageDiscoveryController.refreshAll()
        healthCheckJob = viewModelScope.launch {
            try {
                val report = OtgStorageHealthChecker.runFullCheck(
                    context = appContext,
                    storageAccess = storageAccess.value,
                    internalStorage = internalStorage.value,
                    externalVolumes = externalVolumes.value,
                    usbDevices = usbDevices.value,
                    mountedUsbPartitions = mountedUsbPartitions.value,
                    usbBlockEngine = storageRegistry.router.usbEngine,
                    isVirtualSandboxEnabled = isVirtualSandboxEnabled.value
                )
                _healthCheckState.value = OtgHealthCheckUiState(isRunning = false, report = report)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _healthCheckState.value = OtgHealthCheckUiState(
                    isRunning = false,
                    report = prevReport,
                    errorMessage = "Health check failed: ${storageCoordinator.explainStorageError(t)}"
                )
            }
        }
    }

    fun exportOtgHealthCheckReport() {
        val report = _healthCheckState.value?.report ?: return
        viewModelScope.launch {
            OtgStorageHealthChecker.exportHealthReportToFile(appContext, report).fold(
                onSuccess = { file -> emitMessage("Exported OTG Health Check: ${file.name}") },
                onFailure = { err -> emitMessage("Export failed: ${storageCoordinator.explainStorageError(err)}") }
            )
        }
    }

    fun closeOtgHealthCheck() {
        healthCheckJob?.cancel()
        _healthCheckState.value = null
    }

    fun refreshStorageAccessStatus() {
        storageDiscoveryController.refreshAll()
        refreshBrowseOverview()
        // If user just returned from granting All Files Access, open Internal Storage directly!
        val internal = internalStorage.value
        val directUri = internal?.rootDirectoryUri
        if (directUri != null && _localTabState.value.activeRoot == null) {
            openDirectVolumeUri(
                uri = directUri,
                displayName = internal.deviceDisplayName,
                tab = WorkspaceTab.LOCAL_STORAGE,
                isRemovable = false
            )
        }
        if (_activeDestination.value == AppDestination.CATEGORY_BROWSER) {
            refreshActiveCategory()
        }
    }

    fun refreshBrowseOverview() {
        browseOverviewJob?.cancel()
        browseOverviewJob = viewModelScope.launch(Dispatchers.IO) {
            val snapshot = mediaStoreRepo.loadBrowseOverview()
            _browseSnapshot.value = snapshot
        }
    }

    private suspend fun collectMountedUsbTopLevelItems(): List<FileItem> {
        val result = mutableListOf<FileItem>()
        for (part in mountedUsbPartitions.value) {
            val entries = volumeEngine.listFiles(part.rootUri).getOrElse { emptyList() }
            result.addAll(entries.filter { !it.isDirectory })
        }
        return result
    }

    fun openBrowseCategory(kind: BrowseCategoryKind) {
        clearSelection()
        if (_isSearchActive.value) toggleSearch(false)
        _activeDestination.value = AppDestination.CATEGORY_BROWSER
        loadCategoryItems(kind)
    }

    fun refreshActiveCategory() {
        loadCategoryItems(_categoryBrowserState.value.kind)
    }

    private fun loadCategoryItems(kind: BrowseCategoryKind) {
        categoryLoadJob?.cancel()
        _categoryBrowserState.value = CategoryBrowserUiState(
            kind = kind,
            items = if (_categoryBrowserState.value.kind == kind) _categoryBrowserState.value.items else emptyList(),
            isLoading = true
        )
        categoryLoadJob = viewModelScope.launch(Dispatchers.IO) {
            val extraOtgItems = collectMountedUsbTopLevelItems()
            val loaded = mediaStoreRepo.loadFilesForCategory(kind, extraExternalItems = extraOtgItems)
            _categoryBrowserState.value = CategoryBrowserUiState(
                kind = kind,
                items = loaded,
                isLoading = false
            )
        }
    }

    fun legacyPermissionsToRequest(): Array<String> = storageDiscoveryController.legacyPermissionsToRequest()

    fun buildAllFilesAccessSettingsIntent(): Intent = storageDiscoveryController.buildAllFilesAccessSettingsIntent()

    fun requestUsbHardwarePermission(deviceId: Int) = storageDiscoveryController.requestUsbHardwarePermission(deviceId)
    fun mountDirectUsbDevice(deviceId: Int) = storageDiscoveryController.mountDirectUsbDevice(deviceId)
    fun setNtfsUserReadOnlyLock(deviceId: Int, partitionIndex: Int, locked: Boolean) =
        storageDiscoveryController.setNtfsUserReadOnlyLock(deviceId, partitionIndex, locked)
    fun unlockNtfsReadWriteOverride(deviceId: Int, partitionIndex: Int) =
        storageDiscoveryController.unlockNtfsReadWriteOverride(deviceId, partitionIndex)
    fun dismissNtfsDirtyBanner(deviceId: Int, partitionIndex: Int) {
        _dismissedNtfsBannerKeys.update { it + "$deviceId:$partitionIndex" }
    }
    fun dismissWriteRoutePrompt() {
        _pendingWriteRoutePrompt.value = null
    }
    fun safelyEjectUsbDevice(deviceId: Int) = storageDiscoveryController.safelyEjectUsbDevice(deviceId)
    fun toggleVirtualOtgSandbox(enabled: Boolean) = storageDiscoveryController.toggleVirtualOtgSandbox(enabled)

    fun openMountedUsbPartition(summary: MountedUsbPartitionSummary) {
        val root = SavedFolderRoot(
            treeUri = summary.rootUri,
            uriString = summary.rootUri.toString(),
            displayName = if (summary.isVirtualSandbox) "${summary.displayName} (Sandbox)" else "${summary.displayName} (${summary.fsType.label})",
            isRemovableUsb = true
        )
        _activeDestination.value = AppDestination.BROWSER
        openSavedRoot(root, WorkspaceTab.OTG_DRIVE)
    }

    fun navigateToHome() {
        clearSelection()
        if (_isSearchActive.value) toggleSearch(false)
        _activeDestination.value = AppDestination.HOME
        storageDiscoveryController.refreshVolumesOnly()
        refreshBrowseOverview()
    }

    fun navigateToStorageTab() {
        clearSelection()
        if (_isSearchActive.value) toggleSearch(false)
        _activeTab.value = WorkspaceTab.LOCAL_STORAGE
        _selectedCategory.value = FileCategory.ALL
        _activeDestination.value = AppDestination.BROWSER
        val currentLocal = _localTabState.value
        val directUri = internalStorage.value?.rootDirectoryUri
        when {
            currentLocal.activeRoot != null -> {
                currentLocal.breadcrumbs.lastOrNull()?.uri?.let { refreshCapabilitiesFor(it) }
            }
            directUri != null -> {
                openDirectVolumeUri(
                    uri = directUri,
                    displayName = internalStorage.value?.deviceDisplayName ?: "Internal Storage",
                    tab = WorkspaceTab.LOCAL_STORAGE,
                    isRemovable = false
                )
            }
            _savedLocalRoots.value.isNotEmpty() -> {
                openSavedRoot(_savedLocalRoots.value.first(), WorkspaceTab.LOCAL_STORAGE)
            }
            // Otherwise stay cleanly on Browser LOCAL_STORAGE where the one-time All Files Access card is displayed
        }
    }

    fun navigateToUsbOtgTab() {
        clearSelection()
        if (_isSearchActive.value) toggleSearch(false)
        _activeTab.value = WorkspaceTab.OTG_DRIVE
        _selectedCategory.value = FileCategory.ALL
        _activeDestination.value = AppDestination.BROWSER
        val currentOtg = _otgTabState.value
        when {
            currentOtg.activeRoot != null -> {
                currentOtg.breadcrumbs.lastOrNull()?.uri?.let { refreshCapabilitiesFor(it) }
            }
            mountedUsbPartitions.value.isNotEmpty() -> {
                openMountedUsbPartition(mountedUsbPartitions.value.first())
            }
            _savedOtgRoots.value.isNotEmpty() -> {
                openSavedRoot(_savedOtgRoots.value.first(), WorkspaceTab.OTG_DRIVE)
            }
        }
    }

    fun navigateToCloudTab() {
        clearSelection()
        if (_isSearchActive.value) toggleSearch(false)
        _activeDestination.value = AppDestination.CLOUD_OTHER
    }

    fun onCloudTreeUriGranted(treeUri: Uri) {
        viewModelScope.launch {
            volumeEngine.takePersistablePermission(treeUri)
            prefsRepo.addSavedCloudTreeUri(treeUri.toString())
            val resolved = volumeEngine.resolveSavedRoot(treeUri)
            if (resolved != null) {
                openCloudRoot(resolved)
                emitMessage("Pinned cloud folder \"${resolved.displayName}\"")
            } else {
                emitMessage("Unable to access selected cloud folder.")
            }
        }
    }

    fun openCloudRoot(root: SavedFolderRoot) {
        _activeTab.value = WorkspaceTab.LOCAL_STORAGE
        openSavedRoot(root, WorkspaceTab.LOCAL_STORAGE)
        _activeDestination.value = AppDestination.BROWSER
    }

    fun removeSavedCloudRoot(root: SavedFolderRoot) {
        viewModelScope.launch {
            prefsRepo.removeSavedCloudTreeUri(root.uriString)
            if (_localTabState.value.activeRoot?.uriString == root.uriString) {
                _localTabState.value = TabBrowserState()
            }
            emitMessage("Unpinned cloud folder \"${root.displayName}\"")
        }
    }

    private suspend fun refreshSavedCloudRoots(uriStrings: Set<String>) {
        val resolved = uriStrings.mapNotNull { str ->
            val uri = str.toUri()
            if (volumeEngine.hasPersistedPermission(uri)) volumeEngine.resolveSavedRoot(uri) else null
        }.sortedBy { it.displayName.lowercase(Locale.US) }
        _savedCloudRoots.value = resolved
    }

    fun navigateToBrowser(tab: WorkspaceTab? = null) {
        when (tab) {
            WorkspaceTab.LOCAL_STORAGE -> navigateToStorageTab()
            WorkspaceTab.OTG_DRIVE -> navigateToUsbOtgTab()
            null -> {
                _activeDestination.value = AppDestination.BROWSER
                currentTabState().breadcrumbs.lastOrNull()?.uri?.let { refreshCapabilitiesFor(it) }
            }
        }
    }

    fun navigateToCleanTools() {
        clearSelection()
        if (_isSearchActive.value) toggleSearch(false)
        _activeDestination.value = AppDestination.CLEAN_TOOLS
    }

    fun navigateToMediaHub() {
        clearSelection()
        if (_isSearchActive.value) toggleSearch(false)
        _activeDestination.value = AppDestination.MEDIA_HUB
    }

    fun navigateToSettings() {
        clearSelection()
        if (_isSearchActive.value) toggleSearch(false)
        _activeDestination.value = AppDestination.SETTINGS
    }

    fun navigateToDualPane() {
        clearSelection()
        if (_isSearchActive.value) toggleSearch(false)
        val defaultLeft = _localTabState.value.activeRoot
            ?: internalStorage.value?.rootDirectoryUri?.let { uri ->
                SavedFolderRoot(
                    treeUri = uri,
                    uriString = uri.toString(),
                    displayName = internalStorage.value?.deviceDisplayName ?: "Internal Storage",
                    isRemovableUsb = false
                )
            }
            ?: _savedLocalRoots.value.firstOrNull()
        val defaultRight = _otgTabState.value.activeRoot
            ?: _savedOtgRoots.value.firstOrNull()
            ?: externalVolumes.value.firstNotNullOfOrNull { vol ->
                val uri = vol.directBrowseUri
                if (vol.canBrowseDirectly && uri != null) {
                    SavedFolderRoot(
                        treeUri = uri,
                        uriString = uri.toString(),
                        displayName = vol.displayName,
                        isRemovableUsb = true
                    )
                } else {
                    null
                }
            }
        dualPaneController.seedIfEmpty(defaultLeft = defaultLeft, defaultRight = defaultRight)
        _activeDestination.value = AppDestination.DUAL_PANE
    }

    fun setDualPaneActiveSide(side: PaneSide) = dualPaneController.setActiveSide(side)
    fun openRootInDualPane(side: PaneSide, root: SavedFolderRoot) = dualPaneController.openRoot(side, root)
    fun onSafTreePickedForDualPane(side: PaneSide, uri: Uri) = dualPaneController.onSafTreePicked(side, uri)
    fun openSubfolderInDualPane(side: PaneSide, item: FileItem) = dualPaneController.openSubfolder(side, item)
    fun navigateDualPaneBreadcrumb(side: PaneSide, index: Int) = dualPaneController.navigateBreadcrumb(side, index)
    fun navigateDualPaneUp(side: PaneSide) { dualPaneController.navigateUp(side) }
    fun refreshDualPane(side: PaneSide) = dualPaneController.refreshPane(side)
    fun swapDualPanes() = dualPaneController.swapPanes()
    fun toggleDualPaneSelection(side: PaneSide, item: FileItem) = dualPaneController.toggleSelection(side, item)
    fun selectAllInDualPane(side: PaneSide) = dualPaneController.selectAll(side)
    fun clearDualPaneSelection(side: PaneSide) = dualPaneController.clearSelection(side)
    fun transferBetweenDualPanes(fromSide: PaneSide, mode: TransferMode) =
        dualPaneController.transferSelected(fromSide, mode)
    fun transferItemsBetweenDualPanes(fromSide: PaneSide, items: List<FileItem>, mode: TransferMode) =
        dualPaneController.transferItems(fromSide, items, mode)
    fun createFolderInDualPane(side: PaneSide, name: String) = dualPaneController.createFolder(side, name)
    fun createTextFileInDualPane(side: PaneSide, name: String, content: String) =
        dualPaneController.createTextFile(side, name, content)
    fun renameInDualPane(side: PaneSide, item: FileItem, newName: String) =
        dualPaneController.renameItem(side, item, newName)
    fun deleteInDualPane(side: PaneSide, items: List<FileItem>) = dualPaneController.deleteItems(side, items)
    fun getDualPaneSelectedItems(side: PaneSide): List<FileItem> = dualPaneController.getSelectedItems(side)
    fun openDirectoryCompare() = dualPaneController.openDirectoryCompare()
    fun closeDirectoryCompare() = dualPaneController.closeDirectoryCompare()
    fun executeSafeSyncPlan(plan: SafeSyncPlan) = dualPaneController.executeSafeSyncPlan(plan)

    fun allDualPaneRoots(): List<SavedFolderRoot> {
        val list = mutableListOf<SavedFolderRoot>()
        internalStorage.value?.rootDirectoryUri?.let { uri ->
            list.add(
                SavedFolderRoot(
                    treeUri = uri,
                    uriString = uri.toString(),
                    displayName = internalStorage.value?.deviceDisplayName ?: "Internal Storage",
                    isRemovableUsb = false
                )
            )
        }
        internalStorage.value?.downloadsDirectoryUri?.let { uri ->
            list.add(
                SavedFolderRoot(
                    treeUri = uri,
                    uriString = uri.toString(),
                    displayName = "Downloads",
                    isRemovableUsb = false
                )
            )
        }
        externalVolumes.value.forEach { vol ->
            val direct = vol.directBrowseUri
            if (direct != null && vol.canBrowseDirectly) {
                list.add(
                    SavedFolderRoot(
                        treeUri = direct,
                        uriString = direct.toString(),
                        displayName = vol.displayName,
                        isRemovableUsb = true
                    )
                )
            }
        }
        mountedUsbPartitions.value.forEach { part ->
            list.add(
                SavedFolderRoot(
                    treeUri = part.rootUri,
                    uriString = part.rootUri.toString(),
                    displayName = if (part.isVirtualSandbox) "${part.displayName} (${part.fsType.label} Sim)" else "${part.displayName} (${part.fsType.label})",
                    isRemovableUsb = true
                )
            )
        }
        list.addAll(_savedOtgRoots.value)
        list.addAll(_savedLocalRoots.value)
        return list.distinctBy { it.uriString }
    }

    fun openInternalStorage() {
        navigateToStorageTab()
    }

    fun openDownloads() {
        openBrowseCategory(BrowseCategoryKind.DOWNLOADS)
    }

    fun openExternalVolume(volume: DiscoveredExternalVolume, onNeedSafMount: () -> Unit) {
        val directUri = volume.directBrowseUri
        if (directUri != null && volume.canBrowseDirectly) {
            openDirectVolumeUri(
                uri = directUri,
                displayName = volume.displayName,
                tab = WorkspaceTab.OTG_DRIVE,
                isRemovable = true
            )
            _activeDestination.value = AppDestination.BROWSER
        } else {
            _activeTab.value = WorkspaceTab.OTG_DRIVE
            emitMessage("Select \"${volume.displayName}\" in the Android folder picker to grant read/write access.")
            onNeedSafMount()
        }
    }

    fun openCategoryFromHome(category: FileCategory) {
        openBrowseCategory(BrowseCategoryKind.fromFileCategory(category))
    }

    fun openRecentFilesFromHome() {
        openBrowseCategory(BrowseCategoryKind.RECENT)
    }

    fun openSearchFromHome(onNeedMount: () -> Unit) {
        if (!ensureAnyRootActiveForBrowse()) {
            onNeedMount()
            return
        }
        _activeDestination.value = AppDestination.BROWSER
        toggleSearch(true)
    }

    fun openFavorite(favorite: FavoriteFolder) {
        val uri = runCatching { favorite.uriString.toUri() }.getOrNull()
        if (uri == null) {
            emitMessage("Favorite link is invalid.")
            return
        }
        val isRemovable = uri.scheme != "file" &&
            !favorite.uriString.contains("primary%3A", ignoreCase = true) &&
            !favorite.uriString.contains("primary:", ignoreCase = true)
        val tab = if (isRemovable) WorkspaceTab.OTG_DRIVE else WorkspaceTab.LOCAL_STORAGE
        openDirectVolumeUri(uri, favorite.label, tab, isRemovable = isRemovable)
        _activeDestination.value = AppDestination.BROWSER
    }

    fun toggleFavoriteCurrentFolder() {
        val crumb = currentTabState().breadcrumbs.lastOrNull() ?: return
        viewModelScope.launch {
            val added = prefsRepo.toggleFavoriteFolder(crumb.label, crumb.uri.toString())
            emitMessage(
                if (added) "Pinned \"${crumb.label}\" to Home Favorites"
                else "Removed \"${crumb.label}\" from Favorites"
            )
        }
    }

    fun openStorageAnalysis() {
        val candidate: Pair<Uri, String>? = currentTabState().activeRoot?.let { it.treeUri to it.displayName }
            ?: internalStorage.value?.rootDirectoryUri?.let { it to (internalStorage.value?.deviceDisplayName ?: "Internal Storage") }
            ?: _savedLocalRoots.value.firstOrNull()?.let { it.treeUri to it.displayName }
            ?: _savedOtgRoots.value.firstOrNull()?.let { it.treeUri to it.displayName }
        storageDiscoveryController.openStorageAnalysis(candidate)
    }

    fun closeStorageAnalysis() = storageDiscoveryController.closeStorageAnalysis()

    fun setAppMode(mode: AppMode) {
        prefsRepo.persistAppModeSync(mode)
        viewModelScope.launch { prefsRepo.setAppMode(mode) }
        if (mode == AppMode.SIMPLE) {
            when (_activeDestination.value) {
                AppDestination.DUAL_PANE -> {
                    _activeDestination.value = if (currentTabState().activeRoot != null) {
                        AppDestination.BROWSER
                    } else {
                        AppDestination.HOME
                    }
                }
                AppDestination.CLOUD_OTHER -> {
                    _activeDestination.value = AppDestination.HOME
                }
                else -> Unit
            }
        }
        emitMessage("Switched to ${mode.label}")
    }

    fun toggleAppMode() {
        val next = if (preferences.value.appMode == AppMode.SIMPLE) {
            AppMode.ADVANCED
        } else {
            AppMode.SIMPLE
        }
        setAppMode(next)
    }

    private fun ensureAnyRootActiveForBrowse(): Boolean {
        if (currentTabState().activeRoot != null) return true
        val internalUri = internalStorage.value?.rootDirectoryUri
        if (internalUri != null) {
            openDirectVolumeUri(
                uri = internalUri,
                displayName = internalStorage.value?.deviceDisplayName ?: "Internal Storage",
                tab = WorkspaceTab.LOCAL_STORAGE,
                isRemovable = false
            )
            return true
        }
        val savedLocal = _savedLocalRoots.value.firstOrNull()
        if (savedLocal != null) {
            jumpToSavedRoot(savedLocal, WorkspaceTab.LOCAL_STORAGE)
            return true
        }
        val savedOtg = _savedOtgRoots.value.firstOrNull()
        if (savedOtg != null) {
            jumpToSavedRoot(savedOtg, WorkspaceTab.OTG_DRIVE)
            return true
        }
        emitMessage("Enable Internal Storage access or mount a folder via SAF to browse.")
        return false
    }

    private fun openDirectVolumeUri(
        uri: Uri,
        displayName: String,
        tab: WorkspaceTab,
        isRemovable: Boolean
    ) {
        _activeTab.value = tab
        val root = SavedFolderRoot(
            treeUri = uri,
            uriString = uri.toString(),
            displayName = displayName,
            isRemovableUsb = isRemovable
        )
        openSavedRoot(root, tab)
    }

    fun selectTab(tab: WorkspaceTab) {
        if (_activeTab.value == tab) return
        _activeTab.value = tab
        clearSelection()
        _selectedCategory.value = FileCategory.ALL
        currentTabState().breadcrumbs.lastOrNull()?.uri?.let { refreshCapabilitiesFor(it) }
    }

    private suspend fun refreshSavedRootsForTab(tab: WorkspaceTab, uriStrings: Set<String>) {
        val resolved = uriStrings.mapNotNull { str ->
            val uri = str.toUri()
            if (volumeEngine.hasPersistedPermission(uri)) volumeEngine.resolveSavedRoot(uri) else null
        }.sortedBy { it.displayName.lowercase(Locale.US) }

        if (tab == WorkspaceTab.OTG_DRIVE) {
            _savedOtgRoots.value = resolved
            if (_otgTabState.value.activeRoot == null && resolved.isNotEmpty()) {
                openSavedRoot(resolved.first(), WorkspaceTab.OTG_DRIVE)
            }
        } else {
            _savedLocalRoots.value = resolved
            if (_localTabState.value.activeRoot == null && resolved.isNotEmpty()) {
                openSavedRoot(resolved.first(), WorkspaceTab.LOCAL_STORAGE)
            }
        }
    }

    fun onTreeUriGrantedForCurrentTab(treeUri: Uri) {
        val tab = _activeTab.value
        viewModelScope.launch {
            volumeEngine.takePersistablePermission(treeUri)
            prefsRepo.addSavedTreeUri(treeUri.toString(), isOtgSlot = tab == WorkspaceTab.OTG_DRIVE)
            val resolved = volumeEngine.resolveSavedRoot(treeUri)
            if (resolved != null) {
                openSavedRoot(resolved, tab)
                _activeDestination.value = AppDestination.BROWSER
                emitMessage("Mounted \"${resolved.displayName}\" in ${tab.label}")
            } else {
                emitMessage("Unable to mount selected directory.")
            }
        }
    }

    fun onExternalTransferDestinationPicked(destUri: Uri) {
        val pending = _pendingExternalTransfer.value ?: return
        _pendingExternalTransfer.value = null
        viewModelScope.launch {
            volumeEngine.takePersistablePermission(destUri)
            val targetTab = pending.saveAsOtherTab ?: _activeTab.value
            prefsRepo.addSavedTreeUri(destUri.toString(), isOtgSlot = targetTab == WorkspaceTab.OTG_DRIVE)
            val resolved = volumeEngine.resolveSavedRoot(destUri)
            if (resolved != null && pending.saveAsOtherTab != null) {
                openSavedRoot(resolved, pending.saveAsOtherTab)
            }
            if (pending.mode == TransferMode.ZIP_EXTRACT) {
                val zipItem = pending.items.firstOrNull() ?: return@launch
                executeZipExtract(zipItem, destUri)
            } else {
                executeTransfer(pending.items, destUri, pending.mode)
            }
        }
    }

    fun openSavedRoot(root: SavedFolderRoot, tab: WorkspaceTab = _activeTab.value) {
        val initialCrumb = BreadcrumbItem(root.displayName, root.treeUri)
        updateTabState(tab) {
            it.copy(
                activeRoot = root,
                breadcrumbs = listOf(initialCrumb),
                errorMessage = null
            )
        }
        if (tab == _activeTab.value) {
            clearSelection()
            _selectedCategory.value = FileCategory.ALL
        }
        loadDirectory(tab, root.treeUri)
        viewModelScope.launch {
            val usage = volumeEngine.queryStorageUsage(root.treeUri, root.displayName)
            updateTabState(tab) { it.copy(storageUsage = usage) }
        }
    }

    fun jumpToSavedRoot(root: SavedFolderRoot, targetTab: WorkspaceTab) {
        _activeTab.value = targetTab
        openSavedRoot(root, targetTab)
        _activeDestination.value = AppDestination.BROWSER
    }

    fun removeSavedRoot(root: SavedFolderRoot, tab: WorkspaceTab = _activeTab.value) {
        viewModelScope.launch {
            prefsRepo.removeSavedTreeUri(root.uriString, isOtgSlot = tab == WorkspaceTab.OTG_DRIVE)
            val tabFlow = if (tab == WorkspaceTab.OTG_DRIVE) _otgTabState else _localTabState
            if (tabFlow.value.activeRoot?.uriString == root.uriString) {
                tabFlow.value = TabBrowserState()
            }
            emitMessage("Unmounted \"${root.displayName}\"")
        }
    }

    fun openSubfolder(item: FileItem) {
        if (!item.isDirectory) return
        val tab = _activeTab.value
        val current = currentTabState()
        updateTabState(tab) {
            it.copy(breadcrumbs = current.breadcrumbs + BreadcrumbItem(item.name, item.uri), errorMessage = null)
        }
        clearSelection()
        loadDirectory(tab, item.uri)
    }

    fun navigateToBreadcrumb(index: Int) {
        val tab = _activeTab.value
        val crumbs = currentTabState().breadcrumbs
        if (index !in crumbs.indices) return
        val trimmed = crumbs.take(index + 1)
        updateTabState(tab) { it.copy(breadcrumbs = trimmed) }
        clearSelection()
        loadDirectory(tab, trimmed.last().uri)
    }

    fun handleBackNavigation(): Boolean {
        if (imageViewerState.value != null) {
            closeImageViewer()
            return true
        }
        if (textViewerState.value != null) {
            closeTextViewer()
            return true
        }
        if (_activeDestination.value == AppDestination.DUAL_PANE) {
            if (dualPaneController.handleBack()) return true
            _activeDestination.value = AppDestination.HOME
            return true
        }
        if (_isMultiSelectActive.value) {
            clearSelection()
            return true
        }
        if (_isSearchActive.value) {
            toggleSearch(false)
            return true
        }
        val crumbs = currentTabState().breadcrumbs
        if (crumbs.size > 1) {
            navigateToBreadcrumb(crumbs.lastIndex - 1)
            return true
        }
        if (_activeDestination.value == AppDestination.CATEGORY_BROWSER ||
            _activeDestination.value == AppDestination.CLOUD_OTHER ||
            _activeDestination.value == AppDestination.BROWSER ||
            _activeDestination.value == AppDestination.CLEAN_TOOLS ||
            _activeDestination.value == AppDestination.MEDIA_HUB ||
            _activeDestination.value == AppDestination.SETTINGS
        ) {
            _activeDestination.value = AppDestination.HOME
            return true
        }
        return false
    }

    fun refreshCurrentDirectory() {
        val tab = _activeTab.value
        val current = currentTabState()
        val uri = current.breadcrumbs.lastOrNull()?.uri ?: return
        loadDirectory(tab, uri)
        current.activeRoot?.let { root ->
            viewModelScope.launch {
                val usage = volumeEngine.queryStorageUsage(root.treeUri, root.displayName)
                updateTabState(tab) { it.copy(storageUsage = usage) }
            }
        }
    }

    private fun refreshTabIfMounted(tab: WorkspaceTab) {
        val state = if (tab == WorkspaceTab.OTG_DRIVE) _otgTabState.value else _localTabState.value
        val uri = state.breadcrumbs.lastOrNull()?.uri ?: return
        loadDirectory(tab, uri)
    }

    fun openRecentLocation(location: RecentLocation) {
        val uri = runCatching { location.uriString.toUri() }.getOrNull() ?: return
        val tab = if (location.isRemovableUsb) WorkspaceTab.OTG_DRIVE else WorkspaceTab.LOCAL_STORAGE
        openDirectVolumeUri(
            uri = uri,
            displayName = location.label,
            tab = tab,
            isRemovable = location.isRemovableUsb
        )
        _activeDestination.value = AppDestination.BROWSER
    }

    fun clearRecentLocations() {
        viewModelScope.launch {
            prefsRepo.clearRecentLocations()
            emitMessage("Recent location history cleared")
        }
    }

    fun dismissStorageRecoveryBanner() = storageDiscoveryController.clearRecoveryBanner()

    private fun loadDirectory(tab: WorkspaceTab, dirUri: Uri) {
        val job = viewModelScope.launch {
            updateTabState(tab) { it.copy(isLoading = true, errorMessage = null) }
            if (tab == _activeTab.value) {
                refreshCapabilitiesFor(dirUri)
            }
            val listing = volumeEngine.listFiles(dirUri)
            coroutineContext.ensureActive()
            listing.fold(
                onSuccess = { list ->
                    updateTabState(tab) { it.copy(rawEntries = list, isLoading = false, errorMessage = null) }
                    if (tab == _activeTab.value) {
                        storageDiscoveryController.clearRecoveryBanner()
                    }
                    val stateForTab = if (tab == WorkspaceTab.OTG_DRIVE) _otgTabState.value else _localTabState.value
                    val label = stateForTab.breadcrumbs.lastOrNull()?.label
                        ?: stateForTab.activeRoot?.displayName
                        ?: "Folder"
                    prefsRepo.recordRecentLocation(
                        label = label,
                        uriString = dirUri.toString(),
                        isRemovableUsb = tab == WorkspaceTab.OTG_DRIVE
                    )
                },
                onFailure = { err ->
                    val explained = storageCoordinator.explainStorageError(err, dirUri.toString())
                    updateTabState(tab) {
                        it.copy(
                            rawEntries = emptyList(),
                            isLoading = false,
                            errorMessage = explained
                        )
                    }
                    if (tab == _activeTab.value) {
                        val isPermissionOrDisconnect = err is SecurityException ||
                            explained.contains("permission", ignoreCase = true) ||
                            explained.contains("unplugged", ignoreCase = true) ||
                            explained.contains("disconnected", ignoreCase = true) ||
                            explained.contains("unmounted", ignoreCase = true)
                        if (isPermissionOrDisconnect) {
                            storageDiscoveryController.showAccessLostBanner(
                                explained = explained,
                                isOtgTab = tab == WorkspaceTab.OTG_DRIVE
                            )
                        }
                    }
                }
            )
        }
        if (tab == WorkspaceTab.OTG_DRIVE) {
            otgLoadJob?.cancel()
            otgLoadJob = job
        } else {
            localLoadJob?.cancel()
            localLoadJob = job
        }
    }

    private fun refreshCapabilitiesFor(dirUri: Uri) {
        capabilitiesJob?.cancel()
        capabilitiesJob = viewModelScope.launch {
            val caps = runCatching { volumeEngine.detectCapabilities(dirUri) }.getOrNull()
            val allRoots = _savedOtgRoots.value + _savedLocalRoots.value
            val hasPhysicalUsb = usbDevices.value.isNotEmpty()
            val route = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    writeRouteResolver.describeRouteBadge(
                        currentUri = dirUri,
                        savedRoots = allRoots,
                        hasPhysicalUsbAttached = hasPhysicalUsb
                    )
                }.getOrDefault(WriteRouteKind.DIRECT_FILE_PATH)
            }
            if (currentTabState().breadcrumbs.lastOrNull()?.uri == dirUri) {
                _activeCapabilities.value = caps
                _activeWriteRouteKind.value = route
            }
        }
    }

    /**
     * Resolves [destinationUri] through [WriteRouteResolver]. Returns the effective writable [Uri]
     * (auto-routed to SAF or USB OTG if needed), or displays the recovery dialog and returns `null`.
     */
    private fun resolveCurrentWritableDirUri(): Uri? {
        val rawUri = currentTabState().breadcrumbs.lastOrNull()?.uri
            ?: currentTabState().activeRoot?.treeUri
            ?: return resolveFallbackOutputDirUri("BladeRunner_Extracted")
        return resolveWritableDestinationUri(rawUri)
    }

    private fun resolveFallbackOutputDirUri(subFolderName: String): Uri? {
        val app = getApplication<Application>()
        val publicDownloads = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()
        val candidate = if (publicDownloads != null && (publicDownloads.exists() || publicDownloads.mkdirs()) && publicDownloads.canWrite()) {
            File(publicDownloads, subFolderName)
        } else {
            val appBase = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: app.filesDir
            File(appBase, subFolderName)
        }
        return runCatching {
            if (!candidate.exists()) candidate.mkdirs()
            if (candidate.exists() && candidate.isDirectory && candidate.canWrite()) {
                Uri.fromFile(candidate)
            } else {
                null
            }
        }.getOrNull()
    }

    fun resolveFileItemFromContentUri(uri: Uri): FileItem {
        val app = getApplication<Application>()
        var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "Selected File"
        var sizeBytes = 0L
        runCatching {
            app.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) displayName = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                }
            }
        }
        val mime = runCatching { app.contentResolver.getType(uri) }.getOrNull() ?: "*/*"
        return FileItem(
            uri = uri,
            uriString = uri.toString(),
            name = displayName,
            mimeType = mime,
            sizeBytes = sizeBytes,
            lastModifiedMs = System.currentTimeMillis(),
            isDirectory = false,
            category = com.example.data.FileFormatting.classifyCategory(displayName, mime, false),
            canRead = true,
            canWrite = false
        )
    }

    fun openExternalArchiveUri(uri: Uri) {
        val item = resolveFileItemFromContentUri(uri)
        openArchiveBrowser(item)
    }

    fun convertPickedUrisToXapk(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val items = uris.map { resolveFileItemFromContentUri(it) }
        convertApksToXapk(items)
    }

    fun convertPickedXapkUriToApks(uri: Uri) {
        val item = resolveFileItemFromContentUri(uri)
        convertXapkToApks(item)
    }

    private fun resolveWritableDestinationUri(destinationUri: Uri): Uri? {
        val allRoots = _savedOtgRoots.value + _savedLocalRoots.value
        val resolution = writeRouteResolver.resolveForUri(
            destinationUri = destinationUri,
            savedRoots = allRoots,
            hasPhysicalUsbAttached = usbDevices.value.isNotEmpty()
        )
        return when (resolution) {
            is WriteRouteResolution.Resolved -> resolution.effectiveUri ?: destinationUri
            is WriteRouteResolution.NeedsUserAction,
            is WriteRouteResolution.BlockedReadOnly -> {
                _pendingWriteRoutePrompt.value = resolution
                null
            }
        }
    }

    // Search, Filter & Multi-Select
    fun toggleSearch(active: Boolean) {
        _isSearchActive.value = active
        if (!active) _searchQuery.value = ""
    }

    fun updateSearchQuery(q: String) {
        _searchQuery.value = q
    }

    fun selectCategory(category: FileCategory) {
        _selectedCategory.value = category
    }

    fun toggleItemSelection(item: FileItem) {
        val next = if (item.uriString in _selectedUris.value) {
            _selectedUris.value - item.uriString
        } else {
            _selectedUris.value + item.uriString
        }
        _selectedUris.value = next
        _isMultiSelectActive.value = next.isNotEmpty()
    }

    fun toggleSelectAll() {
        val visible = browserState.value.items.map { it.uriString }.toSet()
        val allSelected = visible.isNotEmpty() && _selectedUris.value.containsAll(visible)
        val next = if (allSelected) emptySet() else visible
        _selectedUris.value = next
        _isMultiSelectActive.value = next.isNotEmpty()
    }

    fun invertSelection() {
        val visible = browserState.value.items.map { it.uriString }.toSet()
        val inverted = visible - _selectedUris.value
        _selectedUris.value = inverted
        _isMultiSelectActive.value = inverted.isNotEmpty()
    }

    fun clearSelection() {
        _selectedUris.value = emptySet()
        _isMultiSelectActive.value = false
    }

    fun getSelectedItems(): List<FileItem> {
        val sel = _selectedUris.value
        return browserState.value.items.filter { it.uriString in sel }
    }

    private fun ensureCurrentDirWritable(): Boolean {
        if (_activeCapabilities.value?.canWrite == false) {
            emitMessage("This volume is read-only — write actions are disabled")
            return false
        }
        return true
    }

    private fun currentLocationLabel(): String {
        return when (_activeDestination.value) {
            AppDestination.CATEGORY_BROWSER -> _categoryBrowserState.value.kind.label
            AppDestination.DUAL_PANE -> dualPaneState.value.slot(dualPaneState.value.activeSide).currentLabel
            else -> currentTabState().breadcrumbs.lastOrNull()?.label
                ?: currentTabState().activeRoot?.displayName
                ?: "Storage"
        }
    }

    private fun refreshAfterMutation() {
        refreshTabIfMounted(WorkspaceTab.OTG_DRIVE)
        refreshTabIfMounted(WorkspaceTab.LOCAL_STORAGE)
        dualPaneController.refreshBothIfMounted()
        if (_activeDestination.value == AppDestination.CATEGORY_BROWSER) {
            refreshActiveCategory()
        }
        refreshBrowseOverview()
    }

    fun copyToClipboard(items: List<FileItem>, sourceLabel: String = currentLocationLabel()) {
        if (items.isEmpty()) return
        _clipboardState.value = FileClipboardState(
            items = items,
            mode = TransferMode.COPY,
            sourceLabel = sourceLabel
        )
        clearSelection()
        emitMessage("Copied ${items.size} item(s) — open any folder and tap Paste Here")
    }

    fun cutToClipboard(items: List<FileItem>, sourceLabel: String = currentLocationLabel()) {
        if (items.isEmpty()) return
        _clipboardState.value = FileClipboardState(
            items = items,
            mode = TransferMode.MOVE,
            sourceLabel = sourceLabel
        )
        clearSelection()
        emitMessage("Cut ${items.size} item(s) — open destination folder and tap Paste Here")
    }

    fun clearClipboard() {
        _clipboardState.value = null
    }

    fun pasteClipboardToCurrentDir() {
        val clip = _clipboardState.value ?: return
        val rawDestUri = currentTabState().breadcrumbs.lastOrNull()?.uri ?: currentTabState().activeRoot?.treeUri
        if (rawDestUri == null) {
            emitMessage("Open a destination folder first to paste.")
            return
        }
        val destUri = resolveWritableDestinationUri(rawDestUri) ?: return
        if (clip.mode == TransferMode.MOVE) {
            _clipboardState.value = null
        }
        executeTransfer(clip.items, destUri, clip.mode)
    }

    fun pasteClipboardInDualPane(side: PaneSide) {
        val clip = _clipboardState.value ?: return
        val enqueued = dualPaneController.pasteInto(side, clip.items, clip.mode)
        if (enqueued && clip.mode == TransferMode.MOVE) {
            _clipboardState.value = null
        }
    }

    // Create / Rename / Batch Rename / Delete
    fun createNewFolder(name: String) {
        val rawUri = currentTabState().breadcrumbs.lastOrNull()?.uri ?: return
        val uri = resolveWritableDestinationUri(rawUri) ?: return
        viewModelScope.launch {
            volumeEngine.createDirectory(uri, name).fold(
                onSuccess = { created ->
                    emitMessage("Created folder \"$created\"")
                    refreshAfterMutation()
                },
                onFailure = { emitMessage(StorageDiagnosticMapper.classify(it, name).userMessage) }
            )
        }
    }

    fun createNewTextFile(name: String, content: String) {
        val rawUri = currentTabState().breadcrumbs.lastOrNull()?.uri ?: return
        val uri = resolveWritableDestinationUri(rawUri) ?: return
        viewModelScope.launch {
            volumeEngine.createFile(uri, name, content).fold(
                onSuccess = { created ->
                    emitMessage("Created \"$created\"")
                    refreshAfterMutation()
                },
                onFailure = { emitMessage(StorageDiagnosticMapper.classify(it, name).userMessage) }
            )
        }
    }

    /**
     * Converts a single `.apk` (or multi-selected split `.apk` + `.obb` items) into a `.xapk` bundle,
     * OR extracts an `.xapk` / `.apks` / `.apkm` bundle into standalone `.apk` file(s) in the active folder.
     */
    fun convertApkOrXapkItem(item: FileItem) {
        if (ApkXapkConverterEngine.isXapkBundleFile(item.name)) {
            convertXapkToApks(item)
        } else if (ApkXapkConverterEngine.isApkFile(item.name)) {
            convertApksToXapk(listOf(item))
        } else {
            emitMessage("Select an .apk, .xapk, .apks, or .apkm file to convert.")
        }
    }

    fun convertApksToXapk(items: List<FileItem>, customOutputName: String? = null) {
        val rawDest = currentTabState().breadcrumbs.lastOrNull()?.uri
            ?: currentTabState().activeRoot?.treeUri
            ?: resolveFallbackOutputDirUri("BladeRunner_Converted")
        if (rawDest == null) {
            emitMessage("Unable to find a writable destination folder — open Storage or grant Downloads access.")
            return
        }
        val destUri = resolveWritableDestinationUri(rawDest) ?: return
        apkConversionJob?.cancel()
        var currentJob: Job? = null
        currentJob = viewModelScope.launch {
            try {
                _apkConversionProgress.value = TransferProgressState(
                    isActive = true,
                    mode = TransferMode.ZIP_COMPRESS,
                    currentFileName = "Preparing ${items.size} APK file(s)…",
                    totalFiles = items.size
                )
                apkXapkConverter.convertApksToXapk(
                    sourceItems = items,
                    outputDirUri = destUri,
                    rawOutputName = customOutputName,
                    onProgress = { _apkConversionProgress.value = it }
                ).fold(
                    onSuccess = { result ->
                        clearSelection()
                        emitMessage(result.summary)
                        refreshAfterMutation()
                    },
                    onFailure = { err ->
                        if (err is CancellationException) {
                            emitMessage("XAPK packaging cancelled")
                        } else {
                            emitMessage(StorageDiagnosticMapper.classify(err, "XAPK export").userMessage)
                        }
                    }
                )
            } finally {
                if (apkConversionJob === currentJob) {
                    _apkConversionProgress.value = null
                }
            }
        }
        apkConversionJob = currentJob
    }

    fun convertXapkToApks(xapkItem: FileItem) {
        val rawDest = currentTabState().breadcrumbs.lastOrNull()?.uri
            ?: currentTabState().activeRoot?.treeUri
            ?: resolveFallbackOutputDirUri("BladeRunner_Converted")
        if (rawDest == null) {
            emitMessage("Unable to find a writable destination folder — open Storage or grant Downloads access.")
            return
        }
        val destUri = resolveWritableDestinationUri(rawDest) ?: return
        apkConversionJob?.cancel()
        var currentJob: Job? = null
        currentJob = viewModelScope.launch {
            try {
                _apkConversionProgress.value = TransferProgressState(
                    isActive = true,
                    mode = TransferMode.ZIP_EXTRACT,
                    currentFileName = "Extracting ${xapkItem.name}…",
                    totalFiles = 1
                )
                apkXapkConverter.convertXapkToApks(
                    xapkItem = xapkItem,
                    outputDirUri = destUri,
                    onProgress = { _apkConversionProgress.value = it }
                ).fold(
                    onSuccess = { result ->
                        clearSelection()
                        emitMessage(result.summary)
                        refreshAfterMutation()
                    },
                    onFailure = { err ->
                        if (err is CancellationException) {
                            emitMessage("XAPK extraction cancelled")
                        } else {
                            emitMessage(StorageDiagnosticMapper.classify(err, xapkItem.name).userMessage)
                        }
                    }
                )
            } finally {
                if (apkConversionJob === currentJob) {
                    _apkConversionProgress.value = null
                }
            }
        }
        apkConversionJob = currentJob
    }

    fun renameItem(item: FileItem, newName: String) {
        if (_activeDestination.value == AppDestination.BROWSER && !ensureCurrentDirWritable()) return
        viewModelScope.launch {
            volumeEngine.rename(item.uri, newName).fold(
                onSuccess = {
                    emitMessage("Renamed to \"$newName\"")
                    clearSelection()
                    refreshAfterMutation()
                },
                onFailure = { emitMessage(storageCoordinator.explainStorageError(it, item.uriString)) }
            )
        }
    }

    fun batchRenameItems(items: List<FileItem>, prefix: String, suffix: String, appendCounter: Boolean) {
        batchRenameWithRule(
            items = items,
            rule = BatchRenameRule(
                prefix = prefix,
                suffix = suffix,
                appendCounter = appendCounter
            )
        )
    }

    fun batchRenameWithRule(items: List<FileItem>, rule: BatchRenameRule) {
        if (!ensureCurrentDirWritable()) return
        val existingSiblings = browserState.value.items.map { it.name }.toSet()
        val plan = BatchRenamePlanner.buildPlan(
            inputs = items.map { BatchRenameEntryInput(it.uriString, it.name, it.isDirectory) },
            rule = rule,
            existingSiblingNames = existingSiblings
        )
        if (plan.regexError != null) {
            emitMessage(plan.regexError)
            return
        }
        if (plan.collisionNames.isNotEmpty()) {
            emitMessage("Blocked rename: duplicate target name (${plan.collisionNames.first()})")
            return
        }
        val byId = items.associateBy { it.uriString }
        viewModelScope.launch {
            var renamed = 0
            var failed = 0
            for (entry in plan.items) {
                if (!entry.changed) continue
                val fileItem = byId[entry.id] ?: continue
                val ok = volumeEngine.rename(fileItem.uri, entry.targetName).getOrDefault(false)
                if (ok) renamed++ else failed++
            }
            emitMessage(
                if (failed > 0) "Batch renamed $renamed item(s) ($failed failed)"
                else "Batch renamed $renamed item(s)"
            )
            clearSelection()
            refreshAfterMutation()
        }
    }

    fun deleteItems(items: List<FileItem>) {
        if (items.isEmpty()) return
        if (_activeDestination.value == AppDestination.BROWSER && !ensureCurrentDirWritable()) return
        val useRecycleBin = preferences.value.recycleBinEnabled
        viewModelScope.launch {
            val localTrashCandidates = if (useRecycleBin) {
                items.filter { it.uriString.startsWith("file://") }
            } else emptyList()
            val directDeleteItems = if (localTrashCandidates.isEmpty()) {
                items
            } else {
                val trashUris = localTrashCandidates.map { it.uriString }.toSet()
                items.filterNot { it.uriString in trashUris }
            }

            var movedToTrashCount = 0
            val trashFailedFallback = mutableListOf<FileItem>()
            if (localTrashCandidates.isNotEmpty()) {
                val recycleBin = com.example.data.tools.RecycleBinEngine(appContext)
                for (item in localTrashCandidates) {
                    val path = item.uri.path
                    val localFile = path?.let { java.io.File(it) }
                    if (localFile != null && localFile.exists()) {
                        val moved = recycleBin.moveLocalFileToTrash(localFile)
                        if (moved.isSuccess) movedToTrashCount++ else trashFailedFallback.add(item)
                    } else {
                        trashFailedFallback.add(item)
                    }
                }
            }

            val remainingToDelete = directDeleteItems + trashFailedFallback
            var directDeletedCount = 0
            var failureError: Throwable? = null
            if (remainingToDelete.isNotEmpty()) {
                volumeEngine.delete(remainingToDelete).fold(
                    onSuccess = { count -> directDeletedCount = count },
                    onFailure = { err -> failureError = err }
                )
            }

            when {
                failureError != null && movedToTrashCount == 0 && directDeletedCount == 0 -> {
                    emitMessage(storageCoordinator.explainStorageError(failureError))
                }
                failureError != null && (movedToTrashCount > 0 || directDeletedCount > 0) -> {
                    emitMessage("Partially deleted (${movedToTrashCount + directDeletedCount}/${items.size}): ${storageCoordinator.explainStorageError(failureError)}")
                    clearSelection()
                    refreshAfterMutation()
                }
                movedToTrashCount > 0 && directDeletedCount > 0 -> {
                    emitMessage("Moved $movedToTrashCount item(s) to Recycle Bin & deleted $directDeletedCount item(s)")
                    clearSelection()
                    refreshAfterMutation()
                }
                movedToTrashCount > 0 -> {
                    emitMessage("Moved $movedToTrashCount item(s) to Recycle Bin (recoverable in Clean & Tools)")
                    clearSelection()
                    refreshAfterMutation()
                }
                else -> {
                    emitMessage("Deleted $directDeletedCount item(s)")
                    clearSelection()
                    refreshAfterMutation()
                }
            }
        }
    }

    // Cross-Tab Transfer ("Send to OTG" / "Send to Local")
    fun sendItemsToOtherTab(
        items: List<FileItem>,
        mode: TransferMode = TransferMode.COPY,
        onNeedPickOtherTabFolder: () -> Unit
    ) {
        val otherTab = if (_activeTab.value == WorkspaceTab.OTG_DRIVE) {
            WorkspaceTab.LOCAL_STORAGE
        } else {
            WorkspaceTab.OTG_DRIVE
        }
        val otherState = if (otherTab == WorkspaceTab.OTG_DRIVE) _otgTabState.value else _localTabState.value
        val otherDestUri = otherState.breadcrumbs.lastOrNull()?.uri ?: otherState.activeRoot?.treeUri

        if (otherDestUri != null) {
            executeTransfer(items, otherDestUri, mode)
        } else {
            _pendingExternalTransfer.value = PendingExternalTransfer(
                items = items,
                mode = mode,
                saveAsOtherTab = otherTab
            )
            onNeedPickOtherTabFolder()
        }
    }

    fun stageExternalDestinationPicker(items: List<FileItem>, mode: TransferMode) {
        _pendingExternalTransfer.value = PendingExternalTransfer(items = items, mode = mode)
    }

    fun startTransferToUri(items: List<FileItem>, destUri: Uri, mode: TransferMode) {
        if (mode == TransferMode.ZIP_EXTRACT) {
            items.firstOrNull()?.let { executeZipExtract(it, destUri) }
        } else {
            executeTransfer(items, destUri, mode)
        }
    }

    private fun executeTransfer(items: List<FileItem>, destUri: Uri, mode: TransferMode) {
        if (items.isEmpty()) return
        val effectiveDestUri = resolveWritableDestinationUri(destUri) ?: return
        clearSelection()
        val prefs = preferences.value
        val destLabel = resolveDestinationLabel(effectiveDestUri)
        transferEngine.enqueue(
            TransferRequest(
                items = items,
                destinationDirUri = effectiveDestUri,
                destinationLabel = destLabel,
                mode = mode,
                conflictPolicy = prefs.conflictPolicy,
                verifySha256 = prefs.verifyTransfersSha256
            )
        )
    }

    private fun resolveDestinationLabel(destUri: Uri): String {
        val uriStr = destUri.toString()
        val otgMatch = _otgTabState.value.breadcrumbs.lastOrNull { it.uri.toString() == uriStr }?.label
            ?: _savedOtgRoots.value.firstOrNull { it.uriString == uriStr }?.displayName
        if (otgMatch != null) return otgMatch
        val localMatch = _localTabState.value.breadcrumbs.lastOrNull { it.uri.toString() == uriStr }?.label
            ?: _savedLocalRoots.value.firstOrNull { it.uriString == uriStr }?.displayName
        if (localMatch != null) return localMatch
        return destUri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')?.ifBlank { null }
            ?: "Destination"
    }

    fun togglePauseActiveTransfer() {
        transferEngine.togglePauseActive()
    }

    fun resolveTransferConflict(resolution: ConflictResolution) {
        transferEngine.resolveConflict(resolution)
    }

    fun cancelOrRemoveTransferJob(jobId: String) {
        transferEngine.cancelOrRemoveJob(jobId)
    }

    fun retryTransferJob(jobId: String) {
        if (!transferEngine.retryJob(jobId)) {
            emitMessage("This transfer cannot be retried automatically.")
        }
    }

    fun clearFinishedTransferJobs() {
        transferEngine.clearFinishedJobs()
    }

    fun clearTransferHistory() {
        viewModelScope.launch {
            prefsRepo.clearTransferHistory()
            emitMessage("Transfer history cleared")
        }
    }

    fun setVerifyTransfersSha256(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setVerifyTransfersSha256(enabled)
        }
    }

    fun setConflictPolicy(policy: ConflictPolicy) {
        viewModelScope.launch {
            prefsRepo.setConflictPolicy(policy)
        }
    }

    // Pure-Kotlin Multi-Format Archive Suite (delegated to ArchiveBrowserController)
    fun openArchiveBrowser(item: FileItem) = archiveController.openArchiveBrowser(item)
    fun closeArchiveBrowser() = archiveController.closeArchiveBrowser()
    fun toggleArchiveEntrySelection(entryPath: String) = archiveController.toggleEntrySelection(entryPath)
    fun selectAllArchiveEntries() = archiveController.selectAllEntries()
    fun clearArchiveEntrySelection() = archiveController.clearEntrySelection()
    fun testOpenArchiveIntegrity() = archiveController.testOpenArchiveIntegrity()
    fun extractFromArchiveBrowser(
        extractIntoSubfolder: Boolean,
        selectedOnly: Boolean,
        password: CharArray? = null
    ) = archiveController.extractFromArchiveBrowser(extractIntoSubfolder, selectedOnly, password)

    fun createArchive(
        items: List<FileItem>,
        archiveName: String,
        format: ArchiveFormat = ArchiveFormat.ZIP,
        compressionLevel: CompressionLevel = CompressionLevel.NORMAL
    ) = archiveController.createArchive(items, archiveName, format, compressionLevel)

    fun compressSelectedToZip(items: List<FileItem>, archiveName: String) =
        archiveController.createArchive(items, archiveName, ArchiveFormat.ZIP, CompressionLevel.NORMAL)

    fun extractZipToCurrentFolder(zipItem: FileItem) = archiveController.extractZipToCurrentFolder(zipItem)

    private fun executeZipExtract(zipItem: FileItem, destUri: Uri) =
        archiveController.executeZipExtract(zipItem, destUri)

    fun cancelActiveTransfer() {
        if (transferEngine.hasActiveTransfer()) {
            transferEngine.cancelActive("Cancelled by user")
        }
        archiveController.cancelActiveOperation("Cancelled by user")
        utilitiesController.cancelActiveOperation("Cancelled by user")
        apkConversionJob?.cancel(CancellationException("Cancelled by user"))
        _apkConversionProgress.value = null
    }

    // Inspector, Viewers, Recursive Search, Duplicate Finder & Split/Join (delegated to FileUtilitiesController)
    private fun resolveActiveScanRoot(): Pair<Uri, String>? {
        return currentTabState().breadcrumbs.lastOrNull()?.let { it.uri to it.label }
            ?: currentTabState().activeRoot?.let { it.treeUri to it.displayName }
            ?: internalStorage.value?.rootDirectoryUri?.let { it to (internalStorage.value?.deviceDisplayName ?: "Internal Storage") }
            ?: _savedLocalRoots.value.firstOrNull()?.let { it.treeUri to it.displayName }
            ?: _savedOtgRoots.value.firstOrNull()?.let { it.treeUri to it.displayName }
    }

    fun openInspector(item: FileItem) = utilitiesController.openInspector(item)
    fun closeInspector() = utilitiesController.closeInspector()
    fun computeInspectorHashes() = utilitiesController.computeInspectorHashes()
    fun calculateInspectorFolderSize() = utilitiesController.calculateInspectorFolderSize()
    fun loadInspectorPdfPage(pageIndex: Int) = utilitiesController.loadInspectorPdfPage(pageIndex)
    fun stripInspectorExifMetadata() = utilitiesController.stripInspectorExifMetadata()
    fun exportInspectorChecksumSidecar(format: ChecksumSidecarFormat) =
        utilitiesController.exportInspectorChecksumSidecar(format)

    fun openTextViewer(item: FileItem, encoding: TextEncoding = TextEncoding.UTF_8) =
        utilitiesController.openTextViewer(item, encoding)
    fun changeTextViewerEncoding(encoding: TextEncoding) = utilitiesController.changeTextViewerEncoding(encoding)
    fun saveTextViewerContent(newContent: String) = utilitiesController.saveTextViewerContent(newContent)
    fun closeTextViewer() = utilitiesController.closeTextViewer()

    fun openImageViewer(item: FileItem) = utilitiesController.openImageViewer(item)
    fun navigateImageViewerSibling(delta: Int) = utilitiesController.navigateImageViewerSibling(delta)
    fun closeImageViewer() = utilitiesController.closeImageViewer()

    fun openRecursiveSearch() = utilitiesController.openRecursiveSearch()
    fun runRecursiveSearch(spec: SearchQuerySpec) = utilitiesController.runRecursiveSearch(spec)
    fun cancelRecursiveSearch() = utilitiesController.cancelRecursiveSearch()
    fun closeRecursiveSearch() = utilitiesController.closeRecursiveSearch()

    fun openDuplicateFinder() = utilitiesController.openDuplicateFinder()
    fun closeDuplicateFinder() = utilitiesController.closeDuplicateFinder()

    fun findSiblingSplitParts(item: FileItem): List<FileItem> = utilitiesController.findSiblingSplitParts(item)
    fun splitFile(item: FileItem, chunkSizeBytes: Long) = utilitiesController.splitFile(item, chunkSizeBytes)
    fun joinSplitParts(parts: List<FileItem>, outputName: String) = utilitiesController.joinSplitParts(parts, outputName)

    fun buildOpenExternalIntent(item: FileItem): Intent = volumeEngine.buildOpenFileIntent(item)

    fun buildShareExternalIntent(item: FileItem): Intent = volumeEngine.buildShareFileIntent(item)

    fun openStreamForUri(uri: Uri): java.io.InputStream? = storageRegistry.router.openInputStream(uri)

    fun saveTextCopyToCurrentDir(fileName: String, content: String, encoding: TextEncoding) {
        val currentDir = currentTabState().breadcrumbs.lastOrNull()?.uri ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val safeName = com.example.data.FileFormatting.sanitizeName(fileName)
            val bytes = content.toByteArray(encoding.charset)
            val result = com.example.data.storage.StorageSafetyHelpers.runSuspendCatching {
                when (currentDir.scheme) {
                    "file" -> {
                        val dir = File(currentDir.path ?: throw java.io.IOException("Invalid destination folder."))
                        val target = com.example.data.storage.StorageSafetyHelpers.resolveUniqueLocalFile(dir, safeName)
                        TextDocumentIO.saveLocalFileAtomically(target, bytes)
                        target.name
                    }
                    UsbBlockStorageEngine.USB_SCHEME -> {
                        storageRegistry.router.usbEngine.writeStreamToUsb(
                            parentDirUri = currentDir,
                            fileName = safeName,
                            inputStream = ByteArrayInputStream(bytes),
                            expectedSizeBytes = bytes.size.toLong()
                        )
                        safeName
                    }
                    else -> {
                        val appCtx = getApplication<Application>()
                        val parentDoc = com.example.data.storage.StorageSafetyHelpers.resolveSafDocument(appCtx, currentDir)
                            ?: throw java.io.IOException("Destination folder is no longer accessible.")
                        val created = parentDoc.createFile("text/plain", safeName)
                            ?: throw java.io.IOException("Unable to create \"$safeName\" in folder.")
                        try {
                            com.example.data.storage.StorageSafetyHelpers
                                .openSafOutputStreamSafe(appCtx.contentResolver, created.uri)
                                .use { handle ->
                                    handle.outputStream.write(bytes)
                                    handle.syncAndFlush()
                                }
                            created.name ?: safeName
                        } catch (t: Throwable) {
                            runCatching { created.delete() }
                            throw t
                        }
                    }
                }
            }
            result.onSuccess { savedName ->
                refreshCurrentDirectory()
                emitMessage("Saved copy \"$savedName\" (${encoding.label})")
            }.onFailure {
                emitMessage("Save As failed: ${storageCoordinator.explainStorageError(it)}")
            }
        }
    }

    suspend fun exportTempFileToFirstMountedUsb(fileName: String, tempFile: java.io.File): Boolean {
        val usbPartition = mountedUsbPartitions.value.firstOrNull { !it.isReadOnly } ?: return false
        return runCatching {
            tempFile.inputStream().use { input ->
                storageRegistry.router.usbEngine.writeStreamToUsb(
                    parentDirUri = usbPartition.rootUri,
                    fileName = fileName,
                    inputStream = input,
                    expectedSizeBytes = tempFile.length()
                )
            }
            true
        }.getOrDefault(false)
    }

    suspend fun loadThumbnail(uri: Uri, targetPx: Int = 160): Bitmap? =
        volumeEngine.loadDownsampledBitmap(uri, targetPx = targetPx, useCache = true)

    // Preferences
    fun toggleViewMode() {
        val next = if (preferences.value.viewMode == ViewMode.LIST) ViewMode.GRID else ViewMode.LIST
        viewModelScope.launch { prefsRepo.setViewMode(next) }
    }

    fun toggleShowHiddenFiles() {
        val next = !preferences.value.showHiddenFiles
        viewModelScope.launch { prefsRepo.setShowHiddenFiles(next) }
        emitMessage(if (next) "Showing hidden dotfiles (.*)" else "Hidden dotfiles concealed")
    }

    fun updateSort(field: SortField, direction: SortDirection, foldersFirst: Boolean) {
        viewModelScope.launch { prefsRepo.setSortConfig(field, direction, foldersFirst) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { prefsRepo.setThemeMode(mode) }
    }

    fun setAppearanceMode(mode: AppearanceMode) {
        prefsRepo.persistAppearanceModeSync(mode)
        viewModelScope.launch { prefsRepo.setAppearanceMode(mode) }
        emitMessage("Theme: ${mode.label}")
    }

    fun cycleThemeMode() {
        val next = preferences.value.themeMode.next()
        viewModelScope.launch { prefsRepo.setThemeMode(next) }
        emitMessage("Theme: ${next.label}")
    }

    fun allSavedRoots(): List<SavedFolderRoot> =
        (_savedOtgRoots.value + _savedLocalRoots.value + _savedCloudRoots.value).distinctBy { it.uriString }

    private fun currentTabState(): TabBrowserState =
        if (_activeTab.value == WorkspaceTab.OTG_DRIVE) _otgTabState.value else _localTabState.value

    private fun updateTabState(tab: WorkspaceTab, block: (TabBrowserState) -> TabBrowserState) {
        if (tab == WorkspaceTab.OTG_DRIVE) _otgTabState.update(block)
        else _localTabState.update(block)
    }

    private fun emitMessage(message: String) {
        _snackbarEvents.tryEmit(message)
    }

    private data class FilterBundle(
        val searchQuery: String,
        val isSearchActive: Boolean,
        val selectedCategory: FileCategory,
        val selectedUris: Set<String>,
        val isMultiSelectActive: Boolean
    )
}

package com.example

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.AppMode
import com.example.data.AppModeCapabilities
import com.example.data.FileCategory
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.TransferMode
import com.example.data.UnifiedNode
import com.example.data.WorkspaceTab
import com.example.data.toUnifiedNode
import com.example.ui.AppDestination
import com.example.ui.FileManagerViewModel
import com.example.ui.SuperAppSuiteViewModel
import com.example.ui.archive.ArchiveBrowserSheet
import com.example.ui.archive.CreateArchiveDialog
import com.example.ui.browser.FileInspectorDialog
import com.example.ui.browser.RecentLocationsSheet
import com.example.ui.browser.SortBottomSheet
import com.example.ui.components.BatchRenameDialog
import com.example.ui.components.BuiltInImageViewerDialog
import com.example.ui.components.ClipboardPasteBar
import com.example.ui.components.CreateFolderOrTextDialog
import com.example.ui.components.DeleteConfirmDialog
import com.example.ui.components.DestinationFolderSheet
import com.example.ui.components.MultiSelectBottomActionBar
import com.example.ui.components.RenameItemDialog
import com.example.ui.components.SavedMountsSheet
import com.example.ui.components.StorageAccessExplanationDialog
import com.example.ui.components.TransferProgressDialog
import com.example.ui.components.WriteRouteRecoveryDialog
import com.example.data.storage.WriteRouteKind
import com.example.data.storage.WriteRouteResolver
import com.example.ui.diagnostics.OtgHealthCheckSheet
import com.example.ui.dualpane.DirectoryCompareSyncSheet
import com.example.ui.dualpane.DualPaneScreen
import com.example.ui.dualpane.PaneSide
import com.example.data.storage.BrowseCategoryKind
import com.example.ui.cloud.CloudStorageScreen
import com.example.ui.home.CategoryExplorerScreen
import com.example.ui.home.HomeDashboardScreen
import com.example.ui.home.StorageAnalysisSheet
import com.example.ui.media.AudioEqualizerSheet
import com.example.ui.media.AudioMiniPlayerBar
import com.example.ui.media.MediaHubFilter
import com.example.ui.media.MediaHubScreen
import com.example.ui.media.UniversalAudioPlayerSheet
import com.example.ui.media.UniversalVideoPlayerOverlay
import com.example.ui.office.OfflineOfficeReaderOverlay
import com.example.ui.office.ProTextAndCsvEditorOverlay
import com.example.ui.settings.AppearanceSettingsSheet
import com.example.ui.settings.SuperSettingsCallbacks
import com.example.ui.settings.SuperSettingsScreen
import com.example.ui.shell.AppAdaptiveNavigationBar
import com.example.ui.shell.AppAdaptiveNavigationRail
import com.example.ui.shell.AppTopAppBar
import com.example.ui.shell.BrowserWorkspaceSection
import com.example.ui.theme.BladeRunnerOtgTheme
import com.example.ui.theme.CyberAmbientBackdrop
import com.example.ui.tools.AppManagerSheet
import com.example.ui.tools.CleanAndToolsScreen
import com.example.ui.tools.RecycleBinSheet
import com.example.ui.tools.SafeVaultSheet
import com.example.ui.transfer.TransferConflictDialog
import com.example.ui.transfer.TransferQueueSheet
import com.example.ui.utilities.DuplicateFinderSheet
import com.example.ui.utilities.FileSplitJoinDialog
import com.example.ui.utilities.RecursiveSearchSheet
import androidx.core.net.toUri
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val fileManagerViewModel: FileManagerViewModel by viewModels()
    private val superSuiteViewModel: SuperAppSuiteViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val prefs by fileManagerViewModel.preferences.collectAsStateWithLifecycle()

            BladeRunnerOtgTheme(
                themeMode = prefs.themeMode,
                appearanceMode = prefs.appearanceMode,
                dynamicColorEnabled = prefs.dynamicColorEnabled,
                customPrimaryArgb = prefs.customPrimaryArgb,
                customSecondaryArgb = prefs.customSecondaryArgb,
                glassBlurIntensity = prefs.glassBlurIntensity,
                cornerStyle = prefs.cornerStyle,
                animationStyle = prefs.animationStyle
            ) {
                BladeRunnerOtgApp(
                    viewModel = fileManagerViewModel,
                    superSuiteViewModel = superSuiteViewModel
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            fileManagerViewModel.refreshStorageAccessStatus()
        }
    }
}

@Composable
private fun BladeRunnerOtgApp(
    viewModel: FileManagerViewModel,
    superSuiteViewModel: SuperAppSuiteViewModel
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val activeDestination by viewModel.activeDestination.collectAsStateWithLifecycle()
    val internalStorage by viewModel.internalStorage.collectAsStateWithLifecycle()
    val externalVolumes by viewModel.externalVolumes.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val recentLocations by viewModel.recentLocations.collectAsStateWithLifecycle()
    val activeCapabilities by viewModel.activeCapabilities.collectAsStateWithLifecycle()
    val storageRecoveryBanner by viewModel.storageRecoveryBanner.collectAsStateWithLifecycle()
    val storageAnalysisState by viewModel.storageAnalysisState.collectAsStateWithLifecycle()
    val usbDevices by viewModel.usbDevices.collectAsStateWithLifecycle()
    val mountedUsbPartitions by viewModel.mountedUsbPartitions.collectAsStateWithLifecycle()
    val isVirtualSandboxEnabled by viewModel.isVirtualSandboxEnabled.collectAsStateWithLifecycle()
    val storageAccess by viewModel.storageAccess.collectAsStateWithLifecycle()
    val savedOtgRoots by viewModel.savedOtgRoots.collectAsStateWithLifecycle()
    val savedLocalRoots by viewModel.savedLocalRoots.collectAsStateWithLifecycle()
    val savedCloudRoots by viewModel.savedCloudRoots.collectAsStateWithLifecycle()
    val browseSnapshot by viewModel.browseSnapshot.collectAsStateWithLifecycle()
    val categoryBrowserState by viewModel.categoryBrowserState.collectAsStateWithLifecycle()
    val browserState by viewModel.browserState.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val transferProgress by viewModel.transferProgress.collectAsStateWithLifecycle()
    val transferQueueJobs by viewModel.transferQueueJobs.collectAsStateWithLifecycle()
    val transferHistory by viewModel.transferHistory.collectAsStateWithLifecycle()
    val pendingConflict by viewModel.pendingConflict.collectAsStateWithLifecycle()
    val isTransferPaused by viewModel.isTransferPaused.collectAsStateWithLifecycle()
    val dualPaneState by viewModel.dualPaneState.collectAsStateWithLifecycle()
    val directoryCompareState by viewModel.directoryCompareState.collectAsStateWithLifecycle()
    val inspectorState by viewModel.inspectorState.collectAsStateWithLifecycle()
    val textViewerState by viewModel.textViewerState.collectAsStateWithLifecycle()
    val imageViewerState by viewModel.imageViewerState.collectAsStateWithLifecycle()
    val archiveBrowserState by viewModel.archiveBrowserState.collectAsStateWithLifecycle()
    val recursiveSearchState by viewModel.recursiveSearchState.collectAsStateWithLifecycle()
    val duplicateFinderState by viewModel.duplicateFinderState.collectAsStateWithLifecycle()
    val healthCheckState by viewModel.healthCheckState.collectAsStateWithLifecycle()
    val interruptedCheckpoint by viewModel.interruptedTransferCheckpoint.collectAsStateWithLifecycle()
    val clipboardState by viewModel.clipboardState.collectAsStateWithLifecycle()
    val activeWriteRouteKind by viewModel.activeWriteRouteKind.collectAsStateWithLifecycle()
    val pendingWriteRoutePrompt by viewModel.pendingWriteRoutePrompt.collectAsStateWithLifecycle()
    val dismissedNtfsBannerKeys by viewModel.dismissedNtfsBannerKeys.collectAsStateWithLifecycle()

    val mediaState by superSuiteViewModel.mediaState.collectAsStateWithLifecycle()
    val mediaHubState by superSuiteViewModel.mediaHubState.collectAsStateWithLifecycle()
    val playlists by superSuiteViewModel.playlists.collectAsStateWithLifecycle()
    val officeReaderState by superSuiteViewModel.officeReaderState.collectAsStateWithLifecycle()
    val vaultState by superSuiteViewModel.vaultState.collectAsStateWithLifecycle()
    val appManagerState by superSuiteViewModel.appManagerState.collectAsStateWithLifecycle()
    val trashItems by superSuiteViewModel.trashItems.collectAsStateWithLifecycle()
    val isRecycleBinOpen by superSuiteViewModel.isRecycleBinOpen.collectAsStateWithLifecycle()
    val emptyFolders by superSuiteViewModel.emptyFolders.collectAsStateWithLifecycle()
    val isScanningEmptyFolders by superSuiteViewModel.isScanningEmptyFolders.collectAsStateWithLifecycle()
    var hasScannedMediaOnce by rememberSaveable { mutableStateOf(false) }

    var showSortSheet by rememberSaveable { mutableStateOf(false) }
    var showOverflowMenu by rememberSaveable { mutableStateOf(false) }
    var showAppearanceSettingsSheet by rememberSaveable { mutableStateOf(false) }
    var showSavedMountsSheet by rememberSaveable { mutableStateOf(false) }
    var showRecentLocationsSheet by rememberSaveable { mutableStateOf(false) }
    var showTransferQueueSheet by rememberSaveable { mutableStateOf(false) }
    var transferProgressMinimized by rememberSaveable { mutableStateOf(false) }
    var requestedNotificationPermOnce by rememberSaveable { mutableStateOf(false) }
    var pendingDualPaneMountSideName by rememberSaveable { mutableStateOf<String?>(null) }
    var showStorageAccessDialog by rememberSaveable { mutableStateOf(false) }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var dualPaneCreateSide by remember { mutableStateOf<PaneSide?>(null) }
    var renameTarget by remember { mutableStateOf<FileItem?>(null) }
    var dualPaneRenameTarget by remember { mutableStateOf<Pair<PaneSide, FileItem>?>(null) }
    var splitJoinTarget by remember { mutableStateOf<FileItem?>(null) }
    var batchRenameTargets by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var zipTargets by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var deleteTargets by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var dualPaneDeleteTargets by remember { mutableStateOf<Pair<PaneSide, List<FileItem>>?>(null) }
    var destinationSheetPayload by remember { mutableStateOf<Pair<List<FileItem>, TransferMode>?>(null) }
    var selectedMediaFilter by rememberSaveable { mutableStateOf(MediaHubFilter.VIDEOS) }
    var pendingXapkPromptItem by remember { mutableStateOf<FileItem?>(null) }

    val isAdvancedMode = preferences.appMode == AppMode.ADVANCED
    val modeCaps = remember(preferences.appMode) { AppModeCapabilities.forMode(preferences.appMode) }
    val canWriteCurrentDir = activeCapabilities?.canWrite != false || activeWriteRouteKind != WriteRouteKind.READ_ONLY
    val activeQueueCount = remember(transferQueueJobs) { transferQueueJobs.count { !it.status.isTerminal } }
    val allSavedRoots = remember(savedOtgRoots, savedLocalRoots, savedCloudRoots) { viewModel.allSavedRoots() }
    val dualPaneRoots = remember(internalStorage, externalVolumes, mountedUsbPartitions, savedOtgRoots, savedLocalRoots) {
        viewModel.allDualPaneRoots()
    }

    // Optional Android 13+ notification permission launcher for foreground transfer progress
    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Transfer notification gracefully degrades to in-app progress if declined */ }

    LaunchedEffect(transferProgress.isActive) {
        if (!transferProgress.isActive) {
            transferProgressMinimized = false
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !requestedNotificationPermOnce) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestedNotificationPermOnce = true
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Refresh USB devices & storage permissions whenever returning to foreground
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshStorageAccessStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val mountTabTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) viewModel.onTreeUriGrantedForCurrentTab(uri)
    }

    val volumeSafIntentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val treeUri = result.data?.data
        if (treeUri != null) viewModel.onTreeUriGrantedForCurrentTab(treeUri)
    }

    fun launchSafPickerForVolume(volumeUuid: String?) {
        val targetedIntent = com.example.data.storage.DeviceStorageDiscovery
            .buildOpenDocumentTreeIntentForVolume(context, volumeUuid)
        if (targetedIntent != null) {
            val launched = runCatching { volumeSafIntentLauncher.launch(targetedIntent) }.isSuccess
            if (launched) return
        }
        mountTabTreeLauncher.launch(WriteRouteResolver.buildSafInitialTreeHintUri(volumeUuid))
    }

    val transferTargetLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) viewModel.onExternalTransferDestinationPicked(uri)
    }

    val dualPaneMountLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        val side = pendingDualPaneMountSideName?.let { name ->
            runCatching { PaneSide.valueOf(name) }.getOrNull()
        }
        pendingDualPaneMountSideName = null
        if (uri != null && side != null) viewModel.onSafTreePickedForDualPane(side, uri)
    }

    val legacyStoragePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        viewModel.refreshStorageAccessStatus()
        val granted = results.values.all { it }
        scope.launch {
            snackbarHostState.showSnackbar(
                if (granted) "Storage permission granted"
                else "Permission declined — SAF folder picker still works cleanly"
            )
        }
    }

    val subtitlePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            superSuiteViewModel.loadExternalSubtitleUri(uri, preferences.subtitleEncoding)
        }
    }

    val cloudTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) viewModel.onCloudTreeUriGranted(uri)
    }

    var pendingCloudSingleFileUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val cloudSingleFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            pendingCloudSingleFileUri = uri
        }
    }

    val vaultImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            superSuiteViewModel.lockContentUriIntoVault(uri)
        }
    }

    val pickVideoFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val item = viewModel.resolveFileItemFromContentUri(uri)
            val node = item.toUnifiedNode()
            superSuiteViewModel.mediaController.openVideo(
                node = node,
                siblingVideos = listOf(node),
                defaultSpeed = preferences.defaultPlaybackSpeed,
                defaultSubtitleScale = preferences.subtitleFontScale
            )
        }
    }

    val pickAudioFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val nodes = uris.map { viewModel.resolveFileItemFromContentUri(it).toUnifiedNode() }
            superSuiteViewModel.mediaController.openAudioQueue(
                tracks = nodes,
                startIndex = 0,
                openFullPlayer = true,
                defaultSpeed = preferences.defaultPlaybackSpeed,
                defaultPreset = preferences.equalizerPreset
            )
        }
    }

    val pickOfficeOrPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val item = viewModel.resolveFileItemFromContentUri(uri)
            val node = item.toUnifiedNode()
            if (node.isOfficeDocument || node.isPdfDocument) {
                superSuiteViewModel.openOfficeOrPdfDocument(
                    node = node,
                    openStream = { target -> viewModel.openStreamForUri(target) },
                    pdfQuality = preferences.pdfRenderQuality
                )
            } else {
                viewModel.openTextViewer(item)
            }
        }
    }

    val pickArchiveFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.openExternalArchiveUri(uri)
        }
    }

    val pickApksToXapkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.convertPickedUrisToXapk(uris)
        }
    }

    val pickXapkToApkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.convertPickedXapkUriToApks(uri)
        }
    }

    val pickHashVerifyFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val item = viewModel.resolveFileItemFromContentUri(uri)
            viewModel.openInspector(item)
            viewModel.computeInspectorHashes()
        }
    }

    LaunchedEffect(activeDestination) {
        if (activeDestination == AppDestination.MEDIA_HUB && !hasScannedMediaOnce) {
            hasScannedMediaOnce = true
            superSuiteViewModel.scanMediaLibraries()
        } else if (activeDestination == AppDestination.CLEAN_TOOLS) {
            superSuiteViewModel.refreshTrashAndVaultCount()
        }
    }

    BackHandler(
        enabled = imageViewerState != null ||
            textViewerState != null ||
            browserState.isMultiSelectActive ||
            browserState.isSearchActive ||
            browserState.breadcrumbs.size > 1 ||
            activeDestination == AppDestination.CATEGORY_BROWSER ||
            activeDestination == AppDestination.CLOUD_OTHER ||
            activeDestination == AppDestination.BROWSER ||
            activeDestination == AppDestination.DUAL_PANE ||
            activeDestination == AppDestination.CLEAN_TOOLS ||
            activeDestination == AppDestination.MEDIA_HUB ||
            activeDestination == AppDestination.SETTINGS
    ) {
        viewModel.handleBackNavigation()
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { msg -> snackbarHostState.showSnackbar(msg) }
    }

    LaunchedEffect(Unit) {
        superSuiteViewModel.bindStorageStreamOpener(viewModel::openStreamForUri)
        superSuiteViewModel.snackbarEvents.collect { msg -> snackbarHostState.showSnackbar(msg) }
    }

    fun openExternally(item: FileItem) {
        try {
            context.startActivity(viewModel.buildOpenExternalIntent(item))
        } catch (_: ActivityNotFoundException) {
            scope.launch { snackbarHostState.showSnackbar("No external app found for \"${item.name}\"") }
        } catch (e: Exception) {
            scope.launch { snackbarHostState.showSnackbar("Unable to open file: ${e.message}") }
        }
    }

    fun openNodeExternally(node: UnifiedNode) {
        val item = FileItem(
            uri = node.uriString.toUri(),
            uriString = node.uriString,
            name = node.name,
            mimeType = node.mimeType,
            sizeBytes = node.sizeBytes,
            lastModifiedMs = node.lastModifiedMs,
            isDirectory = node.isDirectory,
            category = FileFormatting.classifyCategory(node.name, node.mimeType, node.isDirectory),
            canRead = node.canRead,
            canWrite = node.canWrite
        )
        openExternally(item)
    }

    fun shareExternally(item: FileItem) {
        try {
            context.startActivity(viewModel.buildShareExternalIntent(item))
        } catch (e: Exception) {
            scope.launch { snackbarHostState.showSnackbar("Unable to share file: ${e.message}") }
        }
    }

    fun launchStorageAccessRequest() {
        if (storageAccess.isAllFilesAccessSupported) {
            try {
                context.startActivity(viewModel.buildAllFilesAccessSettingsIntent())
            } catch (_: Exception) {
                scope.launch {
                    snackbarHostState.showSnackbar("Unable to open All Files Access settings; use SAF folder picker.")
                }
            }
        } else {
            legacyStoragePermLauncher.launch(viewModel.legacyPermissionsToRequest())
        }
    }

    fun handlePrimaryFileTap(item: FileItem, siblingItems: List<FileItem> = browserState.items) {
        val node = item.toUnifiedNode()
        when {
            item.isDirectory -> viewModel.openSubfolder(item)
            com.example.data.apk.ApkXapkConverterEngine.isXapkBundleFile(item.name) -> {
                pendingXapkPromptItem = item
            }
            item.isArchiveContainer -> viewModel.openArchiveBrowser(item)
            node.isVideoPlayable && preferences.useBuiltInMediaPlayers -> {
                val siblingVideos = siblingItems
                    .filter { !it.isDirectory }
                    .map { it.toUnifiedNode() }
                    .filter { it.isVideoPlayable }
                superSuiteViewModel.mediaController.openVideo(
                    node = node,
                    siblingVideos = siblingVideos,
                    defaultSpeed = preferences.defaultPlaybackSpeed,
                    defaultSubtitleScale = preferences.subtitleFontScale
                )
            }
            node.isAudioPlayable && preferences.useBuiltInMediaPlayers -> {
                val siblingAudio = siblingItems
                    .filter { !it.isDirectory }
                    .map { it.toUnifiedNode() }
                    .filter { it.isAudioPlayable }
                val queue = if (siblingAudio.any { it.uriString == node.uriString }) siblingAudio else listOf(node)
                val startIndex = queue.indexOfFirst { it.uriString == node.uriString }.coerceAtLeast(0)
                superSuiteViewModel.mediaController.openAudioQueue(
                    tracks = queue,
                    startIndex = startIndex,
                    openFullPlayer = true,
                    defaultSpeed = preferences.defaultPlaybackSpeed,
                    defaultPreset = preferences.equalizerPreset
                )
            }
            node.isOfficeDocument || node.isPdfDocument -> {
                superSuiteViewModel.openOfficeOrPdfDocument(
                    node = node,
                    openStream = { uri -> viewModel.openStreamForUri(uri) },
                    pdfQuality = preferences.pdfRenderQuality
                )
            }
            item.isImagePreviewable -> viewModel.openImageViewer(item)
            item.isTextPreviewable || node.isCsvDocument -> viewModel.openTextViewer(item)
            else -> openExternally(item)
        }
    }

    LaunchedEffect(pendingCloudSingleFileUri) {
        val uri = pendingCloudSingleFileUri ?: return@LaunchedEffect
        pendingCloudSingleFileUri = null
        val item = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "Cloud File"
            var sizeBytes = 0L
            runCatching {
                context.contentResolver.query(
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
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "*/*"
            FileItem(
                uri = uri,
                uriString = uri.toString(),
                name = displayName,
                mimeType = mime,
                sizeBytes = sizeBytes,
                lastModifiedMs = System.currentTimeMillis(),
                isDirectory = false,
                category = FileFormatting.classifyCategory(displayName, mime, false),
                canRead = true,
                canWrite = false
            )
        }
        handlePrimaryFileTap(item, listOf(item))
    }

    val activeTabSavedRoots = if (browserState.activeTab == WorkspaceTab.OTG_DRIVE) savedOtgRoots else savedLocalRoots

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val useNavRail = maxWidth >= 840.dp
        CyberAmbientBackdrop()

        Row(modifier = Modifier.fillMaxSize()) {
            if (useNavRail && !browserState.isMultiSelectActive) {
                AppAdaptiveNavigationRail(
                    activeDestination = activeDestination,
                    activeTab = browserState.activeTab,
                    isAdvancedMode = isAdvancedMode,
                    onNavigateBrowse = viewModel::navigateToHome,
                    onNavigateStorage = viewModel::navigateToStorageTab,
                    onNavigateUsbOtg = viewModel::navigateToUsbOtgTab,
                    onNavigateCloud = viewModel::navigateToCloudTab,
                    onNavigateMediaHub = viewModel::navigateToMediaHub,
                    onNavigateCleanTools = viewModel::navigateToCleanTools,
                    onNavigateSettings = viewModel::navigateToSettings
                )
            }

            Scaffold(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    AppTopAppBar(
                        activeDestination = activeDestination,
                        browserState = browserState,
                        preferences = preferences,
                        favorites = favorites,
                        savedRootsCount = allSavedRoots.size,
                        recentLocationsCount = recentLocations.size,
                        activeQueueCount = activeQueueCount,
                        storageAccess = storageAccess,
                        showOverflowMenu = showOverflowMenu,
                        onSetShowOverflowMenu = { showOverflowMenu = it },
                        onClearSelection = viewModel::clearSelection,
                        onToggleSelectAll = viewModel::toggleSelectAll,
                        onInvertSelection = viewModel::invertSelection,
                        onUpdateSearchQuery = viewModel::updateSearchQuery,
                        onToggleSearch = viewModel::toggleSearch,
                        onToggleFavoriteFolder = viewModel::toggleFavoriteCurrentFolder,
                        onToggleViewMode = viewModel::toggleViewMode,
                        onOpenSortSheet = { showSortSheet = true },
                        onNavigateMediaHub = viewModel::navigateToMediaHub,
                        onNavigateCleanTools = viewModel::navigateToCleanTools,
                        onNavigateSettings = viewModel::navigateToSettings,
                        onOpenAppearanceSheet = { showAppearanceSettingsSheet = true },
                        onToggleShowHiddenFiles = viewModel::toggleShowHiddenFiles,
                        onOpenSavedMountsSheet = { showSavedMountsSheet = true },
                        onOpenTransferQueueSheet = { showTransferQueueSheet = true },
                        onOpenRecursiveSearch = viewModel::openRecursiveSearch,
                        onOpenDuplicateFinder = viewModel::openDuplicateFinder,
                        onOpenRecentLocationsSheet = { showRecentLocationsSheet = true },
                        onOpenStorageAccessDialog = { showStorageAccessDialog = true },
                        onOpenOtgHealthCheck = viewModel::openOtgHealthCheck,
                        onToggleAppMode = viewModel::toggleAppMode,
                        onSelectAppearanceMode = viewModel::setAppearanceMode
                    )
                },
                floatingActionButton = {
                    if (activeDestination == AppDestination.BROWSER &&
                        browserState.activeRoot != null &&
                        !browserState.isMultiSelectActive &&
                        canWriteCurrentDir
                    ) {
                        FloatingActionButton(
                            onClick = { showCreateDialog = true },
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.testTag("create_item_fab")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "Create folder or text file")
                        }
                    }
                },
                bottomBar = {
                    Column {
                        if (mediaState.hasActiveAudioSession && !mediaState.isVideoPlayerOpen) {
                            AudioMiniPlayerBar(
                                state = mediaState,
                                onExpandFullPlayer = { superSuiteViewModel.mediaController.setFullAudioPlayerOpen(true) },
                                onTogglePlayPause = superSuiteViewModel.mediaController::toggleAudioPlayPause,
                                onNextTrack = superSuiteViewModel.mediaController::nextAudioTrack,
                                onStopAndClose = superSuiteViewModel.mediaController::stopAndClearAudio
                            )
                        }
                        val activeClipboard = clipboardState
                        if (activeClipboard != null &&
                            !(browserState.isMultiSelectActive && activeDestination == AppDestination.BROWSER) &&
                            activeDestination in setOf(
                                AppDestination.HOME,
                                AppDestination.CATEGORY_BROWSER,
                                AppDestination.BROWSER,
                                AppDestination.DUAL_PANE
                            )
                        ) {
                            val canPasteDirect = when (activeDestination) {
                                AppDestination.BROWSER -> browserState.activeRoot != null && canWriteCurrentDir
                                AppDestination.DUAL_PANE -> {
                                    val slot = dualPaneState.slot(dualPaneState.activeSide)
                                    slot.activeRoot != null && slot.canWrite
                                }
                                else -> true
                            }
                            val pasteLabel = when (activeDestination) {
                                AppDestination.BROWSER -> "Paste Here"
                                AppDestination.DUAL_PANE -> "Paste → ${dualPaneState.activeSide.shortLabel}"
                                else -> "Open Folder"
                            }
                            ClipboardPasteBar(
                                itemCount = activeClipboard.items.size,
                                mode = activeClipboard.mode,
                                sourceLabel = activeClipboard.sourceLabel,
                                pasteButtonLabel = pasteLabel,
                                canPasteHere = canPasteDirect,
                                onPasteHere = {
                                    when (activeDestination) {
                                        AppDestination.BROWSER -> viewModel.pasteClipboardToCurrentDir()
                                        AppDestination.DUAL_PANE -> viewModel.pasteClipboardInDualPane(dualPaneState.activeSide)
                                        else -> viewModel.navigateToStorageTab()
                                    }
                                },
                                onPickDestination = {
                                    destinationSheetPayload = activeClipboard.items to activeClipboard.mode
                                },
                                onClear = viewModel::clearClipboard
                            )
                        }
                        if (!isAdvancedMode &&
                            activeClipboard == null &&
                            !browserState.isMultiSelectActive &&
                            activeDestination == AppDestination.BROWSER &&
                            browserState.activeRoot != null
                        ) {
                            com.example.ui.components.SimpleModeBrowserToolbar(
                                itemCount = browserState.items.size,
                                canWriteCurrentDir = canWriteCurrentDir,
                                onSelectItems = viewModel::toggleSelectAll,
                                onNewFolder = { showCreateDialog = true }
                            )
                        }
                        if (browserState.isMultiSelectActive && activeDestination == AppDestination.BROWSER) {
                            AnimatedVisibility(
                                visible = true,
                                enter = slideInVertically { it },
                                exit = slideOutVertically { it }
                            ) {
                                val selectedItems = viewModel.getSelectedItems()
                                MultiSelectBottomActionBar(
                                    activeTab = browserState.activeTab,
                                    selectedItems = selectedItems,
                                    canWriteCurrentDir = canWriteCurrentDir,
                                    hasClipboard = activeClipboard != null,
                                    onSendToOtherTab = {
                                        viewModel.sendItemsToOtherTab(
                                            items = selectedItems,
                                            mode = TransferMode.COPY,
                                            onNeedPickOtherTabFolder = { transferTargetLauncher.launch(null) }
                                        )
                                    },
                                    onCopy = { viewModel.copyToClipboard(selectedItems) },
                                    onMove = { viewModel.cutToClipboard(selectedItems) },
                                    onPasteHere = {
                                        viewModel.clearSelection()
                                        viewModel.pasteClipboardToCurrentDir()
                                    },
                                    onNewFolder = { showCreateDialog = true },
                                    onCompressZip = { zipTargets = selectedItems },
                                    onExtractZip = { selectedItems.singleOrNull()?.let { viewModel.openArchiveBrowser(it) } },
                                    onConvertApkXapk = {
                                        val single = selectedItems.singleOrNull()
                                        if (single != null && com.example.data.apk.ApkXapkConverterEngine.isXapkBundleFile(single.name)) {
                                            viewModel.convertXapkToApks(single)
                                        } else {
                                            viewModel.convertApksToXapk(selectedItems)
                                        }
                                    },
                                    onRenameOrBatch = {
                                        if (selectedItems.size == 1) renameTarget = selectedItems.first()
                                        else if (selectedItems.size > 1) batchRenameTargets = selectedItems
                                    },
                                    onInspect = { selectedItems.singleOrNull()?.let { viewModel.openInspector(it) } },
                                    onDelete = { deleteTargets = selectedItems }
                                )
                            }
                        } else if (!useNavRail) {
                            AppAdaptiveNavigationBar(
                                activeDestination = activeDestination,
                                activeTab = browserState.activeTab,
                                isAdvancedMode = isAdvancedMode,
                                onNavigateBrowse = viewModel::navigateToHome,
                                onNavigateStorage = viewModel::navigateToStorageTab,
                                onNavigateUsbOtg = viewModel::navigateToUsbOtgTab,
                                onNavigateMediaHub = viewModel::navigateToMediaHub,
                                onNavigateCleanTools = viewModel::navigateToCleanTools
                            )
                        }
                    }
                }
            ) { innerPadding ->
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val isExpanded = maxWidth >= 840.dp

                    when (activeDestination) {
                        AppDestination.HOME -> HomeDashboardScreen(
                            appMode = preferences.appMode,
                            browseSnapshot = browseSnapshot,
                            savedCloudRootsCount = savedCloudRoots.size,
                            internalStorage = internalStorage,
                            externalVolumes = externalVolumes,
                            usbDevices = usbDevices,
                            mountedUsbPartitions = mountedUsbPartitions,
                            isVirtualSandboxEnabled = isVirtualSandboxEnabled,
                            storageAccess = storageAccess,
                            savedOtgRoots = savedOtgRoots,
                            savedLocalRoots = savedLocalRoots,
                            favorites = favorites,
                            recentLocations = recentLocations,
                            onSearchClick = viewModel::openRecursiveSearch,
                            onToggleAppMode = viewModel::setAppMode,
                            onOpenBrowseCategory = viewModel::openBrowseCategory,
                            onOpenRecentFileItem = { item, siblings -> handlePrimaryFileTap(item, siblings) },
                            onOpenVideoPlayer = {
                                selectedMediaFilter = MediaHubFilter.VIDEOS
                                viewModel.navigateToMediaHub()
                            },
                            onOpenMusicHub = {
                                selectedMediaFilter = MediaHubFilter.SONGS
                                viewModel.navigateToMediaHub()
                            },
                            onOpenOfficeSuite = {
                                viewModel.openBrowseCategory(BrowseCategoryKind.DOCUMENTS)
                            },
                            onOpenArchiveManager = {
                                viewModel.openBrowseCategory(BrowseCategoryKind.ARCHIVES)
                            },
                            onOpenApkConverter = viewModel::navigateToCleanTools,
                            onOpenCleanTools = viewModel::navigateToCleanTools,
                            onOpenDualPane = viewModel::navigateToDualPane,
                            onOpenCloudTab = viewModel::navigateToCloudTab,
                            onOpenSettings = viewModel::navigateToSettings,
                            onOpenInternalStorage = viewModel::openInternalStorage,
                            onOpenExternalVolume = { vol ->
                                viewModel.openExternalVolume(
                                    vol,
                                    onNeedSafMount = { launchSafPickerForVolume(vol.uuid) }
                                )
                            },
                            onMountDirectUsb = viewModel::mountDirectUsbDevice,
                            onOpenMountedUsbPartition = viewModel::openMountedUsbPartition,
                            onSafelyEjectUsb = viewModel::safelyEjectUsbDevice,
                            onToggleVirtualSandbox = viewModel::toggleVirtualOtgSandbox,
                            onOpenSavedRoot = viewModel::jumpToSavedRoot,
                            onMountExternalSaf = {
                                viewModel.selectTab(WorkspaceTab.OTG_DRIVE)
                                launchSafPickerForVolume(null)
                            },
                            onOpenStorageAccessHelper = ::launchStorageAccessRequest,
                            onOpenFavorite = viewModel::openFavorite,
                            onOpenRecentLocation = viewModel::openRecentLocation,
                            onClearRecentLocations = viewModel::clearRecentLocations,
                            onOpenStorageAnalysis = viewModel::openStorageAnalysis,
                            onOpenDuplicateFinder = viewModel::openDuplicateFinder,
                            onOpenOtgHealthCheck = viewModel::openOtgHealthCheck,
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = if (isExpanded) 1040.dp else 720.dp)
                                .padding(horizontal = 14.dp)
                        )

                        AppDestination.CATEGORY_BROWSER -> CategoryExplorerScreen(
                            state = categoryBrowserState,
                            storageAccess = storageAccess,
                            onBack = viewModel::navigateToHome,
                            onRefresh = viewModel::refreshActiveCategory,
                            onRequestAllFilesAccess = ::launchStorageAccessRequest,
                            onItemClick = { item, siblings -> handlePrimaryFileTap(item, siblings) },
                            onCopyItem = { item ->
                                viewModel.copyToClipboard(listOf(item), categoryBrowserState.kind.label)
                            },
                            onCutItem = { item ->
                                viewModel.cutToClipboard(listOf(item), categoryBrowserState.kind.label)
                            },
                            onRenameItem = { renameTarget = it },
                            onDeleteItem = { deleteTargets = listOf(it) },
                            onInspectItem = viewModel::openInspector,
                            onShareItem = ::shareExternally,
                            onConvertApkXapkItem = viewModel::convertApkOrXapkItem,
                            onExtractArchiveItem = viewModel::openArchiveBrowser,
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = if (isExpanded) 1040.dp else 720.dp)
                                .padding(horizontal = 14.dp)
                        )

                        AppDestination.CLOUD_OTHER -> CloudStorageScreen(
                            savedCloudRoots = savedCloudRoots,
                            onConnectCloudProvider = { cloudTreeLauncher.launch(null) },
                            onOpenCloudRoot = viewModel::openCloudRoot,
                            onRemoveCloudRoot = viewModel::removeSavedCloudRoot,
                            onOpenExternalSingleFile = { cloudSingleFileLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = if (isExpanded) 1040.dp else 720.dp)
                                .padding(horizontal = 14.dp)
                        )

                        AppDestination.DUAL_PANE -> DualPaneScreen(
                            state = dualPaneState,
                            availableRoots = dualPaneRoots,
                            hasClipboard = clipboardState != null,
                            clipboardCount = clipboardState?.items?.size ?: 0,
                            onSelectActiveSide = viewModel::setDualPaneActiveSide,
                            onPickSavedRoot = viewModel::openRootInDualPane,
                            onMountSafForPane = { side ->
                                pendingDualPaneMountSideName = side.name
                                dualPaneMountLauncher.launch(null)
                            },
                            onOpenSubfolder = viewModel::openSubfolderInDualPane,
                            onOpenFile = { item -> handlePrimaryFileTap(item, listOf(item)) },
                            onNavigateBreadcrumb = viewModel::navigateDualPaneBreadcrumb,
                            onNavigateUp = viewModel::navigateDualPaneUp,
                            onRefreshPane = viewModel::refreshDualPane,
                            onToggleSelect = viewModel::toggleDualPaneSelection,
                            onSelectAll = viewModel::selectAllInDualPane,
                            onClearSelection = viewModel::clearDualPaneSelection,
                            onSwapPanes = viewModel::swapDualPanes,
                            onTransferSelected = viewModel::transferBetweenDualPanes,
                            onTransferSingleItem = { side, item, mode ->
                                viewModel.transferItemsBetweenDualPanes(side, listOf(item), mode)
                            },
                            onCopyItemToClipboard = { side, item ->
                                viewModel.copyToClipboard(
                                    items = listOf(item),
                                    sourceLabel = dualPaneState.slot(side).currentLabel
                                )
                            },
                            onCutItemToClipboard = { side, item ->
                                viewModel.cutToClipboard(
                                    items = listOf(item),
                                    sourceLabel = dualPaneState.slot(side).currentLabel
                                )
                            },
                            onPasteClipboardIntoPane = viewModel::pasteClipboardInDualPane,
                            onRequestNewFolder = { side -> dualPaneCreateSide = side },
                            onRequestRenameItem = { side, item -> dualPaneRenameTarget = side to item },
                            onRequestDeleteItems = { side, items -> dualPaneDeleteTargets = side to items },
                            onInspectItem = viewModel::openInspector,
                            onShareItem = ::shareExternally,
                            onCompareAndSync = viewModel::openDirectoryCompare,
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = 1280.dp)
                                .padding(horizontal = 12.dp)
                        )

                        AppDestination.BROWSER -> BrowserWorkspaceSection(
                            browserState = browserState,
                            viewMode = preferences.viewMode,
                            usbDevices = usbDevices,
                            mountedUsbPartitions = mountedUsbPartitions,
                            storageAccess = storageAccess,
                            activeTabSavedRoots = activeTabSavedRoots,
                            storageRecoveryBanner = storageRecoveryBanner,
                            activeCapabilities = activeCapabilities,
                            activeWriteRouteKind = activeWriteRouteKind,
                            dismissedNtfsBannerKeys = dismissedNtfsBannerKeys,
                            canWriteCurrentDir = canWriteCurrentDir,
                            showPowerFileTools = modeCaps.showPowerFileUtilities,
                            isAdvancedMode = isAdvancedMode,
                            loadThumbnail = viewModel::loadThumbnail,
                            onSelectTab = { tab ->
                                if (tab == WorkspaceTab.LOCAL_STORAGE) viewModel.navigateToStorageTab()
                                else viewModel.navigateToUsbOtgTab()
                            },
                            onMountFolder = { mountTabTreeLauncher.launch(null) },
                            onMountDirectUsb = viewModel::mountDirectUsbDevice,
                            onToggleNtfsForceReadOnly = viewModel::setNtfsUserReadOnlyLock,
                            onUnlockNtfsOverride = viewModel::unlockNtfsReadWriteOverride,
                            onDismissNtfsDirtyBanner = viewModel::dismissNtfsDirtyBanner,
                            onSafelyEjectUsb = viewModel::safelyEjectUsbDevice,
                            onRequestUsbPermission = viewModel::requestUsbHardwarePermission,
                            onOpenStorageAccessHelper = { showStorageAccessDialog = true },
                            onRequestDirectStorageAccess = ::launchStorageAccessRequest,
                            onSelectSavedRoot = { viewModel.openSavedRoot(it, browserState.activeTab) },
                            onRemoveSavedRoot = { viewModel.removeSavedRoot(it, browserState.activeTab) },
                            onDismissRecoveryBanner = viewModel::dismissStorageRecoveryBanner,
                            onSelectCategory = viewModel::selectCategory,
                            onNavigateUp = { viewModel.handleBackNavigation() },
                            onBreadcrumbClick = viewModel::navigateToBreadcrumb,
                            onRetryScan = viewModel::refreshCurrentDirectory,
                            onItemClick = { item ->
                                if (browserState.isMultiSelectActive) viewModel.toggleItemSelection(item)
                                else handlePrimaryFileTap(item, browserState.items)
                            },
                            onItemLongClick = viewModel::toggleItemSelection,
                            onOpenExternal = ::openExternally,
                            onShareItem = ::shareExternally,
                            onSendToOtherTab = { item ->
                                viewModel.sendItemsToOtherTab(
                                    items = listOf(item),
                                    mode = TransferMode.COPY,
                                    onNeedPickOtherTabFolder = { transferTargetLauncher.launch(null) }
                                )
                            },
                            onCopyClipboard = { item -> viewModel.copyToClipboard(listOf(item)) },
                            onCutClipboard = { item -> viewModel.cutToClipboard(listOf(item)) },
                            onCopyItem = { destinationSheetPayload = listOf(it) to TransferMode.COPY },
                            onMoveItem = { destinationSheetPayload = listOf(it) to TransferMode.MOVE },
                            onCompressItem = { zipTargets = listOf(it) },
                            onExtractZipItem = { viewModel.openArchiveBrowser(it) },
                            onSplitOrJoinItem = { splitJoinTarget = it },
                            onConvertApkXapkItem = viewModel::convertApkOrXapkItem,
                            onRenameItem = { renameTarget = it },
                            onInspectItem = { viewModel.openInspector(it) },
                            onDeleteItem = { deleteTargets = listOf(it) },
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = if (isExpanded) 1040.dp else 720.dp)
                                .padding(horizontal = 14.dp)
                        )

                        AppDestination.CLEAN_TOOLS -> CleanAndToolsScreen(
                            trashItems = trashItems,
                            vaultEntries = vaultState.entries,
                            isVaultConfigured = preferences.vaultPinHash.isNotBlank(),
                            isVaultUnlocked = vaultState.isUnlocked,
                            emptyFolders = emptyFolders,
                            isScanningEmptyFolders = isScanningEmptyFolders,
                            onOpenDuplicateFinder = viewModel::openDuplicateFinder,
                            onOpenStorageAnalyzer = viewModel::openStorageAnalysis,
                            onScanEmptyFolders = superSuiteViewModel::scanEmptyFolders,
                            onDeleteEmptyFolders = superSuiteViewModel::deleteScannedEmptyFolders,
                            onOpenRecycleBin = superSuiteViewModel::openRecycleBinSheet,
                            onOpenSafeVault = superSuiteViewModel::openSafeVaultSheet,
                            onOpenAppManager = superSuiteViewModel::openAppManagerSheet,
                            onOpenDualPane = viewModel::navigateToDualPane,
                            onOpenRecursiveSearch = viewModel::openRecursiveSearch,
                            onOpenOtgHealthCheck = viewModel::openOtgHealthCheck,
                            onPickOfficeOrPdfFile = {
                                pickOfficeOrPdfLauncher.launch(
                                    arrayOf(
                                        "application/pdf",
                                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                                        "application/vnd.oasis.opendocument.text",
                                        "application/vnd.oasis.opendocument.spreadsheet",
                                        "application/vnd.oasis.opendocument.presentation",
                                        "text/*",
                                        "*/*"
                                    )
                                )
                            },
                            onBrowseDocuments = { viewModel.openBrowseCategory(BrowseCategoryKind.DOCUMENTS) },
                            onPickArchiveFile = { pickArchiveFileLauncher.launch(arrayOf("*/*")) },
                            onBrowseArchives = { viewModel.openBrowseCategory(BrowseCategoryKind.ARCHIVES) },
                            onPickApksToPackXapk = { pickApksToXapkLauncher.launch(arrayOf("*/*")) },
                            onPickXapkToExtractApks = { pickXapkToApkLauncher.launch(arrayOf("*/*")) },
                            onBrowseApks = { viewModel.openBrowseCategory(BrowseCategoryKind.APKS) },
                            onPickFileToVerifyHash = { pickHashVerifyFileLauncher.launch(arrayOf("*/*")) },
                            onOpenPermissionsCenter = { showStorageAccessDialog = true },
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = if (isExpanded) 1040.dp else 720.dp)
                                .padding(horizontal = 14.dp)
                        )

                        AppDestination.MEDIA_HUB -> MediaHubScreen(
                            mediaState = mediaState,
                            musicLibrary = mediaHubState.musicLibrary,
                            playlists = playlists,
                            videoItems = mediaHubState.videos,
                            isScanning = mediaHubState.isScanning,
                            selectedFilter = selectedMediaFilter,
                            onSelectFilter = { selectedMediaFilter = it },
                            onRefreshScan = { superSuiteViewModel.scanMediaLibraries() },
                            onPlayVideo = { node, siblings ->
                                superSuiteViewModel.mediaController.openVideo(
                                    node = node,
                                    siblingVideos = siblings,
                                    defaultSpeed = preferences.defaultPlaybackSpeed,
                                    defaultSubtitleScale = preferences.subtitleFontScale
                                )
                            },
                            onPickVideoFile = { pickVideoFileLauncher.launch(arrayOf("video/*", "*/*")) },
                            onPickAudioFile = { pickAudioFileLauncher.launch(arrayOf("audio/*", "*/*")) },
                            onPlayAudioQueue = { tracks, index, shuffle ->
                                superSuiteViewModel.mediaController.openAudioQueue(
                                    tracks = tracks,
                                    startIndex = index,
                                    openFullPlayer = true,
                                    defaultSpeed = preferences.defaultPlaybackSpeed,
                                    defaultPreset = preferences.equalizerPreset
                                )
                                if (shuffle && !superSuiteViewModel.mediaController.state.value.shuffleEnabled) {
                                    superSuiteViewModel.mediaController.toggleShuffle()
                                }
                            },
                            onPlayNextAudio = superSuiteViewModel.mediaController::enqueuePlayNext,
                            onCreatePlaylist = superSuiteViewModel::createPlaylist,
                            onDeletePlaylist = superSuiteViewModel::deletePlaylist,
                            onAddTrackToPlaylist = superSuiteViewModel::addTrackToPlaylist,
                            onRemoveTrackFromPlaylist = superSuiteViewModel::removeTrackFromPlaylist,
                            onOpenFullAudioPlayer = { superSuiteViewModel.mediaController.setFullAudioPlayerOpen(true) },
                            onOpenEqualizer = { superSuiteViewModel.mediaController.setEqualizerSheetOpen(true) },
                            onBrowseVideosInExplorer = {
                                viewModel.openBrowseCategory(BrowseCategoryKind.VIDEOS)
                            },
                            onBrowseAudioInExplorer = {
                                viewModel.openBrowseCategory(BrowseCategoryKind.AUDIO)
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = if (isExpanded) 1040.dp else 720.dp)
                                .padding(horizontal = 14.dp)
                        )

                        AppDestination.SETTINGS -> SuperSettingsScreen(
                            preferences = preferences,
                            compatSnapshot = superSuiteViewModel.compatSnapshot,
                            callbacks = remember(viewModel, superSuiteViewModel) {
                                SuperSettingsCallbacks(
                                    onSelectAppearanceMode = viewModel::setAppearanceMode,
                                    onSelectThemeMode = viewModel::setThemeMode,
                                    onToggleDynamicColor = superSuiteViewModel::setDynamicColorEnabled,
                                    onSelectCustomColors = superSuiteViewModel::setCustomThemeColors,
                                    onChangeGlassBlurIntensity = superSuiteViewModel::setGlassBlurIntensity,
                                    onSelectCornerStyle = superSuiteViewModel::setCornerStyle,
                                    onSelectAnimationStyle = superSuiteViewModel::setAnimationStyle,
                                    onResetCustomTheme = superSuiteViewModel::resetCustomTheme,
                                    onSaveGithubRepoUrl = superSuiteViewModel::setGithubUpdateRepoUrl,
                                    onSelectAppMode = viewModel::setAppMode,
                                    onSelectViewMode = superSuiteViewModel::setViewMode,
                                    onSelectGridColumns = superSuiteViewModel::setGridColumns,
                                    onSelectListDensity = superSuiteViewModel::setListDensity,
                                    onToggleShowHidden = viewModel::toggleShowHiddenFiles,
                                    onSelectThumbnailCacheMb = superSuiteViewModel::setThumbnailCacheLimitMb,
                                    onClearThumbnailCache = superSuiteViewModel::clearThumbnailCache,
                                    onSelectConflictPolicy = viewModel::setConflictPolicy,
                                    onSelectQueueConcurrency = superSuiteViewModel::setQueueConcurrency,
                                    onToggleArchiveAutoOpen = superSuiteViewModel::setArchiveAutoOpen,
                                    onToggleRecycleBin = superSuiteViewModel::setRecycleBinEnabled,
                                    onToggleVerifySha256 = viewModel::setVerifyTransfersSha256,
                                    onToggleShizukuAssist = superSuiteViewModel::setShizukuAssistEnabled,
                                    onToggleBuiltInMediaPlayers = superSuiteViewModel::setUseBuiltInMediaPlayers,
                                    onSelectDecoderMode = superSuiteViewModel::setPreferredDecoderMode,
                                    onSelectDefaultSpeed = superSuiteViewModel::setDefaultPlaybackSpeed,
                                    onSelectDoubleTapSeek = superSuiteViewModel::setDoubleTapSeekSeconds,
                                    onSelectSubtitleEncoding = superSuiteViewModel::setSubtitleEncoding,
                                    onSelectSubtitleFontScale = superSuiteViewModel::setSubtitleFontScale,
                                    onToggleAudioGapless = superSuiteViewModel::setAudioGaplessEnabled,
                                    onSelectEqualizerPreset = superSuiteViewModel::setEqualizerPreset,
                                    onSelectTextEncoding = superSuiteViewModel::setDefaultTextEncoding,
                                    onToggleEditorWordWrap = superSuiteViewModel::setEditorWordWrap,
                                    onSelectEditorFontSize = superSuiteViewModel::setEditorFontSizeSp,
                                    onSelectCsvDelimiter = superSuiteViewModel::setCsvDelimiterMode,
                                    onSelectPdfQuality = superSuiteViewModel::setPdfRenderQuality,
                                    onToggleOfficeNightInvert = superSuiteViewModel::setOfficeNightInvert,
                                    onSelectVaultAutoLock = superSuiteViewModel::setVaultAutoLockSeconds,
                                    onToggleVaultBiometric = superSuiteViewModel::setVaultBiometricEnabled,
                                    onClearHistory = {
                                        viewModel.clearRecentLocations()
                                        viewModel.clearTransferHistory()
                                    },
                                    onOpenOtgHealthCheck = viewModel::openOtgHealthCheck,
                                    onOpenStorageAccessDialog = { showStorageAccessDialog = true },
                                    onExportDiagnosticReport = viewModel::exportDeviceDiagnosticReport
                                )
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .widthIn(max = if (isExpanded) 1040.dp else 720.dp)
                                .padding(horizontal = 14.dp)
                        )
                    }
                }
            }
        }
    }

    // Modal Overlays, Sheets & Viewers
    if (showAppearanceSettingsSheet) {
        AppearanceSettingsSheet(
            preferences = preferences,
            onSelectAppearanceMode = viewModel::setAppearanceMode,
            onSelectThemeMode = viewModel::setThemeMode,
            onSelectAppMode = viewModel::setAppMode,
            onToggleShowHidden = viewModel::toggleShowHiddenFiles,
            onToggleVerifySha256 = viewModel::setVerifyTransfersSha256,
            onSelectCustomColors = superSuiteViewModel::setCustomThemeColors,
            onChangeGlassBlurIntensity = superSuiteViewModel::setGlassBlurIntensity,
            onSelectCornerStyle = superSuiteViewModel::setCornerStyle,
            onSelectAnimationStyle = superSuiteViewModel::setAnimationStyle,
            onResetCustomTheme = superSuiteViewModel::resetCustomTheme,
            onOpenOtgHealthCheck = viewModel::openOtgHealthCheck,
            onExportDiagnosticReport = viewModel::exportDeviceDiagnosticReport,
            onDismiss = { showAppearanceSettingsSheet = false }
        )
    }

    healthCheckState?.let { state ->
        OtgHealthCheckSheet(
            state = state,
            onRerunCheck = viewModel::runOtgHealthCheck,
            onRequestUsbPermission = viewModel::requestUsbHardwarePermission,
            onExportReport = viewModel::exportOtgHealthCheckReport,
            onDismiss = viewModel::closeOtgHealthCheck
        )
    }

    if (showSortSheet) {
        SortBottomSheet(
            currentField = preferences.sortField,
            currentDirection = preferences.sortDirection,
            foldersFirst = preferences.foldersFirst,
            onApply = viewModel::updateSort,
            onDismiss = { showSortSheet = false }
        )
    }

    if (showSavedMountsSheet) {
        SavedMountsSheet(
            otgRoots = savedOtgRoots,
            localRoots = savedLocalRoots,
            onJumpToRoot = viewModel::jumpToSavedRoot,
            onUnmountRoot = viewModel::removeSavedRoot,
            onMountNewFolder = { mountTabTreeLauncher.launch(null) },
            onDismiss = { showSavedMountsSheet = false }
        )
    }

    if (showRecentLocationsSheet) {
        RecentLocationsSheet(
            locations = recentLocations,
            onOpenLocation = viewModel::openRecentLocation,
            onClearHistory = viewModel::clearRecentLocations,
            onDismiss = { showRecentLocationsSheet = false }
        )
    }

    if (showStorageAccessDialog) {
        StorageAccessExplanationDialog(
            snapshot = storageAccess,
            onOpenSettingsOrRequest = ::launchStorageAccessRequest,
            onDismiss = { showStorageAccessDialog = false }
        )
    }

    pendingWriteRoutePrompt?.let { resolution ->
        WriteRouteRecoveryDialog(
            resolution = resolution,
            onRequestSafFolder = { volumeHint ->
                launchSafPickerForVolume(volumeHint)
            },
            onSwitchToUsbOtgMode = {
                viewModel.navigateToUsbOtgTab()
            },
            onUnlockNtfsOverride = { deviceId, partitionIndex ->
                viewModel.unlockNtfsReadWriteOverride(deviceId, partitionIndex)
            },
            onDismiss = viewModel::dismissWriteRoutePrompt
        )
    }

    if (showCreateDialog) {
        CreateFolderOrTextDialog(
            onCreateFolder = viewModel::createNewFolder,
            onCreateTextFile = viewModel::createNewTextFile,
            onDismiss = { showCreateDialog = false }
        )
    }

    dualPaneCreateSide?.let { side ->
        CreateFolderOrTextDialog(
            onCreateFolder = { name -> viewModel.createFolderInDualPane(side, name) },
            onCreateTextFile = { name, text -> viewModel.createTextFileInDualPane(side, name, text) },
            onDismiss = { dualPaneCreateSide = null }
        )
    }

    renameTarget?.let { target ->
        RenameItemDialog(
            item = target,
            onRename = { newName -> viewModel.renameItem(target, newName) },
            onDismiss = { renameTarget = null }
        )
    }

    dualPaneRenameTarget?.let { (side, target) ->
        RenameItemDialog(
            item = target,
            onRename = { newName -> viewModel.renameInDualPane(side, target, newName) },
            onDismiss = { dualPaneRenameTarget = null }
        )
    }

    if (batchRenameTargets.isNotEmpty()) {
        BatchRenameDialog(
            items = batchRenameTargets,
            existingSiblingNames = browserState.items.map { it.name }.toSet(),
            onConfirmRule = { rule ->
                viewModel.batchRenameWithRule(batchRenameTargets, rule)
            },
            onDismiss = { batchRenameTargets = emptyList() }
        )
    }

    if (zipTargets.isNotEmpty()) {
        CreateArchiveDialog(
            items = zipTargets,
            onConfirm = { archiveName, format, compressionLevel ->
                viewModel.createArchive(zipTargets, archiveName, format, compressionLevel)
            },
            onDismiss = { zipTargets = emptyList() }
        )
    }

    if (deleteTargets.isNotEmpty()) {
        DeleteConfirmDialog(
            items = deleteTargets,
            onConfirm = { viewModel.deleteItems(deleteTargets) },
            onDismiss = { deleteTargets = emptyList() }
        )
    }

    dualPaneDeleteTargets?.let { (side, items) ->
        if (items.isNotEmpty()) {
            DeleteConfirmDialog(
                items = items,
                onConfirm = { viewModel.deleteInDualPane(side, items) },
                onDismiss = { dualPaneDeleteTargets = null }
            )
        }
    }

    destinationSheetPayload?.let { (items, mode) ->
        DestinationFolderSheet(
            mode = mode,
            itemCount = items.size,
            savedRoots = dualPaneRoots,
            onSelectSavedRoot = { dest -> viewModel.startTransferToUri(items, dest.treeUri, mode) },
            onPickOtherFolder = {
                viewModel.stageExternalDestinationPicker(items, mode)
                transferTargetLauncher.launch(null)
            },
            onDismiss = { destinationSheetPayload = null }
        )
    }

    inspectorState?.let { state ->
        FileInspectorDialog(
            state = state,
            canWriteCurrentDir = canWriteCurrentDir,
            onCalculateHashes = viewModel::computeInspectorHashes,
            onCalculateFolderSize = viewModel::calculateInspectorFolderSize,
            onLoadPdfPage = viewModel::loadInspectorPdfPage,
            onStripExifMetadata = viewModel::stripInspectorExifMetadata,
            onExportChecksumSidecar = viewModel::exportInspectorChecksumSidecar,
            onDismiss = viewModel::closeInspector
        )
    }

    imageViewerState?.let { state ->
        BuiltInImageViewerDialog(
            state = state,
            onNavigateSibling = viewModel::navigateImageViewerSibling,
            onShare = { shareExternally(state.item) },
            onOpenExternal = { openExternally(state.item) },
            onDismiss = viewModel::closeImageViewer
        )
    }

    textViewerState?.let { state ->
        ProTextAndCsvEditorOverlay(
            state = state,
            defaultWordWrap = preferences.editorWordWrap,
            defaultFontSizeSp = preferences.editorFontSizeSp,
            csvDelimiterMode = preferences.csvDelimiterMode,
            onSaveContent = { newText, _ -> viewModel.saveTextViewerContent(newText) },
            onSaveAsCopy = viewModel::saveTextCopyToCurrentDir,
            onReloadWithEncoding = viewModel::changeTextViewerEncoding,
            onDismiss = viewModel::closeTextViewer
        )
    }

    if (vaultState.isSheetOpen) {
        SafeVaultSheet(
            isConfigured = preferences.vaultPinHash.isNotBlank(),
            isUnlocked = vaultState.isUnlocked,
            entries = vaultState.entries,
            isBusy = vaultState.isBusy,
            errorMessage = vaultState.errorMessage,
            onSetNewPin = superSuiteViewModel::createVaultPin,
            onUnlockWithPin = superSuiteViewModel::unlockVault,
            onLockVault = superSuiteViewModel::lockVaultNow,
            onImportFileIntoVault = { vaultImportLauncher.launch(arrayOf("*/*")) },
            onRestoreEntry = superSuiteViewModel::restoreVaultEntry,
            onDeleteEntry = superSuiteViewModel::deleteVaultEntry,
            onDismiss = superSuiteViewModel::closeSafeVaultSheet
        )
    }

    if (appManagerState.isSheetOpen) {
        AppManagerSheet(
            apps = appManagerState.apps,
            isLoading = appManagerState.isLoading,
            includeSystemApps = appManagerState.includeSystemApps,
            exportingPackage = appManagerState.exportingPackage,
            hasUsbOtgMounted = mountedUsbPartitions.isNotEmpty() || savedOtgRoots.isNotEmpty(),
            onToggleIncludeSystem = superSuiteViewModel::reloadInstalledApps,
            onExportAppLocal = superSuiteViewModel::exportAppToLocal,
            onExportAppToUsb = { app ->
                superSuiteViewModel.exportAppToCustomStream(app) { fileName, tempFile ->
                    viewModel.exportTempFileToFirstMountedUsb(fileName, tempFile)
                }
            },
            onOpenSystemAppInfo = { pkg ->
                runCatching { context.startActivity(superSuiteViewModel.buildSystemAppInfoIntent(pkg)) }
            },
            onDismiss = superSuiteViewModel::closeAppManagerSheet
        )
    }

    if (isRecycleBinOpen) {
        RecycleBinSheet(
            items = trashItems,
            onRestore = superSuiteViewModel::restoreTrashItem,
            onDeletePermanently = superSuiteViewModel::deleteTrashItemPermanently,
            onEmptyTrash = superSuiteViewModel::emptyTrash,
            onDismiss = superSuiteViewModel::closeRecycleBinSheet
        )
    }

    if (mediaState.isFullAudioPlayerOpen && (mediaState.hasActiveAudioSession || mediaState.audioQueueSlotCounts.any { it > 0 })) {
        UniversalAudioPlayerSheet(
            state = mediaState,
            onTogglePlayPause = superSuiteViewModel.mediaController::toggleAudioPlayPause,
            onSeekTo = superSuiteViewModel.mediaController::seekAudioTo,
            onPrevious = superSuiteViewModel.mediaController::previousAudioTrack,
            onNext = superSuiteViewModel.mediaController::nextAudioTrack,
            onToggleShuffle = superSuiteViewModel.mediaController::toggleShuffle,
            onCycleRepeat = superSuiteViewModel.mediaController::cycleRepeatMode,
            onSelectSpeed = superSuiteViewModel.mediaController::setAudioSpeed,
            onSelectPitch = superSuiteViewModel.mediaController::setAudioPitch,
            onSelectSleepTimerMinutes = superSuiteViewModel.mediaController::setSleepTimerMinutes,
            onOpenEqualizer = { superSuiteViewModel.mediaController.setEqualizerSheetOpen(true) },
            onPlayQueueIndex = superSuiteViewModel.mediaController::playQueueTrackAt,
            onRemoveQueueIndex = superSuiteViewModel.mediaController::removeFromAudioQueue,
            onMoveQueueItem = superSuiteViewModel.mediaController::moveQueueItem,
            onSwitchQueueSlot = superSuiteViewModel.mediaController::switchAudioQueueSlot,
            onToggleAbLoop = superSuiteViewModel.mediaController::toggleAudioAbLoop,
            onStopAndClear = superSuiteViewModel.mediaController::stopAndClearAudio,
            onDismiss = { superSuiteViewModel.mediaController.setFullAudioPlayerOpen(false) }
        )
    }

    if (mediaState.isEqualizerSheetOpen) {
        AudioEqualizerSheet(
            state = mediaState,
            onSelectPreset = superSuiteViewModel::setEqualizerPreset,
            onChangeBandLevel = superSuiteViewModel.mediaController::setEqBandLevel,
            onChangeBassBoost = superSuiteViewModel.mediaController::setBassBoostStrength,
            onChangeLoudnessGain = superSuiteViewModel.mediaController::setLoudnessGainMb,
            onDismiss = { superSuiteViewModel.mediaController.setEqualizerSheetOpen(false) }
        )
    }

    if (officeReaderState.isOpen) {
        OfflineOfficeReaderOverlay(
            state = officeReaderState,
            defaultFontSizeSp = preferences.editorFontSizeSp,
            nightInvertEnabled = preferences.officeNightInvert,
            onToggleNightInvert = superSuiteViewModel::setOfficeNightInvert,
            onSelectPdfPage = superSuiteViewModel::selectPdfPage,
            onOpenExternalFallback = { officeReaderState.node?.let(::openNodeExternally) },
            onClose = superSuiteViewModel::closeOfficeReader
        )
    }

    if (mediaState.isVideoPlayerOpen) {
        UniversalVideoPlayerOverlay(
            state = mediaState,
            doubleTapSeekSeconds = preferences.doubleTapSeekSeconds,
            onAttachTextureView = superSuiteViewModel.mediaController::attachVideoTextureView,
            onDetachTextureView = superSuiteViewModel.mediaController::detachVideoTextureView,
            onTogglePlayPause = superSuiteViewModel.mediaController::toggleVideoPlayPause,
            onSeekTo = superSuiteViewModel.mediaController::seekVideoTo,
            onSeekBy = superSuiteViewModel.mediaController::seekVideoBy,
            onNextVideo = superSuiteViewModel.mediaController::playNextVideoInQueue,
            onPreviousVideo = superSuiteViewModel.mediaController::playPreviousVideoInQueue,
            onSelectSpeed = superSuiteViewModel.mediaController::setVideoSpeed,
            onSelectAspectMode = superSuiteViewModel.mediaController::setVideoAspectMode,
            onCycleAspectMode = superSuiteViewModel.mediaController::cycleVideoAspectMode,
            onZoomIn = superSuiteViewModel.mediaController::zoomVideoIn,
            onZoomOut = superSuiteViewModel.mediaController::zoomVideoOut,
            onPinchTransform = superSuiteViewModel.mediaController::applyVideoPinchTransform,
            onResetZoom = superSuiteViewModel.mediaController::resetVideoZoom,
            onCycleRepeatMode = superSuiteViewModel.mediaController::cycleVideoRepeatMode,
            onSelectSleepTimerMinutes = superSuiteViewModel.mediaController::setVideoSleepTimerMinutes,
            onToggleBackgroundPlay = superSuiteViewModel.mediaController::toggleVideoBackgroundPlay,
            onSwitchToBackgroundAudio = superSuiteViewModel.mediaController::switchActiveVideoToBackgroundAudio,
            onToggleLock = superSuiteViewModel.mediaController::toggleVideoLock,
            onSelectAudioTrack = superSuiteViewModel.mediaController::selectVideoAudioTrack,
            onSelectEmbeddedSubtitle = superSuiteViewModel.mediaController::selectEmbeddedSubtitleTrack,
            onPickSubtitleFile = { subtitlePickerLauncher.launch(arrayOf("*/*")) },
            onAdjustSubtitleSync = superSuiteViewModel.mediaController::adjustSubtitleSyncOffset,
            onResetSubtitleSync = superSuiteViewModel.mediaController::resetSubtitleSyncOffset,
            onChangeSubtitleSize = superSuiteViewModel.mediaController::setSubtitleSizeMultiplier,
            onClearSubtitles = superSuiteViewModel.mediaController::clearSubtitles,
            onToggleAbLoop = superSuiteViewModel.mediaController::toggleVideoAbLoop,
            onToggleMirror = superSuiteViewModel.mediaController::toggleVideoMirror,
            onToggleNightFilter = superSuiteViewModel.mediaController::toggleVideoNightFilter,
            onSelectVolumeBoostPercent = superSuiteViewModel.mediaController::setVideoVolumeBoostPercent,
            onCaptureSnapshot = superSuiteViewModel::captureAndSaveVideoSnapshot,
            onOpenExternalFallback = { mediaState.activeVideoNode?.let(::openNodeExternally) },
            onClose = superSuiteViewModel.mediaController::closeVideoPlayer
        )
    }

    splitJoinTarget?.let { target ->
        FileSplitJoinDialog(
            target = target,
            siblingParts = viewModel.findSiblingSplitParts(target),
            onSplit = { chunkBytes -> viewModel.splitFile(target, chunkBytes) },
            onJoin = { parts, outName -> viewModel.joinSplitParts(parts, outName) },
            onDismiss = { splitJoinTarget = null }
        )
    }

    recursiveSearchState?.let { searchState ->
        RecursiveSearchSheet(
            state = searchState,
            onRunSearch = viewModel::runRecursiveSearch,
            onCancelSearch = viewModel::cancelRecursiveSearch,
            onSelectResult = { item ->
                if (item.isDirectory) viewModel.openInspector(item)
                else handlePrimaryFileTap(item)
            },
            onDismiss = viewModel::closeRecursiveSearch
        )
    }

    duplicateFinderState?.let { dupState ->
        DuplicateFinderSheet(
            state = dupState,
            canWrite = canWriteCurrentDir,
            onDeleteSelectedDuplicates = viewModel::deleteItems,
            onInspectFile = viewModel::openInspector,
            onDismiss = viewModel::closeDuplicateFinder
        )
    }

    archiveBrowserState?.let { state ->
        ArchiveBrowserSheet(
            state = state,
            canWriteCurrentDir = canWriteCurrentDir,
            onToggleEntrySelection = viewModel::toggleArchiveEntrySelection,
            onClearSelection = viewModel::clearArchiveEntrySelection,
            onSelectAllEntries = viewModel::selectAllArchiveEntries,
            onTestIntegrity = viewModel::testOpenArchiveIntegrity,
            onExtractHere = { selectedOnly, password ->
                viewModel.extractFromArchiveBrowser(
                    extractIntoSubfolder = false,
                    selectedOnly = selectedOnly,
                    password = password
                )
            },
            onExtractToSubfolder = { selectedOnly, password ->
                viewModel.extractFromArchiveBrowser(
                    extractIntoSubfolder = true,
                    selectedOnly = selectedOnly,
                    password = password
                )
            },
            onDismiss = viewModel::closeArchiveBrowser
        )
    }

    storageAnalysisState?.let { analysis ->
        StorageAnalysisSheet(
            state = analysis,
            onInspectFile = viewModel::openInspector,
            onDismiss = viewModel::closeStorageAnalysis
        )
    }

    directoryCompareState?.let { compareState ->
        DirectoryCompareSyncSheet(
            state = compareState,
            onExecuteSyncPlan = viewModel::executeSafeSyncPlan,
            onDismiss = viewModel::closeDirectoryCompare
        )
    }

    if (showTransferQueueSheet) {
        TransferQueueSheet(
            jobs = transferQueueJobs,
            history = transferHistory,
            verifySha256Enabled = preferences.verifyTransfersSha256,
            defaultConflictPolicy = preferences.conflictPolicy,
            onToggleVerifySha256 = viewModel::setVerifyTransfersSha256,
            onSelectConflictPolicy = viewModel::setConflictPolicy,
            onTogglePauseActive = viewModel::togglePauseActiveTransfer,
            onCancelOrRemoveJob = viewModel::cancelOrRemoveTransferJob,
            onRetryJob = viewModel::retryTransferJob,
            onClearFinishedJobs = viewModel::clearFinishedTransferJobs,
            onClearHistory = viewModel::clearTransferHistory,
            onDismiss = { showTransferQueueSheet = false }
        )
    }

    pendingConflict?.let { prompt ->
        TransferConflictDialog(
            prompt = prompt,
            onResolve = viewModel::resolveTransferConflict
        )
    }

    if (transferProgress.isActive && !transferProgressMinimized && pendingConflict == null) {
        val isQueuedCopyOrMove = transferProgress.mode == TransferMode.COPY || transferProgress.mode == TransferMode.MOVE
        TransferProgressDialog(
            state = transferProgress,
            isPaused = isQueuedCopyOrMove && isTransferPaused,
            onTogglePause = if (isQueuedCopyOrMove) viewModel::togglePauseActiveTransfer else null,
            onMinimizeToQueue = if (isQueuedCopyOrMove) {
                {
                    transferProgressMinimized = true
                    showTransferQueueSheet = true
                }
            } else null,
            onCancel = viewModel::cancelActiveTransfer
        )
    }

    interruptedCheckpoint?.let { checkpoint ->
        AlertDialog(
            onDismissRequest = viewModel::dismissInterruptedTransferCheckpoint,
            modifier = Modifier.testTag("interrupted_transfer_dialog"),
            title = {
                Text(
                    text = "Interrupted ${checkpoint.mode.label}",
                    style = MaterialTheme.typography.titleMedium
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Android stopped the previous session while \"${checkpoint.label}\" was writing to \"${checkpoint.destinationLabel}\".",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    val progressSummary = buildString {
                        append("Recorded checkpoint: ${checkpoint.completedFiles}/${checkpoint.totalFiles} files")
                        if (checkpoint.totalBytes > 0L) {
                            append(" (${FileFormatting.formatFileSize(checkpoint.bytesTransferred)} / ${FileFormatting.formatFileSize(checkpoint.totalBytes)})")
                        }
                    }
                    Text(
                        text = progressSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "BladeRunner OTG never silently restarts interrupted copy or move operations. Inspect the destination folder to verify completed files or remove any leftover temporary .br_tmp files.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = viewModel::cleanupInterruptedTransferTempFiles,
                        modifier = Modifier.testTag("interrupted_transfer_cleanup_button")
                    ) {
                        Text("Clean Up Temp Files")
                    }
                    Button(
                        onClick = viewModel::openInterruptedTransferDestination,
                        modifier = Modifier.testTag("interrupted_transfer_open_dest_button")
                    ) {
                        Text("Inspect Destination")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissInterruptedTransferCheckpoint,
                    modifier = Modifier.testTag("interrupted_transfer_dismiss_button")
                ) {
                    Text("Dismiss")
                }
            }
        )
    }

    pendingXapkPromptItem?.let { xapkItem ->
        AlertDialog(
            onDismissRequest = { pendingXapkPromptItem = null },
            modifier = Modifier.testTag("xapk_action_dialog"),
            title = { Text("XAPK / Split-APK Bundle") },
            text = {
                Text(
                    text = "Extract \"${xapkItem.name}\" into standalone .apk file(s) using BladeRunner's offline APK ↔ XAPK Converter, or open externally?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingXapkPromptItem = null
                        viewModel.convertXapkToApks(xapkItem)
                    },
                    modifier = Modifier.testTag("xapk_extract_apks_btn")
                ) {
                    Text("Extract → APK")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            pendingXapkPromptItem = null
                            openExternally(xapkItem)
                        }
                    ) {
                        Text("Open Externally")
                    }
                    TextButton(onClick = { pendingXapkPromptItem = null }) {
                        Text("Cancel")
                    }
                }
            }
        )
    }
}

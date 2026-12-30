package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.example.data.AppPreferencesRepository
import com.example.data.FileCategory
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.SavedFolderRoot
import com.example.data.analysis.FileAnalysisTools
import com.example.data.archive.ArchiveEngine
import com.example.data.archive.ArchiveFormat
import com.example.data.archive.MultiFormatArchiveEngine
import com.example.data.archive.SmartArchiveSettings
import com.example.data.automation.QueueJobKind
import com.example.data.automation.QueueJobStatus
import com.example.data.automation.TransferQueueEngine
import com.example.data.media.Media3SessionHost
import com.example.data.productivity.OfficeReaderEngine
import com.example.data.security.SecurityVaultEngine
import com.example.data.storage.BrowseCategoryKind
import com.example.data.storage.DeviceBrowseSnapshot
import com.example.data.storage.DeviceStorageDiscovery
import com.example.data.storage.MediaStoreCategoryRepository
import com.example.data.storage.RecycleBinStore
import com.example.data.storage.StorageAccessCoordinator
import com.example.data.storage.UniversalStorageRouter
import com.example.data.storage.UsbBlockStorageEngine
import com.example.ui.apk.ApkManagerScreen
import com.example.ui.archive.CompressArchiveDialog
import com.example.ui.archive.ExtractArchiveDialog
import com.example.ui.automation.AutomationCenterScreen
import com.example.ui.browser.FileBrowserScreen
import com.example.ui.browser.RecycleBinScreen
import com.example.ui.cloud.CloudStorageScreen
import com.example.ui.home.CategoryBrowserUiState
import com.example.ui.home.CategoryExplorerScreen
import com.example.ui.media.AudioPlayerOverlay
import com.example.ui.media.VideoPlayerOverlay
import com.example.ui.network.NetworkAndDownloadScreen
import com.example.ui.office.ImageViewerOverlay
import com.example.ui.office.PdfViewerOverlay
import com.example.ui.office.TextHexEditorOverlay
import com.example.ui.permissions.PermissionControlScreen
import com.example.ui.productivity.ProductivityStudioScreen
import com.example.ui.settings.SuperSettingsScreen
import com.example.ui.suites.ActiveSubSuite
import com.example.ui.suites.SuiteHubScreen
import com.example.ui.theme.BladeRunnerTheme
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall
import com.example.ui.tools.ToolkitScreen
import com.example.ui.usb.UsbInspectorScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@androidx.media3.common.util.UnstableApi
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { BladeRunnerSuperApp() }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) Media3SessionHost.releaseSharedPlayer()
    }
}

private enum class MainTab(val label: String) {
    HOME("Home"),
    BROWSE("Files"),
    TOOLS("Suites"),
    CLOUD("Cloud"),
    SETTINGS("Settings")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BladeRunnerSuperApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefsRepo = remember { AppPreferencesRepository(context) }
    val preferences by prefsRepo.state.collectAsState()
    val accessCoordinator = remember { StorageAccessCoordinator(context) }
    val usbEngine = remember { UsbBlockStorageEngine(context) }
    val router = remember { UniversalStorageRouter(context, usbEngine) }
    val categoryRepo = remember { MediaStoreCategoryRepository(context, accessCoordinator) }
    val queueEngine = remember { TransferQueueEngine(context) }
    val queueJobs by queueEngine.jobs.collectAsState()
    val trashStore = remember { RecycleBinStore(context) }

    var selectedTab by remember { mutableIntStateOf(0) }
    var activeSubSuite by remember { mutableStateOf<ActiveSubSuite?>(null) }
    var inspectApkPath by remember { mutableStateOf<String?>(null) }
    var overview by remember { mutableStateOf(DeviceBrowseSnapshot()) }
    var activeCategory by remember { mutableStateOf<BrowseCategoryKind?>(null) }
    var categoryState by remember { mutableStateOf(CategoryBrowserUiState()) }

    val volumes = remember { DeviceStorageDiscovery.discoverVolumes(context) }
    var currentDirUri by remember { mutableStateOf<Uri>(router.defaultInternalRootUri()) }
    val backStack = remember { mutableStateOf<List<Uri>>(emptyList()) }
    var browserItems by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var browserLoading by remember { mutableStateOf(false) }
    var browserError by remember { mutableStateOf<String?>(null) }
    var clipboardItem by remember { mutableStateOf<FileItem?>(null) }
    var clipboardIsMove by remember { mutableStateOf(false) }

    // Overlays & dialogs
    var activeVideo by remember { mutableStateOf<FileItem?>(null) }
    var activeAudio by remember { mutableStateOf<Pair<FileItem, List<FileItem>>?>(null) }
    var activeText by remember { mutableStateOf<FileItem?>(null) }
    var activePdf by remember { mutableStateOf<FileItem?>(null) }
    var activeImage by remember { mutableStateOf<FileItem?>(null) }
    var extractTarget by remember { mutableStateOf<FileItem?>(null) }
    var compressTarget by remember { mutableStateOf<FileItem?>(null) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<FileItem?>(null) }
    var renameText by remember { mutableStateOf("") }
    var infoDialogText by remember { mutableStateOf<Pair<String, String>?>(null) }

    fun refreshBrowser(uri: Uri = currentDirUri) {
        browserLoading = true
        browserError = null
        scope.launch {
            router.listDirectory(uri, showHidden = preferences.showHiddenFiles)
                .onSuccess { browserItems = it }
                .onFailure { browserError = it.message ?: "Unable to read folder." }
            browserLoading = false
        }
    }

    fun openCategory(kind: BrowseCategoryKind) {
        activeCategory = kind
        categoryState = CategoryBrowserUiState(kind = kind, items = emptyList(), isLoading = true)
        scope.launch {
            val list = categoryRepo.loadFilesForCategory(kind)
            categoryState = CategoryBrowserUiState(kind = kind, items = list, isLoading = false)
        }
    }

    fun openApkInspector(item: FileItem) {
        if (item.uri.scheme == "file") {
            inspectApkPath = item.uri.path
            selectedTab = MainTab.TOOLS.ordinal
            activeSubSuite = ActiveSubSuite.APK_MANAGER
        } else {
            Toast.makeText(context, "Copy APK to Internal Storage to inspect & install via PackageInstaller.", Toast.LENGTH_LONG).show()
        }
    }

    fun openFileItem(item: FileItem, siblings: List<FileItem> = browserItems) {
        if (item.isDirectory) {
            backStack.value = backStack.value + currentDirUri
            currentDirUri = item.uri
            selectedTab = MainTab.BROWSE.ordinal
            activeSubSuite = null
            prefsRepo.recordRecentPath(item.uriString)
            refreshBrowser(item.uri)
            return
        }
        val ext = item.name.substringAfterLast('.', "").lowercase()
        when {
            item.category == FileCategory.VIDEOS -> activeVideo = item
            item.category == FileCategory.AUDIO -> activeAudio = item to siblings.filter { it.category == FileCategory.AUDIO }
            item.category == FileCategory.IMAGES -> activeImage = item
            ext == "pdf" -> activePdf = item
            ext == "apk" -> openApkInspector(item)
            OfficeReaderEngine.isOfficePreviewable(item.name) && item.uri.scheme == "file" -> {
                scope.launch {
                    val res = withContext(Dispatchers.IO) { OfficeReaderEngine.extractReadablePreview(File(item.uri.path.orEmpty())) }
                    infoDialogText = item.name to res.getOrElse { "Preview error: ${it.message}" }
                }
            }
            item.isArchiveContainer -> extractTarget = item
            else -> activeText = item
        }
    }

    fun moveItemToTrashOrDelete(item: FileItem, onDone: () -> Unit) {
        scope.launch {
            if (item.uri.scheme == "file") {
                val res = withContext(Dispatchers.IO) { trashStore.moveToTrash(File(item.uri.path.orEmpty())) }
                res.onSuccess {
                    queueEngine.recordCompleted(QueueJobKind.DELETE, item.name, "Moved to Recycle Bin", item.sizeBytes)
                    Toast.makeText(context, "Moved ${item.name} to Recycle Bin", Toast.LENGTH_SHORT).show()
                    onDone()
                }.onFailure {
                    Toast.makeText(context, it.message ?: "Delete failed", Toast.LENGTH_LONG).show()
                }
            } else {
                router.deleteItem(item).onSuccess {
                    Toast.makeText(context, "Deleted ${item.name}", Toast.LENGTH_SHORT).show()
                    onDone()
                }
            }
        }
    }

    fun shareItem(item: FileItem) {
        val shareUri = if (item.uri.scheme == "file") {
            runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(item.uri.path.orEmpty()))
            }.getOrNull() ?: item.uri
        } else item.uri
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, shareUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Share ${item.name}")) }
    }

    val pinCloudLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val label = treeUri.lastPathSegment?.substringAfterLast(':')?.ifBlank { "Cloud Storage" } ?: "Cloud Storage"
            prefsRepo.update { p ->
                p.copy(savedCloudRoots = p.savedCloudRoots.filterNot { it.uriString == treeUri.toString() } + SavedFolderRoot(treeUri.toString(), label))
            }
            Toast.makeText(context, "Pinned $label", Toast.LENGTH_SHORT).show()
        }
    }

    val openSingleFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { fileUri ->
        if (fileUri != null) {
            val name = fileUri.lastPathSegment?.substringAfterLast('/') ?: "document"
            val mime = context.contentResolver.getType(fileUri).orEmpty().ifBlank { "application/octet-stream" }
            val item = FileItem(
                uri = fileUri,
                uriString = fileUri.toString(),
                name = name,
                mimeType = mime,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis(),
                isDirectory = false,
                category = FileFormatting.classifyCategory(name, mime, false),
                canRead = true,
                canWrite = false
            )
            openFileItem(item, listOf(item))
        }
    }

    LaunchedEffect(Unit) {
        overview = categoryRepo.loadBrowseOverview()
        refreshBrowser(currentDirUri)
    }

    LaunchedEffect(preferences.showHiddenFiles) {
        if (selectedTab == MainTab.BROWSE.ordinal) refreshBrowser(currentDirUri)
    }

    BackHandler(enabled = activeSubSuite != null || activeCategory != null || (selectedTab == MainTab.BROWSE.ordinal && backStack.value.isNotEmpty())) {
        when {
            activeSubSuite != null -> { activeSubSuite = null; inspectApkPath = null }
            activeCategory != null -> activeCategory = null
            selectedTab == MainTab.BROWSE.ordinal && backStack.value.isNotEmpty() -> {
                val prev = backStack.value.last()
                backStack.value = backStack.value.dropLast(1)
                currentDirUri = prev
                refreshBrowser(prev)
            }
        }
    }

    val activeJobsCount = queueJobs.count { it.status == QueueJobStatus.RUNNING || it.status == QueueJobStatus.QUEUED }

    BladeRunnerTheme(
        appearanceMode = preferences.appearanceMode,
        themeMode = preferences.themeMode,
        customPrimaryArgb = preferences.customPrimaryArgb,
        customSecondaryArgb = preferences.customSecondaryArgb,
        cornerStyle = preferences.cornerStyle
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 700.dp

            val mainBody: @Composable (Modifier) -> Unit = { bodyMod ->
                Box(modifier = bodyMod.padding(horizontal = 14.dp)) {
                    when {
                        activeSubSuite != null -> Column(modifier = Modifier.fillMaxSize()) {
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { activeSubSuite = null; inspectApkPath = null }) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                                }
                                Text(activeSubSuite?.title.orEmpty(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            }
                            when (activeSubSuite) {
                                ActiveSubSuite.PERMISSIONS -> PermissionControlScreen(
                                    offlineOnlyMode = preferences.offlineOnlyMode,
                                    onToggleOfflineOnlyMode = { prefsRepo.update { p -> p.copy(offlineOnlyMode = it) } }
                                )
                                ActiveSubSuite.AUTOMATION -> AutomationCenterScreen(
                                    jobs = queueJobs,
                                    onCancelJob = { queueEngine.cancel(it) },
                                    onDismissJob = { queueEngine.dismiss(it) },
                                    onClearFinished = { queueEngine.clearFinished() }
                                )
                                ActiveSubSuite.USB_INSPECTOR -> UsbInspectorScreen()
                                ActiveSubSuite.APK_MANAGER -> ApkManagerScreen(inspectedApkPath = inspectApkPath)
                                ActiveSubSuite.NETWORK_DOWNLOADS -> NetworkAndDownloadScreen(
                                    offlineOnlyMode = preferences.offlineOnlyMode,
                                    onToggleOfflineOnlyMode = { prefsRepo.update { p -> p.copy(offlineOnlyMode = it) } }
                                )
                                ActiveSubSuite.RECYCLE_BIN -> RecycleBinScreen(trashStore = trashStore)
                                ActiveSubSuite.PRODUCTIVITY -> ProductivityStudioScreen()
                                ActiveSubSuite.DISK_TOOLS -> ToolkitScreen()
                                null -> Unit
                            }
                        }

                        activeCategory != null -> CategoryExplorerScreen(
                            state = categoryState,
                            storageAccess = accessCoordinator.currentSnapshot(),
                            onBack = { activeCategory = null },
                            onRefresh = { activeCategory?.let(::openCategory) },
                            onRequestAllFilesAccess = { runCatching { context.startActivity(accessCoordinator.buildAllFilesSettingsIntent()) } },
                            onItemClick = { item, list -> openFileItem(item, list) },
                            onCopyItem = { clipboardItem = it; clipboardIsMove = false; Toast.makeText(context, "Copied ${it.name}", Toast.LENGTH_SHORT).show() },
                            onCutItem = { clipboardItem = it; clipboardIsMove = true; Toast.makeText(context, "Ready to move ${it.name}", Toast.LENGTH_SHORT).show() },
                            onRenameItem = { renameTarget = it; renameText = it.name },
                            onDeleteItem = { item -> moveItemToTrashOrDelete(item) { activeCategory?.let(::openCategory) } },
                            onInspectItem = { item ->
                                scope.launch {
                                    val msg = if (item.uri.scheme == "file") {
                                        withContext(Dispatchers.IO) {
                                            val f = File(item.uri.path.orEmpty())
                                            val r = FileAnalysisTools.computeHashes(f)
                                            val sig = SecurityVaultEngine.inspectFileSignature(f)
                                            "Type: ${sig.detectedType}\nMagic: ${sig.magicHex}\n" +
                                                (sig.suspiciousWarning?.let { "\n$it\n" } ?: "") +
                                                "\nSize: ${FileFormatting.formatFileSize(r.sizeBytes)}\n\nMD5:\n${r.md5}\n\nSHA-1:\n${r.sha1}\n\nSHA-256:\n${r.sha256}"
                                        }
                                    } else "Size: ${FileFormatting.formatFileSize(item.sizeBytes)}\nURI: ${item.uriString}"
                                    infoDialogText = item.name to msg
                                }
                            },
                            onShareItem = ::shareItem,
                            onExtractArchiveItem = { extractTarget = it }
                        )

                        selectedTab == MainTab.HOME.ordinal -> LazyColumn(
                            modifier = Modifier.fillMaxSize().testTag("home_dashboard_screen"),
                            contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item {
                                Column {
                                    Text("BladeRunner OTG File Manager", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                                    Text(
                                        "${preferences.appMode.label} • v${BuildConfig.VERSION_NAME} • ${if (preferences.offlineOnlyMode) "Offline-Only ON" else "Network Enabled"}",
                                        style = TelemetryMonoSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            item {
                                val access = accessCoordinator.currentSnapshot()
                                if (!access.isEnhancedStorageGranted) {
                                    GlassCard(modifier = Modifier.fillMaxWidth(), highlighted = true) {
                                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text("Unlock Full Device Access", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                            Text("Open the Permission Control Center or grant All Files Access to browse every folder, archive, APK, and OTG drive.", style = MaterialTheme.typography.bodySmall)
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Button(onClick = { runCatching { context.startActivity(accessCoordinator.buildAllFilesSettingsIntent()) } }) {
                                                    Text("All Files Access")
                                                }
                                                TextButton(onClick = { activeSubSuite = ActiveSubSuite.PERMISSIONS }) { Text("Permissions") }
                                            }
                                        }
                                    }
                                }
                            }
                            item { Text("SMART CATEGORIES", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
                            item {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    BrowseCategoryKind.entries.forEach { kind ->
                                        val metric = overview.categoryMetrics[kind]
                                        GlassCard(
                                            modifier = Modifier.fillMaxWidth(0.47f).clip(RoundedCornerShape(16.dp)).clickable { openCategory(kind) }.testTag("cat_card_${kind.name.lowercase()}")
                                        ) {
                                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(kind.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                                Text(
                                                    if (metric != null) "${metric.itemCount} • ${FileFormatting.formatFileSize(metric.totalBytes)}" else kind.subtitle,
                                                    style = TelemetryMonoSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                GlassCard(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { activeSubSuite = ActiveSubSuite.AUTOMATION }) {
                                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("SMART ARCHIVE & QUEUE STATUS", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                        Text(
                                            "Extract→Delete: ${if (preferences.deleteSourceAfterExtract) "ON" else "OFF"} • Preserve Originals: ${if (preferences.preserveOriginalFiles) "ON" else "OFF"} • Active Jobs: $activeJobsCount",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                            }
                        }

                        selectedTab == MainTab.BROWSE.ordinal -> FileBrowserScreen(
                            currentUri = currentDirUri,
                            currentTitle = currentDirUri.lastPathSegment?.ifBlank { "Storage" } ?: "Storage",
                            volumes = volumes,
                            items = browserItems,
                            isLoading = browserLoading,
                            errorMessage = browserError,
                            clipboardItem = clipboardItem,
                            clipboardIsMove = clipboardIsMove,
                            isBookmarked = preferences.bookmarks.any { it.uriString == currentDirUri.toString() },
                            canNavigateUp = backStack.value.isNotEmpty(),
                            onNavigateUp = {
                                val prev = backStack.value.lastOrNull() ?: return@FileBrowserScreen
                                backStack.value = backStack.value.dropLast(1)
                                currentDirUri = prev
                                refreshBrowser(prev)
                            },
                            onToggleBookmark = {
                                val cur = currentDirUri.toString()
                                val label = currentDirUri.lastPathSegment?.ifBlank { "Folder" } ?: "Folder"
                                prefsRepo.update { p ->
                                    val exists = p.bookmarks.any { it.uriString == cur }
                                    p.copy(bookmarks = if (exists) p.bookmarks.filterNot { it.uriString == cur } else p.bookmarks + SavedFolderRoot(cur, label))
                                }
                            },
                            onOpenRecycleBin = { activeSubSuite = ActiveSubSuite.RECYCLE_BIN },
                            onSelectVolume = { vol ->
                                backStack.value = emptyList()
                                currentDirUri = Uri.fromFile(File(vol.path))
                                refreshBrowser(currentDirUri)
                            },
                            onRefresh = { refreshBrowser() },
                            onCreateFolder = { newFolderName = ""; showNewFolderDialog = true },
                            onPasteHere = {
                                val src = clipboardItem ?: return@FileBrowserScreen
                                val moveFlag = clipboardIsMove
                                val destUri = currentDirUri
                                queueEngine.enqueueAndRun(
                                    kind = if (moveFlag) QueueJobKind.MOVE else QueueJobKind.COPY,
                                    title = src.name,
                                    bytesTotal = src.sizeBytes
                                ) { _ ->
                                    val result = router.copyOrMoveFile(src, destUri, moveFlag).getOrThrow()
                                    withContext(Dispatchers.Main) {
                                        if (moveFlag) clipboardItem = null
                                        refreshBrowser(destUri)
                                    }
                                    "${if (moveFlag) "Moved" else "Copied"} $result"
                                }
                                Toast.makeText(context, "Queued ${if (moveFlag) "move" else "copy"} in Automation Center", Toast.LENGTH_SHORT).show()
                            },
                            onClearClipboard = { clipboardItem = null },
                            onItemClick = { openFileItem(it, browserItems) },
                            onCopyItem = { clipboardItem = it; clipboardIsMove = false; Toast.makeText(context, "Copied ${it.name}", Toast.LENGTH_SHORT).show() },
                            onCutItem = { clipboardItem = it; clipboardIsMove = true; Toast.makeText(context, "Ready to move ${it.name}", Toast.LENGTH_SHORT).show() },
                            onRenameItem = { renameTarget = it; renameText = it.name },
                            onDeleteItem = { item -> moveItemToTrashOrDelete(item) { refreshBrowser() } },
                            onCompressItem = { compressTarget = it },
                            onExtractItem = { extractTarget = it },
                            onTestArchiveItem = { item ->
                                scope.launch {
                                    if (item.uri.scheme == "file") {
                                        val report = withContext(Dispatchers.IO) { ArchiveEngine.testZipIntegrity(File(item.uri.path.orEmpty())) }
                                        infoDialogText = "Integrity: ${report.archiveName}" to if (report.isHealthy) {
                                            "Healthy! Checked ${report.totalEntries} entries with zero CRC32 errors."
                                        } else {
                                            "Issues found:\n" + report.corruptedEntries.take(10).joinToString("\n")
                                        }
                                    }
                                }
                            },
                            onInspectHashesItem = { item ->
                                scope.launch {
                                    if (item.uri.scheme == "file" && !item.isDirectory) {
                                        val msg = withContext(Dispatchers.IO) {
                                            val f = File(item.uri.path.orEmpty())
                                            val r = FileAnalysisTools.computeHashes(f)
                                            val sig = SecurityVaultEngine.inspectFileSignature(f)
                                            "Type: ${sig.detectedType}\nMagic: ${sig.magicHex}\n" +
                                                (sig.suspiciousWarning?.let { "\n$it\n" } ?: "") +
                                                "\nSize: ${FileFormatting.formatFileSize(r.sizeBytes)}\n\nMD5:\n${r.md5}\n\nSHA-1:\n${r.sha1}\n\nSHA-256:\n${r.sha256}"
                                        }
                                        infoDialogText = item.name to msg
                                    }
                                }
                            },
                            onInspectApkItem = ::openApkInspector,
                            onShareItem = ::shareItem,
                            onBatchTrash = { list ->
                                scope.launch {
                                    var moved = 0
                                    withContext(Dispatchers.IO) {
                                        list.forEach { it ->
                                            if (it.uri.scheme == "file" && trashStore.moveToTrash(File(it.uri.path.orEmpty())).isSuccess) moved++
                                        }
                                    }
                                    Toast.makeText(context, "Moved $moved item(s) to Recycle Bin", Toast.LENGTH_SHORT).show()
                                    refreshBrowser()
                                }
                            },
                            onComparePair = { a, b ->
                                scope.launch {
                                    if (a.uri.scheme == "file" && b.uri.scheme == "file") {
                                        val msg = withContext(Dispatchers.IO) {
                                            val ha = FileAnalysisTools.computeHashes(File(a.uri.path.orEmpty()))
                                            val hb = FileAnalysisTools.computeHashes(File(b.uri.path.orEmpty()))
                                            val identical = ha.sha256 == hb.sha256
                                            "Result: ${if (identical) "IDENTICAL (exact SHA-256 match)" else "DIFFERENT"}\n\n${a.name} (${FileFormatting.formatFileSize(ha.sizeBytes)})\n${ha.sha256.take(24)}…\n\n${b.name} (${FileFormatting.formatFileSize(hb.sizeBytes)})\n${hb.sha256.take(24)}…"
                                        }
                                        infoDialogText = "File Compare" to msg
                                    }
                                }
                            }
                        )

                        selectedTab == MainTab.TOOLS.ordinal -> SuiteHubScreen(
                            activeJobsCount = activeJobsCount,
                            trashCount = trashStore.listEntries().size,
                            offlineOnlyMode = preferences.offlineOnlyMode,
                            onOpenSuite = { activeSubSuite = it }
                        )

                        selectedTab == MainTab.CLOUD.ordinal -> CloudStorageScreen(
                            savedCloudRoots = preferences.savedCloudRoots,
                            onConnectCloudProvider = { pinCloudLauncher.launch(null) },
                            onOpenCloudRoot = { root ->
                                backStack.value = emptyList()
                                currentDirUri = root.uriString.toUri()
                                selectedTab = MainTab.BROWSE.ordinal
                                refreshBrowser(currentDirUri)
                            },
                            onRemoveCloudRoot = { root ->
                                prefsRepo.update { p -> p.copy(savedCloudRoots = p.savedCloudRoots.filterNot { it.uriString == root.uriString }) }
                            },
                            onOpenExternalSingleFile = { openSingleFileLauncher.launch(arrayOf("*/*")) }
                        )

                        selectedTab == MainTab.SETTINGS.ordinal -> SuperSettingsScreen(
                            preferences = preferences,
                            onUpdatePreferences = { prefsRepo.update(it) },
                            onRequestAllFilesAccess = { activeSubSuite = ActiveSubSuite.PERMISSIONS }
                        )
                    }
                }
            }

            if (useRail) {
                Row(modifier = Modifier.fillMaxSize()) {
                    NavigationRail(modifier = Modifier.fillMaxHeight()) {
                        MainTab.entries.forEachIndexed { idx, tab ->
                            val icon = when (tab) {
                                MainTab.HOME -> Icons.Rounded.Home
                                MainTab.BROWSE -> Icons.AutoMirrored.Rounded.List
                                MainTab.TOOLS -> Icons.Rounded.Build
                                MainTab.CLOUD -> Icons.Rounded.Star
                                MainTab.SETTINGS -> Icons.Rounded.Settings
                            }
                            NavigationRailItem(
                                selected = selectedTab == idx && activeSubSuite == null,
                                onClick = { activeSubSuite = null; activeCategory = null; selectedTab = idx },
                                icon = { Icon(icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
                            )
                        }
                    }
                    Scaffold(modifier = Modifier.weight(1f)) { innerPadding ->
                        mainBody(Modifier.fillMaxSize().padding(innerPadding))
                    }
                }
            } else {
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            MainTab.entries.forEachIndexed { idx, tab ->
                                val icon = when (tab) {
                                    MainTab.HOME -> Icons.Rounded.Home
                                    MainTab.BROWSE -> Icons.AutoMirrored.Rounded.List
                                    MainTab.TOOLS -> Icons.Rounded.Build
                                    MainTab.CLOUD -> Icons.Rounded.Star
                                    MainTab.SETTINGS -> Icons.Rounded.Settings
                                }
                                NavigationBarItem(
                                    selected = selectedTab == idx && activeSubSuite == null,
                                    onClick = { activeSubSuite = null; activeCategory = null; selectedTab = idx },
                                    icon = { Icon(icon, contentDescription = tab.label) },
                                    label = { Text(tab.label) },
                                    modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    mainBody(Modifier.fillMaxSize().padding(innerPadding))
                }
            }

            // Overlays
            activeVideo?.let { VideoPlayerOverlay(it) { activeVideo = null } }
            activeAudio?.let { (track, queue) -> AudioPlayerOverlay(track, queue) { activeAudio = null } }
            activeText?.let { TextHexEditorOverlay(it, router) { activeText = null } }
            activePdf?.let { PdfViewerOverlay(it, router) { activePdf = null } }
            activeImage?.let { ImageViewerOverlay(it, router) { activeImage = null } }

            // Multi-format Extract Dialog
            extractTarget?.let { target ->
                ExtractArchiveDialog(
                    archiveItem = target,
                    defaultDeleteSource = preferences.deleteSourceAfterExtract,
                    defaultVerify = preferences.verifyAfterArchiveOp,
                    onDismiss = { extractTarget = null },
                    onConfirmExtract = { toSubfolder, deleteOld, verifyFirst, sameBaseName, conflict ->
                        extractTarget = null
                        if (target.uri.scheme == "file") {
                            val srcFile = File(target.uri.path.orEmpty())
                            val parentDir = srcFile.parentFile ?: Environment.getExternalStorageDirectory()
                            val cleanStem = srcFile.name.removeSuffix(".tar.gz").removeSuffix(".tar.bz2").substringBeforeLast('.')
                            val destDir = if (toSubfolder) File(parentDir, cleanStem) else parentDir
                            val fmt = MultiFormatArchiveEngine.detectFormat(srcFile.name)
                            queueEngine.enqueueAndRun(QueueJobKind.EXTRACT, srcFile.name, bytesTotal = srcFile.length()) { _ ->
                                val res = if (fmt == ArchiveFormat.TAR || fmt == ArchiveFormat.TAR_GZ || fmt == ArchiveFormat.BZIP2) {
                                    MultiFormatArchiveEngine.extractTarBased(
                                        archiveFile = srcFile,
                                        destDir = destDir,
                                        format = fmt,
                                        conflict = conflict,
                                        smartSettings = SmartArchiveSettings(
                                            smartReplacementEnabled = preferences.smartArchiveReplacement,
                                            replaceExistingArchiveAfterCompress = preferences.replaceExistingArchiveAfterCompress,
                                            deleteOriginalArchiveAfterExtract = deleteOld,
                                            preserveOriginalFiles = preferences.preserveOriginalFiles
                                        )
                                    )
                                } else {
                                    ArchiveEngine.extractArchive(
                                        archiveFile = srcFile,
                                        destinationDir = destDir,
                                        deleteArchiveAfterVerify = deleteOld,
                                        verifyAfterExtract = verifyFirst,
                                        preserveSameBaseName = sameBaseName
                                    )
                                }
                                withContext(Dispatchers.Main) { refreshBrowser() }
                                res.summary
                            }
                            Toast.makeText(context, "Extracting ${srcFile.name} (tracked in Automation Queue)", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "Copy this archive to Internal Storage to extract & replace.", Toast.LENGTH_LONG).show()
                        }
                    }
                )
            }

            // Multi-format Compress Dialog
            compressTarget?.let { target ->
                CompressArchiveDialog(
                    sourceItem = target,
                    defaultDeleteSource = preferences.smartArchiveReplacement && !preferences.preserveOriginalFiles,
                    defaultVerify = preferences.verifyAfterArchiveOp,
                    onDismiss = { compressTarget = null },
                    onConfirmCompress = { archiveName, format, level, deleteOld, verifyFirst ->
                        compressTarget = null
                        if (target.uri.scheme == "file") {
                            val srcFile = File(target.uri.path.orEmpty())
                            val parentDir = srcFile.parentFile ?: Environment.getExternalStorageDirectory()
                            val outFile = File(parentDir, archiveName)
                            queueEngine.enqueueAndRun(QueueJobKind.COMPRESS, archiveName, bytesTotal = srcFile.length()) { update ->
                                val res = if (format == ArchiveFormat.ZIP) {
                                    ArchiveEngine.compressToZip(
                                        sources = listOf(srcFile),
                                        outputZipFile = outFile,
                                        level = level,
                                        deleteSourcesAfterVerify = deleteOld,
                                        verifyArchive = verifyFirst,
                                        onProgress = { d, t, n -> update(d, t, "Packing $n") }
                                    )
                                } else {
                                    MultiFormatArchiveEngine.compress(
                                        sources = listOf(srcFile),
                                        outputFile = outFile,
                                        format = format,
                                        level = level,
                                        smartSettings = SmartArchiveSettings(
                                            smartReplacementEnabled = preferences.smartArchiveReplacement,
                                            replaceExistingArchiveAfterCompress = preferences.replaceExistingArchiveAfterCompress,
                                            deleteOriginalArchiveAfterExtract = preferences.deleteSourceAfterExtract,
                                            preserveOriginalFiles = !deleteOld
                                        ),
                                        onProgress = { d, t, n -> update(d, t, "Packing $n") }
                                    )
                                }
                                withContext(Dispatchers.Main) { refreshBrowser() }
                                res.summary
                            }
                            Toast.makeText(context, "Compressing → $archiveName (tracked in Automation Queue)", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }

            if (showNewFolderDialog) {
                AlertDialog(
                    onDismissRequest = { showNewFolderDialog = false },
                    title = { Text("Create New Folder") },
                    text = {
                        OutlinedTextField(value = newFolderName, onValueChange = { newFolderName = it }, label = { Text("Folder name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    },
                    confirmButton = {
                        Button(onClick = {
                            val name = newFolderName.trim()
                            showNewFolderDialog = false
                            if (name.isNotEmpty()) scope.launch { router.createFolder(currentDirUri, name).onSuccess { refreshBrowser() } }
                        }) { Text("Create") }
                    },
                    dismissButton = { TextButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") } }
                )
            }

            renameTarget?.let { target ->
                AlertDialog(
                    onDismissRequest = { renameTarget = null },
                    title = { Text("Rename Item") },
                    text = { OutlinedTextField(value = renameText, onValueChange = { renameText = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
                    confirmButton = {
                        Button(onClick = {
                            val nextName = renameText.trim()
                            renameTarget = null
                            if (nextName.isNotEmpty()) scope.launch {
                                router.renameItem(target, nextName).onSuccess { refreshBrowser(); activeCategory?.let(::openCategory) }
                            }
                        }) { Text("Rename") }
                    },
                    dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
                )
            }

            infoDialogText?.let { (title, body) ->
                AlertDialog(
                    onDismissRequest = { infoDialogText = null },
                    title = { Text(title) },
                    text = { Text(body, style = TelemetryMonoSmall, modifier = Modifier.verticalScroll(rememberScrollState())) },
                    confirmButton = { Button(onClick = { infoDialogText = null }) { Text("Close") } }
                )
            }
        }
    }
}

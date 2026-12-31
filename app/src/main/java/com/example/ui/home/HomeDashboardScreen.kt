package com.example.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.AppMode
import com.example.data.AppModeCapabilities
import com.example.data.FileCategory
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.RecentLocation
import com.example.data.SavedFolderRoot
import com.example.data.WorkspaceTab
import com.example.data.analysis.StorageAnalysisReport
import com.example.data.storage.BrowseCategoryKind
import com.example.data.storage.DeviceBrowseSnapshot
import com.example.data.storage.DiscoveredExternalVolume
import com.example.data.storage.InternalDeviceStorageSummary
import com.example.data.storage.MountedUsbPartitionSummary
import com.example.data.storage.StorageAccessSnapshot
import com.example.data.usb.StorageCompatibilityEngine
import com.example.data.usb.UsbHardwareTelemetry
import com.example.ui.FavoriteFolder
import com.example.ui.StorageAnalysisUiState
import com.example.ui.components.CompatibilityMatrixBlock
import com.example.ui.components.MountedUsbCompatibilityCard
import com.example.ui.components.VirtualOtgSandboxToggleRow
import com.example.ui.components.tvFocusOutline
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.CategoryApkTint
import com.example.ui.theme.CategoryArchiveTint
import com.example.ui.theme.CategoryAudioTint
import com.example.ui.theme.CategoryDocumentTint
import com.example.ui.theme.CategoryFolderTint
import com.example.ui.theme.CategoryImageTint
import com.example.ui.theme.CategoryLargeTint
import com.example.ui.theme.CategoryVideoTint
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

@Composable
fun HomeDashboardScreen(
    appMode: AppMode,
    browseSnapshot: DeviceBrowseSnapshot,
    savedCloudRootsCount: Int,
    internalStorage: InternalDeviceStorageSummary?,
    externalVolumes: List<DiscoveredExternalVolume>,
    usbDevices: List<UsbHardwareTelemetry>,
    mountedUsbPartitions: List<MountedUsbPartitionSummary>,
    isVirtualSandboxEnabled: Boolean,
    storageAccess: StorageAccessSnapshot,
    savedOtgRoots: List<SavedFolderRoot>,
    savedLocalRoots: List<SavedFolderRoot>,
    favorites: List<FavoriteFolder>,
    recentLocations: List<RecentLocation>,
    onSearchClick: () -> Unit,
    onToggleAppMode: (AppMode) -> Unit,
    onOpenBrowseCategory: (BrowseCategoryKind) -> Unit,
    onOpenRecentFileItem: (FileItem, List<FileItem>) -> Unit,
    onOpenVideoPlayer: () -> Unit,
    onOpenMusicHub: () -> Unit,
    onOpenOfficeSuite: () -> Unit,
    onOpenArchiveManager: () -> Unit,
    onOpenApkConverter: () -> Unit,
    onOpenCleanTools: () -> Unit,
    onOpenDualPane: () -> Unit,
    onOpenCloudTab: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenInternalStorage: () -> Unit,
    onOpenExternalVolume: (DiscoveredExternalVolume) -> Unit,
    onMountDirectUsb: (Int) -> Unit,
    onOpenMountedUsbPartition: (MountedUsbPartitionSummary) -> Unit,
    onSafelyEjectUsb: (Int) -> Unit,
    onToggleVirtualSandbox: (Boolean) -> Unit,
    onOpenSavedRoot: (SavedFolderRoot, WorkspaceTab) -> Unit,
    onMountExternalSaf: () -> Unit,
    onOpenStorageAccessHelper: () -> Unit,
    onOpenFavorite: (FavoriteFolder) -> Unit,
    onOpenRecentLocation: (RecentLocation) -> Unit,
    onClearRecentLocations: () -> Unit,
    onOpenStorageAnalysis: () -> Unit,
    onOpenDuplicateFinder: () -> Unit,
    onOpenOtgHealthCheck: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current
    val isAdvancedMode = appMode == AppMode.ADVANCED

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("home_browse_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Google Files-style Search Pill
        item(key = "home_search_bar") {
            GlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .tvFocusOutline(RoundedCornerShape(24.dp))
                    .clip(RoundedCornerShape(24.dp))
                    .clickable(onClick = onSearchClick)
                    .testTag("home_search_bar"),
                shape = RoundedCornerShape(24.dp),
                elevated = true
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "Search files",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Search files, music, videos, or USB…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 2. Super-App Suite Launchers (Always visible in both Simple & Advanced modes)
        item(key = "section_super_suite") {
            SectionHeader(
                title = "SUPER-APP SUITE",
                trailing = "Offline • Media • Office • Archives • APK"
            )
        }

        item(key = "quick_suite_strip") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                item(key = "suite_video_player") {
                    SuperSuiteLauncherCard(
                        title = "Video Player",
                        subtitle = "VLC / KMPlayer • 4K",
                        icon = CyberIcons.VideoFile,
                        tint = CategoryVideoTint,
                        testTag = "home_quick_video_player",
                        onClick = onOpenVideoPlayer
                    )
                }
                item(key = "suite_music_player") {
                    SuperSuiteLauncherCard(
                        title = "Music Player",
                        subtitle = "Musicolet • 5-Band EQ",
                        icon = CyberIcons.AudioFile,
                        tint = CategoryAudioTint,
                        testTag = "home_quick_music_hub",
                        onClick = onOpenMusicHub
                    )
                }
                item(key = "suite_office_suite") {
                    SuperSuiteLauncherCard(
                        title = "Office & PDF",
                        subtitle = "Word • Excel • PPT",
                        icon = CyberIcons.FileDoc,
                        tint = CategoryDocumentTint,
                        testTag = "home_quick_office_suite",
                        onClick = onOpenOfficeSuite
                    )
                }
                item(key = "suite_archive_mgr") {
                    SuperSuiteLauncherCard(
                        title = "Archives",
                        subtitle = "ZArchiver • ZIP/7Z",
                        icon = CyberIcons.ArchiveZip,
                        tint = CategoryArchiveTint,
                        testTag = "home_quick_archive_manager",
                        onClick = onOpenArchiveManager
                    )
                }
                item(key = "suite_apk_xapk") {
                    SuperSuiteLauncherCard(
                        title = "APK ↔ XAPK",
                        subtitle = "Convert & Pack",
                        icon = CyberIcons.ApkPackage,
                        tint = CategoryApkTint,
                        testTag = "home_quick_apk_converter",
                        onClick = onOpenApkConverter
                    )
                }
                item(key = "suite_clean_tools") {
                    SuperSuiteLauncherCard(
                        title = "Tools & Vault",
                        subtitle = "Clean • Apps • Dual",
                        icon = CyberIcons.SplitPane,
                        tint = MaterialTheme.colorScheme.secondary,
                        testTag = "home_quick_clean_tools",
                        onClick = onOpenCleanTools
                    )
                }
                if (isAdvancedMode) {
                    item(key = "chip_dual_pane") {
                        SuperSuiteLauncherCard(
                            title = "Dual-Pane",
                            subtitle = "Side-by-Side Sync",
                            icon = CyberIcons.GridView,
                            tint = MaterialTheme.colorScheme.primary,
                            testTag = "home_quick_dual_pane",
                            onClick = onOpenDualPane
                        )
                    }
                    item(key = "chip_settings") {
                        SuperSuiteLauncherCard(
                            title = "Settings",
                            subtitle = "Codecs & Themes",
                            icon = CyberIcons.Palette,
                            tint = CategoryDocumentTint,
                            testTag = "home_quick_settings",
                            onClick = onOpenSettings
                        )
                    }
                }
            }
        }

        // 3. Google Files "Recent" Horizontal Preview Strip
        if (browseSnapshot.recentFiles.isNotEmpty()) {
            item(key = "section_recent_files") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "RECENT",
                        style = TelemetryMonoSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = "SEE ALL",
                        style = TelemetryMonoSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onOpenBrowseCategory(BrowseCategoryKind.RECENT) }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .testTag("home_recent_see_all")
                    )
                }
            }

            item(key = "recent_files_strip") {
                val recentList = browseSnapshot.recentFiles.take(12)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(recentList, key = { it.uriString }) { file ->
                        RecentFilePreviewCard(
                            item = file,
                            onClick = { onOpenRecentFileItem(file, recentList) }
                        )
                    }
                }
            }
        }

        // 4. Google Files "Categories" 2-Column Grid with Live Counts & Sizes
        item(key = "section_categories") {
            SectionHeader(
                title = "CATEGORIES",
                trailing = if (!browseSnapshot.isIndexed) "Indexing…" else "Direct access • Local & OTG"
            )
        }

        item(key = "categories_grid") {
            val metrics = browseSnapshot.categoryMetrics
            fun subtitleFor(kind: BrowseCategoryKind, fallback: String): String {
                val m = metrics[kind]
                return when {
                    m != null && m.itemCount > 0 -> {
                        val sizePart = if (m.totalBytes > 0L) " • ${FileFormatting.formatFileSize(m.totalBytes)}" else ""
                        "${m.itemCount} items$sizePart"
                    }
                    !browseSnapshot.isIndexed -> "Scanning…"
                    else -> fallback
                }
            }

            val tiles = listOf(
                HomeTileSpec(
                    title = "Downloads",
                    subtitle = subtitleFor(BrowseCategoryKind.DOWNLOADS, "Saved downloads"),
                    icon = CyberIcons.DownloadArrow,
                    tint = CategoryFolderTint,
                    testTag = "home_tile_downloads",
                    onClick = { onOpenBrowseCategory(BrowseCategoryKind.DOWNLOADS) }
                ),
                HomeTileSpec(
                    title = "Images",
                    subtitle = subtitleFor(BrowseCategoryKind.IMAGES, "Photos & RAW"),
                    icon = CyberIcons.ImageFile,
                    tint = CategoryImageTint,
                    testTag = "home_tile_images",
                    onClick = { onOpenBrowseCategory(BrowseCategoryKind.IMAGES) }
                ),
                HomeTileSpec(
                    title = "Videos",
                    subtitle = subtitleFor(BrowseCategoryKind.VIDEOS, "Full HD & 4K"),
                    icon = CyberIcons.VideoFile,
                    tint = CategoryVideoTint,
                    testTag = "home_tile_videos",
                    onClick = { onOpenBrowseCategory(BrowseCategoryKind.VIDEOS) }
                ),
                HomeTileSpec(
                    title = "Audio",
                    subtitle = subtitleFor(BrowseCategoryKind.AUDIO, "Music & recordings"),
                    icon = CyberIcons.AudioFile,
                    tint = CategoryAudioTint,
                    testTag = "home_tile_audio",
                    onClick = { onOpenBrowseCategory(BrowseCategoryKind.AUDIO) }
                ),
                HomeTileSpec(
                    title = "Documents",
                    subtitle = subtitleFor(BrowseCategoryKind.DOCUMENTS, "PDF, Office, TXT"),
                    icon = CyberIcons.FileDoc,
                    tint = CategoryDocumentTint,
                    testTag = "home_tile_documents",
                    onClick = { onOpenBrowseCategory(BrowseCategoryKind.DOCUMENTS) }
                ),
                HomeTileSpec(
                    title = "Archives",
                    subtitle = subtitleFor(BrowseCategoryKind.ARCHIVES, "ZIP, TAR, 7Z"),
                    icon = CyberIcons.ArchiveZip,
                    tint = CategoryArchiveTint,
                    testTag = "home_tile_archives",
                    onClick = { onOpenBrowseCategory(BrowseCategoryKind.ARCHIVES) }
                ),
                HomeTileSpec(
                    title = "Apps (APKs)",
                    subtitle = subtitleFor(BrowseCategoryKind.APKS, "Installer packages"),
                    icon = CyberIcons.ApkPackage,
                    tint = CategoryApkTint,
                    testTag = "home_tile_apks",
                    onClick = { onOpenBrowseCategory(BrowseCategoryKind.APKS) }
                ),
                HomeTileSpec(
                    title = "Large Files",
                    subtitle = subtitleFor(BrowseCategoryKind.LARGE_FILES, "Over 50 MB"),
                    icon = CyberIcons.LargeFileBolt,
                    tint = CategoryLargeTint,
                    testTag = "home_tile_large",
                    onClick = { onOpenBrowseCategory(BrowseCategoryKind.LARGE_FILES) }
                )
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                tiles.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        pair.forEach { spec ->
                            HomeCategoryTile(spec = spec, modifier = Modifier.weight(1f))
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        // 5. Storage Devices Section Header (Google Files bottom section: Device, Connected USB, Cloud/Other)
        item(key = "section_storage") {
            SectionHeader(
                title = "STORAGE DEVICES",
                trailing = internalStorage?.androidVersionLabel ?: storageAccess.tier.label
            )
        }

        // 6. Internal Storage Card (Main Device)
        item(key = "internal_storage_card") {
            InternalStorageCard(
                summary = internalStorage,
                savedLocalCount = savedLocalRoots.size,
                onClick = onOpenInternalStorage,
                onRequestAccess = onOpenStorageAccessHelper
            )
        }

        // 7. Connected & USB OTG Storage Card(s)
        item(key = "external_storage_card") {
            val modeCaps = AppModeCapabilities.forMode(appMode)
            ExternalStorageSectionCard(
                externalVolumes = externalVolumes,
                usbDevices = usbDevices,
                mountedUsbPartitions = mountedUsbPartitions,
                isVirtualSandboxEnabled = isVirtualSandboxEnabled,
                savedOtgRoots = savedOtgRoots,
                showUsbBusDiagnostics = modeCaps.showUsbBusDiagnostics,
                onOpenVolume = onOpenExternalVolume,
                onMountDirectUsb = onMountDirectUsb,
                onOpenMountedUsbPartition = onOpenMountedUsbPartition,
                onSafelyEjectUsb = onSafelyEjectUsb,
                onToggleVirtualSandbox = onToggleVirtualSandbox,
                onOpenSavedRoot = { onOpenSavedRoot(it, WorkspaceTab.OTG_DRIVE) },
                onMountExternalSaf = onMountExternalSaf,
                onOpenOtgHealthCheck = onOpenOtgHealthCheck
            )
        }

        // 8. Other & Cloud Storage Card (Advanced Mode only)
        if (isAdvancedMode) {
            item(key = "cloud_storage_card") {
                GlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvFocusOutline(MaterialTheme.shapes.large)
                        .clip(MaterialTheme.shapes.large)
                        .clickable(onClick = onOpenCloudTab)
                        .testTag("home_cloud_storage_card"),
                    shape = MaterialTheme.shapes.large
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = CyberIcons.CloudDrive,
                                contentDescription = "Other and cloud storage",
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Other & Cloud Storage",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (savedCloudRootsCount > 0) {
                                    "$savedCloudRootsCount cloud folder(s) pinned • Google Drive, OneDrive, SMB"
                                } else {
                                    "Connect Google Drive, OneDrive, Dropbox via Android Storage Providers"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "Open cloud storage",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 9. Smart Cleanup & Analysis Row (Advanced Mode only)
            item(key = "cleanup_analysis_row") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HomeCategoryTile(
                        spec = HomeTileSpec(
                            title = "Storage Analysis",
                            subtitle = "Breakdown & cleanup",
                            icon = CyberIcons.StorageChart,
                            tint = MaterialTheme.colorScheme.secondary,
                            testTag = "home_tile_analysis",
                            onClick = onOpenStorageAnalysis
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    HomeCategoryTile(
                        spec = HomeTileSpec(
                            title = "Duplicates",
                            subtitle = "SHA-256 exact match",
                            icon = CyberIcons.HashShield,
                            tint = CategoryArchiveTint,
                            testTag = "home_tile_duplicates",
                            onClick = onOpenDuplicateFinder
                        ),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 10. Favorites / Bookmarks Section
        if (favorites.isNotEmpty()) {
            item(key = "section_favorites") {
                SectionHeader(
                    title = "FAVORITES & BOOKMARKS",
                    trailing = "${favorites.size} pinned"
                )
            }

            item(key = "favorites_strip") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(favorites, key = { it.uriString }) { fav ->
                        GlassCard(
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.medium)
                                .clickable { onOpenFavorite(fav) }
                                .testTag("favorite_chip_${fav.label}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = CyberIcons.StarFilled,
                                    contentDescription = null,
                                    tint = CategoryArchiveTint,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = fav.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // 11. Recent Locations Quick-Jump Strip
        if (recentLocations.isNotEmpty()) {
            item(key = "section_recent_locations") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "RECENT FOLDERS",
                        style = TelemetryMonoSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = "CLEAR",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onClearRecentLocations)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                            .testTag("home_clear_recent_locations")
                    )
                }
            }

            item(key = "recent_locations_strip") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(recentLocations, key = { it.uriString }) { loc ->
                        GlassCard(
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.medium)
                                .clickable { onOpenRecentLocation(loc) }
                                .testTag("home_recent_loc_${loc.label}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (loc.isRemovableUsb) CyberIcons.Usb else CyberIcons.ClockRecent,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = loc.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // 12. Simple Mode / Advanced Mode Compact Selector
        item(key = "mode_switcher_strip") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppMode.entries.forEach { mode ->
                    val selected = appMode == mode
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .tvFocusOutline(RoundedCornerShape(12.dp))
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onToggleAppMode(mode) }
                            .testTag("app_mode_${mode.name.lowercase()}"),
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer
                        else glass.glassSurface,
                        border = BorderStroke(
                            1.dp,
                            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
                            else glass.hairlineBorder
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (mode == AppMode.SIMPLE) "Clean Google Files view" else "Power tools & telemetry",
                                style = TelemetryMonoSmall,
                                color = if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SuperSuiteLauncherCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    tint: Color,
    testTag: String,
    onClick: () -> Unit
) {
    GlassCard(
        modifier = Modifier
            .width(146.dp)
            .tvFocusOutline(RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
        shape = RoundedCornerShape(16.dp),
        elevated = true
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun RecentFilePreviewCard(
    item: FileItem,
    onClick: () -> Unit
) {
    val (icon, tint) = when (item.category) {
        FileCategory.IMAGES -> CyberIcons.ImageFile to CategoryImageTint
        FileCategory.VIDEOS -> CyberIcons.VideoFile to CategoryVideoTint
        FileCategory.AUDIO -> CyberIcons.AudioFile to CategoryAudioTint
        FileCategory.DOCUMENTS -> CyberIcons.FileDoc to CategoryDocumentTint
        FileCategory.ARCHIVES -> CyberIcons.ArchiveZip to CategoryArchiveTint
        FileCategory.APKS -> CyberIcons.ApkPackage to CategoryApkTint
        else -> CyberIcons.FileDoc to MaterialTheme.colorScheme.primary
    }

    GlassCard(
        modifier = Modifier
            .width(142.dp)
            .tvFocusOutline(RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("home_recent_file_${item.name}"),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = item.name,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = FileFormatting.formatFileSize(item.sizeBytes),
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun InternalStorageCard(
    summary: InternalDeviceStorageSummary?,
    savedLocalCount: Int,
    onClick: () -> Unit,
    onRequestAccess: () -> Unit
) {
    val glass = LocalCyberGlass.current
    val pct = ((summary?.usedFraction ?: 0f) * 100f).toInt().coerceIn(0, 100)

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusOutline(MaterialTheme.shapes.large)
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .testTag("home_internal_storage_card"),
        shape = MaterialTheme.shapes.large,
        elevated = true
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = CyberIcons.PhoneStorage,
                        contentDescription = "Internal storage",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = summary?.deviceDisplayName ?: "Internal Storage",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = when {
                            summary?.canBrowseDirectly == true -> "Direct Storage Ready • Tap to browse all folders"
                            savedLocalCount > 0 -> "$savedLocalCount folder(s) ready • Tap to open or enable full access"
                            else -> "One-time access lets you browse all folders directly"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "Open internal storage",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (summary != null && summary.totalBytes > 0L) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${FileFormatting.formatFileSize(summary.usedBytes)} used ($pct%)",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${FileFormatting.formatFileSize(summary.availableBytes)} free / ${FileFormatting.formatFileSize(summary.totalBytes)}",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    LinearProgressIndicator(
                        progress = { summary.usedFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(CircleShape),
                        color = if (summary.usedFraction > 0.88f) glass.statusWarn else MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                }
            }

            if (summary != null && !summary.canBrowseDirectly) {
                Button(
                    onClick = onRequestAccess,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("home_enable_internal_access_button")
                ) {
                    Text(
                        text = "Allow Direct Internal Storage Access (One-Time)",
                        style = TelemetryMonoSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun ExternalStorageSectionCard(
    externalVolumes: List<DiscoveredExternalVolume>,
    usbDevices: List<UsbHardwareTelemetry>,
    mountedUsbPartitions: List<MountedUsbPartitionSummary>,
    isVirtualSandboxEnabled: Boolean,
    savedOtgRoots: List<SavedFolderRoot>,
    showUsbBusDiagnostics: Boolean,
    onOpenVolume: (DiscoveredExternalVolume) -> Unit,
    onMountDirectUsb: (Int) -> Unit,
    onOpenMountedUsbPartition: (MountedUsbPartitionSummary) -> Unit,
    onSafelyEjectUsb: (Int) -> Unit,
    onToggleVirtualSandbox: (Boolean) -> Unit,
    onOpenSavedRoot: (SavedFolderRoot) -> Unit,
    onMountExternalSaf: () -> Unit,
    onOpenOtgHealthCheck: () -> Unit
) {
    val glass = LocalCyberGlass.current
    val hasHardwareOrVolumes = externalVolumes.isNotEmpty() || usbDevices.isNotEmpty() || mountedUsbPartitions.isNotEmpty()
    val hasUnmountedPhysicalUsb = usbDevices.any { it.isMassStorage } && externalVolumes.isEmpty()

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_external_storage_card"),
        shape = MaterialTheme.shapes.large,
        highlighted = hasHardwareOrVolumes
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (hasHardwareOrVolumes) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (externalVolumes.isNotEmpty() && usbDevices.isEmpty() && mountedUsbPartitions.isEmpty()) CyberIcons.SdCard else CyberIcons.Usb,
                        contentDescription = "External storage",
                        tint = if (hasHardwareOrVolumes) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Connected & USB OTG",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (hasHardwareOrVolumes) glass.statusOnlineBg else MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = if (hasHardwareOrVolumes) "DETECTED" else "READY",
                                style = TelemetryMonoSmall,
                                color = if (hasHardwareOrVolumes) glass.statusOnline else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = when {
                            mountedUsbPartitions.isNotEmpty() -> "${mountedUsbPartitions.size} USB OTG volume(s) ready"
                            externalVolumes.isNotEmpty() -> "${externalVolumes.size} removable volume(s) detected"
                            usbDevices.isNotEmpty() -> "${usbDevices.size} USB OTG device(s) connected"
                            showUsbBusDiagnostics -> "Connect a USB OTG drive, SD card, or toggle Virtual Sandbox below"
                            else -> "Plug in a USB OTG pen drive, SSD, or SD card to browse & transfer"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (hasUnmountedPhysicalUsb) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = glass.statusWarnBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_do_not_format_banner")
                ) {
                    Text(
                        text = "USB Drive Detected — Do NOT tap Android's 'Format' popup! Tap 'Mount Direct USB OTG' below to browse NTFS / exFAT / FAT32 safely without erasing data.",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = glass.statusWarn,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            externalVolumes.forEach { vol ->
                val compat = StorageCompatibilityEngine.evaluateOsMountedVolume(
                    driveLabel = vol.displayName,
                    filesystemHint = vol.filesystemHint,
                    isReadOnly = vol.isReadOnly,
                    canBrowseDirectly = vol.canBrowseDirectly
                )
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvFocusOutline(MaterialTheme.shapes.small)
                        .clip(MaterialTheme.shapes.small)
                        .clickable { onOpenVolume(vol) }
                        .testTag("home_external_vol_${vol.displayName}"),
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, glass.hairlineBorder)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(vol.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = "${vol.filesystemHint} • ${if (vol.isReadOnly) "Read-Only" else "Read/Write"}${vol.uuid?.let { " • UUID $it" } ?: ""}",
                                    style = TelemetryMonoSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = "Open ${vol.displayName}",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (vol.totalBytes != null && vol.usedBytes != null && vol.availableBytes != null && vol.usedFraction != null) {
                            val pct = (vol.usedFraction * 100f).toInt().coerceIn(0, 100)
                            LinearProgressIndicator(
                                progress = { vol.usedFraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(CircleShape),
                                color = if (vol.usedFraction >= 0.90f) glass.statusWarn else MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Used: ${FileFormatting.formatFileSize(vol.usedBytes)} ($pct%) • Free: ${FileFormatting.formatFileSize(vol.availableBytes)} / ${FileFormatting.formatFileSize(vol.totalBytes)}",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (showUsbBusDiagnostics) {
                            HorizontalDivider(color = glass.hairlineBorder)
                            CompatibilityMatrixBlock(report = compat)
                        }
                    }
                }
            }

            mountedUsbPartitions.forEach { part ->
                MountedUsbCompatibilityCard(
                    partition = part,
                    onOpenPartition = onOpenMountedUsbPartition,
                    onSafelyEject = onSafelyEjectUsb
                )
            }

            usbDevices.forEach { dev ->
                val alreadyMounted = mountedUsbPartitions.any { it.deviceId == dev.deviceId }
                if (showUsbBusDiagnostics || (dev.isMassStorage && !alreadyMounted)) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, glass.hairlineBorder)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "${dev.productName} (${dev.vidPidTag})",
                                style = TelemetryMonoSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "${dev.manufacturerName} • ${dev.massStorageComplianceTag} • ${dev.speedIndicator}",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (dev.isMassStorage && !alreadyMounted) {
                                Button(
                                    onClick = { onMountDirectUsb(dev.deviceId) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .tvFocusOutline(RoundedCornerShape(24.dp))
                                        .testTag("home_mount_direct_usb_${dev.deviceId}")
                                ) {
                                    Icon(CyberIcons.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "MOUNT DIRECT USB OTG (NTFS / exFAT / FAT32)",
                                        style = TelemetryMonoSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (savedOtgRoots.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(savedOtgRoots, key = { it.uriString }) { root ->
                        OutlinedButton(
                            onClick = { onOpenSavedRoot(root) },
                            modifier = Modifier
                                .height(48.dp)
                                .tvFocusOutline(RoundedCornerShape(24.dp))
                        ) {
                            Icon(CyberIcons.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(root.displayName, style = TelemetryMonoSmall, maxLines = 1)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onMountExternalSaf,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("home_mount_external_saf_button")
                ) {
                    Icon(CyberIcons.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Mount USB (SAF)",
                        style = TelemetryMonoSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (showUsbBusDiagnostics) {
                    OutlinedButton(
                        onClick = onOpenOtgHealthCheck,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("home_otg_health_check_button")
                    ) {
                        Icon(CyberIcons.HashShield, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "OTG Diagnostics",
                            style = TelemetryMonoSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (showUsbBusDiagnostics) {
                VirtualOtgSandboxToggleRow(
                    enabled = isVirtualSandboxEnabled,
                    onToggle = onToggleVirtualSandbox
                )
            }
        }
    }
}

private data class HomeTileSpec(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val tint: Color,
    val testTag: String,
    val onClick: () -> Unit
)

@Composable
private fun HomeCategoryTile(spec: HomeTileSpec, modifier: Modifier = Modifier) {
    GlassCard(
        modifier = modifier
            .tvFocusOutline(MaterialTheme.shapes.medium)
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = spec.onClick)
            .testTag(spec.testTag),
        shape = MaterialTheme.shapes.medium
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(spec.tint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = spec.icon,
                    contentDescription = null,
                    tint = spec.tint,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = spec.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = spec.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, trailing: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = TelemetryMonoSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = trailing,
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageAnalysisSheet(
    state: StorageAnalysisUiState,
    onInspectFile: (FileItem) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Storage Analysis", style = MaterialTheme.typography.titleLarge)

            when {
                state.isScanning -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Scanning ${state.targetLabel} on background I/O…", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                state.error != null -> {
                    Text(
                        text = state.error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                state.report != null -> {
                    StorageAnalysisReportBody(
                        report = state.report,
                        onInspectFile = {
                            onDismiss()
                            onInspectFile(it)
                        }
                    )
                }
            }

            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text("Close")
            }
        }
    }
}

@Composable
private fun StorageAnalysisReportBody(
    report: StorageAnalysisReport,
    onInspectFile: (FileItem) -> Unit
) {
    val totalSafe = report.totalScannedBytes.coerceAtLeast(1L).toFloat()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "${report.rootLabel} • ${report.scannedFiles} files, ${report.scannedFolders} folders • ${FileFormatting.formatFileSize(report.totalScannedBytes)}",
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.primary
        )
        if (report.truncatedByDepthOrLimit) {
            Text(
                text = "Scan capped for responsiveness; showing top folders and largest files.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        report.categories.forEach { bucket ->
            val fraction = (bucket.totalBytes.toFloat() / totalSafe).coerceIn(0f, 1f)
            val pct = (fraction * 100f).toInt().coerceIn(0, 100)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("${bucket.category.label} (${bucket.fileCount})", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "${FileFormatting.formatFileSize(bucket.totalBytes)} ($pct%)",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(CircleShape)
                )
            }
        }

        if (report.largestFiles.isNotEmpty()) {
            HorizontalDivider()
            Text(
                text = "LARGEST FILES",
                style = TelemetryMonoSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            report.largestFiles.take(6).forEach { file ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onInspectFile(file) }
                        .padding(vertical = 6.dp, horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = FileFormatting.formatFileSize(file.sizeBytes),
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

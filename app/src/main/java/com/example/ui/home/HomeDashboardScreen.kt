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
    onOpenInternalStorage: () -> Unit,
    onOpenExternalVolume: (DiscoveredExternalVolume) -> Unit,
    onMountDirectUsb: (Int) -> Unit,
    onOpenMountedUsbPartition: (MountedUsbPartitionSummary) -> Unit,
    onSafelyEjectUsb: (Int) -> Unit,
    onToggleVirtualSandbox: (Boolean) -> Unit,
    onOpenSavedRoot: (SavedFolderRoot, WorkspaceTab) -> Unit,
    onMountExternalSaf: () -> Unit,
    onOpenStorageAccessHelper: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenRecentFiles: () -> Unit,
    onOpenCategory: (FileCategory) -> Unit,
    onOpenFavorite: (FavoriteFolder) -> Unit,
    onOpenRecentLocation: (RecentLocation) -> Unit,
    onClearRecentLocations: () -> Unit,
    onOpenStorageAnalysis: () -> Unit,
    onOpenDuplicateFinder: () -> Unit,
    onOpenOtgHealthCheck: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Familiar Quick Search Pill ("Files by Google" inspired)
        item(key = "home_search_bar") {
            GlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .tvFocusOutline(RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = onSearchClick)
                    .testTag("home_search_bar"),
                shape = RoundedCornerShape(16.dp)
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
                        text = "Search files, folders, APKs, or archives…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 2. Simple Mode / Advanced Mode Compact Selector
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
                                text = if (mode == AppMode.SIMPLE) "Clean & guided" else "Power tools & telemetry",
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

        // 3. Storage Locations Section Header
        item(key = "section_storage") {
            SectionHeader(
                title = "STORAGE VOLUMES",
                trailing = internalStorage?.androidVersionLabel ?: storageAccess.tier.label
            )
        }

        // 4. Internal Storage Card (Genuine device manufacturer + model + real StatFs capacity)
        item(key = "internal_storage_card") {
            InternalStorageCard(
                summary = internalStorage,
                savedLocalCount = savedLocalRoots.size,
                onClick = onOpenInternalStorage,
                onRequestAccess = onOpenStorageAccessHelper
            )
        }

        // 5. External & USB OTG Storage Card(s)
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

        // 6. Categories & Quick Access ("Files by Google" + "Solid Explorer" inspired)
        item(key = "section_categories") {
            SectionHeader(title = "BROWSE & CATEGORIES", trailing = "Local & OTG")
        }

        item(key = "categories_grid") {
            val tiles = listOf(
                HomeTileSpec("Downloads", "Saved downloads", CyberIcons.DownloadArrow, CategoryFolderTint, "home_tile_downloads", onOpenDownloads),
                HomeTileSpec("Recent Files", "Latest modified", CyberIcons.ClockRecent, MaterialTheme.colorScheme.primary, "home_tile_recent", onOpenRecentFiles),
                HomeTileSpec("Images", "Photos & RAW", CyberIcons.ImageFile, CategoryImageTint, "home_tile_images") { onOpenCategory(FileCategory.IMAGES) },
                HomeTileSpec("Videos", "Clips & 4K", CyberIcons.VideoFile, CategoryVideoTint, "home_tile_videos") { onOpenCategory(FileCategory.VIDEOS) },
                HomeTileSpec("Audio", "Music & voice", CyberIcons.AudioFile, CategoryAudioTint, "home_tile_audio") { onOpenCategory(FileCategory.AUDIO) },
                HomeTileSpec("Documents", "PDF, Docs, Code", CyberIcons.FileDoc, CategoryDocumentTint, "home_tile_documents") { onOpenCategory(FileCategory.DOCUMENTS) },
                HomeTileSpec("Archives", "ZIP & packages", CyberIcons.ArchiveZip, CategoryArchiveTint, "home_tile_archives") { onOpenCategory(FileCategory.ARCHIVES) },
                HomeTileSpec("APKs", "Android apps", CyberIcons.ApkPackage, CategoryApkTint, "home_tile_apks") { onOpenCategory(FileCategory.APKS) },
                HomeTileSpec("Large Files", "Over 50 MB", CyberIcons.LargeFileBolt, CategoryLargeTint, "home_tile_large") { onOpenCategory(FileCategory.LARGE_FILES) },
                HomeTileSpec("Storage Analysis", "Breakdown & cleanup", CyberIcons.StorageChart, MaterialTheme.colorScheme.secondary, "home_tile_analysis", onOpenStorageAnalysis),
                HomeTileSpec("Duplicate Finder", "SHA-256 exact match", CyberIcons.HashShield, CategoryArchiveTint, "home_tile_duplicates", onOpenDuplicateFinder)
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

        // 7. Favorites / Bookmarks Section
        item(key = "section_favorites") {
            SectionHeader(
                title = "FAVORITES & BOOKMARKS",
                trailing = if (favorites.isEmpty()) "Star folders in Browser" else "${favorites.size} pinned"
            )
        }

        item(key = "favorites_strip") {
            if (favorites.isEmpty()) {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = CyberIcons.StarFilled,
                            contentDescription = null,
                            tint = CategoryArchiveTint,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "No favorite folders pinned yet. Open any folder in the File Browser and tap the Star icon to pin it here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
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

        // 8. Recent Locations Quick-Jump Strip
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
                        text = "RECENT LOCATIONS",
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
                            summary?.canBrowseDirectly == true -> "Internal Storage • Direct Read/Write Ready"
                            savedLocalCount > 0 -> "Internal Storage • $savedLocalCount SAF folder(s) authorized"
                            else -> "Internal Storage • Tap to browse via SAF or enable access"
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
                OutlinedButton(
                    onClick = onRequestAccess,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("home_enable_internal_access_button")
                ) {
                    Text(
                        text = "Enable Full Internal Storage Access (Optional)",
                        style = TelemetryMonoSmall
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
                            text = "External & USB OTG Storage",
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
                                text = if (hasHardwareOrVolumes) "DETECTED" else "NONE",
                                style = TelemetryMonoSmall,
                                color = if (hasHardwareOrVolumes) glass.statusOnline else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = when {
                            mountedUsbPartitions.isNotEmpty() -> "${mountedUsbPartitions.size} Tier-3 Direct USB / Sandbox volume(s) ready"
                            externalVolumes.isNotEmpty() -> "${externalVolumes.size} OS removable volume(s) detected"
                            usbDevices.isNotEmpty() -> "${usbDevices.size} USB OTG device(s) on bus"
                            else -> "Connect a USB OTG pen drive, SD card reader, or toggle Virtual Sandbox below"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Prominent "Do NOT Tap Format" Warning whenever physical USB is attached without an OS mount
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

            // OS-Mounted Removable Volumes (SD cards / OTG drives) with Compatibility Card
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
                        HorizontalDivider(color = glass.hairlineBorder)
                        CompatibilityMatrixBlock(report = compat)
                    }
                }
            }

            // Tier-3 Mounted USB OTG & Virtual Sandbox Partitions (with Live Capacity + Compatibility + Safe Eject)
            mountedUsbPartitions.forEach { part ->
                MountedUsbCompatibilityCard(
                    partition = part,
                    onOpenPartition = onOpenMountedUsbPartition,
                    onSafelyEject = onSafelyEjectUsb
                )
            }

            // Live Physical USB OTG Hardware Devices — Direct Tier-3 Mount CTA + Diagnostics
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

            // Previously Authorized External SAF Mounts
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

            Button(
                onClick = onMountExternalSaf,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .tvFocusOutline(RoundedCornerShape(24.dp))
                    .testTag("home_mount_external_saf_button")
            ) {
                Icon(CyberIcons.Usb, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "MOUNT / OPEN EXTERNAL DRIVE (SAF)",
                    style = TelemetryMonoSmall,
                    fontWeight = FontWeight.Bold
                )
            }

            val emphasizeHealthCheck = (!hasHardwareOrVolumes) || hasUnmountedPhysicalUsb || usbDevices.any { it.isMassStorage && !it.hasUsbPermission }
            if (emphasizeHealthCheck) {
                FilledTonalButton(
                    onClick = onOpenOtgHealthCheck,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("home_otg_health_check_button")
                ) {
                    Icon(CyberIcons.HashShield, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "OTG HEALTH CHECK & DIAGNOSTICS",
                        style = TelemetryMonoSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                OutlinedButton(
                    onClick = onOpenOtgHealthCheck,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("home_otg_health_check_button")
                ) {
                    Icon(CyberIcons.HashShield, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "OTG Health Check",
                        style = TelemetryMonoSmall
                    )
                }
            }

            // Toggleable Virtual OTG Test Sandbox (AI Studio Emulator / Preview Mode)
            VirtualOtgSandboxToggleRow(
                enabled = isVirtualSandboxEnabled,
                onToggle = onToggleVirtualSandbox
            )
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
        }
    }
}

@Composable
private fun StorageAnalysisReportBody(
    report: StorageAnalysisReport,
    onInspectFile: (FileItem) -> Unit
) {
    val total = report.totalScannedBytes.coerceAtLeast(1L)

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(report.rootLabel, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    text = "${FileFormatting.formatFileSize(report.totalScannedBytes)} across ${report.scannedFiles} files & ${report.scannedFolders} folders",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                if (report.emptyFoldersCount > 0) {
                    Text(
                        text = "${report.emptyFoldersCount} empty subfolder(s) detected",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                if (report.truncatedByDepthOrLimit) {
                    Text(
                        text = "Scan bounded to 6 levels / 6,000 entries to protect low-RAM responsiveness.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (report.categories.isNotEmpty()) {
            Text("CATEGORY BREAKDOWN", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
            report.categories.take(6).forEach { cat ->
                val frac = (cat.totalBytes.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${cat.category.label} (${cat.fileCount})", style = MaterialTheme.typography.bodySmall)
                        Text(FileFormatting.formatFileSize(cat.totalBytes), style = TelemetryMonoSmall)
                    }
                    LinearProgressIndicator(
                        progress = { frac },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape)
                    )
                }
            }
        }

        if (report.largestFiles.isNotEmpty()) {
            HorizontalDivider(color = LocalCyberGlass.current.hairlineBorder)
            Text("LARGEST FILES", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
            report.largestFiles.take(5).forEach { file ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onInspectFile(file) }
                        .padding(vertical = 4.dp),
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
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }
    }
}

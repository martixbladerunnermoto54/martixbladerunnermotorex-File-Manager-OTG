package com.example.ui.shell

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.FileCategory
import com.example.data.FileItem
import com.example.data.SavedFolderRoot
import com.example.data.ViewMode
import com.example.data.WorkspaceTab
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import com.example.data.storage.MountedUsbPartitionSummary
import com.example.data.storage.StorageAccessSnapshot
import com.example.data.storage.StorageCapabilities
import com.example.data.storage.UsbBlockStorageEngine
import com.example.data.storage.WriteRouteKind
import com.example.data.usb.NtfsMountMode
import com.example.data.usb.NtfsSafetyReport
import com.example.data.usb.UsbHardwareTelemetry
import com.example.ui.BrowserUiState
import com.example.ui.StorageRecoveryBannerState
import com.example.ui.components.BreadcrumbPathBar
import com.example.ui.components.CategoryFilterChipsRow
import com.example.ui.components.DualWorkspaceTabBar
import com.example.ui.components.FileItemsBrowser
import com.example.ui.components.StorageDashboardHeader
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrowserWorkspaceSection(
    browserState: BrowserUiState,
    viewMode: ViewMode,
    usbDevices: List<UsbHardwareTelemetry>,
    mountedUsbPartitions: List<MountedUsbPartitionSummary>,
    storageAccess: StorageAccessSnapshot,
    activeTabSavedRoots: List<SavedFolderRoot>,
    storageRecoveryBanner: StorageRecoveryBannerState?,
    activeCapabilities: StorageCapabilities?,
    activeWriteRouteKind: WriteRouteKind = WriteRouteKind.DIRECT_FILE_PATH,
    dismissedNtfsBannerKeys: Set<String> = emptySet(),
    canWriteCurrentDir: Boolean,
    showPowerFileTools: Boolean,
    isAdvancedMode: Boolean = false,
    loadThumbnail: suspend (Uri, Int) -> Bitmap?,
    onSelectTab: (WorkspaceTab) -> Unit,
    onMountFolder: () -> Unit,
    onMountDirectUsb: (Int) -> Unit,
    onToggleNtfsForceReadOnly: (deviceId: Int, partitionIndex: Int, locked: Boolean) -> Unit = { _, _, _ -> },
    onUnlockNtfsOverride: (deviceId: Int, partitionIndex: Int) -> Unit = { _, _ -> },
    onDismissNtfsDirtyBanner: (deviceId: Int, partitionIndex: Int) -> Unit = { _, _ -> },
    onSafelyEjectUsb: (Int) -> Unit,
    onRequestUsbPermission: (Int) -> Unit,
    onOpenStorageAccessHelper: () -> Unit,
    onRequestDirectStorageAccess: () -> Unit,
    onSelectSavedRoot: (SavedFolderRoot) -> Unit,
    onRemoveSavedRoot: (SavedFolderRoot) -> Unit,
    onDismissRecoveryBanner: () -> Unit,
    onSelectCategory: (FileCategory) -> Unit,
    onNavigateUp: () -> Unit,
    onBreadcrumbClick: (Int) -> Unit,
    onRetryScan: () -> Unit,
    onItemClick: (FileItem) -> Unit,
    onItemLongClick: (FileItem) -> Unit,
    onOpenExternal: (FileItem) -> Unit,
    onShareItem: (FileItem) -> Unit,
    onSendToOtherTab: (FileItem) -> Unit,
    onCopyClipboard: (FileItem) -> Unit = {},
    onCutClipboard: (FileItem) -> Unit = {},
    onCopyItem: (FileItem) -> Unit,
    onMoveItem: (FileItem) -> Unit,
    onCompressItem: (FileItem) -> Unit,
    onExtractZipItem: (FileItem) -> Unit,
    onSplitOrJoinItem: (FileItem) -> Unit,
    onConvertApkXapkItem: (FileItem) -> Unit = {},
    onRenameItem: (FileItem) -> Unit,
    onInspectItem: (FileItem) -> Unit,
    onDeleteItem: (FileItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Spacer(Modifier.height(2.dp))

        if (isAdvancedMode || browserState.activeRoot == null) {
            DualWorkspaceTabBar(
                activeTab = browserState.activeTab,
                isUsbConnected = usbDevices.isNotEmpty(),
                onSelectTab = onSelectTab
            )

            StorageDashboardHeader(
                activeTab = browserState.activeTab,
                usbDevices = usbDevices,
                mountedUsbPartitions = mountedUsbPartitions,
                storageAccess = storageAccess,
                savedRoots = activeTabSavedRoots,
                activeRoot = browserState.activeRoot,
                storageUsage = browserState.storageUsage,
                onMountFolder = onMountFolder,
                onMountDirectUsb = onMountDirectUsb,
                onSafelyEjectUsb = onSafelyEjectUsb,
                onRequestUsbPermission = onRequestUsbPermission,
                onOpenStorageAccessHelper = onOpenStorageAccessHelper,
                onSelectSavedRoot = onSelectSavedRoot,
                onRemoveSavedRoot = onRemoveSavedRoot
            )
        }

        storageRecoveryBanner?.let { banner ->
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = glass.statusWarnBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("storage_recovery_banner")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = banner.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = glass.statusWarn
                    )
                    Text(
                        text = banner.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (banner.canRemountSaf) {
                            OutlinedButton(
                                onClick = onMountFolder,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("recovery_remount_saf_button")
                            ) {
                                Text("Re-mount (SAF)", style = TelemetryMonoSmall)
                            }
                        }
                        OutlinedButton(
                            onClick = onDismissRecoveryBanner,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("recovery_dismiss_button")
                        ) {
                            Text("Dismiss", style = TelemetryMonoSmall)
                        }
                    }
                }
            }
        }

        if (browserState.activeRoot != null) {
            val activeUsbPartition = browserState.activeRoot.treeUri
                .takeIf { it.scheme == UsbBlockStorageEngine.USB_SCHEME }
                ?.let { UsbBlockStorageEngine.parseUsbUri(it) }
                ?.let { parsed ->
                    mountedUsbPartitions.firstOrNull {
                        it.deviceId == parsed.deviceId && it.partitionIndex == parsed.partitionIndex
                    }
                }

            if (isAdvancedMode) {
                // Compact Drive Mode & Active Write Route Status Strip (Advanced Mode)
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("drive_write_route_strip"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Active Write Route Badge
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (activeWriteRouteKind == WriteRouteKind.READ_ONLY) {
                            glass.statusWarnBg
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        modifier = Modifier.testTag("active_write_route_chip")
                    ) {
                        Text(
                            text = "Write Route: ${activeWriteRouteKind.badgeLabel}",
                            style = TelemetryMonoSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (activeWriteRouteKind == WriteRouteKind.READ_ONLY) {
                                glass.statusWarn
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    // USB Filesystem & NTFS Mode Chip (e.g. "NTFS • R/W", "NTFS • Read-Only", "exFAT • R/W")
                    if (activeUsbPartition != null) {
                        val fsChipText = activeUsbPartition.ntfsMountMode?.chipLabel
                            ?: "${activeUsbPartition.fsType.label} • ${if (activeUsbPartition.isReadOnly) "Read-Only" else "R/W"}"
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (activeUsbPartition.isReadOnly) glass.statusWarnBg else glass.statusOnlineBg,
                            modifier = Modifier.testTag("usb_fs_mode_chip")
                        ) {
                            Text(
                                text = fsChipText,
                                style = TelemetryMonoSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (activeUsbPartition.isReadOnly) glass.statusWarn else glass.statusOnline,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }

                        // Per-session "Force Read-Only" toggle for clean NTFS drives
                        if (activeUsbPartition.canToggleUserReadOnly) {
                            val isLocked = activeUsbPartition.ntfsMountMode == NtfsMountMode.READ_ONLY_USER_LOCKED
                            FilterChip(
                                selected = isLocked,
                                onClick = {
                                    onToggleNtfsForceReadOnly(
                                        activeUsbPartition.deviceId,
                                        activeUsbPartition.partitionIndex,
                                        !isLocked
                                    )
                                },
                                label = {
                                    Text(
                                        text = if (isLocked) "Force Read-Only: ON" else "Force Read-Only",
                                        style = TelemetryMonoSmall
                                    )
                                },
                                modifier = Modifier.testTag("ntfs_force_readonly_toggle")
                            )
                        }

                        // Prominent Safe Eject chip
                        if (!activeUsbPartition.isVirtualSandbox) {
                            AssistChip(
                                onClick = { onSafelyEjectUsb(activeUsbPartition.deviceId) },
                                label = { Text("Safe Eject", style = TelemetryMonoSmall) },
                                modifier = Modifier.testTag("browser_safe_eject_chip")
                            )
                        }
                    }
                }
            } else if (activeUsbPartition != null && !activeUsbPartition.isVirtualSandbox) {
                // Simple Mode: ultra-compact single-row Safe Eject bar only when browsing physical USB OTG
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${activeUsbPartition.displayName} • ${activeUsbPartition.fsType.label}",
                        style = TelemetryMonoSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    AssistChip(
                        onClick = { onSafelyEjectUsb(activeUsbPartition.deviceId) },
                        label = { Text("Safe Eject", style = TelemetryMonoSmall) },
                        modifier = Modifier.testTag("browser_safe_eject_chip")
                    )
                }
            }

            // Dismissible NTFS Dirty/Hibernated Read-Only Protection Banner
            val bannerKey = activeUsbPartition?.let { "${it.deviceId}:${it.partitionIndex}" }
            val showNtfsDirtyBanner = activeUsbPartition != null &&
                activeUsbPartition.ntfsMountMode == NtfsMountMode.READ_ONLY_DIRTY_FALLBACK &&
                bannerKey !in dismissedNtfsBannerKeys

            if (showNtfsDirtyBanner) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = glass.statusWarnBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ntfs_dirty_readonly_banner")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = activeUsbPartition.ntfsSafetyReport?.bannerTitle
                                ?: NtfsSafetyReport.DIRTY_BANNER_TITLE,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = glass.statusWarn
                        )
                        Text(
                            text = activeUsbPartition.ntfsSafetyReport?.bannerMessage
                                ?: NtfsSafetyReport.DIRTY_BANNER_MESSAGE,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (activeUsbPartition.canUnlockNtfsOverride) {
                                Button(
                                    onClick = {
                                        onUnlockNtfsOverride(
                                            activeUsbPartition.deviceId,
                                            activeUsbPartition.partitionIndex
                                        )
                                    },
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("mount_ntfs_writable_button")
                                ) {
                                    Text("Unlock R/W Override", fontWeight = FontWeight.Bold)
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    onDismissNtfsDirtyBanner(
                                        activeUsbPartition.deviceId,
                                        activeUsbPartition.partitionIndex
                                    )
                                },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("dismiss_ntfs_dirty_banner_button")
                            ) {
                                Text("Dismiss", style = TelemetryMonoSmall)
                            }
                        }
                    }
                }
            } else if (activeCapabilities?.canWrite == false && !showNtfsDirtyBanner) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = glass.statusWarnBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("read_only_volume_banner")
                ) {
                    Text(
                        text = "READ-ONLY VOLUME (${activeCapabilities.providerName} • ${activeCapabilities.filesystemHint}) — Browsing & copying out allowed; tap Grant SAF or switch to USB OTG to write.",
                        style = TelemetryMonoSmall,
                        color = glass.statusWarn,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            if (isAdvancedMode) {
                CategoryFilterChipsRow(
                    selectedCategory = browserState.selectedCategory,
                    onSelectCategory = onSelectCategory
                )
            }

            BreadcrumbPathBar(
                breadcrumbs = browserState.breadcrumbs,
                onNavigateUp = onNavigateUp,
                onBreadcrumbClick = onBreadcrumbClick
            )

            when {
                browserState.isLoading -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }

                browserState.errorMessage != null -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = browserState.errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                            OutlinedButton(
                                onClick = onRetryScan,
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text("Retry Scan")
                            }
                        }
                    }
                }

                browserState.items.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = CyberIcons.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(42.dp)
                            )
                            Text(
                                text = if (browserState.totalRawCount == 0) "Directory empty" else "No matching items",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (browserState.totalRawCount == 0) {
                                    "Tap + to create a folder or .txt file, or transfer files from the other tab."
                                } else {
                                    "Clear search, toggle hidden dotfiles, or switch category chips."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                else -> {
                    FileItemsBrowser(
                        items = browserState.items,
                        activeTab = browserState.activeTab,
                        viewMode = viewMode,
                        isMultiSelectActive = browserState.isMultiSelectActive,
                        selectedUris = browserState.selectedUris,
                        canWriteCurrentDir = canWriteCurrentDir,
                        showPowerFileTools = showPowerFileTools,
                        loadThumbnail = loadThumbnail,
                        onItemClick = onItemClick,
                        onItemLongClick = onItemLongClick,
                        onOpenExternal = onOpenExternal,
                        onShareItem = onShareItem,
                        onSendToOtherTab = onSendToOtherTab,
                        onCopyClipboard = onCopyClipboard,
                        onCutClipboard = onCutClipboard,
                        onCopyItem = onCopyItem,
                        onMoveItem = onMoveItem,
                        onCompressItem = onCompressItem,
                        onExtractZipItem = onExtractZipItem,
                        onSplitOrJoinItem = onSplitOrJoinItem,
                        onConvertApkXapk = onConvertApkXapkItem,
                        onRenameItem = onRenameItem,
                        onInspectItem = onInspectItem,
                        onDeleteItem = onDeleteItem,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        } else if (browserState.activeTab == WorkspaceTab.LOCAL_STORAGE) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .testTag("storage_direct_access_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = CyberIcons.PhoneStorage,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                        Text(
                            text = "Browse Internal Storage Directly",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = if (storageAccess.isAllFilesAccessSupported) {
                            "Grant one-time All Files Access so every folder on Internal Storage opens immediately like Google Files — without repeatedly picking folders."
                        } else {
                            "Grant Storage Permission once so Internal Storage folders list directly inside the app."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onRequestDirectStorageAccess,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("storage_tab_allow_all_files_button")
                    ) {
                        Text(
                            text = if (storageAccess.isAllFilesAccessSupported) "Allow All Files Access (One-Time)"
                            else "Allow Storage Access",
                            fontWeight = FontWeight.Bold
                        )
                    }
                    FilledTonalButton(
                        onClick = onMountFolder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("storage_tab_mount_saf_button")
                    ) {
                        Text("Or Pin a Single Folder (SAF)")
                    }
                }
            }
        }
    }
}

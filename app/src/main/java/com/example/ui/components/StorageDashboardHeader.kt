package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.SavedFolderRoot
import com.example.data.StorageUsageInfo
import com.example.data.WorkspaceTab
import com.example.data.storage.MountedUsbPartitionSummary
import com.example.data.storage.StorageAccessSnapshot
import com.example.data.storage.UsbBlockStorageEngine
import com.example.data.usb.UsbHardwareTelemetry
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

@Composable
fun DualWorkspaceTabBar(
    activeTab: WorkspaceTab,
    isUsbConnected: Boolean,
    onSelectTab: (WorkspaceTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current

    GlassCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            WorkspaceTab.entries.forEach { tab ->
                val selected = activeTab == tab
                val icon = if (tab == WorkspaceTab.OTG_DRIVE) CyberIcons.Usb else CyberIcons.PhoneStorage
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelectTab(tab) }
                        .testTag("workspace_tab_${tab.name.lowercase()}"),
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                    border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.75f))
                    else null
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = tab.label,
                            style = TelemetryMonoSmall,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (tab == WorkspaceTab.OTG_DRIVE && isUsbConnected) {
                            Spacer(Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(glass.statusOnline)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StorageDashboardHeader(
    activeTab: WorkspaceTab,
    usbDevices: List<UsbHardwareTelemetry>,
    mountedUsbPartitions: List<MountedUsbPartitionSummary>,
    storageAccess: StorageAccessSnapshot,
    savedRoots: List<SavedFolderRoot>,
    activeRoot: SavedFolderRoot?,
    storageUsage: StorageUsageInfo?,
    onMountFolder: () -> Unit,
    onMountDirectUsb: (Int) -> Unit,
    onSafelyEjectUsb: (Int) -> Unit,
    onRequestUsbPermission: (Int) -> Unit,
    onOpenStorageAccessHelper: () -> Unit,
    onSelectSavedRoot: (SavedFolderRoot) -> Unit,
    onRemoveSavedRoot: (SavedFolderRoot) -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current
    val primaryUsb = usbDevices.firstOrNull { it.isMassStorage } ?: usbDevices.firstOrNull()
    val activeUsbPartition = activeRoot?.let { root ->
        if (root.treeUri.scheme == UsbBlockStorageEngine.USB_SCHEME) {
            val parsed = UsbBlockStorageEngine.parseUsbUri(root.treeUri)
            mountedUsbPartitions.firstOrNull {
                parsed != null && it.deviceId == parsed.deviceId && it.partitionIndex == parsed.partitionIndex
            }
        } else null
    }
    val isConnected = primaryUsb != null || activeUsbPartition != null
    var diagnosticsExpanded by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        GlassCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("storage_telemetry_card"),
            shape = MaterialTheme.shapes.large,
            highlighted = activeTab == WorkspaceTab.OTG_DRIVE && isConnected
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (activeTab == WorkspaceTab.OTG_DRIVE) {
                    // =================================================================
                    // OTG HARDWARE & STORAGE CARD (States A, B, and C)
                    // =================================================================
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isConnected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceContainerHigh
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = CyberIcons.Usb,
                                contentDescription = "USB OTG Hardware",
                                tint = if (isConnected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = when {
                                        primaryUsb != null -> primaryUsb.productName
                                        activeRoot != null -> activeRoot.displayName
                                        else -> "NO OTG DEVICE DETECTED"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = when {
                                        isConnected -> glass.statusOnlineBg
                                        activeRoot != null -> MaterialTheme.colorScheme.primaryContainer
                                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                                    }
                                ) {
                                    Text(
                                        text = when {
                                            isConnected && activeRoot != null -> "MOUNTED"
                                            isConnected -> "CONNECTED"
                                            activeRoot != null -> "SAF READY"
                                            else -> "STANDBY"
                                        },
                                        style = TelemetryMonoSmall,
                                        color = when {
                                            isConnected -> glass.statusOnline
                                            activeRoot != null -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            if (primaryUsb != null) {
                                Text(
                                    text = "${primaryUsb.manufacturerName} • ${primaryUsb.vidPidTag}",
                                    style = TelemetryMonoSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${primaryUsb.massStorageComplianceTag} • ${primaryUsb.speedIndicator}",
                                    style = TelemetryMonoSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else if (activeRoot == null) {
                                // State A: Concise connection checklist
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "• Connect a USB-C / Micro-USB OTG adapter & flash drive",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "• Enable OTG in phone Settings if required & keep screen unlocked",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                Text(
                                    text = "Mounted SAF volume active • Tap below to switch drives",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // State C: Segmented storage bar when OS/SAF exposes capacity stats
                    if (storageUsage != null) {
                        StorageCapacityBar(storageUsage = storageUsage)
                    }

                    // Primary CTA: MOUNT / OPEN OTG DRIVE + Direct USB / Safely Eject controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onMountFolder,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("mount_folder_primary_button")
                        ) {
                            Icon(
                                imageVector = CyberIcons.Usb,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (activeRoot == null) "MOUNT OTG (SAF)" else "SWITCH OTG (SAF)",
                                style = TelemetryMonoSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (activeUsbPartition != null) {
                            OutlinedButton(
                                onClick = { onSafelyEjectUsb(activeUsbPartition.deviceId) },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("header_safe_eject_otg_button")
                            ) {
                                Text(
                                    text = "SAFELY EJECT OTG",
                                    style = TelemetryMonoSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        } else if (primaryUsb != null && primaryUsb.isMassStorage) {
                            OutlinedButton(
                                onClick = { onMountDirectUsb(primaryUsb.deviceId) },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("header_mount_direct_usb_button")
                            ) {
                                Text(
                                    text = "DIRECT USB",
                                    style = TelemetryMonoSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // Expandable USB Hardware & Filesystem Diagnostics Drawer
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .clickable { diagnosticsExpanded = !diagnosticsExpanded }
                            .testTag("toggle_usb_diagnostics_button"),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, glass.hairlineBorder)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "USB HARDWARE & FILESYSTEM DIAGNOSTICS",
                                    style = TelemetryMonoSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Icon(
                                    imageVector = if (diagnosticsExpanded) Icons.Rounded.KeyboardArrowUp
                                    else Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = "Toggle USB diagnostics",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            AnimatedVisibility(visible = diagnosticsExpanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    HorizontalDivider(color = glass.hairlineBorder)
                                    if (primaryUsb != null) {
                                        DiagRow("DEVICE ROLE", primaryUsb.deviceRole.label)
                                        DiagRow("DEVICE NODE", primaryUsb.deviceName)
                                        DiagRow("VID : PID", primaryUsb.vidPidTag)
                                        DiagRow("IFACE / CSP", "${primaryUsb.interfaceCount} iface • ${primaryUsb.classSubclassProtocol}")
                                        DiagRow("USB SPEED", "${primaryUsb.usbVersionLabel} (${primaryUsb.speedIndicator})")
                                        val bulkInDesc = primaryUsb.bulkInEndpoints.joinToString(", ") {
                                            "${it.addressHex} IN (${it.maxPacketSizeBytes} B)"
                                        }.ifEmpty { "None" }
                                        val bulkOutDesc = primaryUsb.bulkOutEndpoints.joinToString(", ") {
                                            "${it.addressHex} OUT (${it.maxPacketSizeBytes} B)"
                                        }.ifEmpty { "None" }
                                        DiagRow("BULK IN EP", bulkInDesc)
                                        DiagRow("BULK OUT EP", bulkOutDesc)
                                        DiagRow(
                                            "SERIAL",
                                            primaryUsb.serialNumber
                                                ?: if (primaryUsb.hasUsbPermission) "Not reported" else "Permission required"
                                        )
                                        DiagRow("RAW BRIDGE", primaryUsb.rawBridgeProbe.transportLabel)
                                        if (primaryUsb.advisoryNote.isNotBlank()) {
                                            Text(
                                                text = primaryUsb.advisoryNote,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.secondary
                                            )
                                        }

                                        if (!primaryUsb.hasUsbPermission) {
                                            OutlinedButton(
                                                onClick = { onRequestUsbPermission(primaryUsb.deviceId) },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(40.dp)
                                                    .testTag("request_usb_permission_button")
                                            ) {
                                                Text(
                                                    text = "Grant Raw USB Telemetry Permission",
                                                    style = TelemetryMonoSmall
                                                )
                                            }
                                        }
                                    } else {
                                        DiagRow("USB BUS", "No USB OTG mass storage device enumerated")
                                    }

                                    DiagRow("ANDROID TIER", storageAccess.tier.label)
                                    Text(
                                        text = "Filesystem Note: FAT32 works universally across Android. exFAT and NTFS mounting depend on your device's Android OS kernel; if stock Android does not mount an NTFS drive, formatting the drive as exFAT is recommended.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // =================================================================
                    // LOCAL STORAGE WORKSPACE HEADER
                    // =================================================================
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = CyberIcons.PhoneStorage,
                                contentDescription = "Local storage",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeRoot?.displayName ?: "LOCAL STORAGE // SAF",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = storageAccess.tier.label,
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (storageUsage != null) {
                        StorageCapacityBar(storageUsage = storageUsage)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onMountFolder,
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .testTag("mount_folder_primary_button")
                        ) {
                            Icon(CyberIcons.Folder, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "SELECT FOLDER",
                                style = TelemetryMonoSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (!storageAccess.isEnhancedStorageGranted) {
                            OutlinedButton(
                                onClick = onOpenStorageAccessHelper,
                                modifier = Modifier
                                    .height(46.dp)
                                    .testTag("all_files_access_helper_button")
                            ) {
                                Text(
                                    text = if (storageAccess.isAllFilesAccessSupported) "ALL FILES" else "PERMISSIONS",
                                    style = TelemetryMonoSmall
                                )
                            }
                        }
                    }
                }
            }
        }

        // Saved Roots Strip for Active Tab
        if (savedRoots.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(savedRoots, key = { it.uriString }) { root ->
                    val selected = activeRoot?.uriString == root.uriString
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectSavedRoot(root) },
                        label = {
                            Text(
                                text = root.displayName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (root.isRemovableUsb) CyberIcons.Usb else CyberIcons.Folder,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                        },
                        trailingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Unmount ${root.displayName}",
                                modifier = Modifier
                                    .size(15.dp)
                                    .clickable { onRemoveSavedRoot(root) }
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.testTag("saved_root_chip_${root.displayName}")
                    )
                }
                item {
                    OutlinedButton(
                        onClick = onMountFolder,
                        modifier = Modifier
                            .height(34.dp)
                            .testTag("add_root_chip_button")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageCapacityBar(storageUsage: StorageUsageInfo) {
    val glass = LocalCyberGlass.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${FileFormatting.formatFileSize(storageUsage.usedBytes)} / ${FileFormatting.formatFileSize(storageUsage.totalBytes)}",
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "${FileFormatting.formatFileSize(storageUsage.availableBytes)} free",
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        LinearProgressIndicator(
            progress = { storageUsage.usedFraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(CircleShape),
            color = if (storageUsage.usedFraction > 0.88f) glass.statusWarn
            else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
        )
    }
}

@Composable
private fun DiagRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(104.dp)
        )
        Text(
            text = value,
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

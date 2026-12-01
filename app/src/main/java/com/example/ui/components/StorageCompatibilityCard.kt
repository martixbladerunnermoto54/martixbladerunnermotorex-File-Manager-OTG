package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.storage.MountedUsbPartitionSummary
import com.example.data.usb.CompatibilityVerdict
import com.example.data.usb.StorageCompatibilityReport
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

/**
 * Renders an explicit **Pen Drive Format vs. Device OS Compatibility Card** with live
 * Total / Free / Used storage telemetry, "Do NOT Tap Android's Format Popup" protection banner,
 * FAT32 4 GiB warning, Open Drive action, and Safely Eject OTG button.
 */
@Composable
fun MountedUsbCompatibilityCard(
    partition: MountedUsbPartitionSummary,
    onOpenPartition: (MountedUsbPartitionSummary) -> Unit,
    onSafelyEject: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current
    val report = partition.compatibilityReport
    val usedPct = (partition.usedFraction * 100f).toInt().coerceIn(0, 100)
    val tightFreeSpace = partition.totalBytes > 0L && partition.usedFraction >= 0.90f

    val badgeBg = when (report.verdict) {
        CompatibilityVerdict.MATCHED_NATIVE -> glass.statusOnlineBg
        CompatibilityVerdict.BRIDGE_COMPATIBLE -> MaterialTheme.colorScheme.primaryContainer
        CompatibilityVerdict.LIMITATION_NOTICE -> glass.statusWarnBg
    }
    val badgeFg = when (report.verdict) {
        CompatibilityVerdict.MATCHED_NATIVE -> glass.statusOnline
        CompatibilityVerdict.BRIDGE_COMPATIBLE -> MaterialTheme.colorScheme.primary
        CompatibilityVerdict.LIMITATION_NOTICE -> glass.statusWarn
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .tvFocusOutline(MaterialTheme.shapes.medium)
            .clip(MaterialTheme.shapes.medium)
            .clickable { onOpenPartition(partition) }
            .testTag("usb_compat_card_${partition.deviceId}_${partition.partitionIndex}"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            if (partition.isVirtualSandbox) MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Header: Drive Name + Sandbox / Format / R/W Badges
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = partition.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = badgeBg
                        ) {
                            Text(
                                text = "${partition.fsType.label} • ${if (partition.isReadOnly) "READ-ONLY" else "R/W"}",
                                style = TelemetryMonoSmall,
                                color = badgeFg,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = "${partition.vendorProduct} • ${partition.partitionScheme.label} • ${partition.usbSpeedLabel}",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (partition.isVirtualSandbox) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = "VIRTUAL OTG SANDBOX (PREVIEW MODE — SIMULATED DRIVE)",
                        style = TelemetryMonoSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // Live Total / Free / Used Capacity Bar
            if (partition.totalBytes > 0L) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Used: ${FileFormatting.formatFileSize(partition.usedBytes)} ($usedPct%)",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Free: ${FileFormatting.formatFileSize(partition.freeBytes)} / ${FileFormatting.formatFileSize(partition.totalBytes)}",
                            style = TelemetryMonoSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (tightFreeSpace) glass.statusWarn else MaterialTheme.colorScheme.primary
                        )
                    }
                    LinearProgressIndicator(
                        progress = { partition.usedFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                        color = if (tightFreeSpace) glass.statusWarn else MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                }
            }

            HorizontalDivider(color = glass.hairlineBorder)

            // Explicit Pen Drive Format vs. Device Format Compatibility Summary
            CompatibilityMatrixBlock(report = report)

            // Action Row: Open Drive + Safely Eject OTG
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onOpenPartition(partition) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("usb_open_partition_${partition.deviceId}_${partition.partitionIndex}")
                ) {
                    Icon(CyberIcons.Folder, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("BROWSE DRIVE", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = { onSafelyEject(partition.deviceId) },
                    modifier = Modifier
                        .height(48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("usb_safe_eject_${partition.deviceId}")
                ) {
                    Text(
                        text = if (partition.isVirtualSandbox) "EJECT SIM" else "SAFELY EJECT OTG",
                        style = TelemetryMonoSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
fun CompatibilityMatrixBlock(
    report: StorageCompatibilityReport,
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current
    val verdictColor = when (report.verdict) {
        CompatibilityVerdict.MATCHED_NATIVE -> glass.statusOnline
        CompatibilityVerdict.BRIDGE_COMPATIBLE -> MaterialTheme.colorScheme.primary
        CompatibilityVerdict.LIMITATION_NOTICE -> glass.statusWarn
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = "COMPATIBILITY: ${report.verdict.label.uppercase()}",
            style = TelemetryMonoSmall,
            fontWeight = FontWeight.Bold,
            color = verdictColor
        )
        CompatInfoRow("PEN DRIVE FORMAT", "${report.detectedDriveFormat} (${report.partitionSchemeLabel})")
        CompatInfoRow("DEVICE OS SUPPORT", report.deviceOsSupportLabel)
        CompatInfoRow("BLADERUNNER ACCESS", report.bladeRunnerAccessLabel)

        Text(
            text = report.summaryMessage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )

        if (report.showDoNotFormatWarning) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = glass.statusWarnBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("do_not_format_warning_banner")
            ) {
                Text(
                    text = "DO NOT TAP ANDROID'S 'FORMAT USB DRIVE' POPUP — Your data is intact. Browse & copy files safely inside BladeRunner OTG without erasing the pen drive.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = glass.statusWarn,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                )
            }
        }

        if (report.limitationNote != null) {
            Text(
                text = "Note: ${report.limitationNote}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun VirtualOtgSandboxToggleRow(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .tvFocusOutline(MaterialTheme.shapes.small)
            .testTag("virtual_otg_sandbox_toggle_row"),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, glass.hairlineBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Virtual OTG Sandbox (Preview Mode)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Simulates NTFS, exFAT & FAT32 (>4 GiB test) drives for AI Studio emulator inspection",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.testTag("virtual_otg_sandbox_switch")
            )
        }
    }
}

@Composable
private fun CompatInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(128.dp)
        )
        Text(
            text = value,
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

package com.example.ui.dualpane

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.analysis.DiffStatus
import com.example.data.analysis.DirectoryComparator
import com.example.data.analysis.DirectoryDiffEntry
import com.example.data.analysis.SafeSyncPlan
import com.example.data.analysis.SyncDirection
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DirectoryCompareSyncSheet(
    state: DirectoryCompareUiState,
    onExecuteSyncPlan: (SafeSyncPlan) -> Unit,
    onDismiss: () -> Unit
) {
    val glass = LocalCyberGlass.current
    val report = state.report

    var selectedDirection by remember { mutableStateOf(SyncDirection.TWO_WAY_SAFE) }
    var includeDeletions by remember { mutableStateOf(false) }
    var showOnlyDifferences by remember { mutableStateOf(true) }
    var pendingDestructiveConfirmPlan by remember { mutableStateOf<SafeSyncPlan?>(null) }

    val syncPlan = remember(report, selectedDirection, includeDeletions) {
        DirectoryComparator.buildSyncPlan(
            report = report,
            direction = selectedDirection,
            includeDeletions = includeDeletions
        )
    }

    val destinationWritable = when (selectedDirection) {
        SyncDirection.LEFT_TO_RIGHT -> state.rightCanWrite
        SyncDirection.RIGHT_TO_LEFT -> state.leftCanWrite
        SyncDirection.TWO_WAY_SAFE -> state.leftCanWrite && state.rightCanWrite
    }

    val displayedEntries = remember(report, showOnlyDifferences) {
        if (showOnlyDifferences) report.entries.filter { it.status != DiffStatus.IDENTICAL }
        else report.entries
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Directory Compare & Safe Sync", style = MaterialTheme.typography.titleLarge)
                Text(
                    text = "L: ${report.leftLabel}  ⇄  R: ${report.rightLabel}",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Diff summary chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DiffSummaryPill("Diffs: ${report.differenceCount}", MaterialTheme.colorScheme.primary)
                DiffSummaryPill("Same: ${report.identicalCount}", MaterialTheme.colorScheme.onSurfaceVariant)
                DiffSummaryPill("Only L: ${report.onlyLeftCount}", MaterialTheme.colorScheme.secondary)
                DiffSummaryPill("Only R: ${report.onlyRightCount}", MaterialTheme.colorScheme.secondary)
                if (report.newerLeftCount > 0) DiffSummaryPill("Newer L: ${report.newerLeftCount}", glass.statusWarn)
                if (report.newerRightCount > 0) DiffSummaryPill("Newer R: ${report.newerRightCount}", glass.statusWarn)
                if (report.sizeDiffersCount > 0) DiffSummaryPill("Size ≠: ${report.sizeDiffersCount}", MaterialTheme.colorScheme.error)
            }

            // Sync planner controls
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "SYNC DIRECTION",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SyncDirection.entries.forEach { dir ->
                            FilterChip(
                                selected = selectedDirection == dir,
                                onClick = {
                                    selectedDirection = dir
                                    if (dir == SyncDirection.TWO_WAY_SAFE) includeDeletions = false
                                },
                                label = { Text(dir.label, style = TelemetryMonoSmall) },
                                modifier = Modifier.testTag("sync_direction_chip_${dir.name}")
                            )
                        }
                    }

                    if (selectedDirection != SyncDirection.TWO_WAY_SAFE) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Delete extra destination items",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (includeDeletions) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Off by default. Requires extra confirmation before deleting.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = includeDeletions,
                                onCheckedChange = { includeDeletions = it },
                                modifier = Modifier.testTag("sync_include_deletions_switch")
                            )
                        }
                    }

                    HorizontalDivider(color = glass.hairlineBorder)

                    // Action plan preview
                    val planSummary = buildString {
                        append("PLAN: ${syncPlan.copyActions.size} copy")
                        append(" • ${syncPlan.updateActions.size} update")
                        if (syncPlan.deleteActions.isNotEmpty()) {
                            append(" • ${syncPlan.deleteActions.size} DELETE")
                        }
                        if (syncPlan.skippedAmbiguousCount > 0) {
                            append(" • ${syncPlan.skippedAmbiguousCount} skipped (ambiguous)")
                        }
                        if (syncPlan.estimatedCopyBytes > 0L) {
                            append(" (${FileFormatting.formatFileSize(syncPlan.estimatedCopyBytes)})")
                        }
                    }
                    Text(
                        text = planSummary,
                        style = TelemetryMonoSmall,
                        color = if (syncPlan.hasDestructiveDeletions) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary
                    )

                    if (!destinationWritable) {
                        Text(
                            text = "Target pane is read-only — switch sync direction or mount a writable volume.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            // Diff filter toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (showOnlyDifferences) "DIFFERENCES (${displayedEntries.size})" else "ALL ENTRIES (${displayedEntries.size})",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(
                    onClick = { showOnlyDifferences = !showOnlyDifferences },
                    modifier = Modifier.testTag("compare_toggle_diff_filter_button")
                ) {
                    Text(
                        text = if (showOnlyDifferences) "Show Identical Too" else "Only Differences",
                        style = TelemetryMonoSmall
                    )
                }
            }

            if (displayedEntries.isEmpty()) {
                Text(
                    text = if (report.entries.isEmpty()) "Both directories are empty."
                    else "Directories match completely (within 2s FAT32 timestamp tolerance).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(displayedEntries, key = { "${it.name}_${it.status.name}" }) { diff ->
                        DiffEntryRow(diff = diff)
                    }
                }
            }

            Button(
                onClick = {
                    if (syncPlan.hasDestructiveDeletions) {
                        pendingDestructiveConfirmPlan = syncPlan
                    } else {
                        onDismiss()
                        onExecuteSyncPlan(syncPlan)
                    }
                },
                enabled = syncPlan.actions.isNotEmpty() && destinationWritable,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("execute_safe_sync_button")
            ) {
                Text(
                    text = if (syncPlan.actions.isEmpty()) {
                        "Already In Sync"
                    } else {
                        "Run Sync Plan (${syncPlan.actions.size} action(s))"
                    },
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }

    pendingDestructiveConfirmPlan?.let { destructivePlan ->
        AlertDialog(
            onDismissRequest = { pendingDestructiveConfirmPlan = null },
            title = { Text("Confirm Sync Deletions", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    text = "This sync plan will permanently delete ${destructivePlan.deleteActions.size} extra item(s) on the target pane in addition to ${destructivePlan.copyActions.size + destructivePlan.updateActions.size} copy/update action(s). Proceed?",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDestructiveConfirmPlan = null
                        onDismiss()
                        onExecuteSyncPlan(destructivePlan)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("confirm_destructive_sync_button")
                ) {
                    Text("Sync & Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDestructiveConfirmPlan = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun DiffSummaryPill(text: String, tint: androidx.compose.ui.graphics.Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f))
    ) {
        Text(
            text = text,
            style = TelemetryMonoSmall,
            color = tint,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun DiffEntryRow(diff: DirectoryDiffEntry) {
    val glass = LocalCyberGlass.current
    val badgeColor = when (diff.status) {
        DiffStatus.IDENTICAL -> MaterialTheme.colorScheme.onSurfaceVariant
        DiffStatus.ONLY_LEFT, DiffStatus.ONLY_RIGHT -> MaterialTheme.colorScheme.primary
        DiffStatus.NEWER_LEFT, DiffStatus.NEWER_RIGHT -> glass.statusWarn
        DiffStatus.SIZE_DIFFERS -> MaterialTheme.colorScheme.error
    }

    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (diff.isDirectory) "${diff.name}/" else diff.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val sizeInfo = buildString {
                    diff.leftSizeBytes?.let { append("L: ${FileFormatting.formatFileSize(it)}") }
                    if (diff.leftSizeBytes != null && diff.rightSizeBytes != null) append("  |  ")
                    diff.rightSizeBytes?.let { append("R: ${FileFormatting.formatFileSize(it)}") }
                    if (isEmpty() && diff.isDirectory) append("Directory")
                }
                if (sizeInfo.isNotEmpty()) {
                    Text(
                        text = sizeInfo,
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = diff.status.label.uppercase(),
                style = TelemetryMonoSmall,
                color = badgeColor,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

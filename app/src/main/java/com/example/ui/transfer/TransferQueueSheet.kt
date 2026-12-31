package com.example.ui.transfer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.transfer.ConflictPolicy
import com.example.data.transfer.TransferHistoryEntry
import com.example.data.transfer.TransferJobSnapshot
import com.example.data.transfer.TransferJobStatus
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferQueueSheet(
    jobs: List<TransferJobSnapshot>,
    history: List<TransferHistoryEntry>,
    verifySha256Enabled: Boolean,
    defaultConflictPolicy: ConflictPolicy,
    onToggleVerifySha256: (Boolean) -> Unit,
    onSelectConflictPolicy: (ConflictPolicy) -> Unit,
    onTogglePauseActive: () -> Unit,
    onCancelOrRemoveJob: (String) -> Unit,
    onRetryJob: (String) -> Unit,
    onClearFinishedJobs: () -> Unit,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) } // 0 = Queue, 1 = History
    val glass = LocalCyberGlass.current

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Transfer Engine", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "64 KB buffered FIFO queue • Safe cleanup • Optional SHA-256 verify",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Transfer safety & conflict policy controls
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Verify SHA-256 After Transfer",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Reads back destination bytes to confirm exact cryptographic integrity",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = verifySha256Enabled,
                            onCheckedChange = onToggleVerifySha256,
                            modifier = Modifier.testTag("toggle_verify_sha256_switch")
                        )
                    }

                    HorizontalDivider(color = glass.hairlineBorder)

                    Text(
                        text = "COLLISION POLICY",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ConflictPolicy.entries.forEach { policy ->
                            FilterChip(
                                selected = defaultConflictPolicy == policy,
                                onClick = { onSelectConflictPolicy(policy) },
                                label = { Text(policy.shortLabel, style = TelemetryMonoSmall) },
                                modifier = Modifier.testTag("conflict_policy_chip_${policy.name}")
                            )
                        }
                    }
                }
            }

            // Queue vs History switcher
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    0 to "Queue (${jobs.size})",
                    1 to "History (${history.size})"
                ).forEach { (idx, title) ->
                    val active = selectedTab == idx
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { selectedTab = idx }
                            .testTag("transfer_sheet_tab_$idx"),
                        color = if (active) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(
                            1.dp,
                            if (active) MaterialTheme.colorScheme.primary else glass.hairlineBorder
                        )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }

            if (selectedTab == 0) {
                if (jobs.isEmpty()) {
                    Text(
                        text = "No active or queued transfers. Copy or Move files to enqueue operations here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    if (jobs.any { it.status.isTerminal }) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = onClearFinishedJobs,
                                modifier = Modifier.testTag("clear_finished_queue_button")
                            ) {
                                Text("Clear Finished", style = TelemetryMonoSmall)
                            }
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(jobs, key = { it.id }) { job ->
                            TransferQueueJobCard(
                                job = job,
                                onTogglePause = onTogglePauseActive,
                                onCancelOrRemove = { onCancelOrRemoveJob(job.id) },
                                onRetry = { onRetryJob(job.id) }
                            )
                        }
                    }
                }
            } else {
                if (history.isEmpty()) {
                    Text(
                        text = "No transfer history recorded yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = onClearHistory,
                            modifier = Modifier.testTag("clear_transfer_history_button")
                        ) {
                            Text("Clear History", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.error)
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(history, key = { "${it.id}_${it.timestampMs}" }) { entry ->
                            TransferHistoryRow(entry = entry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TransferQueueJobCard(
    job: TransferJobSnapshot,
    onTogglePause: () -> Unit,
    onCancelOrRemove: () -> Unit,
    onRetry: () -> Unit
) {
    val glass = LocalCyberGlass.current
    val statusColor = when (job.status) {
        TransferJobStatus.COMPLETED -> MaterialTheme.colorScheme.primary
        TransferJobStatus.FAILED, TransferJobStatus.CANCELLED -> MaterialTheme.colorScheme.error
        TransferJobStatus.PAUSED, TransferJobStatus.WAITING_CONFLICT -> glass.statusWarn
        else -> MaterialTheme.colorScheme.secondary
    }

    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${job.label} → ${job.destinationLabel}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = job.status.label.uppercase(Locale.US),
                    style = TelemetryMonoSmall,
                    color = statusColor
                )
            }

            if (job.isActive) {
                LinearProgressIndicator(
                    progress = { job.progressFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                )
                val speedStr = String.format(Locale.US, "%.1f MB/s", job.speedMBps)
                Text(
                    text = "${job.currentFileName.ifBlank { "Scanning…" }} • ${job.completedFiles}/${job.totalFiles} • $speedStr",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                val verifiedNote = if (job.verifiedFiles > 0) " • ${job.verifiedFiles} SHA-256 OK" else ""
                val skippedNote = if (job.skippedFiles > 0) " • ${job.skippedFiles} skipped" else ""
                Text(
                    text = "${job.completedFiles} file(s) • ${FileFormatting.formatFileSize(job.bytesTransferred)}$verifiedNote$skippedNote",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            job.errorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (job.status == TransferJobStatus.RUNNING || job.status == TransferJobStatus.PAUSED || job.status == TransferJobStatus.VERIFYING) {
                    OutlinedButton(
                        onClick = onTogglePause,
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .testTag("queue_job_pause_resume_${job.id}")
                    ) {
                        Text(
                            text = if (job.status == TransferJobStatus.PAUSED) "Resume" else "Pause",
                            style = TelemetryMonoSmall
                        )
                    }
                    Spacer(Modifier.padding(horizontal = 4.dp))
                }
                if (job.canRetry) {
                    OutlinedButton(
                        onClick = onRetry,
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .testTag("queue_job_retry_${job.id}")
                    ) {
                        Text("Retry", style = TelemetryMonoSmall)
                    }
                    Spacer(Modifier.padding(horizontal = 4.dp))
                }
                TextButton(
                    onClick = onCancelOrRemove,
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .testTag("queue_job_cancel_remove_${job.id}")
                ) {
                    Text(
                        text = if (job.status.isTerminal) "Remove" else "Cancel",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferHistoryRow(entry: TransferHistoryEntry) {
    val statusColor = when (entry.status) {
        TransferJobStatus.COMPLETED -> MaterialTheme.colorScheme.primary
        TransferJobStatus.FAILED, TransferJobStatus.CANCELLED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${entry.label} → ${entry.destinationLabel}",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = entry.status.label.uppercase(Locale.US),
                    style = TelemetryMonoSmall,
                    color = statusColor
                )
            }
            val verifiedNote = if (entry.filesVerified > 0) " • ${entry.filesVerified} SHA-256 OK" else ""
            val skippedNote = if (entry.filesSkipped > 0) " • ${entry.filesSkipped} skipped" else ""
            Text(
                text = "${entry.filesTransferred} file(s) • ${FileFormatting.formatFileSize(entry.bytesTransferred)} • ${FileFormatting.formatDuration(entry.durationMs)}$verifiedNote$skippedNote",
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = FileFormatting.formatDate(entry.timestampMs),
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
            )
            entry.errorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

package com.example.ui.automation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.automation.QueueJobStatus
import com.example.data.automation.TransferJobRecord
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall

@Composable
fun AutomationCenterScreen(
    jobs: List<TransferJobRecord>,
    onCancelJob: (String) -> Unit,
    onDismissJob: (String) -> Unit,
    onClearFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (active, recoverable, history) = remember(jobs) {
        val activeList = mutableListOf<TransferJobRecord>()
        val recoverableList = mutableListOf<TransferJobRecord>()
        val historyList = mutableListOf<TransferJobRecord>()
        for (job in jobs) {
            when (job.status) {
                QueueJobStatus.RUNNING, QueueJobStatus.QUEUED -> activeList.add(job)
                QueueJobStatus.RECOVERABLE -> recoverableList.add(job)
                else -> historyList.add(job)
            }
        }
        Triple(activeList, recoverableList, historyList)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("automation_center_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "auto_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Automation & Transfer Center", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("${active.size} active • ${recoverable.size} recoverable • ${history.size} logged", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (history.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onClearFinished,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("automation_clear_btn")
                    ) {
                        Text("Clear")
                    }
                }
            }
        }

        if (recoverable.isNotEmpty()) {
            item(key = "auto_recoverable_title") {
                Text("INTERRUPTED OPERATIONS", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
            }
            items(recoverable, key = { "rec_${it.id}" }) { job ->
                JobCard(job = job, onCancel = {}, onDismiss = { onDismissJob(job.id) })
            }
        }

        if (active.isNotEmpty()) {
            item(key = "auto_active_title") {
                Text("ACTIVE QUEUE", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
            items(active, key = { "act_${it.id}" }) { job ->
                JobCard(job = job, onCancel = { onCancelJob(job.id) }, onDismiss = {})
            }
        }

        if (jobs.isEmpty()) {
            item(key = "auto_empty") {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("No transfers yet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "Copy, move, compress, extract, verify, backup, and download jobs appear here with live progress and crash-safe recovery.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        if (history.isNotEmpty()) {
            item(key = "auto_hist_title") {
                Text("OPERATION HISTORY", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(history, key = { "hist_${it.id}" }) { job ->
                JobCard(job = job, onCancel = {}, onDismiss = { onDismissJob(job.id) })
            }
        }
    }
}

@Composable
private fun JobCard(
    job: TransferJobRecord,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    val chipColor = when (job.status) {
        QueueJobStatus.COMPLETED -> MaterialTheme.colorScheme.primaryContainer
        QueueJobStatus.RUNNING, QueueJobStatus.QUEUED -> MaterialTheme.colorScheme.secondaryContainer
        QueueJobStatus.FAILED, QueueJobStatus.RECOVERABLE -> MaterialTheme.colorScheme.errorContainer
        QueueJobStatus.CANCELLED -> MaterialTheme.colorScheme.surfaceVariant
    }
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${job.kind.label}: ${job.title}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Surface(shape = RoundedCornerShape(8.dp), color = chipColor) {
                    Text(job.status.label, style = TelemetryMonoSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                }
            }
            if (job.status == QueueJobStatus.RUNNING) {
                if (job.bytesTotal > 0L) {
                    LinearProgressIndicator(progress = { job.progressFraction }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "${FileFormatting.formatFileSize(job.bytesDone)} / ${FileFormatting.formatFileSize(job.bytesTotal)}",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            if (job.summary.isNotBlank()) {
                Text(job.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (job.status == QueueJobStatus.RUNNING || job.status == QueueJobStatus.QUEUED) {
                    TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                } else {
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Dismiss") }
                }
            }
        }
    }
}

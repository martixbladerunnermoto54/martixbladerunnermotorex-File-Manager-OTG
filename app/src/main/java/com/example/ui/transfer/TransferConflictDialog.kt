package com.example.ui.transfer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.example.data.transfer.ConflictAction
import com.example.data.transfer.ConflictPrompt
import com.example.data.transfer.ConflictResolution
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall

@Composable
fun TransferConflictDialog(
    prompt: ConflictPrompt,
    onResolve: (ConflictResolution) -> Unit
) {
    var applyToAll by remember(prompt.jobId, prompt.sourceName) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { /* User must pick an explicit conflict action */ },
        title = {
            Text(
                text = "File Already Exists",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "\"${prompt.sourceName}\" already exists in ${prompt.destinationLabel}.",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )

                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "INCOMING FILE",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${FileFormatting.formatFileSize(prompt.sourceSizeBytes)} • ${FileFormatting.formatDate(prompt.sourceModifiedMs)}",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "EXISTING DESTINATION FILE",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = "${FileFormatting.formatFileSize(prompt.existingSizeBytes)} • ${FileFormatting.formatDate(prompt.existingModifiedMs)}",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { applyToAll = !applyToAll }
                        .testTag("conflict_apply_to_all_row"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = applyToAll,
                        onCheckedChange = { applyToAll = it },
                        modifier = Modifier.testTag("conflict_apply_to_all_checkbox")
                    )
                    Text(
                        text = "Apply choice to all remaining conflicts in this transfer",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onResolve(ConflictResolution(ConflictAction.KEEP_BOTH, applyToAll)) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("conflict_keep_both_button")
                    ) {
                        Text("Keep Both", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { onResolve(ConflictResolution(ConflictAction.SKIP, applyToAll)) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("conflict_skip_button")
                    ) {
                        Text("Skip", maxLines = 1)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onResolve(ConflictResolution(ConflictAction.REPLACE, applyToAll)) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("conflict_replace_button")
            ) {
                Text("Replace", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = { onResolve(ConflictResolution(ConflictAction.CANCEL_TRANSFER, applyToAll = false)) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("conflict_cancel_transfer_button")
            ) {
                Text("Cancel Transfer", color = MaterialTheme.colorScheme.error)
            }
        }
    )
}

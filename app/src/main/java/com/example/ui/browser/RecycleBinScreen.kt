package com.example.ui.browser

import android.widget.Toast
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.storage.RecycleBinStore
import com.example.data.storage.TrashEntry
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall

@Composable
fun RecycleBinScreen(
    trashStore: RecycleBinStore,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    var confirmEmpty by remember { mutableStateOf(false) }
    val entriesResult = remember(trashStore, tick) { runCatching { trashStore.listEntries() } }
    val entries = entriesResult.getOrDefault(emptyList())
    val loadError = entriesResult.exceptionOrNull()?.message
    val totalBytes = remember(entries) { entries.sumOf { it.sizeBytes } }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("recycle_bin_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "trash_header") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Recycle Bin", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("${entries.size} item(s) • ${FileFormatting.formatFileSize(totalBytes)} recoverable", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (entries.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { confirmEmpty = true },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("trash_empty_btn")
                    ) {
                        Text("Empty Bin")
                    }
                }
            }
        }

        if (loadError != null) {
            item(key = "trash_load_error") {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Recycle Bin index needs attention", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            loadError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(
                            "Your trash data has not been overwritten. Avoid emptying the bin until the index can be recovered.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        if (entries.isEmpty() && loadError == null) {
            item(key = "trash_empty_state") {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Recycle Bin is empty", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "Local files moved to Trash appear here so you can restore them to their original folder before permanent deletion.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        items(entries, key = { it.id }) { entry ->
            TrashRowCard(
                entry = entry,
                onRestore = {
                    trashStore.restore(entry)
                        .onSuccess { restored ->
                            Toast.makeText(context, "Restored to ${restored.name}", Toast.LENGTH_SHORT).show()
                            tick++
                        }
                        .onFailure {
                            Toast.makeText(context, "Restore failed: ${it.message}", Toast.LENGTH_LONG).show()
                        }
                },
                onDeletePermanent = {
                    val deleted = trashStore.deletePermanently(entry)
                    Toast.makeText(
                        context,
                        if (deleted) "Deleted permanently." else "Could not delete the item or update the Recycle Bin index.",
                        Toast.LENGTH_LONG
                    ).show()
                    tick++
                }
            )
        }
    }

    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text("Empty Recycle Bin?") },
            text = { Text("Permanently delete ${entries.size} item(s) (${FileFormatting.formatFileSize(totalBytes)})? This cannot be undone.") },
            confirmButton = {
                Button(onClick = {
                    runCatching { trashStore.emptyTrash() }
                        .onSuccess { count ->
                            Toast.makeText(context, "Deleted $count item(s) permanently.", Toast.LENGTH_SHORT).show()
                            confirmEmpty = false
                            tick++
                        }
                        .onFailure { error ->
                            Toast.makeText(context, "Empty Bin failed: ${error.message}", Toast.LENGTH_LONG).show()
                        }
                }) { Text("Delete Forever") }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmpty = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun TrashRowCard(
    entry: TrashEntry,
    onRestore: () -> Unit,
    onDeletePermanent: () -> Unit
) {
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(entry.originalName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${FileFormatting.formatFileSize(entry.sizeBytes)} • From: ${entry.originalPath}",
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRestore, modifier = Modifier.heightIn(min = 48.dp)) { Text("Restore") }
                TextButton(onClick = onDeletePermanent, modifier = Modifier.heightIn(min = 48.dp)) { Text("Delete Forever") }
            }
        }
    }
}

package com.example.ui.archive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import com.example.data.FileItem
import com.example.data.archive.ArchiveFormat
import com.example.data.archive.ConflictResolution
import com.example.data.archive.MultiFormatArchiveEngine
import com.example.data.archive.ZipCompressionLevel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExtractArchiveDialog(
    archiveItem: FileItem,
    defaultDeleteSource: Boolean,
    defaultVerify: Boolean,
    onDismiss: () -> Unit,
    onConfirmExtract: (
        toSubfolder: Boolean,
        deleteSourceAfterVerify: Boolean,
        verifyFirst: Boolean,
        preserveSameBaseName: Boolean,
        conflict: ConflictResolution
    ) -> Unit
) {
    var toSubfolder by remember { mutableStateOf(true) }
    var deleteSource by remember { mutableStateOf(defaultDeleteSource) }
    var verifyFirst by remember { mutableStateOf(defaultVerify) }
    var sameBaseName by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf(ConflictResolution.RENAME) }
    val unsupportedNote = remember(archiveItem.name) { MultiFormatArchiveEngine.unsupportedFormatNote(archiveItem.name) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Extract Archive") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(archiveItem.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                if (unsupportedNote != null) {
                    Text(unsupportedNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Text("Conflict Handling", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ConflictResolution.entries.forEach { policy ->
                        FilterChip(
                            selected = conflict == policy,
                            onClick = { conflict = policy },
                            label = { Text(policy.label) }
                        )
                    }
                }
                DialogSwitchRow("Extract to subfolder", "Creates \"${archiveItem.name.substringBeforeLast('.')}/\"", toSubfolder) { toSubfolder = it }
                DialogSwitchRow("Keep same base filename", "For single-file archives, match archive stem", sameBaseName) { sameBaseName = it }
                DialogSwitchRow("Verify extracted files first", "Checks file existence & byte count before completing", verifyFirst) { verifyFirst = it }
                DialogSwitchRow(
                    title = "Delete old archive after save",
                    subtitle = "Simultaneously removes \"${archiveItem.name}\" once new file(s) are safely saved & verified",
                    checked = deleteSource,
                    highlight = true,
                    testTag = "extract_delete_source_switch",
                    onCheckedChange = { deleteSource = it }
                )
            }
        },
        confirmButton = {
            Button(
                enabled = unsupportedNote == null,
                onClick = { onConfirmExtract(toSubfolder, deleteSource, verifyFirst, sameBaseName, conflict) },
                modifier = Modifier.testTag("confirm_extract_archive_btn")
            ) {
                Text(if (deleteSource) "Extract & Delete Old" else "Extract Now")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompressArchiveDialog(
    sourceItem: FileItem,
    defaultDeleteSource: Boolean,
    defaultVerify: Boolean,
    onDismiss: () -> Unit,
    onConfirmCompress: (
        archiveName: String,
        format: ArchiveFormat,
        level: ZipCompressionLevel,
        deleteSourceAfterVerify: Boolean,
        verifyFirst: Boolean
    ) -> Unit
) {
    val stem = remember(sourceItem.name) {
        if (sourceItem.isDirectory) sourceItem.name else sourceItem.name.substringBeforeLast('.', sourceItem.name)
    }
    var format by remember { mutableStateOf(ArchiveFormat.ZIP) }
    var baseName by remember { mutableStateOf(stem) }
    var level by remember { mutableStateOf(ZipCompressionLevel.BALANCED) }
    var deleteSource by remember { mutableStateOf(defaultDeleteSource) }
    var verifyFirst by remember { mutableStateOf(defaultVerify) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Archive") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = baseName,
                    onValueChange = { baseName = it },
                    label = { Text("Archive Name (auto .${format.ext})") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("compress_name_input")
                )
                Text("Archive Format", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ArchiveFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = format == fmt,
                            onClick = { format = fmt },
                            label = { Text(fmt.label.substringBefore(" (")) }
                        )
                    }
                }
                if (format == ArchiveFormat.ZIP || format == ArchiveFormat.ZIP64) {
                    Text("Compression Level", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ZipCompressionLevel.entries.forEach { lvl ->
                            FilterChip(
                                selected = level == lvl,
                                onClick = { level = lvl },
                                label = { Text(lvl.label.substringBefore(" (")) }
                            )
                        }
                    }
                }
                DialogSwitchRow("CRC32 / integrity verify first", "Protects against corrupt archives before replacement", verifyFirst) { verifyFirst = it }
                DialogSwitchRow(
                    title = "Delete old file(s) after save",
                    subtitle = "Saves the new archive atomically and deletes the original at the same time once verified",
                    checked = deleteSource,
                    highlight = true,
                    testTag = "compress_delete_source_switch",
                    onCheckedChange = { deleteSource = it }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val clean = baseName.trim().ifBlank { stem }
                        .removeSuffix(".tar.gz").removeSuffix(".tar.bz2").removeSuffix(".tar").removeSuffix(".zip")
                    onConfirmCompress("$clean.${format.ext}", format, level, deleteSource, verifyFirst)
                },
                modifier = Modifier.testTag("confirm_compress_archive_btn")
            ) {
                Text(if (deleteSource) "Compress & Delete Old" else "Create Archive")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun DialogSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    highlight: Boolean = false,
    testTag: String? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Normal,
                color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}

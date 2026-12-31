package com.example.ui.archive

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import com.example.data.FileItem
import com.example.data.archive.ArchiveEngine
import com.example.data.archive.ArchiveEntryInfo
import com.example.data.archive.ArchiveFormat
import com.example.data.archive.ArchiveInspectionResult
import com.example.data.archive.ArchiveIntegrityReport
import com.example.data.archive.CompressionLevel
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.CategoryArchiveTint
import com.example.ui.theme.CategoryFolderTint
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

data class ArchiveBrowserUiState(
    val item: FileItem,
    val isLoading: Boolean = true,
    val inspection: ArchiveInspectionResult? = null,
    val isTestingIntegrity: Boolean = false,
    val integrityReport: ArchiveIntegrityReport? = null,
    val selectedEntryPaths: Set<String> = emptySet(),
    val error: String? = null
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ArchiveBrowserSheet(
    state: ArchiveBrowserUiState,
    canWriteCurrentDir: Boolean,
    onToggleEntrySelection: (String) -> Unit,
    onClearSelection: () -> Unit,
    onSelectAllEntries: () -> Unit,
    onTestIntegrity: () -> Unit,
    onExtractHere: (selectedOnly: Boolean, password: CharArray?) -> Unit,
    onExtractToSubfolder: (selectedOnly: Boolean, password: CharArray?) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val glass = LocalCyberGlass.current
    var pendingPasswordExtract by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) } // (toSubfolder, selectedOnly)
    var passwordInput by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = CyberIcons.ArchiveZip,
                        contentDescription = null,
                        tint = CategoryArchiveTint,
                        modifier = Modifier.size(26.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.item.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val fmtText = state.inspection?.let {
                            val badge = if (it.classification.detectedByMagicBytes) "MAGIC VERIFIED" else "EXT MATCH"
                            "${it.format.displayName} • ${FileFormatting.formatFileSize(state.item.sizeBytes)} • $badge"
                        } ?: FileFormatting.formatFileSize(state.item.sizeBytes)
                        Text(
                            text = fmtText,
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("archive_browser_close_button")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close archive browser")
                }
            }

            if (state.isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Text("Inspecting archive header & entries…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            } else {
                val inspection = state.inspection
                val caps = inspection?.capabilities

                // Disguised-extension mismatch alert
                inspection?.classification?.extensionMismatchWarning?.let { warn ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = glass.statusWarnBg,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Warning, contentDescription = null, tint = glass.statusWarn, modifier = Modifier.size(18.dp))
                            Text(
                                text = warn,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                // Encrypted ZIP status banner
                if (inspection?.hasUnsupportedWinZipAes == true) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = glass.statusWarnBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("archive_aes_unsupported_banner")
                    ) {
                        Text(
                            text = "⚠ WinZip AES encryption detected. The offline pure-Kotlin engine supports standard PKWARE password ZIPs, not WinZip AES.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                } else if (inspection?.requiresPassword == true) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("archive_password_required_banner")
                    ) {
                        Text(
                            text = "🔒 Password-protected PKWARE ZIP detected. You will be prompted for the password in memory when extracting (never saved to disk).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                // Explicit Section 22 Capability Matrix
                if (caps != null) {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                CapabilityBadge("DETECT", caps.canDetect)
                                CapabilityBadge("BROWSE", caps.canBrowse)
                                CapabilityBadge("EXTRACT", caps.canExtract)
                                CapabilityBadge("TEST", caps.canTestIntegrity)
                                CapabilityBadge("CREATE", caps.canCreate)
                            }
                            Text(
                                text = caps.supportNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Integrity Test Report Card
                state.integrityReport?.let { report ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (report.isValid) glass.statusOnline.copy(alpha = 0.14f) else glass.statusWarnBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("archive_integrity_report_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = if (report.isValid) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                                    contentDescription = null,
                                    tint = if (report.isValid) glass.statusOnline else glass.statusWarn,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = if (report.isValid) {
                                        "INTEGRITY OK • ${report.entriesChecked} entries (${FileFormatting.formatFileSize(report.totalUncompressedBytes)})"
                                    } else {
                                        "INTEGRITY FAILED"
                                    },
                                    style = TelemetryMonoSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (report.isValid) glass.statusOnline else glass.statusWarn
                                )
                            }
                            report.errorMessage?.let { err ->
                                Text(text = err, style = MaterialTheme.typography.bodySmall)
                            }
                            if (report.warnings.isNotEmpty()) {
                                Text(
                                    text = "Security warnings (${report.warnings.size}): ${report.warnings.first()}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = glass.statusWarn
                                )
                            }
                        }
                    }
                }

                // Browseable Entry List
                if (caps?.canBrowse == true) {
                    val entries = inspection.entries
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (state.selectedEntryPaths.isNotEmpty()) {
                                "${entries.size} ENTRIES • ${state.selectedEntryPaths.size} SELECTED"
                            } else {
                                "${entries.size} ENTRIES (NO EXTRACTION NEEDED)"
                            },
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (entries.isNotEmpty()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (state.selectedEntryPaths.isNotEmpty()) {
                                    TextButton(onClick = onClearSelection) { Text("Clear") }
                                } else {
                                    TextButton(onClick = onSelectAllEntries) { Text("Select All") }
                                }
                            }
                        }
                    }

                    if (!inspection.errorMessage.isNullOrBlank()) {
                        Text(
                            text = inspection.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else if (entries.isEmpty()) {
                        Text(
                            text = "Archive contains no entries.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 280.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(entries, key = { it.path }) { entry ->
                                val isChecked = entry.path in state.selectedEntryPaths
                                ArchiveEntryRow(
                                    entry = entry,
                                    selected = isChecked,
                                    onToggle = { onToggleEntrySelection(entry.path) }
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = glass.hairlineBorder)

                // Action Bar
                if (caps?.canTestIntegrity == true || caps?.canExtract == true) {
                    val hasSelection = state.selectedEntryPaths.isNotEmpty()
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (caps.canTestIntegrity) {
                                OutlinedButton(
                                    onClick = onTestIntegrity,
                                    enabled = !state.isTestingIntegrity,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("archive_test_integrity_button")
                                ) {
                                    if (state.isTestingIntegrity) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(6.dp))
                                        Text("Testing…")
                                    } else {
                                        Text("Test Integrity")
                                    }
                                }
                            }
                            if (caps.canExtract) {
                                val needsPwd = inspection.requiresPassword
                                val blockedAes = inspection.hasUnsupportedWinZipAes
                                OutlinedButton(
                                    onClick = {
                                        if (needsPwd) {
                                            passwordInput = ""
                                            pendingPasswordExtract = false to hasSelection
                                        } else {
                                            onExtractHere(hasSelection, null)
                                        }
                                    },
                                    enabled = canWriteCurrentDir && !blockedAes,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("archive_extract_here_button")
                                ) {
                                    Text(if (hasSelection) "Here (${state.selectedEntryPaths.size})" else "Extract Here")
                                }
                            }
                        }
                        if (caps.canExtract) {
                            val needsPwd = inspection.requiresPassword
                            val blockedAes = inspection.hasUnsupportedWinZipAes
                            Button(
                                onClick = {
                                    if (needsPwd) {
                                        passwordInput = ""
                                        pendingPasswordExtract = true to hasSelection
                                    } else {
                                        onExtractToSubfolder(hasSelection, null)
                                    }
                                },
                                enabled = canWriteCurrentDir && !blockedAes,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("archive_extract_subfolder_button")
                            ) {
                                Text(
                                    when {
                                        !canWriteCurrentDir -> "Destination Read-Only"
                                        blockedAes -> "WinZip AES Unsupported"
                                        needsPwd -> "Unlock & Extract Encrypted ZIP"
                                        hasSelection -> "Extract ${state.selectedEntryPaths.size} Selected to Folder"
                                        else -> "Extract All to Subfolder"
                                    }
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = "Extraction & browsing are unavailable for this format in the current pure-Kotlin architecture.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    pendingPasswordExtract?.let { (toSubfolder, selectedOnly) ->
        AlertDialog(
            onDismissRequest = {
                passwordInput = ""
                pendingPasswordExtract = null
            },
            title = { Text("Enter ZIP Password") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Password is held strictly in memory for this extraction and never written to disk.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it },
                        singleLine = true,
                        label = { Text("Archive password") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("archive_password_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val pwdChars = passwordInput.toCharArray()
                        passwordInput = ""
                        pendingPasswordExtract = null
                        if (toSubfolder) {
                            onExtractToSubfolder(selectedOnly, pwdChars)
                        } else {
                            onExtractHere(selectedOnly, pwdChars)
                        }
                    },
                    enabled = passwordInput.isNotEmpty(),
                    modifier = Modifier.testTag("archive_password_confirm_button")
                ) {
                    Text("Unlock & Extract")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        passwordInput = ""
                        pendingPasswordExtract = null
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun CapabilityBadge(label: String, supported: Boolean) {
    val glass = LocalCyberGlass.current
    val bg = if (supported) glass.statusOnline.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (supported) glass.statusOnline else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bg
    ) {
        Text(
            text = if (supported) "✓ $label" else "✕ $label",
            style = TelemetryMonoSmall,
            color = fg,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun ArchiveEntryRow(
    entry: ArchiveEntryInfo,
    selected: Boolean,
    onToggle: () -> Unit
) {
    val glass = LocalCyberGlass.current
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() }
            )
            Icon(
                imageVector = if (entry.isDirectory) CyberIcons.Folder else CyberIcons.FileDoc,
                contentDescription = null,
                tint = if (entry.isDirectory) CategoryFolderTint else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.path,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (entry.isDirectory) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = buildString {
                    if (entry.isDirectory) {
                        append("DIR")
                    } else {
                        append(FileFormatting.formatFileSize(entry.uncompressedSizeBytes))
                        if (entry.compressedSizeBytes > 0L && entry.compressedSizeBytes != entry.uncompressedSizeBytes) {
                            append(" → ")
                            append(FileFormatting.formatFileSize(entry.compressedSizeBytes))
                        }
                    }
                    if (entry.isSymlink) append(" • SYMLINK (BLOCKED)")
                    if (entry.isEncrypted) append(" • ENCRYPTED")
                }
                Text(
                    text = meta,
                    style = TelemetryMonoSmall,
                    color = if (entry.isSymlink || entry.isEncrypted) glass.statusWarn
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreateArchiveDialog(
    items: List<FileItem>,
    onConfirm: (archiveName: String, format: ArchiveFormat, compressionLevel: CompressionLevel) -> Unit,
    onDismiss: () -> Unit
) {
    val defaultBase = if (items.size == 1) {
        items.first().name.substringBeforeLast('.', items.first().name)
    } else {
        "otg_archive_${items.size}_items"
    }

    var selectedFormat by remember { mutableStateOf(ArchiveFormat.ZIP) }
    var selectedLevel by remember { mutableStateOf(CompressionLevel.NORMAL) }
    var archiveName by remember { mutableStateOf("$defaultBase${ArchiveFormat.ZIP.primaryExtension}") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Archive (${items.size} item${if (items.size == 1) "" else "s"})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("FORMAT", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ArchiveFormat.creatableFormats.forEach { fmt ->
                        FilterChip(
                            selected = selectedFormat == fmt,
                            onClick = {
                                selectedFormat = fmt
                                val stripped = ArchiveEngine.stripArchiveExtensions(archiveName)
                                archiveName = "$stripped${fmt.primaryExtension}"
                            },
                            label = { Text(fmt.primaryExtension.uppercase().removePrefix(".")) },
                            modifier = Modifier.testTag("create_archive_format_${fmt.name.lowercase()}")
                        )
                    }
                }

                if (selectedFormat == ArchiveFormat.ZIP) {
                    Text("COMPRESSION LEVEL", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CompressionLevel.entries.forEach { lvl ->
                            FilterChip(
                                selected = selectedLevel == lvl,
                                onClick = { selectedLevel = lvl },
                                label = { Text(lvl.shortLabel) },
                                modifier = Modifier.testTag("create_archive_level_${lvl.name.lowercase()}")
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = archiveName,
                    onValueChange = { archiveName = it },
                    label = { Text("Archive filename") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_archive_name_input")
                )

                Text(
                    text = "Streaming 256 KB buffer • Zero NDK • Partial file automatically removed on cancel.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = archiveName.trim()
                    if (trimmed.isNotEmpty()) {
                        onConfirm(trimmed, selectedFormat, selectedLevel)
                        onDismiss()
                    }
                },
                modifier = Modifier.testTag("create_archive_confirm_button")
            ) {
                Text("Create ${selectedFormat.primaryExtension.uppercase().removePrefix(".")}")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

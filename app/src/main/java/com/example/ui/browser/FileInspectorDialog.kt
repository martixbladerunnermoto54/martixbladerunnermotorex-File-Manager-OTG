package com.example.ui.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.example.data.FileFormatting
import com.example.data.FileListSorter
import com.example.data.HashMatchResult
import com.example.ui.InspectorUiState
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

/**
 * Power-User File Inspector Dialog:
 * - Full metadata (name, extension, MIME, permissions, exact bytes, modified timestamp, URI + Copy URI)
 * - On-demand Recursive Folder Size Analyzer (for directories)
 * - On-demand MD5 & SHA-256 Checksum Verification with copy-to-clipboard (for files)
 */
@Composable
fun FileInspectorDialog(
    state: InspectorUiState,
    onCalculateHashes: () -> Unit,
    onCalculateFolderSize: () -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val glass = LocalCyberGlass.current
    var copiedLabel by remember { mutableStateOf<String?>(null) }
    val ext = FileListSorter.extractExtension(state.item.name, state.item.isDirectory)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(CyberIcons.HashShield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("File Inspector", style = MaterialTheme.typography.titleLarge)
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                InspectorDetailRow("NAME", state.item.name)
                InspectorDetailRow(
                    "TYPE / MIME",
                    if (state.item.isDirectory) {
                        "Directory"
                    } else if (ext.isNotEmpty()) {
                        ".${ext.uppercase()} • ${state.item.mimeType}"
                    } else {
                        state.item.mimeType
                    }
                )
                state.classification?.let { cls ->
                    val sourceTag = if (cls.detectedByMagicBytes) "Magic-byte signature" else "Extension / MIME"
                    InspectorDetailRow(
                        "HEADER RECOGNITION",
                        "${cls.formatName} ($sourceTag)"
                    )
                    cls.extensionMismatchWarning?.let { warn ->
                        Text(
                            text = "⚠ $warn",
                            style = MaterialTheme.typography.bodySmall,
                            color = glass.statusWarn
                        )
                    }
                }
                InspectorDetailRow(
                    "ACCESS",
                    buildString {
                        append(if (state.item.canRead) "Read" else "No-Read")
                        append(" / ")
                        append(if (state.item.canWrite) "Write" else "Read-Only")
                    }
                )

                if (state.item.isDirectory) {
                    if (state.folderSizeStats != null) {
                        val s = state.folderSizeStats
                        InspectorDetailRow(
                            "RECURSIVE SIZE",
                            "${FileFormatting.formatFileSize(s.totalBytes)} (${s.totalBytes} bytes) • ${s.fileCount} files, ${s.folderCount} folders"
                        )
                    } else {
                        OutlinedButton(
                            onClick = onCalculateFolderSize,
                            enabled = !state.isCalculatingFolderSize,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("inspector_calc_folder_size_button")
                        ) {
                            if (state.isCalculatingFolderSize) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text("Scanning subfolders…")
                            } else {
                                Text("Calculate True Folder Size")
                            }
                        }
                    }
                } else {
                    InspectorDetailRow(
                        "EXACT SIZE",
                        "${FileFormatting.formatFileSize(state.item.sizeBytes)} (${state.item.sizeBytes} bytes)"
                    )
                }

                InspectorDetailRow("MODIFIED", FileFormatting.formatDate(state.item.lastModifiedMs))

                // URI + 1-tap Copy URI button
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (state.item.uriString.startsWith("file://")) "FILE URI" else "SAF CONTENT URI",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (copiedLabel == "URI") "COPIED" else "COPY URI",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clickable {
                                    clipboard.setText(AnnotatedString(state.item.uriString))
                                    copiedLabel = "URI"
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                .testTag("inspector_copy_uri_button")
                        )
                    }
                    Text(
                        text = state.item.uriString,
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                if (!state.item.isDirectory) {
                    HorizontalDivider(color = glass.hairlineBorder)
                    if (state.hashes != null) {
                        var expectedHashInput by remember(state.item.uriString) { mutableStateOf("") }
                        val matchResult = state.hashes.verifyExpectedHash(expectedHashInput)

                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                HashCopyBlock(
                                    label = "MD5",
                                    hashValue = state.hashes.md5,
                                    isCopied = copiedLabel == "MD5",
                                    testTag = "inspector_copy_md5_button",
                                    onCopy = {
                                        clipboard.setText(AnnotatedString(state.hashes.md5))
                                        copiedLabel = "MD5"
                                    }
                                )
                                if (state.hashes.sha1.isNotEmpty()) {
                                    HashCopyBlock(
                                        label = "SHA-1",
                                        hashValue = state.hashes.sha1,
                                        isCopied = copiedLabel == "SHA1",
                                        testTag = "inspector_copy_sha1_button",
                                        onCopy = {
                                            clipboard.setText(AnnotatedString(state.hashes.sha1))
                                            copiedLabel = "SHA1"
                                        }
                                    )
                                }
                                HashCopyBlock(
                                    label = "SHA-256",
                                    hashValue = state.hashes.sha256,
                                    isCopied = copiedLabel == "SHA256",
                                    testTag = "inspector_copy_sha256_button",
                                    onCopy = {
                                        clipboard.setText(AnnotatedString(state.hashes.sha256))
                                        copiedLabel = "SHA256"
                                    }
                                )

                                HorizontalDivider(color = glass.hairlineBorder)
                                OutlinedTextField(
                                    value = expectedHashInput,
                                    onValueChange = { expectedHashInput = it },
                                    label = { Text("Verify expected hash (MD5 / SHA-1 / SHA-256)") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("inspector_verify_hash_input")
                                )
                                if (matchResult != HashMatchResult.EMPTY) {
                                    val isMatch = matchResult != HashMatchResult.MISMATCH
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isMatch) glass.statusOnline.copy(alpha = 0.16f) else glass.statusWarnBg,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = if (isMatch) "✓ ${matchResult.label}" else "✕ ${matchResult.label}",
                                            style = TelemetryMonoSmall,
                                            color = if (isMatch) glass.statusOnline else glass.statusWarn,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Button(
                            onClick = onCalculateHashes,
                            enabled = !state.isCalculatingHashes,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("inspector_calc_hashes_button")
                        ) {
                            if (state.isCalculatingHashes) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Computing MD5, SHA-1 & SHA-256…")
                            } else {
                                Icon(CyberIcons.HashShield, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Compute MD5, SHA-1 & SHA-256")
                            }
                        }
                    }
                }

                if (!state.error.isNullOrBlank()) {
                    Text(
                        text = state.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun HashCopyBlock(
    label: String,
    hashValue: String,
    isCopied: Boolean,
    testTag: String,
    onCopy: () -> Unit
) {
    val glass = LocalCyberGlass.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.secondary)
            Text(
                text = if (isCopied) "COPIED" else "COPY",
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable(onClick = onCopy)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .testTag(testTag)
            )
        }
        Text(hashValue, style = TelemetryMonoSmall, color = glass.statusOnline)
    }
}

@Composable
private fun InspectorDetailRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

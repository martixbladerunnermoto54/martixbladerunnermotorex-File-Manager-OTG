package com.example.ui.browser

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.FileListSorter
import com.example.data.HashMatchResult
import com.example.data.analysis.ChecksumSidecarFormat
import com.example.ui.InspectorUiState
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

/**
 * Power-User Offline File Inspector Dialog:
 * - Full metadata + magic-byte signature verification
 * - Video & Audio Codec Analyzer (MediaExtractor + MediaMetadataRetriever)
 * - EXIF Metadata Viewer & One-Tap Atomic EXIF/GPS Privacy Stripper
 * - Offline PDF Page Preview (PdfRenderer)
 * - Offline APK Package, Permissions & SHA-256 Signing Certificate Inspector
 * - On-demand Recursive Folder Size Analyzer
 * - On-demand MD5 / SHA-1 / SHA-256 Checksum Verification + `.sha256` / `.md5` Sidecar Generator
 */
@Composable
fun FileInspectorDialog(
    state: InspectorUiState,
    canWriteCurrentDir: Boolean = true,
    onCalculateHashes: () -> Unit,
    onCalculateFolderSize: () -> Unit,
    onLoadPdfPage: (Int) -> Unit = {},
    onStripExifMetadata: () -> Unit = {},
    onExportChecksumSidecar: (ChecksumSidecarFormat) -> Unit = {},
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val glass = LocalCyberGlass.current
    var copiedLabel by remember { mutableStateOf<String?>(null) }
    var showAllApkPermissions by remember(state.item.uriString) { mutableStateOf(false) }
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
                            text = when {
                                state.item.uriString.startsWith("file://") -> "FILE URI"
                                state.item.uriString.startsWith("usb://") -> "DIRECT USB OTG URI"
                                else -> "SAF CONTENT URI"
                            },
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

                // --- Upgrade A: Offline Video & Audio Codec Inspector ---
                if (state.isLoadingMedia) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("Analyzing video/audio codecs…", style = TelemetryMonoSmall)
                    }
                } else state.mediaReport?.let { media ->
                    HorizontalDivider(color = glass.hairlineBorder)
                    GlassCard(modifier = Modifier.fillMaxWidth().testTag("inspector_media_codec_card")) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("MEDIA CODEC ANALYZER", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            media.formattedSummaryLines().forEach { (k, v) ->
                                InspectorDetailRow(k, v)
                            }
                        }
                    }
                }

                // --- Upgrade B: Offline EXIF Metadata & One-Tap GPS/EXIF Stripper ---
                if (state.isLoadingExif) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("Reading EXIF & GPS tags…", style = TelemetryMonoSmall)
                    }
                } else state.exifReport?.let { exif ->
                    HorizontalDivider(color = glass.hairlineBorder)
                    GlassCard(modifier = Modifier.fillMaxWidth().testTag("inspector_exif_card")) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("EXIF & PRIVACY METADATA", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            exif.detailRows().forEach { (k, v) ->
                                InspectorDetailRow(k, v)
                            }
                            if (canWriteCurrentDir) {
                                OutlinedButton(
                                    onClick = onStripExifMetadata,
                                    enabled = !state.isStrippingExif,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("inspector_strip_exif_button")
                                ) {
                                    if (state.isStrippingExif) {
                                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Creating clean copy…")
                                    } else {
                                        Text(
                                            if (exif.hasGpsLocation) "Strip EXIF & GPS → Clean Copy"
                                            else "Create EXIF-Free Clean Copy"
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // --- Upgrade C1: Offline PDF Preview Renderer ---
                if (state.isLoadingPdf && state.pdfReport == null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("Rendering offline PDF preview…", style = TelemetryMonoSmall)
                    }
                } else state.pdfReport?.let { pdf ->
                    HorizontalDivider(color = glass.hairlineBorder)
                    GlassCard(modifier = Modifier.fillMaxWidth().testTag("inspector_pdf_card")) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "PDF PREVIEW • PAGE ${pdf.renderedPageIndex + 1} / ${pdf.pageCount}",
                                style = TelemetryMonoSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            pdf.previewBitmap?.let { bmp ->
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "PDF page ${pdf.renderedPageIndex + 1}",
                                    contentScale = ContentScale.FillWidth,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 260.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                )
                            }
                            if (pdf.pageCount > 1) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    TextButton(
                                        onClick = { onLoadPdfPage(pdf.renderedPageIndex - 1) },
                                        enabled = !state.isLoadingPdf && pdf.renderedPageIndex > 0,
                                        modifier = Modifier.testTag("inspector_pdf_prev_page")
                                    ) {
                                        Text("← Prev")
                                    }
                                    TextButton(
                                        onClick = { onLoadPdfPage(pdf.renderedPageIndex + 1) },
                                        enabled = !state.isLoadingPdf && pdf.renderedPageIndex < pdf.pageCount - 1,
                                        modifier = Modifier.testTag("inspector_pdf_next_page")
                                    ) {
                                        Text("Next →")
                                    }
                                }
                            }
                        }
                    }
                }

                // --- Upgrade C2: Offline APK Package & Signing Certificate Inspector ---
                if (state.isLoadingApk) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("Inspecting APK manifest & signing cert…", style = TelemetryMonoSmall)
                    }
                } else state.apkReport?.let { apk ->
                    HorizontalDivider(color = glass.hairlineBorder)
                    GlassCard(modifier = Modifier.fillMaxWidth().testTag("inspector_apk_card")) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("APK PACKAGE INSPECTOR", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            InspectorDetailRow("APP LABEL", apk.appLabel)
                            InspectorDetailRow("PACKAGE ID", apk.packageName)
                            InspectorDetailRow("VERSION", "${apk.versionName} (code ${apk.versionCode})")
                            val sdkLine = buildString {
                                apk.minSdk?.let { append("minSdk $it") }
                                apk.targetSdk?.let {
                                    if (isNotEmpty()) append(" • ")
                                    append("targetSdk $it")
                                }
                            }
                            if (sdkLine.isNotEmpty()) InspectorDetailRow("SDK TARGETS", sdkLine)
                            apk.signingCertSha256?.let { cert ->
                                InspectorDetailRow("SIGNING CERT (SHA-256)", cert)
                            }
                            InspectorDetailRow(
                                "PERMISSIONS (${apk.requestedPermissions.size})",
                                if (apk.requestedPermissions.isEmpty()) "None declared"
                                else {
                                    val shown = if (showAllApkPermissions) apk.requestedPermissions else apk.requestedPermissions.take(5)
                                    shown.joinToString("\n") { it.removePrefix("android.permission.") }
                                }
                            )
                            if (apk.requestedPermissions.size > 5) {
                                TextButton(onClick = { showAllApkPermissions = !showAllApkPermissions }) {
                                    Text(if (showAllApkPermissions) "Show fewer permissions" else "Show all ${apk.requestedPermissions.size} permissions")
                                }
                            }
                        }
                    }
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
                                if (state.hashes.crc32.isNotEmpty()) {
                                    HashCopyBlock(
                                        label = "CRC32",
                                        hashValue = state.hashes.crc32,
                                        isCopied = copiedLabel == "CRC32",
                                        testTag = "inspector_copy_crc32_button",
                                        onCopy = {
                                            clipboard.setText(AnnotatedString(state.hashes.crc32))
                                            copiedLabel = "CRC32"
                                        }
                                    )
                                }

                                // Upgrade D: .sha256 / .md5 Sidecar Export
                                if (canWriteCurrentDir) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = { onExportChecksumSidecar(ChecksumSidecarFormat.SHA256) },
                                            enabled = !state.isWritingSidecar,
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("inspector_export_sha256_sidecar_button")
                                        ) {
                                            Text("Save .sha256")
                                        }
                                        OutlinedButton(
                                            onClick = { onExportChecksumSidecar(ChecksumSidecarFormat.MD5) },
                                            enabled = !state.isWritingSidecar,
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("inspector_export_md5_sidecar_button")
                                        ) {
                                            Text("Save .md5")
                                        }
                                    }
                                }

                                HorizontalDivider(color = glass.hairlineBorder)
                                OutlinedTextField(
                                    value = expectedHashInput,
                                    onValueChange = { expectedHashInput = it },
                                    label = { Text("Verify expected hash (MD5 / SHA-1 / SHA-256 / CRC32)") },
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
                                Text("Computing MD5, SHA-1, SHA-256 & CRC32…")
                            } else {
                                Icon(CyberIcons.HashShield, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Compute MD5, SHA-1, SHA-256 & CRC32")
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

package com.example.ui.components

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.graphics.vector.ImageVector
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.SavedFolderRoot
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.WorkspaceTab
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoMedium
import com.example.ui.theme.TelemetryMonoSmall
import java.util.Locale

@Composable
fun MultiSelectBottomActionBar(
    activeTab: WorkspaceTab,
    selectedItems: List<FileItem>,
    canWriteCurrentDir: Boolean = true,
    hasClipboard: Boolean = false,
    onSendToOtherTab: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onPasteHere: () -> Unit = {},
    onNewFolder: () -> Unit = {},
    onCompressZip: () -> Unit,
    onExtractZip: () -> Unit,
    onConvertApkXapk: () -> Unit = {},
    onRenameOrBatch: () -> Unit,
    onInspect: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current
    val count = selectedItems.size
    val singleZip = selectedItems.singleOrNull()?.isZipArchive == true
    val singleXapk = selectedItems.singleOrNull()?.let {
        !it.isDirectory && com.example.data.apk.ApkXapkConverterEngine.isXapkBundleFile(it.name)
    } == true
    val canPackageApksToXapk = !singleXapk && selectedItems.isNotEmpty() &&
        selectedItems.all { !it.isDirectory && com.example.data.apk.ApkXapkConverterEngine.isApkOrObbName(it.name) } &&
        selectedItems.any { com.example.data.apk.ApkXapkConverterEngine.isApkFile(it.name) }
    val sendLabel = if (activeTab == WorkspaceTab.OTG_DRIVE) "→ Local" else "→ OTG"

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("multi_select_bottom_bar"),
        color = glass.glassSurfaceElevated,
        tonalElevation = 6.dp,
        shadowElevation = 12.dp,
        border = BorderStroke(1.dp, glass.glassBorderBrush)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BottomActionItem(
                label = "Copy",
                icon = CyberIcons.Copy,
                enabled = count > 0,
                onClick = onCopy,
                testTag = "bottom_action_copy"
            )
            BottomActionItem(
                label = "Move",
                icon = CyberIcons.MoveFile,
                enabled = count > 0 && canWriteCurrentDir,
                onClick = onMove,
                testTag = "bottom_action_move"
            )
            if (hasClipboard) {
                BottomActionItem(
                    label = "Paste",
                    icon = CyberIcons.Copy,
                    enabled = canWriteCurrentDir,
                    onClick = onPasteHere,
                    testTag = "bottom_action_paste"
                )
            }
            BottomActionItem(
                label = "New Folder",
                icon = CyberIcons.Folder,
                enabled = canWriteCurrentDir,
                onClick = onNewFolder,
                testTag = "bottom_action_new_folder"
            )
            BottomActionItem(
                label = "Delete",
                icon = Icons.Rounded.Delete,
                enabled = count > 0 && canWriteCurrentDir,
                isDestructive = true,
                onClick = onDelete,
                testTag = "bottom_action_delete"
            )
            BottomActionItem(
                label = sendLabel,
                icon = CyberIcons.SwapTab,
                enabled = count > 0,
                onClick = onSendToOtherTab,
                testTag = "bottom_action_send_other_tab"
            )
            BottomActionItem(
                label = "ZIP",
                icon = CyberIcons.ArchiveZip,
                enabled = count > 0 && canWriteCurrentDir,
                onClick = onCompressZip,
                testTag = "bottom_action_zip"
            )
            if (singleZip) {
                BottomActionItem(
                    label = "Extract",
                    icon = CyberIcons.ArchiveZip,
                    enabled = canWriteCurrentDir,
                    onClick = onExtractZip,
                    testTag = "bottom_action_extract"
                )
            }
            if (singleXapk || canPackageApksToXapk) {
                BottomActionItem(
                    label = if (singleXapk) "→ APK" else "→ XAPK",
                    icon = CyberIcons.ArchiveZip,
                    enabled = canWriteCurrentDir,
                    onClick = onConvertApkXapk,
                    testTag = "bottom_action_convert_apk_xapk"
                )
            }
            BottomActionItem(
                label = if (count > 1) "Batch" else "Rename",
                icon = Icons.Rounded.Edit,
                enabled = count > 0 && canWriteCurrentDir,
                onClick = onRenameOrBatch,
                testTag = "bottom_action_rename"
            )
            BottomActionItem(
                label = "Inspect",
                icon = Icons.Rounded.Info,
                enabled = count == 1,
                onClick = onInspect,
                testTag = "bottom_action_inspect"
            )
        }
    }
}

/**
 * Clean, uncluttered Simple Mode action bar shown at the bottom of the folder browser so users
 * have immediate one-tap access to Multi-Select Checkboxes and New Folder without hunting in menus.
 */
@Composable
fun SimpleModeBrowserToolbar(
    itemCount: Int,
    canWriteCurrentDir: Boolean,
    onSelectItems: () -> Unit,
    onNewFolder: () -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("simple_mode_browser_toolbar"),
        color = glass.glassSurfaceElevated,
        tonalElevation = 4.dp,
        border = BorderStroke(1.dp, glass.hairlineBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onSelectItems,
                enabled = itemCount > 0,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("simple_toolbar_select_button")
            ) {
                Icon(CyberIcons.SelectAllBox, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Select", style = MaterialTheme.typography.labelLarge)
            }
            Button(
                onClick = onNewFolder,
                enabled = canWriteCurrentDir,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("simple_toolbar_new_folder_button")
            ) {
                Icon(CyberIcons.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("New Folder", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
fun ClipboardPasteBar(
    itemCount: Int,
    mode: TransferMode,
    sourceLabel: String,
    pasteButtonLabel: String,
    canPasteHere: Boolean,
    onPasteHere: () -> Unit,
    onPickDestination: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current
    val verb = if (mode == TransferMode.MOVE) "Cut" else "Copied"

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("clipboard_paste_bar"),
        color = glass.glassSurfaceElevated,
        tonalElevation = 6.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (mode == TransferMode.MOVE) CyberIcons.MoveFile else CyberIcons.Copy,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$verb $itemCount item(s)",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "From $sourceLabel",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onPickDestination,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("clipboard_pick_dest_button")
            ) {
                Text("To…", style = TelemetryMonoSmall)
            }
            Button(
                onClick = onPasteHere,
                enabled = canPasteHere,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("clipboard_paste_here_button")
            ) {
                Text(pasteButtonLabel, style = TelemetryMonoSmall)
            }
            IconButton(
                onClick = onClear,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("clipboard_clear_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Clear clipboard",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun BottomActionItem(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    isDestructive: Boolean = false,
    onClick: () -> Unit,
    testTag: String
) {
    val tint = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
        isDestructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(21.dp))
        Text(
            text = label,
            style = TelemetryMonoSmall,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
            maxLines = 1
        )
    }
}

@Composable
fun TransferProgressDialog(
    state: TransferProgressState,
    isPaused: Boolean = false,
    onTogglePause: (() -> Unit)? = null,
    onMinimizeToQueue: (() -> Unit)? = null,
    onCancel: () -> Unit
) {
    val percent = (state.progressFraction * 100f).toInt().coerceIn(0, 100)
    AlertDialog(
        onDismissRequest = { onMinimizeToQueue?.invoke() },
        title = {
            Text(
                text = if (isPaused) "${state.mode.label} • PAUSED ($percent%)" else "${state.mode.label} • $percent%",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = state.currentFileName.ifBlank { "Initializing stream…" },
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                LinearProgressIndicator(
                    progress = { state.progressFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "ITEM ${state.completedFiles.coerceAtMost(state.totalFiles)} / ${state.totalFiles}",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (isPaused) "PAUSED" else String.format(Locale.US, "%.1f MB/s", state.speedMBps),
                        style = TelemetryMonoMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (state.totalBytes > 0L) {
                    Text(
                        text = "${FileFormatting.formatFileSize(state.bytesTransferred)} / ${FileFormatting.formatFileSize(state.totalBytes)} (64 KB buffered)",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                val elapsedText = FileFormatting.formatDuration(state.elapsedMs)
                val etaText = state.estimatedRemainingMs?.let { FileFormatting.formatDuration(it) } ?: "--:--"
                Text(
                    text = "ELAPSED $elapsedText • ETA $etaText",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onTogglePause != null) {
                    OutlinedButton(
                        onClick = onTogglePause,
                        modifier = Modifier.testTag("pause_resume_transfer_dialog_button")
                    ) {
                        Text(if (isPaused) "Resume" else "Pause")
                    }
                }
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("cancel_transfer_dialog_button")
                ) {
                    Text("Cancel")
                }
            }
        },
        dismissButton = if (onMinimizeToQueue != null) {
            {
                TextButton(
                    onClick = onMinimizeToQueue,
                    modifier = Modifier.testTag("minimize_transfer_to_queue_button")
                ) {
                    Text("Queue")
                }
            }
        } else null
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DestinationFolderSheet(
    mode: TransferMode,
    itemCount: Int,
    savedRoots: List<SavedFolderRoot>,
    onSelectSavedRoot: (SavedFolderRoot) -> Unit,
    onPickOtherFolder: () -> Unit,
    onDismiss: () -> Unit
) {
    val actionTitle = when (mode) {
        TransferMode.COPY -> "Copy $itemCount item(s) to…"
        TransferMode.MOVE -> "Move $itemCount item(s) to…"
        TransferMode.ZIP_EXTRACT -> "Extract ZIP archive to…"
        TransferMode.ZIP_COMPRESS -> "Save ZIP archive to…"
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(actionTitle, style = MaterialTheme.typography.titleLarge)
            Text(
                text = "Pick a mounted USB OTG or Local folder, or grant a new destination via Android SAF.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            savedRoots.forEach { root ->
                GlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .clickable {
                            onDismiss()
                            onSelectSavedRoot(root)
                        }
                        .testTag("dest_saved_root_${root.displayName}")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = if (root.isRemovableUsb) CyberIcons.Usb else CyberIcons.PhoneStorage,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(root.displayName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = if (root.isRemovableUsb) "USB OTG VOLUME" else "LOCAL SAF FOLDER",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Button(
                onClick = {
                    onDismiss()
                    onPickOtherFolder()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("pick_other_dest_folder_button")
            ) {
                Icon(CyberIcons.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Select Another Folder (SAF)…")
            }
        }
    }
}

@Composable
fun CreateFolderOrTextDialog(
    onCreateFolder: (String) -> Unit,
    onCreateTextFile: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    var createText by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var initialText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (createText) "Create Text File (.txt)" else "Create New Folder",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(false to "Folder", true to ".txt File").forEach { (isTxt, label) ->
                        val active = createText == isTxt
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { createText = isTxt },
                            color = if (active) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(
                                1.dp,
                                if (active) MaterialTheme.colorScheme.primary else LocalCyberGlass.current.hairlineBorder
                            )
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(label, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(if (createText) "Filename (e.g., notes.txt)" else "Folder name") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_item_name_input")
                )

                if (createText) {
                    OutlinedTextField(
                        value = initialText,
                        onValueChange = { initialText = it },
                        minLines = 3,
                        maxLines = 5,
                        label = { Text("Initial text (optional)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty()) {
                        if (createText) onCreateTextFile(trimmed, initialText)
                        else onCreateFolder(trimmed)
                        onDismiss()
                    }
                },
                enabled = name.isNotBlank(),
                modifier = Modifier.testTag("confirm_create_item_button")
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun RenameItemDialog(
    item: FileItem,
    onRename: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var newName by remember(item.uriString) { mutableStateOf(item.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename Item", style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                singleLine = true,
                label = { Text("New name") },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rename_input")
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    if (newName.isNotBlank() && newName.trim() != item.name) {
                        onRename(newName.trim())
                        onDismiss()
                    }
                },
                enabled = newName.isNotBlank() && newName.trim() != item.name,
                modifier = Modifier.testTag("confirm_rename_button")
            ) {
                Text("Rename")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun BatchRenameDialog(
    items: List<FileItem>,
    existingSiblingNames: Set<String> = emptySet(),
    onConfirmRule: (com.example.data.BatchRenameRule) -> Unit,
    onDismiss: () -> Unit
) {
    var prefix by remember { mutableStateOf("") }
    var suffix by remember { mutableStateOf("") }
    var findText by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }
    var useRegex by remember { mutableStateOf(false) }
    var ignoreCase by remember { mutableStateOf(true) }
    var appendCounter by remember { mutableStateOf(false) }
    var templatePattern by remember { mutableStateOf("") }
    var caseMode by remember { mutableStateOf(com.example.data.RenameCaseMode.KEEP) }

    val rule = com.example.data.BatchRenameRule(
        prefix = prefix,
        suffix = suffix,
        findText = findText,
        replaceText = replaceText,
        useRegex = useRegex,
        ignoreCase = ignoreCase,
        appendCounter = appendCounter,
        templatePattern = templatePattern,
        caseMode = caseMode
    )

    val plan = remember(items, rule, existingSiblingNames) {
        com.example.data.BatchRenamePlanner.buildPlan(
            inputs = items.map { com.example.data.BatchRenameEntryInput(it.uriString, it.name, it.isDirectory) },
            rule = rule,
            existingSiblingNames = existingSiblingNames
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Batch Rename (${items.size} items)", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = templatePattern,
                    onValueChange = { templatePattern = it },
                    singleLine = true,
                    label = { Text("Template (optional: {name}_{counter:03}_{date})") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("batch_rename_template_input")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    com.example.data.RenameCaseMode.entries.forEach { mode ->
                        val selected = caseMode == mode
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { caseMode = mode }
                        ) {
                            Text(
                                text = when (mode) {
                                    com.example.data.RenameCaseMode.KEEP -> "Keep"
                                    com.example.data.RenameCaseMode.LOWER -> "lower"
                                    com.example.data.RenameCaseMode.UPPER -> "UPPER"
                                    com.example.data.RenameCaseMode.TITLE -> "Title"
                                },
                                style = TelemetryMonoSmall,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = findText,
                    onValueChange = { findText = it },
                    singleLine = true,
                    label = { Text(if (useRegex) "Find pattern (Regex)" else "Find text") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("batch_rename_find_input")
                )
                OutlinedTextField(
                    value = replaceText,
                    onValueChange = { replaceText = it },
                    singleLine = true,
                    label = { Text("Replace with") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("batch_rename_replace_input")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { useRegex = !useRegex },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = useRegex, onCheckedChange = { useRegex = it })
                        Text("Regex", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { ignoreCase = !ignoreCase },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = ignoreCase, onCheckedChange = { ignoreCase = it })
                        Text("Ignore case", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = prefix,
                        onValueChange = { prefix = it },
                        singleLine = true,
                        label = { Text("Prefix") },
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = suffix,
                        onValueChange = { suffix = it },
                        singleLine = true,
                        label = { Text("Suffix") },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { appendCounter = !appendCounter },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = appendCounter, onCheckedChange = { appendCounter = it })
                    Text("Append counter (_001, _002…)", style = MaterialTheme.typography.bodySmall)
                }

                plan.regexError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                if (plan.collisionNames.isNotEmpty()) {
                    Text(
                        text = "⚠ Name collision detected: ${plan.collisionNames.take(2).joinToString(", ")}. Enable counter or adjust pattern.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "LIVE PREVIEW (${plan.items.count { it.changed }}/${plan.items.size} CHANGED)",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        plan.items.take(4).forEach { preview ->
                            Text(
                                text = "${preview.originalName} → ${preview.targetName}",
                                style = TelemetryMonoSmall,
                                color = if (preview.hasCollision) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (plan.items.size > 4) {
                            Text(
                                text = "… +${plan.items.size - 4} more item(s)",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirmRule(rule)
                    onDismiss()
                },
                enabled = plan.canApply,
                modifier = Modifier.testTag("confirm_batch_rename_button")
            ) {
                Text("Rename All")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun CompressZipDialog(
    items: List<FileItem>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val defaultName = if (items.size == 1) {
        items.first().name.substringBeforeLast('.') + ".zip"
    } else {
        "otg_archive.zip"
    }
    var archiveName by remember { mutableStateOf(defaultName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Compress to ZIP (${items.size} item(s))", style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = archiveName,
                onValueChange = { archiveName = it },
                singleLine = true,
                label = { Text("Archive name") },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("zip_archive_name_input")
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    if (archiveName.isNotBlank()) {
                        onConfirm(archiveName.trim())
                        onDismiss()
                    }
                },
                enabled = archiveName.isNotBlank(),
                modifier = Modifier.testTag("confirm_zip_button")
            ) {
                Text("Compress")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun DeleteConfirmDialog(
    items: List<FileItem>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val label = if (items.size == 1) "\"${items.first().name}\"" else "${items.size} selected items"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete permanently?", style = MaterialTheme.typography.titleLarge) },
        text = {
            Text(
                text = "Permanently delete $label from storage? This operation cannot be undone.",
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.testTag("confirm_delete_button")
            ) {
                Text("Delete")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun StorageAccessExplanationDialog(
    snapshot: com.example.data.storage.StorageAccessSnapshot,
    onOpenSettingsOrRequest: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val glass = LocalCyberGlass.current

    var notifGranted by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }
    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifGranted = granted
    }
    val hasUsbHost = remember(context) {
        runCatching { context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST) }.getOrDefault(false)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Permissions & System Access",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = snapshot.osRestrictionAdvisory,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // 1. Storage / All Files Access
                PermissionStatusRow(
                    title = if (snapshot.isAllFilesAccessSupported) "All Files Access (Android 11+)" else "Storage Access (Android 7–10)",
                    subtitle = if (snapshot.isEnhancedStorageGranted) {
                        "Granted — full direct internal browsing + fast copy/paste active."
                    } else {
                        "SAF works zero-permission; grant All Files Access for full internal browsing."
                    },
                    isGranted = snapshot.isEnhancedStorageGranted,
                    actionLabel = if (snapshot.isEnhancedStorageGranted) "Manage" else "Grant",
                    onAction = {
                        onDismiss()
                        onOpenSettingsOrRequest()
                    }
                )

                // 2. Notifications (Foreground Transfers & Media Controls)
                PermissionStatusRow(
                    title = "Transfer & Media Notifications",
                    subtitle = if (notifGranted) {
                        "Enabled — shows background copy progress & lock-screen audio controls."
                    } else {
                        "Needed on Android 13+ for copy/extract progress & music controls."
                    },
                    isGranted = notifGranted,
                    actionLabel = if (notifGranted) "Active" else "Allow",
                    onAction = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifGranted) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            runCatching {
                                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    }
                                } else {
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        "package:${context.packageName}".toUri()
                                    )
                                }
                                context.startActivity(intent)
                            }
                        }
                    }
                )

                // 3. Hardware & Offline Super-App Capabilities
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "BUILT-IN HARDWARE CAPABILITIES",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "• USB OTG Host: ${if (hasUsbHost) "Supported" else "SAF Drive Picker Ready"}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "• WakeLock & Foreground DataSync: Active (prevents sleep during large copies)",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "• Audio FX, Haptic Feedback & Biometric Vault: Declared & Ready",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "• Network / Internet Permission: Intentionally ZERO (100% Offline)",
                            style = TelemetryMonoSmall,
                            color = glass.statusOnline
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        runCatching {
                            val intent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                "package:${context.packageName}".toUri()
                            )
                            context.startActivity(intent)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .testTag("open_app_system_settings_btn")
                ) {
                    Text("Open Android App Info & Permissions")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onDismiss()
                    onOpenSettingsOrRequest()
                },
                modifier = Modifier.testTag("confirm_storage_access_action_button")
            ) {
                Text(if (snapshot.isAllFilesAccessSupported) "Grant Storage" else "Grant Permission")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun PermissionStatusRow(
    title: String,
    subtitle: String,
    isGranted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    val glass = LocalCyberGlass.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            if (isGranted) glass.statusOnline.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedMountsSheet(
    otgRoots: List<SavedFolderRoot>,
    localRoots: List<SavedFolderRoot>,
    onJumpToRoot: (SavedFolderRoot, WorkspaceTab) -> Unit,
    onUnmountRoot: (SavedFolderRoot, WorkspaceTab) -> Unit,
    onMountNewFolder: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Saved SAF Mounts", style = MaterialTheme.typography.titleLarge)
            Text(
                text = "Persisted URI permissions survive app restarts without storing data in the cloud.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (otgRoots.isEmpty() && localRoots.isEmpty()) {
                Text(
                    text = "No mounted folders yet. Tap below to mount a USB OTG drive or Local folder.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                if (otgRoots.isNotEmpty()) {
                    Text("OTG USB DRIVES", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    otgRoots.forEach { root ->
                        SavedMountRow(
                            root = root,
                            tab = WorkspaceTab.OTG_DRIVE,
                            onOpen = {
                                onDismiss()
                                onJumpToRoot(root, WorkspaceTab.OTG_DRIVE)
                            },
                            onRemove = { onUnmountRoot(root, WorkspaceTab.OTG_DRIVE) }
                        )
                    }
                }
                if (localRoots.isNotEmpty()) {
                    Text("LOCAL STORAGE", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.secondary)
                    localRoots.forEach { root ->
                        SavedMountRow(
                            root = root,
                            tab = WorkspaceTab.LOCAL_STORAGE,
                            onOpen = {
                                onDismiss()
                                onJumpToRoot(root, WorkspaceTab.LOCAL_STORAGE)
                            },
                            onRemove = { onUnmountRoot(root, WorkspaceTab.LOCAL_STORAGE) }
                        )
                    }
                }
            }

            Button(
                onClick = {
                    onDismiss()
                    onMountNewFolder()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("saved_mounts_add_button")
            ) {
                Text("Mount New Folder (SAF)")
            }
        }
    }
}

@Composable
private fun SavedMountRow(
    root: SavedFolderRoot,
    tab: WorkspaceTab,
    onOpen: () -> Unit,
    onRemove: () -> Unit
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (tab == WorkspaceTab.OTG_DRIVE) CyberIcons.Usb else CyberIcons.PhoneStorage,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(root.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = root.uriString,
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(onClick = onRemove) {
                Text("Unmount", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/**
 * D-pad & touch accessible recovery dialog displayed when [com.example.data.storage.WriteRouteResolver]
 * cannot write directly to a read-only OS mount or locked volume.
 */
@Composable
fun WriteRouteRecoveryDialog(
    resolution: com.example.data.storage.WriteRouteResolution,
    onRequestSafFolder: (volumeHint: String?) -> Unit,
    onSwitchToUsbOtgMode: () -> Unit,
    onUnlockNtfsOverride: (deviceId: Int, partitionIndex: Int) -> Unit,
    onDismiss: () -> Unit
) {
    val title = when (resolution) {
        is com.example.data.storage.WriteRouteResolution.NeedsUserAction -> resolution.title
        is com.example.data.storage.WriteRouteResolution.BlockedReadOnly -> resolution.title
        is com.example.data.storage.WriteRouteResolution.Resolved -> "Write Access Ready"
    }
    val message = when (resolution) {
        is com.example.data.storage.WriteRouteResolution.NeedsUserAction -> resolution.message
        is com.example.data.storage.WriteRouteResolution.BlockedReadOnly -> resolution.reason
        is com.example.data.storage.WriteRouteResolution.Resolved -> resolution.displaySummary
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                when (resolution) {
                    is com.example.data.storage.WriteRouteResolution.NeedsUserAction -> {
                        if (resolution.primaryAction == com.example.data.storage.WriteRecoveryAction.REQUEST_SAF_FOLDER) {
                            Button(
                                onClick = {
                                    onDismiss()
                                    onRequestSafFolder(resolution.volumeHint)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .tvFocusOutline(RoundedCornerShape(24.dp))
                                    .testTag("write_route_grant_saf_button")
                            ) {
                                Text("Grant Folder Access (SAF)", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            }
                        }
                        if (resolution.secondaryAction == com.example.data.storage.WriteRecoveryAction.USE_USB_OTG_BRIDGE) {
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onSwitchToUsbOtgMode()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .tvFocusOutline(RoundedCornerShape(24.dp))
                                    .testTag("write_route_switch_usb_button")
                            ) {
                                Text("Switch to USB OTG Mode")
                            }
                        }
                    }

                    is com.example.data.storage.WriteRouteResolution.BlockedReadOnly -> {
                        val devId = resolution.usbDeviceId
                        val partIdx = resolution.usbPartitionIndex
                        if (resolution.canUnlockOverride && devId != null && partIdx != null) {
                            Button(
                                onClick = {
                                    onDismiss()
                                    onUnlockNtfsOverride(devId, partIdx)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .tvFocusOutline(RoundedCornerShape(24.dp))
                                    .testTag("write_route_unlock_ntfs_button")
                            ) {
                                Text("Unlock NTFS R/W Override", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            }
                        }
                    }

                    is com.example.data.storage.WriteRouteResolution.Resolved -> Unit
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .height(48.dp)
                    .tvFocusOutline(RoundedCornerShape(24.dp))
                    .testTag("write_route_continue_readonly_button")
            ) {
                Text("Continue Read-Only")
            }
        }
    )
}



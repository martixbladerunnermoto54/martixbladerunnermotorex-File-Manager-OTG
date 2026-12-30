package com.example.ui.browser

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.example.data.FileCategory
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.storage.StorageVolumeCard
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.CategoryApkTint
import com.example.ui.theme.CategoryArchiveTint
import com.example.ui.theme.CategoryAudioTint
import com.example.ui.theme.CategoryDocumentTint
import com.example.ui.theme.CategoryFolderTint
import com.example.ui.theme.CategoryImageTint
import com.example.ui.theme.CategoryVideoTint
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall

private enum class BrowserSortField(val label: String) {
    NAME("Name"),
    SIZE("Size"),
    DATE("Date"),
    TYPE("Type")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileBrowserScreen(
    currentUri: Uri,
    currentTitle: String,
    volumes: List<StorageVolumeCard>,
    items: List<FileItem>,
    isLoading: Boolean,
    errorMessage: String?,
    clipboardItem: FileItem?,
    clipboardIsMove: Boolean,
    isBookmarked: Boolean,
    canNavigateUp: Boolean,
    onNavigateUp: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenRecycleBin: () -> Unit,
    onSelectVolume: (StorageVolumeCard) -> Unit,
    onRefresh: () -> Unit,
    onCreateFolder: () -> Unit,
    onPasteHere: () -> Unit,
    onClearClipboard: () -> Unit,
    onItemClick: (FileItem) -> Unit,
    onCopyItem: (FileItem) -> Unit,
    onCutItem: (FileItem) -> Unit,
    onRenameItem: (FileItem) -> Unit,
    onDeleteItem: (FileItem) -> Unit,
    onCompressItem: (FileItem) -> Unit,
    onExtractItem: (FileItem) -> Unit,
    onTestArchiveItem: (FileItem) -> Unit,
    onInspectHashesItem: (FileItem) -> Unit,
    onInspectApkItem: (FileItem) -> Unit,
    onShareItem: (FileItem) -> Unit,
    onBatchTrash: (List<FileItem>) -> Unit = {},
    onComparePair: (FileItem, FileItem) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    var query by remember { mutableStateOf("") }
    var sortField by remember { mutableStateOf(BrowserSortField.NAME) }
    var sortAsc by remember { mutableStateOf(true) }
    var selectedUris by remember { mutableStateOf(setOf<String>()) }

    androidx.compose.runtime.LaunchedEffect(currentUri) {
        selectedUris = emptySet()
    }

    val shown = remember(items, query, sortField, sortAsc) {
        val q = query.trim()
        val filtered = if (q.isEmpty()) items else items.filter { it.name.contains(q, ignoreCase = true) }
        val sorted = when (sortField) {
            BrowserSortField.NAME -> filtered.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            BrowserSortField.SIZE -> filtered.sortedWith(compareBy({ !it.isDirectory }, { it.sizeBytes }))
            BrowserSortField.DATE -> filtered.sortedWith(compareBy({ !it.isDirectory }, { it.lastModifiedMs }))
            BrowserSortField.TYPE -> filtered.sortedWith(compareBy({ !it.isDirectory }, { it.name.substringAfterLast('.', "").lowercase() }))
        }
        if (sortAsc) sorted else sorted.sortedBy { !it.isDirectory }.let { list ->
            val dirs = list.filter { it.isDirectory }.reversed()
            val files = list.filterNot { it.isDirectory }.reversed()
            dirs + files
        }
    }

    val breadcrumbs = remember(currentUri) {
        (currentUri.path ?: currentUri.toString()).split('/').filter { it.isNotBlank() }.takeLast(4)
    }
    val selectedItems = remember(shown, selectedUris) { shown.filter { it.uriString in selectedUris } }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("file_browser_screen"),
        contentPadding = PaddingValues(top = 4.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "br_header") {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (canNavigateUp) {
                    IconButton(onClick = onNavigateUp, modifier = Modifier.testTag("browser_up_btn")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Go up")
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(currentTitle, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        breadcrumbs.joinToString(" › ").ifBlank { "/" },
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onToggleBookmark, modifier = Modifier.testTag("browser_bookmark_btn")) {
                    Icon(
                        Icons.Rounded.Star,
                        contentDescription = if (isBookmarked) "Remove bookmark" else "Bookmark folder",
                        tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onOpenRecycleBin, modifier = Modifier.testTag("browser_trash_btn")) {
                    Icon(Icons.Rounded.Delete, contentDescription = "Open Recycle Bin")
                }
                IconButton(onClick = onCreateFolder, modifier = Modifier.testTag("browser_new_folder_btn")) {
                    Icon(Icons.Rounded.Add, contentDescription = "New Folder")
                }
                IconButton(onClick = onRefresh, modifier = Modifier.testTag("browser_refresh_btn")) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                }
            }
        }

        if (volumes.isNotEmpty()) {
            item(key = "br_volumes") {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    volumes.forEach { vol ->
                        FilledTonalButton(onClick = { onSelectVolume(vol) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(vol.label.take(18), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        if (selectedItems.isNotEmpty()) {
            item(key = "br_batch") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("${selectedItems.size} selected", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        FilledTonalButton(onClick = { selectedUris = shown.map { it.uriString }.toSet() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("All")
                        }
                        if (selectedItems.size == 2 && selectedItems.none { it.isDirectory }) {
                            Button(onClick = {
                                onComparePair(selectedItems[0], selectedItems[1])
                                selectedUris = emptySet()
                            }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Compare") }
                        }
                        Button(onClick = {
                            onBatchTrash(selectedItems)
                            selectedUris = emptySet()
                        }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Trash") }
                        IconButton(onClick = { selectedUris = emptySet() }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear selection")
                        }
                    }
                }
            }
        }

        if (clipboardItem != null) {
            item(key = "br_clipboard") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${if (clipboardIsMove) "Move" else "Copy"}: ${clipboardItem.name}",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Button(onClick = onPasteHere, modifier = Modifier.heightIn(min = 48.dp).testTag("browser_paste_btn")) {
                            Text("Paste")
                        }
                        IconButton(onClick = onClearClipboard) {
                            Icon(Icons.Rounded.Close, contentDescription = "Cancel clipboard")
                        }
                    }
                }
            }
        }

        item(key = "br_search") {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Filter this folder… (long-press to multi-select)") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        item(key = "br_sort") {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BrowserSortField.entries.forEach { field ->
                    FilterChip(
                        selected = sortField == field,
                        onClick = {
                            if (sortField == field) sortAsc = !sortAsc else sortField = field
                        },
                        label = {
                            Text(if (sortField == field) "${field.label} ${if (sortAsc) "↑" else "↓"}" else field.label)
                        }
                    )
                }
            }
        }

        when {
            isLoading -> item(key = "br_loading") {
                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            errorMessage != null -> item(key = "br_err") {
                GlassCard(modifier = Modifier.fillMaxWidth(), highlighted = true) {
                    Text(errorMessage, modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                }
            }
            shown.isEmpty() -> item(key = "br_empty") {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Text("This folder is empty.", modifier = Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            else -> items(shown, key = { it.uriString }) { item ->
                val isSelected = item.uriString in selectedUris
                val (icon, tint) = when {
                    item.isDirectory -> CyberIcons.Folder to CategoryFolderTint
                    item.category == FileCategory.IMAGES -> CyberIcons.ImageFile to CategoryImageTint
                    item.category == FileCategory.VIDEOS -> CyberIcons.VideoFile to CategoryVideoTint
                    item.category == FileCategory.AUDIO -> CyberIcons.AudioFile to CategoryAudioTint
                    item.category == FileCategory.ARCHIVES -> CyberIcons.ArchiveZip to CategoryArchiveTint
                    item.category == FileCategory.APKS -> CyberIcons.ApkPackage to CategoryApkTint
                    else -> CyberIcons.FileDoc to CategoryDocumentTint
                }

                GlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .combinedClickable(
                            onClick = {
                                if (selectedUris.isNotEmpty()) {
                                    selectedUris = if (isSelected) selectedUris - item.uriString else selectedUris + item.uriString
                                } else {
                                    onItemClick(item)
                                }
                            },
                            onLongClick = {
                                selectedUris = if (isSelected) selectedUris - item.uriString else selectedUris + item.uriString
                            }
                        ),
                    shape = RoundedCornerShape(14.dp),
                    highlighted = isSelected
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(
                                if (isSelected) MaterialTheme.colorScheme.primary else tint.copy(alpha = 0.14f)
                            ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (isSelected) Icons.Rounded.Check else icon,
                                contentDescription = null,
                                tint = if (isSelected) MaterialTheme.colorScheme.onPrimary else tint,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (item.isDirectory) "Folder • ${FileFormatting.formatDate(item.lastModifiedMs)}"
                                else "${FileFormatting.formatFileSize(item.sizeBytes)} • ${FileFormatting.formatDate(item.lastModifiedMs)}",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        var menuOpen by remember(item.uriString) { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { menuOpen = true }, modifier = Modifier.testTag("file_menu_${item.name}")) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Actions for ${item.name}")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (item.category == FileCategory.APKS || item.name.lowercase().endsWith(".xapk") || item.name.lowercase().endsWith(".apks")) {
                                    DropdownMenuItem(
                                        text = { Text("Inspect / Install APK…") },
                                        leadingIcon = { Icon(CyberIcons.ApkPackage, contentDescription = null) },
                                        onClick = { menuOpen = false; onInspectApkItem(item) }
                                    )
                                }
                                if (item.isArchiveContainer) {
                                    DropdownMenuItem(
                                        text = { Text("Extract Archive…") },
                                        leadingIcon = { Icon(CyberIcons.ArchiveZip, contentDescription = null) },
                                        onClick = { menuOpen = false; onExtractItem(item) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Test Integrity") },
                                        leadingIcon = { Icon(CyberIcons.ApkPackage, contentDescription = null) },
                                        onClick = { menuOpen = false; onTestArchiveItem(item) }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Compress (ZIP/TAR/GZ/BZ2)…") },
                                    leadingIcon = { Icon(CyberIcons.ArchiveZip, contentDescription = null) },
                                    onClick = { menuOpen = false; onCompressItem(item) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Copy") },
                                    leadingIcon = { Icon(CyberIcons.Copy, contentDescription = null) },
                                    onClick = { menuOpen = false; onCopyItem(item) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Cut (Move)") },
                                    leadingIcon = { Icon(CyberIcons.MoveFile, contentDescription = null) },
                                    onClick = { menuOpen = false; onCutItem(item) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Rename") },
                                    leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                    onClick = { menuOpen = false; onRenameItem(item) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Checksums & Signature") },
                                    leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                                    onClick = { menuOpen = false; onInspectHashesItem(item) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Share") },
                                    leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                                    onClick = { menuOpen = false; onShareItem(item) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Move to Trash", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                    onClick = { menuOpen = false; onDeleteItem(item) }
                                )
                            }
                        }
                    }
                }
            }
        }
        item(key = "br_spacer") { Spacer(Modifier.height(14.dp)) }
    }
}

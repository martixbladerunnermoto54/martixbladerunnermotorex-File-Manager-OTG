package com.example.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.example.data.storage.BrowseCategoryKind
import com.example.data.storage.StorageAccessSnapshot
import com.example.ui.components.tvFocusOutline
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
import java.util.Locale

enum class CategorySortOrder(val label: String) {
    NEWEST("Newest"),
    NAME("Name"),
    LARGEST("Largest")
}

data class CategoryBrowserUiState(
    val kind: BrowseCategoryKind = BrowseCategoryKind.DOWNLOADS,
    val items: List<FileItem> = emptyList(),
    val isLoading: Boolean = false
)

/**
 * Google Files-style direct Category Explorer for Downloads, Images, Videos, Audio,
 * Documents, Archives, APKs, Recent, and Large Files.
 * Lists device-wide MediaStore + direct storage + USB OTG items immediately with zero
 * repeated SAF folder prompts.
 */
@Composable
fun CategoryExplorerScreen(
    state: CategoryBrowserUiState,
    storageAccess: StorageAccessSnapshot,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    onItemClick: (FileItem, List<FileItem>) -> Unit,
    onCopyItem: (FileItem) -> Unit = {},
    onCutItem: (FileItem) -> Unit = {},
    onRenameItem: (FileItem) -> Unit = {},
    onDeleteItem: (FileItem) -> Unit = {},
    onInspectItem: (FileItem) -> Unit,
    onShareItem: (FileItem) -> Unit,
    onConvertApkXapkItem: (FileItem) -> Unit = {},
    onExtractArchiveItem: (FileItem) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var filterQuery by rememberSaveable { mutableStateOf("") }
    var sortOrder by rememberSaveable { mutableStateOf(CategorySortOrder.NEWEST) }

    val displayedItems = remember(state.items, filterQuery, sortOrder) {
        val q = filterQuery.trim()
        val filtered = if (q.isEmpty()) state.items else state.items.filter {
            it.name.contains(q, ignoreCase = true)
        }
        when (sortOrder) {
            CategorySortOrder.NEWEST -> filtered.sortedByDescending { it.lastModifiedMs }
            CategorySortOrder.NAME -> filtered.sortedBy { it.name.lowercase(Locale.ROOT) }
            CategorySortOrder.LARGEST -> filtered.sortedByDescending { it.sizeBytes }
        }
    }

    val totalBytes = remember(displayedItems) { displayedItems.sumOf { it.sizeBytes.coerceAtLeast(0L) } }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("category_explorer_screen"),
        contentPadding = PaddingValues(top = 4.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "cat_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.tvFocusOutline().testTag("category_back_btn")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to Browse")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.kind.label,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${displayedItems.size} item(s) • ${FileFormatting.formatFileSize(totalBytes)}",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.tvFocusOutline().testTag("category_refresh_btn")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh ${state.kind.label}")
                }
            }
        }

        if (!storageAccess.isEnhancedStorageGranted) {
            item(key = "cat_access_banner") {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    highlighted = true
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Unlock Full Device Browsing (One-Time Setup)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Allow All Files Access once so BladeRunner OTG can show every folder, document, archive, and APK across internal storage just like Google Files—without asking you to pick folders again.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onRequestAllFilesAccess,
                            modifier = Modifier.fillMaxWidth().height(48.dp).tvFocusOutline().testTag("cat_grant_all_files_btn")
                        ) {
                            Text(
                                if (storageAccess.isAllFilesAccessSupported) "Allow All Files Access"
                                else "Grant Storage Permission"
                            )
                        }
                    }
                }
            }
        }

        item(key = "cat_search_sort") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    placeholder = { Text("Search ${state.kind.label.lowercase(Locale.ROOT)}…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (filterQuery.isNotEmpty()) {
                            IconButton(onClick = { filterQuery = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear filter")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().testTag("category_search_input")
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CategorySortOrder.entries.forEach { order ->
                        FilterChip(
                            selected = sortOrder == order,
                            onClick = { sortOrder = order },
                            label = { Text(order.label) },
                            modifier = Modifier.tvFocusOutline()
                        )
                    }
                }
            }
        }

        if (state.isLoading) {
            item(key = "cat_loading") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
        } else if (displayedItems.isEmpty()) {
            item(key = "cat_empty") {
                GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "No ${state.kind.label.lowercase(Locale.ROOT)} found",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (!storageAccess.isEnhancedStorageGranted) {
                                "Enable one-time All Files Access above to index all files stored in internal folders."
                            } else {
                                "Files you download, capture, or copy onto your device or USB drive will show up here automatically."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(displayedItems, key = { "cat_item_${it.uriString}" }) { item ->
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
                        .tvFocusOutline(RoundedCornerShape(14.dp))
                        .clickable { onItemClick(item, displayedItems) },
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(tint.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${FileFormatting.formatFileSize(item.sizeBytes)} • ${FileFormatting.formatDate(item.lastModifiedMs)}",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        var itemMenuExpanded by remember(item.uriString) { mutableStateOf(false) }
                        Box {
                            IconButton(
                                onClick = { itemMenuExpanded = true },
                                modifier = Modifier
                                    .size(48.dp)
                                    .tvFocusOutline()
                                    .testTag("cat_item_menu_${item.name}")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = "Actions for ${item.name}",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            DropdownMenu(
                                expanded = itemMenuExpanded,
                                onDismissRequest = { itemMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Copy") },
                                    leadingIcon = { Icon(CyberIcons.Copy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = { itemMenuExpanded = false; onCopyItem(item) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Cut (Move)") },
                                    leadingIcon = { Icon(CyberIcons.MoveFile, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = { itemMenuExpanded = false; onCutItem(item) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Rename") },
                                    leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = { itemMenuExpanded = false; onRenameItem(item) }
                                )
                                if (com.example.data.apk.ApkXapkConverterEngine.isApkFile(item.name) ||
                                    com.example.data.apk.ApkXapkConverterEngine.isXapkBundleFile(item.name)
                                ) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (com.example.data.apk.ApkXapkConverterEngine.isXapkBundleFile(item.name))
                                                    "Extract XAPK → APK"
                                                else "Pack APK → XAPK"
                                            )
                                        },
                                        leadingIcon = { Icon(CyberIcons.ApkPackage, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                        onClick = { itemMenuExpanded = false; onConvertApkXapkItem(item) }
                                    )
                                }
                                if (item.isArchiveContainer) {
                                    DropdownMenuItem(
                                        text = { Text("Inspect / Extract Archive") },
                                        leadingIcon = { Icon(CyberIcons.ArchiveZip, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                        onClick = { itemMenuExpanded = false; onExtractArchiveItem(item) }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Details & Checksums") },
                                    leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = { itemMenuExpanded = false; onInspectItem(item) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Share") },
                                    leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    onClick = { itemMenuExpanded = false; onShareItem(item) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    onClick = { itemMenuExpanded = false; onDeleteItem(item) }
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "cat_spacer") { Spacer(Modifier.height(16.dp)) }
    }
}

package com.example.ui.components

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.BreadcrumbItem
import com.example.data.FileCategory
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.ViewMode
import com.example.data.WorkspaceTab
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.CategoryApkTint
import com.example.ui.theme.CategoryArchiveTint
import com.example.ui.theme.CategoryAudioTint
import com.example.ui.theme.CategoryDocumentTint
import com.example.ui.theme.CategoryFolderTint
import com.example.ui.theme.CategoryImageTint
import com.example.ui.theme.CategoryLargeTint
import com.example.ui.theme.CategoryOtherTint
import com.example.ui.theme.CategoryVideoTint
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall

@Composable
fun CategoryFilterChipsRow(
    selectedCategory: FileCategory,
    onSelectCategory: (FileCategory) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(FileCategory.entries, key = { it.name }) { category ->
            val selected = selectedCategory == category
            FilterChip(
                selected = selected,
                onClick = { onSelectCategory(category) },
                label = { Text(category.label, style = MaterialTheme.typography.labelLarge) },
                leadingIcon = {
                    Icon(
                        imageVector = iconForCategory(category),
                        contentDescription = null,
                        tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                        else tintForCategory(category),
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                modifier = Modifier
                    .tvFocusOutline(RoundedCornerShape(10.dp))
                    .testTag("category_chip_${category.name.lowercase()}")
            )
        }
    }
}

@Composable
fun BreadcrumbPathBar(
    breadcrumbs: List<BreadcrumbItem>,
    onNavigateUp: () -> Unit,
    onBreadcrumbClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (breadcrumbs.size > 1) {
            IconButton(
                onClick = onNavigateUp,
                modifier = Modifier
                    .size(48.dp)
                    .tvFocusOutline(RoundedCornerShape(24.dp))
                    .testTag("breadcrumb_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Up one directory",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        LazyRow(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            itemsIndexed(breadcrumbs, key = { idx, item -> "${idx}_${item.uri}" }) { index, crumb ->
                val isLast = index == breadcrumbs.lastIndex
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = crumb.label,
                        style = TelemetryMonoSmall,
                        fontWeight = if (isLast) FontWeight.Bold else FontWeight.Medium,
                        color = if (isLast) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .tvFocusOutline(RoundedCornerShape(6.dp))
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onBreadcrumbClick(index) }
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                    )
                    if (!isLast) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun FileItemsBrowser(
    items: List<FileItem>,
    activeTab: WorkspaceTab,
    viewMode: ViewMode,
    isMultiSelectActive: Boolean,
    selectedUris: Set<String>,
    canWriteCurrentDir: Boolean = true,
    showPowerFileTools: Boolean = true,
    loadThumbnail: suspend (Uri, Int) -> Bitmap?,
    onItemClick: (FileItem) -> Unit,
    onItemLongClick: (FileItem) -> Unit,
    onOpenExternal: (FileItem) -> Unit,
    onShareItem: (FileItem) -> Unit,
    onSendToOtherTab: (FileItem) -> Unit,
    onCopyClipboard: (FileItem) -> Unit = {},
    onCutClipboard: (FileItem) -> Unit = {},
    onCopyItem: (FileItem) -> Unit,
    onMoveItem: (FileItem) -> Unit,
    onCompressItem: (FileItem) -> Unit,
    onExtractZipItem: (FileItem) -> Unit,
    onSplitOrJoinItem: (FileItem) -> Unit,
    onConvertApkXapk: (FileItem) -> Unit = {},
    onRenameItem: (FileItem) -> Unit,
    onInspectItem: (FileItem) -> Unit,
    onDeleteItem: (FileItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val otherTabLabel = if (activeTab == WorkspaceTab.OTG_DRIVE) "Send to Local" else "Send to OTG"

    if (viewMode == ViewMode.LIST) {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 4.dp, bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(
                items = items,
                key = { it.uriString },
                contentType = { if (it.isDirectory) "dir" else it.category.name }
            ) { item ->
                FileListRow(
                    item = item,
                    otherTabLabel = otherTabLabel,
                    isMultiSelectActive = isMultiSelectActive,
                    isSelected = item.uriString in selectedUris,
                    canWriteCurrentDir = canWriteCurrentDir,
                    showPowerFileTools = showPowerFileTools,
                    loadThumbnail = loadThumbnail,
                    onClick = { onItemClick(item) },
                    onLongClick = { onItemLongClick(item) },
                    onOpenExternal = { onOpenExternal(item) },
                    onShare = { onShareItem(item) },
                    onSendToOtherTab = { onSendToOtherTab(item) },
                    onCopyClipboard = { onCopyClipboard(item) },
                    onCutClipboard = { onCutClipboard(item) },
                    onCopy = { onCopyItem(item) },
                    onMove = { onMoveItem(item) },
                    onCompress = { onCompressItem(item) },
                    onExtractZip = { onExtractZipItem(item) },
                    onSplitOrJoin = { onSplitOrJoinItem(item) },
                    onConvertApkXapk = { onConvertApkXapk(item) },
                    onRename = { onRenameItem(item) },
                    onInspect = { onInspectItem(item) },
                    onDelete = { onDeleteItem(item) }
                )
            }
        }
    } else {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 148.dp),
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 4.dp, bottom = 112.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(
                items = items,
                key = { it.uriString },
                contentType = { if (it.isDirectory) "dir" else it.category.name }
            ) { item ->
                FileGridCard(
                    item = item,
                    otherTabLabel = otherTabLabel,
                    isMultiSelectActive = isMultiSelectActive,
                    isSelected = item.uriString in selectedUris,
                    canWriteCurrentDir = canWriteCurrentDir,
                    showPowerFileTools = showPowerFileTools,
                    loadThumbnail = loadThumbnail,
                    onClick = { onItemClick(item) },
                    onLongClick = { onItemLongClick(item) },
                    onOpenExternal = { onOpenExternal(item) },
                    onShare = { onShareItem(item) },
                    onSendToOtherTab = { onSendToOtherTab(item) },
                    onCopyClipboard = { onCopyClipboard(item) },
                    onCutClipboard = { onCutClipboard(item) },
                    onCopy = { onCopyItem(item) },
                    onMove = { onMoveItem(item) },
                    onCompress = { onCompressItem(item) },
                    onExtractZip = { onExtractZipItem(item) },
                    onSplitOrJoin = { onSplitOrJoinItem(item) },
                    onConvertApkXapk = { onConvertApkXapk(item) },
                    onRename = { onRenameItem(item) },
                    onInspect = { onInspectItem(item) },
                    onDelete = { onDeleteItem(item) }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileListRow(
    item: FileItem,
    otherTabLabel: String,
    isMultiSelectActive: Boolean,
    isSelected: Boolean,
    canWriteCurrentDir: Boolean,
    showPowerFileTools: Boolean,
    loadThumbnail: suspend (Uri, Int) -> Bitmap?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onOpenExternal: () -> Unit,
    onShare: () -> Unit,
    onSendToOtherTab: () -> Unit,
    onCopyClipboard: () -> Unit,
    onCutClipboard: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onCompress: () -> Unit,
    onExtractZip: () -> Unit,
    onSplitOrJoin: () -> Unit,
    onConvertApkXapk: () -> Unit,
    onRename: () -> Unit,
    onInspect: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .tvFocusOutline(shape = MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("file_row_${item.name}"),
        highlighted = isSelected,
        elevated = isSelected
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isMultiSelectActive) {
                Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else CyberIcons.RadioUnchecked,
                    contentDescription = if (isSelected) "Selected" else "Not selected",
                    tint = if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }

            FileVisualBadge(
                item = item,
                loadThumbnail = loadThumbnail,
                modifier = Modifier.size(42.dp)
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (item.isDirectory) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (item.isDirectory) {
                        "DIR • ${FileFormatting.formatDate(item.lastModifiedMs)}"
                    } else {
                        "${FileFormatting.formatFileSize(item.sizeBytes)} • ${FileFormatting.formatDate(item.lastModifiedMs)}"
                    },
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!isMultiSelectActive) {
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.testTag("file_menu_${item.name}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Actions for ${item.name}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FileOverflowMenu(
                        item = item,
                        otherTabLabel = otherTabLabel,
                        canWriteCurrentDir = canWriteCurrentDir,
                        showPowerFileTools = showPowerFileTools,
                        expanded = menuExpanded,
                        onDismiss = { menuExpanded = false },
                        onOpenExternal = onOpenExternal,
                        onShare = onShare,
                        onSendToOtherTab = onSendToOtherTab,
                        onCopyClipboard = onCopyClipboard,
                        onCutClipboard = onCutClipboard,
                        onCopy = onCopy,
                        onMove = onMove,
                        onCompress = onCompress,
                        onExtractZip = onExtractZip,
                        onSplitOrJoin = onSplitOrJoin,
                        onConvertApkXapk = onConvertApkXapk,
                        onRename = onRename,
                        onInspect = onInspect,
                        onDelete = onDelete
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileGridCard(
    item: FileItem,
    otherTabLabel: String,
    isMultiSelectActive: Boolean,
    isSelected: Boolean,
    canWriteCurrentDir: Boolean,
    showPowerFileTools: Boolean,
    loadThumbnail: suspend (Uri, Int) -> Bitmap?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onOpenExternal: () -> Unit,
    onShare: () -> Unit,
    onSendToOtherTab: () -> Unit,
    onCopyClipboard: () -> Unit,
    onCutClipboard: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onCompress: () -> Unit,
    onExtractZip: () -> Unit,
    onSplitOrJoin: () -> Unit,
    onConvertApkXapk: () -> Unit,
    onRename: () -> Unit,
    onInspect: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .tvFocusOutline(shape = MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("file_grid_${item.name}"),
        highlighted = isSelected,
        elevated = isSelected
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.35f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center
            ) {
                FileVisualBadge(
                    item = item,
                    loadThumbnail = loadThumbnail,
                    isGridHero = true,
                    modifier = Modifier.fillMaxSize()
                )
                if (isMultiSelectActive) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                    ) {
                        Icon(
                            imageVector = if (isSelected) Icons.Rounded.CheckCircle else CyberIcons.RadioUnchecked,
                            contentDescription = if (isSelected) "Selected" else "Not selected",
                            tint = if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (item.isDirectory) "DIR" else FileFormatting.formatFileSize(item.sizeBytes),
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
                if (!isMultiSelectActive) {
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("file_grid_menu_${item.name}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "More actions for ${item.name}",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        FileOverflowMenu(
                            item = item,
                            otherTabLabel = otherTabLabel,
                            canWriteCurrentDir = canWriteCurrentDir,
                            showPowerFileTools = showPowerFileTools,
                            expanded = menuExpanded,
                            onDismiss = { menuExpanded = false },
                            onOpenExternal = onOpenExternal,
                            onShare = onShare,
                            onSendToOtherTab = onSendToOtherTab,
                            onCopyClipboard = onCopyClipboard,
                            onCutClipboard = onCutClipboard,
                            onCopy = onCopy,
                            onMove = onMove,
                            onCompress = onCompress,
                            onExtractZip = onExtractZip,
                            onSplitOrJoin = onSplitOrJoin,
                            onConvertApkXapk = onConvertApkXapk,
                            onRename = onRename,
                            onInspect = onInspect,
                            onDelete = onDelete
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FileVisualBadge(
    item: FileItem,
    loadThumbnail: suspend (Uri, Int) -> Bitmap?,
    isGridHero: Boolean = false,
    modifier: Modifier = Modifier
) {
    val shouldLoadImageThumb = item.isImagePreviewable
    val thumbnail by produceState<Bitmap?>(initialValue = null, key1 = item.uriString, key2 = shouldLoadImageThumb) {
        value = if (shouldLoadImageThumb) {
            loadThumbnail(item.uri, if (isGridHero) 240 else 128)
        } else {
            null
        }
    }

    val tint = if (item.isDirectory) CategoryFolderTint else tintForCategory(item.category)
    val icon = if (item.isDirectory) CyberIcons.Folder else iconForCategory(item.category)

    val bmp = thumbnail
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(RoundedCornerShape(10.dp))
        )
    } else {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(10.dp))
                .background(tint.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(if (isGridHero) 36.dp else 22.dp)
            )
        }
    }
}

@Composable
private fun FileOverflowMenu(
    item: FileItem,
    otherTabLabel: String,
    canWriteCurrentDir: Boolean,
    showPowerFileTools: Boolean,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onOpenExternal: () -> Unit,
    onShare: () -> Unit,
    onSendToOtherTab: () -> Unit,
    onCopyClipboard: () -> Unit,
    onCutClipboard: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onCompress: () -> Unit,
    onExtractZip: () -> Unit,
    onSplitOrJoin: () -> Unit,
    onConvertApkXapk: () -> Unit,
    onRename: () -> Unit,
    onInspect: () -> Unit,
    onDelete: () -> Unit
) {
    val readOnlySuffix = if (canWriteCurrentDir) "" else " (Read-only)"
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (!item.isDirectory) {
            DropdownMenuItem(
                text = { Text("Open With…") },
                leadingIcon = { Icon(CyberIcons.OpenExternal, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = { onDismiss(); onOpenExternal() }
            )
            DropdownMenuItem(
                text = { Text("Share") },
                leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = { onDismiss(); onShare() }
            )
        }
        DropdownMenuItem(
            text = { Text("Copy (Paste anywhere)") },
            leadingIcon = { Icon(CyberIcons.Copy, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = { onDismiss(); onCopyClipboard() }
        )
        DropdownMenuItem(
            text = { Text("Cut / Move$readOnlySuffix") },
            enabled = canWriteCurrentDir,
            leadingIcon = { Icon(CyberIcons.MoveFile, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = { onDismiss(); onCutClipboard() }
        )
        DropdownMenuItem(
            text = { Text(otherTabLabel) },
            leadingIcon = { Icon(CyberIcons.SwapTab, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = { onDismiss(); onSendToOtherTab() }
        )
        DropdownMenuItem(
            text = { Text("Copy to Folder…") },
            leadingIcon = { Icon(CyberIcons.Copy, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = { onDismiss(); onCopy() }
        )
        DropdownMenuItem(
            text = { Text("Move to Folder…$readOnlySuffix") },
            enabled = canWriteCurrentDir,
            leadingIcon = { Icon(CyberIcons.MoveFile, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = { onDismiss(); onMove() }
        )
        if (item.isArchiveContainer) {
            DropdownMenuItem(
                text = { Text("Browse / Extract Archive") },
                leadingIcon = { Icon(CyberIcons.ArchiveZip, contentDescription = null, modifier = Modifier.size(18.dp)) },
                onClick = { onDismiss(); onExtractZip() }
            )
        }
        DropdownMenuItem(
            text = { Text("Create Archive…$readOnlySuffix") },
            enabled = canWriteCurrentDir,
            leadingIcon = { Icon(CyberIcons.ArchiveZip, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = { onDismiss(); onCompress() }
        )
        if (!item.isDirectory) {
            val isApk = com.example.data.apk.ApkXapkConverterEngine.isApkFile(item.name)
            val isXapk = com.example.data.apk.ApkXapkConverterEngine.isXapkBundleFile(item.name)
            if (isApk || isXapk) {
                DropdownMenuItem(
                    text = {
                        Text(
                            if (isApk) "Convert APK → XAPK$readOnlySuffix"
                            else "Convert XAPK → APK$readOnlySuffix"
                        )
                    },
                    enabled = canWriteCurrentDir,
                    leadingIcon = { Icon(CyberIcons.ApkPackage, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { onDismiss(); onConvertApkXapk() }
                )
            }
            val isPartFile = com.example.data.storage.FileSplitJoinCore.parsePartName(item.name) != null
            if (isPartFile || showPowerFileTools) {
                DropdownMenuItem(
                    text = { Text(if (isPartFile) "Join Split Parts…$readOnlySuffix" else "Split File (FAT32)…$readOnlySuffix") },
                    enabled = canWriteCurrentDir,
                    leadingIcon = { Icon(CyberIcons.SplitPane, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { onDismiss(); onSplitOrJoin() }
                )
            }
        }
        DropdownMenuItem(
            text = { Text("Rename$readOnlySuffix") },
            enabled = canWriteCurrentDir,
            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = { onDismiss(); onRename() }
        )
        DropdownMenuItem(
            text = { Text("Inspector & Checksums") },
            leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = { onDismiss(); onInspect() }
        )
        DropdownMenuItem(
            text = {
                Text(
                    "Delete$readOnlySuffix",
                    color = if (canWriteCurrentDir) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            enabled = canWriteCurrentDir,
            leadingIcon = {
                Icon(
                    Icons.Rounded.Delete,
                    contentDescription = null,
                    tint = if (canWriteCurrentDir) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            },
            onClick = { onDismiss(); onDelete() }
        )
    }
}

private fun iconForCategory(category: FileCategory): ImageVector = when (category) {
    FileCategory.ALL -> CyberIcons.FileDoc
    FileCategory.IMAGES -> CyberIcons.ImageFile
    FileCategory.VIDEOS -> CyberIcons.VideoFile
    FileCategory.AUDIO -> CyberIcons.AudioFile
    FileCategory.DOCUMENTS -> CyberIcons.FileDoc
    FileCategory.APKS -> CyberIcons.ApkPackage
    FileCategory.ARCHIVES -> CyberIcons.ArchiveZip
    FileCategory.LARGE_FILES -> CyberIcons.LargeFileBolt
}

private fun tintForCategory(category: FileCategory): Color = when (category) {
    FileCategory.ALL -> CategoryOtherTint
    FileCategory.IMAGES -> CategoryImageTint
    FileCategory.VIDEOS -> CategoryVideoTint
    FileCategory.AUDIO -> CategoryAudioTint
    FileCategory.DOCUMENTS -> CategoryDocumentTint
    FileCategory.APKS -> CategoryApkTint
    FileCategory.ARCHIVES -> CategoryArchiveTint
    FileCategory.LARGE_FILES -> CategoryLargeTint
}

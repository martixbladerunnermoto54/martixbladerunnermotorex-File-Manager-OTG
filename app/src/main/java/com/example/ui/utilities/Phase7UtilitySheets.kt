package com.example.ui.utilities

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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.material3.Switch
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
import com.example.data.FileCategory
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.analysis.DuplicateScanReport
import com.example.data.search.SearchQuerySpec
import com.example.data.search.SearchReport
import com.example.data.storage.FileSplitJoinCore
import com.example.data.storage.SplitChunkPreset
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.CategoryFolderTint
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

data class RecursiveSearchUiState(
    val rootLabel: String,
    val isSearching: Boolean = false,
    val scannedProgress: Int = 0,
    val matchedProgress: Int = 0,
    val report: SearchReport? = null,
    val error: String? = null
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RecursiveSearchSheet(
    state: RecursiveSearchUiState,
    onRunSearch: (SearchQuerySpec) -> Unit,
    onCancelSearch: () -> Unit,
    onSelectResult: (FileItem) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    var extFilter by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(FileCategory.ALL) }
    var minSizeBytes by remember { mutableStateOf(0L) }
    var modifiedDays by remember { mutableStateOf<Int?>(null) }
    var includeHidden by remember { mutableStateOf(false) }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Recursive Search", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        text = "Scope: ${state.rootLabel} (depth ≤ 6, cancellable)",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close recursive search")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Filename contains") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1.4f)
                        .testTag("recursive_search_query_input")
                )
                OutlinedTextField(
                    value = extFilter,
                    onValueChange = { extFilter = it },
                    label = { Text("Ext (e.g. pdf)") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(0.9f)
                        .testTag("recursive_search_ext_input")
                )
            }

            // Category chips
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    FileCategory.ALL, FileCategory.IMAGES, FileCategory.VIDEOS,
                    FileCategory.AUDIO, FileCategory.DOCUMENTS, FileCategory.ARCHIVES, FileCategory.APKS
                ).forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat.label, style = TelemetryMonoSmall) }
                    )
                }
            }

            // Min size & modified filters
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf("Any size" to 0L, ">1 MB" to 1_048_576L, ">10 MB" to 10_485_760L, ">50 MB" to 52_428_800L).forEach { (lbl, sz) ->
                    FilterChip(
                        selected = minSizeBytes == sz,
                        onClick = { minSizeBytes = sz },
                        label = { Text(lbl, style = TelemetryMonoSmall) }
                    )
                }
                listOf("Any date" to null, "24h" to 1, "7d" to 7, "30d" to 30).forEach { (lbl, d) ->
                    FilterChip(
                        selected = modifiedDays == d,
                        onClick = { modifiedDays = d },
                        label = { Text(lbl, style = TelemetryMonoSmall) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Switch(checked = includeHidden, onCheckedChange = { includeHidden = it })
                    Text("Include hidden (.*)", style = MaterialTheme.typography.bodySmall)
                }
                if (state.isSearching) {
                    OutlinedButton(onClick = onCancelSearch) { Text("Stop") }
                } else {
                    Button(
                        onClick = {
                            onRunSearch(
                                SearchQuerySpec(
                                    query = query,
                                    extensionFilter = extFilter,
                                    category = selectedCategory,
                                    minSizeBytes = minSizeBytes,
                                    modifiedWithinDays = modifiedDays,
                                    includeHidden = includeHidden
                                )
                            )
                        },
                        modifier = Modifier.testTag("recursive_search_run_button")
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Search")
                    }
                }
            }

            HorizontalDivider(color = LocalCyberGlass.current.hairlineBorder)

            when {
                state.isSearching -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "Scanned ${state.scannedProgress} items • ${state.matchedProgress} matched…",
                            style = TelemetryMonoSmall
                        )
                    }
                }
                state.error != null -> {
                    Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                state.report != null -> {
                    val rep = state.report
                    Text(
                        text = "${rep.results.size} match(es) across ${rep.scannedEntries} entries (${rep.elapsedMs} ms)${if (rep.truncatedByLimit) " • Capped" else ""}",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (rep.results.isEmpty()) {
                        Text(
                            text = "No matching files found for these filters.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 100.dp, max = 280.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(rep.results, key = { it.item.uriString }) { entry ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onDismiss()
                                            onSelectResult(entry.item)
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (entry.item.isDirectory) CyberIcons.Folder else CyberIcons.FileDoc,
                                            contentDescription = null,
                                            tint = if (entry.item.isDirectory) CategoryFolderTint else MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = entry.item.name,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${entry.relativePath} • ${if (entry.item.isDirectory) "DIR" else FileFormatting.formatFileSize(entry.item.sizeBytes)}",
                                                style = TelemetryMonoSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

data class DuplicateFinderUiState(
    val targetLabel: String,
    val isScanning: Boolean = false,
    val progressLabel: String = "Scanning files…",
    val report: DuplicateScanReport? = null,
    val error: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DuplicateFinderSheet(
    state: DuplicateFinderUiState,
    canWrite: Boolean,
    onDeleteSelectedDuplicates: (List<FileItem>) -> Unit,
    onInspectFile: (FileItem) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val glass = LocalCyberGlass.current
    var selectedUris by remember(state.report) { mutableStateOf<Set<String>>(emptySet()) }
    var showConfirmDelete by remember { mutableStateOf(false) }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Duplicate File Finder", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        text = "Two-pass Size + SHA-256 verification • ${state.targetLabel}",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close duplicate finder")
                }
            }

            when {
                state.isScanning -> {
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
                            Text(state.progressLabel, style = TelemetryMonoSmall)
                        }
                    }
                }
                state.error != null -> {
                    Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                state.report != null -> {
                    val rep = state.report
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "${rep.groups.size} duplicate group(s) • ${FileFormatting.formatFileSize(rep.totalReclaimableBytes)} reclaimable",
                                style = TelemetryMonoSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Scanned ${rep.scannedFiles} files (${rep.hashedCandidates} size-matched candidates verified with SHA-256).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (rep.groups.isEmpty()) {
                        Text(
                            text = "No exact duplicate files found in ${rep.rootLabel}.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        // Helper: Select all extra copies (keeps 1st copy in every group safe!)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = {
                                    selectedUris = rep.groups.flatMap { grp ->
                                        grp.entries.drop(1).map { it.item.uriString }
                                    }.toSet()
                                },
                                modifier = Modifier.testTag("duplicate_select_extras_button")
                            ) {
                                Text("Auto-Select Extras (Keep 1)")
                            }
                            if (selectedUris.isNotEmpty()) {
                                TextButton(onClick = { selectedUris = emptySet() }) { Text("Clear") }
                            }
                        }

                        // Safety check: detect if any group has ALL copies selected
                        val allCopiesSelectedWarning = rep.groups.any { grp ->
                            grp.entries.all { it.item.uriString in selectedUris }
                        }
                        if (allCopiesSelectedWarning) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = glass.statusWarnBg,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = glass.statusWarn, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = "Warning: You selected every copy in at least one group. Uncheck 1 copy to preserve your file.",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 280.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(rep.groups, key = { it.sha256 }) { grp ->
                                GlassCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "${grp.entries.size} copies • ${FileFormatting.formatFileSize(grp.sizeBytes)} each • SHA-256 ${grp.sha256.take(12)}…",
                                            style = TelemetryMonoSmall,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                        grp.entries.forEach { entry ->
                                            val checked = entry.item.uriString in selectedUris
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        selectedUris = if (checked) selectedUris - entry.item.uriString
                                                        else selectedUris + entry.item.uriString
                                                    },
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Checkbox(
                                                    checked = checked,
                                                    onCheckedChange = {
                                                        selectedUris = if (checked) selectedUris - entry.item.uriString
                                                        else selectedUris + entry.item.uriString
                                                    }
                                                )
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = entry.item.name,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = entry.relativePath,
                                                        style = TelemetryMonoSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                TextButton(onClick = { onInspectFile(entry.item) }) { Text("Info") }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        val selectedItems = rep.groups.flatMap { it.entries }
                            .filter { it.item.uriString in selectedUris }
                            .map { it.item }
                        val selectedBytes = selectedItems.sumOf { it.sizeBytes }

                        Button(
                            onClick = { showConfirmDelete = true },
                            enabled = canWrite && selectedItems.isNotEmpty(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("duplicate_delete_selected_button")
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (!canWrite) "Volume is Read-Only"
                                else "Delete ${selectedItems.size} Selected (${FileFormatting.formatFileSize(selectedBytes)})"
                            )
                        }

                        if (showConfirmDelete) {
                            AlertDialog(
                                onDismissRequest = { showConfirmDelete = false },
                                title = { Text("Delete ${selectedItems.size} duplicate file(s)?") },
                                text = {
                                    Text("This permanently deletes ${selectedItems.size} selected file(s) reclaiming ${FileFormatting.formatFileSize(selectedBytes)}. This action cannot be undone.")
                                },
                                confirmButton = {
                                    Button(
                                        onClick = {
                                            showConfirmDelete = false
                                            onDeleteSelectedDuplicates(selectedItems)
                                            onDismiss()
                                        }
                                    ) { Text("Delete Permanently") }
                                },
                                dismissButton = {
                                    TextButton(onClick = { showConfirmDelete = false }) { Text("Cancel") }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FileSplitJoinDialog(
    target: FileItem,
    siblingParts: List<FileItem>,
    onSplit: (chunkSizeBytes: Long) -> Unit,
    onJoin: (orderedParts: List<FileItem>, outputName: String) -> Unit,
    onDismiss: () -> Unit
) {
    val parsedPart = remember(target.name) { FileSplitJoinCore.parsePartName(target.name) }
    val isJoinMode = parsedPart != null && siblingParts.isNotEmpty()
    var selectedPreset by remember { mutableStateOf(SplitChunkPreset.FAT32_SAFE) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isJoinMode) "Join Split File Parts" else "Split Large File") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (isJoinMode) {
                    val totalBytes = siblingParts.sumOf { it.sizeBytes }
                    Text(
                        text = "Detected ${siblingParts.size} sequential part(s) for \"${parsedPart.baseFileName}\" (${FileFormatting.formatFileSize(totalBytes)} total).",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "Parts will be streamed in order (${siblingParts.first().name} … ${siblingParts.last().name}) to rebuild the original file.",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = "Split \"${target.name}\" (${FileFormatting.formatFileSize(target.sizeBytes)}) into sequential .part001 chunks — ideal for FAT32 4 GB USB drives.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SplitChunkPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = selectedPreset == preset,
                                onClick = { selectedPreset = preset },
                                label = { Text(preset.label, style = TelemetryMonoSmall) },
                                modifier = Modifier.testTag("split_preset_${preset.name.lowercase()}")
                            )
                        }
                    }
                    val partCount = FileSplitJoinCore.calculatePartCount(target.sizeBytes, selectedPreset.bytes)
                    Text(
                        text = "Estimated output: $partCount part file(s) (${FileSplitJoinCore.partFileName(target.name, 1)} …)",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (isJoinMode) {
                        onJoin(siblingParts, parsedPart.baseFileName)
                    } else {
                        onSplit(selectedPreset.bytes)
                    }
                    onDismiss()
                },
                modifier = Modifier.testTag("split_join_confirm_button")
            ) {
                Text(if (isJoinMode) "Join Parts" else "Split File")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

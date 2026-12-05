package com.example.ui.dualpane

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.SavedFolderRoot
import com.example.data.TransferMode
import com.example.ui.components.BreadcrumbPathBar
import com.example.ui.components.tvFocusOutline
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

@Composable
fun DualPaneScreen(
    state: DualPaneUiState,
    availableRoots: List<SavedFolderRoot>,
    hasClipboard: Boolean = false,
    clipboardCount: Int = 0,
    onSelectActiveSide: (PaneSide) -> Unit,
    onPickSavedRoot: (PaneSide, SavedFolderRoot) -> Unit,
    onMountSafForPane: (PaneSide) -> Unit,
    onOpenSubfolder: (PaneSide, FileItem) -> Unit,
    onOpenFile: (FileItem) -> Unit,
    onNavigateBreadcrumb: (PaneSide, Int) -> Unit,
    onNavigateUp: (PaneSide) -> Unit,
    onRefreshPane: (PaneSide) -> Unit,
    onToggleSelect: (PaneSide, FileItem) -> Unit,
    onSelectAll: (PaneSide) -> Unit,
    onClearSelection: (PaneSide) -> Unit,
    onSwapPanes: () -> Unit,
    onTransferSelected: (fromSide: PaneSide, mode: TransferMode) -> Unit,
    onTransferSingleItem: (fromSide: PaneSide, item: FileItem, mode: TransferMode) -> Unit = { _, _, _ -> },
    onCopyItemToClipboard: (PaneSide, FileItem) -> Unit = { _, _ -> },
    onCutItemToClipboard: (PaneSide, FileItem) -> Unit = { _, _ -> },
    onPasteClipboardIntoPane: (PaneSide) -> Unit = {},
    onRequestNewFolder: (PaneSide) -> Unit = {},
    onRequestRenameItem: (PaneSide, FileItem) -> Unit = { _, _ -> },
    onRequestDeleteItems: (PaneSide, List<FileItem>) -> Unit = { _, _ -> },
    onInspectItem: (FileItem) -> Unit = {},
    onShareItem: (FileItem) -> Unit = {},
    onCompareAndSync: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeSlot = state.slot(state.activeSide)
    val otherSlot = state.slot(state.activeSide.opposite())
    val selectedCount = activeSlot.selectedUris.size
    val selectedItems = remember(activeSlot.items, activeSlot.selectedUris) {
        activeSlot.items.filter { it.uriString in activeSlot.selectedUris }
    }
    val canCompare = state.left.activeRoot != null && state.right.activeRoot != null
    val canTransferFromActive = selectedCount > 0 && otherSlot.activeRoot != null && otherSlot.canWrite
    val canMoveFromActive = canTransferFromActive && activeSlot.canWrite

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Spacer(Modifier.height(2.dp))

        // Dual-pane command bar: Copy / Move to opposite pane, Paste, New Folder, Delete, Swap, Compare & Sync
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val dirArrow = if (state.activeSide == PaneSide.LEFT) "L→R" else "R→L"
                if (canTransferFromActive) {
                    FilledTonalButton(
                        onClick = { onTransferSelected(state.activeSide, TransferMode.COPY) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("dual_pane_copy_button")
                    ) {
                        Icon(CyberIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Copy ($selectedCount) $dirArrow", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold)
                    }
                } else {
                    OutlinedButton(
                        onClick = { onTransferSelected(state.activeSide, TransferMode.COPY) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("dual_pane_copy_button")
                    ) {
                        Icon(CyberIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (selectedCount > 0) "Copy ($selectedCount) $dirArrow" else "Copy $dirArrow",
                            style = TelemetryMonoSmall
                        )
                    }
                }

                if (canMoveFromActive) {
                    FilledTonalButton(
                        onClick = { onTransferSelected(state.activeSide, TransferMode.MOVE) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("dual_pane_move_button")
                    ) {
                        Icon(CyberIcons.MoveFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Move ($selectedCount) $dirArrow", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold)
                    }
                } else {
                    OutlinedButton(
                        onClick = { onTransferSelected(state.activeSide, TransferMode.MOVE) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("dual_pane_move_button")
                    ) {
                        Icon(CyberIcons.MoveFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Move $dirArrow", style = TelemetryMonoSmall)
                    }
                }

                if (hasClipboard) {
                    Button(
                        onClick = { onPasteClipboardIntoPane(state.activeSide) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("dual_pane_paste_button")
                    ) {
                        Icon(CyberIcons.Copy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Paste ($clipboardCount) → ${state.activeSide.shortLabel}", style = TelemetryMonoSmall)
                    }
                }

                OutlinedButton(
                    onClick = { onRequestNewFolder(state.activeSide) },
                    enabled = activeSlot.activeRoot != null && activeSlot.canWrite,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("dual_pane_new_folder_button")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New", style = TelemetryMonoSmall)
                }

                if (selectedItems.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { onRequestDeleteItems(state.activeSide, selectedItems) },
                        enabled = activeSlot.canWrite,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("dual_pane_delete_button")
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Delete (${selectedItems.size})", style = TelemetryMonoSmall)
                    }
                }

                OutlinedButton(
                    onClick = onCompareAndSync,
                    enabled = canCompare,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("dual_pane_compare_sync_button")
                ) {
                    Icon(CyberIcons.CompareSync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Compare & Sync", style = TelemetryMonoSmall)
                }

                OutlinedButton(
                    onClick = onSwapPanes,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("dual_pane_swap_button")
                ) {
                    Icon(CyberIcons.SwapTab, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Swap", style = TelemetryMonoSmall)
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val sideBySide = maxWidth >= 600.dp

            if (sideBySide) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DualPaneColumn(
                        slot = state.left,
                        oppositeSlot = state.right,
                        isFocused = state.activeSide == PaneSide.LEFT,
                        availableRoots = availableRoots,
                        onFocus = { onSelectActiveSide(PaneSide.LEFT) },
                        onPickSavedRoot = { onPickSavedRoot(PaneSide.LEFT, it) },
                        onMountSaf = { onMountSafForPane(PaneSide.LEFT) },
                        onOpenSubfolder = { onOpenSubfolder(PaneSide.LEFT, it) },
                        onOpenFile = onOpenFile,
                        onNavigateBreadcrumb = { onNavigateBreadcrumb(PaneSide.LEFT, it) },
                        onNavigateUp = { onNavigateUp(PaneSide.LEFT) },
                        onRefresh = { onRefreshPane(PaneSide.LEFT) },
                        onToggleSelect = { onToggleSelect(PaneSide.LEFT, it) },
                        onSelectAll = { onSelectAll(PaneSide.LEFT) },
                        onClearSelection = { onClearSelection(PaneSide.LEFT) },
                        onCopyToOther = { onTransferSingleItem(PaneSide.LEFT, it, TransferMode.COPY) },
                        onMoveToOther = { onTransferSingleItem(PaneSide.LEFT, it, TransferMode.MOVE) },
                        onCopyClipboard = { onCopyItemToClipboard(PaneSide.LEFT, it) },
                        onCutClipboard = { onCutItemToClipboard(PaneSide.LEFT, it) },
                        onRenameItem = { onRequestRenameItem(PaneSide.LEFT, it) },
                        onDeleteItem = { onRequestDeleteItems(PaneSide.LEFT, listOf(it)) },
                        onInspectItem = onInspectItem,
                        onShareItem = onShareItem,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )

                    DualPaneColumn(
                        slot = state.right,
                        oppositeSlot = state.left,
                        isFocused = state.activeSide == PaneSide.RIGHT,
                        availableRoots = availableRoots,
                        onFocus = { onSelectActiveSide(PaneSide.RIGHT) },
                        onPickSavedRoot = { onPickSavedRoot(PaneSide.RIGHT, it) },
                        onMountSaf = { onMountSafForPane(PaneSide.RIGHT) },
                        onOpenSubfolder = { onOpenSubfolder(PaneSide.RIGHT, it) },
                        onOpenFile = onOpenFile,
                        onNavigateBreadcrumb = { onNavigateBreadcrumb(PaneSide.RIGHT, it) },
                        onNavigateUp = { onNavigateUp(PaneSide.RIGHT) },
                        onRefresh = { onRefreshPane(PaneSide.RIGHT) },
                        onToggleSelect = { onToggleSelect(PaneSide.RIGHT, it) },
                        onSelectAll = { onSelectAll(PaneSide.RIGHT) },
                        onClearSelection = { onClearSelection(PaneSide.RIGHT) },
                        onCopyToOther = { onTransferSingleItem(PaneSide.RIGHT, it, TransferMode.COPY) },
                        onMoveToOther = { onTransferSingleItem(PaneSide.RIGHT, it, TransferMode.MOVE) },
                        onCopyClipboard = { onCopyItemToClipboard(PaneSide.RIGHT, it) },
                        onCutClipboard = { onCutItemToClipboard(PaneSide.RIGHT, it) },
                        onRenameItem = { onRequestRenameItem(PaneSide.RIGHT, it) },
                        onDeleteItem = { onRequestDeleteItems(PaneSide.RIGHT, listOf(it)) },
                        onInspectItem = onInspectItem,
                        onShareItem = onShareItem,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            } else {
                // Portrait compact layout: quick Left / Right panel switcher showing Source vs Destination clearly
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(state.left, state.right).forEach { pane ->
                            val active = state.activeSide == pane.side
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 52.dp)
                                    .tvFocusOutline(RoundedCornerShape(10.dp))
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onSelectActiveSide(pane.side) }
                                    .testTag("dual_pane_switch_${pane.side.name}"),
                                color = if (active) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    width = if (active) 1.5.dp else 1.dp,
                                    color = if (active) MaterialTheme.colorScheme.primary else LocalCyberGlass.current.hairlineBorder
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${pane.side.shortLabel} • ${if (active) "SOURCE" else "DEST"}",
                                            style = TelemetryMonoSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (pane.selectedUris.isNotEmpty()) {
                                            Text(
                                                text = "${pane.selectedUris.size} SEL",
                                                style = TelemetryMonoSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    Text(
                                        text = pane.currentLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    DualPaneColumn(
                        slot = activeSlot,
                        oppositeSlot = otherSlot,
                        isFocused = true,
                        availableRoots = availableRoots,
                        onFocus = { onSelectActiveSide(activeSlot.side) },
                        onPickSavedRoot = { onPickSavedRoot(activeSlot.side, it) },
                        onMountSaf = { onMountSafForPane(activeSlot.side) },
                        onOpenSubfolder = { onOpenSubfolder(activeSlot.side, it) },
                        onOpenFile = onOpenFile,
                        onNavigateBreadcrumb = { onNavigateBreadcrumb(activeSlot.side, it) },
                        onNavigateUp = { onNavigateUp(activeSlot.side) },
                        onRefresh = { onRefreshPane(activeSlot.side) },
                        onToggleSelect = { onToggleSelect(activeSlot.side, it) },
                        onSelectAll = { onSelectAll(activeSlot.side) },
                        onClearSelection = { onClearSelection(activeSlot.side) },
                        onCopyToOther = { onTransferSingleItem(activeSlot.side, it, TransferMode.COPY) },
                        onMoveToOther = { onTransferSingleItem(activeSlot.side, it, TransferMode.MOVE) },
                        onCopyClipboard = { onCopyItemToClipboard(activeSlot.side, it) },
                        onCutClipboard = { onCutItemToClipboard(activeSlot.side, it) },
                        onRenameItem = { onRequestRenameItem(activeSlot.side, it) },
                        onDeleteItem = { onRequestDeleteItems(activeSlot.side, listOf(it)) },
                        onInspectItem = onInspectItem,
                        onShareItem = onShareItem,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun DualPaneColumn(
    slot: DualPaneSlotUiState,
    oppositeSlot: DualPaneSlotUiState,
    isFocused: Boolean,
    availableRoots: List<SavedFolderRoot>,
    onFocus: () -> Unit,
    onPickSavedRoot: (SavedFolderRoot) -> Unit,
    onMountSaf: () -> Unit,
    onOpenSubfolder: (FileItem) -> Unit,
    onOpenFile: (FileItem) -> Unit,
    onNavigateBreadcrumb: (Int) -> Unit,
    onNavigateUp: () -> Unit,
    onRefresh: () -> Unit,
    onToggleSelect: (FileItem) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onCopyToOther: (FileItem) -> Unit,
    onMoveToOther: (FileItem) -> Unit,
    onCopyClipboard: (FileItem) -> Unit,
    onCutClipboard: (FileItem) -> Unit,
    onRenameItem: (FileItem) -> Unit,
    onDeleteItem: (FileItem) -> Unit,
    onInspectItem: (FileItem) -> Unit,
    onShareItem: (FileItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val glass = LocalCyberGlass.current
    var showRootPicker by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onFocus)
            .testTag("dual_pane_container_${slot.side.name}"),
        shape = RoundedCornerShape(14.dp),
        color = glass.glassSurface,
        border = BorderStroke(
            width = if (isFocused) 1.5.dp else 1.dp,
            color = if (isFocused) MaterialTheme.colorScheme.primary else glass.hairlineBorder
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Pane header: Side badge + Volume selector + Selection & Refresh controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isFocused) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                onFocus()
                                showRootPicker = true
                            }
                            .testTag("dual_pane_root_picker_${slot.side.name}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (slot.activeRoot?.isRemovableUsb == true) CyberIcons.Usb else CyberIcons.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "${slot.side.shortLabel}: ${slot.activeRoot?.displayName ?: "Pick Folder ▾"}",
                                style = TelemetryMonoSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = showRootPicker,
                        onDismissRequest = { showRootPicker = false }
                    ) {
                        availableRoots.forEach { root ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (root.isRemovableUsb) "USB • ${root.displayName}" else "Local • ${root.displayName}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                onClick = {
                                    showRootPicker = false
                                    onPickSavedRoot(root)
                                }
                            )
                        }
                        if (availableRoots.isNotEmpty()) HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Mount Folder via SAF…", fontWeight = FontWeight.SemiBold) },
                            onClick = {
                                showRootPicker = false
                                onMountSaf()
                            }
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (isFocused) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                    else MaterialTheme.colorScheme.surfaceContainerHighest
                ) {
                    Text(
                        text = if (isFocused) "SOURCE" else "DEST",
                        style = TelemetryMonoSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isFocused) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }

                Spacer(Modifier.weight(1f))

                if (slot.selectedUris.isNotEmpty()) {
                    Text(
                        text = "${slot.selectedUris.size}",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(
                        onClick = onClearSelection,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(CyberIcons.SelectAllBox, contentDescription = "Clear pane selection", modifier = Modifier.size(18.dp))
                    }
                } else if (slot.items.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            onFocus()
                            onSelectAll()
                        },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(CyberIcons.SelectAllBox, contentDescription = "Select all in pane", modifier = Modifier.size(18.dp))
                    }
                }

                IconButton(
                    onClick = {
                        onFocus()
                        onRefresh()
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh pane", modifier = Modifier.size(18.dp))
                }
            }

            if (!slot.canWrite && slot.activeRoot != null) {
                Text(
                    text = "READ-ONLY PANE (${slot.capabilities?.filesystemHint ?: "OS"})",
                    style = TelemetryMonoSmall,
                    color = glass.statusWarn
                )
            }

            if (slot.breadcrumbs.isNotEmpty()) {
                BreadcrumbPathBar(
                    breadcrumbs = slot.breadcrumbs,
                    onNavigateUp = {
                        onFocus()
                        onNavigateUp()
                    },
                    onBreadcrumbClick = { idx ->
                        onFocus()
                        onNavigateBreadcrumb(idx)
                    }
                )
            }

            when {
                slot.activeRoot == null -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = CyberIcons.SplitPane,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = "Mount ${slot.side.label}",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Button(
                                onClick = {
                                    onFocus()
                                    onMountSaf()
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Select Folder (SAF)")
                            }
                        }
                    }
                }

                slot.isLoading -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }

                slot.errorMessage != null -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = slot.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            OutlinedButton(onClick = onRefresh) {
                                Text("Retry")
                            }
                        }
                    }
                }

                slot.items.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Directory empty",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(slot.items, key = { it.uriString }) { item ->
                            val isSelected = item.uriString in slot.selectedUris
                            DualPaneFileRow(
                                item = item,
                                isSelected = isSelected,
                                canWritePane = slot.canWrite,
                                canWriteOtherPane = oppositeSlot.activeRoot != null && oppositeSlot.canWrite,
                                otherSideLabel = oppositeSlot.side.shortLabel,
                                onToggleSelect = {
                                    onFocus()
                                    onToggleSelect(item)
                                },
                                onClick = {
                                    onFocus()
                                    if (item.isDirectory) onOpenSubfolder(item)
                                    else onOpenFile(item)
                                },
                                onCopyToOther = {
                                    onFocus()
                                    onCopyToOther(item)
                                },
                                onMoveToOther = {
                                    onFocus()
                                    onMoveToOther(item)
                                },
                                onCopyClipboard = {
                                    onFocus()
                                    onCopyClipboard(item)
                                },
                                onCutClipboard = {
                                    onFocus()
                                    onCutClipboard(item)
                                },
                                onRename = {
                                    onFocus()
                                    onRenameItem(item)
                                },
                                onDelete = {
                                    onFocus()
                                    onDeleteItem(item)
                                },
                                onInspect = {
                                    onFocus()
                                    onInspectItem(item)
                                },
                                onShare = {
                                    onFocus()
                                    onShareItem(item)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DualPaneFileRow(
    item: FileItem,
    isSelected: Boolean,
    canWritePane: Boolean,
    canWriteOtherPane: Boolean,
    otherSideLabel: String,
    onToggleSelect: () -> Unit,
    onClick: () -> Unit,
    onCopyToOther: () -> Unit,
    onMoveToOther: () -> Unit,
    onCopyClipboard: () -> Unit,
    onCutClipboard: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onInspect: () -> Unit,
    onShare: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .tvFocusOutline(RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.45f)
            )
            .clickable(onClick = onClick)
            .padding(start = 6.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IconButton(
            onClick = onToggleSelect,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                imageVector = if (isSelected) Icons.Rounded.CheckCircle else CyberIcons.RadioUnchecked,
                contentDescription = if (isSelected) "Deselect ${item.name}" else "Select ${item.name}",
                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }

        Icon(
            imageVector = if (item.isDirectory) CyberIcons.Folder else CyberIcons.FileDoc,
            contentDescription = null,
            tint = if (item.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (item.isDirectory) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (item.isDirectory) "Folder" else FileFormatting.formatFileSize(item.sizeBytes),
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier
                    .size(40.dp)
                    .testTag("dual_pane_item_menu_${item.name}")
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "Actions for ${item.name}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp)
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Copy → $otherSideLabel") },
                    enabled = canWriteOtherPane,
                    leadingIcon = { Icon(CyberIcons.Copy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { menuExpanded = false; onCopyToOther() }
                )
                DropdownMenuItem(
                    text = { Text("Move → $otherSideLabel") },
                    enabled = canWriteOtherPane && canWritePane,
                    leadingIcon = { Icon(CyberIcons.MoveFile, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { menuExpanded = false; onMoveToOther() }
                )
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Copy (Clipboard)") },
                    leadingIcon = { Icon(CyberIcons.Copy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { menuExpanded = false; onCopyClipboard() }
                )
                DropdownMenuItem(
                    text = { Text("Cut (Clipboard)") },
                    enabled = canWritePane,
                    leadingIcon = { Icon(CyberIcons.MoveFile, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { menuExpanded = false; onCutClipboard() }
                )
                DropdownMenuItem(
                    text = { Text("Rename") },
                    enabled = canWritePane,
                    leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { menuExpanded = false; onRename() }
                )
                DropdownMenuItem(
                    text = { Text("Details & Checksums") },
                    leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    onClick = { menuExpanded = false; onInspect() }
                )
                if (!item.isDirectory) {
                    DropdownMenuItem(
                        text = { Text("Share") },
                        leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = { menuExpanded = false; onShare() }
                    )
                }
                DropdownMenuItem(
                    text = {
                        Text(
                            "Delete",
                            color = if (canWritePane) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    enabled = canWritePane,
                    leadingIcon = {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = null,
                            tint = if (canWritePane) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    onClick = { menuExpanded = false; onDelete() }
                )
            }
        }
    }
}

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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
    onCompareAndSync: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeSlot = state.slot(state.activeSide)
    val otherSlot = state.slot(state.activeSide.opposite())
    val selectedCount = activeSlot.selectedUris.size
    val canCompare = state.left.activeRoot != null && state.right.activeRoot != null
    val canTransferFromActive = selectedCount > 0 && otherSlot.activeRoot != null && otherSlot.canWrite
    val canMoveFromActive = canTransferFromActive && activeSlot.canWrite

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Spacer(Modifier.height(2.dp))

        // Dual-pane command bar: Copy / Move to opposite pane, Swap, Compare & Sync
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
                OutlinedButton(
                    onClick = { onTransferSelected(state.activeSide, TransferMode.COPY) },
                    enabled = canTransferFromActive,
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

                OutlinedButton(
                    onClick = { onTransferSelected(state.activeSide, TransferMode.MOVE) },
                    enabled = canMoveFromActive,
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
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )

                    DualPaneColumn(
                        slot = state.right,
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
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            } else {
                // Portrait compact layout: quick Left / Right panel switcher showing both mounted locations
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
                                    .heightIn(min = 48.dp)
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
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = pane.side.shortLabel,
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
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(CyberIcons.SelectAllBox, contentDescription = "Clear pane selection", modifier = Modifier.size(18.dp))
                    }
                } else if (slot.items.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            onFocus()
                            onSelectAll()
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(CyberIcons.SelectAllBox, contentDescription = "Select all in pane", modifier = Modifier.size(18.dp))
                    }
                }

                IconButton(
                    onClick = {
                        onFocus()
                        onRefresh()
                    },
                    modifier = Modifier.size(36.dp)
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
                                onToggleSelect = {
                                    onFocus()
                                    onToggleSelect(item)
                                },
                                onClick = {
                                    onFocus()
                                    if (item.isDirectory) onOpenSubfolder(item)
                                    else onOpenFile(item)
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
    onToggleSelect: () -> Unit,
    onClick: () -> Unit
) {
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
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IconButton(
            onClick = onToggleSelect,
            modifier = Modifier.size(36.dp)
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
    }
}

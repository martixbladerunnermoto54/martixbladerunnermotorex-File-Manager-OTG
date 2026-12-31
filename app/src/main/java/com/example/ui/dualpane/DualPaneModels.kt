package com.example.ui.dualpane

import com.example.data.BreadcrumbItem
import com.example.data.FileItem
import com.example.data.SavedFolderRoot
import com.example.data.analysis.DirectoryComparisonReport
import com.example.data.storage.StorageCapabilities

enum class PaneSide(val label: String, val shortLabel: String) {
    LEFT("Left Pane", "LEFT"),
    RIGHT("Right Pane", "RIGHT");

    fun opposite(): PaneSide = if (this == LEFT) RIGHT else LEFT
}

data class DualPaneSlotUiState(
    val side: PaneSide,
    val activeRoot: SavedFolderRoot? = null,
    val breadcrumbs: List<BreadcrumbItem> = emptyList(),
    val items: List<FileItem> = emptyList(),
    val selectedUris: Set<String> = emptySet(),
    val capabilities: StorageCapabilities? = null,
    val isLoading: Boolean = false,
    val errorMessage: String? = null
) {
    val currentLabel: String
        get() = breadcrumbs.lastOrNull()?.label ?: activeRoot?.displayName ?: "Not Mounted"

    val canWrite: Boolean
        get() = capabilities?.canWrite != false
}

data class DualPaneUiState(
    val activeSide: PaneSide = PaneSide.LEFT,
    val left: DualPaneSlotUiState = DualPaneSlotUiState(PaneSide.LEFT),
    val right: DualPaneSlotUiState = DualPaneSlotUiState(PaneSide.RIGHT)
) {
    fun slot(side: PaneSide): DualPaneSlotUiState = if (side == PaneSide.LEFT) left else right
}

data class DirectoryCompareUiState(
    val report: DirectoryComparisonReport,
    val leftCanWrite: Boolean,
    val rightCanWrite: Boolean
)

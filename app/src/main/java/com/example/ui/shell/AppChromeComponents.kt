package com.example.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import com.example.data.AppMode
import com.example.data.UserPreferences
import com.example.data.ViewMode
import com.example.data.WorkspaceTab
import com.example.data.storage.StorageAccessSnapshot
import com.example.ui.AppDestination
import com.example.ui.BrowserUiState
import com.example.ui.FavoriteFolder
import com.example.ui.components.tvFocusOutline
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.AppearanceMode
import com.example.ui.theme.CategoryArchiveTint
import com.example.ui.theme.CategoryAudioTint
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppTopAppBar(
    activeDestination: AppDestination,
    browserState: BrowserUiState,
    preferences: UserPreferences,
    favorites: List<FavoriteFolder>,
    savedRootsCount: Int,
    recentLocationsCount: Int,
    activeQueueCount: Int,
    storageAccess: StorageAccessSnapshot,
    showOverflowMenu: Boolean,
    onSetShowOverflowMenu: (Boolean) -> Unit,
    onClearSelection: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,
    onUpdateSearchQuery: (String) -> Unit,
    onToggleSearch: (Boolean) -> Unit,
    onToggleFavoriteFolder: () -> Unit,
    onToggleViewMode: () -> Unit,
    onOpenSortSheet: () -> Unit,
    onNavigateMediaHub: () -> Unit,
    onNavigateCleanTools: () -> Unit,
    onNavigateSettings: () -> Unit,
    onOpenAppearanceSheet: () -> Unit,
    onToggleShowHiddenFiles: () -> Unit,
    onOpenSavedMountsSheet: () -> Unit,
    onOpenTransferQueueSheet: () -> Unit,
    onOpenRecursiveSearch: () -> Unit,
    onOpenDuplicateFinder: () -> Unit,
    onOpenRecentLocationsSheet: () -> Unit,
    onOpenStorageAccessDialog: () -> Unit,
    onOpenOtgHealthCheck: () -> Unit = {},
    onToggleAppMode: () -> Unit = {},
    onSelectAppearanceMode: (AppearanceMode) -> Unit = {}
) {
    val glass = LocalCyberGlass.current
    val isAdvancedMode = preferences.appMode == AppMode.ADVANCED
    var showMoreToolsSubmenu by remember(showOverflowMenu) { mutableStateOf(false) }

    if (browserState.isMultiSelectActive && activeDestination == AppDestination.BROWSER) {
        TopAppBar(
            title = {
                Text(
                    text = "${browserState.selectedUris.size} SELECTED",
                    style = TelemetryMonoSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            },
            navigationIcon = {
                IconButton(
                    onClick = onClearSelection,
                    modifier = Modifier
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("close_multiselect_button")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Exit multi-select")
                }
            },
            actions = {
                IconButton(
                    onClick = onToggleSelectAll,
                    modifier = Modifier
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("select_all_button")
                ) {
                    Icon(CyberIcons.SelectAllBox, contentDescription = "Select all")
                }
                IconButton(
                    onClick = onInvertSelection,
                    modifier = Modifier
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("invert_selection_button")
                ) {
                    Icon(CyberIcons.InvertSelection, contentDescription = "Invert selection")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = glass.glassSurfaceElevated
            )
        )
    } else {
        TopAppBar(
            title = {
                if (browserState.isSearchActive && activeDestination == AppDestination.BROWSER) {
                    OutlinedTextField(
                        value = browserState.searchQuery,
                        onValueChange = onUpdateSearchQuery,
                        placeholder = { Text("Search current folder…", maxLines = 1) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("top_search_input")
                    )
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = CyberIcons.Usb,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "BLADERUNNER // OTG",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (isAdvancedMode) "ADVANCED • FULL SUITE • OTG" else "FILES • MEDIA • OFFICE • OTG",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            },
            actions = {
                if (activeDestination == AppDestination.BROWSER) {
                    if (browserState.breadcrumbs.isNotEmpty() && !browserState.isSearchActive) {
                        val currentFolderUri = browserState.breadcrumbs.last().uri.toString()
                        val isFavorited = favorites.any { it.uriString == currentFolderUri }
                        IconButton(
                            onClick = onToggleFavoriteFolder,
                            modifier = Modifier
                                .tvFocusOutline(RoundedCornerShape(24.dp))
                                .testTag("toggle_favorite_folder_button")
                        ) {
                            Icon(
                                imageVector = CyberIcons.StarFilled,
                                contentDescription = if (isFavorited) "Remove folder from favorites" else "Pin folder to favorites",
                                tint = if (isFavorited) CategoryArchiveTint
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = { onToggleSearch(!browserState.isSearchActive) },
                        modifier = Modifier
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("toggle_search_button")
                    ) {
                        Icon(
                            imageVector = if (browserState.isSearchActive) Icons.Rounded.Close else Icons.Rounded.Search,
                            contentDescription = if (browserState.isSearchActive) "Close search" else "Search"
                        )
                    }
                    IconButton(
                        onClick = onToggleViewMode,
                        modifier = Modifier
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("toggle_view_mode_button")
                    ) {
                        Icon(
                            imageVector = if (preferences.viewMode == ViewMode.LIST) {
                                CyberIcons.GridView
                            } else {
                                Icons.AutoMirrored.Rounded.List
                            },
                            contentDescription = "Toggle list or grid view",
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    IconButton(
                        onClick = onOpenSortSheet,
                        modifier = Modifier
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("open_sort_button")
                    ) {
                        Icon(CyberIcons.SortLines, contentDescription = "Sort files", modifier = Modifier.size(22.dp))
                    }
                } else if (isAdvancedMode) {
                    // Quick header shortcuts for Music/Video Hub & Clean/Power Tools (Advanced Mode only)
                    IconButton(
                        onClick = onNavigateMediaHub,
                        modifier = Modifier
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("header_media_hub_button")
                    ) {
                        Icon(
                            imageVector = CyberIcons.AudioFile,
                            contentDescription = "Music & Video Player Hub",
                            tint = if (activeDestination == AppDestination.MEDIA_HUB) MaterialTheme.colorScheme.primary
                            else CategoryAudioTint,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    IconButton(
                        onClick = onNavigateCleanTools,
                        modifier = Modifier
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("header_clean_tools_button")
                    ) {
                        Icon(
                            imageVector = CyberIcons.SplitPane,
                            contentDescription = "Clean & Power Tools",
                            tint = if (activeDestination == AppDestination.CLEAN_TOOLS) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }

                if (!browserState.isSearchActive) {
                    androidx.compose.material3.Surface(
                        onClick = onToggleAppMode,
                        shape = RoundedCornerShape(10.dp),
                        color = if (isAdvancedMode) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (isAdvancedMode) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .tvFocusOutline(RoundedCornerShape(10.dp))
                            .testTag("top_bar_mode_toggle_pill")
                    ) {
                        Box(
                            modifier = Modifier
                                .height(34.dp)
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isAdvancedMode) "ADV" else "SIMPLE",
                                style = TelemetryMonoSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Box {
                    IconButton(
                        onClick = { onSetShowOverflowMenu(true) },
                        modifier = Modifier
                            .tvFocusOutline(RoundedCornerShape(24.dp))
                            .testTag("top_overflow_menu_button")
                    ) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { onSetShowOverflowMenu(false) }
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (isAdvancedMode) "Switch to Simple Mode" else "Switch to Advanced Mode",
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            },
                            onClick = {
                                onSetShowOverflowMenu(false)
                                onToggleAppMode()
                            },
                            modifier = Modifier.testTag("overflow_toggle_app_mode")
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (preferences.appearanceMode == AppearanceMode.SYSTEM) "✓ Theme: System Default"
                                    else "Theme: System Default"
                                )
                            },
                            onClick = {
                                onSetShowOverflowMenu(false)
                                onSelectAppearanceMode(AppearanceMode.SYSTEM)
                            },
                            modifier = Modifier.testTag("overflow_theme_system")
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (preferences.appearanceMode == AppearanceMode.LIGHT) "✓ Theme: Light"
                                    else "Theme: Light"
                                )
                            },
                            onClick = {
                                onSetShowOverflowMenu(false)
                                onSelectAppearanceMode(AppearanceMode.LIGHT)
                            },
                            modifier = Modifier.testTag("overflow_theme_light")
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (preferences.appearanceMode == AppearanceMode.DARK) "✓ Theme: Dark"
                                    else "Theme: Dark"
                                )
                            },
                            onClick = {
                                onSetShowOverflowMenu(false)
                                onSelectAppearanceMode(AppearanceMode.DARK)
                            },
                            modifier = Modifier.testTag("overflow_theme_dark")
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (preferences.showHiddenFiles) "✓ Show Hidden (.*) Files"
                                    else "Show Hidden (.*) Files"
                                )
                            },
                            onClick = {
                                onSetShowOverflowMenu(false)
                                onToggleShowHiddenFiles()
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (storageAccess.isAllFilesAccessSupported) "All Files Access (Android 11+)"
                                    else "Storage Permissions (Android 7–10)"
                                )
                            },
                            onClick = {
                                onSetShowOverflowMenu(false)
                                onOpenStorageAccessDialog()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Settings") },
                            onClick = {
                                onSetShowOverflowMenu(false)
                                onNavigateSettings()
                            },
                            modifier = Modifier.testTag("overflow_settings_item")
                        )
                        HorizontalDivider()
                        if (!isAdvancedMode) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (showMoreToolsSubmenu) "More Tools ▾" else "More Tools ▸",
                                        fontWeight = FontWeight.SemiBold
                                    )
                                },
                                onClick = { showMoreToolsSubmenu = !showMoreToolsSubmenu },
                                modifier = Modifier.testTag("overflow_more_tools_toggle")
                            )
                        }
                        if (isAdvancedMode || showMoreToolsSubmenu) {
                            DropdownMenuItem(
                                text = { Text("Music & Video Hub") },
                                onClick = {
                                    onSetShowOverflowMenu(false)
                                    onNavigateMediaHub()
                                },
                                modifier = Modifier.testTag("overflow_media_hub_item")
                            )
                            DropdownMenuItem(
                                text = { Text("Clean & Power Tools") },
                                onClick = {
                                    onSetShowOverflowMenu(false)
                                    onNavigateCleanTools()
                                },
                                modifier = Modifier.testTag("overflow_clean_tools_item")
                            )
                            DropdownMenuItem(
                                text = { Text("Saved Mounts ($savedRootsCount)") },
                                onClick = {
                                    onSetShowOverflowMenu(false)
                                    onOpenSavedMountsSheet()
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (activeQueueCount > 0) "Transfer Queue ($activeQueueCount active)"
                                        else "Transfer Queue & History"
                                    )
                                },
                                onClick = {
                                    onSetShowOverflowMenu(false)
                                    onOpenTransferQueueSheet()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Recursive Search…") },
                                onClick = {
                                    onSetShowOverflowMenu(false)
                                    onOpenRecursiveSearch()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Duplicate File Finder") },
                                onClick = {
                                    onSetShowOverflowMenu(false)
                                    onOpenDuplicateFinder()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Recent Locations ($recentLocationsCount)") },
                                onClick = {
                                    onSetShowOverflowMenu(false)
                                    onOpenRecentLocationsSheet()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("OTG Health Check") },
                                onClick = {
                                    onSetShowOverflowMenu(false)
                                    onOpenOtgHealthCheck()
                                },
                                modifier = Modifier.testTag("overflow_otg_health_check_item")
                            )
                            DropdownMenuItem(
                                text = { Text("Appearance & Accent Palettes…") },
                                onClick = {
                                    onSetShowOverflowMenu(false)
                                    onOpenAppearanceSheet()
                                }
                            )
                        }
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = glass.glassSurface
            )
        )
    }
}

@Composable
fun AppAdaptiveNavigationRail(
    activeDestination: AppDestination,
    activeTab: WorkspaceTab,
    isAdvancedMode: Boolean = false,
    onNavigateBrowse: () -> Unit,
    onNavigateStorage: () -> Unit,
    onNavigateUsbOtg: () -> Unit,
    onNavigateCloud: () -> Unit,
    onNavigateMediaHub: () -> Unit,
    onNavigateCleanTools: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    val glass = LocalCyberGlass.current
    val isBrowseSelected = activeDestination == AppDestination.HOME ||
        activeDestination == AppDestination.CATEGORY_BROWSER
    val isStorageSelected = activeDestination == AppDestination.BROWSER &&
        activeTab == WorkspaceTab.LOCAL_STORAGE
    val isUsbSelected = activeDestination == AppDestination.BROWSER &&
        activeTab == WorkspaceTab.OTG_DRIVE

    NavigationRail(
        containerColor = glass.glassSurfaceElevated,
        windowInsets = WindowInsets.safeDrawing
    ) {
        Spacer(Modifier.height(10.dp))
        NavigationRailItem(
            selected = isBrowseSelected,
            onClick = onNavigateBrowse,
            icon = { Icon(CyberIcons.HomeIcon, contentDescription = "Browse", modifier = Modifier.size(21.dp)) },
            label = { Text("Browse", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier
                .tvFocusOutline()
                .testTag("rail_tab_home")
        )
        NavigationRailItem(
            selected = isStorageSelected,
            onClick = onNavigateStorage,
            icon = { Icon(CyberIcons.PhoneStorage, contentDescription = "Storage", modifier = Modifier.size(21.dp)) },
            label = { Text("Storage", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier
                .tvFocusOutline()
                .testTag("rail_tab_storage")
        )
        NavigationRailItem(
            selected = isUsbSelected,
            onClick = onNavigateUsbOtg,
            icon = { Icon(CyberIcons.Usb, contentDescription = "USB OTG", modifier = Modifier.size(21.dp)) },
            label = { Text("USB OTG", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier
                .tvFocusOutline()
                .testTag("rail_tab_usb")
        )
        NavigationRailItem(
            selected = activeDestination == AppDestination.MEDIA_HUB,
            onClick = onNavigateMediaHub,
            icon = { Icon(CyberIcons.AudioFile, contentDescription = "Video & Music Player", modifier = Modifier.size(21.dp)) },
            label = { Text("Media", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier
                .tvFocusOutline()
                .testTag("rail_tab_media")
        )
        NavigationRailItem(
            selected = activeDestination == AppDestination.CLEAN_TOOLS,
            onClick = onNavigateCleanTools,
            icon = { Icon(CyberIcons.SplitPane, contentDescription = "Super Tools & Office", modifier = Modifier.size(21.dp)) },
            label = { Text("Tools", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier
                .tvFocusOutline()
                .testTag("rail_tab_tools")
        )
        if (isAdvancedMode) {
            NavigationRailItem(
                selected = activeDestination == AppDestination.CLOUD_OTHER,
                onClick = onNavigateCloud,
                icon = { Icon(CyberIcons.CloudDrive, contentDescription = "Cloud & Other", modifier = Modifier.size(21.dp)) },
                label = { Text("Cloud", style = MaterialTheme.typography.labelMedium) },
                modifier = Modifier
                    .tvFocusOutline()
                    .testTag("rail_tab_cloud")
            )
        }
        NavigationRailItem(
            selected = activeDestination == AppDestination.SETTINGS,
            onClick = onNavigateSettings,
            icon = { Icon(CyberIcons.Palette, contentDescription = "Settings", modifier = Modifier.size(21.dp)) },
            label = { Text("Settings", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier
                .tvFocusOutline()
                .testTag("rail_tab_settings")
        )
    }
}

@Composable
fun AppAdaptiveNavigationBar(
    activeDestination: AppDestination,
    activeTab: WorkspaceTab,
    isAdvancedMode: Boolean = false,
    onNavigateBrowse: () -> Unit,
    onNavigateStorage: () -> Unit,
    onNavigateUsbOtg: () -> Unit,
    onNavigateMediaHub: () -> Unit,
    onNavigateCleanTools: () -> Unit
) {
    val glass = LocalCyberGlass.current
    val isBrowseSelected = activeDestination == AppDestination.HOME ||
        activeDestination == AppDestination.CATEGORY_BROWSER
    val isStorageSelected = activeDestination == AppDestination.BROWSER &&
        activeTab == WorkspaceTab.LOCAL_STORAGE
    val isUsbSelected = activeDestination == AppDestination.BROWSER &&
        activeTab == WorkspaceTab.OTG_DRIVE

    NavigationBar(
        containerColor = glass.glassSurfaceElevated,
        windowInsets = WindowInsets.navigationBars
    ) {
        NavigationBarItem(
            selected = isBrowseSelected,
            onClick = onNavigateBrowse,
            icon = { Icon(CyberIcons.HomeIcon, contentDescription = "Browse", modifier = Modifier.size(21.dp)) },
            label = { Text("Browse", style = MaterialTheme.typography.labelSmall, maxLines = 1) },
            modifier = Modifier
                .tvFocusOutline()
                .testTag("nav_tab_home")
        )
        NavigationBarItem(
            selected = isStorageSelected,
            onClick = onNavigateStorage,
            icon = { Icon(CyberIcons.PhoneStorage, contentDescription = "Internal Storage", modifier = Modifier.size(21.dp)) },
            label = { Text("Storage", style = MaterialTheme.typography.labelSmall, maxLines = 1) },
            modifier = Modifier
                .tvFocusOutline()
                .testTag("nav_tab_storage")
        )
        NavigationBarItem(
            selected = isUsbSelected,
            onClick = onNavigateUsbOtg,
            icon = { Icon(CyberIcons.Usb, contentDescription = "Connected USB OTG", modifier = Modifier.size(21.dp)) },
            label = { Text("USB OTG", style = MaterialTheme.typography.labelSmall, maxLines = 1) },
            modifier = Modifier
                .tvFocusOutline()
                .testTag("nav_tab_usb")
        )
        NavigationBarItem(
            selected = activeDestination == AppDestination.MEDIA_HUB,
            onClick = onNavigateMediaHub,
            icon = { Icon(CyberIcons.VideoFile, contentDescription = "Video & Music Player", modifier = Modifier.size(21.dp)) },
            label = { Text("Media", style = MaterialTheme.typography.labelSmall, maxLines = 1) },
            modifier = Modifier
                .tvFocusOutline()
                .testTag("nav_tab_media")
        )
        NavigationBarItem(
            selected = activeDestination == AppDestination.CLEAN_TOOLS ||
                (isAdvancedMode && activeDestination == AppDestination.DUAL_PANE),
            onClick = onNavigateCleanTools,
            icon = { Icon(CyberIcons.SplitPane, contentDescription = "Super Tools & Office", modifier = Modifier.size(21.dp)) },
            label = { Text("Tools", style = MaterialTheme.typography.labelSmall, maxLines = 1) },
            modifier = Modifier
                .tvFocusOutline()
                .testTag("nav_tab_tools")
        )
    }
}

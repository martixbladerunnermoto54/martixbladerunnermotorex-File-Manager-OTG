package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.transfer.ConflictPolicy
import com.example.data.transfer.InterruptedTransferCheckpoint
import com.example.data.transfer.TransferHistoryEntry
import com.example.data.transfer.TransferRecoveryStore
import com.example.ui.theme.AppearanceMode
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.bladerunnerPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "bladerunner_otg_prefs"
)

enum class SortField(val label: String) {
    NAME("Name"),
    SIZE("Size"),
    DATE_MODIFIED("Date"),
    TYPE("Type"),
    EXTENSION("Extension")
}

enum class SortDirection(val label: String) {
    ASC("Ascending"),
    DESC("Descending")
}

enum class ViewMode(val label: String) {
    LIST("List"),
    GRID("Grid")
}

enum class AppMode(val label: String, val subtitle: String) {
    SIMPLE("Simple Mode", "Familiar home dashboard, clean actions & easy browsing"),
    ADVANCED("Advanced Mode", "Dual-pane tools, checksums, diagnostics & batch workflows")
}

data class AppModeCapabilities(
    val showDualPaneNavigation: Boolean,
    val showPowerFileUtilities: Boolean,
    val showUsbBusDiagnostics: Boolean
) {
    companion object {
        fun forMode(mode: AppMode): AppModeCapabilities = when (mode) {
            AppMode.SIMPLE -> AppModeCapabilities(
                showDualPaneNavigation = false,
                showPowerFileUtilities = false,
                showUsbBusDiagnostics = false
            )
            AppMode.ADVANCED -> AppModeCapabilities(
                showDualPaneNavigation = true,
                showPowerFileUtilities = true,
                showUsbBusDiagnostics = true
            )
        }
    }
}

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.MATRIX_DARK,
    val appearanceMode: AppearanceMode = AppearanceMode.DARK,
    val appMode: AppMode = AppMode.ADVANCED,
    val viewMode: ViewMode = ViewMode.LIST,
    val sortField: SortField = SortField.NAME,
    val sortDirection: SortDirection = SortDirection.ASC,
    val foldersFirst: Boolean = true,
    val showHiddenFiles: Boolean = false,
    val savedOtgTreeUris: Set<String> = emptySet(),
    val savedLocalTreeUris: Set<String> = emptySet(),
    val favoriteFolderEntries: Set<String> = emptySet(), // Encoded as "label|uriString"
    val recentLocationsRaw: String = "",
    val verifyTransfersSha256: Boolean = false,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.ASK_EVERY_TIME,
    val transferHistoryRaw: String = "",
    val activeTransferCheckpointRaw: String = ""
)

class AppPreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val APPEARANCE_MODE = stringPreferencesKey("appearance_mode")
        val APP_MODE = stringPreferencesKey("app_mode")
        val VIEW_MODE = stringPreferencesKey("view_mode")
        val SORT_FIELD = stringPreferencesKey("sort_field")
        val SORT_DIRECTION = stringPreferencesKey("sort_direction")
        val FOLDERS_FIRST = booleanPreferencesKey("folders_first")
        val SHOW_HIDDEN = booleanPreferencesKey("show_hidden_files")
        val SAVED_OTG_URIS = stringSetPreferencesKey("saved_otg_tree_uris")
        val SAVED_LOCAL_URIS = stringSetPreferencesKey("saved_local_tree_uris")
        val FAVORITE_FOLDERS = stringSetPreferencesKey("favorite_folder_entries")
        val RECENT_LOCATIONS = stringPreferencesKey("recent_locations_history")
        val VERIFY_TRANSFERS_SHA256 = booleanPreferencesKey("verify_transfers_sha256")
        val CONFLICT_POLICY = stringPreferencesKey("transfer_conflict_policy")
        val TRANSFER_HISTORY = stringPreferencesKey("transfer_history_log")
        val ACTIVE_TRANSFER_CHECKPOINT = stringPreferencesKey("active_transfer_checkpoint")
    }

    val preferencesFlow: Flow<UserPreferences> = context.bladerunnerPrefsDataStore.data.map { prefs ->
        UserPreferences(
            themeMode = ThemeMode.fromKey(prefs[Keys.THEME_MODE]),
            appearanceMode = prefs[Keys.APPEARANCE_MODE]?.let { AppearanceMode.fromKey(it) } ?: AppearanceMode.DARK,
            appMode = prefs[Keys.APP_MODE]
                ?.let { name -> AppMode.entries.firstOrNull { it.name == name } }
                ?: AppMode.ADVANCED,
            viewMode = prefs[Keys.VIEW_MODE]
                ?.let { name -> ViewMode.entries.firstOrNull { it.name == name } }
                ?: ViewMode.LIST,
            sortField = prefs[Keys.SORT_FIELD]
                ?.let { name -> SortField.entries.firstOrNull { it.name == name } }
                ?: SortField.NAME,
            sortDirection = prefs[Keys.SORT_DIRECTION]
                ?.let { name -> SortDirection.entries.firstOrNull { it.name == name } }
                ?: SortDirection.ASC,
            foldersFirst = prefs[Keys.FOLDERS_FIRST] ?: true,
            showHiddenFiles = prefs[Keys.SHOW_HIDDEN] ?: false,
            savedOtgTreeUris = prefs[Keys.SAVED_OTG_URIS] ?: emptySet(),
            savedLocalTreeUris = prefs[Keys.SAVED_LOCAL_URIS] ?: emptySet(),
            favoriteFolderEntries = prefs[Keys.FAVORITE_FOLDERS] ?: emptySet(),
            recentLocationsRaw = prefs[Keys.RECENT_LOCATIONS] ?: "",
            verifyTransfersSha256 = prefs[Keys.VERIFY_TRANSFERS_SHA256] ?: false,
            conflictPolicy = prefs[Keys.CONFLICT_POLICY]
                ?.let { name -> ConflictPolicy.entries.firstOrNull { it.name == name } }
                ?: ConflictPolicy.ASK_EVERY_TIME,
            transferHistoryRaw = prefs[Keys.TRANSFER_HISTORY] ?: "",
            activeTransferCheckpointRaw = prefs[Keys.ACTIVE_TRANSFER_CHECKPOINT] ?: ""
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.THEME_MODE] = mode.storageKey }
    }

    suspend fun setAppearanceMode(mode: AppearanceMode) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.APPEARANCE_MODE] = mode.storageKey }
    }

    suspend fun setAppMode(mode: AppMode) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.APP_MODE] = mode.name }
    }

    suspend fun setViewMode(mode: ViewMode) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.VIEW_MODE] = mode.name }
    }

    suspend fun setSortConfig(field: SortField, direction: SortDirection, foldersFirst: Boolean) {
        context.bladerunnerPrefsDataStore.edit {
            it[Keys.SORT_FIELD] = field.name
            it[Keys.SORT_DIRECTION] = direction.name
            it[Keys.FOLDERS_FIRST] = foldersFirst
        }
    }

    suspend fun setShowHiddenFiles(show: Boolean) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.SHOW_HIDDEN] = show }
    }

    suspend fun addSavedTreeUri(uriString: String, isOtgSlot: Boolean) {
        context.bladerunnerPrefsDataStore.edit { prefs ->
            val key = if (isOtgSlot) Keys.SAVED_OTG_URIS else Keys.SAVED_LOCAL_URIS
            prefs[key] = (prefs[key] ?: emptySet()) + uriString
        }
    }

    suspend fun removeSavedTreeUri(uriString: String, isOtgSlot: Boolean) {
        context.bladerunnerPrefsDataStore.edit { prefs ->
            val key = if (isOtgSlot) Keys.SAVED_OTG_URIS else Keys.SAVED_LOCAL_URIS
            prefs[key] = (prefs[key] ?: emptySet()) - uriString
        }
    }

    suspend fun toggleFavoriteFolder(label: String, uriString: String): Boolean {
        var added = false
        context.bladerunnerPrefsDataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITE_FOLDERS] ?: emptySet()
            val existing = current.firstOrNull { it.substringAfter('|', "") == uriString }
            if (existing != null) {
                prefs[Keys.FAVORITE_FOLDERS] = current - existing
                added = false
            } else {
                val safeLabel = label.replace('|', ' ').trim().ifEmpty { "Folder" }
                prefs[Keys.FAVORITE_FOLDERS] = current + "$safeLabel|$uriString"
                added = true
            }
        }
        return added
    }

    suspend fun recordRecentLocation(
        label: String,
        uriString: String,
        isRemovableUsb: Boolean,
        visitedAtMs: Long = System.currentTimeMillis()
    ) {
        context.bladerunnerPrefsDataStore.edit { prefs ->
            val existing = RecentLocationsTracker.deserialize(prefs[Keys.RECENT_LOCATIONS].orEmpty())
            val updated = RecentLocationsTracker.recordVisit(
                current = existing,
                label = label,
                uriString = uriString,
                isRemovableUsb = isRemovableUsb,
                visitedAtMs = visitedAtMs
            )
            prefs[Keys.RECENT_LOCATIONS] = RecentLocationsTracker.serialize(updated)
        }
    }

    suspend fun clearRecentLocations() {
        context.bladerunnerPrefsDataStore.edit { prefs ->
            prefs[Keys.RECENT_LOCATIONS] = ""
        }
    }

    suspend fun setVerifyTransfersSha256(enabled: Boolean) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.VERIFY_TRANSFERS_SHA256] = enabled }
    }

    suspend fun setConflictPolicy(policy: ConflictPolicy) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.CONFLICT_POLICY] = policy.name }
    }

    suspend fun recordTransferHistory(entry: TransferHistoryEntry) {
        context.bladerunnerPrefsDataStore.edit { prefs ->
            val existing = TransferRecoveryStore.deserialize(prefs[Keys.TRANSFER_HISTORY].orEmpty())
            val updated = TransferRecoveryStore.appendEntry(existing, entry)
            prefs[Keys.TRANSFER_HISTORY] = TransferRecoveryStore.serialize(updated)
        }
    }

    suspend fun clearTransferHistory() {
        context.bladerunnerPrefsDataStore.edit { prefs ->
            prefs[Keys.TRANSFER_HISTORY] = ""
        }
    }

    suspend fun setActiveTransferCheckpoint(checkpoint: InterruptedTransferCheckpoint?) {
        context.bladerunnerPrefsDataStore.edit { prefs ->
            prefs[Keys.ACTIVE_TRANSFER_CHECKPOINT] = TransferRecoveryStore.serializeCheckpoint(checkpoint)
        }
    }
}

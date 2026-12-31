package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.transfer.ConflictPolicy
import com.example.data.transfer.InterruptedTransferCheckpoint
import com.example.data.transfer.TransferHistoryEntry
import com.example.data.transfer.TransferRecoveryStore
import com.example.ui.theme.AnimationStyle
import com.example.ui.theme.AppearanceMode
import com.example.ui.theme.CornerStyle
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

enum class ListDensity(val label: String) {
    COMFORTABLE("Comfortable"),
    COMPACT("Compact")
}

enum class DecoderPreference(val label: String) {
    HARDWARE_WITH_FALLBACK("Hardware + External Fallback"),
    HARDWARE_ONLY("Hardware Only")
}

enum class EqualizerPreset(val label: String, val bandOffsetsMb: List<Short>) {
    FLAT("Flat", listOf(0, 0, 0, 0, 0)),
    BASS_BOOST("Bass Boost", listOf(500, 350, 0, 100, 150)),
    VOCAL("Vocal Clarity", listOf(-150, 100, 450, 300, 0)),
    ROCK("Rock", listOf(400, 200, -100, 250, 400)),
    POP("Pop", listOf(-100, 250, 350, 200, -100)),
    CLASSICAL("Classical", listOf(300, 150, -50, 200, 350))
}

enum class CsvDelimiterMode(val label: String, val delimiterChar: Char?) {
    AUTO("Auto-Detect", null),
    COMMA("Comma (,)", ','),
    SEMICOLON("Semicolon (;)", ';'),
    TAB("Tab (\\t)", '\t')
}

enum class PdfRenderQuality(val label: String, val scaleMultiplier: Float) {
    STANDARD("Standard (Fast)", 1.0f),
    HIGH("High (Crisp)", 1.6f)
}

enum class AppMode(val label: String, val subtitle: String) {
    SIMPLE("Simple Mode", "Familiar Google-Files home dashboard, clean actions & easy browsing"),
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

/**
 * Synchronous startup preference keys & pure-Kotlin codecs so frame 0 renders the persisted
 * Simple/Advanced mode and System/Light/Dark theme with zero launch flash.
 */
object StartupPreferencesCodec {
    const val PREFS_FILE_NAME = "bladerunner_startup_prefs"
    const val KEY_IS_ADVANCED_MODE = "is_advanced_mode"
    const val KEY_APP_THEME_MODE = "app_theme_mode"
    const val KEY_THEME_PALETTE = "theme_palette"
    const val KEY_DYNAMIC_COLOR = "dynamic_color_enabled"
    const val KEY_CUSTOM_PRIMARY_ARGB = "custom_primary_argb"
    const val KEY_CUSTOM_SECONDARY_ARGB = "custom_secondary_argb"
    const val KEY_GLASS_BLUR_INTENSITY = "glass_blur_intensity"
    const val KEY_CORNER_STYLE = "corner_style"
    const val KEY_ANIMATION_STYLE = "animation_style"

    const val THEME_SYSTEM = "system"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    fun appModeFromFlag(isAdvanced: Boolean): AppMode =
        if (isAdvanced) AppMode.ADVANCED else AppMode.SIMPLE

    fun isAdvancedFlag(mode: AppMode): Boolean =
        mode == AppMode.ADVANCED

    fun appearanceFromKey(raw: String?): AppearanceMode = when (raw?.trim()?.lowercase(java.util.Locale.US)) {
        THEME_LIGHT -> AppearanceMode.LIGHT
        THEME_DARK -> AppearanceMode.DARK
        else -> AppearanceMode.SYSTEM
    }

    fun themeKeyFromAppearance(mode: AppearanceMode): String = when (mode) {
        AppearanceMode.LIGHT -> THEME_LIGHT
        AppearanceMode.DARK -> THEME_DARK
        AppearanceMode.SYSTEM -> THEME_SYSTEM
    }
}

data class UserPreferences(
    // General & UI
    val themeMode: ThemeMode = ThemeMode.CLEAN_LIGHT,
    val appearanceMode: AppearanceMode = AppearanceMode.SYSTEM,
    val dynamicColorEnabled: Boolean = true,
    val customPrimaryArgb: Long = 0L,
    val customSecondaryArgb: Long = 0L,
    val glassBlurIntensity: Float = 0.72f,
    val cornerStyle: CornerStyle = CornerStyle.BALANCED,
    val animationStyle: AnimationStyle = AnimationStyle.SMOOTH,
    val appMode: AppMode = AppMode.SIMPLE,
    val viewMode: ViewMode = ViewMode.LIST,
    val gridColumns: Int = 3,
    val listDensity: ListDensity = ListDensity.COMFORTABLE,
    val thumbnailCacheLimitMb: Int = 64,
    val sortField: SortField = SortField.NAME,
    val sortDirection: SortDirection = SortDirection.ASC,
    val foldersFirst: Boolean = true,
    val showHiddenFiles: Boolean = false,
    // Storage & File Operations
    val savedOtgTreeUris: Set<String> = emptySet(),
    val savedLocalTreeUris: Set<String> = emptySet(),
    val savedCloudTreeUris: Set<String> = emptySet(),
    val customPlaylistsRaw: String = "",
    val favoriteFolderEntries: Set<String> = emptySet(), // Encoded as "label|uriString"
    val recentLocationsRaw: String = "",
    val verifyTransfersSha256: Boolean = false,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.ASK_EVERY_TIME,
    val queueConcurrency: Int = 2,
    val archiveAutoOpen: Boolean = true,
    val recycleBinEnabled: Boolean = true,
    val shizukuAssistEnabled: Boolean = false,
    val transferHistoryRaw: String = "",
    val activeTransferCheckpointRaw: String = "",
    // Video & Audio Engine
    val useBuiltInMediaPlayers: Boolean = true,
    val preferredDecoderMode: DecoderPreference = DecoderPreference.HARDWARE_WITH_FALLBACK,
    val defaultPlaybackSpeed: Float = 1.0f,
    val doubleTapSeekSeconds: Int = 10,
    val subtitleEncoding: String = "UTF-8",
    val subtitleFontScale: Float = 1.0f,
    val audioGaplessEnabled: Boolean = true,
    val equalizerPreset: EqualizerPreset = EqualizerPreset.FLAT,
    // Office & Editor
    val defaultTextEncoding: String = "UTF-8",
    val editorWordWrap: Boolean = true,
    val editorFontSizeSp: Int = 14,
    val csvDelimiterMode: CsvDelimiterMode = CsvDelimiterMode.AUTO,
    val pdfRenderQuality: PdfRenderQuality = PdfRenderQuality.STANDARD,
    val officeNightInvert: Boolean = false,
    // Security & Privacy
    val vaultPinHash: String = "",
    val vaultPinSalt: String = "",
    val vaultAutoLockSeconds: Int = 60,
    val vaultBiometricEnabled: Boolean = false,
    // Updates & GitHub Repository Hub (100% offline browser launch, zero INTERNET permission)
    val githubUpdateRepoUrl: String = ""
)

class AppPreferencesRepository(private val context: Context) {

    private val startupPrefs by lazy {
        context.applicationContext.getSharedPreferences(
            StartupPreferencesCodec.PREFS_FILE_NAME,
            Context.MODE_PRIVATE
        )
    }

    /**
     * Reads `is_advanced_mode` (default `false` -> Simple Mode) and `app_theme_mode` (default `"system"`)
     * synchronously before the first Compose frame so launch never flashes Advanced Mode or wrong theme.
     */
    fun readInitialStartupPreferences(): UserPreferences {
        val isAdvanced = startupPrefs.getBoolean(StartupPreferencesCodec.KEY_IS_ADVANCED_MODE, false)
        val rawThemeMode = startupPrefs.getString(
            StartupPreferencesCodec.KEY_APP_THEME_MODE,
            StartupPreferencesCodec.THEME_SYSTEM
        )
        val paletteKey = startupPrefs.getString(
            StartupPreferencesCodec.KEY_THEME_PALETTE,
            ThemeMode.CLEAN_LIGHT.storageKey
        )
        val dynamicColor = startupPrefs.getBoolean(StartupPreferencesCodec.KEY_DYNAMIC_COLOR, true)
        val customPrimary = startupPrefs.getLong(StartupPreferencesCodec.KEY_CUSTOM_PRIMARY_ARGB, 0L)
        val customSecondary = startupPrefs.getLong(StartupPreferencesCodec.KEY_CUSTOM_SECONDARY_ARGB, 0L)
        val glassBlur = startupPrefs.getFloat(StartupPreferencesCodec.KEY_GLASS_BLUR_INTENSITY, 0.72f).coerceIn(0f, 1f)
        val cornerKey = startupPrefs.getString(StartupPreferencesCodec.KEY_CORNER_STYLE, CornerStyle.BALANCED.storageKey)
        val animKey = startupPrefs.getString(StartupPreferencesCodec.KEY_ANIMATION_STYLE, AnimationStyle.SMOOTH.storageKey)
        return UserPreferences(
            themeMode = ThemeMode.fromKey(paletteKey),
            appearanceMode = StartupPreferencesCodec.appearanceFromKey(rawThemeMode),
            dynamicColorEnabled = dynamicColor,
            customPrimaryArgb = customPrimary,
            customSecondaryArgb = customSecondary,
            glassBlurIntensity = glassBlur,
            cornerStyle = CornerStyle.fromKey(cornerKey),
            animationStyle = AnimationStyle.fromKey(animKey),
            appMode = StartupPreferencesCodec.appModeFromFlag(isAdvanced)
        )
    }

    fun persistAppModeSync(mode: AppMode) {
        startupPrefs.edit()
            .putBoolean(StartupPreferencesCodec.KEY_IS_ADVANCED_MODE, StartupPreferencesCodec.isAdvancedFlag(mode))
            .apply()
    }

    fun persistAppearanceModeSync(mode: AppearanceMode) {
        startupPrefs.edit()
            .putString(StartupPreferencesCodec.KEY_APP_THEME_MODE, StartupPreferencesCodec.themeKeyFromAppearance(mode))
            .apply()
    }

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val APPEARANCE_MODE = stringPreferencesKey("app_theme_mode")
        val LEGACY_APPEARANCE_MODE = stringPreferencesKey("appearance_mode")
        val DYNAMIC_COLOR_ENABLED = booleanPreferencesKey("dynamic_color_enabled")
        val IS_ADVANCED_MODE = booleanPreferencesKey("is_advanced_mode")
        val APP_MODE = stringPreferencesKey("app_mode")
        val VIEW_MODE = stringPreferencesKey("view_mode")
        val GRID_COLUMNS = intPreferencesKey("grid_columns")
        val LIST_DENSITY = stringPreferencesKey("list_density")
        val THUMBNAIL_CACHE_MB = intPreferencesKey("thumbnail_cache_mb")
        val SORT_FIELD = stringPreferencesKey("sort_field")
        val SORT_DIRECTION = stringPreferencesKey("sort_direction")
        val FOLDERS_FIRST = booleanPreferencesKey("folders_first")
        val SHOW_HIDDEN = booleanPreferencesKey("show_hidden_files")
        val SAVED_OTG_URIS = stringSetPreferencesKey("saved_otg_tree_uris")
        val SAVED_LOCAL_URIS = stringSetPreferencesKey("saved_local_tree_uris")
        val SAVED_CLOUD_URIS = stringSetPreferencesKey("saved_cloud_tree_uris")
        val CUSTOM_PLAYLISTS_RAW = stringPreferencesKey("custom_playlists_raw")
        val FAVORITE_FOLDERS = stringSetPreferencesKey("favorite_folder_entries")
        val RECENT_LOCATIONS = stringPreferencesKey("recent_locations_history")
        val VERIFY_TRANSFERS_SHA256 = booleanPreferencesKey("verify_transfers_sha256")
        val CONFLICT_POLICY = stringPreferencesKey("transfer_conflict_policy")
        val QUEUE_CONCURRENCY = intPreferencesKey("queue_concurrency")
        val ARCHIVE_AUTO_OPEN = booleanPreferencesKey("archive_auto_open")
        val RECYCLE_BIN_ENABLED = booleanPreferencesKey("recycle_bin_enabled")
        val SHIZUKU_ASSIST_ENABLED = booleanPreferencesKey("shizuku_assist_enabled")
        val TRANSFER_HISTORY = stringPreferencesKey("transfer_history_log")
        val ACTIVE_TRANSFER_CHECKPOINT = stringPreferencesKey("active_transfer_checkpoint")
        val USE_BUILT_IN_MEDIA = booleanPreferencesKey("use_built_in_media_players")
        val DECODER_MODE = stringPreferencesKey("preferred_decoder_mode")
        val DEFAULT_PLAYBACK_SPEED = floatPreferencesKey("default_playback_speed")
        val DOUBLE_TAP_SEEK_SEC = intPreferencesKey("double_tap_seek_seconds")
        val SUBTITLE_ENCODING = stringPreferencesKey("subtitle_encoding")
        val SUBTITLE_FONT_SCALE = floatPreferencesKey("subtitle_font_scale")
        val AUDIO_GAPLESS = booleanPreferencesKey("audio_gapless_enabled")
        val EQUALIZER_PRESET = stringPreferencesKey("equalizer_preset")
        val DEFAULT_TEXT_ENCODING = stringPreferencesKey("default_text_encoding")
        val EDITOR_WORD_WRAP = booleanPreferencesKey("editor_word_wrap")
        val EDITOR_FONT_SIZE_SP = intPreferencesKey("editor_font_size_sp")
        val CSV_DELIMITER_MODE = stringPreferencesKey("csv_delimiter_mode")
        val PDF_RENDER_QUALITY = stringPreferencesKey("pdf_render_quality")
        val OFFICE_NIGHT_INVERT = booleanPreferencesKey("office_night_invert")
        val VAULT_PIN_HASH = stringPreferencesKey("vault_pin_hash")
        val VAULT_PIN_SALT = stringPreferencesKey("vault_pin_salt")
        val VAULT_AUTO_LOCK_SEC = intPreferencesKey("vault_auto_lock_seconds")
        val VAULT_BIOMETRIC_ENABLED = booleanPreferencesKey("vault_biometric_enabled")
        val CUSTOM_PRIMARY_ARGB = longPreferencesKey("custom_primary_argb")
        val CUSTOM_SECONDARY_ARGB = longPreferencesKey("custom_secondary_argb")
        val GLASS_BLUR_INTENSITY = floatPreferencesKey("glass_blur_intensity")
        val CORNER_STYLE = stringPreferencesKey("corner_style")
        val ANIMATION_STYLE = stringPreferencesKey("animation_style")
        val GITHUB_UPDATE_REPO_URL = stringPreferencesKey("github_update_repo_url")
    }

    val preferencesFlow: Flow<UserPreferences> = context.bladerunnerPrefsDataStore.data.map { prefs ->
        val resolvedThemeMode = prefs[Keys.THEME_MODE]?.let { ThemeMode.fromKey(it) } ?: ThemeMode.CLEAN_LIGHT
        val resolvedAppearance = (prefs[Keys.APPEARANCE_MODE] ?: prefs[Keys.LEGACY_APPEARANCE_MODE])
            ?.let { StartupPreferencesCodec.appearanceFromKey(it) }
            ?: StartupPreferencesCodec.appearanceFromKey(
                startupPrefs.getString(StartupPreferencesCodec.KEY_APP_THEME_MODE, StartupPreferencesCodec.THEME_SYSTEM)
            )
        val resolvedAppMode = when {
            prefs.contains(Keys.IS_ADVANCED_MODE) ->
                StartupPreferencesCodec.appModeFromFlag(prefs[Keys.IS_ADVANCED_MODE] == true)
            prefs[Keys.APP_MODE] != null ->
                AppMode.entries.firstOrNull { it.name == prefs[Keys.APP_MODE] } ?: AppMode.SIMPLE
            else ->
                StartupPreferencesCodec.appModeFromFlag(
                    startupPrefs.getBoolean(StartupPreferencesCodec.KEY_IS_ADVANCED_MODE, false)
                )
        }
        UserPreferences(
            themeMode = resolvedThemeMode,
            appearanceMode = resolvedAppearance,
            dynamicColorEnabled = prefs[Keys.DYNAMIC_COLOR_ENABLED] ?: true,
            customPrimaryArgb = prefs[Keys.CUSTOM_PRIMARY_ARGB] ?: 0L,
            customSecondaryArgb = prefs[Keys.CUSTOM_SECONDARY_ARGB] ?: 0L,
            glassBlurIntensity = (prefs[Keys.GLASS_BLUR_INTENSITY] ?: 0.72f).coerceIn(0f, 1f),
            cornerStyle = CornerStyle.fromKey(prefs[Keys.CORNER_STYLE]),
            animationStyle = AnimationStyle.fromKey(prefs[Keys.ANIMATION_STYLE]),
            appMode = resolvedAppMode,
            viewMode = prefs[Keys.VIEW_MODE]
                ?.let { name -> ViewMode.entries.firstOrNull { it.name == name } }
                ?: ViewMode.LIST,
            gridColumns = (prefs[Keys.GRID_COLUMNS] ?: 3).coerceIn(2, 4),
            listDensity = prefs[Keys.LIST_DENSITY]
                ?.let { name -> ListDensity.entries.firstOrNull { it.name == name } }
                ?: ListDensity.COMFORTABLE,
            thumbnailCacheLimitMb = (prefs[Keys.THUMBNAIL_CACHE_MB] ?: 64).coerceIn(16, 256),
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
            savedCloudTreeUris = prefs[Keys.SAVED_CLOUD_URIS] ?: emptySet(),
            customPlaylistsRaw = prefs[Keys.CUSTOM_PLAYLISTS_RAW] ?: "",
            favoriteFolderEntries = prefs[Keys.FAVORITE_FOLDERS] ?: emptySet(),
            recentLocationsRaw = prefs[Keys.RECENT_LOCATIONS] ?: "",
            verifyTransfersSha256 = prefs[Keys.VERIFY_TRANSFERS_SHA256] ?: false,
            conflictPolicy = prefs[Keys.CONFLICT_POLICY]
                ?.let { name -> ConflictPolicy.entries.firstOrNull { it.name == name } }
                ?: ConflictPolicy.ASK_EVERY_TIME,
            queueConcurrency = (prefs[Keys.QUEUE_CONCURRENCY] ?: 2).coerceIn(1, 3),
            archiveAutoOpen = prefs[Keys.ARCHIVE_AUTO_OPEN] ?: true,
            recycleBinEnabled = prefs[Keys.RECYCLE_BIN_ENABLED] ?: true,
            shizukuAssistEnabled = prefs[Keys.SHIZUKU_ASSIST_ENABLED] ?: false,
            transferHistoryRaw = prefs[Keys.TRANSFER_HISTORY] ?: "",
            activeTransferCheckpointRaw = prefs[Keys.ACTIVE_TRANSFER_CHECKPOINT] ?: "",
            useBuiltInMediaPlayers = prefs[Keys.USE_BUILT_IN_MEDIA] ?: true,
            preferredDecoderMode = prefs[Keys.DECODER_MODE]
                ?.let { name -> DecoderPreference.entries.firstOrNull { it.name == name } }
                ?: DecoderPreference.HARDWARE_WITH_FALLBACK,
            defaultPlaybackSpeed = (prefs[Keys.DEFAULT_PLAYBACK_SPEED] ?: 1.0f).coerceIn(0.25f, 4.0f),
            doubleTapSeekSeconds = (prefs[Keys.DOUBLE_TAP_SEEK_SEC] ?: 10).coerceIn(5, 30),
            subtitleEncoding = prefs[Keys.SUBTITLE_ENCODING] ?: "UTF-8",
            subtitleFontScale = (prefs[Keys.SUBTITLE_FONT_SCALE] ?: 1.0f).coerceIn(0.8f, 1.6f),
            audioGaplessEnabled = prefs[Keys.AUDIO_GAPLESS] ?: true,
            equalizerPreset = prefs[Keys.EQUALIZER_PRESET]
                ?.let { name -> EqualizerPreset.entries.firstOrNull { it.name == name } }
                ?: EqualizerPreset.FLAT,
            defaultTextEncoding = prefs[Keys.DEFAULT_TEXT_ENCODING] ?: "UTF-8",
            editorWordWrap = prefs[Keys.EDITOR_WORD_WRAP] ?: true,
            editorFontSizeSp = (prefs[Keys.EDITOR_FONT_SIZE_SP] ?: 14).coerceIn(11, 22),
            csvDelimiterMode = prefs[Keys.CSV_DELIMITER_MODE]
                ?.let { name -> CsvDelimiterMode.entries.firstOrNull { it.name == name } }
                ?: CsvDelimiterMode.AUTO,
            pdfRenderQuality = prefs[Keys.PDF_RENDER_QUALITY]
                ?.let { name -> PdfRenderQuality.entries.firstOrNull { it.name == name } }
                ?: PdfRenderQuality.STANDARD,
            officeNightInvert = prefs[Keys.OFFICE_NIGHT_INVERT] ?: false,
            vaultPinHash = prefs[Keys.VAULT_PIN_HASH] ?: "",
            vaultPinSalt = prefs[Keys.VAULT_PIN_SALT] ?: "",
            vaultAutoLockSeconds = (prefs[Keys.VAULT_AUTO_LOCK_SEC] ?: 60).coerceIn(0, 600),
            vaultBiometricEnabled = prefs[Keys.VAULT_BIOMETRIC_ENABLED] ?: false,
            githubUpdateRepoUrl = prefs[Keys.GITHUB_UPDATE_REPO_URL].orEmpty()
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        startupPrefs.edit().putString(StartupPreferencesCodec.KEY_THEME_PALETTE, mode.storageKey).apply()
        context.bladerunnerPrefsDataStore.edit { it[Keys.THEME_MODE] = mode.storageKey }
    }

    suspend fun setAppearanceMode(mode: AppearanceMode) {
        val key = StartupPreferencesCodec.themeKeyFromAppearance(mode)
        persistAppearanceModeSync(mode)
        context.bladerunnerPrefsDataStore.edit {
            it[Keys.APPEARANCE_MODE] = key
            it[Keys.LEGACY_APPEARANCE_MODE] = key
        }
    }

    suspend fun setDynamicColorEnabled(enabled: Boolean) {
        startupPrefs.edit().putBoolean(StartupPreferencesCodec.KEY_DYNAMIC_COLOR, enabled).apply()
        context.bladerunnerPrefsDataStore.edit { it[Keys.DYNAMIC_COLOR_ENABLED] = enabled }
    }

    suspend fun setCustomThemeColors(primaryArgb: Long, secondaryArgb: Long) {
        startupPrefs.edit()
            .putLong(StartupPreferencesCodec.KEY_CUSTOM_PRIMARY_ARGB, primaryArgb)
            .putLong(StartupPreferencesCodec.KEY_CUSTOM_SECONDARY_ARGB, secondaryArgb)
            .apply()
        context.bladerunnerPrefsDataStore.edit {
            it[Keys.CUSTOM_PRIMARY_ARGB] = primaryArgb
            it[Keys.CUSTOM_SECONDARY_ARGB] = secondaryArgb
        }
    }

    suspend fun setGlassBlurIntensity(intensity: Float) {
        val clamped = intensity.coerceIn(0f, 1f)
        startupPrefs.edit().putFloat(StartupPreferencesCodec.KEY_GLASS_BLUR_INTENSITY, clamped).apply()
        context.bladerunnerPrefsDataStore.edit { it[Keys.GLASS_BLUR_INTENSITY] = clamped }
    }

    suspend fun setCornerStyle(style: CornerStyle) {
        startupPrefs.edit().putString(StartupPreferencesCodec.KEY_CORNER_STYLE, style.storageKey).apply()
        context.bladerunnerPrefsDataStore.edit { it[Keys.CORNER_STYLE] = style.storageKey }
    }

    suspend fun setAnimationStyle(style: AnimationStyle) {
        startupPrefs.edit().putString(StartupPreferencesCodec.KEY_ANIMATION_STYLE, style.storageKey).apply()
        context.bladerunnerPrefsDataStore.edit { it[Keys.ANIMATION_STYLE] = style.storageKey }
    }

    suspend fun setGithubUpdateRepoUrl(url: String) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.GITHUB_UPDATE_REPO_URL] = url.trim() }
    }

    suspend fun setAppMode(mode: AppMode) {
        val isAdv = StartupPreferencesCodec.isAdvancedFlag(mode)
        persistAppModeSync(mode)
        context.bladerunnerPrefsDataStore.edit {
            it[Keys.IS_ADVANCED_MODE] = isAdv
            it[Keys.APP_MODE] = mode.name
        }
    }

    suspend fun setViewMode(mode: ViewMode) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.VIEW_MODE] = mode.name }
    }

    suspend fun setGridColumns(columns: Int) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.GRID_COLUMNS] = columns.coerceIn(2, 4) }
    }

    suspend fun setListDensity(density: ListDensity) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.LIST_DENSITY] = density.name }
    }

    suspend fun setThumbnailCacheLimitMb(mb: Int) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.THUMBNAIL_CACHE_MB] = mb.coerceIn(16, 256) }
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

    suspend fun addSavedCloudTreeUri(uriString: String) {
        context.bladerunnerPrefsDataStore.edit { prefs ->
            prefs[Keys.SAVED_CLOUD_URIS] = (prefs[Keys.SAVED_CLOUD_URIS] ?: emptySet()) + uriString
        }
    }

    suspend fun removeSavedCloudTreeUri(uriString: String) {
        context.bladerunnerPrefsDataStore.edit { prefs ->
            prefs[Keys.SAVED_CLOUD_URIS] = (prefs[Keys.SAVED_CLOUD_URIS] ?: emptySet()) - uriString
        }
    }

    suspend fun setCustomPlaylistsRaw(rawJson: String) {
        context.bladerunnerPrefsDataStore.edit { prefs ->
            prefs[Keys.CUSTOM_PLAYLISTS_RAW] = rawJson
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

    suspend fun setQueueConcurrency(concurrency: Int) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.QUEUE_CONCURRENCY] = concurrency.coerceIn(1, 3) }
    }

    suspend fun setArchiveAutoOpen(autoOpen: Boolean) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.ARCHIVE_AUTO_OPEN] = autoOpen }
    }

    suspend fun setRecycleBinEnabled(enabled: Boolean) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.RECYCLE_BIN_ENABLED] = enabled }
    }

    suspend fun setShizukuAssistEnabled(enabled: Boolean) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.SHIZUKU_ASSIST_ENABLED] = enabled }
    }

    suspend fun setUseBuiltInMediaPlayers(enabled: Boolean) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.USE_BUILT_IN_MEDIA] = enabled }
    }

    suspend fun setPreferredDecoderMode(mode: DecoderPreference) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.DECODER_MODE] = mode.name }
    }

    suspend fun setDefaultPlaybackSpeed(speed: Float) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.DEFAULT_PLAYBACK_SPEED] = speed.coerceIn(0.25f, 4.0f) }
    }

    suspend fun setDoubleTapSeekSeconds(seconds: Int) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.DOUBLE_TAP_SEEK_SEC] = seconds.coerceIn(5, 30) }
    }

    suspend fun setSubtitleEncoding(encoding: String) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.SUBTITLE_ENCODING] = encoding }
    }

    suspend fun setSubtitleFontScale(scale: Float) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.SUBTITLE_FONT_SCALE] = scale.coerceIn(0.8f, 1.6f) }
    }

    suspend fun setAudioGaplessEnabled(enabled: Boolean) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.AUDIO_GAPLESS] = enabled }
    }

    suspend fun setEqualizerPreset(preset: EqualizerPreset) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.EQUALIZER_PRESET] = preset.name }
    }

    suspend fun setDefaultTextEncoding(encoding: String) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.DEFAULT_TEXT_ENCODING] = encoding }
    }

    suspend fun setEditorWordWrap(enabled: Boolean) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.EDITOR_WORD_WRAP] = enabled }
    }

    suspend fun setEditorFontSizeSp(sizeSp: Int) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.EDITOR_FONT_SIZE_SP] = sizeSp.coerceIn(11, 22) }
    }

    suspend fun setCsvDelimiterMode(mode: CsvDelimiterMode) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.CSV_DELIMITER_MODE] = mode.name }
    }

    suspend fun setPdfRenderQuality(quality: PdfRenderQuality) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.PDF_RENDER_QUALITY] = quality.name }
    }

    suspend fun setOfficeNightInvert(enabled: Boolean) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.OFFICE_NIGHT_INVERT] = enabled }
    }

    suspend fun setVaultPinCredentials(hash: String, salt: String) {
        context.bladerunnerPrefsDataStore.edit {
            it[Keys.VAULT_PIN_HASH] = hash
            it[Keys.VAULT_PIN_SALT] = salt
        }
    }

    suspend fun setVaultAutoLockSeconds(seconds: Int) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.VAULT_AUTO_LOCK_SEC] = seconds.coerceIn(0, 600) }
    }

    suspend fun setVaultBiometricEnabled(enabled: Boolean) {
        context.bladerunnerPrefsDataStore.edit { it[Keys.VAULT_BIOMETRIC_ENABLED] = enabled }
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

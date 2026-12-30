package com.example.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import androidx.core.content.edit
import com.example.ui.theme.AnimationStyle
import com.example.ui.theme.AppearanceMode
import com.example.ui.theme.CornerStyle
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppMode(val label: String) {
    SIMPLE("Simple Mode"),
    ADVANCED("Advanced Mode")
}

@Immutable
data class UserPreferences(
    val appMode: AppMode = AppMode.SIMPLE,
    val appearanceMode: AppearanceMode = AppearanceMode.SYSTEM,
    val themeMode: ThemeMode = ThemeMode.CLEAN_LIGHT,
    val customPrimaryArgb: Long = 0L,
    val customSecondaryArgb: Long = 0L,
    val glassBlurIntensity: Float = 0.72f,
    val cornerStyle: CornerStyle = CornerStyle.BALANCED,
    val animationStyle: AnimationStyle = AnimationStyle.SMOOTH,
    val showHiddenFiles: Boolean = false,
    // 4 independent Smart Archive Replacement switches
    val smartArchiveReplacement: Boolean = true,
    val replaceExistingArchiveAfterCompress: Boolean = true,
    val deleteSourceAfterExtract: Boolean = false,
    val preserveOriginalFiles: Boolean = true,
    val deleteSourceAfterCompress: Boolean = false,
    val verifyAfterArchiveOp: Boolean = true,
    // Offline-first master switch (defaults ON so zero network activity occurs until user opts in)
    val offlineOnlyMode: Boolean = true,
    val dualPaneEnabled: Boolean = false,
    val autoDetectUsb: Boolean = true,
    val fontScaleMultiplier: Float = 1.0f,
    val githubRepoUrl: String = "https://github.com/octocat/bladerunner-otg",
    val savedCloudRoots: List<SavedFolderRoot> = emptyList(),
    val bookmarks: List<SavedFolderRoot> = emptyList(),
    val recentPaths: List<String> = emptyList(),
    val playlistsJson: String = ""
)

object StartupPreferencesCodec {
    const val KEY_IS_ADVANCED_MODE = "is_advanced_mode"
    const val KEY_APP_THEME_MODE = "app_theme_mode"

    fun appModeFromFlag(isAdvanced: Boolean): AppMode =
        if (isAdvanced) AppMode.ADVANCED else AppMode.SIMPLE

    fun isAdvancedFlag(mode: AppMode): Boolean =
        mode == AppMode.ADVANCED

    fun appearanceFromKey(key: String?): AppearanceMode = when (key?.lowercase()?.trim()) {
        "light" -> AppearanceMode.LIGHT
        "dark" -> AppearanceMode.DARK
        else -> AppearanceMode.SYSTEM
    }

    fun themeKeyFromAppearance(mode: AppearanceMode): String = when (mode) {
        AppearanceMode.SYSTEM -> "system"
        AppearanceMode.LIGHT -> "light"
        AppearanceMode.DARK -> "dark"
    }
}

class AppPreferencesRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(loadInitial())
    val state: StateFlow<UserPreferences> = _state.asStateFlow()

    private fun loadInitial(): UserPreferences {
        val isAdv = prefs.getBoolean(StartupPreferencesCodec.KEY_IS_ADVANCED_MODE, false)
        val appearance = StartupPreferencesCodec.appearanceFromKey(
            prefs.getString(StartupPreferencesCodec.KEY_APP_THEME_MODE, "system")
        )
        val themeMode = ThemeMode.fromKey(prefs.getString(KEY_THEME_VARIANT, null))
        val corner = CornerStyle.fromKey(prefs.getString(KEY_CORNER_STYLE, null))
        val anim = AnimationStyle.fromKey(prefs.getString(KEY_ANIMATION_STYLE, null))
        val roots = parseSavedRoots(prefs.getString(KEY_CLOUD_ROOTS, "").orEmpty())
        val bookmarks = parseSavedRoots(prefs.getString(KEY_BOOKMARKS, "").orEmpty())
        val recent = prefs.getString(KEY_RECENT_PATHS, "").orEmpty()
            .lineSequence()
            .filter { it.isNotBlank() }
            .take(40)
            .toList()
        return UserPreferences(
            appMode = StartupPreferencesCodec.appModeFromFlag(isAdv),
            appearanceMode = appearance,
            themeMode = themeMode,
            customPrimaryArgb = prefs.getLong(KEY_CUSTOM_PRIMARY, 0L),
            customSecondaryArgb = prefs.getLong(KEY_CUSTOM_SECONDARY, 0L),
            glassBlurIntensity = prefs.getFloat(KEY_GLASS_BLUR, 0.72f).coerceIn(0f, 1f),
            cornerStyle = corner,
            animationStyle = anim,
            showHiddenFiles = prefs.getBoolean(KEY_SHOW_HIDDEN, false),
            smartArchiveReplacement = prefs.getBoolean(KEY_SMART_ARCHIVE_REPLACE, true),
            replaceExistingArchiveAfterCompress = prefs.getBoolean(KEY_REPLACE_EXISTING_ARCHIVE, true),
            deleteSourceAfterExtract = prefs.getBoolean(KEY_DELETE_AFTER_EXTRACT, false),
            preserveOriginalFiles = prefs.getBoolean(KEY_PRESERVE_ORIGINALS, true),
            deleteSourceAfterCompress = prefs.getBoolean(KEY_DELETE_AFTER_COMPRESS, false),
            verifyAfterArchiveOp = prefs.getBoolean(KEY_VERIFY_ARCHIVE_OP, true),
            offlineOnlyMode = prefs.getBoolean(KEY_OFFLINE_ONLY_MODE, true),
            dualPaneEnabled = prefs.getBoolean(KEY_DUAL_PANE_ENABLED, false),
            autoDetectUsb = prefs.getBoolean(KEY_AUTO_DETECT_USB, true),
            fontScaleMultiplier = prefs.getFloat(KEY_FONT_SCALE, 1.0f).coerceIn(0.85f, 1.35f),
            githubRepoUrl = prefs.getString(KEY_GITHUB_REPO, "https://github.com/octocat/bladerunner-otg").orEmpty(),
            savedCloudRoots = roots,
            bookmarks = bookmarks,
            recentPaths = recent,
            playlistsJson = prefs.getString(KEY_PLAYLISTS_JSON, "").orEmpty()
        )
    }

    fun update(transform: (UserPreferences) -> UserPreferences) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit {
            putBoolean(StartupPreferencesCodec.KEY_IS_ADVANCED_MODE, StartupPreferencesCodec.isAdvancedFlag(next.appMode))
            putString(StartupPreferencesCodec.KEY_APP_THEME_MODE, StartupPreferencesCodec.themeKeyFromAppearance(next.appearanceMode))
            putString(KEY_THEME_VARIANT, next.themeMode.storageKey)
            putLong(KEY_CUSTOM_PRIMARY, next.customPrimaryArgb)
            putLong(KEY_CUSTOM_SECONDARY, next.customSecondaryArgb)
            putFloat(KEY_GLASS_BLUR, next.glassBlurIntensity.coerceIn(0f, 1f))
            putString(KEY_CORNER_STYLE, next.cornerStyle.storageKey)
            putString(KEY_ANIMATION_STYLE, next.animationStyle.storageKey)
            putBoolean(KEY_SHOW_HIDDEN, next.showHiddenFiles)
            putBoolean(KEY_SMART_ARCHIVE_REPLACE, next.smartArchiveReplacement)
            putBoolean(KEY_REPLACE_EXISTING_ARCHIVE, next.replaceExistingArchiveAfterCompress)
            putBoolean(KEY_DELETE_AFTER_EXTRACT, next.deleteSourceAfterExtract)
            putBoolean(KEY_PRESERVE_ORIGINALS, next.preserveOriginalFiles)
            putBoolean(KEY_DELETE_AFTER_COMPRESS, next.deleteSourceAfterCompress)
            putBoolean(KEY_VERIFY_ARCHIVE_OP, next.verifyAfterArchiveOp)
            putBoolean(KEY_OFFLINE_ONLY_MODE, next.offlineOnlyMode)
            putBoolean(KEY_DUAL_PANE_ENABLED, next.dualPaneEnabled)
            putBoolean(KEY_AUTO_DETECT_USB, next.autoDetectUsb)
            putFloat(KEY_FONT_SCALE, next.fontScaleMultiplier.coerceIn(0.85f, 1.35f))
            putString(KEY_GITHUB_REPO, next.githubRepoUrl)
            putString(KEY_CLOUD_ROOTS, serializeSavedRoots(next.savedCloudRoots))
            putString(KEY_BOOKMARKS, serializeSavedRoots(next.bookmarks))
            putString(KEY_RECENT_PATHS, next.recentPaths.take(40).joinToString("\n"))
            putString(KEY_PLAYLISTS_JSON, next.playlistsJson)
        }
    }

    fun recordRecentPath(path: String) {
        if (path.isBlank()) return
        update { p ->
            val next = listOf(path) + p.recentPaths.filterNot { it == path }
            p.copy(recentPaths = next.take(40))
        }
    }

    private fun serializeSavedRoots(roots: List<SavedFolderRoot>): String =
        roots.joinToString("\n") { "${it.uriString}\t${it.displayName}\t${it.addedAtMs}" }

    private fun parseSavedRoots(raw: String): List<SavedFolderRoot> {
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 2 || parts[0].isBlank()) return@mapNotNull null
                SavedFolderRoot(
                    uriString = parts[0],
                    displayName = parts[1],
                    addedAtMs = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                )
            }.toList()
    }

    companion object {
        private const val PREFS_NAME = "bladerunner_otg_prefs"
        private const val KEY_THEME_VARIANT = "theme_variant"
        private const val KEY_CUSTOM_PRIMARY = "custom_primary_argb"
        private const val KEY_CUSTOM_SECONDARY = "custom_secondary_argb"
        private const val KEY_GLASS_BLUR = "glass_blur_intensity"
        private const val KEY_CORNER_STYLE = "corner_style"
        private const val KEY_ANIMATION_STYLE = "animation_style"
        private const val KEY_SHOW_HIDDEN = "show_hidden_files"
        private const val KEY_SMART_ARCHIVE_REPLACE = "smart_archive_replacement"
        private const val KEY_REPLACE_EXISTING_ARCHIVE = "replace_existing_archive_after_compress"
        private const val KEY_DELETE_AFTER_EXTRACT = "delete_source_after_extract"
        private const val KEY_PRESERVE_ORIGINALS = "preserve_original_files"
        private const val KEY_DELETE_AFTER_COMPRESS = "delete_source_after_compress"
        private const val KEY_VERIFY_ARCHIVE_OP = "verify_after_archive_op"
        private const val KEY_OFFLINE_ONLY_MODE = "offline_only_mode"
        private const val KEY_DUAL_PANE_ENABLED = "dual_pane_enabled"
        private const val KEY_AUTO_DETECT_USB = "auto_detect_usb"
        private const val KEY_FONT_SCALE = "font_scale_multiplier"
        private const val KEY_GITHUB_REPO = "github_repo_url"
        private const val KEY_CLOUD_ROOTS = "saved_cloud_roots"
        private const val KEY_BOOKMARKS = "saved_bookmarks"
        private const val KEY_RECENT_PATHS = "recent_paths"
        private const val KEY_PLAYLISTS_JSON = "custom_playlists_json"
    }
}

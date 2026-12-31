package com.example.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import com.example.BuildConfig
import com.example.data.analysis.PdfAndApkInspector
import com.example.data.AppMode
import com.example.data.CsvDelimiterMode
import com.example.data.DecoderPreference
import com.example.data.EqualizerPreset
import com.example.data.ListDensity
import com.example.data.PdfRenderQuality
import com.example.data.UserPreferences
import com.example.data.ViewMode
import com.example.data.compat.PlatformCompatSnapshot
import com.example.data.transfer.ConflictPolicy
import com.example.ui.components.tvFocusOutline
import com.example.ui.theme.AnimationStyle
import com.example.ui.theme.AppearanceMode
import com.example.ui.theme.CornerStyle
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall
import com.example.ui.theme.ThemeMode
import java.util.Locale

/**
 * Pure-Kotlin helper normalizing GitHub repository slugs (`owner/repo`) or URLs into a safe
 * HTTPS Releases link (100% offline-compliant: launched in user's browser via ACTION_VIEW).
 */
object GithubReleaseLinkHelper {
    const val DEFAULT_RELEASES_HOME = "https://github.com"

    fun normalizeReleasesUrl(rawInput: String): String {
        val trimmed = rawInput.trim().trimEnd('/')
        if (trimmed.isEmpty()) return DEFAULT_RELEASES_HOME
        val withScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> "https://" + trimmed.removePrefix("http://").removePrefix("HTTP://")
            trimmed.startsWith("github.com/", ignoreCase = true) -> "https://$trimmed"
            trimmed.contains("/") && !trimmed.contains(" ") -> "https://github.com/$trimmed"
            else -> return DEFAULT_RELEASES_HOME
        }
        return if (withScheme.endsWith("/releases", ignoreCase = true) || withScheme.contains("/releases/", ignoreCase = true)) {
            withScheme
        } else {
            "$withScheme/releases"
        }
    }
}

data class SuperSettingsCallbacks(
    val onSelectAppearanceMode: (AppearanceMode) -> Unit,
    val onSelectThemeMode: (ThemeMode) -> Unit,
    val onToggleDynamicColor: (Boolean) -> Unit,
    val onSelectCustomColors: (Long, Long) -> Unit = { _, _ -> },
    val onChangeGlassBlurIntensity: (Float) -> Unit = {},
    val onSelectCornerStyle: (CornerStyle) -> Unit = {},
    val onSelectAnimationStyle: (AnimationStyle) -> Unit = {},
    val onResetCustomTheme: () -> Unit = {},
    val onSaveGithubRepoUrl: (String) -> Unit = {},
    val onSelectAppMode: (AppMode) -> Unit,
    val onSelectViewMode: (ViewMode) -> Unit,
    val onSelectGridColumns: (Int) -> Unit,
    val onSelectListDensity: (ListDensity) -> Unit,
    val onToggleShowHidden: () -> Unit,
    val onSelectThumbnailCacheMb: (Int) -> Unit,
    val onClearThumbnailCache: () -> Unit,
    val onSelectConflictPolicy: (ConflictPolicy) -> Unit,
    val onSelectQueueConcurrency: (Int) -> Unit,
    val onToggleArchiveAutoOpen: (Boolean) -> Unit,
    val onToggleRecycleBin: (Boolean) -> Unit,
    val onToggleVerifySha256: (Boolean) -> Unit,
    val onToggleShizukuAssist: (Boolean) -> Unit,
    val onToggleBuiltInMediaPlayers: (Boolean) -> Unit,
    val onSelectDecoderMode: (DecoderPreference) -> Unit,
    val onSelectDefaultSpeed: (Float) -> Unit,
    val onSelectDoubleTapSeek: (Int) -> Unit,
    val onSelectSubtitleEncoding: (String) -> Unit,
    val onSelectSubtitleFontScale: (Float) -> Unit,
    val onToggleAudioGapless: (Boolean) -> Unit,
    val onSelectEqualizerPreset: (EqualizerPreset) -> Unit,
    val onSelectTextEncoding: (String) -> Unit,
    val onToggleEditorWordWrap: (Boolean) -> Unit,
    val onSelectEditorFontSize: (Int) -> Unit,
    val onSelectCsvDelimiter: (CsvDelimiterMode) -> Unit,
    val onSelectPdfQuality: (PdfRenderQuality) -> Unit,
    val onToggleOfficeNightInvert: (Boolean) -> Unit,
    val onSelectVaultAutoLock: (Int) -> Unit,
    val onToggleVaultBiometric: (Boolean) -> Unit,
    val onClearHistory: () -> Unit,
    val onOpenOtgHealthCheck: () -> Unit,
    val onOpenStorageAccessDialog: () -> Unit,
    val onExportDiagnosticReport: () -> Unit
)

/**
 * Searchable 5-Category Super-App Settings Hub:
 * 1. General & UI
 * 2. File Operations & USB OTG
 * 3. Video & Audio Engine
 * 4. Office & Code/CSV Editor
 * 5. Security, Android 8–17 Compatibility & Privacy
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SuperSettingsScreen(
    preferences: UserPreferences,
    compatSnapshot: PlatformCompatSnapshot,
    callbacks: SuperSettingsCallbacks,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    val normalizedQuery = searchQuery.trim().lowercase(Locale.ROOT)
    val glass = LocalCyberGlass.current

    fun matches(vararg keywords: String): Boolean {
        if (normalizedQuery.isEmpty()) return true
        return keywords.any { it.lowercase(Locale.ROOT).contains(normalizedQuery) }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("super_settings_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "settings_header_search") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search settings (theme, video, office, vault, OTG)…") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_search_input")
                )
            }
        }

        // 1. GENERAL & UI
        if (matches("general", "ui", "theme", "custom", "blur", "glass", "animation", "corner", "accent", "color", "dark", "light", "dynamic", "material", "grid", "list", "density", "hidden", "cache", "mode", "simple", "advanced")) {
            item(key = "section_general_ui") {
                SettingsSectionCard(title = "1. General & UI • Theme Studio", subtitle = "Custom accents, glass blur, animation speed & density") {
                    Text("APPEARANCE MODE", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppearanceMode.entries.forEach { mode ->
                            FilterChip(
                                selected = preferences.appearanceMode == mode,
                                onClick = { callbacks.onSelectAppearanceMode(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.tvFocusOutline().testTag("hub_appearance_${mode.storageKey}")
                            )
                        }
                    }

                    Text("THEME PALETTE", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThemeMode.entries.forEach { theme ->
                            FilterChip(
                                selected = preferences.themeMode == theme,
                                onClick = { callbacks.onSelectThemeMode(theme) },
                                label = { Text(theme.label) },
                                modifier = Modifier.tvFocusOutline().testTag("hub_theme_${theme.storageKey}")
                            )
                        }
                    }

                    SettingsToggleRow(
                        title = "Material You Dynamic Colors",
                        subtitle = if (compatSnapshot.supportsMaterialYouDynamicColor) {
                            "Adapt Files Clean colors to Android 12+ wallpaper"
                        } else {
                            "Static Material 3 palette active on ${compatSnapshot.apiTierLabel}"
                        },
                        checked = preferences.dynamicColorEnabled && compatSnapshot.supportsMaterialYouDynamicColor,
                        enabled = compatSnapshot.supportsMaterialYouDynamicColor,
                        onCheckedChange = callbacks.onToggleDynamicColor,
                        testTag = "hub_dynamic_color_switch"
                    )

                    HorizontalDivider(color = glass.hairlineBorder)

                    CustomThemeStudioSection(
                        preferences = preferences,
                        onSelectCustomColors = callbacks.onSelectCustomColors,
                        onChangeGlassBlurIntensity = callbacks.onChangeGlassBlurIntensity,
                        onSelectCornerStyle = callbacks.onSelectCornerStyle,
                        onSelectAnimationStyle = callbacks.onSelectAnimationStyle,
                        onResetCustomTheme = callbacks.onResetCustomTheme
                    )

                    HorizontalDivider(color = glass.hairlineBorder)

                    Text("WORKSPACE MODE", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppMode.entries.forEach { mode ->
                            FilterChip(
                                selected = preferences.appMode == mode,
                                onClick = { callbacks.onSelectAppMode(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    Text("DEFAULT VIEW & GRID COLUMNS", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ViewMode.entries.forEach { mode ->
                            FilterChip(
                                selected = preferences.viewMode == mode,
                                onClick = { callbacks.onSelectViewMode(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                        listOf(2, 3, 4).forEach { cols ->
                            FilterChip(
                                selected = preferences.gridColumns == cols,
                                onClick = { callbacks.onSelectGridColumns(cols) },
                                label = { Text("${cols} Col") },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    Text("LIST DENSITY", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ListDensity.entries.forEach { density ->
                            FilterChip(
                                selected = preferences.listDensity == density,
                                onClick = { callbacks.onSelectListDensity(density) },
                                label = { Text(density.label) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    SettingsToggleRow(
                        title = "Show Hidden Dotfiles (.*)",
                        subtitle = "Reveal dot-prefixed configuration and system entries",
                        checked = preferences.showHiddenFiles,
                        onCheckedChange = { callbacks.onToggleShowHidden() },
                        testTag = "hub_show_hidden_switch"
                    )

                    Text("THUMBNAIL CACHE LIMIT", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(32, 64, 128, 256).forEach { mb ->
                            FilterChip(
                                selected = preferences.thumbnailCacheLimitMb == mb,
                                onClick = { callbacks.onSelectThumbnailCacheMb(mb) },
                                label = { Text("$mb MB") },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = callbacks.onClearThumbnailCache,
                        modifier = Modifier.fillMaxWidth().height(48.dp).tvFocusOutline().testTag("hub_clear_cache_button")
                    ) {
                        Text("Clear Preview & Thumbnail Cache")
                    }
                }
            }
        }

        // 2. FILE OPERATIONS & USB OTG
        if (matches("file", "conflict", "queue", "archive", "zip", "trash", "recycle", "sha256", "shizuku", "usb", "otg", "diagnostic", "permission")) {
            item(key = "section_file_ops") {
                SettingsSectionCard(title = "2. File Operations & USB OTG", subtitle = "Transfers, archives, Recycle Bin & OTG tools") {
                    Text("DEFAULT CONFLICT ACTION", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ConflictPolicy.entries.forEach { policy ->
                            FilterChip(
                                selected = preferences.conflictPolicy == policy,
                                onClick = { callbacks.onSelectConflictPolicy(policy) },
                                label = { Text(policy.label) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    Text("BACKGROUND QUEUE CONCURRENCY", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1, 2, 3).forEach { count ->
                            FilterChip(
                                selected = preferences.queueConcurrency == count,
                                onClick = { callbacks.onSelectQueueConcurrency(count) },
                                label = { Text("$count Worker${if (count > 1) "s" else ""}") },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    SettingsToggleRow(
                        title = "Auto-Open Archives as Folders",
                        subtitle = "Browse ZIP/TAR entries directly instead of extracting first",
                        checked = preferences.archiveAutoOpen,
                        onCheckedChange = callbacks.onToggleArchiveAutoOpen,
                        testTag = "hub_archive_auto_open_switch"
                    )

                    SettingsToggleRow(
                        title = "Enable Safe Recycle Bin",
                        subtitle = "Move deleted internal files to Trash for recovery before permanent erase",
                        checked = preferences.recycleBinEnabled,
                        onCheckedChange = callbacks.onToggleRecycleBin,
                        testTag = "hub_recycle_bin_switch"
                    )

                    SettingsToggleRow(
                        title = "Verify Transfers with SHA-256",
                        subtitle = "Cryptographic integrity check after every file copy/move",
                        checked = preferences.verifyTransfersSha256,
                        onCheckedChange = callbacks.onToggleVerifySha256,
                        testTag = "hub_sha256_switch"
                    )

                    SettingsToggleRow(
                        title = "Shizuku /Android/data Bridge Guidance",
                        subtitle = "Show Shizuku setup tips for restricted Android 11–17 app folders",
                        checked = preferences.shizukuAssistEnabled,
                        onCheckedChange = callbacks.onToggleShizukuAssist,
                        testTag = "hub_shizuku_switch"
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = callbacks.onOpenOtgHealthCheck,
                            modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("hub_otg_health_btn")
                        ) {
                            Text("OTG Health")
                        }
                        OutlinedButton(
                            onClick = callbacks.onOpenStorageAccessDialog,
                            modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("hub_storage_access_btn")
                        ) {
                            Text("Permissions")
                        }
                    }
                    OutlinedButton(
                        onClick = callbacks.onExportDiagnosticReport,
                        modifier = Modifier.fillMaxWidth().height(48.dp).tvFocusOutline().testTag("hub_export_diag_btn")
                    ) {
                        Text("Export Device & USB OTG Diagnostic Report (.txt)")
                    }
                }
            }
        }

        // 3. VIDEO & AUDIO ENGINE
        if (matches("video", "audio", "player", "media", "decoder", "speed", "seek", "subtitle", "srt", "equalizer", "eq", "gapless", "bass")) {
            item(key = "section_media_engine") {
                SettingsSectionCard(title = "3. Video & Audio Engine", subtitle = "Built-in offline players, speed, subtitles & EQ") {
                    SettingsToggleRow(
                        title = "Use Built-In Video & Audio Players",
                        subtitle = "Stream local, SAF, and USB OTG media directly inside BladeRunner OTG",
                        checked = preferences.useBuiltInMediaPlayers,
                        onCheckedChange = callbacks.onToggleBuiltInMediaPlayers,
                        testTag = "hub_builtin_media_switch"
                    )

                    Text("DECODER MODE", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DecoderPreference.entries.forEach { mode ->
                            FilterChip(
                                selected = preferences.preferredDecoderMode == mode,
                                onClick = { callbacks.onSelectDecoderMode(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    Text("DEFAULT PLAYBACK SPEED", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
                            FilterChip(
                                selected = kotlin.math.abs(preferences.defaultPlaybackSpeed - speed) < 0.01f,
                                onClick = { callbacks.onSelectDefaultSpeed(speed) },
                                label = { Text("${speed}x") },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    Text("DOUBLE-TAP SEEK DURATION", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(5, 10, 15, 30).forEach { sec ->
                            FilterChip(
                                selected = preferences.doubleTapSeekSeconds == sec,
                                onClick = { callbacks.onSelectDoubleTapSeek(sec) },
                                label = { Text("${sec}s") },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    Text("SUBTITLE ENCODING & FONT SCALE", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("UTF-8", "ISO-8859-1", "UTF-16").forEach { enc ->
                            FilterChip(
                                selected = preferences.subtitleEncoding == enc,
                                onClick = { callbacks.onSelectSubtitleEncoding(enc) },
                                label = { Text(enc) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                        listOf(0.85f to "Small", 1.0f to "Normal", 1.25f to "Large", 1.5f to "XL").forEach { (scale, label) ->
                            FilterChip(
                                selected = kotlin.math.abs(preferences.subtitleFontScale - scale) < 0.05f,
                                onClick = { callbacks.onSelectSubtitleFontScale(scale) },
                                label = { Text(label) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    SettingsToggleRow(
                        title = "Gapless Audio Queue Transitions",
                        subtitle = "Advance seamlessly across album and folder tracks",
                        checked = preferences.audioGaplessEnabled,
                        onCheckedChange = callbacks.onToggleAudioGapless,
                        testTag = "hub_gapless_switch"
                    )

                    Text("DEFAULT EQUALIZER PRESET", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        EqualizerPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = preferences.equalizerPreset == preset,
                                onClick = { callbacks.onSelectEqualizerPreset(preset) },
                                label = { Text(preset.label) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }
                }
            }
        }

        // 4. OFFICE & EDITOR
        if (matches("office", "word", "excel", "powerpoint", "docx", "xlsx", "pptx", "pdf", "csv", "text", "editor", "encoding", "wrap", "font", "night")) {
            item(key = "section_office_editor") {
                SettingsSectionCard(title = "4. Office & Code/CSV Editor", subtitle = "DOCX/XLSX/PPTX/PDF reader & text editor defaults") {
                    Text("DEFAULT TEXT ENCODING", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("UTF-8", "ISO-8859-1", "UTF-16").forEach { enc ->
                            FilterChip(
                                selected = preferences.defaultTextEncoding == enc,
                                onClick = { callbacks.onSelectTextEncoding(enc) },
                                label = { Text(enc) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    SettingsToggleRow(
                        title = "Editor Word Wrap",
                        subtitle = "Wrap long lines inside the Text & Code Editor",
                        checked = preferences.editorWordWrap,
                        onCheckedChange = callbacks.onToggleEditorWordWrap,
                        testTag = "hub_word_wrap_switch"
                    )

                    Text("EDITOR & READER FONT SIZE", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(12, 14, 16, 18, 20).forEach { sp ->
                            FilterChip(
                                selected = preferences.editorFontSizeSp == sp,
                                onClick = { callbacks.onSelectEditorFontSize(sp) },
                                label = { Text("${sp}sp") },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    Text("CSV DELIMITER", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CsvDelimiterMode.entries.forEach { mode ->
                            FilterChip(
                                selected = preferences.csvDelimiterMode == mode,
                                onClick = { callbacks.onSelectCsvDelimiter(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    Text("PDF RENDER QUALITY", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PdfRenderQuality.entries.forEach { quality ->
                            FilterChip(
                                selected = preferences.pdfRenderQuality == quality,
                                onClick = { callbacks.onSelectPdfQuality(quality) },
                                label = { Text(quality.label) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    SettingsToggleRow(
                        title = "Office & PDF Night Reading Mode",
                        subtitle = "Apply dark-friendly inverted reading contrast for PDF pages",
                        checked = preferences.officeNightInvert,
                        onCheckedChange = callbacks.onToggleOfficeNightInvert,
                        testTag = "hub_office_night_switch"
                    )
                }
            }
        }

        // 5. SECURITY, COMPATIBILITY & PRIVACY
        if (matches("security", "privacy", "vault", "pin", "lock", "biometric", "history", "recent", "offline", "android", "compat", "16kb", "memory")) {
            item(key = "section_security_privacy") {
                SettingsSectionCard(title = "5. Security, Privacy & Compatibility", subtitle = "AES-256 Vault, history & Android 8–17 diagnostics") {
                    Text("VAULT AUTO-LOCK TIMEOUT", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to "Immediate", 30 to "30s", 60 to "1 min", 300 to "5 min").forEach { (sec, label) ->
                            FilterChip(
                                selected = preferences.vaultAutoLockSeconds == sec,
                                onClick = { callbacks.onSelectVaultAutoLock(sec) },
                                label = { Text(label) },
                                modifier = Modifier.tvFocusOutline()
                            )
                        }
                    }

                    SettingsToggleRow(
                        title = "Prefer Biometric / Device Unlock for Vault",
                        subtitle = "Use device biometric unlock where available alongside your Safe Folder PIN",
                        checked = preferences.vaultBiometricEnabled,
                        onCheckedChange = callbacks.onToggleVaultBiometric,
                        testTag = "hub_vault_biometric_switch"
                    )

                    OutlinedButton(
                        onClick = callbacks.onClearHistory,
                        modifier = Modifier.fillMaxWidth().height(48.dp).tvFocusOutline().testTag("hub_clear_history_btn")
                    ) {
                        Text("Clear Recent Locations & Transfer History")
                    }

                    HorizontalDivider(color = glass.hairlineBorder)

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "ANDROID 8–17 RUNTIME PROFILE",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${compatSnapshot.apiTierLabel} • ${if (compatSnapshot.memoryBudget.isLowRamProfile) "Low-RAM Safe Mode" else "Standard RAM"} (${compatSnapshot.memoryBudget.streamBufferBytes / 1024} KiB buffer)",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "PiP: ${if (compatSnapshot.supportsPictureInPicture) "Ready" else "API 26+"} • KeyStore AES-256: ${if (compatSnapshot.supportsKeyStoreAes256Gcm) "Ready" else "Fallback"} • 16 KB Page-Size: 100% Pure Kotlin",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = glass.statusOnline.copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "100% OFFLINE • ZERO INTERNET PERMISSION • ZERO ADS OR ANALYTICS • ZERO NDK/ROOT",
                            style = TelemetryMonoSmall,
                            color = glass.statusOnline,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
        }

        // 6. APP VERSION & DIRECT GITHUB RELEASES UPDATE HUB
        if (matches("update", "github", "version", "release", "apk", "install", "build", "about", "upgrade", "sha", "signature", "abi")) {
            item(key = "section_version_github_updates") {
                val context = LocalContext.current
                var repoDraft by remember(preferences.githubUpdateRepoUrl) {
                    mutableStateOf(preferences.githubUpdateRepoUrl)
                }
                val primaryAbi = remember { Build.SUPPORTED_ABIS.firstOrNull() ?: "universal" }
                val signingSha256 = remember(context) { readAppSigningSha256(context) }
                SettingsSectionCard(
                    title = "6. Version & GitHub Releases Hub",
                    subtitle = "App build telemetry, signing key SHA-256 & direct GitHub Releases link"
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "INSTALLED BUILD • v${BuildConfig.VERSION_NAME} (Code ${BuildConfig.VERSION_CODE})",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Package: ${BuildConfig.APPLICATION_ID} • ABI: $primaryAbi",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Device: ${Build.MANUFACTURER} ${Build.MODEL} • Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (signingSha256 != null) {
                                Text(
                                    text = "Signing SHA-256 (tap to copy): ${signingSha256.take(29)}…",
                                    style = TelemetryMonoSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clickable {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cm?.setPrimaryClip(ClipData.newPlainText("App Signing SHA-256", signingSha256))
                                            Toast.makeText(context, "Copied Signing SHA-256", Toast.LENGTH_SHORT).show()
                                        }
                                        .padding(top = 2.dp)
                                        .testTag("settings_copy_signing_sha256")
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = repoDraft,
                        onValueChange = { repoDraft = it },
                        label = { Text("GitHub Repository (owner/repo or URL)") },
                        placeholder = { Text("e.g. your-username/bladerunner-otg") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_github_repo_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { callbacks.onSaveGithubRepoUrl(repoDraft) },
                            modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("settings_save_github_repo_btn")
                        ) {
                            Text("Save Repo")
                        }
                        FilledTonalButton(
                            onClick = {
                                val targetUrl = GithubReleaseLinkHelper.normalizeReleasesUrl(repoDraft)
                                if (repoDraft.isNotBlank() && repoDraft != preferences.githubUpdateRepoUrl) {
                                    callbacks.onSaveGithubRepoUrl(repoDraft)
                                }
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, targetUrl.toUri()))
                                }.onFailure {
                                    Toast.makeText(context, "No browser found to open $targetUrl", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.weight(1.2f).height(48.dp).tvFocusOutline().testTag("settings_open_github_releases_btn")
                        ) {
                            Text("Check Releases")
                        }
                    }

                    Text(
                        text = "Tip: App stays 100% offline (zero internet permission) by opening GitHub Releases directly in your browser. If Android Package Installer auto-cancels over an older v0.7.5 build signed with a different keystore, uninstall the old v0.7.5 once and install v${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE}).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item(key = "settings_bottom_spacer") {
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    subtitle: String,
    content: @Composable () -> Unit
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.tvFocusOutline().testTag(testTag)
        )
    }
}

@Suppress("DEPRECATION")
private fun readAppSigningSha256(context: Context): String? = runCatching {
    val pm = context.packageManager
    val pkg = context.packageName
    val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        val signers = info.signingInfo?.apkContentsSigners ?: info.signingInfo?.signingCertificateHistory
        signers?.firstOrNull()?.toByteArray()
    } else {
        val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
        info.signatures?.firstOrNull()?.toByteArray()
    }
    certBytes?.let { PdfAndApkInspector.formatSha256Fingerprint(it) }
}.getOrNull()

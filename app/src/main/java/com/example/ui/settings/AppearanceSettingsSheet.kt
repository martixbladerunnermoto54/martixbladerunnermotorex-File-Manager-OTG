package com.example.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.material3.FilledTonalButton
import com.example.data.AppMode
import com.example.data.UserPreferences
import com.example.ui.components.tvFocusOutline
import com.example.ui.theme.AppearanceMode
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall
import com.example.ui.theme.ThemeMode

/**
 * Clean Appearance & Workspace Settings sheet:
 * - Light / Dark / System appearance override
 * - 3 Signature Visual Themes (Matrix Cyber-Noir, BladeRunner 2049, Minimal Material You)
 * - Simple Mode vs. Advanced Mode switcher
 * - Hidden Dotfiles & SHA-256 verification toggles
 * - Offline / Zero-Telemetry Guarantee badge
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AppearanceSettingsSheet(
    preferences: UserPreferences,
    onSelectAppearanceMode: (AppearanceMode) -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onSelectAppMode: (AppMode) -> Unit,
    onToggleShowHidden: () -> Unit,
    onToggleVerifySha256: (Boolean) -> Unit,
    onSelectCustomColors: (Long, Long) -> Unit = { _, _ -> },
    onChangeGlassBlurIntensity: (Float) -> Unit = {},
    onSelectCornerStyle: (com.example.ui.theme.CornerStyle) -> Unit = {},
    onSelectAnimationStyle: (com.example.ui.theme.AnimationStyle) -> Unit = {},
    onResetCustomTheme: () -> Unit = {},
    onOpenOtgHealthCheck: () -> Unit = {},
    onExportDiagnosticReport: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val glass = LocalCyberGlass.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Appearance & Theme Studio", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        text = "Custom accents, glass blur, animation speed & mode",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("settings_close_button")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close appearance settings")
                }
            }

            // 1. Light / Dark / System
            Text("APPEARANCE MODE", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppearanceMode.entries.forEach { mode ->
                    FilterChip(
                        selected = preferences.appearanceMode == mode,
                        onClick = { onSelectAppearanceMode(mode) },
                        label = { Text(mode.label) },
                        modifier = Modifier.testTag("appearance_mode_${mode.storageKey}")
                    )
                }
            }

            // 2. Signature Visual Theme
            Text("SIGNATURE PALETTE", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ThemeMode.entries.forEach { theme ->
                    FilterChip(
                        selected = preferences.themeMode == theme,
                        onClick = { onSelectThemeMode(theme) },
                        label = { Text(theme.label) },
                        modifier = Modifier.testTag("theme_mode_${theme.storageKey}")
                    )
                }
            }

            HorizontalDivider(color = glass.hairlineBorder)

            // 2B. Custom Theme Creator, Blur & Animation Effect Controller
            CustomThemeStudioSection(
                preferences = preferences,
                onSelectCustomColors = onSelectCustomColors,
                onChangeGlassBlurIntensity = onChangeGlassBlurIntensity,
                onSelectCornerStyle = onSelectCornerStyle,
                onSelectAnimationStyle = onSelectAnimationStyle,
                onResetCustomTheme = onResetCustomTheme
            )

            HorizontalDivider(color = glass.hairlineBorder)

            // 3. Simple vs. Advanced Workspace Mode
            Text("WORKSPACE COMPLEXITY", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppMode.entries.forEach { mode ->
                    FilterChip(
                        selected = preferences.appMode == mode,
                        onClick = { onSelectAppMode(mode) },
                        label = { Text(mode.label) },
                        modifier = Modifier.testTag("settings_app_mode_${mode.name.lowercase()}")
                    )
                }
            }
            Text(
                text = preferences.appMode.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider(color = glass.hairlineBorder)

            // 4. Quick Toggles
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Show Hidden Dotfiles (.*)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        text = "Display hidden system & dot-prefixed entries",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = preferences.showHiddenFiles,
                    onCheckedChange = { onToggleShowHidden() },
                    modifier = Modifier.testTag("settings_show_hidden_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Verify Transfers with SHA-256", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        text = "Cryptographic source-to-destination integrity check",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = preferences.verifyTransfersSha256,
                    onCheckedChange = onToggleVerifySha256,
                    modifier = Modifier.testTag("settings_verify_sha256_switch")
                )
            }

            HorizontalDivider(color = glass.hairlineBorder)

            Text("STORAGE & USB DIAGNOSTICS", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)

            FilledTonalButton(
                onClick = {
                    onDismiss()
                    onOpenOtgHealthCheck()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .tvFocusOutline(RoundedCornerShape(24.dp))
                    .testTag("settings_otg_health_check_button")
            ) {
                Text("OTG & Storage Health Check")
            }

            OutlinedButton(
                onClick = onExportDiagnosticReport,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .tvFocusOutline(RoundedCornerShape(24.dp))
                    .testTag("settings_export_diagnostics_button")
            ) {
                Text("Export Device & OTG Diagnostic Report (.txt)")
            }

            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = glass.statusOnline.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "100% OFFLINE • ZERO INTERNET PERMISSION • ZERO ADS OR ANALYTICS • ZERO NDK/ROOT",
                        style = TelemetryMonoSmall,
                        color = glass.statusOnline,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }
    }
}

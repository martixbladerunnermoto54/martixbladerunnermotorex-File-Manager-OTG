package com.example.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.UserPreferences
import com.example.ui.components.tvFocusOutline
import com.example.ui.theme.AnimationStyle
import com.example.ui.theme.CornerStyle
import com.example.ui.theme.CustomThemeJsonCodec
import com.example.ui.theme.CustomThemePresets
import com.example.ui.theme.TelemetryMonoSmall
import kotlin.math.roundToInt

/**
 * Interactive Custom Theme Creator, Glass Blur Controller & Animation Effect Studio.
 * Shared across the quick Appearance Sheet and the full Settings Hub.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomThemeStudioSection(
    preferences: UserPreferences,
    onSelectCustomColors: (primaryArgb: Long, secondaryArgb: Long) -> Unit,
    onChangeGlassBlurIntensity: (Float) -> Unit,
    onSelectCornerStyle: (CornerStyle) -> Unit,
    onSelectAnimationStyle: (AnimationStyle) -> Unit,
    onResetCustomTheme: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showImportDialog by remember { mutableStateOf(false) }
    var importJsonText by remember { mutableStateOf("") }
    var importError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("custom_theme_studio_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "1-TAP CURATED THEME PROFILES",
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CustomThemePresets.profiles.forEach { profile ->
                val isProfileSelected = preferences.customPrimaryArgb == profile.primaryArgb &&
                    preferences.customSecondaryArgb == profile.secondaryArgb &&
                    preferences.cornerStyle == profile.cornerStyle
                AccentSwatchChip(
                    label = profile.name,
                    argb = profile.primaryArgb,
                    selected = isProfileSelected,
                    onClick = {
                        onSelectCustomColors(profile.primaryArgb, profile.secondaryArgb)
                        onChangeGlassBlurIntensity(profile.glassBlurIntensity)
                        onSelectCornerStyle(profile.cornerStyle)
                        onSelectAnimationStyle(profile.animationStyle)
                    },
                    testTag = "custom_profile_${profile.name.lowercase().replace(' ', '_')}"
                )
            }
        }

        Text(
            text = "CUSTOM THEME STUDIO • PRIMARY ACCENT",
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CustomThemePresets.swatches.forEach { swatch ->
                val isSelected = preferences.customPrimaryArgb == swatch.argb
                AccentSwatchChip(
                    label = swatch.label,
                    argb = swatch.argb,
                    selected = isSelected,
                    onClick = { onSelectCustomColors(swatch.argb, preferences.customSecondaryArgb) },
                    testTag = "custom_primary_${swatch.label.lowercase().replace(' ', '_')}"
                )
            }
        }

        Text(
            text = "SECONDARY ACCENT & GLOW",
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CustomThemePresets.swatches.forEach { swatch ->
                val isSelected = preferences.customSecondaryArgb == swatch.argb
                AccentSwatchChip(
                    label = swatch.label,
                    argb = swatch.argb,
                    selected = isSelected,
                    onClick = { onSelectCustomColors(preferences.customPrimaryArgb, swatch.argb) },
                    testTag = "custom_secondary_${swatch.label.lowercase().replace(' ', '_')}"
                )
            }
        }

        // Glass & Backdrop Blur Intensity Slider
        val blurPercent = (preferences.glassBlurIntensity * 100f).roundToInt()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "GLASS & BACKDROP BLUR",
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (blurPercent <= 2) "Off (Solid M3)" else "$blurPercent%",
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = preferences.glassBlurIntensity,
            onValueChange = onChangeGlassBlurIntensity,
            valueRange = 0f..1f,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("custom_theme_blur_slider")
        )

        // Corner Radius Shape Profile
        Text(
            text = "CORNER SHAPE STYLE",
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CornerStyle.entries.forEach { style ->
                FilterChip(
                    selected = preferences.cornerStyle == style,
                    onClick = { onSelectCornerStyle(style) },
                    label = { Text(style.label) },
                    modifier = Modifier
                        .tvFocusOutline()
                        .testTag("corner_style_${style.storageKey}")
                )
            }
        }

        // Animation Effect Controller
        Text(
            text = "ANIMATION EFFECT CONTROLLER",
            style = TelemetryMonoSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AnimationStyle.entries.forEach { style ->
                FilterChip(
                    selected = preferences.animationStyle == style,
                    onClick = { onSelectAnimationStyle(style) },
                    label = { Text(style.label) },
                    modifier = Modifier
                        .tvFocusOutline()
                        .testTag("animation_style_${style.storageKey}")
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = {
                    val json = CustomThemeJsonCodec.encode(
                        primaryArgb = preferences.customPrimaryArgb,
                        secondaryArgb = preferences.customSecondaryArgb,
                        glassBlurIntensity = preferences.glassBlurIntensity,
                        cornerStyle = preferences.cornerStyle,
                        animationStyle = preferences.animationStyle
                    )
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("BladeRunner Theme JSON", json))
                    Toast.makeText(context, "Copied Theme JSON to clipboard", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .tvFocusOutline()
                    .testTag("export_theme_json_btn")
            ) {
                Text("Copy JSON")
            }
            OutlinedButton(
                onClick = {
                    importError = null
                    showImportDialog = true
                },
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .tvFocusOutline()
                    .testTag("import_theme_json_btn")
            ) {
                Text("Import JSON")
            }
        }

        if (preferences.customPrimaryArgb != 0L ||
            preferences.customSecondaryArgb != 0L ||
            preferences.cornerStyle != CornerStyle.BALANCED ||
            preferences.animationStyle != AnimationStyle.SMOOTH ||
            kotlin.math.abs(preferences.glassBlurIntensity - 0.72f) > 0.03f
        ) {
            OutlinedButton(
                onClick = onResetCustomTheme,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .tvFocusOutline()
                    .testTag("reset_custom_theme_btn")
            ) {
                Text("Reset Custom Theme, Blur & Animation")
            }
        }
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("Import Custom Theme JSON") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Paste a BladeRunner Theme JSON string exported from another device.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = importJsonText,
                        onValueChange = {
                            importJsonText = it
                            importError = null
                        },
                        placeholder = { Text("{\"primary\":\"#FF00E5FF\",...}") },
                        minLines = 3,
                        maxLines = 5,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import_theme_json_input")
                    )
                    importError?.let { err ->
                        Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val decoded = CustomThemeJsonCodec.decode(importJsonText)
                        if (decoded == null) {
                            importError = "Invalid Theme JSON. Paste a valid exported theme object."
                        } else {
                            onSelectCustomColors(decoded.primaryArgb, decoded.secondaryArgb)
                            onChangeGlassBlurIntensity(decoded.glassBlurIntensity)
                            onSelectCornerStyle(decoded.cornerStyle)
                            onSelectAnimationStyle(decoded.animationStyle)
                            showImportDialog = false
                            Toast.makeText(context, "Applied theme: ${decoded.name}", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.testTag("confirm_import_theme_json_btn")
                ) {
                    Text("Apply Theme")
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun AccentSwatchChip(
    label: String,
    argb: Long,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    val swatchColor = if (argb == 0L) MaterialTheme.colorScheme.outline else Color(argb)
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .tvFocusOutline(RoundedCornerShape(20.dp))
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(swatchColor)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            )
        }
    }
}

package com.example.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

enum class AppearanceMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark")
}

enum class ThemeMode(val storageKey: String, val label: String) {
    CLEAN_LIGHT("clean_light", "Clean Light"),
    MATRIX_DARK("matrix_dark", "Matrix Dark"),
    AMOLED_BLACK("amoled_black", "AMOLED Black");

    companion object {
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.storageKey.equals(key?.trim(), ignoreCase = true) } ?: CLEAN_LIGHT
    }
}

enum class CornerStyle(val storageKey: String, val label: String, val cardDp: Int) {
    SHARP("sharp", "Sharp", 6),
    BALANCED("balanced", "Balanced", 16),
    ROUNDED("rounded", "Rounded", 24);

    companion object {
        fun fromKey(key: String?): CornerStyle =
            entries.firstOrNull { it.storageKey.equals(key?.trim(), ignoreCase = true) } ?: BALANCED
    }
}

enum class AnimationStyle(val storageKey: String, val label: String, val speedMultiplier: Float) {
    SMOOTH("smooth", "Smooth", 1.0f),
    SNAPPY("snappy", "Snappy", 0.5f),
    REDUCED("reduced", "Reduced", 0.0f);

    companion object {
        fun fromKey(key: String?): AnimationStyle =
            entries.firstOrNull { it.storageKey.equals(key?.trim(), ignoreCase = true) } ?: SMOOTH
    }
}

@Immutable
data class AccentSwatch(val label: String, val argb: Long)

@Immutable
data class CustomThemeProfile(
    val name: String,
    val primaryArgb: Long,
    val secondaryArgb: Long,
    val glassBlurIntensity: Float,
    val cornerStyle: CornerStyle,
    val animationStyle: AnimationStyle
)

object CustomThemePresets {
    val swatches: List<AccentSwatch> = listOf(
        AccentSwatch("Default", 0L),
        AccentSwatch("Cyan", 0xFF00E5FFL),
        AccentSwatch("Electric Blue", 0xFF2979FFL),
        AccentSwatch("Emerald", 0xFF00E676L),
        AccentSwatch("Amber", 0xFFFFAB00L),
        AccentSwatch("Coral", 0xFFFF5252L),
        AccentSwatch("Violet", 0xFF9D4EDDL)
    )

    val profiles: List<CustomThemeProfile> = listOf(
        CustomThemeProfile("Cyber Cyan", 0xFF00E5FFL, 0xFF9D4EDDL, 0.72f, CornerStyle.BALANCED, AnimationStyle.SMOOTH),
        CustomThemeProfile("Blade Amber", 0xFFFFAB00L, 0xFFFF5252L, 0.60f, CornerStyle.SHARP, AnimationStyle.SNAPPY),
        CustomThemeProfile("Matrix Green", 0xFF00E676L, 0xFF00E5FFL, 0.45f, CornerStyle.SHARP, AnimationStyle.SNAPPY),
        CustomThemeProfile("Nordic Blue", 0xFF2979FFL, 0xFF00E5FFL, 0.80f, CornerStyle.ROUNDED, AnimationStyle.SMOOTH),
        CustomThemeProfile("Ultra Clean", 0L, 0L, 0.0f, CornerStyle.BALANCED, AnimationStyle.REDUCED)
    )
}

object CustomThemeJsonCodec {
    fun encode(
        primaryArgb: Long,
        secondaryArgb: Long,
        glassBlurIntensity: Float,
        cornerStyle: CornerStyle,
        animationStyle: AnimationStyle,
        name: String = "Custom Theme"
    ): String {
        val pHex = String.format(Locale.US, "#%08X", primaryArgb and 0xFFFFFFFFL)
        val sHex = String.format(Locale.US, "#%08X", secondaryArgb and 0xFFFFFFFFL)
        val blur = glassBlurIntensity.coerceIn(0f, 1f)
        return "{\"name\":\"${name.replace("\"", "")}\",\"primary\":\"$pHex\",\"secondary\":\"$sHex\",\"blur\":$blur,\"corner\":\"${cornerStyle.storageKey}\",\"animation\":\"${animationStyle.storageKey}\"}"
    }

    fun decode(raw: String): CustomThemeProfile? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        fun readStr(key: String): String? =
            Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(trimmed)?.groupValues?.getOrNull(1)
        fun readFloat(key: String): Float? =
            Regex("\"$key\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)").find(trimmed)?.groupValues?.getOrNull(1)?.toFloatOrNull()
        fun parseHex(hex: String?): Long? {
            if (hex.isNullOrBlank()) return null
            val clean = hex.removePrefix("#").trim()
            return when (clean.length) {
                6 -> clean.toLongOrNull(16)?.or(0xFF000000L)
                8 -> clean.toLongOrNull(16)
                else -> null
            }
        }
        val primary = parseHex(readStr("primary")) ?: return null
        val secondary = parseHex(readStr("secondary")) ?: 0L
        val blur = (readFloat("blur") ?: 0.72f).coerceIn(0f, 1f)
        val corner = CornerStyle.fromKey(readStr("corner"))
        val anim = AnimationStyle.fromKey(readStr("animation"))
        val name = readStr("name")?.takeIf { it.isNotBlank() } ?: "Imported Theme"
        return CustomThemeProfile(name, primary, secondary, blur, corner, anim)
    }
}

object ThemeAppearanceResolver {
    fun resolveIsDark(
        appearanceMode: AppearanceMode,
        themeMode: ThemeMode,
        systemIsDark: Boolean
    ): Boolean = when (appearanceMode) {
        AppearanceMode.SYSTEM -> systemIsDark
        AppearanceMode.LIGHT -> false
        AppearanceMode.DARK -> true
    }

    fun backdropBlurRadiusDp(intensity: Float): Float =
        intensity.coerceIn(0f, 1f) * 34f

    fun glassSurfaceAlpha(isDark: Boolean, blurIntensity: Float): Float {
        val clamped = blurIntensity.coerceIn(0f, 1f)
        return if (isDark) (0.98f - clamped * 0.24f) else (0.99f - clamped * 0.14f)
    }

    fun scaledAnimationDurationMs(baseMs: Int, style: AnimationStyle): Int =
        (baseMs * style.speedMultiplier).roundToInt().coerceAtLeast(0)

    fun prefersDarkInkOnAccent(argb: Long): Boolean {
        val r = ((argb shr 16) and 0xFFL) / 255.0
        val g = ((argb shr 8) and 0xFFL) / 255.0
        val b = (argb and 0xFFL) / 255.0
        val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
        return luminance > 0.55
    }
}

val CategoryFolderTint = Color(0xFFFFB300)
val CategoryImageTint = Color(0xFF00ACC1)
val CategoryVideoTint = Color(0xFFFF5252)
val CategoryAudioTint = Color(0xFF9D4EDD)
val CategoryDocumentTint = Color(0xFF2979FF)
val CategoryArchiveTint = Color(0xFFFF8F00)
val CategoryApkTint = Color(0xFF00C853)

val TelemetryMonoSmall = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 11.sp,
    letterSpacing = 0.4.sp,
    fontWeight = FontWeight.Medium
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium)
)

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    highlighted: Boolean = false,
    elevated: Boolean = false,
    content: @Composable () -> Unit
) {
    val containerColor = when {
        highlighted -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
        elevated -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    val borderColor = if (highlighted) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
    }
    Surface(
        modifier = modifier,
        shape = shape,
        color = containerColor,
        tonalElevation = if (elevated) 3.dp else 1.dp,
        border = BorderStroke(1.dp, borderColor),
        content = content
    )
}

@Composable
fun BladeRunnerTheme(
    appearanceMode: AppearanceMode = AppearanceMode.SYSTEM,
    themeMode: ThemeMode = ThemeMode.CLEAN_LIGHT,
    customPrimaryArgb: Long = 0L,
    customSecondaryArgb: Long = 0L,
    cornerStyle: CornerStyle = CornerStyle.BALANCED,
    content: @Composable () -> Unit
) {
    val sysDark = isSystemInDarkTheme()
    val isDark = ThemeAppearanceResolver.resolveIsDark(appearanceMode, themeMode, sysDark)
    val scheme: ColorScheme = if (isDark) {
        val isAmoled = themeMode == ThemeMode.AMOLED_BLACK
        val basePrimary = if (customPrimaryArgb != 0L) Color(customPrimaryArgb) else Color(0xFF00E5FF)
        val baseSecondary = if (customSecondaryArgb != 0L) Color(customSecondaryArgb) else Color(0xFF9D4EDD)
        val onPrimary = if (ThemeAppearanceResolver.prefersDarkInkOnAccent(
                if (customPrimaryArgb != 0L) customPrimaryArgb else 0xFF00E5FFL
            )
        ) Color(0xFF00141A) else Color.White
        darkColorScheme(
            primary = basePrimary,
            onPrimary = onPrimary,
            primaryContainer = basePrimary.copy(alpha = 0.22f),
            onPrimaryContainer = basePrimary,
            secondary = baseSecondary,
            onSecondary = Color.White,
            secondaryContainer = baseSecondary.copy(alpha = 0.22f),
            onSecondaryContainer = Color(0xFFEBD6FF),
            background = if (isAmoled) Color(0xFF000000) else Color(0xFF0A1019),
            onBackground = Color(0xFFE9F1F7),
            surface = if (isAmoled) Color(0xFF000000) else Color(0xFF0E1622),
            onSurface = Color(0xFFE9F1F7),
            surfaceContainerLowest = if (isAmoled) Color(0xFF05070A) else Color(0xFF0B121D),
            surfaceContainerLow = if (isAmoled) Color(0xFF0D1117) else Color(0xFF121C2B),
            surfaceContainer = if (isAmoled) Color(0xFF121821) else Color(0xFF162235),
            surfaceContainerHigh = if (isAmoled) Color(0xFF18202C) else Color(0xFF1B293F),
            onSurfaceVariant = Color(0xFF9EB0C6),
            outlineVariant = Color(0xFF283A52),
            error = Color(0xFFFF6B6B)
        )
    } else {
        val basePrimary = if (customPrimaryArgb != 0L) Color(customPrimaryArgb) else Color(0xFF006D7E)
        val baseSecondary = if (customSecondaryArgb != 0L) Color(customSecondaryArgb) else Color(0xFF5A31A8)
        val onPrimary = if (customPrimaryArgb != 0L && ThemeAppearanceResolver.prefersDarkInkOnAccent(customPrimaryArgb)) {
            Color(0xFF00141A)
        } else Color.White
        lightColorScheme(
            primary = basePrimary,
            onPrimary = onPrimary,
            primaryContainer = basePrimary.copy(alpha = 0.14f),
            onPrimaryContainer = Color(0xFF00323B),
            secondary = baseSecondary,
            onSecondary = Color.White,
            secondaryContainer = baseSecondary.copy(alpha = 0.14f),
            onSecondaryContainer = Color(0xFF2D125E),
            background = Color(0xFFF3F6FA),
            onBackground = Color(0xFF111827),
            surface = Color(0xFFFFFFFF),
            onSurface = Color(0xFF111827),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF7F9FC),
            surfaceContainer = Color(0xFFEDF2F8),
            surfaceContainerHigh = Color(0xFFE3EAF3),
            onSurfaceVariant = Color(0xFF4B5B70),
            outlineVariant = Color(0xFFCBD5E1),
            error = Color(0xFFC62828)
        )
    }

    val shapes = Shapes(
        small = RoundedCornerShape((cornerStyle.cardDp / 2).dp),
        medium = RoundedCornerShape(cornerStyle.cardDp.dp),
        large = RoundedCornerShape((cornerStyle.cardDp + 4).dp)
    )

    MaterialTheme(
        colorScheme = scheme,
        typography = AppTypography,
        shapes = shapes,
        content = content
    )
}

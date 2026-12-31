package com.example.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

enum class ThemeMode(val storageKey: String, val label: String) {
    MATRIX_DARK("matrix_dark", "Matrix Cyber-Noir"),
    BLADERUNNER_DARK("bladerunner_dark", "BladeRunner 2049"),
    CLEAN_LIGHT("clean_light", "Files Clean (Material 3)");

    fun next(): ThemeMode = when (this) {
        MATRIX_DARK -> BLADERUNNER_DARK
        BLADERUNNER_DARK -> CLEAN_LIGHT
        CLEAN_LIGHT -> MATRIX_DARK
    }

    companion object {
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.storageKey == key } ?: CLEAN_LIGHT
    }
}

enum class AppearanceMode(val storageKey: String, val label: String) {
    SYSTEM("system", "System"),
    DARK("dark", "Dark"),
    LIGHT("light", "Light");

    companion object {
        fun fromKey(key: String?): AppearanceMode =
            entries.firstOrNull { it.storageKey == key } ?: SYSTEM
    }
}

enum class CornerStyle(val storageKey: String, val label: String, val baseRadiusDp: Int) {
    SHARP("sharp", "Sharp", 6),
    BALANCED("balanced", "Balanced", 14),
    ROUNDED("rounded", "Rounded", 22);

    companion object {
        fun fromKey(key: String?): CornerStyle =
            entries.firstOrNull { it.storageKey == key } ?: BALANCED
    }
}

enum class AnimationStyle(val storageKey: String, val label: String, val durationScale: Float) {
    SMOOTH("smooth", "Smooth (1.0x)", 1.0f),
    SNAPPY("snappy", "Snappy (0.5x)", 0.5f),
    REDUCED("reduced", "Instant (Off)", 0.0f);

    companion object {
        fun fromKey(key: String?): AnimationStyle =
            entries.firstOrNull { it.storageKey == key } ?: SMOOTH
    }
}

@Immutable
data class AccentSwatch(
    val label: String,
    val argb: Long
)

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
        AccentSwatch("Preset", 0L),
        AccentSwatch("Cyber Cyan", 0xFF00E5FFL),
        AccentSwatch("Matrix Green", 0xFF00E676L),
        AccentSwatch("Solar Amber", 0xFFFF9100L),
        AccentSwatch("Electric Violet", 0xFF9D4EDDL),
        AccentSwatch("Crimson Pulse", 0xFFFF2A5FL),
        AccentSwatch("Cobalt Pro", 0xFF2979FFL),
        AccentSwatch("Rose Gold", 0xFFFF6B9DL),
        AccentSwatch("Mint Frost", 0xFF2EC4B6L)
    )

    val profiles: List<CustomThemeProfile> = listOf(
        CustomThemeProfile("Cyber Neon", 0xFF00E5FFL, 0xFF9D4EDDL, 0.85f, CornerStyle.BALANCED, AnimationStyle.SMOOTH),
        CustomThemeProfile("AMOLED Pitch", 0xFF2979FFL, 0xFF00E5FFL, 0.0f, CornerStyle.SHARP, AnimationStyle.SNAPPY),
        CustomThemeProfile("Nothing Mono", 0xFFFF2A5FL, 0xFF2EC4B6L, 0.15f, CornerStyle.SHARP, AnimationStyle.SNAPPY),
        CustomThemeProfile("Sunset Amber", 0xFFFF9100L, 0xFFFF6B9DL, 0.78f, CornerStyle.ROUNDED, AnimationStyle.SMOOTH),
        CustomThemeProfile("Emerald Forest", 0xFF00E676L, 0xFF2EC4B6L, 0.65f, CornerStyle.ROUNDED, AnimationStyle.SMOOTH)
    )
}

/**
 * Pure-Kotlin JSON encoder/decoder for exporting and importing custom themes offline (100% JVM unit-testable).
 */
object CustomThemeJsonCodec {
    private fun argbToHex(argb: Long): String =
        if (argb == 0L) "#00000000" else "#%08X".format(argb and 0xFFFFFFFFL)

    private fun parseHexArgb(raw: String?): Long? {
        val cleaned = raw?.trim()?.removePrefix("#") ?: return null
        return when (cleaned.length) {
            8 -> cleaned.toLongOrNull(16)
            6 -> cleaned.toLongOrNull(16)?.let { 0xFF000000L or it }
            else -> null
        }
    }

    fun encode(
        primaryArgb: Long,
        secondaryArgb: Long,
        glassBlurIntensity: Float,
        cornerStyle: CornerStyle,
        animationStyle: AnimationStyle,
        name: String = "Custom Theme"
    ): String {
        val safeName = name.replace("\"", "'").trim().ifEmpty { "Custom Theme" }
        val blur = "%.2f".format(java.util.Locale.US, ThemeAppearanceResolver.clampBlurIntensity(glassBlurIntensity))
        return """{"name":"$safeName","primary":"${argbToHex(primaryArgb)}","secondary":"${argbToHex(secondaryArgb)}","blur":$blur,"corner":"${cornerStyle.storageKey}","animation":"${animationStyle.storageKey}"}"""
    }

    fun decode(rawJson: String): CustomThemeProfile? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        fun extractString(key: String): String? =
            Regex(""""$key"\s*:\s*"([^"]*)"""").find(trimmed)?.groupValues?.getOrNull(1)
        fun extractNumber(key: String): Float? =
            Regex(""""$key"\s*:\s*([0-9]+(?:\.[0-9]+)?)""").find(trimmed)?.groupValues?.getOrNull(1)?.toFloatOrNull()

        val primaryHex = extractString("primary") ?: return null
        val secondaryHex = extractString("secondary") ?: "#00000000"
        val primaryArgb = parseHexArgb(primaryHex) ?: return null
        val secondaryArgb = parseHexArgb(secondaryHex) ?: 0L
        val blur = ThemeAppearanceResolver.clampBlurIntensity(extractNumber("blur") ?: 0.72f)
        val corner = CornerStyle.fromKey(extractString("corner"))
        val animation = AnimationStyle.fromKey(extractString("animation"))
        val name = extractString("name")?.takeIf { it.isNotBlank() } ?: "Imported Theme"

        return CustomThemeProfile(
            name = name,
            primaryArgb = if (primaryArgb == 0L) 0L else primaryArgb,
            secondaryArgb = if (secondaryArgb == 0L) 0L else secondaryArgb,
            glassBlurIntensity = blur,
            cornerStyle = corner,
            animationStyle = animation
        )
    }
}

/**
 * Pure-Kotlin dark/light, blur, contrast & animation-duration resolution logic (100% JVM unit-testable).
 */
object ThemeAppearanceResolver {
    fun resolveIsDark(
        appearanceMode: AppearanceMode,
        themeMode: ThemeMode,
        systemIsDark: Boolean
    ): Boolean = when (appearanceMode) {
        AppearanceMode.DARK -> true
        AppearanceMode.LIGHT -> false
        AppearanceMode.SYSTEM -> when (themeMode) {
            ThemeMode.CLEAN_LIGHT -> systemIsDark
            ThemeMode.MATRIX_DARK, ThemeMode.BLADERUNNER_DARK -> systemIsDark
        }
    }

    fun clampBlurIntensity(raw: Float): Float = raw.coerceIn(0f, 1f)

    fun backdropBlurRadiusDp(blurIntensity: Float): Float =
        clampBlurIntensity(blurIntensity) * 34f

    fun glassSurfaceAlpha(isDark: Boolean, blurIntensity: Float): Float {
        val clamped = clampBlurIntensity(blurIntensity)
        // 0% blur -> crisp opaque surface (0.98f); 100% blur -> airy frosted glass (0.68f dark / 0.78f light)
        return if (isDark) 0.98f - (clamped * 0.30f) else 0.99f - (clamped * 0.21f)
    }

    fun scaledAnimationDurationMs(baseMs: Int, style: AnimationStyle): Int {
        if (baseMs <= 0) return 0
        return (baseMs * style.durationScale).toInt().coerceAtLeast(0)
    }

    /** Relative luminance [0..1] for WCAG contrast text selection on custom accent fills. */
    fun relativeLuminance(argb: Long): Double {
        val r = ((argb shr 16) and 0xFFL).toDouble() / 255.0
        val g = ((argb shr 8) and 0xFFL).toDouble() / 255.0
        val b = (argb and 0xFFL).toDouble() / 255.0
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun prefersDarkInkOnAccent(argb: Long): Boolean = relativeLuminance(argb) > 0.52
}

@Immutable
data class CyberGlassTokens(
    val glassSurface: Color,
    val glassSurfaceElevated: Color,
    val glassBorderBrush: Brush,
    val hairlineBorder: Color,
    val glowAccent: Color,
    val secondaryAccent: Color,
    val statusOnline: Color,
    val statusOnlineBg: Color,
    val statusWarn: Color,
    val statusWarnBg: Color,
    val statusError: Color,
    val statusErrorBg: Color,
    val isDark: Boolean,
    val blurIntensity: Float = 0.72f,
    val backdropBlurDp: Dp = 24.dp,
    val animationStyle: AnimationStyle = AnimationStyle.SMOOTH
)

val LocalCyberGlass = staticCompositionLocalOf {
    CyberGlassTokens(
        glassSurface = MatrixSurface.copy(alpha = 0.78f),
        glassSurfaceElevated = MatrixSurfaceHigh.copy(alpha = 0.84f),
        glassBorderBrush = Brush.linearGradient(
            listOf(MatrixPrimary.copy(alpha = 0.42f), MatrixSecondary.copy(alpha = 0.16f))
        ),
        hairlineBorder = MatrixOutline,
        glowAccent = MatrixPrimary,
        secondaryAccent = MatrixSecondary,
        statusOnline = StatusOnlineDark,
        statusOnlineBg = StatusOnlineBgDark,
        statusWarn = StatusWarnDark,
        statusWarnBg = StatusWarnBgDark,
        statusError = StatusErrorDark,
        statusErrorBg = StatusErrorBgDark,
        isDark = true,
        blurIntensity = 0.72f,
        backdropBlurDp = 24.dp,
        animationStyle = AnimationStyle.SMOOTH
    )
}

private val MatrixDarkColorScheme = darkColorScheme(
    primary = MatrixPrimary,
    onPrimary = MatrixOnPrimary,
    primaryContainer = MatrixPrimaryContainer,
    onPrimaryContainer = MatrixOnPrimaryContainer,
    secondary = MatrixSecondary,
    onSecondary = Color(0xFF002415),
    secondaryContainer = Color(0xFF0B3823),
    onSecondaryContainer = Color(0xFFB5FFD9),
    tertiary = MatrixTertiary,
    onTertiary = Color(0xFF2B1B00),
    background = MatrixBg,
    onBackground = MatrixTextPrimary,
    surface = MatrixBg,
    onSurface = MatrixTextPrimary,
    surfaceVariant = MatrixSurface,
    onSurfaceVariant = MatrixTextSecondary,
    surfaceContainerLowest = Color(0xFF040705),
    surfaceContainerLow = MatrixSurfaceLow,
    surfaceContainer = MatrixSurface,
    surfaceContainerHigh = MatrixSurfaceHigh,
    surfaceContainerHighest = Color(0xFF1D2D25),
    outline = MatrixOutline,
    outlineVariant = Color(0xFF16271E),
    error = StatusErrorDark,
    onError = Color.White,
    errorContainer = StatusErrorBgDark,
    onErrorContainer = Color(0xFFFFDAD9)
)

private val BladeRunnerDarkColorScheme = darkColorScheme(
    primary = BladePrimary,
    onPrimary = BladeOnPrimary,
    primaryContainer = BladePrimaryContainer,
    onPrimaryContainer = BladeOnPrimaryContainer,
    secondary = BladeSecondary,
    onSecondary = Color(0xFF2B1500),
    secondaryContainer = Color(0xFF422300),
    onSecondaryContainer = Color(0xFFFFDDA8),
    tertiary = BladeTertiary,
    onTertiary = Color(0xFF2B1B00),
    background = BladeBg,
    onBackground = BladeTextPrimary,
    surface = BladeBg,
    onSurface = BladeTextPrimary,
    surfaceVariant = BladeSurface,
    onSurfaceVariant = BladeTextSecondary,
    surfaceContainerLowest = Color(0xFF04060A),
    surfaceContainerLow = BladeSurfaceLow,
    surfaceContainer = BladeSurface,
    surfaceContainerHigh = BladeSurfaceHigh,
    surfaceContainerHighest = Color(0xFF243047),
    outline = BladeOutline,
    outlineVariant = Color(0xFF1B2538),
    error = StatusErrorDark,
    onError = Color.White,
    errorContainer = StatusErrorBgDark,
    onErrorContainer = Color(0xFFFFDAD9)
)

private val BladeRunnerLightColorScheme = lightColorScheme(
    primary = Color(0xFF006780),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB8EAFF),
    onPrimaryContainer = Color(0xFF001F28),
    secondary = Color(0xFFB35D00),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDCC0),
    onSecondaryContainer = Color(0xFF331700),
    tertiary = Color(0xFF8C5A00),
    onTertiary = Color.White,
    background = Color(0xFFF3F7FB),
    onBackground = Color(0xFF0E1722),
    surface = Color(0xFFF3F7FB),
    onSurface = Color(0xFF0E1722),
    surfaceVariant = Color(0xFFE7EFF7),
    onSurfaceVariant = Color(0xFF44556B),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFEAF1F8),
    surfaceContainerHigh = Color(0xFFDFE9F3),
    surfaceContainerHighest = Color(0xFFD0DFED),
    outline = Color(0xFFBACBDD),
    outlineVariant = Color(0xFFD5E1EE),
    error = StatusErrorLight,
    onError = Color.White,
    errorContainer = StatusErrorBgLight,
    onErrorContainer = Color(0xFF410002)
)

private val CleanLightColorScheme = lightColorScheme(
    primary = CleanLightPrimary,
    onPrimary = CleanLightOnPrimary,
    primaryContainer = CleanLightPrimaryContainer,
    onPrimaryContainer = CleanLightOnPrimaryContainer,
    secondary = CleanLightSecondary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3E3FD),
    onSecondaryContainer = Color(0xFF041E49),
    tertiary = CleanLightTertiary,
    onTertiary = Color.White,
    background = CleanLightBg,
    onBackground = CleanLightTextPrimary,
    surface = CleanLightBg,
    onSurface = CleanLightTextPrimary,
    surfaceVariant = CleanLightSurfaceLow,
    onSurfaceVariant = CleanLightTextSecondary,
    surfaceContainerLowest = CleanLightSurface,
    surfaceContainerLow = CleanLightSurface,
    surfaceContainer = CleanLightSurfaceLow,
    surfaceContainerHigh = CleanLightSurfaceHigh,
    surfaceContainerHighest = Color(0xFFDCE5F2),
    outline = CleanLightOutline,
    outlineVariant = Color(0xFFDFE3EB),
    error = StatusErrorLight,
    onError = Color.White,
    errorContainer = StatusErrorBgLight,
    onErrorContainer = Color(0xFF410002)
)

private val CleanDarkColorScheme = darkColorScheme(
    primary = CleanDarkPrimary,
    onPrimary = CleanDarkOnPrimary,
    primaryContainer = CleanDarkPrimaryContainer,
    onPrimaryContainer = CleanDarkOnPrimaryContainer,
    secondary = CleanDarkSecondary,
    onSecondary = Color(0xFF00344F),
    secondaryContainer = Color(0xFF004B71),
    onSecondaryContainer = Color(0xFFC9E6FF),
    tertiary = CleanDarkTertiary,
    onTertiary = Color(0xFF003919),
    background = CleanDarkBg,
    onBackground = CleanDarkTextPrimary,
    surface = CleanDarkBg,
    onSurface = CleanDarkTextPrimary,
    surfaceVariant = CleanDarkSurface,
    onSurfaceVariant = CleanDarkTextSecondary,
    surfaceContainerLowest = Color(0xFF0D0F14),
    surfaceContainerLow = CleanDarkSurfaceLow,
    surfaceContainer = CleanDarkSurface,
    surfaceContainerHigh = CleanDarkSurfaceHigh,
    surfaceContainerHighest = Color(0xFF303846),
    outline = CleanDarkOutline,
    outlineVariant = Color(0xFF28303D),
    error = StatusErrorDark,
    onError = Color.White,
    errorContainer = StatusErrorBgDark,
    onErrorContainer = Color(0xFFFFDAD9)
)

private fun buildShapesForStyle(style: CornerStyle): Shapes {
    val base = style.baseRadiusDp
    return Shapes(
        extraSmall = RoundedCornerShape((base * 0.45f).toInt().coerceAtLeast(2).dp),
        small = RoundedCornerShape((base * 0.72f).toInt().coerceAtLeast(4).dp),
        medium = RoundedCornerShape(base.dp),
        large = RoundedCornerShape((base + 4).dp),
        extraLarge = RoundedCornerShape((base + 10).dp)
    )
}

@Composable
fun CyberAmbientBackdrop(modifier: Modifier = Modifier) {
    val glass = LocalCyberGlass.current
    if (glass.blurIntensity <= 0.02f) return
    val blurModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && glass.backdropBlurDp > 0.dp) {
        Modifier.blur(glass.backdropBlurDp)
    } else {
        Modifier
    }
    val glowScale = (0.35f + glass.blurIntensity * 0.95f).coerceIn(0f, 1.3f)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .then(blurModifier)
    ) {
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    glass.glowAccent.copy(alpha = ((if (glass.isDark) 0.16f else 0.09f) * glowScale).coerceIn(0f, 0.28f)),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.14f, size.height * 0.08f),
                radius = size.maxDimension * 0.54f
            )
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    glass.secondaryAccent.copy(alpha = ((if (glass.isDark) 0.12f else 0.07f) * glowScale).coerceIn(0f, 0.22f)),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.88f, size.height * 0.86f),
                radius = size.maxDimension * 0.50f
            )
        )
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
    elevated: Boolean = false,
    highlighted: Boolean = false,
    tonalElevation: Dp = 0.dp,
    content: @Composable () -> Unit
) {
    val glass = LocalCyberGlass.current
    val border = if (highlighted) {
        BorderStroke(
            1.2.dp,
            Brush.linearGradient(
                listOf(glass.glowAccent.copy(alpha = 0.85f), glass.secondaryAccent.copy(alpha = 0.55f))
            )
        )
    } else {
        BorderStroke(1.dp, glass.glassBorderBrush)
    }

    Surface(
        modifier = modifier,
        shape = shape,
        color = if (elevated) glass.glassSurfaceElevated else glass.glassSurface,
        tonalElevation = tonalElevation,
        border = border
    ) {
        content()
    }
}

@Composable
fun BladeRunnerOtgTheme(
    themeMode: ThemeMode = ThemeMode.CLEAN_LIGHT,
    appearanceMode: AppearanceMode = AppearanceMode.SYSTEM,
    dynamicColorEnabled: Boolean = true,
    customPrimaryArgb: Long = 0L,
    customSecondaryArgb: Long = 0L,
    glassBlurIntensity: Float = 0.72f,
    cornerStyle: CornerStyle = CornerStyle.BALANCED,
    animationStyle: AnimationStyle = AnimationStyle.SMOOTH,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemIsDark = isSystemInDarkTheme()
    val isDark = ThemeAppearanceResolver.resolveIsDark(appearanceMode, themeMode, systemIsDark)

    val baseScheme = when (themeMode) {
        ThemeMode.MATRIX_DARK -> if (isDark) MatrixDarkColorScheme else CleanLightColorScheme
        ThemeMode.BLADERUNNER_DARK -> if (isDark) BladeRunnerDarkColorScheme else BladeRunnerLightColorScheme
        ThemeMode.CLEAN_LIGHT -> if (dynamicColorEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else {
            if (isDark) CleanDarkColorScheme else CleanLightColorScheme
        }
    }

    val colorScheme = baseScheme.let { scheme ->
        var updated = scheme
        if (customPrimaryArgb != 0L) {
            val primaryColor = Color(customPrimaryArgb)
            val onPrimaryColor = if (ThemeAppearanceResolver.prefersDarkInkOnAccent(customPrimaryArgb)) {
                Color(0xFF0A1014)
            } else {
                Color.White
            }
            val containerColor = if (isDark) primaryColor.copy(alpha = 0.24f) else primaryColor.copy(alpha = 0.16f)
            val onContainerColor = if (isDark) Color(0xFFF2F7FA) else Color(0xFF0D141C)
            updated = updated.copy(
                primary = primaryColor,
                onPrimary = onPrimaryColor,
                primaryContainer = containerColor,
                onPrimaryContainer = onContainerColor
            )
        }
        if (customSecondaryArgb != 0L) {
            val secColor = Color(customSecondaryArgb)
            val onSecColor = if (ThemeAppearanceResolver.prefersDarkInkOnAccent(customSecondaryArgb)) {
                Color(0xFF0A1014)
            } else {
                Color.White
            }
            updated = updated.copy(
                secondary = secColor,
                onSecondary = onSecColor,
                secondaryContainer = if (isDark) secColor.copy(alpha = 0.22f) else secColor.copy(alpha = 0.15f),
                onSecondaryContainer = if (isDark) Color(0xFFF2F7FA) else Color(0xFF0D141C)
            )
        }
        updated
    }

    val clampedBlur = ThemeAppearanceResolver.clampBlurIntensity(glassBlurIntensity)
    val surfaceAlpha = ThemeAppearanceResolver.glassSurfaceAlpha(isDark, clampedBlur)
    val elevatedAlpha = (surfaceAlpha + 0.07f).coerceIn(0.70f, 1.0f)
    val backdropBlurDp = ThemeAppearanceResolver.backdropBlurRadiusDp(clampedBlur).dp
    val borderAlphaPrimary = (0.18f + clampedBlur * 0.34f).coerceIn(0.14f, 0.56f)

    val glassTokens = if (isDark) {
        val baseSurface = if (themeMode == ThemeMode.BLADERUNNER_DARK) BladeSurface else colorScheme.surfaceContainer
        val highSurface = if (themeMode == ThemeMode.BLADERUNNER_DARK) BladeSurfaceHigh else colorScheme.surfaceContainerHigh
        CyberGlassTokens(
            glassSurface = baseSurface.copy(alpha = surfaceAlpha),
            glassSurfaceElevated = highSurface.copy(alpha = elevatedAlpha),
            glassBorderBrush = Brush.linearGradient(
                listOf(colorScheme.primary.copy(alpha = borderAlphaPrimary), colorScheme.secondary.copy(alpha = borderAlphaPrimary * 0.45f))
            ),
            hairlineBorder = colorScheme.outline,
            glowAccent = colorScheme.primary,
            secondaryAccent = colorScheme.secondary,
            statusOnline = StatusOnlineDark,
            statusOnlineBg = StatusOnlineBgDark,
            statusWarn = StatusWarnDark,
            statusWarnBg = StatusWarnBgDark,
            statusError = StatusErrorDark,
            statusErrorBg = StatusErrorBgDark,
            isDark = true,
            blurIntensity = clampedBlur,
            backdropBlurDp = backdropBlurDp,
            animationStyle = animationStyle
        )
    } else {
        CyberGlassTokens(
            glassSurface = colorScheme.surfaceContainerLow.copy(alpha = surfaceAlpha),
            glassSurfaceElevated = colorScheme.surfaceContainer.copy(alpha = elevatedAlpha),
            glassBorderBrush = Brush.linearGradient(
                listOf(colorScheme.primary.copy(alpha = borderAlphaPrimary * 0.72f), colorScheme.outline.copy(alpha = 0.48f))
            ),
            hairlineBorder = colorScheme.outline,
            glowAccent = colorScheme.primary,
            secondaryAccent = colorScheme.secondary,
            statusOnline = StatusOnlineLight,
            statusOnlineBg = StatusOnlineBgLight,
            statusWarn = StatusWarnLight,
            statusWarnBg = StatusWarnBgLight,
            statusError = StatusErrorLight,
            statusErrorBg = StatusErrorBgLight,
            isDark = false,
            blurIntensity = clampedBlur,
            backdropBlurDp = backdropBlurDp,
            animationStyle = animationStyle
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !isDark
            controller.isAppearanceLightNavigationBars = !isDark
        }
    }

    CompositionLocalProvider(LocalCyberGlass provides glassTokens) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = buildShapesForStyle(cornerStyle),
            content = content
        )
    }
}

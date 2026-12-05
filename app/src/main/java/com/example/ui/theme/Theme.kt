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
            entries.firstOrNull { it.storageKey == key } ?: MATRIX_DARK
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

/**
 * Pure-Kotlin dark/light resolution logic (100% JVM unit-testable).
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
    val isDark: Boolean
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
        isDark = true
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

private val CyberShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun CyberAmbientBackdrop(modifier: Modifier = Modifier) {
    val glass = LocalCyberGlass.current
    val blurModifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Modifier.blur(26.dp)
    } else {
        Modifier
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .then(blurModifier)
    ) {
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    glass.glowAccent.copy(alpha = if (glass.isDark) 0.14f else 0.08f),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.14f, size.height * 0.08f),
                radius = size.maxDimension * 0.52f
            )
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    glass.secondaryAccent.copy(alpha = if (glass.isDark) 0.11f else 0.06f),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.88f, size.height * 0.86f),
                radius = size.maxDimension * 0.48f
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
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemIsDark = isSystemInDarkTheme()
    val isDark = ThemeAppearanceResolver.resolveIsDark(appearanceMode, themeMode, systemIsDark)

    val colorScheme = when (themeMode) {
        ThemeMode.MATRIX_DARK -> if (isDark) MatrixDarkColorScheme else CleanLightColorScheme
        ThemeMode.BLADERUNNER_DARK -> if (isDark) BladeRunnerDarkColorScheme else BladeRunnerLightColorScheme
        ThemeMode.CLEAN_LIGHT -> if (dynamicColorEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else {
            if (isDark) CleanDarkColorScheme else CleanLightColorScheme
        }
    }

    val glassTokens = if (isDark) {
        val baseSurface = if (themeMode == ThemeMode.BLADERUNNER_DARK) BladeSurface else colorScheme.surfaceContainer
        val highSurface = if (themeMode == ThemeMode.BLADERUNNER_DARK) BladeSurfaceHigh else colorScheme.surfaceContainerHigh
        CyberGlassTokens(
            glassSurface = baseSurface.copy(alpha = 0.78f),
            glassSurfaceElevated = highSurface.copy(alpha = 0.86f),
            glassBorderBrush = Brush.linearGradient(
                listOf(colorScheme.primary.copy(alpha = 0.44f), colorScheme.secondary.copy(alpha = 0.18f))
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
            isDark = true
        )
    } else {
        CyberGlassTokens(
            glassSurface = colorScheme.surfaceContainerLow.copy(alpha = 0.86f),
            glassSurfaceElevated = colorScheme.surfaceContainer.copy(alpha = 0.92f),
            glassBorderBrush = Brush.linearGradient(
                listOf(colorScheme.primary.copy(alpha = 0.28f), colorScheme.outline.copy(alpha = 0.48f))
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
            isDark = false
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
            shapes = CyberShapes,
            content = content
        )
    }
}

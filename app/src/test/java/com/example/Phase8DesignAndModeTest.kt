package com.example

import com.example.data.AppMode
import com.example.data.AppModeCapabilities
import com.example.ui.theme.AppearanceMode
import com.example.ui.theme.ThemeAppearanceResolver
import com.example.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for Phase 8 Design System appearance resolution,
 * theme key round-tripping, and Simple vs. Advanced workspace capabilities.
 */
class Phase8DesignAndModeTest {

    @Test
    fun appearanceResolverRespectsExplicitDarkAndLightOverrides() {
        for (theme in ThemeMode.entries) {
            assertTrue(
                ThemeAppearanceResolver.resolveIsDark(
                    appearanceMode = AppearanceMode.DARK,
                    themeMode = theme,
                    systemIsDark = false
                )
            )
            assertFalse(
                ThemeAppearanceResolver.resolveIsDark(
                    appearanceMode = AppearanceMode.LIGHT,
                    themeMode = theme,
                    systemIsDark = true
                )
            )
        }
    }

    @Test
    fun appearanceResolverFollowsSystemModeForAllThemes() {
        for (theme in ThemeMode.entries) {
            assertTrue(
                ThemeAppearanceResolver.resolveIsDark(
                    appearanceMode = AppearanceMode.SYSTEM,
                    themeMode = theme,
                    systemIsDark = true
                )
            )
            assertFalse(
                ThemeAppearanceResolver.resolveIsDark(
                    appearanceMode = AppearanceMode.SYSTEM,
                    themeMode = theme,
                    systemIsDark = false
                )
            )
        }
    }

    @Test
    fun appearanceAndThemeKeysRoundTripWithSafeFallback() {
        for (mode in AppearanceMode.entries) {
            assertEquals(mode, AppearanceMode.fromKey(mode.storageKey))
        }
        assertEquals(AppearanceMode.SYSTEM, AppearanceMode.fromKey("unknown"))
        assertEquals(AppearanceMode.SYSTEM, AppearanceMode.fromKey(null))

        for (theme in ThemeMode.entries) {
            assertEquals(theme, ThemeMode.fromKey(theme.storageKey))
        }
        assertEquals(ThemeMode.CLEAN_LIGHT, ThemeMode.fromKey("invalid"))
        assertEquals(ThemeMode.BLADERUNNER_DARK, ThemeMode.MATRIX_DARK.next())
        assertEquals(ThemeMode.CLEAN_LIGHT, ThemeMode.BLADERUNNER_DARK.next())
        assertEquals(ThemeMode.MATRIX_DARK, ThemeMode.CLEAN_LIGHT.next())
    }

    @Test
    fun appModeCapabilitiesDifferentiateSimpleAndAdvanced() {
        val simple = AppModeCapabilities.forMode(AppMode.SIMPLE)
        assertFalse(simple.showDualPaneNavigation)
        assertFalse(simple.showPowerFileUtilities)
        assertFalse(simple.showUsbBusDiagnostics)

        val advanced = AppModeCapabilities.forMode(AppMode.ADVANCED)
        assertTrue(advanced.showDualPaneNavigation)
        assertTrue(advanced.showPowerFileUtilities)
        assertTrue(advanced.showUsbBusDiagnostics)
    }
}

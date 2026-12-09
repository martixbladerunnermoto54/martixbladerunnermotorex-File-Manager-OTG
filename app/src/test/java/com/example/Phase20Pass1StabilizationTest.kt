package com.example

import com.example.data.AppMode
import com.example.data.StartupPreferencesCodec
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.UserPreferences
import com.example.data.storage.PreflightCheckResult
import com.example.data.storage.PreflightErrorCode
import com.example.data.storage.StorageCapabilities
import com.example.data.storage.TransferPreflightValidator
import com.example.data.transfer.TransferNotificationFormatter
import com.example.data.transfer.TransferTerminalStatus
import com.example.data.transfer.TransferVerifier
import com.example.ui.theme.AppearanceMode
import com.example.ui.theme.ThemeAppearanceResolver
import com.example.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pass 1 Baseline Stabilization verification suite covering:
 * - Synchronous mode (`is_advanced_mode`, default false -> Simple Mode) & theme (`app_theme_mode`, default "system") codecs
 * - Dynamic Light / Dark / System theme resolution without launch flash
 * - High-speed 256 KiB transfer buffer & 16 MiB free-space preflight safety margin
 * - Ongoing & terminal (completed / cancelled / failed) transfer notification formatting
 */
class Phase20Pass1StabilizationTest {

    @Test
    fun freshInstallDefaultsToSimpleModeAndSystemTheme() {
        val defaults = UserPreferences()
        assertEquals(AppMode.SIMPLE, defaults.appMode)
        assertEquals(AppearanceMode.SYSTEM, defaults.appearanceMode)
        assertEquals(ThemeMode.CLEAN_LIGHT, defaults.themeMode)
        assertEquals(ThemeMode.CLEAN_LIGHT, ThemeMode.fromKey(null))
        assertEquals(ThemeMode.CLEAN_LIGHT, ThemeMode.fromKey("unknown_key"))
    }

    @Test
    fun startupPreferencesCodecRoundTripsModeAndTheme() {
        assertEquals(StartupPreferencesCodec.KEY_IS_ADVANCED_MODE, "is_advanced_mode")
        assertEquals(StartupPreferencesCodec.KEY_APP_THEME_MODE, "app_theme_mode")

        // AppMode boolean key
        assertEquals(AppMode.SIMPLE, StartupPreferencesCodec.appModeFromFlag(isAdvanced = false))
        assertEquals(AppMode.ADVANCED, StartupPreferencesCodec.appModeFromFlag(isAdvanced = true))
        assertFalse(StartupPreferencesCodec.isAdvancedFlag(AppMode.SIMPLE))
        assertTrue(StartupPreferencesCodec.isAdvancedFlag(AppMode.ADVANCED))

        // AppearanceMode string key
        assertEquals(AppearanceMode.SYSTEM, StartupPreferencesCodec.appearanceFromKey(null))
        assertEquals(AppearanceMode.SYSTEM, StartupPreferencesCodec.appearanceFromKey("system"))
        assertEquals(AppearanceMode.SYSTEM, StartupPreferencesCodec.appearanceFromKey("invalid"))
        assertEquals(AppearanceMode.LIGHT, StartupPreferencesCodec.appearanceFromKey("light"))
        assertEquals(AppearanceMode.DARK, StartupPreferencesCodec.appearanceFromKey("dark"))
        assertEquals("system", StartupPreferencesCodec.themeKeyFromAppearance(AppearanceMode.SYSTEM))
        assertEquals("light", StartupPreferencesCodec.themeKeyFromAppearance(AppearanceMode.LIGHT))
        assertEquals("dark", StartupPreferencesCodec.themeKeyFromAppearance(AppearanceMode.DARK))
    }

    @Test
    fun themeAppearanceResolverRespectsSystemLightAndDark() {
        assertFalse(ThemeAppearanceResolver.resolveIsDark(AppearanceMode.SYSTEM, ThemeMode.CLEAN_LIGHT, systemIsDark = false))
        assertTrue(ThemeAppearanceResolver.resolveIsDark(AppearanceMode.SYSTEM, ThemeMode.CLEAN_LIGHT, systemIsDark = true))
        assertFalse(ThemeAppearanceResolver.resolveIsDark(AppearanceMode.LIGHT, ThemeMode.MATRIX_DARK, systemIsDark = true))
        assertTrue(ThemeAppearanceResolver.resolveIsDark(AppearanceMode.DARK, ThemeMode.CLEAN_LIGHT, systemIsDark = false))
    }

    @Test
    fun transferVerifierUses256KbHighSpeedBuffer() {
        assertEquals(262_144, TransferVerifier.STREAM_BUFFER_BYTES)
    }

    @Test
    fun preflightValidatorEnforces16MiBSafetyMargin() {
        val margin = TransferPreflightValidator.FREE_SPACE_SAFETY_MARGIN_BYTES
        assertEquals(16L * 1024L * 1024L, margin)

        val exfatCaps = StorageCapabilities(
            providerName = "USB OTG",
            filesystemHint = "exFAT",
            canRead = true,
            canWrite = true,
            canCreate = true,
            canRename = true,
            canDelete = true,
            maxSingleFileBytes = null
        )

        val payloadBytes = 100L * 1024L * 1024L // 100 MiB
        // Destination has 110 MiB free -> enough for payload alone, NOT enough with 16 MiB safety margin
        val tight = TransferPreflightValidator.validate(
            files = listOf("movie.mkv" to payloadBytes),
            destinationCapabilities = exfatCaps,
            destinationAvailableBytes = 110L * 1024L * 1024L,
            safetyMarginBytes = margin
        )
        assertTrue(tight is PreflightCheckResult.Failed)
        val failed = tight as PreflightCheckResult.Failed
        assertEquals(PreflightErrorCode.INSUFFICIENT_FREE_SPACE, failed.code)
        assertTrue(failed.message.contains("safety margin"))

        // Destination has 120 MiB free -> passes with 16 MiB safety margin
        val ample = TransferPreflightValidator.validate(
            files = listOf("movie.mkv" to payloadBytes),
            destinationCapabilities = exfatCaps,
            destinationAvailableBytes = 120L * 1024L * 1024L,
            safetyMarginBytes = margin
        )
        assertTrue(ample is PreflightCheckResult.Passed)
    }

    @Test
    fun notificationFormatterRendersOngoingFilesCountAndTerminalStates() {
        val activeState = TransferProgressState(
            isActive = true,
            mode = TransferMode.COPY,
            currentFileName = "photo_012.jpg",
            completedFiles = 12,
            totalFiles = 80,
            bytesTransferred = 250L * 1024L * 1024L,
            totalBytes = 1000L * 1024L * 1024L,
            speedMBps = 14.2,
            elapsedMs = 15_000L,
            estimatedRemainingMs = 52_000L
        )
        val ongoing = TransferNotificationFormatter.format(activeState, isPaused = false)
        assertEquals("Copying • 25%", ongoing.title)
        assertTrue(ongoing.contentText.contains("12/80 files"))
        assertTrue(ongoing.contentText.contains("14.2 MB/s"))
        assertTrue(ongoing.contentText.contains("ETA 00:52"))

        val completed = TransferNotificationFormatter.formatTerminal(
            mode = TransferMode.MOVE,
            status = TransferTerminalStatus.COMPLETED,
            completedFiles = 15,
            skippedFiles = 2
        )
        assertEquals("Moving complete", completed.title)
        assertTrue(completed.contentText.contains("Moved 15 file(s)"))
        assertTrue(completed.contentText.contains("2 skipped"))

        val cancelled = TransferNotificationFormatter.formatTerminal(
            mode = TransferMode.COPY,
            status = TransferTerminalStatus.CANCELLED,
            completedFiles = 4
        )
        assertEquals("Transfer cancelled", cancelled.title)
        assertTrue(cancelled.contentText.contains("4 file(s)"))
        assertTrue(cancelled.contentText.contains("partial target removed"))

        val failed = TransferNotificationFormatter.formatTerminal(
            mode = TransferMode.COPY,
            status = TransferTerminalStatus.FAILED,
            completedFiles = 1,
            errorMessage = "Destination is read-only"
        )
        assertEquals("Copying failed", failed.title)
        assertEquals("Destination is read-only", failed.contentText)
    }
}

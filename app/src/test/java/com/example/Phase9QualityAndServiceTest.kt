package com.example

import com.example.data.FileCategory
import com.example.data.FileFormatting
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.analysis.ComparableEntrySnapshot
import com.example.data.analysis.DiffStatus
import com.example.data.analysis.DirectoryComparator
import com.example.data.analysis.SyncDirection
import com.example.data.archive.ArchiveExtractionGuard
import com.example.data.archive.ArchiveSecurityViolation
import com.example.data.archive.EntryValidationResult
import com.example.data.search.FileSearchMatcher
import com.example.data.search.SearchQuerySpec
import com.example.data.storage.AndroidStorageTier
import com.example.data.storage.StorageAccessTierResolver
import com.example.data.transfer.TransferNotificationFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM quality assurance and edge-case test suite covering:
 * - Foreground transfer notification formatting (active, paused, indeterminate, ETA/speed)
 * - StorageAccessTierResolver across Android 7–17 (API 24–37)
 * - DirectoryComparator edge cases (empty folders, file-vs-dir collisions, case sensitivity)
 * - FileFormatting sanitization, batch rename dotfiles/folders, and duration formatting
 * - ArchiveExtractionGuard Windows/null/deep-path edge cases
 * - FileSearchMatcher combined extension/size/case/hidden edge cases
 */
class Phase9QualityAndServiceTest {

    @Test
    fun notificationFormatterRendersActiveProgressWithSpeedAndEta() {
        val state = TransferProgressState(
            isActive = true,
            mode = TransferMode.COPY,
            currentFileName = "backup_4k.mp4",
            completedFiles = 3,
            totalFiles = 10,
            bytesTransferred = 500L * 1024L * 1024L,
            totalBytes = 1000L * 1024L * 1024L,
            speedMBps = 42.5,
            elapsedMs = 12_000L,
            estimatedRemainingMs = 65_000L
        )
        val payload = TransferNotificationFormatter.format(state, isPaused = false)
        assertEquals("Copying • 50%", payload.title)
        assertEquals(50, payload.progressPercent)
        assertFalse(payload.isIndeterminate)
        assertFalse(payload.isPaused)
        assertTrue(payload.contentText.contains("backup_4k.mp4"))
        assertTrue(payload.contentText.contains("3/10"))
        assertTrue(payload.contentText.contains("42.5 MB/s"))
        assertTrue(payload.contentText.contains("ETA 01:05"))
    }

    @Test
    fun notificationFormatterHandlesPausedStateWithoutSpeedOrEta() {
        val state = TransferProgressState(
            isActive = true,
            mode = TransferMode.MOVE,
            currentFileName = "archive.tar.gz",
            completedFiles = 1,
            totalFiles = 4,
            bytesTransferred = 250L,
            totalBytes = 1000L,
            speedMBps = 18.0,
            estimatedRemainingMs = 20_000L
        )
        val payload = TransferNotificationFormatter.format(state, isPaused = true)
        assertEquals("Paused • Moving (25%)", payload.title)
        assertTrue(payload.isPaused)
        assertTrue(payload.contentText.contains("Tap Resume to continue"))
        assertFalse(payload.contentText.contains("MB/s"))
        assertFalse(payload.contentText.contains("ETA"))
    }

    @Test
    fun notificationFormatterHandlesIndeterminateAndBlankFileName() {
        val state = TransferProgressState(
            isActive = true,
            mode = TransferMode.ZIP_COMPRESS,
            currentFileName = "",
            completedFiles = 0,
            totalFiles = 1,
            bytesTransferred = 0L,
            totalBytes = 0L
        )
        val payload = TransferNotificationFormatter.format(state, isPaused = false)
        assertEquals("Creating Archive…", payload.title)
        assertTrue(payload.isIndeterminate)
        assertTrue(payload.contentText.contains("Preparing files…"))
    }

    @Test
    fun storageAccessTierResolverCoversAndroid7Through17() {
        assertEquals(AndroidStorageTier.LEGACY_SCOPED_TRANSITION, StorageAccessTierResolver.resolveTier(24))
        assertEquals(AndroidStorageTier.LEGACY_SCOPED_TRANSITION, StorageAccessTierResolver.resolveTier(29))
        assertFalse(StorageAccessTierResolver.supportsAllFilesAccess(29))
        assertTrue(StorageAccessTierResolver.needsLegacyRuntimePermissions(29))

        assertEquals(AndroidStorageTier.SCOPED_ALL_FILES_OPTIONAL, StorageAccessTierResolver.resolveTier(30))
        assertEquals(AndroidStorageTier.SCOPED_ALL_FILES_OPTIONAL, StorageAccessTierResolver.resolveTier(32))
        assertTrue(StorageAccessTierResolver.supportsAllFilesAccess(30))
        assertFalse(StorageAccessTierResolver.needsLegacyRuntimePermissions(30))

        assertEquals(AndroidStorageTier.RESTRICTED_APP_DIRS, StorageAccessTierResolver.resolveTier(33))
        assertEquals(AndroidStorageTier.RESTRICTED_APP_DIRS, StorageAccessTierResolver.resolveTier(34))

        assertEquals(AndroidStorageTier.MODERN_HARDENED_USB, StorageAccessTierResolver.resolveTier(35))
        assertEquals(AndroidStorageTier.MODERN_HARDENED_USB, StorageAccessTierResolver.resolveTier(37))
    }

    @Test
    fun directoryComparatorHandlesEmptyFoldersAndFileVsDirectoryCollision() {
        val emptyReport = DirectoryComparator.compare("L", "R", emptyList(), emptyList())
        assertEquals(0, emptyReport.entries.size)
        assertEquals(0, emptyReport.differenceCount)

        val left = listOf(
            ComparableEntrySnapshot("notes", "file:///l/notes", 128L, 10_000L, isDirectory = false)
        )
        val right = listOf(
            ComparableEntrySnapshot("notes", "file:///r/notes", 0L, 10_000L, isDirectory = true)
        )
        val collisionReport = DirectoryComparator.compare("L", "R", left, right)
        assertEquals(1, collisionReport.entries.size)
        assertEquals(DiffStatus.SIZE_DIFFERS, collisionReport.entries.first().status)

        val twoWayPlan = DirectoryComparator.buildSyncPlan(collisionReport, SyncDirection.TWO_WAY_SAFE, includeDeletions = true)
        assertEquals(1, twoWayPlan.skippedAmbiguousCount)
        assertTrue(twoWayPlan.actions.isEmpty())
        assertFalse(twoWayPlan.hasDestructiveDeletions)
    }

    @Test
    fun directoryComparatorRespectsCaseSensitiveToggle() {
        val left = listOf(ComparableEntrySnapshot("README.md", "file:///l/README.md", 100L, 5000L, false))
        val right = listOf(ComparableEntrySnapshot("readme.md", "file:///r/readme.md", 100L, 5000L, false))

        val insensitive = DirectoryComparator.compare("L", "R", left, right, caseInsensitive = true)
        assertEquals(1, insensitive.identicalCount)
        assertEquals(0, insensitive.differenceCount)

        val sensitive = DirectoryComparator.compare("L", "R", left, right, caseInsensitive = false)
        assertEquals(0, sensitive.identicalCount)
        assertEquals(1, sensitive.onlyLeftCount)
        assertEquals(1, sensitive.onlyRightCount)
    }

    @Test
    fun fileFormattingSanitizesDangerousNamesAndLongStrings() {
        assertEquals("untitled", FileFormatting.sanitizeName(""))
        assertEquals("untitled", FileFormatting.sanitizeName("   "))
        assertEquals("untitled", FileFormatting.sanitizeName("."))
        assertEquals("untitled", FileFormatting.sanitizeName(".."))
        assertEquals("a_b_c", FileFormatting.sanitizeName("a/b:c"))
        assertFalse(FileFormatting.sanitizeName("../../etc/passwd").contains(".."))
        assertEquals(200, FileFormatting.sanitizeName("x".repeat(300)).length)
    }

    @Test
    fun fileFormattingFormatsDurationsAndBatchRenameEdgeCases() {
        assertEquals("00:00", FileFormatting.formatDuration(-500L))
        assertEquals("00:59", FileFormatting.formatDuration(59_000L))
        assertEquals("02:05", FileFormatting.formatDuration(125_000L))
        assertEquals("1:01:01", FileFormatting.formatDuration(3_661_000L))

        assertEquals(
            "IMG_photo_otg_001.jpg",
            FileFormatting.applyBatchRenamePattern("photo.jpg", false, "IMG_", "_otg", 1, true)
        )
        assertEquals(
            "BAK_DCIM.2026_002",
            FileFormatting.applyBatchRenamePattern("DCIM.2026", true, "BAK_", "", 2, true)
        )
        assertEquals(
            "pre_.hidden_suf",
            FileFormatting.applyBatchRenamePattern(".hidden", false, "pre_", "_suf", 1, false)
        )
    }

    @Test
    fun archiveGuardRejectsWindowsDriveAndNullBytes() {
        val guard = ArchiveExtractionGuard()
        val driveRes = guard.validateEntryPath("C:\\Windows\\System32\\cmd.exe", isSymlink = false)
        assertTrue(driveRes is EntryValidationResult.Rejected)
        assertEquals(
            ArchiveSecurityViolation.WINDOWS_DRIVE_PREFIX,
            (driveRes as EntryValidationResult.Rejected).code
        )

        val nullRes = guard.validateEntryPath("folder/good\u0000.txt", isSymlink = false)
        assertTrue(nullRes is EntryValidationResult.Rejected)
        assertEquals(
            ArchiveSecurityViolation.NULL_BYTE,
            (nullRes as EntryValidationResult.Rejected).code
        )

        val okRes = guard.validateEntryPath("docs/sub/report.2026.tar.gz", isSymlink = false)
        assertTrue(okRes is EntryValidationResult.Safe)
        assertEquals("docs/sub/report.2026.tar.gz", (okRes as EntryValidationResult.Safe).normalizedRelativePath)
    }

    @Test
    fun fileSearchMatcherCombinesSizeExtensionHiddenAndCategoryFilters() {
        val specHideDot = SearchQuerySpec(
            query = "debug",
            extensionFilter = "log",
            minSizeBytes = 1024L,
            includeHidden = false
        )
        assertFalse(
            FileSearchMatcher.matches(
                name = ".debug.log",
                extension = "log",
                category = FileCategory.DOCUMENTS,
                sizeBytes = 2048L,
                lastModifiedMs = 1_700_000_000_000L,
                isDirectory = false,
                spec = specHideDot
            )
        )

        val specShowDot = specHideDot.copy(includeHidden = true)
        assertTrue(
            FileSearchMatcher.matches(
                name = ".debug.log",
                extension = "log",
                category = FileCategory.DOCUMENTS,
                sizeBytes = 2048L,
                lastModifiedMs = 1_700_000_000_000L,
                isDirectory = false,
                spec = specShowDot
            )
        )

        val specTooSmall = specShowDot.copy(minSizeBytes = 4096L)
        assertFalse(
            FileSearchMatcher.matches(
                name = ".debug.log",
                extension = "log",
                category = FileCategory.DOCUMENTS,
                sizeBytes = 2048L,
                lastModifiedMs = 1_700_000_000_000L,
                isDirectory = false,
                spec = specTooSmall
            )
        )
    }
}

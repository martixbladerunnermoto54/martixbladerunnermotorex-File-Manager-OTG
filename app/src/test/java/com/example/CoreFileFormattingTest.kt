package com.example

import com.example.data.FileCategory
import com.example.data.FileFormatting
import com.example.data.storage.StorageCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for core file formatting, sanitization, batch rename,
 * category classification, and FAT32 specification bounds.
 */
class CoreFileFormattingTest {

    @Test
    fun formatFileSize_handlesZeroBytesKilobytesMegabytesGigabytes() {
        assertEquals("0 B", FileFormatting.formatFileSize(-5L))
        assertEquals("0 B", FileFormatting.formatFileSize(0L))
        assertEquals("512 B", FileFormatting.formatFileSize(512L))
        assertEquals("1.0 KB", FileFormatting.formatFileSize(1024L))
        assertEquals("1.00 MB", FileFormatting.formatFileSize(1024L * 1024L))
        assertEquals("4.00 GB", FileFormatting.formatFileSize(4L * 1024L * 1024L * 1024L))
    }

    @Test
    fun formatDuration_handlesMinutesAndHours() {
        assertEquals("00:00", FileFormatting.formatDuration(0L))
        assertEquals("01:05", FileFormatting.formatDuration(65_000L))
        assertEquals("1:01:01", FileFormatting.formatDuration(3_661_000L))
    }

    @Test
    fun sanitizeName_stripsTraversalAndIllegalCharacters() {
        assertEquals("fallback", FileFormatting.sanitizeName("", "fallback"))
        assertEquals("fallback", FileFormatting.sanitizeName("..", "fallback"))
        assertEquals("fallback", FileFormatting.sanitizeName(".", "fallback"))
        val cleaned = FileFormatting.sanitizeName("../../etc/passwd:bad*name?.txt")
        assertFalse(cleaned.contains(".."))
        assertFalse(cleaned.contains("/"))
        assertFalse(cleaned.contains(":"))
        assertFalse(cleaned.contains("*"))
        assertFalse(cleaned.contains("?"))
        assertTrue(cleaned.endsWith(".txt"))
    }

    @Test
    fun applyBatchRenamePattern_preservesExtensionAndAppliesCounter() {
        val renamed = FileFormatting.applyBatchRenamePattern(
            originalName = "vacation.jpg",
            isDirectory = false,
            prefix = "OTG_",
            suffix = "_edit",
            index = 7,
            appendCounter = true
        )
        assertEquals("OTG_vacation_edit_007.jpg", renamed)

        val renamedDir = FileFormatting.applyBatchRenamePattern(
            originalName = "backup.2026",
            isDirectory = true,
            prefix = "DIR_",
            suffix = "",
            index = 2,
            appendCounter = true
        )
        assertEquals("DIR_backup.2026_002", renamedDir)
    }

    @Test
    fun classifyCategory_mapsKnownExtensionsAccurately() {
        assertEquals(FileCategory.APKS, FileFormatting.classifyCategory("app.apk", "application/octet-stream", false))
        assertEquals(FileCategory.IMAGES, FileFormatting.classifyCategory("photo.heic", "application/octet-stream", false))
        assertEquals(FileCategory.VIDEOS, FileFormatting.classifyCategory("movie.mkv", "application/octet-stream", false))
        assertEquals(FileCategory.AUDIO, FileFormatting.classifyCategory("track.flac", "application/octet-stream", false))
        assertEquals(FileCategory.ARCHIVES, FileFormatting.classifyCategory("pack.tar.gz", "application/octet-stream", false))
        assertEquals(FileCategory.DOCUMENTS, FileFormatting.classifyCategory("report.pdf", "application/pdf", false))
        assertEquals(FileCategory.ALL, FileFormatting.classifyCategory("Folder.zip", "vnd.android.document/directory", true))
    }

    @Test
    fun fat32MaxFileSizeConstant_matchesExactSpec() {
        assertEquals(4_294_967_295L, StorageCapabilities.FAT32_MAX_FILE_BYTES)
    }
}

package com.example

import com.example.data.FileCategory
import com.example.data.FileListSorter
import com.example.data.RecentLocation
import com.example.data.RecentLocationsTracker
import com.example.data.SortDirection
import com.example.data.SortField
import com.example.data.SortableFileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for Phase 2:
 * - FileListSorter (NAME, SIZE, DATE_MODIFIED, TYPE, EXTENSION, foldersFirst, ASC/DESC)
 * - Extension extraction edge cases (dotfiles, multi-dot names, directories, trailing dots)
 * - RecentLocationsTracker (deduplication, recency order, capacity cap, serialization round-trip)
 */
class Phase2BrowserAndSortTest {

    private data class TestEntry(
        override val name: String,
        override val mimeType: String = "application/octet-stream",
        override val sizeBytes: Long = 0L,
        override val lastModifiedMs: Long = 0L,
        override val isDirectory: Boolean = false,
        override val category: FileCategory = FileCategory.ALL
    ) : SortableFileEntry

    @Test
    fun extractExtension_handlesDotfilesMultiDotAndDirectories() {
        assertEquals("", FileListSorter.extractExtension(".gitignore", isDirectory = false))
        assertEquals("local", FileListSorter.extractExtension(".env.local", isDirectory = false))
        assertEquals("gz", FileListSorter.extractExtension("backup.tar.gz", isDirectory = false))
        assertEquals("kt", FileListSorter.extractExtension("MainActivity.KT", isDirectory = false))
        assertEquals("", FileListSorter.extractExtension("README", isDirectory = false))
        assertEquals("", FileListSorter.extractExtension("trailing.", isDirectory = false))
        assertEquals("", FileListSorter.extractExtension("folder.zip", isDirectory = true))
    }

    @Test
    fun sortByExtension_ordersExtensionsAndPinsFoldersWhenEnabled() {
        val entries = listOf(
            TestEntry(name = "notes.txt", category = FileCategory.DOCUMENTS),
            TestEntry(name = "app.apk", category = FileCategory.APKS),
            TestEntry(name = "Z_Folder", isDirectory = true),
            TestEntry(name = "archive.zip", category = FileCategory.ARCHIVES),
            TestEntry(name = "A_Folder", isDirectory = true),
            TestEntry(name = ".gitignore", category = FileCategory.ALL)
        )

        val ascPinned = FileListSorter.sort(entries, SortField.EXTENSION, SortDirection.ASC, foldersFirst = true)
        assertEquals(
            listOf("A_Folder", "Z_Folder", ".gitignore", "app.apk", "notes.txt", "archive.zip"),
            ascPinned.map { it.name }
        )

        val descPinned = FileListSorter.sort(entries, SortField.EXTENSION, SortDirection.DESC, foldersFirst = true)
        assertEquals(
            listOf("Z_Folder", "A_Folder", "archive.zip", "notes.txt", "app.apk", ".gitignore"),
            descPinned.map { it.name }
        )
    }

    @Test
    fun sortBySizeAndDate_respectsDirectionAndUnpinnedMode() {
        val entries = listOf(
            TestEntry(name = "small.bin", sizeBytes = 100L, lastModifiedMs = 3000L),
            TestEntry(name = "folder", sizeBytes = 0L, lastModifiedMs = 2000L, isDirectory = true),
            TestEntry(name = "large.bin", sizeBytes = 50_000L, lastModifiedMs = 1000L)
        )

        val bySizeDescUnpinned = FileListSorter.sort(entries, SortField.SIZE, SortDirection.DESC, foldersFirst = false)
        assertEquals(listOf("large.bin", "small.bin", "folder"), bySizeDescUnpinned.map { it.name })

        val byDateDescPinned = FileListSorter.sort(entries, SortField.DATE_MODIFIED, SortDirection.DESC, foldersFirst = true)
        assertEquals(listOf("folder", "small.bin", "large.bin"), byDateDescPinned.map { it.name })
    }

    @Test
    fun sortByType_groupsByCategoryAndMimeType() {
        val entries = listOf(
            TestEntry(name = "b.mp4", mimeType = "video/mp4", category = FileCategory.VIDEOS),
            TestEntry(name = "a.jpg", mimeType = "image/jpeg", category = FileCategory.IMAGES),
            TestEntry(name = "c.png", mimeType = "image/png", category = FileCategory.IMAGES)
        )
        val sorted = FileListSorter.sort(entries, SortField.TYPE, SortDirection.ASC, foldersFirst = false)
        assertEquals(listOf("a.jpg", "c.png", "b.mp4"), sorted.map { it.name })
    }

    @Test
    fun recentLocations_deduplicatesMovesToFrontAndCapsAtMax() {
        var list = emptyList<RecentLocation>()
        for (i in 1..15) {
            list = RecentLocationsTracker.recordVisit(
                current = list,
                label = "Folder $i",
                uriString = "content://usb/tree/$i",
                isRemovableUsb = i % 2 == 0,
                visitedAtMs = i * 1000L
            )
        }
        assertEquals(RecentLocationsTracker.MAX_ENTRIES, list.size)
        assertEquals("Folder 15", list.first().label)
        assertEquals("Folder 6", list.last().label)

        // Re-visiting an older entry moves it to front without duplicating
        list = RecentLocationsTracker.recordVisit(
            current = list,
            label = "Folder 8 Renamed",
            uriString = "content://usb/tree/8",
            isRemovableUsb = true,
            visitedAtMs = 99_000L
        )
        assertEquals(RecentLocationsTracker.MAX_ENTRIES, list.size)
        assertEquals("Folder 8 Renamed", list.first().label)
        assertEquals(1, list.count { it.uriString == "content://usb/tree/8" })
    }

    @Test
    fun recentLocations_serializationRoundTripAndMalformedRejection() {
        val initial = listOf(
            RecentLocation("USB|Drive\nOne", "content://com.android.externalstorage/tree/ABCD-1234", true, 1_700_000_000L),
            RecentLocation("Downloads", "file:///storage/emulated/0/Download", false, 1_699_999_000L)
        )
        val encoded = RecentLocationsTracker.serialize(initial)
        val decoded = RecentLocationsTracker.deserialize(encoded)
        assertEquals(2, decoded.size)
        assertFalse(decoded[0].label.contains('|'))
        assertTrue(decoded[0].isRemovableUsb)
        assertEquals("content://com.android.externalstorage/tree/ABCD-1234", decoded[0].uriString)
        assertEquals("Downloads", decoded[1].label)
        assertFalse(decoded[1].isRemovableUsb)

        // Corrupted / blank lines are ignored safely
        val corrupted = "\nnot_a_valid_line\n123|true|MissingUri|\n456|false|Valid|file:///tmp\n"
        val parsed = RecentLocationsTracker.deserialize(corrupted)
        assertEquals(1, parsed.size)
        assertEquals("Valid", parsed[0].label)
    }
}

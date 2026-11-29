package com.example

import com.example.data.FileCategory
import com.example.data.FileHashes
import com.example.data.HashMatchResult
import com.example.data.TextSearchHelper
import com.example.data.analysis.DuplicateCandidate
import com.example.data.analysis.DuplicateDetectorCore
import com.example.data.search.FileSearchMatcher
import com.example.data.search.SearchQuerySpec
import com.example.data.storage.FileSplitJoinCore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class Phase7UtilitiesAndSearchTest {

    private data class FakeCandidate(
        override val id: String,
        override val name: String,
        val payload: ByteArray
    ) : DuplicateCandidate {
        override val sizeBytes: Long get() = payload.size.toLong()
    }

    @Test
    fun fileSearchMatcher_filtersByQueryExtCategorySizeDateAndHidden() {
        val now = 1_750_000_000_000L
        val twoDaysAgo = now - (2L * 86_400_000L)
        val fortyDaysAgo = now - (40L * 86_400_000L)

        val spec = SearchQuerySpec(
            query = "report",
            extensionFilter = ".pdf",
            category = FileCategory.DOCUMENTS,
            minSizeBytes = 1024L,
            modifiedWithinDays = 7,
            includeHidden = false
        )

        assertTrue(
            FileSearchMatcher.matches(
                name = "Q4_Report_Final.pdf",
                extension = "pdf",
                category = FileCategory.DOCUMENTS,
                sizeBytes = 4096L,
                lastModifiedMs = twoDaysAgo,
                isDirectory = false,
                spec = spec,
                nowMs = now
            )
        )

        // Too old (40 days > 7 days)
        assertFalse(
            FileSearchMatcher.matches(
                name = "Q4_Report_Old.pdf",
                extension = "pdf",
                category = FileCategory.DOCUMENTS,
                sizeBytes = 4096L,
                lastModifiedMs = fortyDaysAgo,
                isDirectory = false,
                spec = spec,
                nowMs = now
            )
        )

        // Hidden file excluded when includeHidden = false
        assertFalse(
            FileSearchMatcher.matches(
                name = ".Q4_Report.pdf",
                extension = "pdf",
                category = FileCategory.DOCUMENTS,
                sizeBytes = 4096L,
                lastModifiedMs = twoDaysAgo,
                isDirectory = false,
                spec = spec,
                nowMs = now
            )
        )

        // Too small (< 1024 bytes)
        assertFalse(
            FileSearchMatcher.matches(
                name = "Q4_Report_Tiny.pdf",
                extension = "pdf",
                category = FileCategory.DOCUMENTS,
                sizeBytes = 512L,
                lastModifiedMs = twoDaysAgo,
                isDirectory = false,
                spec = spec,
                nowMs = now
            )
        )
    }

    @Test
    fun duplicateDetectorCore_twoPassSkipsUniqueSizesAndGroupsExactContent() = runBlocking {
        val dupPayloadA = "Exact duplicate movie frame data ".repeat(20).toByteArray()
        val sameSizeDifferent = ("X".repeat(dupPayloadA.size)).toByteArray()
        val uniquePayload = "Unique small file".toByteArray()

        val candidates = listOf(
            FakeCandidate("1", "copy1.bin", dupPayloadA),
            FakeCandidate("2", "copy2.bin", dupPayloadA.copyOf()),
            FakeCandidate("3", "different_same_size.bin", sameSizeDifferent),
            FakeCandidate("4", "unique.txt", uniquePayload),
            FakeCandidate("5", "empty.txt", ByteArray(0))
        )

        val hashedIds = mutableListOf<String>()
        val groups = DuplicateDetectorCore.findDuplicates(
            candidates = candidates,
            openStream = { cand ->
                hashedIds.add(cand.id)
                ByteArrayInputStream(cand.payload)
            }
        )

        // Pass 1 must skip unique.txt ("4") and empty.txt ("5") without opening their streams!
        assertFalse("Unique-size file should never be hashed", "4" in hashedIds)
        assertFalse("Empty file should never be hashed", "5" in hashedIds)
        assertEquals(1, groups.size)
        assertEquals(2, groups[0].entries.size)
        assertEquals(dupPayloadA.size.toLong(), groups[0].wastedBytes)
        assertEquals(setOf("1", "2"), groups[0].entries.map { it.id }.toSet())
    }

    @Test
    fun fileSplitJoinCore_splitsAndRejoinsByteIdentically() = runBlocking {
        val original = ByteArray(150_000) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val chunkSize = 40_000L // Expect 4 parts: 40k, 40k, 40k, 30k

        assertEquals(4, FileSplitJoinCore.calculatePartCount(original.size.toLong(), chunkSize))
        assertEquals("movie.mkv.part001", FileSplitJoinCore.partFileName("movie.mkv", 1))
        val parsed = FileSplitJoinCore.parsePartName("movie.mkv.part004")
        assertNotNull(parsed)
        assertEquals("movie.mkv", parsed!!.baseFileName)
        assertEquals(4, parsed.partNumber)
        assertNull(FileSplitJoinCore.parsePartName("normal_file.zip"))

        val partBuffers = mutableListOf<ByteArrayOutputStream>()
        val partsCreated = FileSplitJoinCore.splitStream(
            input = ByteArrayInputStream(original),
            chunkSizeBytes = chunkSize,
            openPartOutput = {
                ByteArrayOutputStream().also { partBuffers.add(it) }
            }
        )
        assertEquals(4, partsCreated)
        assertEquals(40_000, partBuffers[0].size())
        assertEquals(40_000, partBuffers[1].size())
        assertEquals(40_000, partBuffers[2].size())
        assertEquals(30_000, partBuffers[3].size())

        val rejoined = ByteArrayOutputStream()
        val rejoinedBytes = FileSplitJoinCore.joinStreams(
            partStreams = partBuffers.map { buf -> { ByteArrayInputStream(buf.toByteArray()) } },
            output = rejoined
        )
        assertEquals(original.size.toLong(), rejoinedBytes)
        assertArrayEquals(original, rejoined.toByteArray())
    }

    @Test
    fun fileHashes_verifyExpectedHashMatchesMd5Sha1Sha256AndFlagsMismatch() {
        val hashes = FileHashes(
            md5 = "5d41402abc4b2a76b9719d911017c592",
            sha1 = "aaf4c61ddcc5e8a2dabede0f3b482cd9aea9434d",
            sha256 = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
        )

        assertEquals(HashMatchResult.EMPTY, hashes.verifyExpectedHash("   "))
        assertEquals(HashMatchResult.MATCH_MD5, hashes.verifyExpectedHash("5D41402A-BC4B2A76-B9719D91-1017C592"))
        assertEquals(HashMatchResult.MATCH_SHA1, hashes.verifyExpectedHash("aaf4c61ddcc5e8a2dabede0f3b482cd9aea9434d"))
        assertEquals(HashMatchResult.MATCH_SHA256, hashes.verifyExpectedHash("2CF24DBA 5FB0A30E 26E83B2A C5B9E29E 1B161E5C 1FA7425E 73043362 938B9824"))
        assertEquals(HashMatchResult.MISMATCH, hashes.verifyExpectedHash("00000000000000000000000000000000"))
    }

    @Test
    fun textSearchHelper_findsCaseInsensitiveMatchingLines() {
        val lines = listOf(
            "BLADERUNNER // OTG log start",
            "USB Mass Storage attached",
            "Transfer complete: 42 MB",
            "usb mass storage detached"
        )
        assertEquals(listOf(1, 3), TextSearchHelper.findMatchingLineIndices(lines, "mass storage"))
        assertTrue(TextSearchHelper.findMatchingLineIndices(lines, "   ").isEmpty())
    }
}

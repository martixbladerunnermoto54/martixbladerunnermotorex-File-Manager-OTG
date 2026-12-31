package com.example

import com.example.data.TextDocumentIO
import com.example.data.TransferMode
import com.example.data.archive.ArchiveExtractionGuard
import com.example.data.archive.ArchiveSecurityException
import com.example.data.archive.ArchiveSecurityPolicy
import com.example.data.archive.ArchiveSecurityViolation
import com.example.data.archive.ArchiveSourceItem
import com.example.data.archive.CompressionLevel
import com.example.data.archive.EntryValidationResult
import com.example.data.archive.TarGzipArchiveEngine
import com.example.data.archive.ZipArchiveEngine
import com.example.data.storage.FileSplitJoinCore
import com.example.data.storage.PreflightCheckResult
import com.example.data.storage.PreflightErrorCode
import com.example.data.storage.StorageCapabilities
import com.example.data.storage.TransferPreflightValidator
import com.example.data.transfer.ConflictPolicy
import com.example.data.transfer.InterruptedTransferCheckpoint
import com.example.data.transfer.TransferPathSafety
import com.example.data.transfer.TransferRecoveryStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Pure-JVM regression tests covering Phase 10 forensic hardening & Section 12 boundaries:
 * - SAF self/descendant recursion guard
 * - Process-death transfer checkpoint serialization & resilience
 * - TAR octal overflow & invalid-digit rejection
 * - POSIX USTAR >8 GiB entry size guard
 * - TAR.GZ decompression-bomb enforcement during archive listing
 * - ArchiveExtractionGuard ratio/count/path traversal enforcement
 * - TransferPreflightValidator 64-bit aggregate overflow protection
 * - FileSplitJoinCore overflow-safe part count & coroutine cancellation
 * - TextDocumentIO crash-safe atomic file replacement
 * - Corrupt/truncated ZIP & TAR/GZIP integrity rejection and empty file/dir handling
 */
class Phase10ForensicHardeningTest {

    @Test
    fun safDocIdSelfAndDescendantGuard() {
        assertTrue(TransferPathSafety.isSameOrDescendantSafDocId("primary:Docs", "primary:Docs"))
        assertTrue(TransferPathSafety.isSameOrDescendantSafDocId("primary:Docs/", "primary:Docs"))
        assertTrue(TransferPathSafety.isSameOrDescendantSafDocId("primary:Docs", "primary:Docs/Sub/Deep"))
        assertTrue(TransferPathSafety.isSameOrDescendantSafDocId("1A2B-3C4D:", "1A2B-3C4D:DCIM/Camera"))

        // Sibling prefix trap must NOT false-positive
        assertFalse(TransferPathSafety.isSameOrDescendantSafDocId("primary:Docs", "primary:Docs2"))
        assertFalse(TransferPathSafety.isSameOrDescendantSafDocId("primary:Docs/Sub", "primary:Docs"))
        assertFalse(TransferPathSafety.isSameOrDescendantSafDocId("primary:Docs", "1A2B-3C4D:Docs"))
        assertFalse(TransferPathSafety.isSameOrDescendantSafDocId("", "primary:Docs"))
    }

    @Test
    fun interruptedTransferCheckpointRoundTrip() {
        val original = InterruptedTransferCheckpoint(
            jobId = "job-42",
            mode = TransferMode.MOVE,
            label = "3 items\t(Backup)\nSet",
            destinationUriString = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A",
            destinationLabel = "USB OTG Drive",
            completedFiles = 2,
            totalFiles = 5,
            bytesTransferred = 104_857_600L,
            totalBytes = 262_144_000L,
            startedAtMs = 1_735_000_000_000L,
            verifySha256 = true,
            conflictPolicy = ConflictPolicy.KEEP_BOTH
        )
        val raw = TransferRecoveryStore.serializeCheckpoint(original)
        assertTrue(raw.isNotBlank())
        val restored = TransferRecoveryStore.deserializeCheckpoint(raw)
        assertNotNull(restored)
        assertEquals("job-42", restored?.jobId)
        assertEquals(TransferMode.MOVE, restored?.mode)
        assertEquals("3 items (Backup) Set", restored?.label)
        assertEquals(original.destinationUriString, restored?.destinationUriString)
        assertEquals("USB OTG Drive", restored?.destinationLabel)
        assertEquals(2, restored?.completedFiles)
        assertEquals(5, restored?.totalFiles)
        assertEquals(104_857_600L, restored?.bytesTransferred)
        assertEquals(262_144_000L, restored?.totalBytes)
        assertEquals(1_735_000_000_000L, restored?.startedAtMs)
        assertEquals(true, restored?.verifySha256)
        assertEquals(ConflictPolicy.KEEP_BOTH, restored?.conflictPolicy)
    }

    @Test
    fun interruptedTransferCheckpointMalformedAndBlank() {
        assertEquals("", TransferRecoveryStore.serializeCheckpoint(null))
        assertNull(TransferRecoveryStore.deserializeCheckpoint(""))
        assertNull(TransferRecoveryStore.deserializeCheckpoint("   "))
        assertNull(TransferRecoveryStore.deserializeCheckpoint("too\tfew\tfields"))
        assertNull(
            TransferRecoveryStore.deserializeCheckpoint(
                "id\tUNKNOWN_MODE\tlabel\turi\tdest\t1\t2\t3\t4\t5\tfalse\tSKIP"
            )
        )
    }

    @Test
    fun tarOctalParsingValidAndBoundary() {
        val bytes = " 0000755\u0000".toByteArray(Charsets.US_ASCII)
        assertEquals(493L, TarGzipArchiveEngine.parseOctal(bytes, 0, bytes.size))

        val maxUstar = "77777777777\u0000".toByteArray(Charsets.US_ASCII)
        assertEquals(
            TarGzipArchiveEngine.MAX_USTAR_FILE_SIZE_BYTES,
            TarGzipArchiveEngine.parseOctal(maxUstar, 0, maxUstar.size)
        )
    }

    @Test
    fun tarOctalParsingRejects64BitOverflow() {
        val overflow = "7777777777777777777777".toByteArray(Charsets.US_ASCII)
        try {
            TarGzipArchiveEngine.parseOctal(overflow, 0, overflow.size)
            fail("Expected IOException for 64-bit octal overflow")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("overflow", ignoreCase = true))
        }
    }

    @Test
    fun tarOctalParsingRejectsInvalidDigits() {
        val invalid = "0000089\u0000".toByteArray(Charsets.US_ASCII)
        try {
            TarGzipArchiveEngine.parseOctal(invalid, 0, invalid.size)
            fail("Expected IOException for invalid octal digit")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("invalid octal", ignoreCase = true))
        }
    }

    @Test
    fun tarCreateRejectsFileLargerThanUstar8GiB() = runBlocking {
        val oversized = ArchiveSourceItem(
            relativePath = "huge_backup.img",
            isDirectory = false,
            sizeBytes = TarGzipArchiveEngine.MAX_USTAR_FILE_SIZE_BYTES + 1L,
            lastModifiedMs = 1_700_000_000_000L,
            openStream = { ByteArrayInputStream(ByteArray(0)) }
        )
        val out = ByteArrayOutputStream()
        try {
            TarGzipArchiveEngine.createTar(
                sources = listOf(oversized),
                output = out,
                gzip = false
            )
            fail("Expected IOException for >8 GiB USTAR entry")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("8 GiB", ignoreCase = true))
        }
    }

    @Test
    fun tarListEntriesEnforcesByteLimitAgainstListingBombs() = runBlocking {
        val payload = ByteArray(64 * 1024) { 'A'.code.toByte() }
        val tarGzOut = ByteArrayOutputStream()
        TarGzipArchiveEngine.createTar(
            sources = listOf(
                ArchiveSourceItem(
                    relativePath = "bomb.bin",
                    isDirectory = false,
                    sizeBytes = payload.size.toLong(),
                    lastModifiedMs = 1_700_000_000_000L,
                    openStream = { ByteArrayInputStream(payload) }
                )
            ),
            output = tarGzOut,
            gzip = true
        )

        val strictPolicy = ArchiveSecurityPolicy(maxTotalExtractedBytes = 16 * 1024L)
        try {
            TarGzipArchiveEngine.listTarEntries(
                input = ByteArrayInputStream(tarGzOut.toByteArray()),
                isGzipped = true,
                policy = strictPolicy
            )
            fail("Expected ArchiveSecurityException during tar.gz listing over byte ceiling")
        } catch (expected: ArchiveSecurityException) {
            assertEquals(ArchiveSecurityViolation.MAX_TOTAL_BYTES_EXCEEDED, expected.violation)
        }
    }

    @Test
    fun archiveExtractionGuardEnforcesCompressionRatioAndMaxEntries() {
        val guard = ArchiveExtractionGuard(
            ArchiveSecurityPolicy(
                maxEntryCount = 2,
                maxCompressionRatio = 50.0,
                ratioCheckThresholdBytes = 1024L
            )
        )
        guard.recordEntryOpened()
        guard.recordEntryOpened()
        try {
            guard.recordEntryOpened()
            fail("Expected MAX_ENTRIES_EXCEEDED")
        } catch (expected: ArchiveSecurityException) {
            assertEquals(ArchiveSecurityViolation.MAX_ENTRIES_EXCEEDED, expected.violation)
        }

        // Zero-byte chunk should never trigger ratio bomb
        guard.recordBytesWritten(chunkBytes = 0, entryExtractedSoFar = 0L, entryCompressedSize = 0L)

        // 2000 bytes expanded from 10 compressed bytes = 200:1 > 50:1
        try {
            guard.recordBytesWritten(chunkBytes = 2000, entryExtractedSoFar = 2000L, entryCompressedSize = 10L)
            fail("Expected COMPRESSION_BOMB_RATIO")
        } catch (expected: ArchiveSecurityException) {
            assertEquals(ArchiveSecurityViolation.COMPRESSION_BOMB_RATIO, expected.violation)
        }
    }

    @Test
    fun archiveExtractionGuardRejectsDrivePrefixNullByteAndTraversal() {
        val guard = ArchiveExtractionGuard()

        val traversal = guard.validateEntryPath("../../etc/passwd")
        assertTrue(traversal is EntryValidationResult.Rejected)
        assertEquals(ArchiveSecurityViolation.PATH_TRAVERSAL, (traversal as EntryValidationResult.Rejected).code)

        val drivePrefix = guard.validateEntryPath("C:\\Windows\\System32\\evil.dll")
        assertTrue(drivePrefix is EntryValidationResult.Rejected)
        assertEquals(ArchiveSecurityViolation.WINDOWS_DRIVE_PREFIX, (drivePrefix as EntryValidationResult.Rejected).code)

        val nullByte = guard.validateEntryPath("safe.txt\u0000.exe")
        assertTrue(nullByte is EntryValidationResult.Rejected)
        assertEquals(ArchiveSecurityViolation.NULL_BYTE, (nullByte as EntryValidationResult.Rejected).code)

        val absPath = guard.validateEntryPath("/root/.ssh/authorized_keys")
        assertTrue(absPath is EntryValidationResult.Rejected)
        assertEquals(ArchiveSecurityViolation.ABSOLUTE_PATH, (absPath as EntryValidationResult.Rejected).code)

        val safe = guard.validateEntryPath("folder/sub/report.txt")
        assertTrue(safe is EntryValidationResult.Safe)
        assertEquals("folder/sub/report.txt", (safe as EntryValidationResult.Safe).normalizedRelativePath)
    }

    @Test
    fun preflightValidatorPrevents64BitAggregateOverflowBypass() {
        val exfatCaps = StorageCapabilities(
            providerName = "USB exFAT",
            canRead = true,
            canWrite = true,
            canCreate = true,
            canRename = true,
            canDelete = true,
            supportsCapacityQuery = true,
            filesystemHint = "exFAT",
            maxSingleFileBytes = null
        )

        // Sum would overflow Long.MAX_VALUE if unchecked, wrapping negative and falsely passing!
        val result = TransferPreflightValidator.validate(
            files = listOf(
                "partA.bin" to (Long.MAX_VALUE - 512L),
                "partB.bin" to 4096L
            ),
            destinationCapabilities = exfatCaps,
            destinationAvailableBytes = 100L * 1024L * 1024L * 1024L
        )
        assertTrue(result is PreflightCheckResult.Failed)
        assertEquals(
            PreflightErrorCode.INSUFFICIENT_FREE_SPACE,
            (result as PreflightCheckResult.Failed).code
        )
        assertEquals(Long.MAX_VALUE, TransferPreflightValidator.saturatedAdd(Long.MAX_VALUE - 10L, 100L))
    }

    @Test
    fun fileSplitPartCountIsOverflowSafeAndHandlesEmptyFiles() {
        assertEquals(0, FileSplitJoinCore.calculatePartCount(0L, 1024L))
        assertEquals(0, FileSplitJoinCore.calculatePartCount(1024L, 0L))
        assertEquals(1, FileSplitJoinCore.calculatePartCount(1024L, 1024L))
        assertEquals(2, FileSplitJoinCore.calculatePartCount(1025L, 1024L))

        // Near Long.MAX_VALUE: old formula (fileSizeBytes + chunkSizeBytes - 1L) overflowed negative!
        val hugeChunk = 4L * 1024L * 1024L * 1024L
        val parts = FileSplitJoinCore.calculatePartCount(Long.MAX_VALUE, hugeChunk)
        assertTrue("Part count must remain positive without 64-bit wraparound", parts > 0)
        assertEquals(Int.MAX_VALUE, parts)
    }

    @Test
    fun fileSplitStreamHonorsCoroutineCancellation() = runBlocking {
        val data = ByteArray(256 * 1024) { (it % 251).toByte() }
        var caughtCancel = false
        val job = launch {
            try {
                FileSplitJoinCore.splitStream(
                    input = ByteArrayInputStream(data),
                    chunkSizeBytes = 32 * 1024L,
                    openPartOutput = { ByteArrayOutputStream() },
                    onProgress = { partIndex, _ ->
                        if (partIndex >= 2) {
                            this.cancel(CancellationException("User cancelled split"))
                        }
                    }
                )
            } catch (_: CancellationException) {
                caughtCancel = true
            }
        }
        job.join()
        assertTrue("splitStream must propagate coroutine cancellation promptly", caughtCancel)
    }

    @Test
    fun textDocumentAtomicSaveReplacesCleanlyWithoutOrphanTempFiles() {
        val tempDir = Files.createTempDirectory("bladerunner_atomic_save_test").toFile()
        try {
            val target = File(tempDir, "notes.txt")
            target.writeText("original content", Charsets.UTF_8)

            TextDocumentIO.saveLocalFileAtomically(target, "updated content v2".toByteArray(Charsets.UTF_8))
            assertEquals("updated content v2", target.readText(Charsets.UTF_8))

            // Empty file replacement must also succeed cleanly
            TextDocumentIO.saveLocalFileAtomically(target, ByteArray(0))
            assertEquals(0L, target.length())

            val leftoverTemps = tempDir.listFiles().orEmpty().filter { it.name.contains(".otg_edit_tmp") }
            assertTrue("No temporary .otg_edit_tmp files should remain after save", leftoverTemps.isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun corruptAndTruncatedZipAndTarIntegrityChecksReportInvalid() = runBlocking {
        // 1. Truncated ZIP stream
        val zipOut = ByteArrayOutputStream()
        ZipArchiveEngine.createZip(
            sources = listOf(
                ArchiveSourceItem(
                    relativePath = "hello.txt",
                    isDirectory = false,
                    sizeBytes = 128L,
                    lastModifiedMs = 1_700_000_000_000L,
                    openStream = { ByteArrayInputStream(ByteArray(128) { 'Z'.code.toByte() }) }
                )
            ),
            output = zipOut,
            compressionLevel = CompressionLevel.NORMAL
        )
        val validZipBytes = zipOut.toByteArray()
        val validZipReport = ZipArchiveEngine.testIntegrity(ByteArrayInputStream(validZipBytes))
        assertTrue("Valid ZIP must pass integrity test", validZipReport.isValid)
        assertEquals(1, validZipReport.entriesChecked)

        val truncatedZip = validZipBytes.copyOf(validZipBytes.size / 2)
        val zipReport = ZipArchiveEngine.testIntegrity(ByteArrayInputStream(truncatedZip))
        assertFalse("Truncated ZIP must fail integrity test", zipReport.isValid)

        val garbageReport = ZipArchiveEngine.testIntegrity(ByteArrayInputStream("NOT A ZIP ARCHIVE".toByteArray()))
        assertFalse("Non-ZIP garbage stream must fail integrity test", garbageReport.isValid)

        // 2. Truncated TAR header block
        val truncatedTar = ByteArray(200) { 0x41 }
        val tarReport = TarGzipArchiveEngine.testTarIntegrity(
            input = ByteArrayInputStream(truncatedTar),
            isGzipped = false
        )
        assertFalse("Truncated TAR header must fail integrity test", tarReport.isValid)

        // 3. Corrupted TAR header checksum
        val validTarOut = ByteArrayOutputStream()
        TarGzipArchiveEngine.createTar(
            sources = listOf(
                ArchiveSourceItem(
                    relativePath = "empty_dir/",
                    isDirectory = true,
                    sizeBytes = 0L,
                    lastModifiedMs = 1_700_000_000_000L
                ),
                ArchiveSourceItem(
                    relativePath = "empty_dir/zero.txt",
                    isDirectory = false,
                    sizeBytes = 0L,
                    lastModifiedMs = 1_700_000_000_000L,
                    openStream = { ByteArrayInputStream(ByteArray(0)) }
                )
            ),
            output = validTarOut,
            gzip = false
        )
        val validTarBytes = validTarOut.toByteArray()
        val validReport = TarGzipArchiveEngine.testTarIntegrity(
            input = ByteArrayInputStream(validTarBytes),
            isGzipped = false
        )
        assertTrue("Valid TAR with empty dir & zero-byte file must pass integrity test", validReport.isValid)
        assertEquals(2, validReport.entriesChecked)

        val corruptedTar = validTarBytes.copyOf()
        corruptedTar[0] = (corruptedTar[0].toInt() xor 0xFF).toByte()
        val badChecksumReport = TarGzipArchiveEngine.testTarIntegrity(
            input = ByteArrayInputStream(corruptedTar),
            isGzipped = false
        )
        assertFalse("Corrupted TAR header checksum must fail integrity test", badChecksumReport.isValid)
    }
}

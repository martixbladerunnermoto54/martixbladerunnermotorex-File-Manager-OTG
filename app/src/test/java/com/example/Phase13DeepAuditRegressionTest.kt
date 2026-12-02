package com.example

import com.example.data.archive.ArchiveExtractionGuard
import com.example.data.archive.ArchiveSecurityException
import com.example.data.archive.ArchiveSecurityPolicy
import com.example.data.archive.ArchiveSecurityViolation
import com.example.data.archive.ArchiveSourceItem
import com.example.data.archive.EntryValidationResult
import com.example.data.archive.TarGzipArchiveEngine
import com.example.data.storage.PreflightCheckResult
import com.example.data.storage.PreflightErrorCode
import com.example.data.storage.StorageCapabilities
import com.example.data.storage.StorageSafetyHelpers
import com.example.data.storage.TransferPreflightValidator
import com.example.data.transfer.TransferPathSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Phase 13 Deep Audit regression tests covering:
 * - Cancellation-safe `StorageSafetyHelpers.runSuspendCatching`
 * - Local, USB, and SAF descendant-directory guards (including prefix non-collisions)
 * - Truncated TAR rejection (`EOFException`) & selective TAR extraction byte accounting
 * - Archive security guard checks (Zip-Slip, drive prefix, null byte, ratio & scan ceilings)
 * - Saturated arithmetic overflow protection & FAT32 4 GiB-1 exact boundary
 */
class Phase13DeepAuditRegressionTest {

    @Test
    fun runSuspendCatching_rethrowsCancellationAndCapturesIOException() {
        var cancellationRethrown = false
        try {
            StorageSafetyHelpers.runSuspendCatching {
                throw CancellationException("user cancelled")
            }
        } catch (_: CancellationException) {
            cancellationRethrown = true
        }
        assertTrue("CancellationException must never be swallowed", cancellationRethrown)

        val ioResult = StorageSafetyHelpers.runSuspendCatching {
            throw IOException("disk full")
        }
        assertTrue(ioResult.isFailure)
        assertTrue(ioResult.exceptionOrNull() is IOException)
    }

    @Test
    fun isSameOrDescendantLocalDir_blocksSelfAndNested_allowsSiblingPrefix() {
        val tempRoot = Files.createTempDirectory("br_audit_local_").toFile()
        try {
            val dir = File(tempRoot, "Photos").apply { mkdirs() }
            val nested = File(dir, "2026/Trips").apply { mkdirs() }
            val siblingPrefix = File(tempRoot, "Photos2").apply { mkdirs() }

            assertTrue(StorageSafetyHelpers.isSameOrDescendantLocalDir(dir, dir))
            assertTrue(StorageSafetyHelpers.isSameOrDescendantLocalDir(dir, nested))
            assertFalse(StorageSafetyHelpers.isSameOrDescendantLocalDir(dir, siblingPrefix))
            assertFalse(StorageSafetyHelpers.isSameOrDescendantLocalDir(nested, dir))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun isSameOrDescendantUsbPath_enforcesDevicePartitionAndSegmentBoundaries() {
        assertTrue(StorageSafetyHelpers.isSameOrDescendantUsbPath(10, 0, "/Docs", 10, 0, "/Docs"))
        assertTrue(StorageSafetyHelpers.isSameOrDescendantUsbPath(10, 0, "/Docs", 10, 0, "/Docs/Work/Sub"))
        assertTrue(StorageSafetyHelpers.isSameOrDescendantUsbPath(10, 0, "/", 10, 0, "/Anything"))

        // Prefix collisions and cross-device/partition must NOT match
        assertFalse(StorageSafetyHelpers.isSameOrDescendantUsbPath(10, 0, "/Docs", 10, 0, "/Docs2"))
        assertFalse(StorageSafetyHelpers.isSameOrDescendantUsbPath(10, 0, "/Docs/Work", 10, 0, "/Docs"))
        assertFalse(StorageSafetyHelpers.isSameOrDescendantUsbPath(10, 0, "/Docs", 11, 0, "/Docs/Work"))
        assertFalse(StorageSafetyHelpers.isSameOrDescendantUsbPath(10, 0, "/Docs", 10, 1, "/Docs/Work"))
    }

    @Test
    fun tarEngine_rejectsTruncatedPayloadWithEofException() = runBlocking {
        val payload = ByteArray(2048) { (it % 251).toByte() }
        val tarOut = ByteArrayOutputStream()
        TarGzipArchiveEngine.createTar(
            sources = listOf(
                ArchiveSourceItem(
                    relativePath = "data/sample.bin",
                    isDirectory = false,
                    sizeBytes = payload.size.toLong(),
                    lastModifiedMs = 1_700_000_000_000L,
                    openStream = { ByteArrayInputStream(payload) }
                )
            ),
            output = tarOut,
            gzip = false
        )
        val fullTar = tarOut.toByteArray()
        // Truncate right in the middle of the 2048-byte entry payload (512 header + 600 bytes)
        val truncatedTar = fullTar.copyOf(512 + 600)

        try {
            TarGzipArchiveEngine.listTarEntries(ByteArrayInputStream(truncatedTar), isGzipped = false)
            fail("Expected EOFException when listing truncated TAR")
        } catch (_: EOFException) {
            // Expected
        }

        val integrity = TarGzipArchiveEngine.testTarIntegrity(ByteArrayInputStream(truncatedTar), isGzipped = false)
        assertFalse("Truncated TAR must fail integrity check", integrity.isValid)

        try {
            TarGzipArchiveEngine.extractTar(
                input = ByteArrayInputStream(truncatedTar),
                isGzipped = false,
                selectedPaths = setOf("other/unselected.txt"),
                ensureDirectory = {},
                writeFileEntry = { _, writer -> writer(ByteArrayOutputStream()) }
            )
            fail("Expected EOFException when skipping truncated TAR entry")
        } catch (_: EOFException) {
            // Expected
        }
    }

    @Test
    fun selectiveTarExtraction_countsOnlyExtractedBytesNotSkippedEntries() = runBlocking {
        val bigPayload = ByteArray(10_000) { 0x41 }
        val smallPayload = "hello-otg".toByteArray(Charsets.UTF_8)
        val tarOut = ByteArrayOutputStream()
        TarGzipArchiveEngine.createTar(
            sources = listOf(
                ArchiveSourceItem(
                    relativePath = "big.bin",
                    isDirectory = false,
                    sizeBytes = bigPayload.size.toLong(),
                    lastModifiedMs = 1_700_000_000_000L,
                    openStream = { ByteArrayInputStream(bigPayload) }
                ),
                ArchiveSourceItem(
                    relativePath = "small.txt",
                    isDirectory = false,
                    sizeBytes = smallPayload.size.toLong(),
                    lastModifiedMs = 1_700_000_000_000L,
                    openStream = { ByteArrayInputStream(smallPayload) }
                )
            ),
            output = tarOut,
            gzip = false
        )

        val extractedFiles = mutableMapOf<String, ByteArray>()
        val result = TarGzipArchiveEngine.extractTar(
            input = ByteArrayInputStream(tarOut.toByteArray()),
            isGzipped = false,
            selectedPaths = setOf("small.txt"),
            ensureDirectory = {},
            writeFileEntry = { segments, writer ->
                val baos = ByteArrayOutputStream()
                writer(baos)
                extractedFiles[segments.joinToString("/")] = baos.toByteArray()
            }
        )

        assertEquals(1, result.extractedFiles)
        assertEquals(smallPayload.size.toLong(), result.extractedBytes)
        assertEquals("hello-otg", String(extractedFiles["small.txt"] ?: ByteArray(0), Charsets.UTF_8))
    }

    @Test
    fun archiveSecurityGuard_blocksZipSlipDrivePrefixNullByteAndScanCeiling() {
        val guard = ArchiveExtractionGuard(
            ArchiveSecurityPolicy(maxTotalExtractedBytes = 1024L, maxDirectoryDepth = 4)
        )

        val traversal = guard.validateEntryPath("../etc/passwd")
        assertTrue(traversal is EntryValidationResult.Rejected)
        assertEquals(ArchiveSecurityViolation.PATH_TRAVERSAL, (traversal as EntryValidationResult.Rejected).code)

        val absolute = guard.validateEntryPath("/root/secret")
        assertTrue(absolute is EntryValidationResult.Rejected)
        assertEquals(ArchiveSecurityViolation.ABSOLUTE_PATH, (absolute as EntryValidationResult.Rejected).code)

        val winDrive = guard.validateEntryPath("C:\\Windows\\system.ini")
        assertTrue(winDrive is EntryValidationResult.Rejected)
        assertEquals(ArchiveSecurityViolation.WINDOWS_DRIVE_PREFIX, (winDrive as EntryValidationResult.Rejected).code)

        val nullByte = guard.validateEntryPath("safe.txt\u0000.exe")
        assertTrue(nullByte is EntryValidationResult.Rejected)
        assertEquals(ArchiveSecurityViolation.NULL_BYTE, (nullByte as EntryValidationResult.Rejected).code)

        // recordBytesScanned does not inflate totalExtractedBytes, yet enforces maxTotalExtractedBytes
        guard.recordBytesScanned(512)
        assertEquals(0L, guard.totalExtractedBytes)
        assertEquals(512L, guard.totalScannedBytes)

        try {
            guard.recordBytesScanned(600)
            fail("Expected ArchiveSecurityException when scanned bytes exceed limit")
        } catch (ex: ArchiveSecurityException) {
            assertEquals(ArchiveSecurityViolation.MAX_TOTAL_BYTES_EXCEEDED, ex.violation)
        }
    }

    @Test
    fun saturatedAddAndFat32ExactBoundary_behaveSafely() {
        assertEquals(Long.MAX_VALUE, TransferPreflightValidator.saturatedAdd(Long.MAX_VALUE - 10L, 100L))
        assertEquals(0L, TransferPreflightValidator.saturatedAdd(-5L, -10L))

        val fat32Caps = StorageCapabilities(
            providerName = "FAT32 USB",
            canWrite = true,
            filesystemHint = "FAT32",
            maxSingleFileBytes = StorageCapabilities.FAT32_MAX_FILE_BYTES
        )

        val atLimit = TransferPreflightValidator.validate(
            files = listOf("exact_max.bin" to 4_294_967_295L),
            destinationCapabilities = fat32Caps,
            destinationAvailableBytes = 10L * 1024L * 1024L * 1024L
        )
        assertTrue(atLimit is PreflightCheckResult.Passed)

        val overLimit = TransferPreflightValidator.validate(
            files = listOf("too_big.bin" to 4_294_967_296L),
            destinationCapabilities = fat32Caps,
            destinationAvailableBytes = 10L * 1024L * 1024L * 1024L
        )
        assertTrue(overLimit is PreflightCheckResult.Failed)
        assertEquals(PreflightErrorCode.FAT32_FILE_TOO_LARGE, (overLimit as PreflightCheckResult.Failed).code)

        // SAF descendant boundary check
        assertTrue(TransferPathSafety.isSameOrDescendantSafDocId("1234-5678:Backup", "1234-5678:Backup/2026"))
        assertFalse(TransferPathSafety.isSameOrDescendantSafDocId("1234-5678:Backup", "1234-5678:Backup2"))
    }
}

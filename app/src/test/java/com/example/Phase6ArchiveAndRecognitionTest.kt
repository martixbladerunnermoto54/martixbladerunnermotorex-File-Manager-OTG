package com.example

import com.example.data.FileCategory
import com.example.data.FileTypeClassifier
import com.example.data.archive.ArchiveCapabilityRegistry
import com.example.data.archive.ArchiveExtractionGuard
import com.example.data.archive.ArchiveFormat
import com.example.data.archive.ArchiveSecurityException
import com.example.data.archive.ArchiveSecurityPolicy
import com.example.data.archive.ArchiveSecurityViolation
import com.example.data.archive.ArchiveSourceItem
import com.example.data.archive.CompressionLevel
import com.example.data.archive.EntryValidationResult
import com.example.data.archive.TarGzipArchiveEngine
import com.example.data.archive.ZipArchiveEngine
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
import java.io.EOFException
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Phase6ArchiveAndRecognitionTest {

    @Test
    fun fileTypeClassifier_detectsMagicBytesAndDisguisedExtensions() {
        val pngHeader = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00
        )
        val pngAsJpg = FileTypeClassifier.classify(
            fileName = "vacation_photo.jpg",
            headerBytes = pngHeader
        )
        assertTrue(pngAsJpg.detectedByMagicBytes)
        assertEquals("image/png", pngAsJpg.mimeType)
        assertEquals(FileCategory.IMAGES, pngAsJpg.category)
        assertNotNull("Expected extension mismatch warning for PNG named .jpg", pngAsJpg.extensionMismatchWarning)

        val rar5Header = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
        val rarAsZip = FileTypeClassifier.classify(
            fileName = "backup.zip",
            headerBytes = rar5Header
        )
        assertEquals(ArchiveFormat.RAR, rarAsZip.archiveFormat)
        assertNotNull("Expected extension mismatch warning for RAR5 named .zip", rarAsZip.extensionMismatchWarning)

        val sevenZHeader = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
        val sevenZ = FileTypeClassifier.classify("bundle.7z", headerBytes = sevenZHeader)
        assertEquals(ArchiveFormat.SEVEN_ZIP, sevenZ.archiveFormat)
        assertNull(sevenZ.extensionMismatchWarning)

        val ustarHeader = ByteArray(512)
        "ustar".toByteArray(Charsets.US_ASCII).copyInto(ustarHeader, destinationOffset = 257)
        val tar = FileTypeClassifier.classify("release.tar", headerBytes = ustarHeader)
        assertEquals(ArchiveFormat.TAR, tar.archiveFormat)
        assertTrue(tar.detectedByMagicBytes)

        val apkZipHeader = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        val apk = FileTypeClassifier.classify("app-release.apk", headerBytes = apkZipHeader)
        assertEquals(FileCategory.APKS, apk.category)
        assertNull(apk.extensionMismatchWarning)
    }

    @Test
    fun archiveCapabilityRegistry_reportsHonestCapabilities() {
        val zipCaps = ArchiveCapabilityRegistry.capabilitiesFor(ArchiveFormat.ZIP)
        assertTrue(zipCaps.canDetect && zipCaps.canBrowse && zipCaps.canExtract && zipCaps.canTestIntegrity && zipCaps.canCreate)

        val tarGzCaps = ArchiveCapabilityRegistry.capabilitiesFor(ArchiveFormat.TAR_GZ)
        assertTrue(tarGzCaps.canDetect && tarGzCaps.canBrowse && tarGzCaps.canExtract && tarGzCaps.canTestIntegrity && tarGzCaps.canCreate)

        val rarCaps = ArchiveCapabilityRegistry.capabilitiesFor(ArchiveFormat.RAR)
        assertTrue(rarCaps.canDetect)
        assertFalse(rarCaps.canBrowse)
        assertFalse(rarCaps.canExtract)
        assertFalse(rarCaps.canCreate)

        val sevenZCaps = ArchiveCapabilityRegistry.capabilitiesFor(ArchiveFormat.SEVEN_ZIP)
        assertTrue(sevenZCaps.canDetect)
        assertFalse(sevenZCaps.canExtract)
        assertFalse(sevenZCaps.canCreate)

        assertEquals(ArchiveFormat.TAR_GZ, ArchiveFormat.fromFileName("logs.tar.gz"))
        assertEquals(ArchiveFormat.TAR_GZ, ArchiveFormat.fromFileName("logs.tgz"))
        assertEquals(ArchiveFormat.GZIP, ArchiveFormat.fromFileName("single.log.gz"))
    }

    @Test
    fun archiveExtractionGuard_blocksZipSlipSymlinksAndDecompressionBombs() {
        val guard = ArchiveExtractionGuard(
            ArchiveSecurityPolicy(
                maxTotalExtractedBytes = 1024L,
                maxEntryCount = 3,
                maxDirectoryDepth = 3,
                maxCompressionRatio = 10.0,
                ratioCheckThresholdBytes = 50L,
                rejectSymlinks = true
            )
        )

        val traversal = guard.validateEntryPath("../../etc/passwd")
        assertTrue(traversal is EntryValidationResult.Rejected)
        assertEquals(ArchiveSecurityViolation.PATH_TRAVERSAL, (traversal as EntryValidationResult.Rejected).code)

        val absPath = guard.validateEntryPath("/system/bin/sh")
        assertTrue(absPath is EntryValidationResult.Rejected)

        val winDrive = guard.validateEntryPath("C:\\Windows\\system32\\cmd.exe")
        assertTrue(winDrive is EntryValidationResult.Rejected)

        val symlink = guard.validateEntryPath("safe/link.txt", isSymlink = true)
        assertTrue(symlink is EntryValidationResult.Rejected)
        assertEquals(ArchiveSecurityViolation.SYMLINK_REJECTED, (symlink as EntryValidationResult.Rejected).code)

        val tooDeep = guard.validateEntryPath("a/b/c/d/file.txt")
        assertTrue(tooDeep is EntryValidationResult.Rejected)
        assertEquals(ArchiveSecurityViolation.MAX_DEPTH_EXCEEDED, (tooDeep as EntryValidationResult.Rejected).code)

        val safe = guard.validateEntryPath("docs/notes.txt")
        assertTrue(safe is EntryValidationResult.Safe)
        assertEquals(listOf("docs", "notes.txt"), (safe as EntryValidationResult.Safe).segments)

        // Ratio bomb check: 200 extracted bytes from 5 compressed bytes (40x > 10x limit)
        var bombViolation: ArchiveSecurityViolation? = null
        try {
            guard.recordBytesWritten(chunkBytes = 200, entryExtractedSoFar = 200L, entryCompressedSize = 5L)
        } catch (se: ArchiveSecurityException) {
            bombViolation = se.violation
        }
        assertEquals(ArchiveSecurityViolation.COMPRESSION_BOMB_RATIO, bombViolation)
    }

    @Test
    fun zipArchiveEngine_createListTestIntegritySelectiveExtractAndSkipTraversal() = runBlocking {
        val alphaBytes = "Alpha payload for BladeRunner OTG".toByteArray(Charsets.UTF_8)
        val betaBytes = "Beta payload repeated ".repeat(50).toByteArray(Charsets.UTF_8)

        val zipOut = ByteArrayOutputStream()
        val count = ZipArchiveEngine.createZip(
            sources = listOf(
                ArchiveSourceItem("docs", isDirectory = true, sizeBytes = 0L, lastModifiedMs = 1_700_000_000_000L),
                ArchiveSourceItem("docs/alpha.txt", false, alphaBytes.size.toLong(), 1_700_000_000_000L) {
                    ByteArrayInputStream(alphaBytes)
                },
                ArchiveSourceItem("docs/beta.txt", false, betaBytes.size.toLong(), 1_700_000_000_000L) {
                    ByteArrayInputStream(betaBytes)
                }
            ),
            output = zipOut,
            compressionLevel = CompressionLevel.MAXIMUM
        )
        assertEquals(2, count)
        val zipBytes = zipOut.toByteArray()

        // List without extracting
        val entries = ZipArchiveEngine.listEntries(ByteArrayInputStream(zipBytes))
        assertEquals(3, entries.size)
        assertTrue(entries.any { it.path == "docs/alpha.txt" })

        // Integrity verification
        val report = ZipArchiveEngine.testIntegrity(ByteArrayInputStream(zipBytes))
        assertTrue("Expected valid ZIP integrity: ${report.errorMessage}", report.isValid)
        assertEquals(3, report.entriesChecked)
        assertEquals((alphaBytes.size + betaBytes.size).toLong(), report.totalUncompressedBytes)

        // Selective extraction: only docs/beta.txt
        val extracted = mutableMapOf<String, ByteArray>()
        val result = ZipArchiveEngine.extractZip(
            input = ByteArrayInputStream(zipBytes),
            selectedPaths = setOf("docs/beta.txt"),
            ensureDirectory = {},
            writeFileEntry = { segs, body ->
                val bos = ByteArrayOutputStream()
                body(bos)
                extracted[segs.joinToString("/")] = bos.toByteArray()
            }
        )
        assertEquals(1, result.extractedFiles)
        assertFalse(extracted.containsKey("docs/alpha.txt"))
        assertArrayEquals(betaBytes, extracted["docs/beta.txt"])

        // Malicious Zip-Slip entry must be skipped safely
        val maliciousZip = ByteArrayOutputStream()
        ZipOutputStream(maliciousZip).use { zos ->
            zos.putNextEntry(ZipEntry("../evil.txt"))
            zos.write("malicious".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("good.txt"))
            zos.write("safe".toByteArray())
            zos.closeEntry()
        }
        val safeExtracted = mutableMapOf<String, ByteArray>()
        val safeRes = ZipArchiveEngine.extractZip(
            input = ByteArrayInputStream(maliciousZip.toByteArray()),
            ensureDirectory = {},
            writeFileEntry = { segs, body ->
                val bos = ByteArrayOutputStream()
                body(bos)
                safeExtracted[segs.joinToString("/")] = bos.toByteArray()
            }
        )
        assertEquals(1, safeRes.extractedFiles)
        assertEquals(1, safeRes.skippedUnsafeEntries)
        assertEquals(setOf("good.txt"), safeExtracted.keys)
    }


    @Test
    fun tarSelectiveExtraction_countsOnlyBytesActuallyWritten() = runBlocking {
        val skippedPayload = "skip-this-payload".toByteArray()
        val selectedPayload = "keep".toByteArray()
        val tarOut = ByteArrayOutputStream()
        TarGzipArchiveEngine.createTar(
            sources = listOf(
                ArchiveSourceItem("skip.bin", false, skippedPayload.size.toLong(), 0L) {
                    ByteArrayInputStream(skippedPayload)
                },
                ArchiveSourceItem("keep.bin", false, selectedPayload.size.toLong(), 0L) {
                    ByteArrayInputStream(selectedPayload)
                }
            ),
            output = tarOut,
            gzip = false
        )

        val result = TarGzipArchiveEngine.extractTar(
            input = ByteArrayInputStream(tarOut.toByteArray()),
            isGzipped = false,
            selectedPaths = setOf("keep.bin"),
            ensureDirectory = {},
            writeFileEntry = { _, body -> body(ByteArrayOutputStream()) }
        )

        assertEquals(1, result.extractedFiles)
        assertEquals(selectedPayload.size.toLong(), result.extractedBytes)
    }

    @Test
    fun tarListing_rejectsTruncatedEntryPayloadInsteadOfAcceptingIt() = runBlocking {
        val payload = ByteArray(128) { it.toByte() }
        val tarOut = ByteArrayOutputStream()
        TarGzipArchiveEngine.createTar(
            sources = listOf(
                ArchiveSourceItem("truncated.bin", false, payload.size.toLong(), 0L) {
                    ByteArrayInputStream(payload)
                }
            ),
            output = tarOut,
            gzip = false
        )
        val truncated = tarOut.toByteArray().copyOf(512 + 32)

        try {
            TarGzipArchiveEngine.listTarEntries(ByteArrayInputStream(truncated), isGzipped = false)
            fail("Expected truncated TAR payload to be rejected.")
        } catch (_: EOFException) {
            // Expected: the parser must not silently desynchronize after a short payload.
        }
    }

    @Test
    fun tarGzipArchiveEngine_roundTripTarGzWithLongNameAndSingleGzip() = runBlocking {
        val longFolder = "nested_directory_with_very_long_name_for_gnu_longlink_verification_" + "x".repeat(45)
        val longFilePath = "$longFolder/manifest_report_2026.json"
        val payload = """{"app":"BLADERUNNER // OTG","phase":6,"pureKotlin":true}""".toByteArray(Charsets.UTF_8)
        val shortPayload = "Short USTAR entry".toByteArray(Charsets.UTF_8)

        val tarGzOut = ByteArrayOutputStream()
        val created = TarGzipArchiveEngine.createTar(
            sources = listOf(
                ArchiveSourceItem(longFolder, isDirectory = true, sizeBytes = 0L, lastModifiedMs = 1_700_000_000_000L),
                ArchiveSourceItem(longFilePath, false, payload.size.toLong(), 1_700_000_000_000L) {
                    ByteArrayInputStream(payload)
                },
                ArchiveSourceItem("readme.txt", false, shortPayload.size.toLong(), 1_700_000_000_000L) {
                    ByteArrayInputStream(shortPayload)
                }
            ),
            output = tarGzOut,
            gzip = true
        )
        assertEquals(2, created)
        val tarGzBytes = tarGzOut.toByteArray()

        // Browse entries without extraction
        val listed = TarGzipArchiveEngine.listTarEntries(ByteArrayInputStream(tarGzBytes), isGzipped = true)
        assertEquals(3, listed.size)
        assertTrue(listed.any { it.path == longFilePath })

        // Integrity test
        val integrity = TarGzipArchiveEngine.testTarIntegrity(ByteArrayInputStream(tarGzBytes), isGzipped = true)
        assertTrue("Expected valid TAR.GZ integrity: ${integrity.errorMessage}", integrity.isValid)
        assertEquals(3, integrity.entriesChecked)

        // Selective extract of the GNU-LongName entry
        val extracted = mutableMapOf<String, ByteArray>()
        val extRes = TarGzipArchiveEngine.extractTar(
            input = ByteArrayInputStream(tarGzBytes),
            isGzipped = true,
            selectedPaths = setOf(longFilePath),
            ensureDirectory = {},
            writeFileEntry = { segs, body ->
                val bos = ByteArrayOutputStream()
                body(bos)
                extracted[segs.joinToString("/")] = bos.toByteArray()
            }
        )
        assertEquals(1, extRes.extractedFiles)
        assertArrayEquals(payload, extracted[longFilePath])

        // Single-file GZIP round-trip & integrity test
        val gzOut = ByteArrayOutputStream()
        GZIPOutputStream(gzOut).use { it.write(payload) }
        val gzBytes = gzOut.toByteArray()

        val gzReport = TarGzipArchiveEngine.testSingleGzipIntegrity(ByteArrayInputStream(gzBytes))
        assertTrue(gzReport.isValid)
        assertEquals(payload.size.toLong(), gzReport.totalUncompressedBytes)

        val decompressed = ByteArrayOutputStream()
        val decompressedLen = TarGzipArchiveEngine.extractSingleGzip(ByteArrayInputStream(gzBytes), decompressed)
        assertEquals(payload.size.toLong(), decompressedLen)
        assertArrayEquals(payload, decompressed.toByteArray())
    }
}

package com.example

import com.example.data.BatchRenameEntryInput
import com.example.data.BatchRenamePlanner
import com.example.data.BatchRenameRule
import com.example.data.FileHashes
import com.example.data.analysis.ChecksumSidecarFormat
import com.example.data.analysis.ChecksumSidecarGenerator
import com.example.data.analysis.DuplicateCandidate
import com.example.data.analysis.DuplicateDetectorCore
import com.example.data.analysis.MediaCodecInspector
import com.example.data.analysis.PdfAndApkInspector
import com.example.data.archive.ZipCryptoEngine
import com.example.data.archive.ZipPasswordException
import com.example.data.storage.AndroidStorageTier
import com.example.data.storage.StorageAccessSnapshot
import com.example.data.transfer.TransferRecoveryStore
import com.example.data.usb.DeviceDiagnosticExporter
import com.example.data.usb.DiagnosticReportPayload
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
import java.util.concurrent.atomic.AtomicInteger

class Phase12InspectorsArchiveAndDiagnosticsTest {

    @Test
    fun zipCryptoEngineRoundTripsEncryptedZipAndRejectsWrongPassword() = runBlocking {
        val secretContent = "BladeRunner OTG Pure-Kotlin ZipCrypto payload 2026!".repeat(40).toByteArray(Charsets.UTF_8)
        val zipBytes = ZipCryptoEngine.createEncryptedZip(
            entries = mapOf("docs/secret_notes.txt" to secretContent),
            password = "BladeRunner#2026".toCharArray(),
            deflate = true
        )

        // Inspect without password
        val summary = ZipCryptoEngine.inspectZip(openStream = { ByteArrayInputStream(zipBytes) })
        assertTrue(summary.hasEncryptedEntries)
        assertTrue(summary.hasTraditionalPkware)
        assertFalse(summary.hasWinZipAes)
        assertEquals(1, summary.entries.size)
        assertTrue(summary.entries[0].isEncrypted)

        // Extract with correct password
        val extractedMap = LinkedHashMap<String, ByteArray>()
        val result = ZipCryptoEngine.extractEncryptedZip(
            openStream = { ByteArrayInputStream(zipBytes) },
            password = "BladeRunner#2026".toCharArray(),
            ensureDirectory = {},
            writeFileEntry = { segs, body ->
                val baos = ByteArrayOutputStream()
                body(baos)
                extractedMap[segs.joinToString("/")] = baos.toByteArray()
            }
        )
        assertEquals(1, result.extractedFiles)
        assertArrayEquals(secretContent, extractedMap["docs/secret_notes.txt"])

        // Reject wrong password cleanly
        var wrongPasswordRejected = false
        try {
            ZipCryptoEngine.extractEncryptedZip(
                openStream = { ByteArrayInputStream(zipBytes) },
                password = "WrongPassword!".toCharArray(),
                ensureDirectory = {},
                writeFileEntry = { _, body -> body(ByteArrayOutputStream()) }
            )
        } catch (_: ZipPasswordException) {
            wrongPasswordRejected = true
        }
        assertTrue("Expected ZipPasswordException for incorrect password", wrongPasswordRejected)
    }

    @Test
    fun batchRenamePlannerHandlesRegexLiteralInvalidRegexAndCollisions() {
        val inputs = listOf(
            BatchRenameEntryInput("1", "IMG_2026_01.jpg", false),
            BatchRenameEntryInput("2", "IMG_2026_02.jpg", false)
        )

        // Regex capture group replacement
        val regexPlan = BatchRenamePlanner.buildPlan(
            inputs = inputs,
            rule = BatchRenameRule(
                findText = "IMG_(\\d{4})_(\\d{2})",
                replaceText = "Photo_$1-$2",
                useRegex = true
            )
        )
        assertNull(regexPlan.regexError)
        assertTrue(regexPlan.canApply)
        assertEquals("Photo_2026-01.jpg", regexPlan.items[0].targetName)
        assertEquals("Photo_2026-02.jpg", regexPlan.items[1].targetName)

        // Invalid regex returns clean error without crashing
        val invalidPlan = BatchRenamePlanner.buildPlan(
            inputs = inputs,
            rule = BatchRenameRule(findText = "[unclosed(", replaceText = "x", useRegex = true)
        )
        assertNotNull(invalidPlan.regexError)
        assertFalse(invalidPlan.canApply)

        // Duplicate output filename collision detection
        val collisionPlan = BatchRenamePlanner.buildPlan(
            inputs = inputs,
            rule = BatchRenameRule(findText = "IMG_2026_\\d+", replaceText = "same", useRegex = true)
        )
        assertFalse(collisionPlan.canApply)
        assertTrue(collisionPlan.collisionNames.contains("same.jpg"))
        assertTrue(collisionPlan.items.all { it.hasCollision })
    }

    @Test
    fun checksumSidecarGeneratorFormatsGnuCoreutilsOutput() {
        val hashes = FileHashes(
            md5 = "D41D8CD98F00B204E9800998ECF8427E",
            sha1 = "DA39A3EE5E6B4B0D3255BFEF95601890AFD80709",
            sha256 = "E3B0C44298FC1C149AFBF4C8996FB92427AE41E4649B934CA495991B7852B855"
        )
        assertEquals("movie.mkv.sha256", ChecksumSidecarGenerator.sidecarFileName("movie.mkv", ChecksumSidecarFormat.SHA256))
        assertEquals("movie.mkv.md5", ChecksumSidecarGenerator.sidecarFileName("movie.mkv", ChecksumSidecarFormat.MD5))
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855  movie.mkv\n",
            ChecksumSidecarGenerator.formatSidecarContent("movie.mkv", hashes, ChecksumSidecarFormat.SHA256)
        )
        assertEquals(
            "d41d8cd98f00b204e9800998ecf8427e  movie.mkv\n",
            ChecksumSidecarGenerator.formatSidecarContent("movie.mkv", hashes, ChecksumSidecarFormat.MD5)
        )
    }

    @Test
    fun threeStageDuplicateDetectorSkipsFullHashWhenLargeFileHeadOrTailDiffers() = runBlocking {
        val bigSize = 300 * 1024 // 300 KiB (> 128 KiB threshold)
        val fileA = ByteArray(bigSize) { (it % 251).toByte() }
        val fileB = fileA.copyOf() // exact duplicate of A
        val fileC = fileA.copyOf().also { it[bigSize - 10] = (it[bigSize - 10].toInt() xor 0xFF).toByte() } // tail differs!

        data class MemCand(override val id: String, override val name: String, val data: ByteArray) : DuplicateCandidate {
            override val sizeBytes: Long get() = data.size.toLong()
        }

        val candidates = listOf(
            MemCand("a", "clip_a.mp4", fileA),
            MemCand("b", "clip_b.mp4", fileB),
            MemCand("c", "clip_c.mp4", fileC)
        )

        val fullHashedIds = mutableListOf<String>()
        val fullHashCount = AtomicInteger(0)
        val groups = DuplicateDetectorCore.findDuplicates(
            candidates = candidates,
            openStream = { ByteArrayInputStream(it.data) },
            onFullHashAttempt = {
                fullHashCount.incrementAndGet()
                fullHashedIds.add(it.id)
            }
        )

        // Only A and B survived Stage 2 partial fingerprint -> C must NEVER enter Stage 3 full hash!
        assertEquals(1, groups.size)
        assertEquals(listOf("a", "b"), groups[0].entries.map { it.id })
        assertEquals(2, fullHashCount.get())
        assertFalse("File C should be filtered out in Stage 2 without full hash", "c" in fullHashedIds)
    }

    @Test
    fun diagnosticReportAndHelpersFormatCleanlyAndSurviveMalformedCheckpoint() {
        assertEquals("H.265 / HEVC", MediaCodecInspector.friendlyCodecName("video/hevc"))
        assertEquals("AV1", MediaCodecInspector.friendlyCodecName("video/av01"))
        assertEquals("Opus", MediaCodecInspector.friendlyCodecName("audio/opus"))

        val fp = PdfAndApkInspector.formatSha256Fingerprint("test-cert".toByteArray())
        assertEquals(95, fp.length) // 32 bytes * 2 hex chars + 31 colons

        val report = DeviceDiagnosticExporter.formatReportText(
            DiagnosticReportPayload(
                appVersionName = "0.7.1-universal-remix",
                appVersionCode = 4,
                manufacturer = "Realme",
                model = "RMX3998",
                androidRelease = "16",
                apiLevel = 36,
                supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
                hasUsbHostFeature = true,
                hasLeanbackTvFeature = false,
                storageAccess = StorageAccessSnapshot(
                    sdkInt = 36,
                    tier = AndroidStorageTier.MODERN_HARDENED_USB,
                    isAllFilesAccessSupported = true,
                    hasAllFilesAccess = false,
                    needsLegacyRuntimePermissions = false,
                    hasLegacyStoragePermissions = true,
                    osRestrictionAdvisory = "SAF active"
                ),
                internalStorage = null,
                externalVolumes = emptyList(),
                usbHardwareDevices = emptyList(),
                mountedUsbPartitions = emptyList(),
                virtualSandboxEnabled = true
            )
        )
        assertTrue(report.contains("0.7.1-universal-remix"))
        assertTrue(report.contains("Zero INTERNET Permission"))
        assertTrue(report.contains("RMX3998"))
        assertTrue(report.contains("ENABLED (Preview Mode)"))

        // Malformed cold-start checkpoint recovers cleanly to null
        assertNull(TransferRecoveryStore.deserializeCheckpoint("corrupt|broken|fields"))
        assertNull(TransferRecoveryStore.deserializeCheckpoint(""))
    }

    @Test
    fun zipCryptoEngineStreamsMultiChunkDeflatedPayloadWithoutCorruption() = runBlocking {
        // Generate pseudo-random incompressible payload > 160 KiB so the deflated stream
        // crosses multiple 64 KiB decrypt/inflate buffer boundaries.
        val rng = java.util.Random(20260701L)
        val largePayload = ByteArray(180 * 1024).also { rng.nextBytes(it) }
        val pwd = "MultiChunk!Pass99".toCharArray()
        val zipBytes = ZipCryptoEngine.createEncryptedZip(
            entries = mapOf("bin/random_180k.dat" to largePayload),
            password = pwd,
            deflate = true
        )

        val extracted = LinkedHashMap<String, ByteArray>()
        val result = ZipCryptoEngine.extractEncryptedZip(
            openStream = { ByteArrayInputStream(zipBytes) },
            password = "MultiChunk!Pass99".toCharArray(),
            ensureDirectory = {},
            writeFileEntry = { segs, body ->
                val baos = ByteArrayOutputStream()
                body(baos)
                extracted[segs.joinToString("/")] = baos.toByteArray()
            }
        )
        assertEquals(1, result.extractedFiles)
        assertArrayEquals(largePayload, extracted["bin/random_180k.dat"])
    }
}

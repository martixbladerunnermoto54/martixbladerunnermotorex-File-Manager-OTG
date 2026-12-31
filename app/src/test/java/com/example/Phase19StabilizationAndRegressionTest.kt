package com.example

import android.net.Uri
import com.example.data.apk.ApkXapkConverterEngine
import com.example.data.archive.ArchiveSecurityException
import com.example.data.archive.ArchiveSecurityViolation
import com.example.data.storage.ActiveUsbPartitionDescriptor
import com.example.data.storage.PersistedSafGrantDescriptor
import com.example.data.storage.StorageCapabilities
import com.example.data.storage.StorageDiagnosticMapper
import com.example.data.storage.StorageErrorCode
import com.example.data.storage.StorageSafetyHelpers
import com.example.data.storage.WriteRecoveryAction
import com.example.data.storage.WriteRouteKind
import com.example.data.storage.WriteRouteResolution
import com.example.data.storage.WriteRouteResolver
import com.example.data.usb.ExFatReadOnlyFileSystem
import com.example.data.usb.NtfsBinaryCodec
import com.example.data.usb.NtfsMountMode
import com.example.data.usb.NtfsSafetyFlag
import com.example.data.usb.NtfsSafetyInspector
import com.example.data.usb.NtfsSafetyReport
import com.example.data.usb.PartitionScheme
import com.example.data.usb.RawBlockSession
import com.example.data.usb.StorageCompatibilityEngine
import com.example.data.usb.UsbPartitionDescriptor
import com.example.data.usb.UserspaceFilesystemDetector
import com.example.data.usb.UserspaceFsType
import com.example.data.usb.UserspaceVolumeInfo
import com.example.data.usb.VirtualSandboxFileSystem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Phase 19 Stabilization & Regression Test Suite:
 * 1. Pure-Kotlin exFAT Full Read/Write (createDir, multi-cluster writeFile, read back, rename, move, delete, remount)
 * 2. NTFS Safety Inspector (clean, dirty 0x0001, resize log 0x0002, hiberfil.sys HIBR/WAKE, $LogFile, timeout, exception, lock toggle)
 * 3. Bidirectional APK <-> XAPK Converter (single APK round-trip SHA-256, multi-split APKs + OBB, Zip-Slip rejection)
 * 4. WriteRouteResolver & StorageDiagnosticMapper deterministic routing & classification
 * 5. OEM SAF temp naming & FAT32 4 GiB-1 boundary verification
 */
class Phase19StabilizationAndRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class MemoryBlockSession(
        private val bytes: ByteArray,
        override val sectorSizeBytes: Int = 512,
        override val isReadOnly: Boolean = false
    ) : RawBlockSession {
        override val totalSectors: Long = (bytes.size / sectorSizeBytes).toLong()
        var syncCount: Int = 0

        override fun readSectors(lba: Long, sectorCount: Int, destination: ByteArray): Int {
            val start = (lba * sectorSizeBytes).toInt()
            val len = sectorCount * sectorSizeBytes
            System.arraycopy(bytes, start, destination, 0, len)
            return len
        }

        override fun writeSectors(lba: Long, sectorCount: Int, source: ByteArray): Int {
            if (isReadOnly) throw IOException("Read-only block device")
            val start = (lba * sectorSizeBytes).toInt()
            val len = sectorCount * sectorSizeBytes
            System.arraycopy(source, 0, bytes, start, len)
            return len
        }

        override fun syncCache(): Boolean {
            syncCount++
            return true
        }

        override fun close() {}
    }

    private fun putU16Le(buf: ByteArray, off: Int, value: Int) {
        buf[off] = (value and 0xFF).toByte()
        buf[off + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun putU32Le(buf: ByteArray, off: Int, value: Long) {
        buf[off] = (value and 0xFFL).toByte()
        buf[off + 1] = ((value ushr 8) and 0xFFL).toByte()
        buf[off + 2] = ((value ushr 16) and 0xFFL).toByte()
        buf[off + 3] = ((value ushr 24) and 0xFFL).toByte()
    }

    private fun putU64Le(buf: ByteArray, off: Int, value: Long) {
        putU32Le(buf, off, value and 0xFFFFFFFFL)
        putU32Le(buf, off + 4, (value ushr 32) and 0xFFFFFFFFL)
    }

    /**
     * Builds a valid synthetic exFAT partition image with:
     * - 512 bytes/sector, 2 sectors/cluster (1024-byte clusters), 256 data clusters
     * - Cluster 2: Allocation Bitmap (`0x81`) marking clusters 2 (bitmap) and 3 (root) used
     * - Cluster 3: Root Directory containing Volume Label (`0x83`) + Allocation Bitmap (`0x81`)
     */
    private fun buildSyntheticWritableExFatImage(label: String = "BR_EXFAT_RW"): ByteArray {
        val sectorSize = 512
        val spc = 2
        val clusterSize = sectorSize * spc // 1024 bytes
        val fatOffsetSectors = 24L
        val clusterHeapOffsetSectors = 64L
        val clusterCount = 256L
        val totalSectors = (clusterHeapOffsetSectors + clusterCount * spc + 16L).toInt()
        val disk = ByteArray(totalSectors * sectorSize)

        // Boot sector (VBR)
        "EXFAT   ".toByteArray(Charsets.US_ASCII).copyInto(disk, 3)
        putU32Le(disk, 80, fatOffsetSectors)
        putU32Le(disk, 88, clusterHeapOffsetSectors)
        putU32Le(disk, 92, clusterCount)
        putU32Le(disk, 96, 3L) // rootCluster = 3
        disk[108] = 9 // 2^9 = 512 bytes/sector
        disk[109] = 1 // 2^1 = 2 sectors/cluster
        disk[510] = 0x55
        disk[511] = 0xAA.toByte()

        // FAT entries for clusters 0,1 (media), 2 (bitmap EOF), 3 (root EOF)
        val fatBase = (fatOffsetSectors * sectorSize).toInt()
        putU32Le(disk, fatBase + 0 * 4, 0xFFFFFFF8L)
        putU32Le(disk, fatBase + 1 * 4, 0xFFFFFFFFL)
        putU32Le(disk, fatBase + 2 * 4, 0xFFFFFFFFL)
        putU32Le(disk, fatBase + 3 * 4, 0xFFFFFFFFL)

        // Cluster 2: Allocation Bitmap (32 bytes = 256 bits), bits 0 (cluster 2) and 1 (cluster 3) = 1
        val bmpOffset = ((clusterHeapOffsetSectors + (2L - 2L) * spc) * sectorSize).toInt()
        disk[bmpOffset] = 0x03.toByte()

        // Cluster 3: Root Directory
        val rootOffset = ((clusterHeapOffsetSectors + (3L - 2L) * spc) * sectorSize).toInt()
        // Slot 0: 0x83 Volume Label
        disk[rootOffset] = 0x83.toByte()
        val trimmedLabel = label.take(11)
        disk[rootOffset + 1] = trimmedLabel.length.toByte()
        for (i in trimmedLabel.indices) {
            putU16Le(disk, rootOffset + 2 + i * 2, trimmedLabel[i].code)
        }
        // Slot 1: 0x81 Allocation Bitmap Entry
        val bmpEntryOff = rootOffset + 32
        disk[bmpEntryOff] = 0x81.toByte()
        disk[bmpEntryOff + 1] = 0x00 // bitmap flags
        putU32Le(disk, bmpEntryOff + 20, 2L) // firstCluster = 2
        putU64Le(disk, bmpEntryOff + 24, 32L) // dataLength = 32 bytes (256 clusters)

        return disk
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    // =========================================================================
    // 1. PURE-KOTLIN EXFAT FULL READ/WRITE TESTS
    // =========================================================================

    @Test
    fun exFatFullReadWriteSupportsCreateWriteRenameMoveDeleteAndRemount() {
        val disk = buildSyntheticWritableExFatImage("EXFAT_PRO")
        val session = MemoryBlockSession(disk)
        val part = UsbPartitionDescriptor(0, PartitionScheme.MBR, 0L, (disk.size / 512).toLong(), typeHint = "exFAT")

        val fs = UserspaceFilesystemDetector.detectAndMount(session, part).getOrThrow()
        assertEquals(UserspaceFsType.EXFAT, fs.volumeInfo.fsType)
        assertEquals("EXFAT_PRO", fs.volumeInfo.volumeLabel)
        assertFalse("Writable exFAT volume must mount Read/Write", fs.volumeInfo.isReadOnly)
        val initialFree = fs.volumeInfo.freeBytes
        assertTrue(initialFree > 200_000L)

        // 1. Create nested directories
        val moviesDir = fs.createDirectory("/", "Movies 4K")
        assertTrue(moviesDir.isDirectory)
        assertEquals("/Movies 4K", moviesDir.path)
        fs.createDirectory("/Movies 4K", "Archive")

        // 2. Write multi-cluster file (5.5 KB across 6 clusters) and verify byte-exact readback
        val payload = ByteArray(5600) { idx -> ((idx * 37 + 13) and 0xFF).toByte() }
        var reportedBytes = 0L
        val written = fs.writeFile(
            parentPath = "/Movies 4K",
            name = "LongFilename_exFAT_Video_Test_2026.mp4",
            inputStream = ByteArrayInputStream(payload),
            expectedSizeBytes = payload.size.toLong(),
            onBytesWritten = { reportedBytes = it }
        )
        assertEquals(payload.size.toLong(), written.sizeBytes)
        assertEquals(payload.size.toLong(), reportedBytes)
        assertTrue(fs.volumeInfo.freeBytes < initialFree)
        assertArrayEquals(
            payload,
            fs.openInputStream("/Movies 4K/LongFilename_exFAT_Video_Test_2026.mp4").use { it.readBytes() }
        )

        // 3. Rename file in-place (O(1) entry-set swap, zero cluster copy)
        assertTrue(fs.rename("/Movies 4K/LongFilename_exFAT_Video_Test_2026.mp4", "Final_Cut.mp4"))
        assertNull(fs.stat("/Movies 4K/LongFilename_exFAT_Video_Test_2026.mp4"))
        assertArrayEquals(payload, fs.openInputStream("/Movies 4K/Final_Cut.mp4").use { it.readBytes() })

        // 4. Atomic move into subdirectory
        assertTrue(fs.move("/Movies 4K/Final_Cut.mp4", "/Movies 4K/Archive", "Moved_Final_Cut.mp4"))
        assertNull(fs.stat("/Movies 4K/Final_Cut.mp4"))
        assertArrayEquals(payload, fs.openInputStream("/Movies 4K/Archive/Moved_Final_Cut.mp4").use { it.readBytes() })

        // 5. Remount fresh from raw disk bytes to verify on-disk exFAT persistence
        assertTrue(fs.sync())
        assertTrue(session.syncCount >= 1)
        val remounted = UserspaceFilesystemDetector.detectAndMount(MemoryBlockSession(disk), part).getOrThrow()
        assertFalse(remounted.volumeInfo.isReadOnly)
        assertArrayEquals(payload, remounted.openInputStream("/Movies 4K/Archive/Moved_Final_Cut.mp4").use { it.readBytes() })

        // 6. Recursive directory delete restores allocated clusters
        assertTrue(remounted.delete("/Movies 4K"))
        assertNull(remounted.stat("/Movies 4K"))
        assertEquals(initialFree, remounted.volumeInfo.freeBytes)
    }

    @Test
    fun exFatCompatibilityEngineReportsDirectReadWrite() {
        val report = StorageCompatibilityEngine.evaluate(
            driveLabel = "SAMSUNG_EXFAT",
            detectedFs = UserspaceFsType.EXFAT,
            partitionScheme = PartitionScheme.GPT,
            hasOsKernelMount = false,
            hasSafAccess = false
        )
        assertFalse(report.isReadOnly)
        assertTrue(report.bladeRunnerAccessLabel.contains("Read/Write"))
        assertTrue(report.summaryMessage.contains("exFAT"))
    }

    // =========================================================================
    // 2. NTFS SAFETY INSPECTOR & LOCK CONTROLS
    // =========================================================================

    @Test
    fun ntfsSafetyInspectorDetectsCleanDirtyResizeHibernationLogFileAndTimeout() {
        // Clean NTFS volume
        val cleanLog = ByteArray(96).apply {
            "RSTR".toByteArray(Charsets.US_ASCII).copyInto(this, 0)
            putU16Le(this, 24, 48) // restart_area_offset
            putU16Le(this, 48 + 12, 0xFFFF) // client_in_use_list = NO_CLIENT -> clean
        }
        val clean = NtfsSafetyInspector.inspect(
            isHardwareReadOnly = false,
            hasWritableMetadata = true,
            readVolumeInfoFlags = { 0 },
            readHiberfilHeader = { ByteArray(16) }, // all zeroes = not hibernated
            readLogFileHeader = { cleanLog }
        )
        assertEquals(NtfsMountMode.READ_WRITE, clean.mountMode)
        assertTrue(clean.isCleanForWrite)
        assertFalse(clean.shouldShowDirtyProtectionBanner)

        // Dirty bit 0x0001
        val dirty = NtfsSafetyInspector.inspect(
            isHardwareReadOnly = false,
            hasWritableMetadata = true,
            readVolumeInfoFlags = { NtfsBinaryCodec.VOLUME_FLAG_DIRTY },
            readHiberfilHeader = { null },
            readLogFileHeader = { cleanLog }
        )
        assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, dirty.mountMode)
        assertTrue(NtfsSafetyFlag.VOLUME_IS_DIRTY in dirty.flags)
        assertEquals(NtfsSafetyReport.DIRTY_BANNER_TITLE, dirty.bannerTitle)
        assertEquals(NtfsSafetyReport.DIRTY_BANNER_MESSAGE, dirty.bannerMessage)

        // Resize log flag 0x0002
        val resizeFlag = NtfsSafetyInspector.inspect(
            isHardwareReadOnly = false,
            hasWritableMetadata = true,
            readVolumeInfoFlags = { NtfsBinaryCodec.VOLUME_FLAG_RESIZE_LOG_FILE },
            readHiberfilHeader = { null },
            readLogFileHeader = { cleanLog }
        )
        assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, resizeFlag.mountMode)
        assertTrue(NtfsSafetyFlag.VOLUME_RESIZE_LOG_FILE in resizeFlag.flags)

        // Active Windows Fast Startup ("HIBR" and "WAKE")
        for (sig in listOf("HIBR", "WAKE")) {
            val hiber = NtfsSafetyInspector.inspect(
                isHardwareReadOnly = false,
                hasWritableMetadata = true,
                readVolumeInfoFlags = { 0 },
                readHiberfilHeader = { sig.toByteArray(Charsets.US_ASCII) + ByteArray(12) },
                readLogFileHeader = { cleanLog }
            )
            assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, hiber.mountMode)
            assertTrue(hiber.isHibernated)
            assertTrue(NtfsSafetyFlag.HIBERNATION_ACTIVE in hiber.flags)
        }

        // Unclean $LogFile (active client in-use list != 0xFFFF)
        val dirtyLog = ByteArray(96).apply {
            "RSTR".toByteArray(Charsets.US_ASCII).copyInto(this, 0)
            putU16Le(this, 24, 48)
            putU16Le(this, 48 + 12, 0x0000) // client 0 in use -> unclean
        }
        val uncleanLogReport = NtfsSafetyInspector.inspect(
            isHardwareReadOnly = false,
            hasWritableMetadata = true,
            readVolumeInfoFlags = { 0 },
            readHiberfilHeader = { null },
            readLogFileHeader = { dirtyLog }
        )
        assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, uncleanLogReport.mountMode)
        assertTrue(uncleanLogReport.isLogFileUnclean)
        assertTrue(NtfsSafetyFlag.UNCLEAN_LOG_FILE in uncleanLogReport.flags)

        // Exception during inspection -> safe READ_ONLY_DIRTY_FALLBACK
        val failedReport = NtfsSafetyInspector.inspect(
            isHardwareReadOnly = false,
            hasWritableMetadata = true,
            readVolumeInfoFlags = { throw IOException("SCSI bus stall") },
            readHiberfilHeader = { null },
            readLogFileHeader = { null }
        )
        assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, failedReport.mountMode)
        assertTrue(NtfsSafetyFlag.INSPECTION_FAILED in failedReport.flags)

        // Timeout during inspection -> safe READ_ONLY_DIRTY_FALLBACK
        val timedOut = NtfsSafetyInspector.inspect(
            isHardwareReadOnly = false,
            hasWritableMetadata = true,
            readVolumeInfoFlags = {
                Thread.sleep(80L)
                0
            },
            readHiberfilHeader = { null },
            readLogFileHeader = { null },
            timeoutMs = 20L
        )
        assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, timedOut.mountMode)
        assertTrue(timedOut.inspectionTimedOut)
    }

    @Test
    fun virtualSandboxNtfsSupportsPerSessionForceReadOnlyToggle() {
        val sandbox = VirtualSandboxFileSystem(
            volumeInfo = UserspaceVolumeInfo(
                fsType = UserspaceFsType.NTFS,
                volumeLabel = "SANDBOX_NTFS",
                totalBytes = 1024L * 1024L * 1024L,
                freeBytes = 512L * 1024L * 1024L,
                isReadOnly = false,
                maxSingleFileBytes = null,
                ntfsMountMode = NtfsMountMode.READ_WRITE,
                ntfsSafetyReport = NtfsSafetyReport.clean()
            ),
            initialFiles = emptyMap()
        )
        assertFalse(sandbox.volumeInfo.isReadOnly)
        assertEquals(NtfsMountMode.READ_WRITE, sandbox.volumeInfo.ntfsMountMode)

        // Lock Read-Only for session
        assertTrue(sandbox.setUserReadOnlyLock(true))
        assertTrue(sandbox.volumeInfo.isReadOnly)
        assertEquals(NtfsMountMode.READ_ONLY_USER_LOCKED, sandbox.volumeInfo.ntfsMountMode)
        assertTrue(runCatching { sandbox.createDirectory("/", "Blocked") }.isFailure)

        // Unlock back to Read/Write
        assertTrue(sandbox.setUserReadOnlyLock(false))
        assertFalse(sandbox.volumeInfo.isReadOnly)
        assertEquals(NtfsMountMode.READ_WRITE, sandbox.volumeInfo.ntfsMountMode)
        sandbox.createDirectory("/", "Allowed")
        assertNotNull(sandbox.stat("/Allowed"))
    }

    // =========================================================================
    // 3. BIDIRECTIONAL APK <-> XAPK CONVERTER TESTS
    // =========================================================================

    @Test
    fun apkToXapkAndXapkToApkSingleFileRoundTripPreservesExactSha256() {
        val workDir = tempFolder.newFolder("apk_roundtrip")
        val originalApk = File(workDir, "SuperPlayer.apk")
        val apkBytes = ByteArray(128 * 1024) { idx -> ((idx * 19 + 7) and 0xFF).toByte() }
        originalApk.writeBytes(apkBytes)
        val originalSha = sha256Hex(apkBytes)

        // 1. APK -> XAPK
        val outXapk = File(workDir, "SuperPlayer.xapk")
        val packResult = ApkXapkConverterEngine.convertLocalApksToXapk(
            apkFiles = listOf(originalApk),
            outputXapkFile = outXapk,
            packageName = "com.example.superplayer",
            appName = "SuperPlayer",
            versionCode = 42L,
            versionName = "4.2.0"
        )
        assertTrue(outXapk.exists() && outXapk.length() > 0L)
        assertEquals("SuperPlayer.xapk", packResult.outputName)
        assertEquals("com.example.superplayer", packResult.packageName)

        // 2. XAPK -> APK
        val extractDir = File(workDir, "out_apk")
        val extractResult = ApkXapkConverterEngine.convertLocalXapkToApks(
            xapkFile = outXapk,
            outputDir = extractDir,
            baseOutputName = "SuperPlayer_Converted"
        )
        assertEquals(1, extractResult.outputFileCount)
        assertEquals("com.example.superplayer", extractResult.packageName)
        val extractedApk = File(extractDir, "SuperPlayer_Converted.apk")
        assertTrue(extractedApk.exists())
        assertEquals(originalSha, sha256Hex(extractedApk.readBytes()))
    }

    @Test
    fun multiSplitApksAndObbRoundTripAndManifestJsonParsingWorkCleanly() {
        val workDir = tempFolder.newFolder("split_xapk")
        val baseApk = File(workDir, "base.apk").apply { writeBytes("BASE_APK_DATA_12345".toByteArray()) }
        val arm64Apk = File(workDir, "config.arm64_v8a.apk").apply { writeBytes("ARM64_SPLIT_DATA".toByteArray()) }
        val dpiApk = File(workDir, "config.xhdpi.apk").apply { writeBytes("XHDPI_SPLIT_DATA".toByteArray()) }
        val obbFile = File(workDir, "main.10.com.demo.game.obb").apply { writeBytes("OBB_ASSET_PACK_DATA".toByteArray()) }

        val xapkFile = File(workDir, "DemoGame.xapk")
        ApkXapkConverterEngine.convertLocalApksToXapk(
            apkFiles = listOf(baseApk, arm64Apk, dpiApk, obbFile),
            outputXapkFile = xapkFile,
            packageName = "com.demo.game",
            appName = "Demo Game",
            versionCode = 10L,
            versionName = "2.1.0"
        )

        val outDir = File(workDir, "extracted_splits")
        val result = ApkXapkConverterEngine.convertLocalXapkToApks(xapkFile, outDir, "DemoGame")
        assertEquals(4, result.outputFileCount)
        assertEquals("com.demo.game", result.packageName)
        assertArrayEquals(baseApk.readBytes(), File(outDir, "base.apk").readBytes())
        assertArrayEquals(arm64Apk.readBytes(), File(outDir, "config.arm64_v8a.apk").readBytes())
        assertArrayEquals(dpiApk.readBytes(), File(outDir, "config.xhdpi.apk").readBytes())
        assertArrayEquals(
            obbFile.readBytes(),
            File(outDir, "Android/obb/com.demo.game/main.10.com.demo.game.obb").readBytes()
        )
    }

    @Test
    fun xapkToApkBlocksZipSlipPathTraversalAttack() {
        val workDir = tempFolder.newFolder("zipslip_xapk")
        val maliciousXapk = File(workDir, "evil.xapk")
        ZipOutputStream(FileOutputStream(maliciousXapk)).use { zos ->
            zos.putNextEntry(ZipEntry("../../escaped_evil.apk"))
            zos.write("MALICIOUS".toByteArray())
            zos.closeEntry()
        }

        val outDir = File(workDir, "safe_out")
        val err = runCatching {
            ApkXapkConverterEngine.convertLocalXapkToApks(maliciousXapk, outDir)
        }.exceptionOrNull()
        assertTrue(err is ArchiveSecurityException)
        assertEquals(
            ArchiveSecurityViolation.PATH_TRAVERSAL,
            (err as ArchiveSecurityException).violation
        )
        assertFalse(File(workDir, "escaped_evil.apk").exists())
    }

    // =========================================================================
    // 4. WRITE ROUTE RESOLVER & STORAGE DIAGNOSTIC MAPPER TESTS
    // =========================================================================

    @Test
    fun writeRouteResolverParsesRemovablePathsAndAutoRoutesToSafOrUsb() {
        // Path & UUID parsing
        assertEquals("1A2B-3C4D" to "Movies/4K", WriteRouteResolver.parseRemovableMountPath("/storage/1A2B-3C4D/Movies/4K"))
        assertEquals("ABCD-1234" to "", WriteRouteResolver.parseRemovableMountPath("/storage/ABCD-1234"))
        assertNull(WriteRouteResolver.parseRemovableMountPath("/storage/emulated/0/Download"))
        assertNull(WriteRouteResolver.parseRemovableMountPath("/storage/self/primary"))

        assertEquals(
            "1A2B-3C4D",
            WriteRouteResolver.extractSafVolumeUuid("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A")
        )

        // Case A: Matching persisted writable SAF grant -> auto-routes to SAF_DOCUMENT_TREE
        var capturedSubpath = ""
        val safResolution = WriteRouteResolver.resolveRemovableFallback(
            rawFilePath = "/storage/1A2B-3C4D/Backups/Photos",
            originalUri = null,
            safGrants = listOf(
                PersistedSafGrantDescriptor(
                    treeUriString = "content://com.android.externalstorage.documents/tree/1A2B-3C4D%3A",
                    volumeUuid = "1A2B-3C4D",
                    displayName = "SanDisk 128G",
                    isWritable = true
                )
            ),
            usbPartitions = emptyList(),
            hasPhysicalUsbAttached = false,
            safSubpathMapper = { tree, rel ->
                capturedSubpath = rel
                null to "$tree/$rel"
            },
            usbSubpathBuilder = { dev, part, rel -> null to "usb://$dev/$part/$rel" }
        )
        assertTrue(safResolution is WriteRouteResolution.Resolved)
        assertEquals(WriteRouteKind.SAF_DOCUMENT_TREE, safResolution.routeKind)
        assertEquals("Backups/Photos", capturedSubpath)

        // Case B: No SAF grant, active writable USB OTG partition matching UUID -> auto-routes to USB_OTG_BRIDGE
        var capturedUsbSub = ""
        val usbResolution = WriteRouteResolver.resolveRemovableFallback(
            rawFilePath = "/storage/99EE-0011/Docs",
            originalUri = null,
            safGrants = emptyList(),
            usbPartitions = listOf(
                ActiveUsbPartitionDescriptor(
                    deviceId = 1005,
                    partitionIndex = 0,
                    displayName = "99EE-0011",
                    isWritable = true
                )
            ),
            hasPhysicalUsbAttached = true,
            safSubpathMapper = { _, _ -> null },
            usbSubpathBuilder = { dev, part, rel ->
                capturedUsbSub = rel
                null to "usb://$dev/$part/$rel"
            }
        )
        assertTrue(usbResolution is WriteRouteResolution.Resolved)
        assertEquals(WriteRouteKind.USB_OTG_BRIDGE, usbResolution.routeKind)
        assertEquals("Docs", capturedUsbSub)
        assertEquals("usb://1005/0/Docs", (usbResolution as WriteRouteResolution.Resolved).effectiveUriString)

        // Case B2: Single writable USB drive with a DIFFERENT name must NEVER hijack an unrelated SD card path
        val noCrossVolumeHijack = WriteRouteResolver.resolveRemovableFallback(
            rawFilePath = "/storage/99EE-0011/Docs",
            originalUri = null,
            safGrants = emptyList(),
            usbPartitions = listOf(
                ActiveUsbPartitionDescriptor(
                    deviceId = 1005,
                    partitionIndex = 0,
                    displayName = "KINGSTON_EXFAT",
                    isWritable = true
                )
            ),
            hasPhysicalUsbAttached = true,
            safSubpathMapper = { _, _ -> null },
            usbSubpathBuilder = { dev, part, rel -> null to "usb://$dev/$part/$rel" }
        )
        assertTrue(noCrossVolumeHijack is WriteRouteResolution.NeedsUserAction)

        // Case C: No SAF grant and no writable USB -> NeedsUserAction with non-looping recovery options
        val needsAction = WriteRouteResolver.resolveRemovableFallback(
            rawFilePath = "/storage/55AA-66BB/Export",
            originalUri = null,
            safGrants = emptyList(),
            usbPartitions = emptyList(),
            hasPhysicalUsbAttached = true,
            safSubpathMapper = { _, _ -> null },
            usbSubpathBuilder = { dev, part, rel -> null to "usb://$dev/$part/$rel" }
        )
        assertTrue(needsAction is WriteRouteResolution.NeedsUserAction)
        val prompt = needsAction as WriteRouteResolution.NeedsUserAction
        assertEquals(WriteRecoveryAction.REQUEST_SAF_FOLDER, prompt.primaryAction)
        assertEquals(WriteRecoveryAction.USE_USB_OTG_BRIDGE, prompt.secondaryAction)
        assertEquals("55AA-66BB", prompt.volumeHint)

        // Case D: Dirty NTFS USB target -> BlockedReadOnly with unlock override flag
        val dirtyUsbBlocked = WriteRouteResolver.resolveUsbTarget(
            originalUri = null,
            partition = ActiveUsbPartitionDescriptor(
                deviceId = 42,
                partitionIndex = 0,
                displayName = "WIN_NTFS",
                isWritable = false,
                isDirtyNtfs = true,
                canUnlockNtfsOverride = true,
                ntfsMountMode = NtfsMountMode.READ_ONLY_DIRTY_FALLBACK
            )
        )
        assertTrue(dirtyUsbBlocked is WriteRouteResolution.BlockedReadOnly)
        assertTrue((dirtyUsbBlocked as WriteRouteResolution.BlockedReadOnly).canUnlockOverride)
    }

    @Test
    fun storageDiagnosticMapperAndSafTempNamingHandleAllEdgeCases() {
        assertEquals(
            StorageErrorCode.INSUFFICIENT_SPACE,
            StorageDiagnosticMapper.classify(IOException("write failed: ENOSPC (No space left on device)")).code
        )
        assertEquals(
            StorageErrorCode.FAT32_FILE_TOO_LARGE,
            StorageDiagnosticMapper.classify(IOException("FAT32 single-file limit is 4 GiB")).code
        )
        assertEquals(
            StorageErrorCode.NTFS_DIRTY_READ_ONLY,
            StorageDiagnosticMapper.classify(UnsupportedOperationException("Windows Fast Startup detected on NTFS")).code
        )
        assertEquals(
            StorageErrorCode.DEVICE_DISCONNECTED,
            StorageDiagnosticMapper.classify(IOException("USB bulk transfer failed: endpoint halted")).code
        )
        assertEquals(
            StorageErrorCode.PERMISSION_REQUIRED,
            StorageDiagnosticMapper.classify(SecurityException("EACCES permission denied")).code
        )
        assertEquals(
            StorageErrorCode.READ_ONLY_FILESYSTEM,
            StorageDiagnosticMapper.classify(UnsupportedOperationException("EROFS read-only filesystem")).code
        )

        // SAF temp naming must never start with '.' (OEM SAF providers reject dot-prefixed temp files)
        val safTemp = StorageSafetyHelpers.buildSafTempName("Movie 4K.mkv")
        assertFalse("SAF temp name must not start with dot", safTemp.startsWith("."))
        assertTrue(safTemp.startsWith("brtmp_"))

        // Exact FAT32 4 GiB - 1 boundary constant check
        assertEquals(4_294_967_295L, StorageCapabilities.FAT32_MAX_FILE_BYTES)
    }

    @Test
    fun exFatDirectoryGrowthAcrossClusterBoundaryClearsPrecedingEndMarkersAndPreservesAllEntries() {
        val disk = buildSyntheticWritableExFatImage("EXFAT_GROW")
        val session = MemoryBlockSession(disk)
        val part = UsbPartitionDescriptor(0, PartitionScheme.MBR, 0L, (disk.size / 512).toLong(), typeHint = "exFAT")
        val fs = UserspaceFilesystemDetector.detectAndMount(session, part).getOrThrow()

        fs.createDirectory("/", "ManyFiles")
        // 1 KiB clusters = 32 slots per cluster; each file needs 3 slots (0x85 + 0xC0 + 0xC1).
        // 10 files = 30 slots -> leaves 2 trailing 0x00 slots at slots 30..31 in cluster 0!
        // File #11 needs 3 slots -> triggers directory growth across cluster 0 -> cluster 1!
        val expectedPayloads = linkedMapOf<String, ByteArray>()
        for (i in 1..18) {
            val name = "doc_${i.toString().padStart(2, '0')}.txt"
            val bytes = "Payload for $name — cluster boundary test #$i".toByteArray(Charsets.UTF_8)
            expectedPayloads[name] = bytes
            fs.writeFile(
                parentPath = "/ManyFiles",
                name = name,
                inputStream = ByteArrayInputStream(bytes),
                expectedSizeBytes = bytes.size.toLong()
            )
        }

        // Delete a couple of mid-directory files and insert new long-name files (4 slots each)
        assertTrue(fs.delete("/ManyFiles/doc_03.txt"))
        assertTrue(fs.delete("/ManyFiles/doc_07.txt"))
        expectedPayloads.remove("doc_03.txt")
        expectedPayloads.remove("doc_07.txt")

        val extraLongName = "ExtraLongBoundaryVerificationFile_2026.bin"
        val extraBytes = ByteArray(2500) { idx -> ((idx * 13 + 5) and 0xFF).toByte() }
        expectedPayloads[extraLongName] = extraBytes
        fs.writeFile("/ManyFiles", extraLongName, ByteArrayInputStream(extraBytes), extraBytes.size.toLong())

        // Remount fresh from disk bytes and verify EVERY file is visible and byte-exact
        assertTrue(fs.sync())
        val remounted = UserspaceFilesystemDetector.detectAndMount(MemoryBlockSession(disk), part).getOrThrow()
        val listedNames = remounted.listDirectory("/ManyFiles").map { it.name }.toSet()
        assertEquals(expectedPayloads.keys, listedNames)
        for ((name, bytes) in expectedPayloads) {
            assertArrayEquals(
                "Mismatch for $name after exFAT directory growth + remount",
                bytes,
                remounted.openInputStream("/ManyFiles/$name").use { it.readBytes() }
            )
        }
    }

    @Test
    fun exFatUnknownSizeStreamingWriteZeroByteFileAndCaseOnlyRenamePreserveIntegrity() {
        val disk = buildSyntheticWritableExFatImage("EXFAT_STRM")
        val session = MemoryBlockSession(disk)
        val part = UsbPartitionDescriptor(0, PartitionScheme.MBR, 0L, (disk.size / 512).toLong(), typeHint = "exFAT")
        val fs = UserspaceFilesystemDetector.detectAndMount(session, part).getOrThrow()
        val initialFree = fs.volumeInfo.freeBytes

        // 1. Unknown-size multi-cluster streaming write (expectedSizeBytes = -1L) exercises cached bitmap range writes
        val streamPayload = ByteArray(14_321) { idx -> ((idx * 29 + 11) and 0xFF).toByte() }
        val streamEntry = fs.writeFile(
            parentPath = "/",
            name = "stream_unknown_size.bin",
            inputStream = ByteArrayInputStream(streamPayload),
            expectedSizeBytes = -1L
        )
        assertEquals(streamPayload.size.toLong(), streamEntry.sizeBytes)
        assertArrayEquals(streamPayload, fs.openInputStream("/stream_unknown_size.bin").use { it.readBytes() })

        // 2. Zero-byte file write & readback
        val emptyEntry = fs.writeFile("/", "empty.txt", ByteArrayInputStream(ByteArray(0)), 0L)
        assertEquals(0L, emptyEntry.sizeBytes)
        assertEquals(0, fs.openInputStream("/empty.txt").use { it.readBytes() }.size)

        // 3. Same-folder case-only rename
        assertTrue(fs.rename("/stream_unknown_size.bin", "Stream_Unknown_Size.BIN"))
        val renamedListing = fs.listDirectory("/").firstOrNull { it.name == "Stream_Unknown_Size.BIN" }
        assertNotNull("Case-only renamed file must preserve exact new casing", renamedListing)
        assertArrayEquals(streamPayload, fs.openInputStream("/Stream_Unknown_Size.BIN").use { it.readBytes() })

        // 4. Remount and verify free space accounting after deleting both files
        assertTrue(fs.sync())
        val remounted = UserspaceFilesystemDetector.detectAndMount(MemoryBlockSession(disk), part).getOrThrow()
        assertArrayEquals(streamPayload, remounted.openInputStream("/Stream_Unknown_Size.BIN").use { it.readBytes() })
        assertTrue(remounted.delete("/Stream_Unknown_Size.BIN"))
        assertTrue(remounted.delete("/empty.txt"))
        assertEquals(initialFree, remounted.volumeInfo.freeBytes)
    }
}

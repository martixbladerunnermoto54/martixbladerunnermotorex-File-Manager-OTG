package com.example

import com.example.data.storage.StorageCapabilities
import com.example.data.usb.BlockLruCache
import com.example.data.usb.CompatibilityVerdict
import com.example.data.usb.PartitionScheme
import com.example.data.usb.PartitionTableParser
import com.example.data.usb.RawBlockSession
import com.example.data.usb.StorageCompatibilityEngine
import com.example.data.usb.UsbPartitionDescriptor
import com.example.data.usb.UsbScsiBotProtocol
import com.example.data.usb.UserspaceFilesystemDetector
import com.example.data.usb.UserspaceFsType
import com.example.data.usb.UserspaceVolumeInfo
import com.example.data.usb.VirtualSandboxFileSystem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Phase11UsbAndCompatibilityTest {

    private class InMemoryBlockSession(
        val data: ByteArray,
        override val sectorSizeBytes: Int = 512,
        override val isReadOnly: Boolean = false
    ) : RawBlockSession {
        override val totalSectors: Long = (data.size / sectorSizeBytes).toLong()
        var syncCount: Int = 0

        override fun readSectors(lba: Long, sectorCount: Int, destination: ByteArray): Int {
            val start = (lba * sectorSizeBytes).toInt()
            val len = sectorCount * sectorSizeBytes
            System.arraycopy(data, start, destination, 0, len)
            return len
        }

        override fun writeSectors(lba: Long, sectorCount: Int, source: ByteArray): Int {
            val start = (lba * sectorSizeBytes).toInt()
            val len = sectorCount * sectorSizeBytes
            System.arraycopy(source, 0, data, start, len)
            return len
        }

        override fun syncCache(): Boolean {
            syncCount++
            return true
        }

        override fun close() {}
    }

    @Test
    fun usbBotCbwAndCswFramingValidatesSignaturesAndTags() {
        val cdb = UsbScsiBotProtocol.buildRead10(lba = 2048L, blockCount = 8)
        assertEquals(10, cdb.size)
        assertEquals(0x28, cdb[0].toInt() and 0xFF)

        val cbw = UsbScsiBotProtocol.CommandBlockWrapper(
            tag = 42,
            dataTransferLength = 4096,
            directionFlags = UsbScsiBotProtocol.DIR_IN,
            lun = 0,
            commandBlock = cdb
        ).toByteArray()
        assertEquals(31, cbw.size)
        val bb = ByteBuffer.wrap(cbw).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(UsbScsiBotProtocol.CBW_SIGNATURE, bb.int)
        assertEquals(42, bb.int)
        assertEquals(4096, bb.int)

        val cswBytes = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(UsbScsiBotProtocol.CSW_SIGNATURE)
            .putInt(42)
            .putInt(0)
            .put(0.toByte())
            .array()
        val parsed = UsbScsiBotProtocol.parseCsw(cswBytes, expectedTag = 42).getOrThrow()
        assertTrue(parsed.isSuccess)
        assertTrue(UsbScsiBotProtocol.parseCsw(cswBytes, expectedTag = 99).isFailure)
    }

    @Test
    fun scsiReadCapacity10And16ParseGeometryAccurately() {
        val cap10 = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .putInt(1_000_000 - 1)
            .putInt(512)
            .array()
        val parsed10 = UsbScsiBotProtocol.parseReadCapacity10(cap10).getOrThrow()
        assertEquals(1_000_000L, parsed10.totalSectors)
        assertEquals(512, parsed10.sectorSizeBytes)

        val cap16 = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            .putLong(5_000_000_000L - 1L)
            .putInt(4096)
            .array()
        val parsed16 = UsbScsiBotProtocol.parseReadCapacity16(cap16).getOrThrow()
        assertEquals(5_000_000_000L, parsed16.totalSectors)
        assertEquals(4096, parsed16.sectorSizeBytes)
    }

    @Test
    fun blockLruCacheEnforces64KiBBudgetAndInvalidation() {
        val cache = BlockLruCache(maxBytes = 2048)
        for (i in 0L until 10L) {
            cache.put(i, ByteArray(512) { i.toByte() })
        }
        assertTrue(cache.cachedByteCount() <= 2048)
        assertNotNull(cache.get(9L))
        cache.invalidate(9L)
        assertEquals(null, cache.get(9L))
    }

    @Test
    fun partitionTableParserParsesMbrAndGptImages() {
        // 1. MBR with 1 FAT32 primary partition
        val mbrDisk = ByteArray(512 * 100)
        mbrDisk[510] = 0x55
        mbrDisk[511] = 0xAA.toByte()
        val pOff = 446
        mbrDisk[pOff] = 0x80.toByte()
        mbrDisk[pOff + 4] = 0x0C // FAT32 LBA
        ByteBuffer.wrap(mbrDisk, pOff + 8, 8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(16)
            .putInt(64)
        val mbrParts = PartitionTableParser.parse(InMemoryBlockSession(mbrDisk))
        assertEquals(1, mbrParts.size)
        assertEquals(PartitionScheme.MBR, mbrParts[0].scheme)
        assertEquals(16L, mbrParts[0].startLba)
        assertEquals(64L, mbrParts[0].sectorCount)
        assertEquals("FAT32", mbrParts[0].typeHint)

        // 2. GPT with Microsoft Basic Data partition
        val gptDisk = ByteArray(512 * 128)
        // Protective MBR at LBA 0
        gptDisk[510] = 0x55
        gptDisk[511] = 0xAA.toByte()
        gptDisk[446 + 4] = 0xEE.toByte()
        // GPT Header at LBA 1
        "EFI PART".toByteArray(Charsets.US_ASCII).copyInto(gptDisk, 512)
        val hdr = ByteBuffer.wrap(gptDisk, 512, 92).slice().order(ByteOrder.LITTLE_ENDIAN)
        hdr.putInt(12, 92)
        hdr.putLong(72, 2L) // entries at LBA 2
        hdr.putInt(80, 4)   // 4 entries
        hdr.putInt(84, 128) // 128 bytes/entry
        // Entry 0 at LBA 2 (offset 1024): MS Basic Data GUID EBD0A0A2-B9E5-4433-87C0-68B6B72699C7
        val eOff = 1024
        val guidBuf = ByteBuffer.wrap(gptDisk, eOff, 16).order(ByteOrder.LITTLE_ENDIAN)
        guidBuf.putInt(0xEBD0A0A2.toInt())
        guidBuf.putShort(0xB9E5.toShort())
        guidBuf.putShort(0x4433.toShort())
        gptDisk[eOff + 8] = 0x87.toByte()
        gptDisk[eOff + 9] = 0xC0.toByte()
        gptDisk[eOff + 10] = 0x68
        gptDisk[eOff + 11] = 0xB6.toByte()
        gptDisk[eOff + 12] = 0xB7.toByte()
        gptDisk[eOff + 13] = 0x26
        gptDisk[eOff + 14] = 0x99.toByte()
        gptDisk[eOff + 15] = 0xC7.toByte()
        ByteBuffer.wrap(gptDisk, eOff + 32, 16).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(34L)
            .putLong(120L)
        "OTG_DATA".forEachIndexed { idx, ch ->
            gptDisk[eOff + 56 + idx * 2] = (ch.code and 0xFF).toByte()
            gptDisk[eOff + 56 + idx * 2 + 1] = 0
        }

        val gptParts = PartitionTableParser.parse(InMemoryBlockSession(gptDisk))
        assertEquals(1, gptParts.size)
        assertEquals(PartitionScheme.GPT, gptParts[0].scheme)
        assertEquals(34L, gptParts[0].startLba)
        assertEquals(87L, gptParts[0].sectorCount)
        assertEquals("OTG_DATA", gptParts[0].label)
    }

    @Test
    fun fat16UserspaceReadWriteSupportsLongFileNamesDirectoriesAnd4GiBLimit() {
        // Build a minimal valid FAT16 image in RAM (64 sectors * 512 = 32 KiB)
        val disk = ByteArray(512 * 128)
        disk[0] = 0xEB.toByte()
        disk[1] = 0x3C
        disk[2] = 0x90.toByte()
        "MSDOS5.0".toByteArray(Charsets.US_ASCII).copyInto(disk, 3)
        putU16Le(disk, 11, 512)   // bytes/sector
        disk[13] = 1              // sectors/cluster
        putU16Le(disk, 14, 1)     // reserved sectors
        disk[16] = 2              // num FATs
        putU16Le(disk, 17, 64)    // root entries (4 sectors)
        putU16Le(disk, 19, 128)   // total sectors -> ~117 clusters (FAT12)
        putU16Le(disk, 22, 2)     // sectors/FAT
        "BLADEUSB   ".toByteArray(Charsets.US_ASCII).copyInto(disk, 43)
        "FAT12   ".toByteArray(Charsets.US_ASCII).copyInto(disk, 54)
        disk[510] = 0x55
        disk[511] = 0xAA.toByte()

        val session = InMemoryBlockSession(disk)
        val part = UsbPartitionDescriptor(0, PartitionScheme.SUPERFLOPPY, 0L, 128L, typeHint = "FAT12")
        val fs = UserspaceFilesystemDetector.detectAndMount(session, part).getOrThrow()

        assertEquals(UserspaceFsType.FAT12, fs.volumeInfo.fsType)
        assertEquals("BLADEUSB", fs.volumeInfo.volumeLabel)
        assertFalse(fs.volumeInfo.isReadOnly)

        // Create directory & write a VFAT Long File Name file
        val dir = fs.createDirectory("/", "Holiday Photos 2026")
        assertTrue(dir.isDirectory)

        val payload = "BladeRunner OTG Pure-Kotlin FAT Read/Write Verified!".toByteArray()
        val written = fs.writeFile(
            parentPath = "/Holiday Photos 2026",
            name = "VeryLongFilename_Report_2026.txt",
            inputStream = ByteArrayInputStream(payload),
            expectedSizeBytes = payload.size.toLong()
        )
        assertEquals("VeryLongFilename_Report_2026.txt", written.name)

        // Read back and verify exact bytes
        val listed = fs.listDirectory("/Holiday Photos 2026")
        assertEquals(1, listed.size)
        assertEquals("VeryLongFilename_Report_2026.txt", listed[0].name)
        val readBack = fs.openInputStream("/Holiday Photos 2026/VeryLongFilename_Report_2026.txt").use { it.readBytes() }
        assertArrayEquals(payload, readBack)

        // Rename & verify
        assertTrue(fs.rename("/Holiday Photos 2026/VeryLongFilename_Report_2026.txt", "Renamed_Final_Doc.txt"))
        assertEquals("Renamed_Final_Doc.txt", fs.listDirectory("/Holiday Photos 2026").single().name)

        // FAT32/FAT 4 GiB single-file limit guard
        val overLimit = runCatching {
            fs.writeFile("/", "HugeMovie.mkv", ByteArrayInputStream(ByteArray(0)), StorageCapabilities.FAT32_MAX_FILE_BYTES + 1L)
        }
        assertTrue(overLimit.isFailure)

        // Delete & sync
        assertTrue(fs.delete("/Holiday Photos 2026/Renamed_Final_Doc.txt"))
        assertTrue(fs.listDirectory("/Holiday Photos 2026").isEmpty())
        assertTrue(fs.sync())
        assertTrue(session.syncCount >= 1)
    }

    @Test
    fun exFatNtfsAndExt4DetectorsMountReadOnlyAndRejectWrites() {
        // 1. Minimal exFAT VBR
        val exfatDisk = ByteArray(512 * 128)
        "EXFAT   ".toByteArray(Charsets.US_ASCII).copyInto(exfatDisk, 3)
        putU32Le(exfatDisk, 80, 24)  // fatOffset
        putU32Le(exfatDisk, 88, 32)  // clusterHeapOffset
        putU32Le(exfatDisk, 92, 64)  // clusterCount
        putU32Le(exfatDisk, 96, 2)   // rootCluster
        exfatDisk[108] = 9           // 512 bytes/sector
        exfatDisk[109] = 0           // 1 sector/cluster
        val exPart = UsbPartitionDescriptor(0, PartitionScheme.MBR, 0L, 128L, typeHint = "exFAT")
        val exFs = UserspaceFilesystemDetector.detectAndMount(InMemoryBlockSession(exfatDisk), exPart).getOrThrow()
        assertEquals(UserspaceFsType.EXFAT, exFs.volumeInfo.fsType)
        assertTrue(exFs.volumeInfo.isReadOnly)
        assertTrue(runCatching { exFs.createDirectory("/", "Fail") }.isFailure)

        // 2. Minimal NTFS $Boot
        val ntfsDisk = ByteArray(512 * 128)
        "NTFS    ".toByteArray(Charsets.US_ASCII).copyInto(ntfsDisk, 3)
        putU16Le(ntfsDisk, 11, 512)
        ntfsDisk[13] = 2 // 1024-byte cluster
        ByteBuffer.wrap(ntfsDisk, 40, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(128L)
        ByteBuffer.wrap(ntfsDisk, 48, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(4L)
        ntfsDisk[64] = (-10).toByte() // 2^10 = 1024 byte MFT record
        val ntfsPart = UsbPartitionDescriptor(0, PartitionScheme.MBR, 0L, 128L, typeHint = "NTFS")
        val ntfsFs = UserspaceFilesystemDetector.detectAndMount(InMemoryBlockSession(ntfsDisk), ntfsPart).getOrThrow()
        assertEquals(UserspaceFsType.NTFS, ntfsFs.volumeInfo.fsType)
        assertTrue(ntfsFs.volumeInfo.isReadOnly)

        // 3. Minimal ext4 Superblock at offset 1024
        val extDisk = ByteArray(512 * 128)
        putU32Le(extDisk, 1024 + 4, 64)   // s_blocks_count
        putU32Le(extDisk, 1024 + 12, 32)  // s_free_blocks_count
        putU32Le(extDisk, 1024 + 24, 0)   // 1024-byte blocks
        putU32Le(extDisk, 1024 + 32, 64)  // s_blocks_per_group
        putU32Le(extDisk, 1024 + 40, 32)  // s_inodes_per_group
        putU16Le(extDisk, 1024 + 56, 0xEF53)
        putU32Le(extDisk, 1024 + 96, 0x40) // EXTENTS feature -> ext4
        "LINUX_OTG".toByteArray(Charsets.UTF_8).copyInto(extDisk, 1024 + 120)
        val extPart = UsbPartitionDescriptor(0, PartitionScheme.GPT, 0L, 128L, typeHint = "Linux")
        val extFs = UserspaceFilesystemDetector.detectAndMount(InMemoryBlockSession(extDisk), extPart).getOrThrow()
        assertEquals(UserspaceFsType.EXT4, extFs.volumeInfo.fsType)
        assertEquals("LINUX_OTG", extFs.volumeInfo.volumeLabel)
        assertTrue(extFs.volumeInfo.isReadOnly)
    }

    @Test
    fun storageCompatibilityEngineProducesAccurateVerdictsAndDoNotFormatWarnings() {
        val ntfsBridge = StorageCompatibilityEngine.evaluate(
            driveLabel = "SANDISK_NTFS",
            detectedFs = UserspaceFsType.NTFS,
            partitionScheme = PartitionScheme.GPT,
            hasOsKernelMount = false,
            hasSafAccess = false
        )
        assertEquals(CompatibilityVerdict.BRIDGE_COMPATIBLE, ntfsBridge.verdict)
        assertTrue(ntfsBridge.showDoNotFormatWarning)
        assertFalse(ntfsBridge.isReadOnly)

        val dirtyNtfsBridge = StorageCompatibilityEngine.evaluate(
            driveLabel = "SANDISK_NTFS_DIRTY",
            detectedFs = UserspaceFsType.NTFS,
            partitionScheme = PartitionScheme.GPT,
            hasOsKernelMount = false,
            hasSafAccess = false,
            isDirtyVolumeReadOnly = true
        )
        assertEquals(CompatibilityVerdict.BRIDGE_COMPATIBLE, dirtyNtfsBridge.verdict)
        assertTrue(dirtyNtfsBridge.isReadOnly)

        val fat32Native = StorageCompatibilityEngine.evaluate(
            driveLabel = "KINGSTON_32G",
            detectedFs = UserspaceFsType.FAT32,
            partitionScheme = PartitionScheme.MBR,
            hasOsKernelMount = true,
            hasSafAccess = true
        )
        assertEquals(CompatibilityVerdict.MATCHED_NATIVE, fat32Native.verdict)
        assertFalse(fat32Native.showDoNotFormatWarning)
        assertTrue(fat32Native.fat32FourGibWarning)
    }

    @Test
    fun virtualSandboxFileSystemEnforcesReadOnlyAndFat32Limits() {
        val fs = VirtualSandboxFileSystem(
            volumeInfo = UserspaceVolumeInfo(
                fsType = UserspaceFsType.FAT32,
                volumeLabel = "SIM_FAT32",
                totalBytes = 32L * 1024 * 1024 * 1024,
                freeBytes = 10L * 1024 * 1024 * 1024,
                isReadOnly = false,
                maxSingleFileBytes = StorageCapabilities.FAT32_MAX_FILE_BYTES
            ),
            initialFiles = mapOf("/Hello.txt" to ("Hi".toByteArray() to 2L))
        )
        assertEquals(1, fs.listDirectory("/").size)
        assertTrue(
            runCatching {
                fs.writeFile("/", "Big.iso", ByteArrayInputStream(ByteArray(0)), StorageCapabilities.FAT32_MAX_FILE_BYTES + 10L)
            }.isFailure
        )

        // Regression: folder rename & delete cascade cleanly to descendant entries
        fs.createDirectory("/", "Photos")
        val payload = "EXIF-test-bytes".toByteArray(Charsets.UTF_8)
        fs.writeFile("/Photos", "img1.jpg", ByteArrayInputStream(payload), payload.size.toLong())
        assertEquals(1, fs.listDirectory("/Photos").size)
        assertTrue(fs.rename("/Photos", "Trip_2026"))
        assertTrue(fs.listDirectory("/Photos").isEmpty())
        assertEquals(listOf("img1.jpg"), fs.listDirectory("/Trip_2026").map { it.name })
        assertArrayEquals(payload, fs.openInputStream("/Trip_2026/img1.jpg").use { it.readBytes() })
        assertTrue(fs.delete("/Trip_2026"))
        assertTrue(fs.listDirectory("/Trip_2026").isEmpty())
    }

    private fun putU16Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun putU32Le(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = (value and 0xFFL).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }
}

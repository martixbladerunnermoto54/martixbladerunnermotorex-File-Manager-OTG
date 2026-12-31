package com.example

import com.example.data.usb.NtfsBinaryCodec
import com.example.data.usb.NtfsUserspaceFileSystem
import com.example.data.usb.PartitionScheme
import com.example.data.usb.RawBlockSession
import com.example.data.usb.UsbPartitionDescriptor
import com.example.data.usb.UserspaceFilesystemDetector
import com.example.data.usb.UserspaceFsType
import com.example.data.usb.UserspaceVolumeInfo
import com.example.data.usb.VirtualSandboxFileSystem
import com.example.data.usb.readU16Le
import com.example.data.usb.writeU16Le
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class Phase18NtfsReadWriteAndFileOpsTest {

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
            check(!isReadOnly) { "Read-only session" }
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

    /**
     * Builds a spec-accurate NTFS 3.1 partition image in memory (512 clusters * 4096 B = 2 MiB)
     * with valid $Boot, $MFT (#0), $Volume (#3), $Root (#5), and $Bitmap (#6).
     */
    private fun buildSyntheticNtfsImage(
        volumeLabel: String = "BLADE_NTFS",
        dirtyFlag: Boolean = false
    ): ByteArray {
        val sectorSize = 512
        val sectorsPerCluster = 8
        val clusterSize = sectorSize * sectorsPerCluster // 4096
        val totalClusters = 512
        val totalSectors = totalClusters * sectorsPerCluster
        val mftRecordSize = 1024
        val mftStartCluster = 4L
        val mftClusterCount = 8L // 32 KiB -> 32 initial MFT records
        val bitmapCluster = 12L

        val disk = ByteArray(totalClusters * clusterSize)

        // 1. $Boot at cluster 0 (LBA 0)
        disk[0] = 0xEB.toByte()
        disk[1] = 0x52
        disk[2] = 0x90.toByte()
        "NTFS    ".toByteArray(Charsets.US_ASCII).copyInto(disk, 3)
        writeU16Le(disk, 11, sectorSize)
        disk[13] = sectorsPerCluster.toByte()
        disk[21] = 0xF8.toByte()
        NtfsBinaryCodec.writeU64Le(disk, 40, totalSectors.toLong())
        NtfsBinaryCodec.writeU64Le(disk, 48, mftStartCluster)
        NtfsBinaryCodec.writeU64Le(disk, 56, 2L) // $MFTMirr
        disk[64] = (-10).toByte() // 2^10 = 1024 bytes per MFT record
        disk[68] = 1.toByte()     // 1 cluster (4096 B) per INDX block
        disk[510] = 0x55
        disk[511] = 0xAA.toByte()

        val nowMs = 1_735_000_000_000L
        fun writeMftRecord(recordIndex: Long, rawRecord: ByteArray) {
            val offset = (mftStartCluster * clusterSize + recordIndex * mftRecordSize).toInt()
            rawRecord.copyInto(disk, offset)
        }

        // 2. MFT Record #0: $MFT
        val mftDataSize = mftClusterCount * clusterSize
        val mftBitmap = ByteArray(4) // 32 bits: records 0..15 reserved, 16..31 free
        mftBitmap[0] = 0xFF.toByte()
        mftBitmap[1] = 0xFF.toByte()
        val mft0 = NtfsBinaryCodec.buildMftRecord(
            recordNumber = 0L,
            sequenceNumber = 1,
            flags = NtfsBinaryCodec.MFT_FLAG_IN_USE,
            attributes = listOf(
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_STANDARD_INFO,
                    body = NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = false)
                ),
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_FILE_NAME,
                    body = NtfsBinaryCodec.buildFileNameBody(
                        parentRecordNum = 5L,
                        parentSequenceNum = 5,
                        name = "\$MFT",
                        isDirectory = false,
                        allocatedSize = mftDataSize,
                        realSize = mftDataSize,
                        nowEpochMs = nowMs
                    )
                ),
                NtfsBinaryCodec.buildNonResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_DATA,
                    runs = listOf(NtfsBinaryCodec.NtfsDataRun(lcn = mftStartCluster, clusterCount = mftClusterCount)),
                    clusterSizeBytes = clusterSize,
                    realSize = mftDataSize
                ),
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_BITMAP,
                    body = mftBitmap
                )
            ),
            mftRecordSize = mftRecordSize,
            bytesPerSector = sectorSize
        )
        writeMftRecord(0L, mft0)

        // 2b. MFT Record #2: $LogFile (clean zeroed journal header so mount safety inspection succeeds)
        val logFile2 = NtfsBinaryCodec.buildMftRecord(
            recordNumber = 2L,
            sequenceNumber = 2,
            flags = NtfsBinaryCodec.MFT_FLAG_IN_USE,
            attributes = listOf(
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_STANDARD_INFO,
                    body = NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = false)
                ),
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_DATA,
                    body = ByteArray(16)
                )
            ),
            mftRecordSize = mftRecordSize,
            bytesPerSector = sectorSize
        )
        writeMftRecord(2L, logFile2)

        // 3. MFT Record #3: $Volume
        val volNameBytes = NtfsBinaryCodec.encodeUtf16Le(volumeLabel)
        val volInfoBody = ByteArray(12)
        volInfoBody[8] = 3 // NTFS major 3
        volInfoBody[9] = 1 // NTFS minor 1
        writeU16Le(volInfoBody, 10, if (dirtyFlag) NtfsBinaryCodec.VOLUME_FLAG_DIRTY else 0)
        val vol3 = NtfsBinaryCodec.buildMftRecord(
            recordNumber = 3L,
            sequenceNumber = 3,
            flags = NtfsBinaryCodec.MFT_FLAG_IN_USE,
            attributes = listOf(
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_STANDARD_INFO,
                    body = NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = false)
                ),
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_VOLUME_NAME,
                    body = volNameBytes
                ),
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_VOLUME_INFO,
                    body = volInfoBody
                )
            ),
            mftRecordSize = mftRecordSize,
            bytesPerSector = sectorSize
        )
        writeMftRecord(3L, vol3)

        // 4. MFT Record #5: $Root (.)
        val root5 = NtfsBinaryCodec.buildMftRecord(
            recordNumber = 5L,
            sequenceNumber = 5,
            flags = NtfsBinaryCodec.MFT_FLAG_IN_USE or NtfsBinaryCodec.MFT_FLAG_DIRECTORY,
            attributes = listOf(
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_STANDARD_INFO,
                    body = NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = true)
                ),
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_FILE_NAME,
                    body = NtfsBinaryCodec.buildFileNameBody(
                        parentRecordNum = 5L,
                        parentSequenceNum = 5,
                        name = ".",
                        isDirectory = true,
                        allocatedSize = 0L,
                        realSize = 0L,
                        nowEpochMs = nowMs
                    )
                ),
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_INDEX_ROOT,
                    body = NtfsBinaryCodec.buildIndexRootBody(
                        entriesBytes = listOf(NtfsBinaryCodec.buildTerminalIndexEntry()),
                        isLargeIndex = false,
                        indexBlockSize = clusterSize,
                        clusterSizeBytes = clusterSize
                    ),
                    name = NtfsBinaryCodec.I30_NAME
                )
            ),
            mftRecordSize = mftRecordSize,
            bytesPerSector = sectorSize
        )
        writeMftRecord(5L, root5)

        // 5. MFT Record #6: $Bitmap (512 clusters -> 64 bytes)
        val bitmapBytes = ByteArray(totalClusters / 8)
        for (c in 0..bitmapCluster.toInt()) {
            bitmapBytes[c / 8] = (bitmapBytes[c / 8].toInt() or (1 shl (c % 8))).toByte()
        }
        bitmapBytes.copyInto(disk, (bitmapCluster * clusterSize).toInt())

        val bmp6 = NtfsBinaryCodec.buildMftRecord(
            recordNumber = 6L,
            sequenceNumber = 6,
            flags = NtfsBinaryCodec.MFT_FLAG_IN_USE,
            attributes = listOf(
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_STANDARD_INFO,
                    body = NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = false)
                ),
                NtfsBinaryCodec.buildResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_FILE_NAME,
                    body = NtfsBinaryCodec.buildFileNameBody(
                        parentRecordNum = 5L,
                        parentSequenceNum = 5,
                        name = "\$Bitmap",
                        isDirectory = false,
                        allocatedSize = clusterSize.toLong(),
                        realSize = bitmapBytes.size.toLong(),
                        nowEpochMs = nowMs
                    )
                ),
                NtfsBinaryCodec.buildNonResidentAttribute(
                    type = NtfsBinaryCodec.ATTR_DATA,
                    runs = listOf(NtfsBinaryCodec.NtfsDataRun(lcn = bitmapCluster, clusterCount = 1L)),
                    clusterSizeBytes = clusterSize,
                    realSize = bitmapBytes.size.toLong()
                )
            ),
            mftRecordSize = mftRecordSize,
            bytesPerSector = sectorSize
        )
        writeMftRecord(6L, bmp6)

        return disk
    }

    @Test
    fun ntfsBinaryCodecDataRunsAndUsaFixupRoundTripAccurately() {
        val runs = listOf(
            NtfsBinaryCodec.NtfsDataRun(lcn = 100L, clusterCount = 12L),
            NtfsBinaryCodec.NtfsDataRun(lcn = 40L, clusterCount = 5L),   // negative delta (-60)
            NtfsBinaryCodec.NtfsDataRun(lcn = -1L, clusterCount = 3L),   // sparse run
            NtfsBinaryCodec.NtfsDataRun(lcn = 900_000L, clusterCount = 4096L)
        )
        val encoded = NtfsBinaryCodec.encodeDataRuns(runs)
        val decoded = NtfsBinaryCodec.decodeDataRuns(encoded, 0, encoded.size)
        assertEquals(runs, decoded)

        val coalesced = NtfsBinaryCodec.coalesceRuns(
            listOf(
                NtfsBinaryCodec.NtfsDataRun(10L, 4L),
                NtfsBinaryCodec.NtfsDataRun(14L, 6L),
                NtfsBinaryCodec.NtfsDataRun(30L, 2L)
            )
        )
        assertEquals(
            listOf(
                NtfsBinaryCodec.NtfsDataRun(10L, 10L),
                NtfsBinaryCodec.NtfsDataRun(30L, 2L)
            ),
            coalesced
        )

        // USA Fixup stamp & verify
        val record = ByteArray(1024)
        "FILE".toByteArray(Charsets.US_ASCII).copyInto(record, 0)
        writeU16Le(record, 4, 48)
        writeU16Le(record, 6, 3)
        record[510] = 0x11
        record[511] = 0x22
        record[1022] = 0x33
        record[1023] = 0x44
        NtfsBinaryCodec.stampUsaFixup(record, 512, previousUsn = 6)
        assertEquals(7, readU16Le(record, 510))
        assertEquals(7, readU16Le(record, 1022))
        NtfsBinaryCodec.applyUsaFixup(record, 512)
        assertEquals(0x11, record[510].toInt() and 0xFF)
        assertEquals(0x22, record[511].toInt() and 0xFF)
        assertEquals(0x33, record[1022].toInt() and 0xFF)
        assertEquals(0x44, record[1023].toInt() and 0xFF)
    }

    @Test
    fun ntfsUserspaceFullReadWriteLifecycleSupportsFoldersLargeFilesOverwriteMoveRenameAndDelete() {
        val disk = buildSyntheticNtfsImage(volumeLabel = "BLADE_NTFS", dirtyFlag = false)
        val session = InMemoryBlockSession(disk)
        val part = UsbPartitionDescriptor(0, PartitionScheme.GPT, 0L, (disk.size / 512).toLong(), typeHint = "NTFS")

        val fs = UserspaceFilesystemDetector.detectAndMount(session, part).getOrThrow()
        assertTrue(fs is NtfsUserspaceFileSystem)
        assertEquals(UserspaceFsType.NTFS, fs.volumeInfo.fsType)
        assertEquals("BLADE_NTFS", fs.volumeInfo.volumeLabel)
        assertFalse(fs.volumeInfo.isReadOnly)
        assertFalse(fs.volumeInfo.isDirtyVolume)
        assertTrue(fs.listDirectory("/").isEmpty())

        // 1. Nested directories
        fs.createDirectory("/", "Movies")
        fs.createDirectory("/Movies", "SciFi")
        fs.createDirectory("/", "Backup")
        assertEquals(setOf("Backup", "Movies"), fs.listDirectory("/").map { it.name }.toSet())

        // 2. Small resident file write & read
        val smallPayload = "Hello NTFS Read/Write on Android OTG!".toByteArray(Charsets.UTF_8)
        fs.writeFile("/Movies/SciFi", "notes.txt", ByteArrayInputStream(smallPayload), smallPayload.size.toLong())
        assertArrayEquals(smallPayload, fs.openInputStream("/Movies/SciFi/notes.txt").use { it.readBytes() })

        // 3. Large multi-cluster non-resident file (180 KiB) write & verify
        val largePayload = ByteArray(180 * 1024) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val writtenLarge = fs.writeFile(
            "/Movies/SciFi",
            "BladeRunner_Clip.mkv",
            ByteArrayInputStream(largePayload),
            largePayload.size.toLong()
        )
        assertEquals(largePayload.size.toLong(), writtenLarge.sizeBytes)
        assertArrayEquals(
            largePayload,
            fs.openInputStream("/Movies/SciFi/BladeRunner_Clip.mkv").use { it.readBytes() }
        )

        // 4. Overwrite existing file cleanly (different size)
        val overwritePayload = ByteArray(12 * 1024) { idx -> ((idx * 13) and 0xFF).toByte() }
        fs.writeFile(
            "/Movies/SciFi",
            "BladeRunner_Clip.mkv",
            ByteArrayInputStream(overwritePayload),
            overwritePayload.size.toLong()
        )
        assertArrayEquals(
            overwritePayload,
            fs.openInputStream("/Movies/SciFi/BladeRunner_Clip.mkv").use { it.readBytes() }
        )

        // 5. Rename file & atomic same-volume Move (file + non-empty folder)
        assertTrue(fs.rename("/Movies/SciFi/notes.txt", "readme_renamed.txt"))
        assertNotNull(fs.stat("/Movies/SciFi/readme_renamed.txt"))
        assertTrue(fs.move("/Movies/SciFi/BladeRunner_Clip.mkv", "/Backup", "Moved_Clip.mkv"))
        assertEquals(null, fs.stat("/Movies/SciFi/BladeRunner_Clip.mkv"))
        assertArrayEquals(
            overwritePayload,
            fs.openInputStream("/Backup/Moved_Clip.mkv").use { it.readBytes() }
        )

        assertTrue(fs.move("/Movies/SciFi", "/Backup", "SciFi_Archive"))
        assertTrue(fs.listDirectory("/Movies").isEmpty())
        assertArrayEquals(
            smallPayload,
            fs.openInputStream("/Backup/SciFi_Archive/readme_renamed.txt").use { it.readBytes() }
        )

        // 6. B-tree $INDEX_ALLOCATION promotion (>20 files in one folder, exceeding 1024-byte MFT record)
        fs.createDirectory("/", "BatchFolder")
        val batchCount = 24
        for (i in 1..batchCount) {
            val content = "Batch file payload #$i".toByteArray(Charsets.UTF_8)
            fs.writeFile(
                "/BatchFolder",
                "LongFilename_Document_${i.toString().padStart(2, '0')}.txt",
                ByteArrayInputStream(content),
                content.size.toLong()
            )
        }
        val batchList = fs.listDirectory("/BatchFolder")
        assertEquals(batchCount, batchList.size)
        assertArrayEquals(
            "Batch file payload #17".toByteArray(Charsets.UTF_8),
            fs.openInputStream("/BatchFolder/LongFilename_Document_17.txt").use { it.readBytes() }
        )

        // 7. Recursive delete of non-empty B-tree folder
        assertTrue(fs.delete("/BatchFolder"))
        assertEquals(null, fs.stat("/BatchFolder"))

        // 8. Sync & re-mount same raw disk bytes from scratch to verify on-disk persistence!
        assertTrue(fs.sync())
        assertTrue(session.syncCount >= 1)

        val remounted = UserspaceFilesystemDetector.detectAndMount(InMemoryBlockSession(disk), part).getOrThrow()
        assertFalse(remounted.volumeInfo.isReadOnly)
        assertArrayEquals(
            overwritePayload,
            remounted.openInputStream("/Backup/Moved_Clip.mkv").use { it.readBytes() }
        )
        assertArrayEquals(
            smallPayload,
            remounted.openInputStream("/Backup/SciFi_Archive/readme_renamed.txt").use { it.readBytes() }
        )
    }

    @Test
    fun ntfsDirtyVolumeMountsReadOnlyUntilUserExplicitlyEnablesWrite() {
        val disk = buildSyntheticNtfsImage(volumeLabel = "DIRTY_WIN_NTFS", dirtyFlag = true)
        val session = InMemoryBlockSession(disk)
        val part = UsbPartitionDescriptor(0, PartitionScheme.MBR, 0L, (disk.size / 512).toLong(), typeHint = "NTFS")

        val fs = UserspaceFilesystemDetector.detectAndMount(session, part).getOrThrow() as NtfsUserspaceFileSystem
        assertTrue(fs.volumeInfo.isReadOnly)
        assertTrue(fs.volumeInfo.isDirtyVolume)
        assertTrue(fs.volumeInfo.canForceMountWritable)

        // Writes are safely blocked until user explicitly opts in
        assertTrue(runCatching { fs.createDirectory("/", "Blocked") }.isFailure)

        // User explicitly clicks "Mount NTFS Read-Write"
        fs.clearDirtyFlagAndEnableWrite()
        assertFalse(fs.volumeInfo.isReadOnly)
        assertFalse(fs.volumeInfo.isDirtyVolume)
        assertFalse(fs.volumeInfo.canForceMountWritable)

        // Now writes work cleanly and survive remount as a clean volume
        val payload = "Written after clearing dirty flag".toByteArray(Charsets.UTF_8)
        fs.writeFile("/", "unlocked.txt", ByteArrayInputStream(payload), payload.size.toLong())
        assertTrue(fs.sync())

        val remounted = UserspaceFilesystemDetector.detectAndMount(InMemoryBlockSession(disk), part).getOrThrow()
        assertFalse(remounted.volumeInfo.isReadOnly)
        assertFalse(remounted.volumeInfo.isDirtyVolume)
        assertArrayEquals(payload, remounted.openInputStream("/unlocked.txt").use { it.readBytes() })
    }

    @Test
    fun virtualSandboxFileSystemAtomicMoveUpdatesFilesAndNestedFolders() {
        val fs = VirtualSandboxFileSystem(
            volumeInfo = UserspaceVolumeInfo(
                fsType = UserspaceFsType.NTFS,
                volumeLabel = "SIM_NTFS_RW",
                totalBytes = 128L * 1024 * 1024 * 1024,
                freeBytes = 90L * 1024 * 1024 * 1024,
                isReadOnly = false,
                maxSingleFileBytes = null
            ),
            initialFiles = emptyMap()
        )
        fs.createDirectory("/", "Src")
        fs.createDirectory("/", "Dst")
        val data = "sandbox-move-test".toByteArray(Charsets.UTF_8)
        fs.writeFile("/Src", "video.mp4", ByteArrayInputStream(data), data.size.toLong())

        assertTrue(fs.move("/Src/video.mp4", "/Dst", "renamed_video.mp4"))
        assertTrue(fs.listDirectory("/Src").isEmpty())
        assertArrayEquals(data, fs.openInputStream("/Dst/renamed_video.mp4").use { it.readBytes() })

        assertTrue(fs.move("/Dst", "/Src", "MovedDst"))
        assertArrayEquals(data, fs.openInputStream("/Src/MovedDst/renamed_video.mp4").use { it.readBytes() })
    }
}

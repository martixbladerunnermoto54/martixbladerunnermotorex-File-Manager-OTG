package com.example

import com.example.data.storage.ActiveUsbPartitionDescriptor
import com.example.data.storage.WriteRouteKind
import com.example.data.storage.WriteRouteResolution
import com.example.data.storage.WriteRouteResolver
import com.example.data.transfer.TransferEngine
import com.example.data.usb.NtfsBinaryCodec
import com.example.data.usb.NtfsMountMode
import com.example.data.usb.NtfsSafetyFlag
import com.example.data.usb.NtfsSafetyInspector
import com.example.data.usb.NtfsUserspaceFileSystem
import com.example.data.usb.PartitionScheme
import com.example.data.usb.RawBlockSession
import com.example.data.usb.UsbPartitionDescriptor
import com.example.data.usb.UsbScsiBotProtocol
import com.example.data.usb.UserspaceFilesystemDetector
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * Regression tests for critical data-integrity and storage safety fixes:
 * - NTFS safety inspector fails closed on missing/unreadable `$Volume`, `$LogFile`, or corrupt journal headers
 * - NTFS dirty-volume override stays locked Read-Only if `$Volume` write or `sync()` fails
 * - USB BOT SCSI CSW validation rejects nonzero `dataResidue` on fixed-length block I/O
 * - WriteRouteResolver never hijacks an unrelated read-only SD card write onto a single USB drive
 * - TransferEngine local file replacement uses backup-swap rollback when direct rename fails
 */
class Phase23AuditSafetyFixesTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private class FaultySyncNtfsBlockSession(
        private val data: ByteArray,
        override val sectorSizeBytes: Int = 512,
        override val isReadOnly: Boolean = false,
        var failWrite: Boolean = false,
        var failSync: Boolean = false
    ) : RawBlockSession {
        override val totalSectors: Long = (data.size / sectorSizeBytes).toLong()

        override fun readSectors(lba: Long, sectorCount: Int, destination: ByteArray): Int {
            val start = (lba * sectorSizeBytes).toInt()
            val len = sectorCount * sectorSizeBytes
            data.copyInto(destination, 0, start, start + len)
            return len
        }

        override fun writeSectors(lba: Long, sectorCount: Int, source: ByteArray): Int {
            if (failWrite) throw IOException("Simulated USB write fault")
            val start = (lba * sectorSizeBytes).toInt()
            val len = sectorCount * sectorSizeBytes
            source.copyInto(data, start, 0, len)
            return len
        }

        override fun syncCache(): Boolean = !failSync

        override fun close() {}
    }

    private fun writeU16Le(buf: ByteArray, off: Int, value: Int) {
        buf[off] = (value and 0xFF).toByte()
        buf[off + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun cleanRestartLog(): ByteArray = ByteArray(96).apply {
        "RSTR".toByteArray(Charsets.US_ASCII).copyInto(this, 0)
        writeU16Le(this, 24, 48)
        writeU16Le(this, 48 + 12, 0xFFFF)
    }

    private fun buildNtfsImage(
        dirtyFlag: Boolean = true,
        includeLogFile: Boolean = true,
        includeVolumeInfo: Boolean = true
    ): ByteArray {
        val sectorSize = 512
        val sectorsPerCluster = 8
        val clusterSize = sectorSize * sectorsPerCluster
        val totalClusters = 512
        val totalSectors = totalClusters * sectorsPerCluster
        val mftRecordSize = 1024
        val mftStartCluster = 4L
        val mftClusterCount = 8L
        val bitmapCluster = 16L
        val disk = ByteArray(totalClusters * clusterSize)

        disk[0] = 0xEB.toByte()
        disk[1] = 0x52
        disk[2] = 0x90.toByte()
        "NTFS    ".toByteArray(Charsets.US_ASCII).copyInto(disk, 3)
        writeU16Le(disk, 11, sectorSize)
        disk[13] = sectorsPerCluster.toByte()
        disk[21] = 0xF8.toByte()
        NtfsBinaryCodec.writeU64Le(disk, 40, totalSectors.toLong())
        NtfsBinaryCodec.writeU64Le(disk, 48, mftStartCluster)
        NtfsBinaryCodec.writeU64Le(disk, 56, 2L)
        disk[64] = (-10).toByte()
        disk[68] = 1.toByte()
        disk[510] = 0x55
        disk[511] = 0xAA.toByte()

        val nowMs = 1_735_000_000_000L
        fun writeMftRecord(recordIndex: Long, rawRecord: ByteArray) {
            val offset = (mftStartCluster * clusterSize + recordIndex * mftRecordSize).toInt()
            rawRecord.copyInto(disk, offset)
        }

        val mftDataSize = mftClusterCount * clusterSize
        val mftBitmap = ByteArray(4)
        mftBitmap[0] = 0xFF.toByte()
        mftBitmap[1] = 0xFF.toByte()
        writeMftRecord(
            0L,
            NtfsBinaryCodec.buildMftRecord(
                recordNumber = 0L,
                sequenceNumber = 1,
                flags = NtfsBinaryCodec.MFT_FLAG_IN_USE,
                attributes = listOf(
                    NtfsBinaryCodec.buildResidentAttribute(
                        NtfsBinaryCodec.ATTR_STANDARD_INFO,
                        NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = false)
                    ),
                    NtfsBinaryCodec.buildNonResidentAttribute(
                        NtfsBinaryCodec.ATTR_DATA,
                        listOf(NtfsBinaryCodec.NtfsDataRun(mftStartCluster, mftClusterCount)),
                        clusterSize,
                        mftDataSize
                    ),
                    NtfsBinaryCodec.buildResidentAttribute(NtfsBinaryCodec.ATTR_BITMAP, mftBitmap)
                ),
                mftRecordSize = mftRecordSize,
                bytesPerSector = sectorSize
            )
        )

        if (includeLogFile) {
            writeMftRecord(
                2L,
                NtfsBinaryCodec.buildMftRecord(
                    recordNumber = 2L,
                    sequenceNumber = 2,
                    flags = NtfsBinaryCodec.MFT_FLAG_IN_USE,
                    attributes = listOf(
                        NtfsBinaryCodec.buildResidentAttribute(
                            NtfsBinaryCodec.ATTR_STANDARD_INFO,
                            NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = false)
                        ),
                        NtfsBinaryCodec.buildResidentAttribute(
                            NtfsBinaryCodec.ATTR_DATA,
                            cleanRestartLog()
                        )
                    ),
                    mftRecordSize = mftRecordSize,
                    bytesPerSector = sectorSize
                )
            )
        }

        val volAttrs = mutableListOf(
            NtfsBinaryCodec.buildResidentAttribute(
                NtfsBinaryCodec.ATTR_STANDARD_INFO,
                NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = false)
            ),
            NtfsBinaryCodec.buildResidentAttribute(
                NtfsBinaryCodec.ATTR_VOLUME_NAME,
                NtfsBinaryCodec.encodeUtf16Le("AUDIT_NTFS")
            )
        )
        if (includeVolumeInfo) {
            val volInfoBody = ByteArray(12)
            volInfoBody[8] = 3
            volInfoBody[9] = 1
            writeU16Le(volInfoBody, 10, if (dirtyFlag) NtfsBinaryCodec.VOLUME_FLAG_DIRTY else 0)
            volAttrs += NtfsBinaryCodec.buildResidentAttribute(NtfsBinaryCodec.ATTR_VOLUME_INFO, volInfoBody)
        }
        writeMftRecord(
            3L,
            NtfsBinaryCodec.buildMftRecord(
                recordNumber = 3L,
                sequenceNumber = 3,
                flags = NtfsBinaryCodec.MFT_FLAG_IN_USE,
                attributes = volAttrs,
                mftRecordSize = mftRecordSize,
                bytesPerSector = sectorSize
            )
        )

        writeMftRecord(
            5L,
            NtfsBinaryCodec.buildMftRecord(
                recordNumber = 5L,
                sequenceNumber = 5,
                flags = NtfsBinaryCodec.MFT_FLAG_IN_USE or NtfsBinaryCodec.MFT_FLAG_DIRECTORY,
                attributes = listOf(
                    NtfsBinaryCodec.buildResidentAttribute(
                        NtfsBinaryCodec.ATTR_STANDARD_INFO,
                        NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = true)
                    ),
                    NtfsBinaryCodec.buildResidentAttribute(
                        NtfsBinaryCodec.ATTR_INDEX_ROOT,
                        NtfsBinaryCodec.buildIndexRootBody(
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
        )

        val bitmapBytes = ByteArray(totalClusters / 8)
        for (c in 0..bitmapCluster.toInt()) {
            bitmapBytes[c / 8] = (bitmapBytes[c / 8].toInt() or (1 shl (c % 8))).toByte()
        }
        bitmapBytes.copyInto(disk, (bitmapCluster * clusterSize).toInt())
        writeMftRecord(
            6L,
            NtfsBinaryCodec.buildMftRecord(
                recordNumber = 6L,
                sequenceNumber = 6,
                flags = NtfsBinaryCodec.MFT_FLAG_IN_USE,
                attributes = listOf(
                    NtfsBinaryCodec.buildResidentAttribute(
                        NtfsBinaryCodec.ATTR_STANDARD_INFO,
                        NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = false)
                    ),
                    NtfsBinaryCodec.buildNonResidentAttribute(
                        NtfsBinaryCodec.ATTR_DATA,
                        listOf(NtfsBinaryCodec.NtfsDataRun(bitmapCluster, 1L)),
                        clusterSize,
                        bitmapBytes.size.toLong()
                    )
                ),
                mftRecordSize = mftRecordSize,
                bytesPerSector = sectorSize
            )
        )

        return disk
    }

    @Test
    fun ntfsSafetyInspectorFailsClosedOnMissingVolumeOrLogMetadata() {
        val missingVolume = NtfsSafetyInspector.inspect(
            isHardwareReadOnly = false,
            hasWritableMetadata = true,
            readVolumeInfoFlags = { null },
            readHiberfilHeader = { null },
            readLogFileHeader = { cleanRestartLog() }
        )
        assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, missingVolume.mountMode)
        assertTrue(NtfsSafetyFlag.INSPECTION_FAILED in missingVolume.flags)

        val missingLog = NtfsSafetyInspector.inspect(
            isHardwareReadOnly = false,
            hasWritableMetadata = true,
            readVolumeInfoFlags = { 0 },
            readHiberfilHeader = { null },
            readLogFileHeader = { null }
        )
        assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, missingLog.mountMode)
        assertTrue(NtfsSafetyFlag.INSPECTION_FAILED in missingLog.flags)

        val corruptLog = NtfsSafetyInspector.inspect(
            isHardwareReadOnly = false,
            hasWritableMetadata = true,
            readVolumeInfoFlags = { 0 },
            readHiberfilHeader = { null },
            readLogFileHeader = { "BAD!".toByteArray(Charsets.US_ASCII) + ByteArray(60) }
        )
        assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, corruptLog.mountMode)
        assertTrue(NtfsSafetyFlag.UNCLEAN_LOG_FILE in corruptLog.flags)

        val truncatedLog = NtfsSafetyInspector.inspect(
            isHardwareReadOnly = false,
            hasWritableMetadata = true,
            readVolumeInfoFlags = { 0 },
            readHiberfilHeader = { null },
            readLogFileHeader = { byteArrayOf(0x01, 0x02) }
        )
        assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, truncatedLog.mountMode)
        assertTrue(NtfsSafetyFlag.UNCLEAN_LOG_FILE in truncatedLog.flags)

        // Legitimately absent hiberfil.sys with clean $Volume and $LogFile MUST remain writable
        val cleanNoHiber = NtfsSafetyInspector.inspect(
            isHardwareReadOnly = false,
            hasWritableMetadata = true,
            readVolumeInfoFlags = { 0 },
            readHiberfilHeader = { null },
            readLogFileHeader = { cleanRestartLog() }
        )
        assertEquals(NtfsMountMode.READ_WRITE, cleanNoHiber.mountMode)
        assertTrue(cleanNoHiber.isCleanForWrite)
    }

    @Test
    fun ntfsMountFailsClosedWhenLogFileOrVolumeInfoMissing() {
        val noLogDisk = buildNtfsImage(dirtyFlag = false, includeLogFile = false, includeVolumeInfo = true)
        val noLogFs = UserspaceFilesystemDetector.detectAndMount(
            FaultySyncNtfsBlockSession(noLogDisk),
            UsbPartitionDescriptor(0, PartitionScheme.MBR, 0L, (noLogDisk.size / 512).toLong(), typeHint = "NTFS")
        ).getOrThrow() as NtfsUserspaceFileSystem
        assertTrue(noLogFs.volumeInfo.isReadOnly)
        assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, noLogFs.volumeInfo.ntfsMountMode)

        val noVolInfoDisk = buildNtfsImage(dirtyFlag = false, includeLogFile = true, includeVolumeInfo = false)
        val noVolInfoFs = UserspaceFilesystemDetector.detectAndMount(
            FaultySyncNtfsBlockSession(noVolInfoDisk),
            UsbPartitionDescriptor(0, PartitionScheme.MBR, 0L, (noVolInfoDisk.size / 512).toLong(), typeHint = "NTFS")
        ).getOrThrow() as NtfsUserspaceFileSystem
        assertTrue(noVolInfoFs.volumeInfo.isReadOnly)
        assertEquals(NtfsMountMode.READ_ONLY_DIRTY_FALLBACK, noVolInfoFs.volumeInfo.ntfsMountMode)
    }

    @Test
    fun ntfsDirtyOverrideStaysReadOnlyWhenWriteOrSyncFails() {
        val disk = buildNtfsImage(dirtyFlag = true, includeLogFile = true, includeVolumeInfo = true)
        val session = FaultySyncNtfsBlockSession(disk)
        val part = UsbPartitionDescriptor(0, PartitionScheme.MBR, 0L, (disk.size / 512).toLong(), typeHint = "NTFS")
        val fs = UserspaceFilesystemDetector.detectAndMount(session, part).getOrThrow() as NtfsUserspaceFileSystem
        assertTrue(fs.volumeInfo.isReadOnly)

        // Write failure must keep volume locked Read-Only
        session.failWrite = true
        assertFalse(fs.enableDirtyOverrideReadWrite())
        assertTrue(fs.volumeInfo.isReadOnly)
        assertTrue(fs.volumeInfo.isDirtyVolume)

        // Sync failure must also keep volume locked Read-Only
        session.failWrite = false
        session.failSync = true
        assertFalse(fs.enableDirtyOverrideReadWrite())
        assertTrue(fs.volumeInfo.isReadOnly)
        assertTrue(fs.volumeInfo.isDirtyVolume)

        // Once both write and sync succeed, override unlocks cleanly
        session.failSync = false
        assertTrue(fs.enableDirtyOverrideReadWrite())
        assertFalse(fs.volumeInfo.isReadOnly)
        assertFalse(fs.volumeInfo.isDirtyVolume)
    }

    @Test
    fun usbCswValidationRejectsNonZeroResidueForFixedLengthBlockIo() {
        val passedWithResidue = UsbScsiBotProtocol.CommandStatusWrapper(
            signature = UsbScsiBotProtocol.CSW_SIGNATURE,
            tag = 42,
            dataResidue = 512,
            status = UsbScsiBotProtocol.CSW_STATUS_PASSED
        )
        // Allowed for variable-length INQUIRY / REQUEST SENSE
        assertTrue(UsbScsiBotProtocol.validateCswTransfer(passedWithResidue, requireZeroResidue = false).isSuccess)
        // Rejected for READ/WRITE/READ CAPACITY
        assertTrue(UsbScsiBotProtocol.validateCswTransfer(passedWithResidue, requireZeroResidue = true).isFailure)

        val cleanPass = passedWithResidue.copy(dataResidue = 0)
        assertTrue(UsbScsiBotProtocol.validateCswTransfer(cleanPass, requireZeroResidue = true).isSuccess)

        val phaseErr = cleanPass.copy(status = UsbScsiBotProtocol.CSW_STATUS_PHASE_ERROR)
        assertTrue(UsbScsiBotProtocol.validateCswTransfer(phaseErr, requireZeroResidue = false).isFailure)
        assertTrue(UsbScsiBotProtocol.validateCswTransfer(phaseErr, requireZeroResidue = true).isFailure)
    }

    @Test
    fun writeRouteResolverNeverRedirectsReadOnlySdCardToUnrelatedSingleUsb() {
        val unrelatedUsb = listOf(
            ActiveUsbPartitionDescriptor(
                deviceId = 77,
                partitionIndex = 0,
                displayName = "SAMSUNG_USB",
                isWritable = true
            )
        )
        val result = WriteRouteResolver.resolveRemovableFallback(
            rawFilePath = "/storage/AAAA-BBBB/Camera/shot.jpg",
            originalUri = null,
            safGrants = emptyList(),
            usbPartitions = unrelatedUsb,
            hasPhysicalUsbAttached = true,
            safSubpathMapper = { _, _ -> null },
            usbSubpathBuilder = { dev, part, rel -> null to "usb://$dev/$part/$rel" }
        )
        assertTrue(result is WriteRouteResolution.NeedsUserAction)

        // Matching volume identity routes cleanly
        val matchingUsb = listOf(
            ActiveUsbPartitionDescriptor(
                deviceId = 77,
                partitionIndex = 0,
                displayName = "AAAA-BBBB",
                isWritable = true
            )
        )
        val matched = WriteRouteResolver.resolveRemovableFallback(
            rawFilePath = "/storage/AAAA-BBBB/Camera/shot.jpg",
            originalUri = null,
            safGrants = emptyList(),
            usbPartitions = matchingUsb,
            hasPhysicalUsbAttached = true,
            safSubpathMapper = { _, _ -> null },
            usbSubpathBuilder = { dev, part, rel -> null to "usb://$dev/$part/$rel" }
        )
        assertTrue(matched is WriteRouteResolution.Resolved)
        assertEquals(WriteRouteKind.USB_OTG_BRIDGE, (matched as WriteRouteResolution.Resolved).routeKind)
    }

    @Test
    fun replaceLocalFileSafelyRollsBackBackupWhenFinalizeFails() {
        val dir = tempDir.newFolder("swap_rollback")
        val target = File(dir, "report.pdf")
        val temp = File(dir, ".report.pdf.tmp")
        val oldData = "original-important-data".toByteArray(Charsets.UTF_8)
        val newData = "replacement-data".toByteArray(Charsets.UTF_8)
        target.writeBytes(oldData)
        temp.writeBytes(newData)

        // Simulate non-POSIX filesystem where direct temp->target fails, target->bak succeeds,
        // temp->target fails again, and bak->target restores the original safely.
        val err = runCatching {
            TransferEngine.replaceLocalFileSafely(
                tempFile = temp,
                targetFile = target,
                replaceExisting = true,
                renameOp = { src, dst ->
                    when {
                        src == temp && dst == target -> false
                        src == target && dst.name.endsWith(".bladerunner_bak") -> src.renameTo(dst)
                        src.name.endsWith(".bladerunner_bak") && dst == target -> src.renameTo(dst)
                        else -> false
                    }
                }
            )
        }
        assertTrue(err.isFailure)
        assertTrue(target.exists())
        assertArrayEquals(oldData, target.readBytes())
        assertTrue(temp.exists())
        assertArrayEquals(newData, temp.readBytes())

        // Now verify successful backup-swap deletes the backup and writes new data cleanly
        TransferEngine.replaceLocalFileSafely(
            tempFile = temp,
            targetFile = target,
            replaceExisting = true,
            renameOp = { src, dst ->
                if (src == temp && dst == target && target.exists()) {
                    false // force backup-swap path
                } else {
                    src.renameTo(dst)
                }
            }
        )
        assertTrue(target.exists())
        assertArrayEquals(newData, target.readBytes())
        assertFalse(temp.exists())
        assertTrue(dir.listFiles()?.none { it.name.endsWith(".bladerunner_bak") } == true)
    }
}

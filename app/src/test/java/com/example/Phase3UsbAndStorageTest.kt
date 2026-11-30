package com.example

import com.example.data.storage.PreflightCheckResult
import com.example.data.storage.PreflightErrorCode
import com.example.data.storage.StorageCapabilities
import com.example.data.storage.TransferPreflightValidator
import com.example.data.usb.UsbDeviceClassifier
import com.example.data.usb.UsbDeviceRole
import com.example.data.usb.UsbInterfaceDescriptorSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for Phase 3 (USB & Storage Reliability):
 * - UsbDeviceClassifier (MSC BOT, UAS, Card Reader, MTP, PTP, USB Hub)
 * - TransferPreflightValidator (FAT32 exact 4 GiB-1 boundary, folder aggregate safety, free space, read-only)
 * - /proc/self/mounts filesystem type resolution
 */
class Phase3UsbAndStorageTest {

    @Test
    fun usbClassifier_identifiesMassStorageBotUasAndCardReader() {
        val flashDrive = UsbDeviceClassifier.classify(
            deviceClass = 0,
            deviceSubclass = 0,
            deviceProtocol = 0,
            productName = "SanDisk Ultra USB 3.0",
            manufacturerName = "SanDisk",
            interfaces = listOf(
                UsbInterfaceDescriptorSnapshot(
                    interfaceClass = UsbDeviceClassifier.USB_CLASS_MASS_STORAGE,
                    interfaceSubclass = UsbDeviceClassifier.SUBCLASS_SCSI_TRANSPARENT,
                    interfaceProtocol = UsbDeviceClassifier.PROTOCOL_BULK_ONLY_TRANSPORT,
                    bulkInCount = 1,
                    bulkOutCount = 1,
                    maxPacketSizeBytes = 1024
                )
            )
        )
        assertEquals(UsbDeviceRole.MASS_STORAGE_BOT, flashDrive.role)
        assertTrue(flashDrive.role.isBlockStorageCapable)
        assertTrue(flashDrive.isMassStorage && flashDrive.isBulkOnlyTransport)
        assertFalse(flashDrive.isMtp || flashDrive.isPtp || flashDrive.isHub)

        val uasSsd = UsbDeviceClassifier.classify(
            deviceClass = 0,
            deviceSubclass = 0,
            deviceProtocol = 0,
            productName = "Samsung T7 NVMe",
            manufacturerName = "Samsung",
            interfaces = listOf(
                UsbInterfaceDescriptorSnapshot(
                    interfaceClass = UsbDeviceClassifier.USB_CLASS_MASS_STORAGE,
                    interfaceSubclass = UsbDeviceClassifier.SUBCLASS_SCSI_TRANSPARENT,
                    interfaceProtocol = UsbDeviceClassifier.PROTOCOL_UAS
                )
            )
        )
        assertEquals(UsbDeviceRole.MASS_STORAGE_UAS, uasSsd.role)
        assertTrue(uasSsd.isUas && uasSsd.role.isBlockStorageCapable)

        val cardReader = UsbDeviceClassifier.classify(
            deviceClass = 0,
            deviceSubclass = 0,
            deviceProtocol = 0,
            productName = "USB 3.0 MicroSD Card Reader",
            manufacturerName = "Genesys Logic",
            interfaces = listOf(
                UsbInterfaceDescriptorSnapshot(
                    interfaceClass = UsbDeviceClassifier.USB_CLASS_MASS_STORAGE,
                    interfaceSubclass = UsbDeviceClassifier.SUBCLASS_SCSI_TRANSPARENT,
                    interfaceProtocol = UsbDeviceClassifier.PROTOCOL_BULK_ONLY_TRANSPORT
                )
            )
        )
        assertEquals(UsbDeviceRole.CARD_READER, cardReader.role)
        assertTrue(cardReader.isCardReader && cardReader.role.isBlockStorageCapable)
    }

    @Test
    fun usbClassifier_neverTreatsMtpPtpOrHubAsBlockStorage() {
        val mtpPhone = UsbDeviceClassifier.classify(
            deviceClass = 0,
            deviceSubclass = 0,
            deviceProtocol = 0,
            productName = "Pixel 9",
            manufacturerName = "Google",
            interfaces = listOf(
                UsbInterfaceDescriptorSnapshot(
                    interfaceClass = UsbDeviceClassifier.USB_CLASS_STILL_IMAGE,
                    interfaceSubclass = UsbDeviceClassifier.SUBCLASS_STILL_IMAGE,
                    interfaceProtocol = UsbDeviceClassifier.PROTOCOL_PTP_MTP,
                    interfaceName = "MTP"
                )
            )
        )
        assertEquals(UsbDeviceRole.MTP_DEVICE, mtpPhone.role)
        assertTrue(mtpPhone.isMtp)
        assertFalse(mtpPhone.isMassStorage)
        assertFalse(mtpPhone.role.isBlockStorageCapable)

        val ptpCamera = UsbDeviceClassifier.classify(
            deviceClass = 0,
            deviceSubclass = 0,
            deviceProtocol = 0,
            productName = "EOS R6",
            manufacturerName = "Canon",
            interfaces = listOf(
                UsbInterfaceDescriptorSnapshot(
                    interfaceClass = UsbDeviceClassifier.USB_CLASS_STILL_IMAGE,
                    interfaceSubclass = UsbDeviceClassifier.SUBCLASS_STILL_IMAGE,
                    interfaceProtocol = UsbDeviceClassifier.PROTOCOL_PTP_MTP
                )
            )
        )
        assertEquals(UsbDeviceRole.PTP_CAMERA, ptpCamera.role)
        assertTrue(ptpCamera.isPtp)
        assertFalse(ptpCamera.isMtp)
        assertFalse(ptpCamera.role.isBlockStorageCapable)

        val hub = UsbDeviceClassifier.classify(
            deviceClass = UsbDeviceClassifier.USB_CLASS_HUB,
            deviceSubclass = 0,
            deviceProtocol = 1,
            productName = "4-Port USB 3.0 Hub",
            manufacturerName = "VIA Labs",
            interfaces = listOf(
                UsbInterfaceDescriptorSnapshot(
                    interfaceClass = UsbDeviceClassifier.USB_CLASS_HUB,
                    interfaceSubclass = 0,
                    interfaceProtocol = 0
                )
            )
        )
        assertEquals(UsbDeviceRole.USB_HUB, hub.role)
        assertTrue(hub.isHub)
        assertFalse(hub.role.isBlockStorageCapable)
    }

    @Test
    fun preflightValidator_enforcesExactFat32SingleFileBoundary() {
        val fat32Caps = StorageCapabilities(
            providerName = "USB Drive",
            canWrite = true,
            filesystemHint = "FAT32",
            maxSingleFileBytes = StorageCapabilities.FAT32_MAX_FILE_BYTES
        )

        // Exact maximum (2^32 - 1 = 4,294,967,295 bytes) MUST pass
        val atLimit = TransferPreflightValidator.validate(
            files = listOf("exact_max.iso" to 4_294_967_295L),
            destinationCapabilities = fat32Caps,
            destinationAvailableBytes = 10_000_000_000L
        )
        assertTrue(atLimit is PreflightCheckResult.Passed)

        // 1 byte over limit (4,294,967,296 bytes) MUST fail with FAT32_FILE_TOO_LARGE
        val overLimit = TransferPreflightValidator.validate(
            files = listOf("too_big.mkv" to 4_294_967_296L),
            destinationCapabilities = fat32Caps,
            destinationAvailableBytes = 10_000_000_000L
        )
        assertTrue(overLimit is PreflightCheckResult.Failed)
        assertEquals(PreflightErrorCode.FAT32_FILE_TOO_LARGE, (overLimit as PreflightCheckResult.Failed).code)

        // A 5 GB folder composed of smaller files MUST pass FAT32 single-file check (only free space checked)
        val largeFolderAggregate = TransferPreflightValidator.validate(
            files = emptyList(),
            destinationCapabilities = fat32Caps,
            destinationAvailableBytes = 10_000_000_000L,
            additionalDirectoryBytes = 5_000_000_000L
        )
        assertTrue(largeFolderAggregate is PreflightCheckResult.Passed)
    }

    @Test
    fun preflightValidator_checksExFatAllowanceFreeSpaceAndReadOnly() {
        val exFatCaps = StorageCapabilities(
            providerName = "USB SSD",
            canWrite = true,
            filesystemHint = "exFAT",
            maxSingleFileBytes = null
        )

        val exFat6Gb = TransferPreflightValidator.validate(
            files = listOf("backup_6gb.img" to 6_000_000_000L),
            destinationCapabilities = exFatCaps,
            destinationAvailableBytes = 20_000_000_000L
        )
        assertTrue(exFat6Gb is PreflightCheckResult.Passed)

        val lowSpace = TransferPreflightValidator.validate(
            files = listOf("video.mp4" to 2_000_000_000L),
            destinationCapabilities = exFatCaps,
            destinationAvailableBytes = 500_000_000L
        )
        assertTrue(lowSpace is PreflightCheckResult.Failed)
        assertEquals(PreflightErrorCode.INSUFFICIENT_FREE_SPACE, (lowSpace as PreflightCheckResult.Failed).code)

        val readOnly = TransferPreflightValidator.validate(
            files = listOf("doc.txt" to 128L),
            destinationCapabilities = StorageCapabilities(providerName = "RO SD Card", canWrite = false),
            destinationAvailableBytes = 1_000_000L
        )
        assertTrue(readOnly is PreflightCheckResult.Failed)
        assertEquals(PreflightErrorCode.DESTINATION_READ_ONLY, (readOnly as PreflightCheckResult.Failed).code)
    }


    @Test
    fun preflightValidator_saturatesOverflowingAggregateSizeBeforeFreeSpaceCheck() {
        val result = TransferPreflightValidator.validate(
            files = listOf(
                "first.bin" to Long.MAX_VALUE,
                "second.bin" to 1L
            ),
            destinationCapabilities = StorageCapabilities(
                providerName = "USB SSD",
                canWrite = true,
                filesystemHint = "exFAT"
            ),
            destinationAvailableBytes = Long.MAX_VALUE - 1L
        )

        assertTrue(result is PreflightCheckResult.Failed)
        assertEquals(
            PreflightErrorCode.INSUFFICIENT_FREE_SPACE,
            (result as PreflightCheckResult.Failed).code
        )
    }

    @Test
    fun mountTableParser_resolvesLongestPrefixAndFilesystemLimits() {
        val sampleMounts = sequenceOf(
            "/dev/block/dm-0 / ext4 ro 0 0",
            "/dev/block/sda1 /mnt/media_rw/4A3B-9C1D vfat rw,dirsync 0 0",
            "/dev/block/sdb1 /mnt/media_rw/EXFAT-SSD exfat rw 0 0",
            "/dev/block/sdc1 /mnt/media_rw/NTFS-DRIVE ntfs3 ro 0 0"
        )

        val vfat = TransferPreflightValidator.resolveMountEntry("/mnt/media_rw/4A3B-9C1D/DCIM/100ANDRO", sampleMounts)
        assertEquals("FAT32", vfat?.filesystemLabel)
        assertEquals(StorageCapabilities.FAT32_MAX_FILE_BYTES, vfat?.maxSingleFileBytes)

        val exfat = TransferPreflightValidator.resolveMountEntry("/mnt/media_rw/EXFAT-SSD/Movies", sampleMounts)
        assertEquals("exFAT", exfat?.filesystemLabel)
        assertNull(exfat?.maxSingleFileBytes)

        val ntfs = TransferPreflightValidator.resolveMountEntry("/mnt/media_rw/NTFS-DRIVE/Docs", sampleMounts)
        assertEquals("NTFS / FUSE Block", ntfs?.filesystemLabel)
        assertNull(ntfs?.maxSingleFileBytes)
    }
}

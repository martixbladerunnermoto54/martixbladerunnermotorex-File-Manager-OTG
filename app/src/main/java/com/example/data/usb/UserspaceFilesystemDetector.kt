package com.example.data.usb

import java.io.IOException

object UserspaceFilesystemDetector {

    fun detectAndMount(
        session: RawBlockSession,
        partition: UsbPartitionDescriptor
    ): Result<UserspaceFileSystem> = runCatching {
        val boot = ByteArray(session.sectorSizeBytes)
        session.readSectors(partition.startLba, 1, boot)
        val oemName = String(boot, 3, 8, Charsets.US_ASCII)
        when {
            oemName == "EXFAT   " -> ExFatReadOnlyFileSystem(session, partition.startLba)
            oemName == "NTFS    " -> NtfsUserspaceFileSystem.mount(PartitionBlockSlice(session, partition))
            else -> throw IOException("Unsupported or unrecognized filesystem signature: '$oemName'")
        }
    }
}

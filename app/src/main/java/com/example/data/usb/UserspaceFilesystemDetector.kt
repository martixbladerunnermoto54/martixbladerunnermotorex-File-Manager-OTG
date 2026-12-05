package com.example.data.usb

import java.io.IOException

/**
 * Probes a partition's boot sector / superblock and constructs the matching pure-Kotlin
 * [UserspaceFileSystem] driver (FAT12/16/32 R/W, NTFS R/W, exFAT R/O, ext2/3/4 R/O).
 */
object UserspaceFilesystemDetector {

    fun detectAndMount(
        session: RawBlockSession,
        partition: UsbPartitionDescriptor
    ): Result<UserspaceFileSystem> {
        val slice = PartitionBlockSlice(session, partition.startLba, partition.sectorCount)
        return runCatching {
            if (slice.totalBytes < 2048L) {
                throw IOException("Partition is too small (${slice.totalBytes} bytes) to host a recognized filesystem.")
            }
            val boot = slice.readBytes(0L, 512)
            val oem = String(boot, 3, 8, Charsets.US_ASCII)

            when {
                oem == "EXFAT   " -> ExFatReadOnlyFileSystem.mount(slice)
                oem == "NTFS    " -> NtfsUserspaceFileSystem.mount(slice)
                isValidFatBootSector(boot) -> FatUserspaceFileSystem.mount(slice)
                else -> {
                    val sb = slice.readBytes(1024L, 256)
                    val extMagic = readU16Le(sb, 56)
                    if (extMagic == 0xEF53) {
                        ExtReadOnlyFileSystem.mount(slice)
                    } else {
                        throw UnsupportedOperationException(
                            "Partition ${partition.index + 1} (${partition.typeHint}) does not contain a supported FAT/exFAT/NTFS/ext4 header (may be RAW, BitLocker-encrypted, APFS, or unformatted)."
                        )
                    }
                }
            }
        }
    }

    private fun isValidFatBootSector(boot: ByteArray): Boolean {
        val sig = readU16Le(boot, 510)
        if (sig != 0xAA55) return false
        val bytesPerSec = readU16Le(boot, 11)
        val secPerClus = boot[13].toInt() and 0xFF
        val reserved = readU16Le(boot, 14)
        val numFats = boot[16].toInt() and 0xFF
        if (bytesPerSec !in setOf(512, 1024, 2048, 4096)) return false
        if (secPerClus == 0 || (secPerClus and (secPerClus - 1)) != 0) return false
        if (reserved == 0 || numFats !in 1..2) return false
        val fatSize16 = readU16Le(boot, 22)
        val fatSize32 = readU32Le(boot, 36)
        return fatSize16 > 0 || fatSize32 > 0L
    }
}

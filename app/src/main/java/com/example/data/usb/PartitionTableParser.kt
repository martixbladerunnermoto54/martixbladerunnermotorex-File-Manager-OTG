package com.example.data.usb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

enum class PartitionScheme(val label: String) {
    MBR("MBR"),
    GPT("GPT"),
    SUPERFLOPPY("Superfloppy (Raw Volume)")
}

data class UsbPartitionDescriptor(
    val index: Int,
    val scheme: PartitionScheme,
    val startLba: Long,
    val sectorCount: Long,
    val typeCode: Int = 0,
    val typeGuid: String = "",
    val typeHint: String,
    val label: String = "",
    val isBootable: Boolean = false
) {
    fun sizeBytes(sectorSize: Int): Long = sectorCount * sectorSize.toLong()
}

/**
 * Pure-Kotlin, zero-Android-dependency MBR (primary + EBR logical) and GPT partition table parser
 * with automatic Superfloppy fallback for unpartitioned USB flash drives.
 */
object PartitionTableParser {

    private const val MBR_SIGNATURE_OFFSET = 510
    private const val MBR_PARTITION_TABLE_OFFSET = 446
    private const val MBR_ENTRY_SIZE = 16
    private const val MAX_EBR_CHAIN_DEPTH = 32
    private const val MAX_GPT_ENTRIES = 128

    // Well-known GPT Partition Type GUIDs (uppercase canonical format)
    private const val GUID_UNUSED = "00000000-0000-0000-0000-000000000000"
    private const val GUID_EFI_SYSTEM = "C12A7328-F81F-11D2-BA4B-00A0C93EC93B"
    private const val GUID_MS_BASIC_DATA = "EBD0A0A2-B9E5-4433-87C0-68B6B72699C7"
    private const val GUID_MS_RESERVED = "E3C9E316-0B5C-4DB8-817D-F92DF00215AE"
    private const val GUID_LINUX_FS = "0FC63DAF-8483-4772-8E79-3D69D8477DE4"
    private const val GUID_LINUX_SWAP = "0657FD6D-A4AB-43C4-84E5-0933C84B4F4F"
    private const val GUID_APPLE_HFS = "48465300-0000-11AA-AA11-00306543ECAC"
    private const val GUID_APPLE_APFS = "7C3457EF-0000-11AA-AA11-00306543ECAC"

    fun parse(session: RawBlockSession): List<UsbPartitionDescriptor> {
        val sectorSize = session.sectorSizeBytes.coerceAtLeast(512)
        if (session.totalSectors <= 0L) return emptyList()

        val lba0 = ByteArray(sectorSize)
        val read = session.readSectors(0L, 1, lba0)
        if (read < 512) return emptyList()

        val hasBootSig = (lba0[MBR_SIGNATURE_OFFSET].toInt() and 0xFF) == 0x55 &&
            (lba0[MBR_SIGNATURE_OFFSET + 1].toInt() and 0xFF) == 0xAA

        // Check if LBA 0 is directly a filesystem boot sector (Superfloppy USB drive)
        if (looksLikeSuperfloppyBootSector(lba0)) {
            return listOf(
                UsbPartitionDescriptor(
                    index = 0,
                    scheme = PartitionScheme.SUPERFLOPPY,
                    startLba = 0L,
                    sectorCount = session.totalSectors,
                    typeHint = detectSuperfloppyHint(lba0)
                )
            )
        }

        if (hasBootSig) {
            // Check for GPT protective MBR (partition type 0xEE) or valid GPT header at LBA 1
            val hasProtectiveMbr = (0 until 4).any { i ->
                val off = MBR_PARTITION_TABLE_OFFSET + i * MBR_ENTRY_SIZE
                (lba0[off + 4].toInt() and 0xFF) == 0xEE
            }
            if (hasProtectiveMbr && session.totalSectors > 2L) {
                val gpt = parseGpt(session, sectorSize)
                if (gpt.isNotEmpty()) return gpt
            }

            // Parse MBR primary + EBR extended partitions
            val mbr = parseMbr(session, lba0, sectorSize)
            if (mbr.isNotEmpty()) return mbr
        }

        // Check for unpartitioned ext2/3/4 superblock at byte offset 1024
        if (hasExtSuperblockAtOffset1024(session, sectorSize)) {
            return listOf(
                UsbPartitionDescriptor(
                    index = 0,
                    scheme = PartitionScheme.SUPERFLOPPY,
                    startLba = 0L,
                    sectorCount = session.totalSectors,
                    typeHint = "Linux ext2/3/4"
                )
            )
        }

        return emptyList()
    }

    private fun parseGpt(session: RawBlockSession, sectorSize: Int): List<UsbPartitionDescriptor> {
        val header = ByteArray(sectorSize)
        if (session.readSectors(1L, 1, header) < 92) return emptyList()

        // Signature "EFI PART"
        val sig = String(header, 0, 8, Charsets.US_ASCII)
        if (sig != "EFI PART") return emptyList()

        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = buf.getInt(12)
        if (headerSize < 92 || headerSize > sectorSize) return emptyList()

        val entryStartLba = buf.getLong(72)
        val numEntries = buf.getInt(80).coerceIn(0, MAX_GPT_ENTRIES)
        val entrySize = buf.getInt(84)
        if (entryStartLba <= 0L || entrySize < 128 || entrySize > 512 || numEntries == 0) {
            return emptyList()
        }

        val totalBytes = numEntries * entrySize
        val sectorsNeeded = ((totalBytes + sectorSize - 1) / sectorSize).coerceAtLeast(1)
        if (entryStartLba + sectorsNeeded > session.totalSectors) return emptyList()

        val tableBytes = ByteArray(sectorsNeeded * sectorSize)
        if (session.readSectors(entryStartLba, sectorsNeeded, tableBytes) < totalBytes) {
            return emptyList()
        }

        val results = mutableListOf<UsbPartitionDescriptor>()
        val tb = ByteBuffer.wrap(tableBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until numEntries) {
            val base = i * entrySize
            val guid = readMixedEndianGuid(tableBytes, base)
            if (guid == GUID_UNUSED) continue
            val firstLba = tb.getLong(base + 32)
            val lastLba = tb.getLong(base + 40)
            if (firstLba <= 0L || lastLba < firstLba || lastLba >= session.totalSectors) continue
            val count = (lastLba - firstLba) + 1L
            val label = decodeUtf16LeName(tableBytes, base + 56, 72)
            val hint = when (guid) {
                GUID_MS_BASIC_DATA -> "FAT / exFAT / NTFS"
                GUID_EFI_SYSTEM -> "EFI System (FAT)"
                GUID_MS_RESERVED -> "Microsoft Reserved"
                GUID_LINUX_FS -> "Linux Filesystem (ext2/3/4)"
                GUID_LINUX_SWAP -> "Linux Swap"
                GUID_APPLE_HFS -> "Apple HFS+"
                GUID_APPLE_APFS -> "Apple APFS"
                else -> "GPT Data Partition"
            }
            // Skip Microsoft Reserved / Swap partitions unless nothing else exists
            results.add(
                UsbPartitionDescriptor(
                    index = results.size,
                    scheme = PartitionScheme.GPT,
                    startLba = firstLba,
                    sectorCount = count,
                    typeGuid = guid,
                    typeHint = hint,
                    label = label
                )
            )
        }
        return results
    }

    private fun parseMbr(
        session: RawBlockSession,
        lba0: ByteArray,
        sectorSize: Int
    ): List<UsbPartitionDescriptor> {
        val buf = ByteBuffer.wrap(lba0).order(ByteOrder.LITTLE_ENDIAN)
        val results = mutableListOf<UsbPartitionDescriptor>()
        for (i in 0 until 4) {
            val off = MBR_PARTITION_TABLE_OFFSET + i * MBR_ENTRY_SIZE
            val bootFlag = lba0[off].toInt() and 0xFF
            val type = lba0[off + 4].toInt() and 0xFF
            val startLba = buf.getInt(off + 8).toLong() and 0xFFFFFFFFL
            val sectorCount = buf.getInt(off + 12).toLong() and 0xFFFFFFFFL
            if (type == 0x00 || sectorCount == 0L || startLba == 0L) continue
            if (startLba + sectorCount > session.totalSectors) continue

            if (type == 0x05 || type == 0x0F) {
                parseExtendedChain(session, startLba, sectorSize, results)
            } else {
                results.add(
                    UsbPartitionDescriptor(
                        index = results.size,
                        scheme = PartitionScheme.MBR,
                        startLba = startLba,
                        sectorCount = sectorCount,
                        typeCode = type,
                        typeHint = mbrTypeHint(type),
                        isBootable = bootFlag == 0x80
                    )
                )
            }
        }
        return results
    }

    private fun parseExtendedChain(
        session: RawBlockSession,
        extendedBaseLba: Long,
        sectorSize: Int,
        out: MutableList<UsbPartitionDescriptor>
    ) {
        var currentEbrLba = extendedBaseLba
        val visited = HashSet<Long>()
        val ebr = ByteArray(sectorSize)
        for (step in 0 until MAX_EBR_CHAIN_DEPTH) {
            if (!visited.add(currentEbrLba)) break
            if (currentEbrLba <= 0L || currentEbrLba >= session.totalSectors) break
            if (session.readSectors(currentEbrLba, 1, ebr) < 512) break
            if ((ebr[MBR_SIGNATURE_OFFSET].toInt() and 0xFF) != 0x55 ||
                (ebr[MBR_SIGNATURE_OFFSET + 1].toInt() and 0xFF) != 0xAA
            ) break

            val buf = ByteBuffer.wrap(ebr).order(ByteOrder.LITTLE_ENDIAN)
            // Entry 0: logical partition relative to current EBR
            val off0 = MBR_PARTITION_TABLE_OFFSET
            val type0 = ebr[off0 + 4].toInt() and 0xFF
            val relStart0 = buf.getInt(off0 + 8).toLong() and 0xFFFFFFFFL
            val count0 = buf.getInt(off0 + 12).toLong() and 0xFFFFFFFFL
            if (type0 != 0 && count0 > 0L) {
                val absStart = currentEbrLba + relStart0
                if (absStart + count0 <= session.totalSectors) {
                    out.add(
                        UsbPartitionDescriptor(
                            index = out.size,
                            scheme = PartitionScheme.MBR,
                            startLba = absStart,
                            sectorCount = count0,
                            typeCode = type0,
                            typeHint = mbrTypeHint(type0)
                        )
                    )
                }
            }

            // Entry 1: next EBR relative to extendedBaseLba
            val off1 = MBR_PARTITION_TABLE_OFFSET + MBR_ENTRY_SIZE
            val type1 = ebr[off1 + 4].toInt() and 0xFF
            val relNext = buf.getInt(off1 + 8).toLong() and 0xFFFFFFFFL
            if ((type1 == 0x05 || type1 == 0x0F) && relNext > 0L) {
                currentEbrLba = extendedBaseLba + relNext
            } else {
                break
            }
        }
    }

    private fun looksLikeSuperfloppyBootSector(lba0: ByteArray): Boolean {
        val oem = String(lba0, 3, 8, Charsets.US_ASCII)
        if (oem == "EXFAT   " || oem == "NTFS    ") return true

        val sig = (lba0[510].toInt() and 0xFF) == 0x55 && (lba0[511].toInt() and 0xFF) == 0xAA
        if (!sig) return false
        val jump = lba0[0].toInt() and 0xFF
        val validJump = jump == 0xEB || jump == 0xE9
        if (!validJump) return false

        val bytesPerSec = (lba0[11].toInt() and 0xFF) or ((lba0[12].toInt() and 0xFF) shl 8)
        val secPerClus = lba0[13].toInt() and 0xFF
        val numFats = lba0[16].toInt() and 0xFF
        val validBpb = bytesPerSec in setOf(512, 1024, 2048, 4096) &&
            secPerClus > 0 && (secPerClus and (secPerClus - 1)) == 0 &&
            numFats in 1..2

        if (!validBpb) return false
        val fat32Tag = String(lba0, 82, 5, Charsets.US_ASCII)
        val fat16Tag = String(lba0, 54, 3, Charsets.US_ASCII)
        return fat32Tag == "FAT32" || fat16Tag == "FAT"
    }

    private fun detectSuperfloppyHint(lba0: ByteArray): String {
        val oem = String(lba0, 3, 8, Charsets.US_ASCII)
        return when {
            oem == "EXFAT   " -> "exFAT"
            oem == "NTFS    " -> "NTFS"
            String(lba0, 82, 5, Charsets.US_ASCII) == "FAT32" -> "FAT32"
            else -> "FAT12/FAT16"
        }
    }

    private fun hasExtSuperblockAtOffset1024(session: RawBlockSession, sectorSize: Int): Boolean {
        val startLba = 1024L / sectorSize
        val offsetInSector = (1024 % sectorSize)
        val sectorsToRead = if (offsetInSector + 128 > sectorSize) 2 else 1
        if (startLba + sectorsToRead > session.totalSectors) return false
        val buf = ByteArray(sectorsToRead * sectorSize)
        if (session.readSectors(startLba, sectorsToRead, buf) < offsetInSector + 58) return false
        val magic = (buf[offsetInSector + 56].toInt() and 0xFF) or
            ((buf[offsetInSector + 57].toInt() and 0xFF) shl 8)
        return magic == 0xEF53
    }

    private fun mbrTypeHint(type: Int): String = when (type) {
        0x01 -> "FAT12"
        0x04, 0x06, 0x0E -> "FAT16"
        0x07 -> "exFAT / NTFS"
        0x0B, 0x0C -> "FAT32"
        0x82 -> "Linux Swap"
        0x83 -> "Linux (ext2/3/4)"
        0xAF -> "Apple HFS+"
        0xEF -> "EFI System (FAT)"
        else -> String.format(Locale.US, "MBR Type 0x%02X", type)
    }

    internal fun readMixedEndianGuid(bytes: ByteArray, offset: Int): String {
        val bb = ByteBuffer.wrap(bytes, offset, 16).order(ByteOrder.LITTLE_ENDIAN)
        val d1 = bb.int
        val d2 = bb.short.toInt() and 0xFFFF
        val d3 = bb.short.toInt() and 0xFFFF
        val sb = StringBuilder(36)
        sb.append(String.format(Locale.US, "%08X-%04X-%04X-", d1, d2, d3))
        for (i in 8 until 10) sb.append(String.format(Locale.US, "%02X", bytes[offset + i].toInt() and 0xFF))
        sb.append('-')
        for (i in 10 until 16) sb.append(String.format(Locale.US, "%02X", bytes[offset + i].toInt() and 0xFF))
        return sb.toString()
    }

    private fun decodeUtf16LeName(bytes: ByteArray, offset: Int, maxBytes: Int): String {
        val chars = StringBuilder()
        var i = 0
        while (i + 1 < maxBytes && offset + i + 1 < bytes.size) {
            val lo = bytes[offset + i].toInt() and 0xFF
            val hi = bytes[offset + i + 1].toInt() and 0xFF
            val code = (hi shl 8) or lo
            if (code == 0) break
            chars.append(code.toChar())
            i += 2
        }
        return chars.toString().trim()
    }
}

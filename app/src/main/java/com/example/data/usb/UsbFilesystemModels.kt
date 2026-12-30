package com.example.data.usb

import java.io.IOException
import java.io.InputStream
import kotlin.math.min

enum class PartitionScheme {
    MBR, GPT, SUPERFLOPPY, UNKNOWN
}

enum class UserspaceFsType(val label: String) {
    FAT32("FAT32"),
    EXFAT("exFAT"),
    NTFS("NTFS"),
    EXT4("ext4"),
    UNKNOWN("Unknown")
}

data class UsbPartitionDescriptor(
    val partitionIndex: Int,
    val scheme: PartitionScheme,
    val startLba: Long,
    val sectorCount: Long,
    val typeHint: String = ""
)

data class UserspaceFsEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val isReadOnly: Boolean = false
)

typealias UserspaceEntry = UserspaceFsEntry

data class UserspaceVolumeInfo(
    val fsType: UserspaceFsType,
    val volumeLabel: String,
    val totalBytes: Long,
    val freeBytes: Long,
    val isReadOnly: Boolean,
    val maxSingleFileBytes: Long? = null,
    val warningNote: String? = null,
    val isDirtyVolume: Boolean = false,
    val canForceMountWritable: Boolean = false,
    val ntfsMountMode: NtfsMountMode? = null,
    val ntfsSafetyReport: NtfsSafetyReport? = null
)

interface RawBlockSession : AutoCloseable {
    val sectorSizeBytes: Int
    val totalSectors: Long
    val isReadOnly: Boolean

    /** Returns the number of bytes transferred; callers must reject short I/O. */
    fun readSectors(lba: Long, sectorCount: Int, destination: ByteArray): Int

    /** Returns the number of bytes transferred; callers must reject short I/O. */
    fun writeSectors(lba: Long, sectorCount: Int, source: ByteArray): Int

    fun syncCache(): Boolean
}

/**
 * Bounds-checked view over one partition. Every low-level operation is required to complete
 * exactly one sector; short USB transfers must fail instead of being treated as valid metadata.
 */
class PartitionBlockSlice(
    private val session: RawBlockSession,
    private val partition: UsbPartitionDescriptor
) {
    val sectorSizeBytes: Int = session.sectorSizeBytes
    val totalSectors: Long = partition.sectorCount
    val totalBytes: Long
    val isReadOnly: Boolean get() = session.isReadOnly

    init {
        if (sectorSizeBytes <= 0) throw IOException("Invalid USB sector size: $sectorSizeBytes.")
        if (partition.startLba < 0L || partition.sectorCount <= 0L) {
            throw IOException("Invalid USB partition bounds.")
        }
        val endLba = try {
            Math.addExact(partition.startLba, partition.sectorCount)
        } catch (error: ArithmeticException) {
            throw IOException("USB partition LBA range overflow.", error)
        }
        if (endLba > session.totalSectors) {
            throw IOException("USB partition extends beyond the block device.")
        }
        totalBytes = try {
            Math.multiplyExact(partition.sectorCount, sectorSizeBytes.toLong())
        } catch (error: ArithmeticException) {
            throw IOException("USB partition byte size overflow.", error)
        }
    }

    private fun validateRange(offsetBytes: Long, length: Int) {
        if (offsetBytes < 0L || length < 0 || offsetBytes > totalBytes ||
            length.toLong() > totalBytes - offsetBytes
        ) {
            throw IOException("Block I/O range is outside the selected partition.")
        }
    }

    private fun readSector(lba: Long, destination: ByteArray) {
        val transferred = session.readSectors(lba, 1, destination)
        if (transferred != sectorSizeBytes) {
            throw IOException("Short USB read: expected $sectorSizeBytes bytes, received $transferred.")
        }
    }

    private fun writeSector(lba: Long, source: ByteArray) {
        val transferred = session.writeSectors(lba, 1, source)
        if (transferred != sectorSizeBytes) {
            throw IOException("Short USB write: expected $sectorSizeBytes bytes, received $transferred.")
        }
    }

    fun readBytes(offsetBytes: Long, length: Int): ByteArray {
        validateRange(offsetBytes, length)
        if (length == 0) return ByteArray(0)
        val out = ByteArray(length)
        var copied = 0
        val sectorBuf = ByteArray(sectorSizeBytes)
        while (copied < length) {
            val absPos = offsetBytes + copied
            val relSector = absPos / sectorSizeBytes
            val inSector = (absPos % sectorSizeBytes).toInt()
            readSector(partition.startLba + relSector, sectorBuf)
            val take = min(sectorSizeBytes - inSector, length - copied)
            System.arraycopy(sectorBuf, inSector, out, copied, take)
            copied += take
        }
        return out
    }

    fun writeBytes(offsetBytes: Long, data: ByteArray, length: Int = data.size) {
        validateRange(offsetBytes, length)
        if (length > data.size) throw IOException("Write length exceeds source buffer.")
        if (isReadOnly) throw IOException("Block slice is Read-Only.")
        if (length == 0) return
        var written = 0
        val sectorBuf = ByteArray(sectorSizeBytes)
        while (written < length) {
            val absPos = offsetBytes + written
            val relSector = absPos / sectorSizeBytes
            val inSector = (absPos % sectorSizeBytes).toInt()
            val take = min(sectorSizeBytes - inSector, length - written)
            if (inSector != 0 || take < sectorSizeBytes) {
                readSector(partition.startLba + relSector, sectorBuf)
            }
            System.arraycopy(data, written, sectorBuf, inSector, take)
            writeSector(partition.startLba + relSector, sectorBuf)
            written += take
        }
    }

    fun sync(): Boolean = session.syncCache()
}

interface UserspaceFileSystem {
    val volumeInfo: UserspaceVolumeInfo
    fun listDirectory(path: String): List<UserspaceFsEntry>
    fun stat(path: String): UserspaceFsEntry?
    fun openInputStream(path: String): InputStream
    fun createDirectory(parentPath: String, name: String): UserspaceFsEntry
    fun writeFile(
        parentPath: String,
        name: String,
        inputStream: InputStream,
        expectedSizeBytes: Long = -1L,
        onBytesWritten: (Long) -> Unit = {}
    ): UserspaceFsEntry
    fun rename(path: String, newName: String): Boolean
    fun move(sourcePath: String, destParentPath: String, destName: String): Boolean
    fun delete(path: String): Boolean
    fun sync(): Boolean
    fun setUserReadOnlyLock(locked: Boolean): Boolean = false
}

data class StorageCompatibilityReport(
    val driveLabel: String,
    val detectedFs: UserspaceFsType,
    val isReadOnly: Boolean,
    val bladeRunnerAccessLabel: String,
    val summaryMessage: String
)

object StorageCompatibilityEngine {
    fun evaluate(
        driveLabel: String,
        detectedFs: UserspaceFsType,
        partitionScheme: PartitionScheme,
        hasOsKernelMount: Boolean,
        hasSafAccess: Boolean,
        hasOsKernelWriteAccess: Boolean = false,
        hasSafWriteAccess: Boolean = false,
        hasWritableUserspaceBlockSession: Boolean = false
    ): StorageCompatibilityReport {
        val providerWritable = hasOsKernelWriteAccess || hasSafWriteAccess
        val (readOnly, label, message) = when (detectedFs) {
            UserspaceFsType.EXFAT -> when {
                hasWritableUserspaceBlockSession -> Triple(
                    false,
                    "Userspace exFAT Read/Write",
                    "A writable block session is active for exFAT ($partitionScheme); files > 4 GiB are supported."
                )
                providerWritable -> Triple(
                    false,
                    "OS/SAF Provider Read/Write",
                    "The active OS/SAF provider reports write access for exFAT ($partitionScheme)."
                )
                else -> Triple(
                    true,
                    if (hasOsKernelMount || hasSafAccess) "OS/SAF Access; write not verified" else "Read-Only (no block session)",
                    "Direct userspace exFAT access is not active. Write support must be confirmed by the selected provider."
                )
            }
            UserspaceFsType.FAT32 -> when {
                hasWritableUserspaceBlockSession || providerWritable -> Triple(
                    false,
                    "Provider / Userspace Read/Write (4 GiB limit)",
                    "A writable storage route is confirmed for FAT32 ($partitionScheme); max single file is 4 GiB - 1 byte."
                )
                else -> Triple(
                    true,
                    "Read-Only (no writable route verified)",
                    "FAT32 ($partitionScheme) is accessible only through a provider whose write capability has not been confirmed."
                )
            }
            UserspaceFsType.NTFS -> when {
                hasWritableUserspaceBlockSession -> Triple(
                    false,
                    "Userspace NTFS Read/Write (clean only)",
                    "An active writable block session is available; dirty, hibernated, or unclean NTFS volumes remain Read-Only."
                )
                providerWritable -> Triple(
                    false,
                    "OS/SAF Provider Read/Write",
                    "The active OS/SAF provider reports write access for NTFS ($partitionScheme)."
                )
                else -> Triple(
                    true,
                    if (hasOsKernelMount || hasSafAccess) "OS/SAF Access; write not verified" else "Read-Only (no block session)",
                    "Direct userspace NTFS access is not active. Unsafe or unclean volumes must remain Read-Only."
                )
            }
            UserspaceFsType.EXT4 -> Triple(
                !providerWritable,
                if (providerWritable) "OS/SAF Provider Read/Write" else "Read-Only (write not verified)",
                "ext4 ($partitionScheme): access and write support depend on the active Android provider."
            )
            UserspaceFsType.UNKNOWN -> Triple(
                true,
                "Read-Only",
                "Unrecognized filesystem on $driveLabel."
            )
        }
        return StorageCompatibilityReport(driveLabel, detectedFs, readOnly, label, message)
    }
}

// =========================================================================
// Little-Endian binary & UTF-16LE & virtual path helpers shared by USB FS
// =========================================================================

fun readU16Le(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8)

fun readU32Le(bytes: ByteArray, offset: Int): Long =
    ((bytes[offset].toLong() and 0xFFL)) or
        ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
        ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
        ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

fun readU64Le(bytes: ByteArray, offset: Int): Long =
    readU32Le(bytes, offset) or (readU32Le(bytes, offset + 4) shl 32)

fun writeU16Le(bytes: ByteArray, offset: Int, value: Int) {
    bytes[offset] = (value and 0xFF).toByte()
    bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
}

fun writeU32Le(bytes: ByteArray, offset: Int, value: Long) {
    bytes[offset] = (value and 0xFFL).toByte()
    bytes[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
    bytes[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
    bytes[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
}

fun writeU64Le(bytes: ByteArray, offset: Int, value: Long) {
    writeU32Le(bytes, offset, value and 0xFFFFFFFFL)
    writeU32Le(bytes, offset + 4, (value ushr 32) and 0xFFFFFFFFL)
}

fun decodeUtf16Le(bytes: ByteArray, offset: Int, charCount: Int): String {
    val count = charCount.coerceAtLeast(0)
    val chars = CharArray(count)
    for (i in 0 until count) {
        val pos = offset + i * 2
        if (pos + 1 >= bytes.size) return String(chars, 0, i)
        chars[i] = readU16Le(bytes, pos).toChar()
    }
    return String(chars)
}

fun normalizePath(path: String): String {
    val trimmed = path.trim().replace('\\', '/')
    if (trimmed.isEmpty() || trimmed == "/") return "/"
    return "/" + trimmed.split('/').filter { it.isNotEmpty() }.joinToString("/")
}

fun parentPathOf(path: String): String {
    val norm = normalizePath(path)
    if (norm == "/") return "/"
    val idx = norm.lastIndexOf('/')
    return if (idx <= 0) "/" else norm.substring(0, idx)
}

fun joinPath(parent: String, childName: String): String {
    val normParent = normalizePath(parent).trimEnd('/')
    val cleanChild = childName.trim().trim('/')
    if (cleanChild.isEmpty()) return if (normParent.isEmpty()) "/" else normParent
    return if (normParent.isEmpty()) "/$cleanChild" else "$normParent/$cleanChild"
}

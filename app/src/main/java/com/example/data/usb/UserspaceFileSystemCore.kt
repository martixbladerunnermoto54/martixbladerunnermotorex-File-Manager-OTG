package com.example.data.usb

import java.io.IOException
import java.io.InputStream

enum class UserspaceFsType(
    val label: String,
    val supportsWrite: Boolean
) {
    FAT12("FAT12", true),
    FAT16("FAT16", true),
    FAT32("FAT32", true),
    EXFAT("exFAT", true),
    NTFS("NTFS", true),
    EXT2("ext2", false),
    EXT3("ext3", false),
    EXT4("ext4", false),
    UNKNOWN("RAW / Unrecognized", false)
}

data class UserspaceFsEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val isReadOnly: Boolean
)

data class UserspaceVolumeInfo(
    val fsType: UserspaceFsType,
    val volumeLabel: String,
    val totalBytes: Long,
    val freeBytes: Long,
    val isReadOnly: Boolean,
    val maxSingleFileBytes: Long?,
    val warningNote: String? = null,
    val isDirtyVolume: Boolean = false,
    val canForceMountWritable: Boolean = false,
    val ntfsMountMode: NtfsMountMode? = null,
    val ntfsSafetyReport: NtfsSafetyReport? = null
) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0L)
}

interface UserspaceFileSystem : AutoCloseable {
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
    fun move(sourcePath: String, destParentPath: String, newName: String): Boolean = false
    fun delete(path: String): Boolean
    fun sync(): Boolean = true
    override fun close() {}
}

/**
 * Partition-scoped byte/sector helper over a [RawBlockSession].
 */
internal class PartitionBlockSlice(
    private val session: RawBlockSession,
    val startLba: Long,
    val sectorCount: Long
) {
    val sectorSize: Int get() = session.sectorSizeBytes
    val totalBytes: Long get() = sectorCount * sectorSize.toLong()
    val isReadOnly: Boolean get() = session.isReadOnly

    fun readBytes(byteOffset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        if (byteOffset < 0L || byteOffset + length > totalBytes) {
            throw IOException("Partition read out of bounds (offset=$byteOffset, len=$length, total=$totalBytes).")
        }
        val firstSector = byteOffset / sectorSize
        val offsetInFirst = (byteOffset % sectorSize).toInt()
        val endByte = byteOffset + length
        val lastSector = (endByte - 1L) / sectorSize
        val count = (lastSector - firstSector + 1L).toInt()
        val raw = ByteArray(count * sectorSize)
        session.readSectors(startLba + firstSector, count, raw)
        return raw.copyOfRange(offsetInFirst, offsetInFirst + length)
    }

    fun writeBytes(byteOffset: Long, data: ByteArray) {
        if (data.isEmpty()) return
        if (isReadOnly) throw IOException("Underlying USB block device is read-only.")
        if (byteOffset < 0L || byteOffset + data.size > totalBytes) {
            throw IOException("Partition write out of bounds (offset=$byteOffset, len=${data.size}).")
        }
        val firstSector = byteOffset / sectorSize
        val offsetInFirst = (byteOffset % sectorSize).toInt()
        val endByte = byteOffset + data.size
        val lastSector = (endByte - 1L) / sectorSize
        val count = (lastSector - firstSector + 1L).toInt()

        val sectorBuf = ByteArray(count * sectorSize)
        val alignedStart = offsetInFirst == 0
        val alignedEnd = (endByte % sectorSize) == 0L
        if (!alignedStart || !alignedEnd) {
            session.readSectors(startLba + firstSector, count, sectorBuf)
        }
        System.arraycopy(data, 0, sectorBuf, offsetInFirst, data.size)
        session.writeSectors(startLba + firstSector, count, sectorBuf)
    }

    fun sync(): Boolean = session.syncCache()
}

/**
 * Bounded-memory cluster/block chain InputStream shared by FAT, exFAT, and ext2/3/4 drivers.
 */
internal class ClusterChainInputStream(
    private val slice: PartitionBlockSlice,
    private val chain: List<Long>,
    private val clusterToOffset: (Long) -> Long,
    private val clusterSizeBytes: Int,
    private val totalSizeBytes: Long
) : InputStream() {
    private var position = 0L
    private var cachedIdx = -1
    private var cachedChunk: ByteArray = ByteArray(0)

    override fun read(): Int {
        val one = ByteArray(1)
        val r = read(one, 0, 1)
        return if (r <= 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (position >= totalSizeBytes) return -1
        val remaining = totalSizeBytes - position
        val toRead = minOf(len.toLong(), remaining).toInt()
        if (toRead <= 0) return 0

        val clusIdx = (position / clusterSizeBytes).toInt()
        if (clusIdx >= chain.size) return -1
        if (clusIdx != cachedIdx) {
            cachedChunk = slice.readBytes(clusterToOffset(chain[clusIdx]), clusterSizeBytes)
            cachedIdx = clusIdx
        }
        val offsetInCluster = (position % clusterSizeBytes).toInt()
        val availInCluster = (cachedChunk.size - offsetInCluster).coerceAtLeast(0)
        val copy = minOf(toRead, availInCluster)
        if (copy <= 0) return -1
        System.arraycopy(cachedChunk, offsetInCluster, b, off, copy)
        position += copy
        return copy
    }
}

internal fun normalizePath(raw: String): String {
    val clean = raw.replace('\\', '/').trim()
    if (clean.isEmpty() || clean == "/") return "/"
    val segments = clean.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
    return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
}

internal fun parentPathOf(normPath: String): String {
    val norm = normalizePath(normPath)
    if (norm == "/") return "/"
    val idx = norm.lastIndexOf('/')
    return if (idx <= 0) "/" else norm.substring(0, idx)
}

internal fun joinPath(parent: String, child: String): String {
    val p = normalizePath(parent)
    val c = child.trim('/')
    return if (p == "/") "/$c" else "$p/$c"
}

internal fun readU16Le(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

internal fun readU32Le(bytes: ByteArray, offset: Int): Long =
    (bytes[offset].toLong() and 0xFFL) or
        ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
        ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
        ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

internal fun readU64Le(bytes: ByteArray, offset: Int): Long =
    readU32Le(bytes, offset) or (readU32Le(bytes, offset + 4) shl 32)

internal fun writeU16Le(bytes: ByteArray, offset: Int, value: Int) {
    bytes[offset] = (value and 0xFF).toByte()
    bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
}

internal fun writeU32Le(bytes: ByteArray, offset: Int, value: Long) {
    bytes[offset] = (value and 0xFFL).toByte()
    bytes[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
    bytes[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
    bytes[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
}

internal fun writeU64Le(bytes: ByteArray, offset: Int, value: Long) {
    writeU32Le(bytes, offset, value and 0xFFFFFFFFL)
    writeU32Le(bytes, offset + 4, (value ushr 32) and 0xFFFFFFFFL)
}

internal fun decodeUtf16Le(bytes: ByteArray, offset: Int, charCount: Int): String {
    val sb = StringBuilder(charCount)
    for (i in 0 until charCount) {
        val pos = offset + i * 2
        if (pos + 1 >= bytes.size) break
        val code = readU16Le(bytes, pos)
        if (code == 0) break
        sb.append(code.toChar())
    }
    return sb.toString()
}

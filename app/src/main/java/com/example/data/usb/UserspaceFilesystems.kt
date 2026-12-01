package com.example.data.usb

import com.example.data.storage.StorageCapabilities
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

enum class UserspaceFsType(
    val label: String,
    val supportsWrite: Boolean
) {
    FAT12("FAT12", true),
    FAT16("FAT16", true),
    FAT32("FAT32", true),
    EXFAT("exFAT", false),
    NTFS("NTFS", false),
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
    val warningNote: String? = null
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
 * Probes a partition's boot sector / superblock and constructs the matching pure-Kotlin
 * [UserspaceFileSystem] driver (FAT12/16/32 R/W, exFAT R/O, NTFS R/O, ext2/3/4 R/O).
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
                oem == "NTFS    " -> NtfsReadOnlyFileSystem.mount(slice)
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

// ============================================================================
// 1. PURE-KOTLIN FAT12 / FAT16 / FAT32 READ/WRITE FILESYSTEM DRIVER
// ============================================================================

class FatUserspaceFileSystem private constructor(
    private val slice: PartitionBlockSlice,
    private val fsType: UserspaceFsType,
    private val bytesPerSector: Int,
    private val sectorsPerCluster: Int,
    private val reservedSectors: Int,
    private val numFats: Int,
    private val rootEntryCount: Int,
    private val totalSectors: Long,
    private val sectorsPerFat: Long,
    private val rootCluster: Long,
    private val firstDataSector: Long,
    private val clusterCount: Long,
    private val label: String
) : UserspaceFileSystem {

    private val clusterSizeBytes: Int = bytesPerSector * sectorsPerCluster
    private val rootDirStartByte: Long = (reservedSectors + numFats * sectorsPerFat) * bytesPerSector
    private val rootDirByteLength: Int = rootEntryCount * 32
    private val fatStartByte: Long = reservedSectors.toLong() * bytesPerSector
    private val eocMarker: Long = when (fsType) {
        UserspaceFsType.FAT12 -> 0xFF8L
        UserspaceFsType.FAT16 -> 0xFFF8L
        else -> 0x0FFFFFF8L
    }
    private val eocWriteValue: Long = when (fsType) {
        UserspaceFsType.FAT12 -> 0xFFFL
        UserspaceFsType.FAT16 -> 0xFFFFL
        else -> 0x0FFFFFFFL
    }

    private data class FatDirEntry(
        val name: String,
        val shortName: String,
        val isDirectory: Boolean,
        val isReadOnly: Boolean,
        val firstCluster: Long,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val entryIndices: List<Int>
    )

    override val volumeInfo: UserspaceVolumeInfo
        get() {
            val totalDataBytes = clusterCount * clusterSizeBytes.toLong()
            val freeClusters = countFreeClusters()
            val freeBytes = freeClusters * clusterSizeBytes.toLong()
            return UserspaceVolumeInfo(
                fsType = fsType,
                volumeLabel = label,
                totalBytes = totalDataBytes,
                freeBytes = freeBytes.coerceIn(0L, totalDataBytes),
                isReadOnly = slice.isReadOnly,
                maxSingleFileBytes = StorageCapabilities.FAT32_MAX_FILE_BYTES,
                warningNote = if (fsType == UserspaceFsType.FAT32) {
                    "FAT32 limits single files to 4 GiB - 1 byte (4,294,967,295 B). Use Split/Join for larger videos or ISOs."
                } else null
            )
        }

    override fun listDirectory(path: String): List<UserspaceFsEntry> {
        val norm = normalizePath(path)
        val dirCluster = resolveDirectoryCluster(norm)
            ?: throw IOException("FAT directory not found: $norm")
        val raw = readDirectoryRawBytes(dirCluster)
        return parseDirEntries(raw).map { e ->
            UserspaceFsEntry(
                path = joinPath(norm, e.name),
                name = e.name,
                isDirectory = e.isDirectory,
                sizeBytes = if (e.isDirectory) 0L else e.sizeBytes,
                lastModifiedMs = e.lastModifiedMs,
                isReadOnly = slice.isReadOnly || e.isReadOnly
            )
        }
    }

    override fun stat(path: String): UserspaceFsEntry? {
        val norm = normalizePath(path)
        if (norm == "/") {
            return UserspaceFsEntry("/", label, true, 0L, 0L, slice.isReadOnly)
        }
        val parent = parentPathOf(norm)
        val targetName = norm.substringAfterLast('/')
        return runCatching {
            listDirectory(parent).firstOrNull { it.name.equals(targetName, ignoreCase = true) }
        }.getOrNull()
    }

    override fun openInputStream(path: String): InputStream {
        val norm = normalizePath(path)
        val parent = parentPathOf(norm)
        val targetName = norm.substringAfterLast('/')
        val dirCluster = resolveDirectoryCluster(parent)
            ?: throw IOException("FAT parent directory not found: $parent")
        val entry = parseDirEntries(readDirectoryRawBytes(dirCluster))
            .firstOrNull { !it.isDirectory && it.name.equals(targetName, ignoreCase = true) }
            ?: throw IOException("FAT file not found: $norm")

        if (entry.sizeBytes <= 0L || entry.firstCluster < 2L) {
            return ByteArrayInputStream(ByteArray(0))
        }
        val chain = readClusterChain(entry.firstCluster)
        return ClusterChainInputStream(slice, chain, ::clusterToByteOffset, clusterSizeBytes, entry.sizeBytes)
    }

    override fun createDirectory(parentPath: String, name: String): UserspaceFsEntry {
        ensureWritable()
        val cleanName = sanitizeFatName(name)
        val normParent = normalizePath(parentPath)
        val parentCluster = resolveDirectoryCluster(normParent)
            ?: throw IOException("Parent folder not found: $normParent")
        val existing = parseDirEntries(readDirectoryRawBytes(parentCluster))
        if (existing.any { it.name.equals(cleanName, ignoreCase = true) }) {
            throw IOException("Entry \"$cleanName\" already exists.")
        }

        val newCluster = allocateCluster(zeroFill = true)
            ?: throw IOException("FAT volume is full — no free clusters available.")
        val nowMs = System.currentTimeMillis()
        // Write "." and ".." entries inside new directory cluster
        val initDir = ByteArray(clusterSizeBytes)
        writeShortEntryBytes(initDir, 0, ".          ", 0x10, newCluster, 0L, nowMs)
        val parentRefCluster = if (parentCluster < 2L) 0L else parentCluster
        writeShortEntryBytes(initDir, 32, "..         ", 0x10, parentRefCluster, 0L, nowMs)
        slice.writeBytes(clusterToByteOffset(newCluster), initDir)

        addDirectoryEntry(parentCluster, cleanName, isDirectory = true, firstCluster = newCluster, sizeBytes = 0L, nowMs = nowMs)
        return UserspaceFsEntry(
            path = joinPath(normParent, cleanName),
            name = cleanName,
            isDirectory = true,
            sizeBytes = 0L,
            lastModifiedMs = nowMs,
            isReadOnly = false
        )
    }

    override fun writeFile(
        parentPath: String,
        name: String,
        inputStream: InputStream,
        expectedSizeBytes: Long,
        onBytesWritten: (Long) -> Unit
    ): UserspaceFsEntry {
        ensureWritable()
        if (expectedSizeBytes > StorageCapabilities.FAT32_MAX_FILE_BYTES) {
            throw IOException(
                "File exceeds FAT32 maximum single-file size (4 GiB - 1 byte). Use Split/Join to copy onto FAT32."
            )
        }
        val cleanName = sanitizeFatName(name)
        val normParent = normalizePath(parentPath)
        val parentCluster = resolveDirectoryCluster(normParent)
            ?: throw IOException("Parent folder not found: $normParent")

        // Replace existing file if present
        val existing = parseDirEntries(readDirectoryRawBytes(parentCluster))
            .firstOrNull { it.name.equals(cleanName, ignoreCase = true) }
        if (existing != null) {
            if (existing.isDirectory) throw IOException("Cannot overwrite folder \"$cleanName\" with a file.")
            delete(joinPath(normParent, cleanName))
        }

        val allocatedClusters = mutableListOf<Long>()
        var totalWritten = 0L
        val clusterBuf = ByteArray(clusterSizeBytes)

        try {
            while (true) {
                var filled = 0
                while (filled < clusterSizeBytes) {
                    val read = inputStream.read(clusterBuf, filled, clusterSizeBytes - filled)
                    if (read <= 0) break
                    filled += read
                }
                if (filled == 0) break
                totalWritten += filled
                if (totalWritten > StorageCapabilities.FAT32_MAX_FILE_BYTES) {
                    throw IOException("File exceeded FAT32 4 GiB - 1 byte limit during write.")
                }

                val cluster = allocateCluster(zeroFill = false)
                    ?: throw IOException("FAT volume ran out of free space during write.")
                if (allocatedClusters.isNotEmpty()) {
                    writeFatEntry(allocatedClusters.last(), cluster)
                }
                allocatedClusters.add(cluster)

                if (filled < clusterSizeBytes) {
                    clusterBuf.fill(0, filled, clusterSizeBytes)
                }
                slice.writeBytes(clusterToByteOffset(cluster), clusterBuf)
                onBytesWritten(totalWritten)
                if (filled < clusterSizeBytes) break
            }

            val firstCluster = allocatedClusters.firstOrNull() ?: 0L
            val nowMs = System.currentTimeMillis()
            addDirectoryEntry(parentCluster, cleanName, isDirectory = false, firstCluster = firstCluster, sizeBytes = totalWritten, nowMs = nowMs)
            return UserspaceFsEntry(
                path = joinPath(normParent, cleanName),
                name = cleanName,
                isDirectory = false,
                sizeBytes = totalWritten,
                lastModifiedMs = nowMs,
                isReadOnly = false
            )
        } catch (t: Throwable) {
            // Free partially allocated clusters on failure
            allocatedClusters.forEach { runCatching { writeFatEntry(it, 0L) } }
            throw t
        }
    }

    override fun rename(path: String, newName: String): Boolean {
        ensureWritable()
        val norm = normalizePath(path)
        if (norm == "/") return false
        val cleanNew = sanitizeFatName(newName)
        val parent = parentPathOf(norm)
        val oldName = norm.substringAfterLast('/')
        val parentCluster = resolveDirectoryCluster(parent) ?: return false
        val raw = readDirectoryRawBytes(parentCluster)
        val entries = parseDirEntries(raw)
        val target = entries.firstOrNull { it.name.equals(oldName, ignoreCase = true) } ?: return false
        if (entries.any { it.name.equals(cleanNew, ignoreCase = true) && it !== target }) {
            throw IOException("An item named \"$cleanNew\" already exists.")
        }
        markEntriesDeleted(parentCluster, raw, target.entryIndices)
        addDirectoryEntry(
            parentCluster = parentCluster,
            name = cleanNew,
            isDirectory = target.isDirectory,
            firstCluster = target.firstCluster,
            sizeBytes = target.sizeBytes,
            nowMs = System.currentTimeMillis()
        )
        return true
    }

    override fun delete(path: String): Boolean {
        ensureWritable()
        val norm = normalizePath(path)
        if (norm == "/") return false
        val parent = parentPathOf(norm)
        val targetName = norm.substringAfterLast('/')
        val parentCluster = resolveDirectoryCluster(parent) ?: return false
        val raw = readDirectoryRawBytes(parentCluster)
        val target = parseDirEntries(raw).firstOrNull { it.name.equals(targetName, ignoreCase = true) }
            ?: return false

        if (target.isDirectory) {
            // Recursively delete children first
            val children = listDirectory(norm)
            for (child in children) {
                delete(child.path)
            }
        }
        markEntriesDeleted(parentCluster, raw, target.entryIndices)
        if (target.firstCluster >= 2L) {
            freeClusterChain(target.firstCluster)
        }
        return true
    }

    override fun sync(): Boolean = slice.sync()

    private fun ensureWritable() {
        if (slice.isReadOnly) throw IOException("USB drive is write-protected (read-only).")
    }

    private fun resolveDirectoryCluster(normPath: String): Long? {
        if (normPath == "/") return if (fsType == UserspaceFsType.FAT32) rootCluster else 0L
        val segments = normPath.trim('/').split('/').filter { it.isNotEmpty() }
        var currentCluster = if (fsType == UserspaceFsType.FAT32) rootCluster else 0L
        for (seg in segments) {
            val entries = parseDirEntries(readDirectoryRawBytes(currentCluster))
            val match = entries.firstOrNull { it.isDirectory && it.name.equals(seg, ignoreCase = true) }
                ?: return null
            currentCluster = match.firstCluster
        }
        return currentCluster
    }

    private fun readDirectoryRawBytes(dirCluster: Long): ByteArray {
        if (dirCluster == 0L && fsType != UserspaceFsType.FAT32) {
            return slice.readBytes(rootDirStartByte, rootDirByteLength)
        }
        val chain = readClusterChain(dirCluster)
        val out = ByteArray(chain.size * clusterSizeBytes)
        chain.forEachIndexed { idx, clus ->
            val chunk = slice.readBytes(clusterToByteOffset(clus), clusterSizeBytes)
            System.arraycopy(chunk, 0, out, idx * clusterSizeBytes, clusterSizeBytes)
        }
        return out
    }

    private fun writeDirectoryRawBytes(dirCluster: Long, bytes: ByteArray) {
        if (dirCluster == 0L && fsType != UserspaceFsType.FAT32) {
            slice.writeBytes(rootDirStartByte, bytes.copyOf(rootDirByteLength))
            return
        }
        val chain = readClusterChain(dirCluster).toMutableList()
        val neededClusters = (bytes.size + clusterSizeBytes - 1) / clusterSizeBytes
        while (chain.size < neededClusters) {
            val next = allocateCluster(zeroFill = true)
                ?: throw IOException("FAT volume full while expanding directory.")
            writeFatEntry(chain.last(), next)
            chain.add(next)
        }
        for (i in chain.indices) {
            val start = i * clusterSizeBytes
            if (start >= bytes.size) break
            val end = (start + clusterSizeBytes).coerceAtMost(bytes.size)
            val chunk = ByteArray(clusterSizeBytes)
            System.arraycopy(bytes, start, chunk, 0, end - start)
            slice.writeBytes(clusterToByteOffset(chain[i]), chunk)
        }
    }

    private fun parseDirEntries(raw: ByteArray): List<FatDirEntry> {
        val result = mutableListOf<FatDirEntry>()
        val lfnParts = mutableListOf<Pair<Int, String>>()
        val lfnIndices = mutableListOf<Int>()
        var lfnChecksum = -1

        val totalSlots = raw.size / 32
        for (slot in 0 until totalSlots) {
            val off = slot * 32
            val firstByte = raw[off].toInt() and 0xFF
            if (firstByte == 0x00) break // End of directory
            if (firstByte == 0xE5) {
                lfnParts.clear()
                lfnIndices.clear()
                lfnChecksum = -1
                continue
            }
            val attr = raw[off + 11].toInt() and 0xFF
            if (attr == 0x0F) {
                // VFAT Long File Name entry
                val seq = firstByte and 0x1F
                val checksum = raw[off + 13].toInt() and 0xFF
                if ((firstByte and 0x40) != 0) {
                    lfnParts.clear()
                    lfnIndices.clear()
                    lfnChecksum = checksum
                }
                if (checksum == lfnChecksum) {
                    lfnParts.add(seq to extractLfnChunk(raw, off))
                    lfnIndices.add(slot)
                }
                continue
            }
            if ((attr and 0x08) != 0) {
                // Volume label entry
                lfnParts.clear()
                lfnIndices.clear()
                lfnChecksum = -1
                continue
            }

            val sfnRaw = raw.copyOfRange(off, off + 11)
            val computedChecksum = computeSfnChecksum(sfnRaw)
            val shortName = formatShortName(sfnRaw)
            val longName = if (lfnParts.isNotEmpty() && lfnChecksum == computedChecksum) {
                lfnParts.sortedBy { it.first }.joinToString("") { it.second }.trimEnd('\u0000', ' ')
            } else {
                ""
            }
            val finalName = longName.ifBlank { shortName }
            val indices = lfnIndices.toList() + slot
            lfnParts.clear()
            lfnIndices.clear()
            lfnChecksum = -1

            if (finalName == "." || finalName == "..") continue

            val highCluster = if (fsType == UserspaceFsType.FAT32) readU16Le(raw, off + 20).toLong() else 0L
            val lowCluster = readU16Le(raw, off + 26).toLong()
            val firstCluster = (highCluster shl 16) or lowCluster
            val fileSize = readU32Le(raw, off + 28)
            val modTime = readU16Le(raw, off + 22)
            val modDate = readU16Le(raw, off + 24)
            val modifiedMs = decodeDosDateTime(modDate, modTime)

            result.add(
                FatDirEntry(
                    name = finalName,
                    shortName = shortName,
                    isDirectory = (attr and 0x10) != 0,
                    isReadOnly = (attr and 0x01) != 0,
                    firstCluster = firstCluster,
                    sizeBytes = fileSize,
                    lastModifiedMs = modifiedMs,
                    entryIndices = indices
                )
            )
        }
        return result
    }

    private fun markEntriesDeleted(parentCluster: Long, raw: ByteArray, indices: List<Int>) {
        val updated = raw.copyOf()
        for (slot in indices) {
            val off = slot * 32
            if (off in updated.indices) {
                updated[off] = 0xE5.toByte()
            }
        }
        writeDirectoryRawBytes(parentCluster, updated)
    }

    private fun addDirectoryEntry(
        parentCluster: Long,
        name: String,
        isDirectory: Boolean,
        firstCluster: Long,
        sizeBytes: Long,
        nowMs: Long
    ) {
        val raw = readDirectoryRawBytes(parentCluster)
        val existingShorts = parseDirEntries(raw).map { it.shortName.uppercase(Locale.ROOT) }.toSet()
        val sfn11 = generateUniqueSfn11(name, existingShorts)
        val needsLfn = formatShortName(sfn11.toByteArray(Charsets.US_ASCII)) != name
        val lfnSlotCount = if (needsLfn) ((name.length + 12) / 13) else 0
        val neededSlots = lfnSlotCount + 1

        val totalSlots = raw.size / 32
        var freeRunStart = -1
        var runLen = 0
        for (slot in 0 until totalSlots) {
            val first = raw[slot * 32].toInt() and 0xFF
            if (first == 0x00 || first == 0xE5) {
                if (freeRunStart < 0) freeRunStart = slot
                runLen++
                if (runLen >= neededSlots) break
            } else {
                freeRunStart = -1
                runLen = 0
            }
        }

        val targetRaw = if (freeRunStart >= 0 && runLen >= neededSlots) {
            raw.copyOf()
        } else {
            if (parentCluster == 0L && fsType != UserspaceFsType.FAT32) {
                throw IOException("FAT12/FAT16 root directory is full (fixed entry table).")
            }
            freeRunStart = totalSlots
            raw.copyOf(raw.size + clusterSizeBytes)
        }

        val sfnBytes = sfn11.toByteArray(Charsets.US_ASCII)
        val checksum = computeSfnChecksum(sfnBytes)

        if (needsLfn) {
            for (i in 0 until lfnSlotCount) {
                val seq = lfnSlotCount - i
                val isLast = i == 0
                val startChar = (seq - 1) * 13
                val slotOffset = (freeRunStart + i) * 32
                writeLfnEntryBytes(targetRaw, slotOffset, seq, isLast, checksum, name, startChar)
            }
        }
        val sfnOffset = (freeRunStart + lfnSlotCount) * 32
        val attr = if (isDirectory) 0x10 else 0x20
        writeShortEntryBytes(targetRaw, sfnOffset, sfn11, attr, firstCluster, sizeBytes, nowMs)
        writeDirectoryRawBytes(parentCluster, targetRaw)
    }

    private fun clusterToByteOffset(cluster: Long): Long {
        val sector = firstDataSector + (cluster - 2L) * sectorsPerCluster
        return sector * bytesPerSector
    }

    private fun readClusterChain(startCluster: Long): List<Long> {
        if (startCluster < 2L) return emptyList()
        val chain = mutableListOf<Long>()
        val visited = HashSet<Long>()
        var current = startCluster
        while (current >= 2L && current < clusterCount + 2L && visited.add(current)) {
            chain.add(current)
            val next = readFatEntry(current)
            if (next >= eocMarker || next < 2L) break
            current = next
            if (chain.size > 2_000_000) break
        }
        return chain
    }

    private fun readFatEntry(cluster: Long): Long {
        return when (fsType) {
            UserspaceFsType.FAT12 -> {
                val offset = fatStartByte + cluster + (cluster / 2L)
                val b = slice.readBytes(offset, 2)
                val raw = readU16Le(b, 0)
                if ((cluster and 1L) != 0L) (raw ushr 4).toLong() else (raw and 0x0FFF).toLong()
            }
            UserspaceFsType.FAT16 -> {
                val b = slice.readBytes(fatStartByte + cluster * 2L, 2)
                readU16Le(b, 0).toLong()
            }
            else -> {
                val b = slice.readBytes(fatStartByte + cluster * 4L, 4)
                readU32Le(b, 0) and 0x0FFFFFFFL
            }
        }
    }

    private fun writeFatEntry(cluster: Long, value: Long) {
        val fatByteLen = sectorsPerFat * bytesPerSector
        for (fatIdx in 0 until numFats) {
            val base = fatStartByte + fatIdx * fatByteLen
            when (fsType) {
                UserspaceFsType.FAT12 -> {
                    val offset = base + cluster + (cluster / 2L)
                    val cur = readU16Le(slice.readBytes(offset, 2), 0)
                    val updated = if ((cluster and 1L) != 0L) {
                        (cur and 0x000F) or ((value.toInt() and 0x0FFF) shl 4)
                    } else {
                        (cur and 0xF000) or (value.toInt() and 0x0FFF)
                    }
                    slice.writeBytes(offset, byteArrayOf((updated and 0xFF).toByte(), ((updated ushr 8) and 0xFF).toByte()))
                }
                UserspaceFsType.FAT16 -> {
                    val v = value.toInt() and 0xFFFF
                    slice.writeBytes(base + cluster * 2L, byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte()))
                }
                else -> {
                    val offset = base + cluster * 4L
                    val existingTop = readU32Le(slice.readBytes(offset, 4), 0) and 0xF0000000L
                    val v = existingTop or (value and 0x0FFFFFFFL)
                    val out = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v.toInt()).array()
                    slice.writeBytes(offset, out)
                }
            }
        }
    }

    private fun allocateCluster(zeroFill: Boolean): Long? {
        val maxCluster = clusterCount + 2L
        // Scan FAT in 4 KiB chunks for fast allocation
        val chunkBytes = 4096
        val fatLen = (sectorsPerFat * bytesPerSector).coerceAtMost(64L * 1024L * 1024L)
        if (fsType == UserspaceFsType.FAT32) {
            var bytePos = 0L
            while (bytePos < fatLen) {
                val len = minOf(chunkBytes.toLong(), fatLen - bytePos).toInt()
                val buf = slice.readBytes(fatStartByte + bytePos, len)
                var i = 0
                while (i + 4 <= len) {
                    val clus = (bytePos + i) / 4L
                    if (clus >= 2L && clus < maxCluster) {
                        val entry = readU32Le(buf, i) and 0x0FFFFFFFL
                        if (entry == 0L) {
                            writeFatEntry(clus, eocWriteValue)
                            if (zeroFill) slice.writeBytes(clusterToByteOffset(clus), ByteArray(clusterSizeBytes))
                            return clus
                        }
                    }
                    i += 4
                }
                bytePos += len
            }
            return null
        }
        for (clus in 2L until maxCluster) {
            if (readFatEntry(clus) == 0L) {
                writeFatEntry(clus, eocWriteValue)
                if (zeroFill) slice.writeBytes(clusterToByteOffset(clus), ByteArray(clusterSizeBytes))
                return clus
            }
        }
        return null
    }

    private fun freeClusterChain(startCluster: Long) {
        val chain = readClusterChain(startCluster)
        for (clus in chain) {
            writeFatEntry(clus, 0L)
        }
    }

    private fun countFreeClusters(): Long {
        val maxCluster = clusterCount + 2L
        // Fast scan bounded to 16 MiB of FAT table (~4M FAT32 clusters = 16-128 GiB)
        if (fsType == UserspaceFsType.FAT32) {
            val fatLen = minOf(sectorsPerFat * bytesPerSector, maxCluster * 4L)
            val scanLimit = fatLen.coerceAtMost(16L * 1024L * 1024L)
            var free = 0L
            var bytePos = 0L
            while (bytePos < scanLimit) {
                val len = minOf(65_536L, scanLimit - bytePos).toInt()
                val buf = slice.readBytes(fatStartByte + bytePos, len)
                var i = 0
                while (i + 4 <= len) {
                    val clus = (bytePos + i) / 4L
                    if (clus >= 2L && clus < maxCluster && (readU32Le(buf, i) and 0x0FFFFFFFL) == 0L) {
                        free++
                    }
                    i += 4
                }
                bytePos += len
            }
            return free
        }
        var free = 0L
        for (clus in 2L until minOf(maxCluster, 65_535L)) {
            if (readFatEntry(clus) == 0L) free++
        }
        return free
    }

    companion object {
        internal fun mount(slice: PartitionBlockSlice): FatUserspaceFileSystem {
            val boot = slice.readBytes(0L, 512)
            val bytesPerSector = readU16Le(boot, 11)
            val sectorsPerCluster = boot[13].toInt() and 0xFF
            val reservedSectors = readU16Le(boot, 14)
            val numFats = boot[16].toInt() and 0xFF
            val rootEntryCount = readU16Le(boot, 17)
            val total16 = readU16Le(boot, 19).toLong()
            val fatSize16 = readU16Le(boot, 22).toLong()
            val total32 = readU32Le(boot, 32)
            val fatSize32 = readU32Le(boot, 36)

            val totalSectors = if (total16 != 0L) total16 else total32
            val sectorsPerFat = if (fatSize16 != 0L) fatSize16 else fatSize32
            val rootDirSectors = ((rootEntryCount * 32) + (bytesPerSector - 1)) / bytesPerSector
            val firstDataSector = reservedSectors.toLong() + numFats.toLong() * sectorsPerFat + rootDirSectors
            val dataSectors = (totalSectors - firstDataSector).coerceAtLeast(1L)
            val clusterCount = dataSectors / sectorsPerCluster

            val fsType = when {
                clusterCount < 4085L -> UserspaceFsType.FAT12
                clusterCount < 65525L -> UserspaceFsType.FAT16
                else -> UserspaceFsType.FAT32
            }
            val rootCluster = if (fsType == UserspaceFsType.FAT32) readU32Le(boot, 44).coerceAtLeast(2L) else 0L
            val labelOffset = if (fsType == UserspaceFsType.FAT32) 71 else 43
            val label = String(boot, labelOffset, 11, Charsets.US_ASCII)
                .trim()
                .takeIf { it.isNotBlank() && !it.equals("NO NAME", ignoreCase = true) }
                ?: "${fsType.label} USB"

            return FatUserspaceFileSystem(
                slice = slice,
                fsType = fsType,
                bytesPerSector = bytesPerSector,
                sectorsPerCluster = sectorsPerCluster,
                reservedSectors = reservedSectors,
                numFats = numFats,
                rootEntryCount = rootEntryCount,
                totalSectors = totalSectors,
                sectorsPerFat = sectorsPerFat,
                rootCluster = rootCluster,
                firstDataSector = firstDataSector,
                clusterCount = clusterCount,
                label = label
            )
        }

        private fun sanitizeFatName(raw: String): String {
            val cleaned = raw.trim().replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim('.')
            if (cleaned.isEmpty()) throw IOException("Invalid FAT filename: \"$raw\"")
            return cleaned.take(255)
        }

        private fun extractLfnChunk(raw: ByteArray, off: Int): String {
            val offsets = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
            val sb = StringBuilder(13)
            for (rel in offsets) {
                val code = readU16Le(raw, off + rel)
                if (code == 0x0000 || code == 0xFFFF) break
                sb.append(code.toChar())
            }
            return sb.toString()
        }

        private fun writeLfnEntryBytes(
            dest: ByteArray,
            off: Int,
            seq: Int,
            isLast: Boolean,
            checksum: Int,
            fullName: String,
            startChar: Int
        ) {
            dest.fill(0xFF.toByte(), off, off + 32)
            dest[off] = (seq or if (isLast) 0x40 else 0x00).toByte()
            dest[off + 11] = 0x0F
            dest[off + 12] = 0x00
            dest[off + 13] = (checksum and 0xFF).toByte()
            dest[off + 26] = 0x00
            dest[off + 27] = 0x00

            val offsets = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
            for (idx in offsets.indices) {
                val charIdx = startChar + idx
                val code = when {
                    charIdx < fullName.length -> fullName[charIdx].code
                    charIdx == fullName.length -> 0x0000
                    else -> 0xFFFF
                }
                dest[off + offsets[idx]] = (code and 0xFF).toByte()
                dest[off + offsets[idx] + 1] = ((code ushr 8) and 0xFF).toByte()
            }
        }

        private fun writeShortEntryBytes(
            dest: ByteArray,
            off: Int,
            sfn11: String,
            attr: Int,
            firstCluster: Long,
            sizeBytes: Long,
            nowMs: Long
        ) {
            dest.fill(0, off, off + 32)
            val nameBytes = sfn11.padEnd(11, ' ').take(11).toByteArray(Charsets.US_ASCII)
            System.arraycopy(nameBytes, 0, dest, off, 11)
            dest[off + 11] = (attr and 0xFF).toByte()
            val (dosDate, dosTime) = encodeDosDateTime(nowMs)
            writeU16Le(dest, off + 14, dosTime)
            writeU16Le(dest, off + 16, dosDate)
            writeU16Le(dest, off + 18, dosDate)
            writeU16Le(dest, off + 20, ((firstCluster ushr 16) and 0xFFFFL).toInt())
            writeU16Le(dest, off + 22, dosTime)
            writeU16Le(dest, off + 24, dosDate)
            writeU16Le(dest, off + 26, (firstCluster and 0xFFFFL).toInt())
            writeU32Le(dest, off + 28, sizeBytes)
        }

        private fun computeSfnChecksum(sfn11: ByteArray): Int {
            var sum = 0
            for (i in 0 until 11) {
                sum = (((sum and 1) shl 7) + (sum ushr 1) + (sfn11[i].toInt() and 0xFF)) and 0xFF
            }
            return sum
        }

        private fun formatShortName(sfn11: ByteArray): String {
            val base = String(sfn11, 0, 8, Charsets.US_ASCII).trimEnd(' ')
            val ext = String(sfn11, 8, 3, Charsets.US_ASCII).trimEnd(' ')
            return if (ext.isEmpty()) base else "$base.$ext"
        }

        private fun generateUniqueSfn11(name: String, existingUpper: Set<String>): String {
            val dot = name.lastIndexOf('.')
            val rawBase = (if (dot > 0) name.substring(0, dot) else name)
                .uppercase(Locale.ROOT)
                .replace(Regex("[^A-Z0-9_\\-]"), "")
                .ifEmpty { "FILE" }
            val rawExt = (if (dot > 0) name.substring(dot + 1) else "")
                .uppercase(Locale.ROOT)
                .replace(Regex("[^A-Z0-9_\\-]"), "")
                .take(3)

            val candidate8 = rawBase.take(8).padEnd(8, ' ')
            val ext3 = rawExt.padEnd(3, ' ')
            val direct = "$candidate8$ext3"
            val directFmt = formatShortName(direct.toByteArray(Charsets.US_ASCII)).uppercase(Locale.ROOT)
            if (rawBase.length <= 8 && rawExt.length <= 3 && directFmt !in existingUpper) {
                return direct
            }
            for (n in 1..999) {
                val tail = "~$n"
                val base8 = (rawBase.take(8 - tail.length) + tail).padEnd(8, ' ')
                val sfn = "$base8$ext3"
                val fmt = formatShortName(sfn.toByteArray(Charsets.US_ASCII)).uppercase(Locale.ROOT)
                if (fmt !in existingUpper) return sfn
            }
            return "${rawBase.take(4)}~999$ext3"
        }

        private fun decodeDosDateTime(dosDate: Int, dosTime: Int): Long {
            if (dosDate == 0) return 0L
            val year = 1980 + ((dosDate ushr 9) and 0x7F)
            val month = ((dosDate ushr 5) and 0x0F).coerceIn(1, 12) - 1
            val day = (dosDate and 0x1F).coerceIn(1, 31)
            val hour = ((dosTime ushr 11) and 0x1F).coerceIn(0, 23)
            val minute = ((dosTime ushr 5) and 0x3F).coerceIn(0, 59)
            val second = ((dosTime and 0x1F) * 2).coerceIn(0, 59)
            return Calendar.getInstance(TimeZone.getDefault()).apply {
                set(year, month, day, hour, minute, second)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }

        private fun encodeDosDateTime(epochMs: Long): Pair<Int, Int> {
            val cal = Calendar.getInstance(TimeZone.getDefault()).apply { timeInMillis = epochMs }
            val year = (cal.get(Calendar.YEAR) - 1980).coerceIn(0, 127)
            val month = (cal.get(Calendar.MONTH) + 1).coerceIn(1, 12)
            val day = cal.get(Calendar.DAY_OF_MONTH).coerceIn(1, 31)
            val hour = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            val minute = cal.get(Calendar.MINUTE).coerceIn(0, 59)
            val second = (cal.get(Calendar.SECOND) / 2).coerceIn(0, 29)
            val dosDate = (year shl 9) or (month shl 5) or day
            val dosTime = (hour shl 11) or (minute shl 5) or second
            return dosDate to dosTime
        }
    }
}

// ============================================================================
// 2. PURE-KOTLIN exFAT READ-ONLY FILESYSTEM DRIVER
// ============================================================================

class ExFatReadOnlyFileSystem private constructor(
    private val slice: PartitionBlockSlice,
    private val bytesPerSector: Int,
    private val sectorsPerCluster: Int,
    private val fatOffsetSectors: Long,
    private val clusterHeapOffsetSectors: Long,
    private val clusterCount: Long,
    private val rootCluster: Long,
    private val label: String,
    private val freeBytesCached: Long
) : UserspaceFileSystem {

    private val clusterSizeBytes: Int = bytesPerSector * sectorsPerCluster

    private data class ExFatNode(
        val name: String,
        val isDirectory: Boolean,
        val firstCluster: Long,
        val dataLength: Long,
        val noFatChain: Boolean,
        val lastModifiedMs: Long
    )

    override val volumeInfo: UserspaceVolumeInfo = UserspaceVolumeInfo(
        fsType = UserspaceFsType.EXFAT,
        volumeLabel = label,
        totalBytes = clusterCount * clusterSizeBytes.toLong(),
        freeBytes = freeBytesCached.coerceIn(0L, clusterCount * clusterSizeBytes.toLong()),
        isReadOnly = true,
        maxSingleFileBytes = null,
        warningNote = "exFAT is mounted in Safe Read-Only Userspace mode to prevent allocation bitmap corruption on OEM devices."
    )

    override fun listDirectory(path: String): List<UserspaceFsEntry> {
        val norm = normalizePath(path)
        val dirNode = resolveDir(norm) ?: throw IOException("exFAT directory not found: $norm")
        val raw = readNodeData(dirNode.firstCluster, dirNode.noFatChain, dirNode.dataLength, isDir = true)
        return parseExFatDir(raw).map { n ->
            UserspaceFsEntry(
                path = joinPath(norm, n.name),
                name = n.name,
                isDirectory = n.isDirectory,
                sizeBytes = if (n.isDirectory) 0L else n.dataLength,
                lastModifiedMs = n.lastModifiedMs,
                isReadOnly = true
            )
        }
    }

    override fun stat(path: String): UserspaceFsEntry? {
        val norm = normalizePath(path)
        if (norm == "/") return UserspaceFsEntry("/", label, true, 0L, 0L, true)
        val parent = parentPathOf(norm)
        val name = norm.substringAfterLast('/')
        return runCatching { listDirectory(parent).firstOrNull { it.name.equals(name, ignoreCase = true) } }.getOrNull()
    }

    override fun openInputStream(path: String): InputStream {
        val norm = normalizePath(path)
        val parent = parentPathOf(norm)
        val name = norm.substringAfterLast('/')
        val dir = resolveDir(parent) ?: throw IOException("exFAT parent folder not found: $parent")
        val node = parseExFatDir(readNodeData(dir.firstCluster, dir.noFatChain, dir.dataLength, isDir = true))
            .firstOrNull { !it.isDirectory && it.name.equals(name, ignoreCase = true) }
            ?: throw IOException("exFAT file not found: $norm")
        if (node.dataLength <= 0L || node.firstCluster < 2L) return ByteArrayInputStream(ByteArray(0))
        val chain = buildClusterChain(node.firstCluster, node.noFatChain, node.dataLength)
        return ClusterChainInputStream(slice, chain, ::clusterToByteOffset, clusterSizeBytes, node.dataLength)
    }

    override fun createDirectory(parentPath: String, name: String): UserspaceFsEntry = throwReadOnly()
    override fun writeFile(parentPath: String, name: String, inputStream: InputStream, expectedSizeBytes: Long, onBytesWritten: (Long) -> Unit): UserspaceFsEntry = throwReadOnly()
    override fun rename(path: String, newName: String): Boolean = throwReadOnly()
    override fun delete(path: String): Boolean = throwReadOnly()

    private fun throwReadOnly(): Nothing =
        throw UnsupportedOperationException("exFAT Userspace driver is Safe Read-Only. Copy files to phone storage or mount via Android SAF/OS for writes.")

    private fun resolveDir(norm: String): ExFatNode? {
        var current = ExFatNode("/", true, rootCluster, -1L, false, 0L)
        if (norm == "/") return current
        for (seg in norm.trim('/').split('/').filter { it.isNotEmpty() }) {
            val raw = readNodeData(current.firstCluster, current.noFatChain, current.dataLength, isDir = true)
            current = parseExFatDir(raw).firstOrNull { it.isDirectory && it.name.equals(seg, ignoreCase = true) }
                ?: return null
        }
        return current
    }

    private fun readNodeData(firstCluster: Long, noFatChain: Boolean, length: Long, isDir: Boolean): ByteArray {
        val chain = buildClusterChain(firstCluster, noFatChain, if (isDir && length <= 0L) clusterSizeBytes.toLong() * 64L else length)
        val maxLen = if (length > 0L) length.coerceAtMost(8L * 1024L * 1024L).toInt() else (chain.size * clusterSizeBytes).coerceAtMost(8 * 1024 * 1024)
        val out = ByteArray(maxLen)
        var written = 0
        for (clus in chain) {
            if (written >= maxLen) break
            val chunk = slice.readBytes(clusterToByteOffset(clus), clusterSizeBytes)
            val copy = minOf(chunk.size, maxLen - written)
            System.arraycopy(chunk, 0, out, written, copy)
            written += copy
        }
        return out
    }

    private fun buildClusterChain(firstCluster: Long, noFatChain: Boolean, dataLength: Long): List<Long> {
        if (firstCluster < 2L) return emptyList()
        val needed = if (dataLength > 0L) ((dataLength + clusterSizeBytes - 1L) / clusterSizeBytes).toInt().coerceAtLeast(1) else 1
        if (noFatChain) {
            return (0 until needed.coerceAtMost(2_000_000)).map { firstCluster + it }
        }
        val chain = mutableListOf<Long>()
        val visited = HashSet<Long>()
        var cur = firstCluster
        while (cur >= 2L && cur < clusterCount + 2L && visited.add(cur)) {
            chain.add(cur)
            val next = readU32Le(slice.readBytes(fatOffsetSectors * bytesPerSector + cur * 4L, 4), 0)
            if (next >= 0xFFFFFFF8L || next < 2L) break
            cur = next
            if (chain.size > 2_000_000) break
        }
        return chain
    }

    private fun clusterToByteOffset(cluster: Long): Long {
        val sector = clusterHeapOffsetSectors + (cluster - 2L) * sectorsPerCluster
        return sector * bytesPerSector
    }

    companion object {
        internal fun mount(slice: PartitionBlockSlice): ExFatReadOnlyFileSystem {
            val boot = slice.readBytes(0L, 512)
            val oem = String(boot, 3, 8, Charsets.US_ASCII)
            if (oem != "EXFAT   ") throw IOException("Not an exFAT boot sector.")

            val fatOffset = readU32Le(boot, 80)
            val clusterHeapOffset = readU32Le(boot, 88)
            val clusterCount = readU32Le(boot, 92)
            val rootCluster = readU32Le(boot, 96)
            val sectorShift = boot[108].toInt() and 0xFF
            val spcShift = boot[109].toInt() and 0xFF
            if (sectorShift !in 9..12 || spcShift > 25) {
                throw IOException("Invalid exFAT sector/cluster shifts ($sectorShift, $spcShift).")
            }
            val bytesPerSector = 1 shl sectorShift
            val sectorsPerCluster = 1 shl spcShift
            val clusterSize = bytesPerSector * sectorsPerCluster

            // Read first cluster of root directory to locate Volume Label (0x83) & Allocation Bitmap (0x81)
            val rootByteOff = (clusterHeapOffset + (rootCluster - 2L) * sectorsPerCluster) * bytesPerSector
            val rootChunk = slice.readBytes(rootByteOff, clusterSize.coerceAtMost(65_536))
            var label = "exFAT USB"
            var freeBytes = 0L
            val slots = rootChunk.size / 32
            for (i in 0 until slots) {
                val off = i * 32
                val type = rootChunk[off].toInt() and 0xFF
                if (type == 0x00) break
                if (type == 0x83) {
                    val charCount = (rootChunk[off + 1].toInt() and 0xFF).coerceIn(0, 11)
                    val sb = StringBuilder(charCount)
                    for (c in 0 until charCount) {
                        sb.append(readU16Le(rootChunk, off + 2 + c * 2).toChar())
                    }
                    label = sb.toString().trim().ifBlank { "exFAT USB" }
                } else if (type == 0x81) {
                    // Allocation Bitmap: count unset bits to compute exact free clusters
                    val bmpCluster = readU32Le(rootChunk, off + 20)
                    val bmpLen = readU64Le(rootChunk, off + 24).coerceAtMost(4L * 1024L * 1024L).toInt()
                    if (bmpCluster >= 2L && bmpLen > 0) {
                        val bmpOff = (clusterHeapOffset + (bmpCluster - 2L) * sectorsPerCluster) * bytesPerSector
                        val bmp = runCatching { slice.readBytes(bmpOff, bmpLen) }.getOrNull()
                        if (bmp != null) {
                            var used = 0L
                            for (b in bmp) used += Integer.bitCount(b.toInt() and 0xFF)
                            val freeClusters = (clusterCount - used).coerceAtLeast(0L)
                            freeBytes = freeClusters * clusterSize.toLong()
                        }
                    }
                }
            }

            return ExFatReadOnlyFileSystem(
                slice = slice,
                bytesPerSector = bytesPerSector,
                sectorsPerCluster = sectorsPerCluster,
                fatOffsetSectors = fatOffset,
                clusterHeapOffsetSectors = clusterHeapOffset,
                clusterCount = clusterCount,
                rootCluster = rootCluster,
                label = label,
                freeBytesCached = freeBytes
            )
        }

        private fun parseExFatDir(raw: ByteArray): List<ExFatNode> {
            val result = mutableListOf<ExFatNode>()
            val slots = raw.size / 32
            var i = 0
            while (i < slots) {
                val off = i * 32
                val type = raw[off].toInt() and 0xFF
                if (type == 0x00) break
                if (type == 0x85) {
                    val secondaryCount = raw[off + 1].toInt() and 0xFF
                    val fileAttrs = readU16Le(raw, off + 4)
                    val isDir = (fileAttrs and 0x10) != 0
                    val modDos = readU32Le(raw, off + 12)
                    var firstCluster = 0L
                    var dataLen = 0L
                    var noFatChain = false
                    var nameLen = 0
                    val nameBuilder = StringBuilder()

                    var s = 1
                    while (s <= secondaryCount && i + s < slots) {
                        val soff = (i + s) * 32
                        val stype = raw[soff].toInt() and 0xFF
                        when (stype) {
                            0xC0 -> {
                                val flags = raw[soff + 1].toInt() and 0xFF
                                noFatChain = (flags and 0x02) != 0
                                nameLen = raw[soff + 3].toInt() and 0xFF
                                firstCluster = readU32Le(raw, soff + 20)
                                dataLen = readU64Le(raw, soff + 24)
                            }
                            0xC1 -> {
                                for (c in 0 until 15) {
                                    if (nameBuilder.length >= nameLen && nameLen > 0) break
                                    val ch = readU16Le(raw, soff + 2 + c * 2)
                                    if (ch == 0) break
                                    nameBuilder.append(ch.toChar())
                                }
                            }
                        }
                        s++
                    }
                    val finalName = nameBuilder.toString().trim()
                    if (finalName.isNotEmpty()) {
                        result.add(
                            ExFatNode(
                                name = finalName,
                                isDirectory = isDir,
                                firstCluster = firstCluster,
                                dataLength = dataLen,
                                noFatChain = noFatChain,
                                lastModifiedMs = decodeExFatTimestamp(modDos)
                            )
                        )
                    }
                    i += (secondaryCount + 1).coerceAtLeast(1)
                } else {
                    i++
                }
            }
            return result
        }

        private fun decodeExFatTimestamp(ts: Long): Long {
            if (ts == 0L) return 0L
            val sec = ((ts and 0x1FL) * 2L).toInt().coerceIn(0, 59)
            val min = ((ts ushr 5) and 0x3FL).toInt().coerceIn(0, 59)
            val hour = ((ts ushr 11) and 0x1FL).toInt().coerceIn(0, 23)
            val day = ((ts ushr 16) and 0x1FL).toInt().coerceIn(1, 31)
            val month = ((ts ushr 21) and 0x0FL).toInt().coerceIn(1, 12) - 1
            val year = 1980 + ((ts ushr 25) and 0x7FL).toInt()
            return Calendar.getInstance(TimeZone.getDefault()).apply {
                set(year, month, day, hour, min, sec)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }
    }
}

// ============================================================================
// 3. PURE-KOTLIN NTFS READ-ONLY FILESYSTEM DRIVER
// ============================================================================

class NtfsReadOnlyFileSystem private constructor(
    private val slice: PartitionBlockSlice,
    private val bytesPerSector: Int,
    private val clusterSizeBytes: Int,
    private val totalBytes: Long,
    private val mftStartByte: Long,
    private val mftRecordSize: Int,
    private val label: String,
    private val isDirtyVolume: Boolean,
    private val freeBytesCached: Long
) : UserspaceFileSystem {

    internal data class NtfsDataRun(val lcn: Long, val clusterCount: Long)

    private data class NtfsMftRecord(
        val recordNumber: Long,
        val isDirectory: Boolean,
        val fileName: String,
        val parentRecordNumber: Long,
        val fileSize: Long,
        val lastModifiedMs: Long,
        val residentData: ByteArray?,
        val nonResidentRuns: List<NtfsDataRun>,
        val indexRootChildren: List<Pair<Long, String>>
    )

    override val volumeInfo: UserspaceVolumeInfo = UserspaceVolumeInfo(
        fsType = UserspaceFsType.NTFS,
        volumeLabel = label,
        totalBytes = totalBytes,
        freeBytes = freeBytesCached.coerceIn(0L, totalBytes),
        isReadOnly = true,
        maxSingleFileBytes = null,
        warningNote = if (isDirtyVolume) {
            "NTFS volume is marked dirty (unclean Windows eject). Mounted strictly Read-Only to protect your files."
        } else {
            "NTFS is mounted in Safe Read-Only Userspace mode to protect the Windows NTFS journal."
        }
    )

    override fun listDirectory(path: String): List<UserspaceFsEntry> {
        val norm = normalizePath(path)
        val dirRecordNum = resolveRecordNumber(norm)
            ?: throw IOException("NTFS directory not found: $norm")
        return listChildrenOfRecord(dirRecordNum, norm)
    }

    override fun stat(path: String): UserspaceFsEntry? {
        val norm = normalizePath(path)
        if (norm == "/") return UserspaceFsEntry("/", label, true, 0L, 0L, true)
        val parent = parentPathOf(norm)
        val name = norm.substringAfterLast('/')
        return runCatching { listDirectory(parent).firstOrNull { it.name.equals(name, ignoreCase = true) } }.getOrNull()
    }

    override fun openInputStream(path: String): InputStream {
        val norm = normalizePath(path)
        val recNum = resolveRecordNumber(norm) ?: throw IOException("NTFS file not found: $norm")
        val rec = readMftRecord(recNum) ?: throw IOException("Unable to read NTFS MFT record #$recNum.")
        if (rec.isDirectory) throw IOException("Path is a directory: $norm")
        if (rec.residentData != null) {
            return ByteArrayInputStream(rec.residentData)
        }
        if (rec.nonResidentRuns.isEmpty() || rec.fileSize <= 0L) {
            return ByteArrayInputStream(ByteArray(0))
        }
        return NtfsRunsInputStream(slice, rec.nonResidentRuns, clusterSizeBytes, rec.fileSize)
    }

    override fun createDirectory(parentPath: String, name: String): UserspaceFsEntry = throwReadOnly()
    override fun writeFile(parentPath: String, name: String, inputStream: InputStream, expectedSizeBytes: Long, onBytesWritten: (Long) -> Unit): UserspaceFsEntry = throwReadOnly()
    override fun rename(path: String, newName: String): Boolean = throwReadOnly()
    override fun delete(path: String): Boolean = throwReadOnly()

    private fun throwReadOnly(): Nothing =
        throw UnsupportedOperationException("NTFS Userspace driver is Safe Read-Only to prevent Windows NTFS journal corruption.")

    private fun resolveRecordNumber(norm: String): Long? {
        var currentRec = 5L // MFT record #5 is always NTFS root directory "/"
        if (norm == "/") return currentRec
        for (seg in norm.trim('/').split('/').filter { it.isNotEmpty() }) {
            val children = listChildrenOfRecord(currentRec, "/")
            val match = children.firstOrNull { it.name.equals(seg, ignoreCase = true) } ?: return null
            // Look up child record number via index or MFT scan
            val childRecNum = findChildRecordNumber(currentRec, match.name) ?: return null
            currentRec = childRecNum
        }
        return currentRec
    }

    private fun findChildRecordNumber(parentRecNum: Long, targetName: String): Long? {
        val parentRec = readMftRecord(parentRecNum)
        parentRec?.indexRootChildren?.firstOrNull { it.second.equals(targetName, ignoreCase = true) }?.let {
            return it.first
        }
        // Bounded MFT table scan fallback for directories whose $INDEX_ALLOCATION spans external blocks
        val maxScan = estimateMftRecordCount().coerceAtMost(4096L)
        for (recIdx in 5L until maxScan) {
            val rec = readMftRecord(recIdx) ?: continue
            if (rec.parentRecordNumber == parentRecNum && rec.fileName.equals(targetName, ignoreCase = true)) {
                return rec.recordNumber
            }
        }
        return null
    }

    private fun listChildrenOfRecord(parentRecNum: Long, parentPath: String): List<UserspaceFsEntry> {
        val entriesByName = LinkedHashMap<String, UserspaceFsEntry>()
        val parentRec = readMftRecord(parentRecNum)

        // 1. Direct $INDEX_ROOT entries
        parentRec?.indexRootChildren?.forEach { (childRecNum, childName) ->
            if (!childName.startsWith("$") && childName != ".") {
                val childRec = readMftRecord(childRecNum)
                if (childRec != null) {
                    entriesByName[childName.lowercase(Locale.ROOT)] = UserspaceFsEntry(
                        path = joinPath(parentPath, childName),
                        name = childName,
                        isDirectory = childRec.isDirectory,
                        sizeBytes = if (childRec.isDirectory) 0L else childRec.fileSize,
                        lastModifiedMs = childRec.lastModifiedMs,
                        isReadOnly = true
                    )
                }
            }
        }

        // 2. Bounded MFT scan for large directories ($INDEX_ALLOCATION) without needing full B+ tree traversal
        if (entriesByName.isEmpty()) {
            val maxScan = estimateMftRecordCount().coerceAtMost(4096L)
            for (recIdx in 5L until maxScan) {
                val rec = readMftRecord(recIdx) ?: continue
                if (rec.parentRecordNumber == parentRecNum && rec.fileName.isNotBlank() && !rec.fileName.startsWith("$")) {
                    entriesByName[rec.fileName.lowercase(Locale.ROOT)] = UserspaceFsEntry(
                        path = joinPath(parentPath, rec.fileName),
                        name = rec.fileName,
                        isDirectory = rec.isDirectory,
                        sizeBytes = if (rec.isDirectory) 0L else rec.fileSize,
                        lastModifiedMs = rec.lastModifiedMs,
                        isReadOnly = true
                    )
                }
            }
        }
        return entriesByName.values.toList()
    }

    private fun estimateMftRecordCount(): Long {
        val mft0 = readMftRecord(0L) ?: return 128L
        val mftSize = mft0.fileSize.coerceAtLeast(mftRecordSize.toLong() * 32L)
        return (mftSize / mftRecordSize).coerceAtLeast(32L)
    }

    private fun readMftRecord(recordNum: Long): NtfsMftRecord? {
        val offset = mftStartByte + recordNum * mftRecordSize.toLong()
        if (offset < 0L || offset + mftRecordSize > slice.totalBytes) return null
        val raw = runCatching { slice.readBytes(offset, mftRecordSize) }.getOrNull() ?: return null
        if (String(raw, 0, 4, Charsets.US_ASCII) != "FILE") return null
        applyUsaFixup(raw, bytesPerSector)

        val flags = readU16Le(raw, 22)
        val inUse = (flags and 0x0001) != 0
        if (!inUse) return null
        val isDir = (flags and 0x0002) != 0
        var attrOff = readU16Le(raw, 20)

        var bestName = ""
        var bestNamespace = -1
        var parentRef = -1L
        var fileSize = 0L
        var modifiedMs = 0L
        var residentData: ByteArray? = null
        var nonResidentRuns: List<NtfsDataRun> = emptyList()
        val indexChildren = mutableListOf<Pair<Long, String>>()

        while (attrOff in 24 until (mftRecordSize - 8)) {
            val attrType = readU32Le(raw, attrOff).toInt()
            if (attrType == -1 || attrType == 0) break
            val attrLen = readU32Le(raw, attrOff + 4).toInt()
            if (attrLen < 16 || attrOff + attrLen > mftRecordSize) break
            val nonResident = (raw[attrOff + 8].toInt() and 0xFF) != 0
            val nameLen = raw[attrOff + 9].toInt() and 0xFF

            when (attrType) {
                0x10 -> if (!nonResident) { // $STANDARD_INFORMATION
                    val valOff = attrOff + readU16Le(raw, attrOff + 20)
                    if (valOff + 16 <= attrOff + attrLen) {
                        modifiedMs = windowsFileTimeToEpochMs(readU64Le(raw, valOff + 8))
                    }
                }
                0x30 -> if (!nonResident) { // $FILE_NAME
                    val valOff = attrOff + readU16Le(raw, attrOff + 20)
                    if (valOff + 66 <= attrOff + attrLen) {
                        val pRef = readU64Le(raw, valOff) and 0x0000FFFFFFFFFFFFL
                        val ns = raw[valOff + 65].toInt() and 0xFF
                        val fnLen = raw[valOff + 64].toInt() and 0xFF
                        if (valOff + 66 + fnLen * 2 <= attrOff + attrLen) {
                            val name = decodeUtf16Le(raw, valOff + 66, fnLen)
                            // Prefer POSIX (0) or Win32 (1) or Win32&DOS (3) over DOS-only (2)
                            if (bestName.isEmpty() || (bestNamespace == 2 && ns != 2)) {
                                bestName = name
                                bestNamespace = ns
                                parentRef = pRef
                            }
                            if (fileSize == 0L) {
                                fileSize = readU64Le(raw, valOff + 48)
                            }
                        }
                    }
                }
                0x80 -> if (nameLen == 0) { // Unnamed primary $DATA stream
                    if (!nonResident) {
                        val valLen = readU32Le(raw, attrOff + 16).toInt()
                        val valOff = attrOff + readU16Le(raw, attrOff + 20)
                        if (valLen >= 0 && valOff + valLen <= attrOff + attrLen) {
                            residentData = raw.copyOfRange(valOff, valOff + valLen)
                            fileSize = valLen.toLong()
                        }
                    } else {
                        val runsOff = attrOff + readU16Le(raw, attrOff + 32)
                        fileSize = readU64Le(raw, attrOff + 48)
                        nonResidentRuns = decodeNtfsDataRuns(raw, runsOff, attrOff + attrLen)
                    }
                }
                0x90 -> if (!nonResident) { // $INDEX_ROOT
                    val valOff = attrOff + readU16Le(raw, attrOff + 20)
                    val valLen = readU32Le(raw, attrOff + 16).toInt()
                    if (valLen >= 32 && valOff + valLen <= attrOff + attrLen) {
                        // Index Root Header = 16 bytes, followed by Index Node Header = 16 bytes
                        val nodeStart = valOff + 16
                        val firstEntryRel = readU32Le(raw, nodeStart).toInt()
                        var entryPos = nodeStart + firstEntryRel
                        val endPos = valOff + valLen
                        while (entryPos + 16 <= endPos) {
                            val entryRef = readU64Le(raw, entryPos) and 0x0000FFFFFFFFFFFFL
                            val entryLen = readU16Le(raw, entryPos + 8)
                            val keyLen = readU16Le(raw, entryPos + 10)
                            val entryFlags = readU32Le(raw, entryPos + 12).toInt()
                            if ((entryFlags and 0x02) != 0) break // Last entry
                            if (entryLen < 16 || entryPos + entryLen > endPos) break
                            if (keyLen >= 66 && entryPos + 16 + keyLen <= endPos) {
                                val fnOff = entryPos + 16
                                val ns = raw[fnOff + 65].toInt() and 0xFF
                                val fnLen = raw[fnOff + 64].toInt() and 0xFF
                                if (ns != 2 && fnOff + 66 + fnLen * 2 <= endPos) {
                                    indexChildren.add(entryRef to decodeUtf16Le(raw, fnOff + 66, fnLen))
                                }
                            }
                            entryPos += entryLen
                        }
                    }
                }
            }
            attrOff += attrLen
        }

        return NtfsMftRecord(
            recordNumber = recordNum,
            isDirectory = isDir,
            fileName = bestName,
            parentRecordNumber = parentRef,
            fileSize = fileSize,
            lastModifiedMs = modifiedMs,
            residentData = residentData,
            nonResidentRuns = nonResidentRuns,
            indexRootChildren = indexChildren
        )
    }

    companion object {
        internal fun mount(slice: PartitionBlockSlice): NtfsReadOnlyFileSystem {
            val boot = slice.readBytes(0L, 512)
            if (String(boot, 3, 8, Charsets.US_ASCII) != "NTFS    ") {
                throw IOException("Not an NTFS boot sector.")
            }
            val bytesPerSector = readU16Le(boot, 11).coerceAtLeast(512)
            val spc = boot[13].toInt() and 0xFF
            val clusterSize = (bytesPerSector * spc).coerceAtLeast(512)
            val totalSectors = readU64Le(boot, 40)
            val mftCluster = readU64Le(boot, 48)
            val mftRecRaw = boot[64].toInt() // signed byte
            val mftRecordSize = if (mftRecRaw < 0) 1 shl (-mftRecRaw) else mftRecRaw * clusterSize
            val totalBytes = (totalSectors * bytesPerSector).coerceAtMost(slice.totalBytes)
            val mftStartByte = mftCluster * clusterSize

            // Inspect $Volume (MFT record #3) for Volume Label (0x60) & Dirty Flag (0x70)
            var label = "NTFS USB"
            var isDirty = false
            val volOff = mftStartByte + 3L * mftRecordSize.toLong()
            if (volOff + mftRecordSize <= slice.totalBytes) {
                val volRec = runCatching { slice.readBytes(volOff, mftRecordSize) }.getOrNull()
                if (volRec != null && String(volRec, 0, 4, Charsets.US_ASCII) == "FILE") {
                    applyUsaFixup(volRec, bytesPerSector)
                    var attrOff = readU16Le(volRec, 20)
                    while (attrOff in 24 until (mftRecordSize - 8)) {
                        val type = readU32Le(volRec, attrOff).toInt()
                        if (type == -1 || type == 0) break
                        val len = readU32Le(volRec, attrOff + 4).toInt()
                        if (len < 16 || attrOff + len > mftRecordSize) break
                        val nonRes = (volRec[attrOff + 8].toInt() and 0xFF) != 0
                        if (!nonRes && type == 0x60) {
                            val valLen = readU32Le(volRec, attrOff + 16).toInt()
                            val valOff = attrOff + readU16Le(volRec, attrOff + 20)
                            if (valLen >= 2 && valOff + valLen <= attrOff + len) {
                                label = decodeUtf16Le(volRec, valOff, valLen / 2).trim().ifBlank { "NTFS USB" }
                            }
                        } else if (!nonRes && type == 0x70) {
                            val valOff = attrOff + readU16Le(volRec, attrOff + 20)
                            if (valOff + 12 <= attrOff + len) {
                                val volFlags = readU16Le(volRec, valOff + 10)
                                isDirty = (volFlags and 0x0001) != 0
                            }
                        }
                        attrOff += len
                    }
                }
            }

            // Estimate free bytes from $Bitmap (MFT record #6) if small/accessible, otherwise 0 (unknown)
            val tempFs = NtfsReadOnlyFileSystem(
                slice = slice,
                bytesPerSector = bytesPerSector,
                clusterSizeBytes = clusterSize,
                totalBytes = totalBytes,
                mftStartByte = mftStartByte,
                mftRecordSize = mftRecordSize,
                label = label,
                isDirtyVolume = isDirty,
                freeBytesCached = 0L
            )
            val freeBytes = tempFs.estimateFreeBytesFromBitmap()
            return NtfsReadOnlyFileSystem(
                slice = slice,
                bytesPerSector = bytesPerSector,
                clusterSizeBytes = clusterSize,
                totalBytes = totalBytes,
                mftStartByte = mftStartByte,
                mftRecordSize = mftRecordSize,
                label = label,
                isDirtyVolume = isDirty,
                freeBytesCached = freeBytes
            )
        }

        private fun applyUsaFixup(record: ByteArray, sectorSize: Int) {
            val usaOff = readU16Le(record, 4)
            val usaCount = readU16Le(record, 6)
            if (usaOff < 42 || usaCount < 2 || usaOff + usaCount * 2 > record.size) return
            val usnLo = record[usaOff]
            val usnHi = record[usaOff + 1]
            for (i in 1 until usaCount) {
                val secEnd = i * sectorSize - 2
                if (secEnd + 1 >= record.size) break
                if (record[secEnd] == usnLo && record[secEnd + 1] == usnHi) {
                    record[secEnd] = record[usaOff + i * 2]
                    record[secEnd + 1] = record[usaOff + i * 2 + 1]
                }
            }
        }

        private fun decodeNtfsDataRuns(raw: ByteArray, startOff: Int, endOff: Int): List<NtfsDataRun> {
            val runs = mutableListOf<NtfsDataRun>()
            var pos = startOff
            var prevLcn = 0L
            while (pos < endOff) {
                val header = raw[pos].toInt() and 0xFF
                if (header == 0) break
                val lenBytes = header and 0x0F
                val offBytes = (header ushr 4) and 0x0F
                pos++
                if (lenBytes == 0 || pos + lenBytes + offBytes > endOff) break
                var runLen = 0L
                for (i in 0 until lenBytes) {
                    runLen = runLen or ((raw[pos + i].toLong() and 0xFFL) shl (i * 8))
                }
                pos += lenBytes
                if (offBytes == 0) {
                    runs.add(NtfsDataRun(-1L, runLen)) // sparse run
                } else {
                    var delta = 0L
                    for (i in 0 until offBytes) {
                        delta = delta or ((raw[pos + i].toLong() and 0xFFL) shl (i * 8))
                    }
                    // Sign-extend delta
                    val signBit = 1L shl (offBytes * 8 - 1)
                    if ((delta and signBit) != 0L) {
                        delta = delta or (-1L shl (offBytes * 8))
                    }
                    prevLcn += delta
                    runs.add(NtfsDataRun(prevLcn, runLen))
                    pos += offBytes
                }
            }
            return runs
        }

        private fun windowsFileTimeToEpochMs(fileTime: Long): Long {
            if (fileTime <= 116444736000000000L) return 0L
            return (fileTime - 116444736000000000L) / 10_000L
        }
    }

    private fun estimateFreeBytesFromBitmap(): Long {
        val totalClusters = totalBytes / clusterSizeBytes
        if (totalClusters <= 0L) return 0L
        val bmpRec = readMftRecord(6L) ?: return 0L
        val maxBmpRead = minOf(bmpRec.fileSize, 4L * 1024L * 1024L)
        if (maxBmpRead <= 0L) return 0L

        var scannedBytes = 0L
        var usedClusters = 0L
        val ok = runCatching {
            val stream = if (bmpRec.residentData != null) {
                ByteArrayInputStream(bmpRec.residentData)
            } else {
                NtfsRunsInputStream(slice, bmpRec.nonResidentRuns, clusterSizeBytes, maxBmpRead)
            }
            stream.use { input ->
                val buf = ByteArray(65_536)
                while (scannedBytes < maxBmpRead) {
                    val toRead = minOf(buf.size.toLong(), maxBmpRead - scannedBytes).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    for (i in 0 until n) {
                        usedClusters += Integer.bitCount(buf[i].toInt() and 0xFF)
                    }
                    scannedBytes += n
                }
            }
        }.isSuccess
        if (!ok || scannedBytes <= 0L) return 0L

        val scannedClusters = (scannedBytes * 8L).coerceAtMost(totalClusters).coerceAtLeast(1L)
        val estimatedUsedClusters = if (scannedClusters < totalClusters) {
            ((usedClusters.toDouble() / scannedClusters.toDouble()) * totalClusters.toDouble()).toLong()
        } else {
            usedClusters
        }
        val freeClusters = (totalClusters - estimatedUsedClusters).coerceAtLeast(0L)
        return freeClusters * clusterSizeBytes.toLong()
    }
}

// ============================================================================
// 4. PURE-KOTLIN ext2 / ext3 / ext4 READ-ONLY FILESYSTEM DRIVER
// ============================================================================

class ExtReadOnlyFileSystem private constructor(
    private val slice: PartitionBlockSlice,
    private val fsType: UserspaceFsType,
    private val blockSize: Int,
    private val blocksPerGroup: Long,
    private val inodesPerGroup: Long,
    private val inodeSize: Int,
    private val groupDescSize: Int,
    private val totalBlocks: Long,
    private val freeBlocks: Long,
    private val label: String
) : UserspaceFileSystem {

    private data class ExtInode(
        val mode: Int,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val flags: Int,
        val iBlock: ByteArray
    ) {
        val isDirectory: Boolean get() = (mode and 0xF000) == 0x4000
        val usesExtents: Boolean get() = (flags and 0x80000) != 0
    }

    override val volumeInfo: UserspaceVolumeInfo = UserspaceVolumeInfo(
        fsType = fsType,
        volumeLabel = label,
        totalBytes = totalBlocks * blockSize.toLong(),
        freeBytes = (freeBlocks * blockSize.toLong()).coerceIn(0L, totalBlocks * blockSize.toLong()),
        isReadOnly = true,
        maxSingleFileBytes = null,
        warningNote = "${fsType.label} Linux volume is mounted in Safe Read-Only Userspace mode."
    )

    override fun listDirectory(path: String): List<UserspaceFsEntry> {
        val norm = normalizePath(path)
        val inodeNum = resolveInodeNumber(norm) ?: throw IOException("ext directory not found: $norm")
        val inode = readInode(inodeNum) ?: throw IOException("Unable to read ext inode #$inodeNum.")
        if (!inode.isDirectory) throw IOException("Not a directory: $norm")
        return parseDirEntries(readInodeData(inode, maxBytes = 4 * 1024 * 1024), norm)
    }

    override fun stat(path: String): UserspaceFsEntry? {
        val norm = normalizePath(path)
        if (norm == "/") return UserspaceFsEntry("/", label, true, 0L, 0L, true)
        val parent = parentPathOf(norm)
        val name = norm.substringAfterLast('/')
        return runCatching { listDirectory(parent).firstOrNull { it.name == name } }.getOrNull()
    }

    override fun openInputStream(path: String): InputStream {
        val norm = normalizePath(path)
        val inodeNum = resolveInodeNumber(norm) ?: throw IOException("ext file not found: $norm")
        val inode = readInode(inodeNum) ?: throw IOException("Unable to read ext inode #$inodeNum.")
        if (inode.isDirectory) throw IOException("Path is a directory: $norm")
        if (inode.sizeBytes <= 0L) return ByteArrayInputStream(ByteArray(0))
        val blocks = resolveDataBlocks(inode)
        return ClusterChainInputStream(slice, blocks, { blk -> blk * blockSize.toLong() }, blockSize, inode.sizeBytes)
    }

    override fun createDirectory(parentPath: String, name: String): UserspaceFsEntry = throwReadOnly()
    override fun writeFile(parentPath: String, name: String, inputStream: InputStream, expectedSizeBytes: Long, onBytesWritten: (Long) -> Unit): UserspaceFsEntry = throwReadOnly()
    override fun rename(path: String, newName: String): Boolean = throwReadOnly()
    override fun delete(path: String): Boolean = throwReadOnly()

    private fun throwReadOnly(): Nothing =
        throw UnsupportedOperationException("${fsType.label} Userspace driver is Safe Read-Only.")

    private fun resolveInodeNumber(norm: String): Long? {
        var cur = 2L // ext root inode is always #2
        if (norm == "/") return cur
        for (seg in norm.trim('/').split('/').filter { it.isNotEmpty() }) {
            val inode = readInode(cur) ?: return null
            if (!inode.isDirectory) return null
            val raw = readInodeData(inode, maxBytes = 4 * 1024 * 1024)
            var found: Long? = null
            var pos = 0
            while (pos + 8 <= raw.size) {
                val childIno = readU32Le(raw, pos)
                val recLen = readU16Le(raw, pos + 4)
                val nameLen = raw[pos + 6].toInt() and 0xFF
                if (recLen < 8 || pos + recLen > raw.size) break
                if (childIno != 0L && pos + 8 + nameLen <= raw.size) {
                    val name = String(raw, pos + 8, nameLen, Charsets.UTF_8)
                    if (name == seg) {
                        found = childIno
                        break
                    }
                }
                pos += recLen
            }
            cur = found ?: return null
        }
        return cur
    }

    private fun parseDirEntries(raw: ByteArray, parentPath: String): List<UserspaceFsEntry> {
        val out = mutableListOf<UserspaceFsEntry>()
        var pos = 0
        while (pos + 8 <= raw.size) {
            val childIno = readU32Le(raw, pos)
            val recLen = readU16Le(raw, pos + 4)
            val nameLen = raw[pos + 6].toInt() and 0xFF
            if (recLen < 8 || pos + recLen > raw.size) break
            if (childIno != 0L && pos + 8 + nameLen <= raw.size) {
                val name = String(raw, pos + 8, nameLen, Charsets.UTF_8)
                if (name != "." && name != "..") {
                    val childInode = readInode(childIno)
                    if (childInode != null) {
                        out.add(
                            UserspaceFsEntry(
                                path = joinPath(parentPath, name),
                                name = name,
                                isDirectory = childInode.isDirectory,
                                sizeBytes = if (childInode.isDirectory) 0L else childInode.sizeBytes,
                                lastModifiedMs = childInode.lastModifiedMs,
                                isReadOnly = true
                            )
                        )
                    }
                }
            }
            pos += recLen
        }
        return out
    }

    private fun readInode(inodeNum: Long): ExtInode? {
        if (inodeNum <= 0L) return null
        val group = (inodeNum - 1L) / inodesPerGroup
        val index = (inodeNum - 1L) % inodesPerGroup
        val gdtByteOff = if (blockSize == 1024) 2048L else blockSize.toLong()
        val gd = slice.readBytes(gdtByteOff + group * groupDescSize.toLong(), groupDescSize)
        val inodeTableLo = readU32Le(gd, 8)
        val inodeTableHi = if (groupDescSize >= 64) readU32Le(gd, 40) else 0L
        val inodeTableBlock = inodeTableLo or (inodeTableHi shl 32)
        val byteOff = inodeTableBlock * blockSize.toLong() + index * inodeSize.toLong()
        if (byteOff < 0L || byteOff + 128 > slice.totalBytes) return null
        val raw = slice.readBytes(byteOff, inodeSize.coerceAtLeast(128))
        val mode = readU16Le(raw, 0)
        val sizeLo = readU32Le(raw, 4)
        val sizeHi = readU32Le(raw, 108)
        val size = if ((mode and 0xF000) == 0x8000) sizeLo or (sizeHi shl 32) else sizeLo
        val mtimeSec = readU32Le(raw, 16)
        val flags = readU32Le(raw, 32).toInt()
        val iBlock = raw.copyOfRange(40, 100)
        return ExtInode(mode, size, mtimeSec * 1000L, flags, iBlock)
    }

    private fun readInodeData(inode: ExtInode, maxBytes: Int): ByteArray {
        val len = inode.sizeBytes.coerceAtMost(maxBytes.toLong()).toInt()
        if (len <= 0) return ByteArray(0)
        val blocks = resolveDataBlocks(inode)
        val out = ByteArray(len)
        var written = 0
        for (blk in blocks) {
            if (written >= len) break
            val chunk = slice.readBytes(blk * blockSize.toLong(), blockSize)
            val copy = minOf(chunk.size, len - written)
            System.arraycopy(chunk, 0, out, written, copy)
            written += copy
        }
        return out
    }

    private fun resolveDataBlocks(inode: ExtInode): List<Long> {
        val blocks = mutableListOf<Long>()
        if (inode.usesExtents && readU16Le(inode.iBlock, 0) == 0xF30A) {
            collectExtentBlocks(inode.iBlock, blocks)
            return blocks
        }
        // Classic direct pointers (0..11) + single-indirect (12)
        for (i in 0 until 12) {
            val blk = readU32Le(inode.iBlock, i * 4)
            if (blk != 0L) blocks.add(blk)
        }
        val indirect = readU32Le(inode.iBlock, 12 * 4)
        if (indirect != 0L) {
            val indRaw = slice.readBytes(indirect * blockSize.toLong(), blockSize)
            val ptrs = blockSize / 4
            for (i in 0 until ptrs) {
                val blk = readU32Le(indRaw, i * 4)
                if (blk != 0L) blocks.add(blk)
            }
        }
        return blocks
    }

    private fun collectExtentBlocks(nodeBytes: ByteArray, out: MutableList<Long>, depthGuard: Int = 0) {
        if (depthGuard > 6 || nodeBytes.size < 12) return
        if (readU16Le(nodeBytes, 0) != 0xF30A) return
        val entries = readU16Le(nodeBytes, 2)
        val depth = readU16Le(nodeBytes, 6)
        if (depth == 0) {
            for (i in 0 until entries) {
                val off = 12 + i * 12
                if (off + 12 > nodeBytes.size) break
                val len = readU16Le(nodeBytes, off + 4) and 0x7FFF
                val startHi = readU16Le(nodeBytes, off + 6).toLong()
                val startLo = readU32Le(nodeBytes, off + 8)
                val startBlk = startLo or (startHi shl 32)
                for (b in 0 until len) {
                    out.add(startBlk + b)
                    if (out.size > 2_000_000) return
                }
            }
        } else {
            for (i in 0 until entries) {
                val off = 12 + i * 12
                if (off + 12 > nodeBytes.size) break
                val leafLo = readU32Le(nodeBytes, off + 4)
                val leafHi = readU16Le(nodeBytes, off + 8).toLong()
                val childBlk = leafLo or (leafHi shl 32)
                val childRaw = slice.readBytes(childBlk * blockSize.toLong(), blockSize)
                collectExtentBlocks(childRaw, out, depthGuard + 1)
            }
        }
    }

    companion object {
        internal fun mount(slice: PartitionBlockSlice): ExtReadOnlyFileSystem {
            val sb = slice.readBytes(1024L, 256)
            if (readU16Le(sb, 56) != 0xEF53) throw IOException("Not an ext2/3/4 superblock.")

            val blocksLo = readU32Le(sb, 4)
            val freeLo = readU32Le(sb, 12)
            val logBlockSize = readU32Le(sb, 24).toInt().coerceIn(0, 6)
            val blockSize = 1024 shl logBlockSize
            val blocksPerGroup = readU32Le(sb, 32).coerceAtLeast(1L)
            val inodesPerGroup = readU32Le(sb, 40).coerceAtLeast(1L)
            val revLevel = readU32Le(sb, 76)
            val inodeSize = if (revLevel >= 1L) readU16Le(sb, 88).coerceAtLeast(128) else 128
            val featureCompat = readU32Le(sb, 92).toInt()
            val featureIncompat = readU32Le(sb, 96).toInt()
            val is64Bit = (featureIncompat and 0x80) != 0
            val groupDescSize = if (is64Bit) readU16Le(sb, 254).coerceAtLeast(64) else 32
            val fsType = when {
                (featureIncompat and 0x40) != 0 || is64Bit -> UserspaceFsType.EXT4
                (featureCompat and 0x04) != 0 -> UserspaceFsType.EXT3
                else -> UserspaceFsType.EXT2
            }
            val rawLabel = String(sb, 120, 16, Charsets.UTF_8).substringBefore('\u0000').trim()
            val label = rawLabel.ifBlank { "${fsType.label} USB" }

            return ExtReadOnlyFileSystem(
                slice = slice,
                fsType = fsType,
                blockSize = blockSize,
                blocksPerGroup = blocksPerGroup,
                inodesPerGroup = inodesPerGroup,
                inodeSize = inodeSize,
                groupDescSize = groupDescSize,
                totalBlocks = blocksLo,
                freeBlocks = freeLo,
                label = label
            )
        }
    }
}

// ============================================================================
// 5. VIRTUAL OTG SANDBOX FILESYSTEM (AI STUDIO EMULATOR / PREVIEW MODE)
// ============================================================================

/**
 * In-memory preview filesystem used ONLY when the user explicitly enables
 * "Virtual OTG Sandbox (Preview Mode)" to inspect NTFS, exFAT, and FAT32 pen-drive cards,
 * free/used space bars, compatibility summaries, and >4 GiB FAT32 warnings inside an emulator.
 */
class VirtualSandboxFileSystem(
    override val volumeInfo: UserspaceVolumeInfo,
    initialFiles: Map<String, Pair<ByteArray, Long>> // path -> (sampleBytes, virtualReportedSize)
) : UserspaceFileSystem {

    private data class VirtualNode(
        val path: String,
        val isDirectory: Boolean,
        val bytes: ByteArray,
        val reportedSize: Long,
        val lastModifiedMs: Long
    )

    private val nodes = LinkedHashMap<String, VirtualNode>()

    init {
        val now = System.currentTimeMillis()
        nodes["/"] = VirtualNode("/", true, ByteArray(0), 0L, now)
        for ((rawPath, payload) in initialFiles) {
            val norm = normalizePath(rawPath)
            ensureParentDirs(norm, now)
            nodes[norm] = VirtualNode(norm, false, payload.first, payload.second, now)
        }
    }

    private fun ensureParentDirs(path: String, now: Long) {
        val parts = path.trim('/').split('/').filter { it.isNotEmpty() }
        var acc = ""
        for (i in 0 until parts.size - 1) {
            acc += "/${parts[i]}"
            if (acc !in nodes) {
                nodes[acc] = VirtualNode(acc, true, ByteArray(0), 0L, now)
            }
        }
    }

    @Synchronized
    override fun listDirectory(path: String): List<UserspaceFsEntry> {
        val norm = normalizePath(path)
        return nodes.values.filter { node ->
            node.path != "/" && parentPathOf(node.path) == norm
        }.map { node ->
            UserspaceFsEntry(
                path = node.path,
                name = node.path.substringAfterLast('/'),
                isDirectory = node.isDirectory,
                sizeBytes = if (node.isDirectory) 0L else node.reportedSize,
                lastModifiedMs = node.lastModifiedMs,
                isReadOnly = volumeInfo.isReadOnly
            )
        }
    }

    @Synchronized
    override fun stat(path: String): UserspaceFsEntry? {
        val norm = normalizePath(path)
        val node = nodes[norm] ?: return null
        return UserspaceFsEntry(
            path = node.path,
            name = if (norm == "/") volumeInfo.volumeLabel else norm.substringAfterLast('/'),
            isDirectory = node.isDirectory,
            sizeBytes = if (node.isDirectory) 0L else node.reportedSize,
            lastModifiedMs = node.lastModifiedMs,
            isReadOnly = volumeInfo.isReadOnly
        )
    }

    @Synchronized
    override fun openInputStream(path: String): InputStream {
        val norm = normalizePath(path)
        val node = nodes[norm] ?: throw IOException("Virtual sandbox file not found: $norm")
        if (node.isDirectory) throw IOException("Cannot stream directory: $norm")
        return ByteArrayInputStream(node.bytes)
    }

    @Synchronized
    override fun createDirectory(parentPath: String, name: String): UserspaceFsEntry {
        if (volumeInfo.isReadOnly) {
            throw UnsupportedOperationException("${volumeInfo.fsType.label} Sandbox drive is Safe Read-Only.")
        }
        val target = joinPath(normalizePath(parentPath), name.trim())
        val now = System.currentTimeMillis()
        nodes[target] = VirtualNode(target, true, ByteArray(0), 0L, now)
        return UserspaceFsEntry(target, name.trim(), true, 0L, now, false)
    }

    @Synchronized
    override fun writeFile(
        parentPath: String,
        name: String,
        inputStream: InputStream,
        expectedSizeBytes: Long,
        onBytesWritten: (Long) -> Unit
    ): UserspaceFsEntry {
        if (volumeInfo.isReadOnly) {
            throw UnsupportedOperationException("${volumeInfo.fsType.label} Sandbox drive is Safe Read-Only.")
        }
        val limit = volumeInfo.maxSingleFileBytes
        if (limit != null && expectedSizeBytes > limit) {
            throw IOException("File exceeds FAT32 maximum single-file size (4 GiB - 1 byte). Use Split/Join.")
        }
        val out = ByteArrayOutputStream()
        val buf = ByteArray(65_536)
        var totalRead = 0L
        val maxRamRetainBytes = 8 * 1024 * 1024
        while (true) {
            val n = inputStream.read(buf)
            if (n <= 0) break
            totalRead += n
            if (limit != null && totalRead > limit) {
                throw IOException("File exceeds FAT32 maximum single-file size (4 GiB - 1 byte). Use Split/Join.")
            }
            val remainingRam = maxRamRetainBytes - out.size()
            if (remainingRam > 0) {
                out.write(buf, 0, minOf(n, remainingRam))
            }
            onBytesWritten(totalRead)
        }
        val target = joinPath(normalizePath(parentPath), name.trim())
        val now = System.currentTimeMillis()
        nodes[target] = VirtualNode(target, false, out.toByteArray(), totalRead, now)
        return UserspaceFsEntry(target, name.trim(), false, totalRead, now, false)
    }

    @Synchronized
    override fun rename(path: String, newName: String): Boolean {
        if (volumeInfo.isReadOnly) throw UnsupportedOperationException("Sandbox drive is Read-Only.")
        val norm = normalizePath(path)
        val node = nodes.remove(norm) ?: return false
        val newPath = joinPath(parentPathOf(norm), newName.trim())
        nodes[newPath] = node.copy(path = newPath)
        if (node.isDirectory) {
            val oldPrefix = "$norm/"
            val descendants = nodes.keys.filter { it.startsWith(oldPrefix) }.toList()
            for (childPath in descendants) {
                val child = nodes.remove(childPath) ?: continue
                val updatedPath = "$newPath/${childPath.removePrefix(oldPrefix)}"
                nodes[updatedPath] = child.copy(path = updatedPath)
            }
        }
        return true
    }

    @Synchronized
    override fun delete(path: String): Boolean {
        if (volumeInfo.isReadOnly) throw UnsupportedOperationException("Sandbox drive is Read-Only.")
        val norm = normalizePath(path)
        val removed = nodes.remove(norm) ?: return false
        if (removed.isDirectory) {
            val prefix = "$norm/"
            val descendants = nodes.keys.filter { it.startsWith(prefix) }.toList()
            for (childPath in descendants) {
                nodes.remove(childPath)
            }
        }
        return true
    }
}

// ============================================================================
// SHARED STREAMING & BINARY HELPERS (64 KiB BOUNDED MEMORY)
// ============================================================================

private class ClusterChainInputStream(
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

private class NtfsRunsInputStream(
    private val slice: PartitionBlockSlice,
    private val runs: List<NtfsReadOnlyFileSystem.NtfsDataRun>,
    private val clusterSizeBytes: Int,
    private val totalSizeBytes: Long
) : InputStream() {
    private var position = 0L

    override fun read(): Int {
        val one = ByteArray(1)
        val r = read(one, 0, 1)
        return if (r <= 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (position >= totalSizeBytes) return -1
        val toRead = minOf(len.toLong(), totalSizeBytes - position, 65_536L).toInt()
        if (toRead <= 0) return 0

        val targetVcn = position / clusterSizeBytes
        val offsetInCluster = (position % clusterSizeBytes).toInt()
        var accVcn = 0L
        for (run in runs) {
            if (targetVcn < accVcn + run.clusterCount) {
                val withinRun = targetVcn - accVcn
                val copy = minOf(toRead, clusterSizeBytes - offsetInCluster)
                if (run.lcn < 0L) {
                    b.fill(0, off, off + copy)
                } else {
                    val byteOff = (run.lcn + withinRun) * clusterSizeBytes + offsetInCluster
                    val chunk = slice.readBytes(byteOff, copy)
                    System.arraycopy(chunk, 0, b, off, copy)
                }
                position += copy
                return copy
            }
            accVcn += run.clusterCount
        }
        return -1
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

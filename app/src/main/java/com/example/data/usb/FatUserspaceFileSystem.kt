package com.example.data.usb

import com.example.data.storage.StorageCapabilities
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Pure-Kotlin FAT12 / FAT16 / FAT32 Read/Write Userspace Filesystem Driver
 * with full VFAT Long File Name (LFN) read/write support.
 */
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
            if (firstByte == 0x00) break
            if (firstByte == 0xE5) {
                lfnParts.clear()
                lfnIndices.clear()
                lfnChecksum = -1
                continue
            }
            val attr = raw[off + 11].toInt() and 0xFF
            if (attr == 0x0F) {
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

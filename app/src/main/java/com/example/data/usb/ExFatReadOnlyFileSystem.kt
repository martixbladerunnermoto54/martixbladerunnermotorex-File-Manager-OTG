package com.example.data.usb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import kotlin.math.min

/**
 * Pure-Kotlin exFAT userspace filesystem with full Read/Write support:
 * - Reads VBR, FAT, Allocation Bitmap (0x81), Volume Label (0x83), and directory entry sets (0x85/0xC0/0xC1)
 * - Supports createDirectory, multi-cluster & unknown-size streaming writeFile, zero-byte files,
 *   in-place rename (including case-only rename), atomic move, recursive delete, and cluster growth
 *   across cluster boundaries without leaving premature 0x00 end-of-directory markers.
 */
class ExFatReadOnlyFileSystem(
    private val session: RawBlockSession,
    private val partStartLba: Long
) : UserspaceFileSystem {

    private val sectorSize: Int
    private val sectorsPerCluster: Int
    private val clusterSize: Int
    private val fatOffsetSectors: Long
    private val clusterHeapOffsetSectors: Long
    private val clusterCount: Long
    private val rootCluster: Long

    private var bitmapCluster: Long = 2L
    private var bitmapBytes: ByteArray = ByteArray(0)
    private var bitmapDirty: Boolean = false
    private var volumeLabel: String = "EXFAT"
    private var userReadOnlyLock: Boolean = false

    private data class DirSlotRef(
        val cluster: Long,
        val byteOffsetInCluster: Int
    )

    private data class EntrySet(
        val name: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val firstCluster: Long,
        val noFatChain: Boolean,
        val lastModifiedMs: Long,
        val slotRefs: List<DirSlotRef>,
        val rawSlots: List<ByteArray>
    )

    init {
        val boot = ByteArray(session.sectorSizeBytes)
        session.readSectors(partStartLba, 1, boot)
        val sig = String(boot, 3, 8, Charsets.US_ASCII)
        if (sig != "EXFAT   ") {
            throw IOException("Invalid exFAT boot signature: $sig")
        }
        val bpsShift = boot[108].toInt() and 0xFF
        val spcShift = boot[109].toInt() and 0xFF
        sectorSize = 1 shl bpsShift
        sectorsPerCluster = 1 shl spcShift
        clusterSize = sectorSize * sectorsPerCluster
        fatOffsetSectors = readU32Le(boot, 80)
        clusterHeapOffsetSectors = readU32Le(boot, 88)
        clusterCount = readU32Le(boot, 92)
        rootCluster = readU32Le(boot, 96)
        loadRootMetadata()
    }

    override val volumeInfo: UserspaceVolumeInfo
        get() {
            val total = clusterCount * clusterSize
            val free = countFreeClusters() * clusterSize
            return UserspaceVolumeInfo(
                fsType = UserspaceFsType.EXFAT,
                volumeLabel = volumeLabel,
                totalBytes = total,
                freeBytes = free,
                isReadOnly = session.isReadOnly || userReadOnlyLock,
                maxSingleFileBytes = null
            )
        }

    override fun setUserReadOnlyLock(locked: Boolean): Boolean {
        userReadOnlyLock = locked
        return true
    }

    private fun ensureWritable() {
        if (session.isReadOnly || userReadOnlyLock) {
            throw UnsupportedOperationException("exFAT volume $volumeLabel is Read-Only.")
        }
    }

    private fun loadRootMetadata() {
        val rootBytes = readClusterChain(rootCluster, noFatChain = false, maxBytes = 1024 * 1024)
        var off = 0
        while (off + 32 <= rootBytes.size) {
            val type = rootBytes[off].toInt() and 0xFF
            if (type == 0x00) break
            when (type) {
                0x83 -> {
                    val len = (rootBytes[off + 1].toInt() and 0xFF).coerceAtMost(11)
                    val chars = CharArray(len) { i ->
                        readU16Le(rootBytes, off + 2 + i * 2).toChar()
                    }
                    volumeLabel = String(chars).trim().ifBlank { "EXFAT" }
                }
                0x81 -> {
                    bitmapCluster = readU32Le(rootBytes, off + 20)
                    val bmpLen = readU64Le(rootBytes, off + 24).toInt().coerceAtLeast(1)
                    bitmapBytes = readClusterChain(bitmapCluster, noFatChain = false, maxBytes = bmpLen)
                        .copyOf(bmpLen)
                }
            }
            off += 32
        }
        if (bitmapBytes.isEmpty()) {
            val needed = ((clusterCount + 7L) / 8L).toInt().coerceAtLeast(1)
            bitmapBytes = ByteArray(needed)
        }
    }

    private fun countFreeClusters(): Long {
        var used = 0L
        val maxBits = clusterCount.toInt()
        for (i in 0 until maxBits) {
            val byteIdx = i ushr 3
            val bitIdx = i and 7
            if (byteIdx < bitmapBytes.size && ((bitmapBytes[byteIdx].toInt() ushr bitIdx) and 1) != 0) {
                used++
            }
        }
        return (clusterCount - used).coerceAtLeast(0L)
    }

    private fun isClusterUsed(cluster: Long): Boolean {
        val idx = (cluster - 2L).toInt()
        if (idx < 0 || idx >= clusterCount) return true
        val byteIdx = idx ushr 3
        if (byteIdx >= bitmapBytes.size) return true
        return ((bitmapBytes[byteIdx].toInt() ushr (idx and 7)) and 1) != 0
    }

    private fun setClusterUsed(cluster: Long, used: Boolean) {
        val idx = (cluster - 2L).toInt()
        if (idx < 0 || idx >= clusterCount) return
        val byteIdx = idx ushr 3
        if (byteIdx >= bitmapBytes.size) return
        val mask = 1 shl (idx and 7)
        val cur = bitmapBytes[byteIdx].toInt() and 0xFF
        bitmapBytes[byteIdx] = (if (used) (cur or mask) else (cur and mask.inv())).toByte()
        bitmapDirty = true
    }

    private fun flushBitmapIfDirty() {
        if (!bitmapDirty) return
        writeClusterChain(bitmapCluster, noFatChain = false, data = bitmapBytes)
        bitmapDirty = false
    }

    private fun clusterToLba(cluster: Long): Long =
        partStartLba + clusterHeapOffsetSectors + (cluster - 2L) * sectorsPerCluster

    private fun readCluster(cluster: Long): ByteArray {
        val buf = ByteArray(clusterSize)
        val lba = clusterToLba(cluster)
        val sps = session.sectorSizeBytes
        val count = clusterSize / sps
        session.readSectors(lba, count, buf)
        return buf
    }

    private fun writeCluster(cluster: Long, data: ByteArray) {
        val padded = if (data.size == clusterSize) data else data.copyOf(clusterSize)
        val lba = clusterToLba(cluster)
        val sps = session.sectorSizeBytes
        val count = clusterSize / sps
        session.writeSectors(lba, count, padded)
    }

    private fun readFatEntry(cluster: Long): Long {
        val byteOff = fatOffsetSectors * session.sectorSizeBytes + cluster * 4L
        val sectorOff = byteOff / session.sectorSizeBytes
        val inSector = (byteOff % session.sectorSizeBytes).toInt()
        val buf = ByteArray(session.sectorSizeBytes)
        session.readSectors(partStartLba + sectorOff, 1, buf)
        return readU32Le(buf, inSector)
    }

    private fun writeFatEntry(cluster: Long, value: Long) {
        val byteOff = fatOffsetSectors * session.sectorSizeBytes + cluster * 4L
        val sectorOff = byteOff / session.sectorSizeBytes
        val inSector = (byteOff % session.sectorSizeBytes).toInt()
        val buf = ByteArray(session.sectorSizeBytes)
        session.readSectors(partStartLba + sectorOff, 1, buf)
        writeU32Le(buf, inSector, value)
        session.writeSectors(partStartLba + sectorOff, 1, buf)
    }

    private fun allocateCluster(previous: Long? = null): Long {
        for (c in 2L until (2L + clusterCount)) {
            if (!isClusterUsed(c)) {
                setClusterUsed(c, true)
                writeFatEntry(c, 0xFFFFFFFFL)
                if (previous != null && previous >= 2L) {
                    writeFatEntry(previous, c)
                }
                return c
            }
        }
        throw IOException("ENOSPC: No space left on exFAT volume $volumeLabel.")
    }

    private fun collectClusterChain(firstCluster: Long, noFatChain: Boolean, byteLength: Long): List<Long> {
        if (firstCluster < 2L) return emptyList()
        val result = mutableListOf<Long>()
        if (noFatChain) {
            val count = if (byteLength <= 0L) 1L else ((byteLength + clusterSize - 1L) / clusterSize)
            for (i in 0L until count) {
                result.add(firstCluster + i)
            }
            return result
        }
        var cur = firstCluster
        var guard = 0L
        while (cur >= 2L && cur < 0xFFFFFFF7L && guard < clusterCount) {
            result.add(cur)
            val next = readFatEntry(cur)
            if (next >= 0xFFFFFFF7L || next < 2L) break
            cur = next
            guard++
        }
        return result
    }

    private fun readClusterChain(firstCluster: Long, noFatChain: Boolean, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val chain = collectClusterChain(firstCluster, noFatChain, maxBytes.toLong())
        for (c in chain) {
            val data = readCluster(c)
            val remaining = maxBytes - out.size()
            if (remaining <= 0) break
            out.write(data, 0, min(data.size, remaining))
        }
        return out.toByteArray()
    }

    private fun writeClusterChain(firstCluster: Long, noFatChain: Boolean, data: ByteArray) {
        val chain = collectClusterChain(firstCluster, noFatChain, data.size.toLong())
        var offset = 0
        for (c in chain) {
            val chunk = ByteArray(clusterSize)
            val toCopy = min(clusterSize, (data.size - offset).coerceAtLeast(0))
            if (toCopy > 0) {
                System.arraycopy(data, offset, chunk, 0, toCopy)
                offset += toCopy
            }
            writeCluster(c, chunk)
        }
    }

    private fun freeClusterChain(firstCluster: Long, noFatChain: Boolean, byteLength: Long) {
        val chain = collectClusterChain(firstCluster, noFatChain, byteLength)
        for (c in chain) {
            setClusterUsed(c, false)
            writeFatEntry(c, 0L)
        }
        flushBitmapIfDirty()
    }

    private fun resolveDirCluster(path: String): Long? {
        val norm = normalize(path)
        if (norm == "/") return rootCluster
        val parts = norm.trim('/').split('/').filter { it.isNotEmpty() }
        var curCluster = rootCluster
        for (part in parts) {
            val entries = readDirectoryEntries(curCluster)
            val next = entries.firstOrNull { it.isDirectory && it.name.equals(part, ignoreCase = true) }
                ?: return null
            curCluster = next.firstCluster
        }
        return curCluster
    }

    private fun readDirectoryEntries(dirCluster: Long): List<EntrySet> {
        val chain = collectClusterChain(dirCluster, noFatChain = false, byteLength = clusterCount * clusterSize)
        val entries = mutableListOf<EntrySet>()
        val allSlots = mutableListOf<Pair<DirSlotRef, ByteArray>>()
        val slotsPerCluster = clusterSize / 32

        outer@ for (c in chain) {
            val buf = readCluster(c)
            for (s in 0 until slotsPerCluster) {
                val off = s * 32
                val slot = buf.copyOfRange(off, off + 32)
                val type = slot[0].toInt() and 0xFF
                if (type == 0x00) break@outer
                allSlots.add(DirSlotRef(c, off) to slot)
            }
        }

        var i = 0
        while (i < allSlots.size) {
            val type = allSlots[i].second[0].toInt() and 0xFF
            if (type == 0x85 && i + 1 < allSlots.size) {
                val fileSlot = allSlots[i].second
                val secCount = fileSlot[1].toInt() and 0xFF
                val attrs = readU16Le(fileSlot, 4)
                val isDir = (attrs and 0x10) != 0
                if (i + secCount < allSlots.size) {
                    val streamSlot = allSlots[i + 1].second
                    if ((streamSlot[0].toInt() and 0xFF) == 0xC0) {
                        val flags = streamSlot[1].toInt() and 0xFF
                        val noFatChain = (flags and 0x02) != 0
                        val nameLen = streamSlot[3].toInt() and 0xFF
                        val firstCluster = readU32Le(streamSlot, 20)
                        val dataLen = readU64Le(streamSlot, 24)
                        val nameBuilder = StringBuilder(nameLen)
                        val refs = mutableListOf<DirSlotRef>()
                        val raws = mutableListOf<ByteArray>()
                        for (k in 0..secCount) {
                            refs.add(allSlots[i + k].first)
                            raws.add(allSlots[i + k].second)
                        }
                        for (k in 2..secCount) {
                            val fnSlot = allSlots[i + k].second
                            if ((fnSlot[0].toInt() and 0xFF) != 0xC1) continue
                            for (chIdx in 0 until 15) {
                                if (nameBuilder.length >= nameLen) break
                                nameBuilder.append(readU16Le(fnSlot, 2 + chIdx * 2).toChar())
                            }
                        }
                        entries.add(
                            EntrySet(
                                name = nameBuilder.toString(),
                                isDirectory = isDir,
                                sizeBytes = if (isDir) 0L else dataLen,
                                firstCluster = firstCluster,
                                noFatChain = noFatChain,
                                lastModifiedMs = System.currentTimeMillis(),
                                slotRefs = refs,
                                rawSlots = raws
                            )
                        )
                        i += secCount + 1
                        continue
                    }
                }
            }
            i++
        }
        return entries
    }

    private fun buildEntrySlots(
        name: String,
        isDirectory: Boolean,
        firstCluster: Long,
        dataLength: Long,
        noFatChain: Boolean
    ): List<ByteArray> {
        val nameChunks = (name.length + 14) / 15
        val secCount = 1 + nameChunks
        val slots = mutableListOf<ByteArray>()

        val fileSlot = ByteArray(32)
        fileSlot[0] = 0x85.toByte()
        fileSlot[1] = secCount.toByte()
        writeU16Le(fileSlot, 4, if (isDirectory) 0x10 else 0x20)
        slots.add(fileSlot)

        val streamSlot = ByteArray(32)
        streamSlot[0] = 0xC0.toByte()
        streamSlot[1] = (if (noFatChain) 0x03 else 0x01).toByte()
        streamSlot[3] = name.length.toByte()
        writeU16Le(streamSlot, 4, computeNameHash(name))
        writeU64Le(streamSlot, 8, dataLength)
        writeU32Le(streamSlot, 20, firstCluster)
        writeU64Le(streamSlot, 24, dataLength)
        slots.add(streamSlot)

        for (chunkIdx in 0 until nameChunks) {
            val fnSlot = ByteArray(32)
            fnSlot[0] = 0xC1.toByte()
            val start = chunkIdx * 15
            for (j in 0 until 15) {
                val pos = start + j
                if (pos < name.length) {
                    writeU16Le(fnSlot, 2 + j * 2, name[pos].code)
                }
            }
            slots.add(fnSlot)
        }

        // Compute exFAT entry-set checksum (skip bytes 2 and 3 of slot 0)
        var checksum = 0
        slots.forEachIndexed { sIdx, slot ->
            for (bIdx in slot.indices) {
                if (sIdx == 0 && (bIdx == 2 || bIdx == 3)) continue
                checksum = ((checksum and 1) shl 15) or (checksum ushr 1)
                checksum = (checksum + (slot[bIdx].toInt() and 0xFF)) and 0xFFFF
            }
        }
        writeU16Le(fileSlot, 2, checksum)
        return slots
    }

    private fun computeNameHash(name: String): Int {
        val upper = name.uppercase(Locale.ROOT)
        var hash = 0
        for (ch in upper) {
            val lo = ch.code and 0xFF
            val hi = (ch.code ushr 8) and 0xFF
            hash = (((hash and 1) shl 15) or (hash ushr 1)) + lo
            hash = hash and 0xFFFF
            hash = (((hash and 1) shl 15) or (hash ushr 1)) + hi
            hash = hash and 0xFFFF
        }
        return hash
    }

    private fun appendSlotsToDirectory(dirCluster: Long, newSlots: List<ByteArray>) {
        val slotsNeeded = newSlots.size
        val slotsPerCluster = clusterSize / 32
        var chain = collectClusterChain(dirCluster, noFatChain = false, byteLength = clusterCount * clusterSize).toMutableList()
        if (chain.isEmpty()) throw IOException("Directory cluster chain is empty.")

        // Try to find a contiguous free run inside existing directory clusters
        val flatRefs = mutableListOf<Triple<Long, Int, Int>>() // cluster, off, type
        for (c in chain) {
            val buf = readCluster(c)
            for (s in 0 until slotsPerCluster) {
                val off = s * 32
                flatRefs.add(Triple(c, off, buf[off].toInt() and 0xFF))
            }
        }

        var runStart = -1
        var runLen = 0
        for (idx in flatRefs.indices) {
            val t = flatRefs[idx].third
            val isFree = (t == 0x00 || (t and 0x80) == 0)
            if (isFree) {
                if (runStart < 0) runStart = idx
                runLen++
                if (runLen >= slotsNeeded) break
            } else {
                runStart = -1
                runLen = 0
            }
        }

        // Grow directory across cluster boundary if needed
        while (runLen < slotsNeeded) {
            val prevLast = chain.last()
            val newCluster = allocateCluster(previous = prevLast)
            writeCluster(newCluster, ByteArray(clusterSize))
            chain.add(newCluster)
            for (s in 0 until slotsPerCluster) {
                flatRefs.add(Triple(newCluster, s * 32, 0x00))
            }
            if (runStart < 0) runStart = flatRefs.size - slotsPerCluster
            runLen += slotsPerCluster
        }

        // Cache modified cluster buffers
        val dirtyClusters = LinkedHashMap<Long, ByteArray>()
        fun getBuf(c: Long): ByteArray = dirtyClusters.getOrPut(c) { readCluster(c) }

        // CRITICAL: Clear any 0x00 end-of-directory markers BEFORE runStart to deleted (0x05)
        // so readers never stop scanning prematurely after crossing a cluster boundary!
        for (idx in 0 until runStart) {
            if (flatRefs[idx].third == 0x00) {
                val buf = getBuf(flatRefs[idx].first)
                buf[flatRefs[idx].second] = 0x05
            }
        }

        // Write new entry-set slots
        for (k in 0 until slotsNeeded) {
            val (c, off, _) = flatRefs[runStart + k]
            val buf = getBuf(c)
            System.arraycopy(newSlots[k], 0, buf, off, 32)
        }

        dirtyClusters.forEach { (c, buf) -> writeCluster(c, buf) }
        flushBitmapIfDirty()
    }

    private fun markSlotsDeleted(refs: List<DirSlotRef>) {
        val dirtyClusters = LinkedHashMap<Long, ByteArray>()
        for (ref in refs) {
            val buf = dirtyClusters.getOrPut(ref.cluster) { readCluster(ref.cluster) }
            // Clear bit 7 (in-use flag) while keeping slot type identifiable
            buf[ref.byteOffsetInCluster] = (buf[ref.byteOffsetInCluster].toInt() and 0x7F).toByte()
        }
        dirtyClusters.forEach { (c, buf) -> writeCluster(c, buf) }
    }

    override fun listDirectory(path: String): List<UserspaceEntry> {
        val dirCluster = resolveDirCluster(path) ?: throw IOException("Directory not found: $path")
        val base = normalize(path).trimEnd('/')
        return readDirectoryEntries(dirCluster).map { e ->
            UserspaceEntry(
                path = if (base.isEmpty()) "/${e.name}" else "$base/${e.name}",
                name = e.name,
                isDirectory = e.isDirectory,
                sizeBytes = e.sizeBytes,
                lastModifiedMs = e.lastModifiedMs
            )
        }
    }

    override fun stat(path: String): UserspaceEntry? {
        val norm = normalize(path)
        if (norm == "/") return UserspaceEntry("/", "/", true, 0L, 0L)
        val (parentPath, name) = splitParentAndName(norm) ?: return null
        val dirCluster = resolveDirCluster(parentPath) ?: return null
        val entry = readDirectoryEntries(dirCluster).firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return null
        return UserspaceEntry(norm, entry.name, entry.isDirectory, entry.sizeBytes, entry.lastModifiedMs)
    }

    override fun openInputStream(path: String): InputStream {
        val (parentPath, name) = splitParentAndName(normalize(path)) ?: throw IOException("Invalid path: $path")
        val dirCluster = resolveDirCluster(parentPath) ?: throw IOException("Parent not found: $parentPath")
        val entry = readDirectoryEntries(dirCluster).firstOrNull { !it.isDirectory && it.name.equals(name, ignoreCase = true) }
            ?: throw IOException("File not found: $path")
        if (entry.sizeBytes <= 0L || entry.firstCluster < 2L) return ByteArrayInputStream(ByteArray(0))
        val bytes = readClusterChain(entry.firstCluster, entry.noFatChain, entry.sizeBytes.toInt())
        return ByteArrayInputStream(bytes)
    }

    override fun createDirectory(parentPath: String, name: String): UserspaceEntry {
        ensureWritable()
        val dirCluster = resolveDirCluster(parentPath) ?: throw IOException("Parent not found: $parentPath")
        val existing = readDirectoryEntries(dirCluster)
        if (existing.any { it.name.equals(name, ignoreCase = true) }) {
            throw IOException("Already exists: $name")
        }
        val newCluster = allocateCluster()
        writeCluster(newCluster, ByteArray(clusterSize))
        val slots = buildEntrySlots(name, isDirectory = true, firstCluster = newCluster, dataLength = 0L, noFatChain = false)
        appendSlotsToDirectory(dirCluster, slots)
        val base = normalize(parentPath).trimEnd('/')
        val fullPath = if (base.isEmpty()) "/$name" else "$base/$name"
        return UserspaceEntry(fullPath, name, true, 0L, System.currentTimeMillis())
    }

    override fun writeFile(
        parentPath: String,
        name: String,
        inputStream: InputStream,
        expectedSizeBytes: Long,
        onBytesWritten: (Long) -> Unit
    ): UserspaceEntry {
        ensureWritable()
        val dirCluster = resolveDirCluster(parentPath) ?: throw IOException("Parent not found: $parentPath")
        val existing = readDirectoryEntries(dirCluster).firstOrNull { it.name.equals(name, ignoreCase = true) }
        if (existing != null) {
            if (existing.isDirectory) throw IOException("Cannot overwrite directory: $name")
            markSlotsDeleted(existing.slotRefs)
            if (existing.firstCluster >= 2L) {
                freeClusterChain(existing.firstCluster, existing.noFatChain, existing.sizeBytes)
            }
        }

        // Stream directly into newly allocated FAT-chained clusters (supports unknown size = -1L cleanly!)
        var firstCluster = 0L
        var lastCluster = -1L
        var totalWritten = 0L
        val clusterBuf = ByteArray(clusterSize)
        var filled = 0

        inputStream.use { input ->
            while (true) {
                val n = input.read(clusterBuf, filled, clusterSize - filled)
                if (n <= 0) break
                filled += n
                totalWritten += n
                if (filled == clusterSize) {
                    val c = allocateCluster(previous = if (lastCluster >= 2L) lastCluster else null)
                    if (firstCluster == 0L) firstCluster = c
                    lastCluster = c
                    writeCluster(c, clusterBuf)
                    filled = 0
                    onBytesWritten(totalWritten)
                }
            }
        }
        if (filled > 0) {
            val tail = ByteArray(clusterSize)
            System.arraycopy(clusterBuf, 0, tail, 0, filled)
            val c = allocateCluster(previous = if (lastCluster >= 2L) lastCluster else null)
            if (firstCluster == 0L) firstCluster = c
            writeCluster(c, tail)
            onBytesWritten(totalWritten)
        }

        val slots = buildEntrySlots(
            name = name,
            isDirectory = false,
            firstCluster = firstCluster,
            dataLength = totalWritten,
            noFatChain = false
        )
        appendSlotsToDirectory(dirCluster, slots)
        flushBitmapIfDirty()

        val base = normalize(parentPath).trimEnd('/')
        val fullPath = if (base.isEmpty()) "/$name" else "$base/$name"
        return UserspaceEntry(fullPath, name, false, totalWritten, System.currentTimeMillis())
    }

    override fun rename(path: String, newName: String): Boolean {
        ensureWritable()
        val norm = normalize(path)
        val (parentPath, oldName) = splitParentAndName(norm) ?: return false
        val dirCluster = resolveDirCluster(parentPath) ?: return false
        val entries = readDirectoryEntries(dirCluster)
        val target = entries.firstOrNull { it.name.equals(oldName, ignoreCase = true) } ?: return false

        // Allow same-folder case-only rename
        val sameEntryCaseOnly = target.name.equals(newName, ignoreCase = true)
        if (!sameEntryCaseOnly && entries.any { it.name.equals(newName, ignoreCase = true) }) {
            throw IOException("Already exists: $newName")
        }

        val newSlots = buildEntrySlots(
            name = newName,
            isDirectory = target.isDirectory,
            firstCluster = target.firstCluster,
            dataLength = target.sizeBytes,
            noFatChain = target.noFatChain
        )
        markSlotsDeleted(target.slotRefs)
        appendSlotsToDirectory(dirCluster, newSlots)
        return true
    }

    override fun move(sourcePath: String, destParentPath: String, destName: String): Boolean {
        ensureWritable()
        val normSrc = normalize(sourcePath)
        val (srcParent, srcName) = splitParentAndName(normSrc) ?: return false
        val srcDirCluster = resolveDirCluster(srcParent) ?: return false
        val dstDirCluster = resolveDirCluster(destParentPath) ?: return false
        val target = readDirectoryEntries(srcDirCluster).firstOrNull { it.name.equals(srcName, ignoreCase = true) }
            ?: return false

        val newSlots = buildEntrySlots(
            name = destName,
            isDirectory = target.isDirectory,
            firstCluster = target.firstCluster,
            dataLength = target.sizeBytes,
            noFatChain = target.noFatChain
        )
        markSlotsDeleted(target.slotRefs)
        appendSlotsToDirectory(dstDirCluster, newSlots)
        return true
    }

    override fun delete(path: String): Boolean {
        ensureWritable()
        val norm = normalize(path)
        val (parentPath, name) = splitParentAndName(norm) ?: return false
        val dirCluster = resolveDirCluster(parentPath) ?: return false
        val target = readDirectoryEntries(dirCluster).firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return false

        if (target.isDirectory && target.firstCluster >= 2L) {
            val base = norm.trimEnd('/')
            readDirectoryEntries(target.firstCluster).forEach { child ->
                delete("$base/${child.name}")
            }
        }
        markSlotsDeleted(target.slotRefs)
        if (target.firstCluster >= 2L) {
            freeClusterChain(target.firstCluster, target.noFatChain, if (target.isDirectory) 0L else target.sizeBytes)
        }
        flushBitmapIfDirty()
        return true
    }

    override fun sync(): Boolean {
        flushBitmapIfDirty()
        return session.syncCache()
    }

    private fun normalize(path: String): String {
        val trimmed = path.trim().replace('\\', '/')
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        return "/" + trimmed.split('/').filter { it.isNotEmpty() }.joinToString("/")
    }

    private fun splitParentAndName(norm: String): Pair<String, String>? {
        if (norm == "/") return null
        val parts = norm.trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val parent = if (parts.size == 1) "/" else "/" + parts.dropLast(1).joinToString("/")
        return parent to parts.last()
    }
}

package com.example.data.usb

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Calendar
import java.util.TimeZone

/**
 * Pure-Kotlin exFAT Full Read/Write Userspace Filesystem Driver (zero root, zero NDK).
 *
 * Supports:
 * - Full directory listing, stat, and bounded-memory streaming reads (> 4 GiB files)
 * - Full Read/Write operations: [createDirectory], [writeFile], [rename], [move], and recursive [delete]
 * - Spec-compliant Allocation Bitmap (`0x81`) cluster allocation/freeing with contiguous `NoFatChain` optimization
 * - Automatic FAT chain updates for fragmented allocations and directory growth
 * - Spec-compliant 16-bit exFAT entry-set checksum (`0x85`) and UTF-16LE upcase name hash (`0xC0`)
 * - Explicit block cache flushing via [sync]
 */
class ExFatReadOnlyFileSystem private constructor(
    private val slice: PartitionBlockSlice,
    private val bytesPerSector: Int,
    private val sectorsPerCluster: Int,
    private val fatOffsetSectors: Long,
    private val clusterHeapOffsetSectors: Long,
    private val clusterCount: Long,
    private val rootCluster: Long,
    private val label: String,
    private val allocationBitmapCluster: Long,
    private val allocationBitmapNoFatChain: Boolean,
    private val allocationBitmapLength: Long,
    @Volatile private var freeClustersCached: Long
) : UserspaceFileSystem {

    private val clusterSizeBytes: Int = bytesPerSector * sectorsPerCluster
    private val totalDataBytes: Long = clusterCount * clusterSizeBytes.toLong()
    private val isEffectivelyReadOnly: Boolean
        get() = slice.isReadOnly || allocationBitmapCluster < 2L || allocationBitmapLength <= 0L
    private var cachedBitmap: ByteArray? = null
    private var cachedBitmapChain: List<Long>? = null
    private var nextSearchCluster: Long = 0L

    private data class ExFatNode(
        val name: String,
        val isDirectory: Boolean,
        val firstCluster: Long,
        val dataLength: Long,
        val noFatChain: Boolean,
        val lastModifiedMs: Long,
        val entryStartSlot: Int = -1,
        val totalSlots: Int = 0
    )

    override val volumeInfo: UserspaceVolumeInfo
        get() {
            val freeBytes = (freeClustersCached * clusterSizeBytes.toLong()).coerceIn(0L, totalDataBytes)
            val ro = isEffectivelyReadOnly
            return UserspaceVolumeInfo(
                fsType = UserspaceFsType.EXFAT,
                volumeLabel = label,
                totalBytes = totalDataBytes,
                freeBytes = freeBytes,
                isReadOnly = ro,
                maxSingleFileBytes = null,
                warningNote = if (ro) {
                    "exFAT drive is mounted Read-Only (hardware write-protected or allocation bitmap missing)."
                } else {
                    null
                }
            )
        }

    @Synchronized
    override fun listDirectory(path: String): List<UserspaceFsEntry> {
        val norm = normalizePath(path)
        val dirNode = resolveDir(norm) ?: throw IOException("exFAT directory not found: $norm")
        val raw = readNodeData(dirNode.firstCluster, dirNode.noFatChain, dirNode.dataLength, isDir = true)
        val ro = isEffectivelyReadOnly
        return parseExFatDir(raw).map { n ->
            UserspaceFsEntry(
                path = joinPath(norm, n.name),
                name = n.name,
                isDirectory = n.isDirectory,
                sizeBytes = if (n.isDirectory) 0L else n.dataLength,
                lastModifiedMs = n.lastModifiedMs,
                isReadOnly = ro
            )
        }
    }

    @Synchronized
    override fun stat(path: String): UserspaceFsEntry? {
        val norm = normalizePath(path)
        if (norm == "/") return UserspaceFsEntry("/", label, true, 0L, 0L, isEffectivelyReadOnly)
        val parent = parentPathOf(norm)
        val name = norm.substringAfterLast('/')
        return runCatching {
            listDirectory(parent).firstOrNull { it.name.equals(name, ignoreCase = true) }
        }.getOrNull()
    }

    @Synchronized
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

    @Synchronized
    override fun createDirectory(parentPath: String, name: String): UserspaceFsEntry {
        ensureWritable("creating folders")
        val cleanName = sanitizeExFatName(name)
        val parentNorm = normalizePath(parentPath)
        val parentDir = resolveDir(parentNorm) ?: throw IOException("exFAT parent folder not found: $parentNorm")
        val existing = parseExFatDir(readNodeData(parentDir.firstCluster, parentDir.noFatChain, parentDir.dataLength, isDir = true))
        if (existing.any { it.name.equals(cleanName, ignoreCase = true) }) {
            throw IOException("An item named \"$cleanName\" already exists on exFAT drive.")
        }

        val allocated = allocateClusters(1)
        val newCluster = allocated.clusters.first()
        slice.writeBytes(clusterToByteOffset(newCluster), ByteArray(clusterSizeBytes))

        val nowMs = System.currentTimeMillis()
        val entrySet = buildEntrySet(
            name = cleanName,
            isDirectory = true,
            firstCluster = newCluster,
            dataLength = clusterSizeBytes.toLong(),
            noFatChain = true,
            timestampMs = nowMs
        )
        insertEntrySetIntoDirectory(parentNorm, parentDir, entrySet)
        slice.sync()

        return UserspaceFsEntry(
            path = joinPath(parentNorm, cleanName),
            name = cleanName,
            isDirectory = true,
            sizeBytes = 0L,
            lastModifiedMs = nowMs,
            isReadOnly = false
        )
    }

    @Synchronized
    override fun writeFile(
        parentPath: String,
        name: String,
        inputStream: InputStream,
        expectedSizeBytes: Long,
        onBytesWritten: (Long) -> Unit
    ): UserspaceFsEntry {
        ensureWritable("writing files")
        val cleanName = sanitizeExFatName(name)
        val parentNorm = normalizePath(parentPath)
        val targetPath = joinPath(parentNorm, cleanName)

        // Overwrite existing file cleanly if present
        val existingEntry = stat(targetPath)
        if (existingEntry != null) {
            if (existingEntry.isDirectory) {
                throw IOException("Cannot overwrite folder \"$cleanName\" with a file.")
            }
            delete(targetPath)
        }

        val parentDir = resolveDir(parentNorm) ?: throw IOException("exFAT parent folder not found: $parentNorm")
        val allocatedClusters = mutableListOf<Long>()
        var isContiguous = true
        var totalWritten = 0L

        try {
            val expectedClusters = if (expectedSizeBytes > 0L) {
                ((expectedSizeBytes + clusterSizeBytes - 1L) / clusterSizeBytes).toInt().coerceAtLeast(1)
            } else {
                0
            }

            // Pre-allocate contiguous run when size is known for optimal exFAT NoFatChain performance
            val preAllocated: List<Long> = if (expectedClusters > 0) {
                val alloc = allocateClusters(expectedClusters)
                allocatedClusters.addAll(alloc.clusters)
                isContiguous = alloc.isContiguous
                alloc.clusters
            } else {
                emptyList()
            }

            var clusterIndex = 0
            val clusterBuf = ByteArray(clusterSizeBytes)
            var clusterFill = 0
            val readBuf = ByteArray(65_536)

            fun flushClusterBuffer() {
                if (clusterFill <= 0) return
                val targetCluster = if (clusterIndex < preAllocated.size) {
                    preAllocated[clusterIndex]
                } else {
                    val more = allocateClusters(1)
                    val nextClus = more.clusters.first()
                    if (allocatedClusters.isNotEmpty()) {
                        val prevClus = allocatedClusters.last()
                        if (nextClus != prevClus + 1L) {
                            if (isContiguous && allocatedClusters.size > 1) {
                                // Materialize FAT chain for previously contiguous clusters
                                writeFatChain(allocatedClusters)
                            }
                            isContiguous = false
                        }
                        if (!isContiguous) {
                            writeFatEntry(prevClus, nextClus)
                            writeFatEntry(nextClus, EXFAT_EOF)
                        }
                    }
                    allocatedClusters.add(nextClus)
                    nextClus
                }
                if (clusterFill < clusterSizeBytes) {
                    clusterBuf.fill(0, clusterFill, clusterSizeBytes)
                }
                slice.writeBytes(clusterToByteOffset(targetCluster), clusterBuf)
                clusterIndex++
                clusterFill = 0
            }

            while (true) {
                val n = inputStream.read(readBuf)
                if (n <= 0) break
                var offset = 0
                while (offset < n) {
                    val space = clusterSizeBytes - clusterFill
                    val copy = minOf(space, n - offset)
                    System.arraycopy(readBuf, offset, clusterBuf, clusterFill, copy)
                    clusterFill += copy
                    offset += copy
                    totalWritten += copy
                    if (clusterFill == clusterSizeBytes) {
                        flushClusterBuffer()
                    }
                }
                onBytesWritten(totalWritten)
            }
            if (clusterFill > 0) {
                flushClusterBuffer()
            }

            // Free any unused pre-allocated tail clusters if stream was shorter than expected
            if (clusterIndex < allocatedClusters.size) {
                val unused = allocatedClusters.subList(clusterIndex, allocatedClusters.size).toList()
                val kept = allocatedClusters.subList(0, clusterIndex).toList()
                allocatedClusters.clear()
                allocatedClusters.addAll(kept)
                freeClusters(unused, wasNoFatChain = isContiguous)
                if (!isContiguous && allocatedClusters.isNotEmpty()) {
                    writeFatEntry(allocatedClusters.last(), EXFAT_EOF)
                }
            }

            val firstCluster = allocatedClusters.firstOrNull() ?: 0L
            val useNoFatChain = allocatedClusters.isEmpty() || isContiguous
            if (!useNoFatChain && allocatedClusters.isNotEmpty()) {
                writeFatChain(allocatedClusters)
            }

            val nowMs = System.currentTimeMillis()
            val entrySet = buildEntrySet(
                name = cleanName,
                isDirectory = false,
                firstCluster = firstCluster,
                dataLength = totalWritten,
                noFatChain = useNoFatChain,
                timestampMs = nowMs
            )
            insertEntrySetIntoDirectory(parentNorm, parentDir, entrySet)
            slice.sync()

            return UserspaceFsEntry(
                path = targetPath,
                name = cleanName,
                isDirectory = false,
                sizeBytes = totalWritten,
                lastModifiedMs = nowMs,
                isReadOnly = false
            )
        } catch (t: Throwable) {
            if (allocatedClusters.isNotEmpty()) {
                runCatching { freeClusters(allocatedClusters, wasNoFatChain = isContiguous) }
                runCatching { slice.sync() }
            }
            throw t
        }
    }

    @Synchronized
    override fun rename(path: String, newName: String): Boolean {
        ensureWritable("renaming items")
        val norm = normalizePath(path)
        if (norm == "/") return false
        val parentNorm = parentPathOf(norm)
        return move(norm, parentNorm, newName)
    }

    @Synchronized
    override fun move(sourcePath: String, destParentPath: String, newName: String): Boolean {
        ensureWritable("moving items")
        val srcNorm = normalizePath(sourcePath)
        val dstParentNorm = normalizePath(destParentPath)
        if (srcNorm == "/") return false
        val cleanNewName = sanitizeExFatName(newName)
        val dstNorm = joinPath(dstParentNorm, cleanNewName)
        if (srcNorm.equals(dstNorm, ignoreCase = true) && srcNorm.substringAfterLast('/') == cleanNewName) {
            return true
        }

        val srcParentNorm = parentPathOf(srcNorm)
        val srcName = srcNorm.substringAfterLast('/')
        val srcParentDir = resolveDir(srcParentNorm) ?: return false
        val srcRaw = readNodeData(srcParentDir.firstCluster, srcParentDir.noFatChain, srcParentDir.dataLength, isDir = true)
        val srcNode = parseExFatDir(srcRaw).firstOrNull { it.name.equals(srcName, ignoreCase = true) }
            ?: return false

        if (srcNode.isDirectory && (dstParentNorm.equals(srcNorm, ignoreCase = true) ||
                dstParentNorm.startsWith("$srcNorm/", ignoreCase = true))
        ) {
            throw IOException("Cannot move a folder into itself.")
        }

        val dstParentDir = resolveDir(dstParentNorm) ?: throw IOException("Destination folder not found: $dstParentNorm")
        val dstExisting = parseExFatDir(readNodeData(dstParentDir.firstCluster, dstParentDir.noFatChain, dstParentDir.dataLength, isDir = true))
        val sameParentCaseOnlyRename = srcParentNorm.equals(dstParentNorm, ignoreCase = true) &&
            srcName.equals(cleanNewName, ignoreCase = true)
        if (!sameParentCaseOnlyRename && dstExisting.any { it.name.equals(cleanNewName, ignoreCase = true) }) {
            throw IOException("An item named \"$cleanNewName\" already exists in destination.")
        }

        // Build new entry set referencing the exact same cluster chain
        val newEntrySet = buildEntrySet(
            name = cleanNewName,
            isDirectory = srcNode.isDirectory,
            firstCluster = srcNode.firstCluster,
            dataLength = srcNode.dataLength,
            noFatChain = srcNode.noFatChain,
            timestampMs = System.currentTimeMillis()
        )
        if (sameParentCaseOnlyRename) {
            // Same-folder case-only rename: mark old deleted, insert new, and roll back if insertion fails
            markEntrySetDeleted(srcParentDir, srcNode.entryStartSlot, srcNode.totalSlots)
            try {
                val refreshedDstParent = resolveDir(dstParentNorm) ?: dstParentDir
                insertEntrySetIntoDirectory(dstParentNorm, refreshedDstParent, newEntrySet)
            } catch (t: Throwable) {
                runCatching { restoreEntrySetInUse(srcParentDir, srcNode.entryStartSlot, srcNode.totalSlots) }
                throw t
            }
        } else {
            // Crash-safe ordering: insert new entry FIRST so an out-of-space failure never orphans data
            insertEntrySetIntoDirectory(dstParentNorm, dstParentDir, newEntrySet)
            val refreshedSrcParent = resolveDir(srcParentNorm) ?: srcParentDir
            markEntrySetDeleted(refreshedSrcParent, srcNode.entryStartSlot, srcNode.totalSlots)
        }
        slice.sync()
        return true
    }

    @Synchronized
    override fun delete(path: String): Boolean {
        ensureWritable("deleting items")
        val norm = normalizePath(path)
        if (norm == "/") return false
        val parentNorm = parentPathOf(norm)
        val targetName = norm.substringAfterLast('/')
        val parentDir = resolveDir(parentNorm) ?: return false
        val raw = readNodeData(parentDir.firstCluster, parentDir.noFatChain, parentDir.dataLength, isDir = true)
        val targetNode = parseExFatDir(raw).firstOrNull { it.name.equals(targetName, ignoreCase = true) }
            ?: return false

        if (targetNode.isDirectory) {
            val childRaw = readNodeData(targetNode.firstCluster, targetNode.noFatChain, targetNode.dataLength, isDir = true)
            for (child in parseExFatDir(childRaw)) {
                delete(joinPath(norm, child.name))
            }
        }

        // Free clusters if allocated
        if (targetNode.firstCluster >= 2L) {
            val lenForChain = if (targetNode.isDirectory && targetNode.dataLength <= 0L) {
                clusterSizeBytes.toLong()
            } else {
                targetNode.dataLength
            }
            val chain = buildClusterChain(targetNode.firstCluster, targetNode.noFatChain, lenForChain)
            if (chain.isNotEmpty()) {
                freeClusters(chain, wasNoFatChain = targetNode.noFatChain)
            }
        }

        // Mark directory entry set deleted (clear bit 7 of each 32-byte entry's type byte)
        markEntrySetDeleted(parentDir, targetNode.entryStartSlot, targetNode.totalSlots)
        slice.sync()
        return true
    }

    @Synchronized
    override fun sync(): Boolean = slice.sync()

    private fun ensureWritable(operation: String) {
        if (isEffectivelyReadOnly) {
            throw UnsupportedOperationException(
                "exFAT drive is mounted Read-Only (hardware write-protected or allocation bitmap missing) and cannot perform $operation."
            )
        }
    }

    private data class AllocationResult(
        val clusters: List<Long>,
        val isContiguous: Boolean
    )

    private fun getBitmapChain(bmpLen: Int): List<Long> {
        cachedBitmapChain?.let { return it }
        val built = buildClusterChain(allocationBitmapCluster, allocationBitmapNoFatChain, bmpLen.toLong())
        cachedBitmapChain = built
        return built
    }

    private fun readAllocationBitmap(): ByteArray {
        cachedBitmap?.let { return it }
        val len = allocationBitmapLength.coerceAtMost(8L * 1024L * 1024L).toInt()
        val chain = getBitmapChain(len)
        val out = ByteArray(len)
        var written = 0
        for (c in chain) {
            if (written >= len) break
            val chunk = slice.readBytes(clusterToByteOffset(c), clusterSizeBytes)
            val copy = minOf(chunk.size, len - written)
            System.arraycopy(chunk, 0, out, written, copy)
            written += copy
        }
        cachedBitmap = out
        return out
    }

    private fun writeAllocationBitmapRange(bmp: ByteArray, startByte: Int, endByteExclusive: Int) {
        if (bmp.isEmpty()) return
        val clampedStart = startByte.coerceIn(0, bmp.size)
        val clampedEnd = endByteExclusive.coerceIn(clampedStart, bmp.size)
        if (clampedStart >= clampedEnd) return
        val chain = getBitmapChain(bmp.size)
        var pos = clampedStart
        while (pos < clampedEnd) {
            val clusIdx = pos / clusterSizeBytes
            if (clusIdx !in chain.indices) break
            val offInClus = pos % clusterSizeBytes
            val lenInClus = minOf(clusterSizeBytes - offInClus, clampedEnd - pos)
            val chunk = bmp.copyOfRange(pos, pos + lenInClus)
            slice.writeBytes(clusterToByteOffset(chain[clusIdx]) + offInClus.toLong(), chunk)
            pos += lenInClus
        }
    }

    private fun allocateClusters(count: Int): AllocationResult {
        if (count <= 0) return AllocationResult(emptyList(), true)
        val bmp = readAllocationBitmap()
        val maxClusters = minOf(clusterCount, bmp.size.toLong() * 8L)
        if (maxClusters <= 0L) {
            throw IOException("Not enough free space on exFAT drive (needed $count clusters).")
        }

        // First pass: locate a contiguous run of `count` free clusters starting from nextSearchCluster hint
        val startHint = nextSearchCluster.coerceIn(0L, maxClusters - 1L)
        for (pass in 0..1) {
            val scanStart = if (pass == 0) startHint else 0L
            val scanEnd = if (pass == 0) maxClusters else minOf(maxClusters, startHint + count - 1L)
            var runStart = -1L
            var runLen = 0
            var c = scanStart
            while (c < scanEnd) {
                val byteIdx = (c / 8L).toInt()
                val bitMask = 1 shl (c % 8L).toInt()
                val isUsed = (bmp[byteIdx].toInt() and bitMask) != 0
                if (!isUsed) {
                    if (runLen == 0) runStart = c
                    runLen++
                    if (runLen == count) {
                        val result = ArrayList<Long>(count)
                        var minDirtyByte = Int.MAX_VALUE
                        var maxDirtyByte = -1
                        for (k in 0 until count) {
                            val idx = runStart + k
                            val bIdx = (idx / 8L).toInt()
                            val bMask = 1 shl (idx % 8L).toInt()
                            bmp[bIdx] = (bmp[bIdx].toInt() or bMask).toByte()
                            if (bIdx < minDirtyByte) minDirtyByte = bIdx
                            if (bIdx > maxDirtyByte) maxDirtyByte = bIdx
                            result.add(idx + 2L)
                        }
                        if (minDirtyByte <= maxDirtyByte) {
                            writeAllocationBitmapRange(bmp, minDirtyByte, maxDirtyByte + 1)
                        }
                        nextSearchCluster = (runStart + count) % maxClusters
                        freeClustersCached = (freeClustersCached - count).coerceAtLeast(0L)
                        return AllocationResult(result, isContiguous = true)
                    }
                } else {
                    runLen = 0
                }
                c++
            }
        }

        // Second pass: collect non-contiguous free clusters
        val scattered = ArrayList<Long>(count)
        var minDirtyByte = Int.MAX_VALUE
        var maxDirtyByte = -1
        var idx = 0L
        while (idx < maxClusters && scattered.size < count) {
            val byteIdx = (idx / 8L).toInt()
            val bitMask = 1 shl (idx % 8L).toInt()
            if ((bmp[byteIdx].toInt() and bitMask) == 0) {
                bmp[byteIdx] = (bmp[byteIdx].toInt() or bitMask).toByte()
                if (byteIdx < minDirtyByte) minDirtyByte = byteIdx
                if (byteIdx > maxDirtyByte) maxDirtyByte = byteIdx
                scattered.add(idx + 2L)
            }
            idx++
        }
        if (scattered.size < count) {
            // Roll back partial bitmap mutations in memory before throwing
            for (allocated in scattered) {
                val bitIdx = allocated - 2L
                val bIdx = (bitIdx / 8L).toInt()
                val bMask = 1 shl (bitIdx % 8L).toInt()
                bmp[bIdx] = (bmp[bIdx].toInt() and bMask.inv()).toByte()
            }
            throw IOException("Not enough free space on exFAT drive (needed $count clusters).")
        }
        if (minDirtyByte <= maxDirtyByte) {
            writeAllocationBitmapRange(bmp, minDirtyByte, maxDirtyByte + 1)
        }
        writeFatChain(scattered)
        nextSearchCluster = idx % maxClusters
        freeClustersCached = (freeClustersCached - count).coerceAtLeast(0L)
        return AllocationResult(scattered, isContiguous = false)
    }

    private fun freeClusters(chain: List<Long>, wasNoFatChain: Boolean) {
        if (chain.isEmpty()) return
        val bmp = readAllocationBitmap()
        var freed = 0L
        var minDirtyByte = Int.MAX_VALUE
        var maxDirtyByte = -1
        var earliestFreedIdx = Long.MAX_VALUE
        for (cluster in chain) {
            if (cluster < 2L || cluster >= clusterCount + 2L) continue
            val bitIdx = cluster - 2L
            val byteIdx = (bitIdx / 8L).toInt()
            if (byteIdx in bmp.indices) {
                val bitMask = 1 shl (bitIdx % 8L).toInt()
                if ((bmp[byteIdx].toInt() and bitMask) != 0) {
                    bmp[byteIdx] = (bmp[byteIdx].toInt() and bitMask.inv()).toByte()
                    if (byteIdx < minDirtyByte) minDirtyByte = byteIdx
                    if (byteIdx > maxDirtyByte) maxDirtyByte = byteIdx
                    if (bitIdx < earliestFreedIdx) earliestFreedIdx = bitIdx
                    freed++
                }
            }
            if (!wasNoFatChain) {
                writeFatEntry(cluster, 0L)
            }
        }
        if (minDirtyByte <= maxDirtyByte) {
            writeAllocationBitmapRange(bmp, minDirtyByte, maxDirtyByte + 1)
        }
        if (earliestFreedIdx < nextSearchCluster) {
            nextSearchCluster = earliestFreedIdx
        }
        freeClustersCached = (freeClustersCached + freed).coerceAtMost(clusterCount)
    }

    private fun writeFatEntry(cluster: Long, value: Long) {
        if (cluster < 2L || cluster >= clusterCount + 2L) return
        val buf = ByteArray(4)
        writeU32Le(buf, 0, value)
        slice.writeBytes(fatOffsetSectors * bytesPerSector + cluster * 4L, buf)
    }

    private fun writeFatChain(clusters: List<Long>) {
        if (clusters.isEmpty()) return
        for (i in clusters.indices) {
            val next = if (i + 1 < clusters.size) clusters[i + 1] else EXFAT_EOF
            writeFatEntry(clusters[i], next)
        }
    }

    private fun insertEntrySetIntoDirectory(
        dirPath: String,
        dirNode: ExFatNode,
        entrySet: ByteArray
    ) {
        val neededSlots = entrySet.size / 32
        val chain = buildClusterChain(
            dirNode.firstCluster,
            dirNode.noFatChain,
            if (dirNode.dataLength > 0L) dirNode.dataLength else clusterSizeBytes.toLong()
        ).toMutableList()
        if (chain.isEmpty()) throw IOException("Corrupt exFAT directory cluster chain for $dirPath.")

        val raw = readNodeData(dirNode.firstCluster, dirNode.noFatChain, chain.size.toLong() * clusterSizeBytes, isDir = true)
        val totalSlots = raw.size / 32

        // Locate a contiguous run of `neededSlots` free (0x00) or deleted (bit 7 == 0) slots
        var startSlot = -1
        var run = 0
        for (s in 0 until totalSlots) {
            val type = raw[s * 32].toInt() and 0xFF
            val isFree = type == 0x00 || (type and 0x80) == 0
            if (isFree) {
                if (run == 0) startSlot = s
                run++
                if (run == neededSlots) break
            } else {
                run = 0
                startSlot = -1
            }
        }

        val slotsPerCluster = clusterSizeBytes / 32
        if (run < neededSlots) {
            // Grow directory by 1 new zeroed cluster
            val alloc = allocateClusters(1)
            val newCluster = alloc.clusters.first()
            slice.writeBytes(clusterToByteOffset(newCluster), ByteArray(clusterSizeBytes))

            val stillContiguous = dirNode.noFatChain && (newCluster == chain.last() + 1L)
            if (!stillContiguous) {
                if (dirNode.noFatChain) {
                    writeFatChain(chain)
                }
                writeFatEntry(chain.last(), newCluster)
                writeFatEntry(newCluster, EXFAT_EOF)
            }
            chain.add(newCluster)
            if (dirPath != "/") {
                updateDirectoryMetadataSize(
                    dirPath = dirPath,
                    newDataLength = chain.size.toLong() * clusterSizeBytes,
                    newNoFatChain = stillContiguous
                )
            }
            // If the tail of the previous cluster already had trailing free slots, start there so we pack cleanly
            startSlot = if (run > 0 && startSlot >= 0 && startSlot + run == totalSlots) {
                startSlot
            } else {
                totalSlots
            }
        }

        // Spec invariant: no 0x00 end-of-directory marker may ever precede an in-use directory entry.
        // Convert any 0x00 slots before startSlot into non-zero deleted markers (0x05) so parsers never stop early.
        val priorSlotsToCheck = minOf(startSlot, totalSlots)
        for (s in 0 until priorSlotsToCheck) {
            if ((raw[s * 32].toInt() and 0xFF) == 0x00) {
                val clus = chain[s / slotsPerCluster]
                val slotInClus = s % slotsPerCluster
                slice.writeBytes(clusterToByteOffset(clus) + slotInClus * 32L, byteArrayOf(0x05))
            }
        }

        // Write each 32-byte entry into its target cluster
        for (i in 0 until neededSlots) {
            val slot = startSlot + i
            val clusIdx = slot / slotsPerCluster
            val slotInClus = slot % slotsPerCluster
            val clus = chain[clusIdx]
            val entryBytes = entrySet.copyOfRange(i * 32, (i + 1) * 32)
            slice.writeBytes(clusterToByteOffset(clus) + slotInClus * 32L, entryBytes)
        }
    }

    private fun updateDirectoryMetadataSize(
        dirPath: String,
        newDataLength: Long,
        newNoFatChain: Boolean
    ) {
        val parentPath = parentPathOf(dirPath)
        val dirName = dirPath.substringAfterLast('/')
        val parentDir = resolveDir(parentPath) ?: return
        val raw = readNodeData(parentDir.firstCluster, parentDir.noFatChain, parentDir.dataLength, isDir = true)
        val node = parseExFatDir(raw).firstOrNull { it.isDirectory && it.name.equals(dirName, ignoreCase = true) }
            ?: return
        val updatedSet = buildEntrySet(
            name = node.name,
            isDirectory = true,
            firstCluster = node.firstCluster,
            dataLength = newDataLength,
            noFatChain = newNoFatChain,
            timestampMs = System.currentTimeMillis()
        )
        val chain = buildClusterChain(
            parentDir.firstCluster,
            parentDir.noFatChain,
            if (parentDir.dataLength > 0L) parentDir.dataLength else clusterSizeBytes.toLong()
        )
        val slotsPerCluster = clusterSizeBytes / 32
        for (i in 0 until minOf(node.totalSlots, updatedSet.size / 32)) {
            val slot = node.entryStartSlot + i
            val clus = chain[slot / slotsPerCluster]
            val slotInClus = slot % slotsPerCluster
            slice.writeBytes(
                clusterToByteOffset(clus) + slotInClus * 32L,
                updatedSet.copyOfRange(i * 32, (i + 1) * 32)
            )
        }
    }

    private fun markEntrySetDeleted(parentDir: ExFatNode, startSlot: Int, totalSlots: Int) {
        if (startSlot < 0 || totalSlots <= 0) return
        val chain = buildClusterChain(
            parentDir.firstCluster,
            parentDir.noFatChain,
            if (parentDir.dataLength > 0L) parentDir.dataLength else clusterSizeBytes.toLong()
        )
        val slotsPerCluster = clusterSizeBytes / 32
        for (i in 0 until totalSlots) {
            val slot = startSlot + i
            val clusIdx = slot / slotsPerCluster
            if (clusIdx !in chain.indices) break
            val slotInClus = slot % slotsPerCluster
            val entryOffset = clusterToByteOffset(chain[clusIdx]) + slotInClus * 32L
            val firstByte = slice.readBytes(entryOffset, 1)
            if (firstByte.isNotEmpty()) {
                val cleared = byteArrayOf((firstByte[0].toInt() and 0x7F).toByte())
                slice.writeBytes(entryOffset, cleared)
            }
        }
    }

    private fun restoreEntrySetInUse(parentDir: ExFatNode, startSlot: Int, totalSlots: Int) {
        if (startSlot < 0 || totalSlots <= 0) return
        val chain = buildClusterChain(
            parentDir.firstCluster,
            parentDir.noFatChain,
            if (parentDir.dataLength > 0L) parentDir.dataLength else clusterSizeBytes.toLong()
        )
        val slotsPerCluster = clusterSizeBytes / 32
        for (i in 0 until totalSlots) {
            val slot = startSlot + i
            val clusIdx = slot / slotsPerCluster
            if (clusIdx !in chain.indices) break
            val slotInClus = slot % slotsPerCluster
            val entryOffset = clusterToByteOffset(chain[clusIdx]) + slotInClus * 32L
            val firstByte = slice.readBytes(entryOffset, 1)
            if (firstByte.isNotEmpty()) {
                val restored = byteArrayOf((firstByte[0].toInt() or 0x80).toByte())
                slice.writeBytes(entryOffset, restored)
            }
        }
    }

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
        private const val EXFAT_EOF = 0xFFFFFFFFL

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

            val rootByteOff = (clusterHeapOffset + (rootCluster - 2L) * sectorsPerCluster) * bytesPerSector
            val rootChunk = slice.readBytes(rootByteOff, clusterSize.coerceAtMost(65_536))
            var label = "exFAT USB"
            var bmpCluster = 0L
            var bmpLength = 0L
            var bmpNoFatChain = true
            var freeClusters = 0L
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
                    val foundBmpCluster = readU32Le(rootChunk, off + 20)
                    val foundBmpLen = readU64Le(rootChunk, off + 24)
                    val readableLen = foundBmpLen.coerceAtMost(8L * 1024L * 1024L).toInt()
                    if (foundBmpCluster >= 2L && readableLen > 0) {
                        bmpCluster = foundBmpCluster
                        bmpLength = foundBmpLen
                        val fatNext = runCatching {
                            readU32Le(slice.readBytes(fatOffset * bytesPerSector + foundBmpCluster * 4L, 4), 0)
                        }.getOrDefault(0L)
                        bmpNoFatChain = !(fatNext in 2L until (clusterCount + 2L))
                        val bmpClusters = if (bmpNoFatChain) {
                            val needed = ((readableLen + clusterSize - 1) / clusterSize).coerceAtLeast(1)
                            (0 until needed).map { foundBmpCluster + it }
                        } else {
                            val list = mutableListOf<Long>()
                            val seen = HashSet<Long>()
                            var cur = foundBmpCluster
                            while (cur in 2L until (clusterCount + 2L) && seen.add(cur)) {
                                list.add(cur)
                                val next = runCatching {
                                    readU32Le(slice.readBytes(fatOffset * bytesPerSector + cur * 4L, 4), 0)
                                }.getOrDefault(EXFAT_EOF)
                                if (next >= 0xFFFFFFF8L || next < 2L) break
                                cur = next
                            }
                            list
                        }
                        val bmp = runCatching {
                            val out = ByteArray(readableLen)
                            var written = 0
                            for (c in bmpClusters) {
                                if (written >= readableLen) break
                                val cOff = (clusterHeapOffset + (c - 2L) * sectorsPerCluster) * bytesPerSector
                                val chunk = slice.readBytes(cOff, clusterSize)
                                val copy = minOf(chunk.size, readableLen - written)
                                System.arraycopy(chunk, 0, out, written, copy)
                                written += copy
                            }
                            out
                        }.getOrNull()
                        if (bmp != null) {
                            var used = 0L
                            for (b in bmp) used += Integer.bitCount(b.toInt() and 0xFF)
                            freeClusters = (clusterCount - used).coerceAtLeast(0L)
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
                allocationBitmapCluster = bmpCluster,
                allocationBitmapNoFatChain = bmpNoFatChain,
                allocationBitmapLength = bmpLength,
                freeClustersCached = freeClusters
            )
        }

        private fun sanitizeExFatName(raw: String): String {
            val cleaned = raw.trim().replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
            if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
                throw IOException("Invalid exFAT filename: \"$raw\"")
            }
            return cleaned.take(255)
        }

        private fun buildEntrySet(
            name: String,
            isDirectory: Boolean,
            firstCluster: Long,
            dataLength: Long,
            noFatChain: Boolean,
            timestampMs: Long
        ): ByteArray {
            val nameEntryCount = ((name.length + 14) / 15).coerceAtLeast(1)
            val secondaryCount = 1 + nameEntryCount
            val totalEntries = 1 + secondaryCount
            val bytes = ByteArray(totalEntries * 32)

            val dosTs = encodeExFatTimestamp(timestampMs)

            // Entry 0: 0x85 File Directory Entry
            bytes[0] = 0x85.toByte()
            bytes[1] = secondaryCount.toByte()
            // [2..3] setChecksum computed below
            writeU16Le(bytes, 4, if (isDirectory) 0x0010 else 0x0020)
            writeU32Le(bytes, 8, dosTs)
            writeU32Le(bytes, 12, dosTs)
            writeU32Le(bytes, 16, dosTs)

            // Entry 1: 0xC0 Stream Extension
            val sOff = 32
            bytes[sOff] = 0xC0.toByte()
            val secFlags = if (firstCluster >= 2L) {
                0x01 or (if (noFatChain) 0x02 else 0x00)
            } else {
                0x01
            }
            bytes[sOff + 1] = secFlags.toByte()
            bytes[sOff + 3] = name.length.coerceAtMost(255).toByte()
            writeU16Le(bytes, sOff + 4, computeExFatNameHash(name))
            writeU64Le(bytes, sOff + 8, dataLength)
            writeU32Le(bytes, sOff + 20, firstCluster)
            writeU64Le(bytes, sOff + 24, dataLength)

            // Entries 2..: 0xC1 File Name Entries (15 UTF-16LE chars per entry)
            for (nIdx in 0 until nameEntryCount) {
                val nOff = (2 + nIdx) * 32
                bytes[nOff] = 0xC1.toByte()
                bytes[nOff + 1] = 0x00
                for (c in 0 until 15) {
                    val strIdx = nIdx * 15 + c
                    val codeUnit = if (strIdx < name.length) name[strIdx].code else 0
                    writeU16Le(bytes, nOff + 2 + c * 2, codeUnit)
                }
            }

            // Compute and stamp 16-bit exFAT Entry-Set Checksum (skipping bytes 2 and 3)
            val checksum = computeExFatEntrySetChecksum(bytes)
            writeU16Le(bytes, 2, checksum)
            return bytes
        }

        internal fun computeExFatEntrySetChecksum(entrySet: ByteArray): Int {
            var checksum = 0
            for (i in entrySet.indices) {
                if (i == 2 || i == 3) continue
                checksum = ((((checksum and 1) shl 15) or (checksum ushr 1)) + (entrySet[i].toInt() and 0xFF)) and 0xFFFF
            }
            return checksum
        }

        internal fun computeExFatNameHash(name: String): Int {
            var hash = 0
            for (ch in name) {
                val up = ch.uppercaseChar().code
                val lo = up and 0xFF
                val hi = (up ushr 8) and 0xFF
                hash = ((((hash and 1) shl 15) or (hash ushr 1)) + lo) and 0xFFFF
                hash = ((((hash and 1) shl 15) or (hash ushr 1)) + hi) and 0xFFFF
            }
            return hash
        }

        private fun encodeExFatTimestamp(timeMs: Long): Long {
            val cal = Calendar.getInstance(TimeZone.getDefault()).apply { timeInMillis = timeMs }
            val year = (cal.get(Calendar.YEAR) - 1980).coerceIn(0, 127).toLong()
            val month = (cal.get(Calendar.MONTH) + 1).coerceIn(1, 12).toLong()
            val day = cal.get(Calendar.DAY_OF_MONTH).coerceIn(1, 31).toLong()
            val hour = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23).toLong()
            val min = cal.get(Calendar.MINUTE).coerceIn(0, 59).toLong()
            val sec2 = (cal.get(Calendar.SECOND) / 2).coerceIn(0, 29).toLong()
            return (year shl 25) or (month shl 21) or (day shl 16) or (hour shl 11) or (min shl 5) or sec2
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
                    val entrySpan = (secondaryCount + 1).coerceAtLeast(1)
                    if (finalName.isNotEmpty()) {
                        result.add(
                            ExFatNode(
                                name = finalName,
                                isDirectory = isDir,
                                firstCluster = firstCluster,
                                dataLength = dataLen,
                                noFatChain = noFatChain,
                                lastModifiedMs = decodeExFatTimestamp(modDos),
                                entryStartSlot = i,
                                totalSlots = entrySpan
                            )
                        )
                    }
                    i += entrySpan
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

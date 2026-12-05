package com.example.data.usb

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Calendar
import java.util.TimeZone

/**
 * Pure-Kotlin exFAT Safe Read-Only Userspace Filesystem Driver.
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
    override fun writeFile(
        parentPath: String,
        name: String,
        inputStream: InputStream,
        expectedSizeBytes: Long,
        onBytesWritten: (Long) -> Unit
    ): UserspaceFsEntry = throwReadOnly()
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

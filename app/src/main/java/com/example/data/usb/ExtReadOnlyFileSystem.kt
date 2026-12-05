package com.example.data.usb

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Pure-Kotlin ext2 / ext3 / ext4 Safe Read-Only Userspace Filesystem Driver
 * supporting extent trees as well as classic direct & single-indirect block pointers.
 */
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

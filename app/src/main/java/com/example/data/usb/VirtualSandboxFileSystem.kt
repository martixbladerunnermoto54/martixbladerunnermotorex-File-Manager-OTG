package com.example.data.usb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * In-memory preview filesystem used ONLY when the user explicitly enables
 * "Virtual OTG Sandbox (Preview Mode)" to inspect NTFS, exFAT, and FAT32 pen-drive cards,
 * free/used space bars, compatibility summaries, and >4 GiB FAT32 warnings inside an emulator.
 */
class VirtualSandboxFileSystem(
    volumeInfo: UserspaceVolumeInfo,
    initialFiles: Map<String, Pair<ByteArray, Long>>
) : UserspaceFileSystem {

    private val initialVolumeInfo: UserspaceVolumeInfo = volumeInfo

    @Volatile
    private var userReadOnlyLocked: Boolean = initialVolumeInfo.ntfsMountMode == NtfsMountMode.READ_ONLY_USER_LOCKED

    override val volumeInfo: UserspaceVolumeInfo
        get() {
            if (initialVolumeInfo.fsType != UserspaceFsType.NTFS) return initialVolumeInfo
            val mode = when {
                initialVolumeInfo.isReadOnly -> initialVolumeInfo.ntfsMountMode ?: NtfsMountMode.READ_ONLY_DIRTY_FALLBACK
                userReadOnlyLocked -> NtfsMountMode.READ_ONLY_USER_LOCKED
                else -> NtfsMountMode.READ_WRITE
            }
            return initialVolumeInfo.copy(
                isReadOnly = initialVolumeInfo.isReadOnly || userReadOnlyLocked,
                ntfsMountMode = mode
            )
        }

    @Synchronized
    fun setUserReadOnlyLock(locked: Boolean): Boolean {
        if (initialVolumeInfo.fsType != UserspaceFsType.NTFS) return false
        if (initialVolumeInfo.isReadOnly && !locked) return false
        userReadOnlyLocked = locked
        return true
    }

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
    override fun move(sourcePath: String, destParentPath: String, newName: String): Boolean {
        if (volumeInfo.isReadOnly) throw UnsupportedOperationException("Sandbox drive is Read-Only.")
        val normSrc = normalizePath(sourcePath)
        val normDstParent = normalizePath(destParentPath)
        val node = nodes[normSrc] ?: return false
        val newPath = joinPath(normDstParent, newName.trim())
        if (newPath == normSrc) return true
        if (node.isDirectory && newPath.startsWith("$normSrc/")) {
            throw IOException("Cannot move folder into itself.")
        }
        nodes.remove(normSrc)
        nodes[newPath] = node.copy(path = newPath)
        if (node.isDirectory) {
            val oldPrefix = "$normSrc/"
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

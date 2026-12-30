package com.example.data.usb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

class VirtualSandboxFileSystem(
    volumeInfo: UserspaceVolumeInfo,
    initialFiles: Map<String, ByteArray> = emptyMap()
) : UserspaceFileSystem {

    private var info: UserspaceVolumeInfo = volumeInfo

    private class Node(
        var name: String,
        val isDirectory: Boolean,
        var data: ByteArray = ByteArray(0),
        var modifiedMs: Long = System.currentTimeMillis(),
        val children: LinkedHashMap<String, Node> = LinkedHashMap()
    )

    private val root = Node("/", isDirectory = true)
    private var userLocked = info.ntfsMountMode == NtfsMountMode.READ_ONLY_USER_LOCKED

    init {
        initialFiles.forEach { (rawPath, bytes) ->
            val parts = normalize(rawPath).trim('/').split('/').filter { it.isNotEmpty() }
            if (parts.isNotEmpty()) {
                var cur = root
                for (i in 0 until parts.size - 1) {
                    cur = cur.children.getOrPut(parts[i]) { Node(parts[i], true) }
                }
                val fileName = parts.last()
                cur.children[fileName] = Node(fileName, false, bytes.copyOf())
            }
        }
    }

    override val volumeInfo: UserspaceVolumeInfo
        get() = info

    override fun setUserReadOnlyLock(locked: Boolean): Boolean {
        userLocked = locked
        info = if (locked) {
            info.copy(
                isReadOnly = true,
                ntfsMountMode = if (info.fsType == UserspaceFsType.NTFS) NtfsMountMode.READ_ONLY_USER_LOCKED else info.ntfsMountMode
            )
        } else {
            info.copy(
                isReadOnly = false,
                ntfsMountMode = if (info.fsType == UserspaceFsType.NTFS) NtfsMountMode.READ_WRITE else info.ntfsMountMode
            )
        }
        return true
    }

    override fun listDirectory(path: String): List<UserspaceEntry> {
        val dir = resolve(path) ?: throw IOException("Directory not found: $path")
        if (!dir.isDirectory) throw IOException("Not a directory: $path")
        val base = normalize(path).trimEnd('/')
        return dir.children.values.map { child ->
            UserspaceEntry(
                path = if (base.isEmpty()) "/${child.name}" else "$base/${child.name}",
                name = child.name,
                isDirectory = child.isDirectory,
                sizeBytes = if (child.isDirectory) 0L else child.data.size.toLong(),
                lastModifiedMs = child.modifiedMs
            )
        }
    }

    override fun stat(path: String): UserspaceEntry? {
        val norm = normalize(path)
        val node = resolve(norm) ?: return null
        return UserspaceEntry(
            path = norm,
            name = node.name,
            isDirectory = node.isDirectory,
            sizeBytes = if (node.isDirectory) 0L else node.data.size.toLong(),
            lastModifiedMs = node.modifiedMs
        )
    }

    override fun openInputStream(path: String): InputStream {
        val node = resolve(path) ?: throw IOException("File not found: $path")
        if (node.isDirectory) throw IOException("Cannot open directory: $path")
        return ByteArrayInputStream(node.data)
    }

    override fun createDirectory(parentPath: String, name: String): UserspaceEntry {
        ensureWritable()
        val parent = resolve(parentPath) ?: throw IOException("Parent not found: $parentPath")
        if (!parent.isDirectory) throw IOException("Parent is not directory: $parentPath")
        val existing = parent.children[name]
        if (existing != null) throw IOException("Already exists: $name")
        val child = Node(name, true)
        parent.children[name] = child
        val normParent = normalize(parentPath).trimEnd('/')
        val path = if (normParent.isEmpty()) "/$name" else "$normParent/$name"
        return UserspaceEntry(path, name, true, 0L, child.modifiedMs)
    }

    override fun writeFile(
        parentPath: String,
        name: String,
        inputStream: InputStream,
        expectedSizeBytes: Long,
        onBytesWritten: (Long) -> Unit
    ): UserspaceEntry {
        ensureWritable()
        val parent = resolve(parentPath) ?: throw IOException("Parent not found: $parentPath")
        val baos = ByteArrayOutputStream()
        inputStream.copyTo(baos)
        val bytes = baos.toByteArray()
        onBytesWritten(bytes.size.toLong())
        val node = Node(name, false, bytes)
        parent.children[name] = node
        val normParent = normalize(parentPath).trimEnd('/')
        val path = if (normParent.isEmpty()) "/$name" else "$normParent/$name"
        return UserspaceEntry(path, name, false, bytes.size.toLong(), node.modifiedMs)
    }

    override fun rename(path: String, newName: String): Boolean {
        ensureWritable()
        val (parent, oldName) = resolveParent(path) ?: return false
        val node = parent.children.remove(oldName) ?: return false
        node.name = newName
        parent.children[newName] = node
        return true
    }

    override fun move(sourcePath: String, destParentPath: String, destName: String): Boolean {
        ensureWritable()
        val (srcParent, srcName) = resolveParent(sourcePath) ?: return false
        val dstParent = resolve(destParentPath) ?: return false
        if (!dstParent.isDirectory) return false
        val node = srcParent.children.remove(srcName) ?: return false
        node.name = destName
        dstParent.children[destName] = node
        return true
    }

    override fun delete(path: String): Boolean {
        ensureWritable()
        val (parent, name) = resolveParent(path) ?: return false
        return parent.children.remove(name) != null
    }

    override fun sync(): Boolean = true

    private fun ensureWritable() {
        if (info.isReadOnly || userLocked) {
            throw UnsupportedOperationException("Volume ${info.volumeLabel} is mounted Read-Only.")
        }
    }

    private fun resolve(path: String): Node? {
        val norm = normalize(path)
        if (norm == "/") return root
        val parts = norm.trim('/').split('/').filter { it.isNotEmpty() }
        var cur: Node = root
        for (p in parts) {
            cur = cur.children[p] ?: return null
        }
        return cur
    }

    private fun resolveParent(path: String): Pair<Node, String>? {
        val norm = normalize(path)
        if (norm == "/") return null
        val parts = norm.trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val parentParts = parts.dropLast(1)
        val parentPath = if (parentParts.isEmpty()) "/" else "/" + parentParts.joinToString("/")
        val parent = resolve(parentPath) ?: return null
        return parent to parts.last()
    }

    private fun normalize(path: String): String {
        val trimmed = path.trim().replace('\\', '/')
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        return "/" + trimmed.split('/').filter { it.isNotEmpty() }.joinToString("/")
    }
}

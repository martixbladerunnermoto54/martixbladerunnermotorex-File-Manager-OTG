package com.example.data.tools

import android.content.Context
import androidx.compose.runtime.Immutable
import com.example.data.storage.StorageSafetyHelpers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import kotlin.coroutines.coroutineContext

@Immutable
data class TrashItem(
    val id: String,
    val originalName: String,
    val originalPath: String,
    val sizeBytes: Long,
    val deletedAtMs: Long,
    val isDirectory: Boolean
)

/**
 * Safe Recycle Bin, Empty Folder Scanner, and CRC32 Hash utility.
 */
object ChecksumCrc32Helper {
    fun computeCrc32Hex(input: InputStream): String {
        val crc = CRC32()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            crc.update(buf, 0, read)
        }
        return String.format(Locale.US, "%08x", crc.value)
    }

    fun computeCrc32Hex(bytes: ByteArray): String {
        val crc = CRC32()
        crc.update(bytes)
        return String.format(Locale.US, "%08x", crc.value)
    }
}

object EmptyFolderScanner {
    suspend fun scanEmptyDirectories(rootDir: File, maxDepth: Int = 6): List<File> =
        withContext(Dispatchers.IO) {
            if (!rootDir.exists() || !rootDir.isDirectory) return@withContext emptyList()
            val emptyDirs = mutableListOf<File>()
            suspend fun walk(dir: File, depth: Int) {
                coroutineContext.ensureActive()
                if (depth > maxDepth) return
                val children = dir.listFiles() ?: return
                if (children.isEmpty() && depth > 0) {
                    // Never suggest critical Android root buckets
                    if (dir.name !in PROTECTED_DIR_NAMES) {
                        emptyDirs.add(dir)
                    }
                    return
                }
                for (child in children) {
                    if (child.isDirectory && !child.name.startsWith(".")) {
                        walk(child, depth + 1)
                    }
                }
            }
            walk(rootDir, 0)
            emptyDirs.sortedBy { it.absolutePath }
        }

    private val PROTECTED_DIR_NAMES = setOf(
        "Android", "DCIM", "Download", "Downloads", "Documents", "Music", "Movies", "Pictures"
    )
}

class RecycleBinEngine(private val context: Context) {

    private val indexLock = Any()

    private val trashDir: File
        get() = File(context.filesDir, "recycle_bin").apply { if (!exists()) mkdirs() }

    private val indexFile: File
        get() = File(trashDir, "trash.idx")

    suspend fun listTrashItems(): List<TrashItem> = withContext(Dispatchers.IO) {
        synchronized(indexLock) {
            listTrashItemsLocked()
        }
    }

    private fun listTrashItemsLocked(): List<TrashItem> {
        if (!indexFile.exists()) return emptyList()
        return indexFile.readLines(Charsets.UTF_8)
            .mapNotNull { parseLine(it) }
            .filter { File(trashDir, it.id).exists() }
            .sortedByDescending { it.deletedAtMs }
    }

    suspend fun moveLocalFileToTrash(source: File): Result<TrashItem> = withContext(Dispatchers.IO) {
        runCatching {
            require(source.exists()) { "File no longer exists." }
            val id = UUID.randomUUID().toString().replace("-", "").take(14)
            val dest = File(trashDir, id)
            val isDir = source.isDirectory
            val size = if (isDir) source.walkTopDown().filter { it.isFile }.sumOf { it.length() } else source.length()
            val moved = source.renameTo(dest)
            if (!moved) {
                val neededBytes = size + 16L * 1024L * 1024L
                if (trashDir.usableSpace < neededBytes) {
                    throw IOException("Not enough free storage to move '${source.name}' to Recycle Bin.")
                }
                val copied = source.copyRecursively(dest, overwrite = true)
                val sizeOk = isDir || (dest.exists() && dest.length() == size)
                if (!copied || !dest.exists() || !sizeOk) {
                    runCatching { dest.deleteRecursively() }
                    throw IOException("Failed to copy '${source.name}' safely into Recycle Bin.")
                }
                if (!source.deleteRecursively()) {
                    runCatching { dest.deleteRecursively() }
                    throw IOException("Copied to Recycle Bin, but could not remove original '${source.name}'.")
                }
            }
            val item = TrashItem(
                id = id,
                originalName = source.name,
                originalPath = source.absolutePath,
                sizeBytes = size,
                deletedAtMs = System.currentTimeMillis(),
                isDirectory = dest.isDirectory
            )
            synchronized(indexLock) {
                saveIndexLocked(listTrashItemsLocked() + item)
            }
            item
        }
    }

    suspend fun restoreItem(item: TrashItem): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val trashed = File(trashDir, item.id)
            require(trashed.exists()) { "Trash entry not found." }
            val target = File(item.originalPath)
            val parent = target.parentFile ?: throw IOException("Original parent folder is unavailable.")
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("Could not recreate original folder '${parent.name}'.")
            }
            val resolvedTarget = if (target.exists()) {
                StorageSafetyHelpers.resolveUniqueLocalFile(parent, target.name)
            } else {
                target
            }
            val isDir = trashed.isDirectory
            val expectedLen = if (isDir) -1L else trashed.length()
            val moved = trashed.renameTo(resolvedTarget)
            if (!moved) {
                val copied = trashed.copyRecursively(resolvedTarget, overwrite = true)
                val sizeOk = isDir || (resolvedTarget.exists() && resolvedTarget.length() == expectedLen)
                if (!copied || !resolvedTarget.exists() || !sizeOk) {
                    runCatching { resolvedTarget.deleteRecursively() }
                    throw IOException("Failed to restore '${item.originalName}' safely.")
                }
                trashed.deleteRecursively()
            }
            synchronized(indexLock) {
                saveIndexLocked(listTrashItemsLocked().filterNot { it.id == item.id })
            }
            resolvedTarget
        }
    }

    suspend fun deletePermanently(item: TrashItem): Boolean = withContext(Dispatchers.IO) {
        synchronized(indexLock) {
            val trashed = File(trashDir, item.id)
            if (trashed.exists()) trashed.deleteRecursively()
            saveIndexLocked(listTrashItemsLocked().filterNot { it.id == item.id })
        }
        true
    }

    suspend fun emptyTrash(): Int = withContext(Dispatchers.IO) {
        synchronized(indexLock) {
            val items = listTrashItemsLocked()
            for (item in items) {
                File(trashDir, item.id).deleteRecursively()
            }
            saveIndexLocked(emptyList())
            items.size
        }
    }

    private fun saveIndexLocked(items: List<TrashItem>) {
        val lines = items.map { t ->
            "${sanitizeField(t.id)}|${sanitizeField(t.originalName)}|${sanitizeField(t.originalPath)}|${t.sizeBytes}|${t.deletedAtMs}|${t.isDirectory}"
        }
        val tmp = File(trashDir, "trash.idx.tmp")
        tmp.writeText(lines.joinToString("\n"), Charsets.UTF_8)
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(lines.joinToString("\n"), Charsets.UTF_8)
            runCatching { tmp.delete() }
        }
    }

    private fun sanitizeField(value: String): String =
        value.replace('|', '_').replace('\n', ' ').replace('\r', ' ')

    private fun parseLine(line: String): TrashItem? {
        val parts = line.split('|')
        if (parts.size < 6) return null
        return TrashItem(
            id = parts[0],
            originalName = parts[1],
            originalPath = parts[2],
            sizeBytes = parts[3].toLongOrNull() ?: 0L,
            deletedAtMs = parts[4].toLongOrNull() ?: 0L,
            isDirectory = parts[5].toBooleanStrictOrNull() ?: false
        )
    }
}

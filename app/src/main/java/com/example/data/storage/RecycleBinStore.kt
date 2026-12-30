package com.example.data.storage

import android.content.Context
import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

@Immutable
data class TrashEntry(
    val id: String,
    val originalName: String,
    val originalPath: String,
    val trashFilePath: String,
    val sizeBytes: Long,
    val isDirectory: Boolean,
    val deletedAtMs: Long
)

/**
 * Local Recycle Bin / Trash manager for local `file://` items.
 * Moves deleted files atomically (or copy+verify+delete fallback) into app-private trash
 * with a crash-safe JSON index so accidental deletions remain recoverable.
 */
class RecycleBinStore(context: Context) {
    private val indexLock = Any()
    private val trashDir = File(context.applicationContext.filesDir, "bladerunner_trash").apply { mkdirs() }
    private val indexFile = File(trashDir, "index.json")

    fun listEntries(): List<TrashEntry> = synchronized(indexLock) {
        readIndex().filter { File(it.trashFilePath).exists() }
    }

    fun moveToTrash(sourceFile: File): Result<TrashEntry> = runCatching {
        if (!sourceFile.exists()) throw IOException("File does not exist: ${sourceFile.name}")
        val id = UUID.randomUUID().toString().take(12)
        val destFile = File(trashDir, "${id}_${sourceFile.name}")
        val size = if (sourceFile.isDirectory) {
            sourceFile.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        } else {
            sourceFile.length()
        }
        val moved = sourceFile.renameTo(destFile)
        if (!moved) {
            if (sourceFile.isDirectory) {
                val copied = sourceFile.copyRecursively(destFile, overwrite = true)
                if (!copied) {
                    destFile.deleteRecursively()
                    throw IOException("Failed to copy folder to trash; original kept safe.")
                }
                if (!sourceFile.deleteRecursively()) {
                    destFile.deleteRecursively()
                    throw IOException("Could not remove original folder after staging in trash.")
                }
            } else {
                sourceFile.copyTo(destFile, overwrite = true)
                if (destFile.length() != sourceFile.length()) {
                    destFile.delete()
                    throw IOException("Trash backup size mismatch; original kept safe.")
                }
                if (!sourceFile.delete()) {
                    destFile.delete()
                    throw IOException("Could not remove original after staging in trash.")
                }
            }
        }
        val entry = TrashEntry(
            id = id,
            originalName = sourceFile.name,
            originalPath = sourceFile.absolutePath,
            trashFilePath = destFile.absolutePath,
            sizeBytes = size,
            isDirectory = destFile.isDirectory,
            deletedAtMs = System.currentTimeMillis()
        )
        synchronized(indexLock) {
            writeIndex(listOf(entry) + readIndex())
        }
        entry
    }

    fun restore(entry: TrashEntry): Result<File> = runCatching {
        val trashed = File(entry.trashFilePath)
        if (!trashed.exists()) throw IOException("Trashed item is missing from disk.")
        val targetOriginal = File(entry.originalPath)
        targetOriginal.parentFile?.mkdirs()
        val dest = uniqueRestoreDestination(targetOriginal)
        if (!trashed.renameTo(dest)) {
            if (trashed.isDirectory) {
                val copied = trashed.copyRecursively(dest, overwrite = false)
                if (!copied) {
                    dest.deleteRecursively()
                    throw IOException("Failed to restore folder; trash copy kept safe.")
                }
                trashed.deleteRecursively()
            } else {
                trashed.copyTo(dest, overwrite = false)
                if (dest.length() != trashed.length()) {
                    dest.delete()
                    throw IOException("Restore size mismatch; trash copy kept safe.")
                }
                trashed.delete()
            }
        }
        synchronized(indexLock) {
            writeIndex(readIndex().filterNot { it.id == entry.id })
        }
        dest
    }

    fun deletePermanently(entry: TrashEntry): Boolean {
        val f = File(entry.trashFilePath)
        val ok = if (f.exists()) {
            if (f.isDirectory) f.deleteRecursively() else f.delete()
        } else true
        synchronized(indexLock) {
            writeIndex(readIndex().filterNot { it.id == entry.id })
        }
        return ok
    }

    fun emptyTrash(): Int = synchronized(indexLock) {
        val items = readIndex()
        var deleted = 0
        items.forEach {
            val f = File(it.trashFilePath)
            if (!f.exists() || (if (f.isDirectory) f.deleteRecursively() else f.delete())) {
                deleted++
            }
        }
        writeIndex(emptyList())
        deleted
    }

    fun totalTrashBytes(): Long = listEntries().sumOf { it.sizeBytes }

    private fun uniqueRestoreDestination(desired: File): File {
        if (!desired.exists()) return desired
        val parent = desired.parentFile ?: return desired
        val stem = desired.nameWithoutExtension
        val ext = desired.extension
        var idx = 1
        while (idx <= 999) {
            val candidateName = if (ext.isBlank()) "${stem}_restored_$idx" else "${stem}_restored_$idx.$ext"
            val candidate = File(parent, candidateName)
            if (!candidate.exists()) return candidate
            idx++
        }
        return File(parent, "${stem}_${System.currentTimeMillis()}${if (ext.isBlank()) "" else ".$ext"}")
    }

    private fun readIndex(): List<TrashEntry> = runCatching {
        if (!indexFile.exists()) return emptyList()
        val arr = JSONArray(indexFile.readText(Charsets.UTF_8))
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    TrashEntry(
                        id = o.optString("id"),
                        originalName = o.optString("originalName"),
                        originalPath = o.optString("originalPath"),
                        trashFilePath = o.optString("trashFilePath"),
                        sizeBytes = o.optLong("sizeBytes"),
                        isDirectory = o.optBoolean("isDirectory"),
                        deletedAtMs = o.optLong("deletedAtMs")
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun writeIndex(entries: List<TrashEntry>) {
        runCatching {
            val arr = JSONArray()
            entries.forEach { e ->
                arr.put(
                    JSONObject()
                        .put("id", e.id)
                        .put("originalName", e.originalName)
                        .put("originalPath", e.originalPath)
                        .put("trashFilePath", e.trashFilePath)
                        .put("sizeBytes", e.sizeBytes)
                        .put("isDirectory", e.isDirectory)
                        .put("deletedAtMs", e.deletedAtMs)
                )
            }
            val tmp = File(trashDir, ".index_${System.nanoTime()}.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(indexFile)) {
                indexFile.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}

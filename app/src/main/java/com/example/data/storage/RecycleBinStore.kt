package com.example.data.storage

import android.content.Context
import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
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
 * Local Recycle Bin / Trash manager for local file-path items.
 *
 * Index changes are serialized and committed through a same-directory temporary file.
 * A failed index commit attempts to roll the payload back to its previous location so
 * a successful-looking delete/restore cannot silently leave an unindexed item behind.
 */
class RecycleBinStore(context: Context) {
    private val indexLock = GLOBAL_INDEX_LOCK
    private val trashDir = File(context.applicationContext.filesDir, "bladerunner_trash").apply {
        if (!exists() && !mkdirs()) throw IOException("Cannot create Recycle Bin directory.")
    }
    private val indexFile = File(trashDir, "index.json")

    fun listEntries(): List<TrashEntry> = synchronized(indexLock) {
        readIndex().filter { entry ->
            runCatching { safeTrashFile(entry).exists() }.getOrDefault(false)
        }
    }

    fun moveToTrash(sourceFile: File): Result<TrashEntry> = synchronized(indexLock) {
        runCatching {
            if (!sourceFile.exists()) throw IOException("File does not exist: ${sourceFile.name}")
            val sourceCanonical = sourceFile.canonicalFile
            val trashCanonical = trashDir.canonicalFile
            if (sourceCanonical == trashCanonical ||
                sourceCanonical.path.startsWith(trashCanonical.path + File.separator)
            ) {
                throw IOException("The Recycle Bin cannot be moved into itself.")
            }

            val id = UUID.randomUUID().toString()
            val destFile = File(trashDir, "${id}_${sourceFile.name}")
            val size = sizeOf(sourceFile)

            if (!sourceFile.renameTo(destFile)) {
                if (!copyAndVerify(sourceFile, destFile)) {
                    destFile.deleteRecursively()
                    throw IOException("Failed to verify the Recycle Bin copy; original kept safe.")
                }
                val removed = if (sourceFile.isDirectory) sourceFile.deleteRecursively() else sourceFile.delete()
                if (!removed) {
                    destFile.deleteRecursively()
                    throw IOException("Could not remove original after verified Recycle Bin copy.")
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
            try {
                writeIndex(listOf(entry) + readIndex())
            } catch (commitError: Exception) {
                if (!moveOrCopyBack(destFile, sourceFile)) {
                    throw IOException(
                        "Recycle Bin index commit failed; item remains recoverable at ${destFile.absolutePath}.",
                        commitError
                    )
                }
                throw commitError
            }
            entry
        }
    }

    fun restore(entry: TrashEntry): Result<File> = synchronized(indexLock) {
        runCatching {
            val stored = readIndex().firstOrNull { it.id == entry.id }
                ?: throw IOException("Recycle Bin entry is no longer indexed.")
            val trashed = safeTrashFile(stored)
            if (!trashed.exists()) throw IOException("Trashed item is missing from disk.")

            val targetOriginal = File(stored.originalPath)
            targetOriginal.parentFile?.let { parent ->
                if (!parent.exists() && !parent.mkdirs()) throw IOException("Cannot recreate original folder.")
            }
            val dest = uniqueRestoreDestination(targetOriginal)
            if (!trashed.renameTo(dest)) {
                if (!copyAndVerify(trashed, dest)) {
                    dest.deleteRecursively()
                    throw IOException("Failed to verify restored copy; Recycle Bin copy kept safe.")
                }
                val removed = if (trashed.isDirectory) trashed.deleteRecursively() else trashed.delete()
                if (!removed) {
                    dest.deleteRecursively()
                    throw IOException("Could not remove Recycle Bin copy after restore.")
                }
            }

            try {
                writeIndex(readIndex().filterNot { it.id == stored.id })
            } catch (commitError: Exception) {
                if (!moveOrCopyBack(dest, trashed)) {
                    throw IOException(
                        "Restore index commit failed; restored item is at ${dest.absolutePath}.",
                        commitError
                    )
                }
                throw commitError
            }
            dest
        }
    }

    fun deletePermanently(entry: TrashEntry): Boolean = synchronized(indexLock) {
        runCatching {
            val stored = readIndex().firstOrNull { it.id == entry.id } ?: return@synchronized true
            val file = safeTrashFile(stored)
            val deleted = !file.exists() || if (file.isDirectory) file.deleteRecursively() else file.delete()
            if (!deleted) return@synchronized false
            writeIndex(readIndex().filterNot { it.id == stored.id })
            true
        }.getOrDefault(false)
    }

    fun emptyTrash(): Int = synchronized(indexLock) {
        val entries = readIndex()
        val remaining = mutableListOf<TrashEntry>()
        var deleted = 0
        entries.forEach { entry ->
            val file = safeTrashFile(entry)
            val ok = !file.exists() || if (file.isDirectory) file.deleteRecursively() else file.delete()
            if (ok) deleted++ else remaining.add(entry)
        }
        // Keep failed deletions indexed; never orphan them by clearing the entire index.
        writeIndex(remaining)
        deleted
    }

    fun totalTrashBytes(): Long = listEntries().sumOf { it.sizeBytes }

    private fun safeTrashFile(entry: TrashEntry): File {
        val root = trashDir.canonicalFile
        val candidate = File(entry.trashFilePath).canonicalFile
        if (candidate.parentFile != root || candidate == indexFile.canonicalFile) {
            throw IOException("Invalid Recycle Bin entry path.")
        }
        return candidate
    }

    private fun sizeOf(file: File): Long =
        if (file.isDirectory) file.walkTopDown().filter { it.isFile }.sumOf { it.length() } else file.length()

    private fun copyAndVerify(source: File, destination: File): Boolean = runCatching {
        if (destination.exists()) throw IOException("Destination already exists.")
        destination.parentFile?.let { if (!it.exists() && !it.mkdirs()) throw IOException("Cannot create destination folder.") }
        if (source.isDirectory) {
            source.copyRecursively(destination, overwrite = false)
            val sourceFiles = source.walkTopDown().filter { it.isFile }
                .map { it.relativeTo(source).invariantSeparatorsPath to it.length() }.toList().sortedBy { it.first }
            val copiedFiles = destination.walkTopDown().filter { it.isFile }
                .map { it.relativeTo(destination).invariantSeparatorsPath to it.length() }.toList().sortedBy { it.first }
            if (sourceFiles != copiedFiles) throw IOException("Directory copy verification failed.")
        } else {
            source.copyTo(destination, overwrite = false)
            if (destination.length() != source.length()) throw IOException("File copy verification failed.")
        }
        true
    }.getOrElse {
        destination.deleteRecursively()
        false
    }

    /** Moves a payload back, using verified copy+delete when a cross-volume rename is impossible. */
    private fun moveOrCopyBack(source: File, destination: File): Boolean {
        if (destination.exists()) return false
        destination.parentFile?.let { if (!it.exists() && !it.mkdirs()) return false }
        if (source.renameTo(destination)) return true
        if (!copyAndVerify(source, destination)) return false
        val removed = if (source.isDirectory) source.deleteRecursively() else source.delete()
        if (!removed) {
            destination.deleteRecursively()
            return false
        }
        return true
    }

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

    private fun readIndex(): List<TrashEntry> {
        if (!indexFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(indexFile.readText(Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id")
                    val originalPath = obj.optString("originalPath")
                    val trashPath = obj.optString("trashFilePath")
                    if (id.isBlank() || originalPath.isBlank() || trashPath.isBlank()) continue
                    add(
                        TrashEntry(
                            id = id,
                            originalName = obj.optString("originalName"),
                            originalPath = originalPath,
                            trashFilePath = trashPath,
                            sizeBytes = obj.optLong("sizeBytes"),
                            isDirectory = obj.optBoolean("isDirectory"),
                            deletedAtMs = obj.optLong("deletedAtMs")
                        )
                    )
                }
            }
        } catch (error: Exception) {
            throw IOException("Recycle Bin index is unreadable; refusing to overwrite it.", error)
        }
    }

    private fun writeIndex(entries: List<TrashEntry>) {
        val json = JSONArray().apply {
            entries.forEach { entry ->
                put(
                    JSONObject()
                        .put("id", entry.id)
                        .put("originalName", entry.originalName)
                        .put("originalPath", entry.originalPath)
                        .put("trashFilePath", entry.trashFilePath)
                        .put("sizeBytes", entry.sizeBytes)
                        .put("isDirectory", entry.isDirectory)
                        .put("deletedAtMs", entry.deletedAtMs)
                )
            }
        }.toString().toByteArray(Charsets.UTF_8)

        val temp = File(trashDir, ".index_${UUID.randomUUID()}.tmp")
        val backup = File(trashDir, ".index_${UUID.randomUUID()}.bak")
        var backupCreated = false
        try {
            FileOutputStream(temp).use { output ->
                output.write(json)
                output.flush()
                output.fd.sync()
            }
            if (indexFile.exists()) {
                if (!indexFile.renameTo(backup)) throw IOException("Cannot stage previous Recycle Bin index.")
                backupCreated = true
            }
            if (!temp.renameTo(indexFile)) {
                if (backupCreated && !backup.renameTo(indexFile)) {
                    throw IOException("Index replacement failed and previous index is preserved at ${backup.absolutePath}.")
                }
                backupCreated = false
                throw IOException("Cannot atomically replace Recycle Bin index.")
            }
            if (backupCreated) backup.delete()
            backupCreated = false
        } finally {
            temp.delete()
            // If replacement succeeded, a stale backup is redundant. If it failed, preserve it.
            if (!backupCreated && backup.exists()) backup.delete()
        }
    }

    companion object {
        // All instances in this app process must serialize access to the same index file.
        private val GLOBAL_INDEX_LOCK = Any()
    }
}

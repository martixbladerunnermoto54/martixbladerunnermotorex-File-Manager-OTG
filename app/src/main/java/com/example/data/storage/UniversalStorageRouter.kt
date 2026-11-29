package com.example.data.storage

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.example.data.FileFormatting
import com.example.data.FileHashes
import com.example.data.FileItem
import com.example.data.FolderSizeStats
import com.example.data.SavedFolderRoot
import com.example.data.StorageUsageInfo
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * Unified storage router implementing [OtgVolumeEngine] across both:
 * - Android Storage Access Framework (`content://` -> [SafStorageEngine])
 * - Direct OS-mounted local & removable volumes (`file://` -> [LocalFileStorageEngine])
 *
 * Also bridges cross-provider transfers (`file://` <-> `content://`) cleanly using
 * 64 KB buffered streaming, partial-file cleanup on failure/cancel, and atomic move semantics
 * (never deleting source files until the destination write completes).
 */
class UniversalStorageRouter(private val context: Context) : OtgVolumeEngine {

    private val safEngine = SafStorageEngine(context)
    private val localEngine = LocalFileStorageEngine(context)
    private val resolver = context.contentResolver

    private fun engineFor(uri: Uri): OtgVolumeEngine =
        if (uri.scheme == "file") localEngine else safEngine

    override fun takePersistablePermission(treeUri: Uri): Boolean =
        engineFor(treeUri).takePersistablePermission(treeUri)

    override fun hasPersistedPermission(treeUri: Uri): Boolean =
        engineFor(treeUri).hasPersistedPermission(treeUri)

    override suspend fun resolveSavedRoot(treeUri: Uri): SavedFolderRoot? =
        engineFor(treeUri).resolveSavedRoot(treeUri)

    override suspend fun detectCapabilities(directoryUri: Uri): StorageCapabilities =
        engineFor(directoryUri).detectCapabilities(directoryUri)

    override suspend fun listFiles(directoryUri: Uri): Result<List<FileItem>> =
        engineFor(directoryUri).listFiles(directoryUri)

    override suspend fun queryStorageUsage(treeUri: Uri, label: String): StorageUsageInfo? =
        engineFor(treeUri).queryStorageUsage(treeUri, label)

    override suspend fun createDirectory(parentUri: Uri, rawName: String): Result<String> =
        engineFor(parentUri).createDirectory(parentUri, rawName)

    override suspend fun createFile(parentUri: Uri, rawName: String, initialContent: String): Result<String> =
        engineFor(parentUri).createFile(parentUri, rawName, initialContent)

    override suspend fun rename(itemUri: Uri, newRawName: String): Result<Boolean> =
        engineFor(itemUri).rename(itemUri, newRawName)

    override suspend fun batchRename(
        items: List<FileItem>,
        prefix: String,
        suffix: String,
        appendCounter: Boolean
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            if (items.isEmpty()) return@runCatching 0
            val fileItems = items.filter { it.uri.scheme == "file" }
            val safItems = items.filter { it.uri.scheme != "file" }
            var renamed = 0
            if (fileItems.isNotEmpty()) {
                renamed += localEngine.batchRename(fileItems, prefix, suffix, appendCounter).getOrThrow()
            }
            if (safItems.isNotEmpty()) {
                renamed += safEngine.batchRename(safItems, prefix, suffix, appendCounter).getOrThrow()
            }
            renamed
        }
    }

    override suspend fun delete(items: List<FileItem>): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val fileItems = items.filter { it.uri.scheme == "file" }
            val safItems = items.filter { it.uri.scheme != "file" }
            var total = 0
            if (fileItems.isNotEmpty()) total += localEngine.delete(fileItems).getOrThrow()
            if (safItems.isNotEmpty()) total += safEngine.delete(safItems).getOrThrow()
            total
        }
    }

    override suspend fun copyFile(
        items: List<FileItem>,
        destinationDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> = transferItems(items, destinationDirUri, TransferMode.COPY, onProgress)

    override suspend fun moveFile(
        items: List<FileItem>,
        destinationDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> = transferItems(items, destinationDirUri, TransferMode.MOVE, onProgress)

    override suspend fun transferItems(
        items: List<FileItem>,
        destinationDirUri: Uri,
        mode: TransferMode,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> {
        if (items.isEmpty()) return Result.success(0)
        val destIsFile = destinationDirUri.scheme == "file"
        val allSourcesFile = items.all { it.uri.scheme == "file" }
        val allSourcesSaf = items.none { it.uri.scheme == "file" }

        return when {
            destIsFile && allSourcesFile -> localEngine.transferItems(items, destinationDirUri, mode, onProgress)
            !destIsFile && allSourcesSaf -> safEngine.transferItems(items, destinationDirUri, mode, onProgress)
            else -> transferCrossProvider(items, destinationDirUri, mode, onProgress)
        }
    }

    /**
     * Streams files and folders across `file://` <-> `content://` boundaries using 64 KB buffers.
     */
    private suspend fun transferCrossProvider(
        items: List<FileItem>,
        destinationDirUri: Uri,
        mode: TransferMode,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val destIsFile = destinationDirUri.scheme == "file"
            var countedFiles = 0
            var countedBytes = 0L
            suspend fun countRecursive(entry: FileItem) {
                coroutineContext.ensureActive()
                if (entry.isDirectory) {
                    val children = listFiles(entry.uri).getOrDefault(emptyList())
                    for (child in children) countRecursive(child)
                } else {
                    countedFiles++
                    countedBytes += entry.sizeBytes.coerceAtLeast(0L)
                }
            }
            for (item in items) countRecursive(item)
            val totalFiles = countedFiles.coerceAtLeast(1)
            val totalBytes = countedBytes
            val startMs = SystemClock.elapsedRealtime()
            var completedFiles = 0
            var bytesTransferred = 0L

            fun emitProgress(currentName: String) {
                val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                val bytesPerSec = bytesTransferred / (elapsedMs / 1000.0)
                val mbps = bytesPerSec / (1024.0 * 1024.0)
                val etaMs = if (totalBytes > bytesTransferred && bytesPerSec > 1024.0) {
                    (((totalBytes - bytesTransferred) / bytesPerSec) * 1000.0).toLong()
                } else null
                onProgress(
                    TransferProgressState(
                        isActive = true,
                        mode = mode,
                        currentFileName = currentName,
                        completedFiles = completedFiles,
                        totalFiles = totalFiles,
                        bytesTransferred = bytesTransferred,
                        totalBytes = totalBytes,
                        speedMBps = mbps,
                        elapsedMs = elapsedMs,
                        estimatedRemainingMs = etaMs
                    )
                )
            }

            suspend fun copyItemToDest(item: FileItem, targetDirUri: Uri) {
                coroutineContext.ensureActive()
                val safeName = FileFormatting.sanitizeName(item.name)

                if (item.isDirectory) {
                    val createdName = createDirectory(targetDirUri, safeName).getOrNull() ?: safeName
                    val childDestUri = findChildDirUri(targetDirUri, createdName)
                        ?: throw IOException("Unable to enter created folder \"$safeName\".")
                    val children = listFiles(item.uri).getOrThrow()
                    for (child in children) {
                        copyItemToDest(child, childDestUri)
                    }
                    if (mode == TransferMode.MOVE) delete(listOf(item))
                    return
                }

                emitProgress(safeName)
                val buffer = ByteArray(BUFFER_SIZE_BYTES)
                var lastEmitMs = 0L

                val openSrc = {
                    if (item.uri.scheme == "file") {
                        val f = localEngine.uriToFile(item.uri) ?: throw IOException("Source file missing.")
                        FileInputStream(f)
                    } else {
                        resolver.openInputStream(item.uri)
                            ?: throw IOException("Source stream unavailable for \"$safeName\".")
                    }
                }

                if (destIsFile) {
                    val parentDir = localEngine.uriToFile(targetDirUri)
                        ?: throw IOException("Local destination folder unavailable.")
                    val finalDest = uniqueLocalFile(parentDir, safeName)
                    val tempDest = File(parentDir, ".${finalDest.name}.bladerunner_tmp")
                    try {
                        openSrc().use { sourceStream ->
                            BufferedInputStream(sourceStream, BUFFER_SIZE_BYTES).use { bis ->
                                BufferedOutputStream(FileOutputStream(tempDest), BUFFER_SIZE_BYTES).use { bos ->
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val read = bis.read(buffer)
                                        if (read <= 0) break
                                        bos.write(buffer, 0, read)
                                        bytesTransferred += read
                                        val now = SystemClock.elapsedRealtime()
                                        if (now - lastEmitMs >= 150L) {
                                            lastEmitMs = now
                                            emitProgress(safeName)
                                        }
                                    }
                                    bos.flush()
                                }
                            }
                        }
                        if (!tempDest.renameTo(finalDest)) {
                            throw IOException("Failed to finalize \"${finalDest.name}\".")
                        }
                        completedFiles++
                        emitProgress(safeName)
                        if (mode == TransferMode.MOVE) delete(listOf(item))
                    } catch (ce: CancellationException) {
                        runCatching { tempDest.delete() }
                        throw ce
                    } catch (t: Throwable) {
                        runCatching { tempDest.delete() }
                        throw t
                    }
                } else {
                    val destDocDir = DocumentFile.fromTreeUri(context, targetDirUri)
                        ?: throw IOException("SAF destination folder unavailable.")
                    val uniqueName = uniqueSafName(destDocDir, safeName)
                    val mime = item.mimeType.takeIf { it.isNotBlank() && it != "*/*" } ?: guessMime(uniqueName)
                    val destDoc = destDocDir.createFile(mime, uniqueName)
                        ?: throw IOException("Cannot create \"$uniqueName\" on SAF volume.")
                    try {
                        openSrc().use { sourceStream ->
                            val outStream = resolver.openOutputStream(destDoc.uri, "wt")
                                ?: throw IOException("Cannot write \"$uniqueName\" on SAF volume.")
                            BufferedInputStream(sourceStream, BUFFER_SIZE_BYTES).use { bis ->
                                BufferedOutputStream(outStream, BUFFER_SIZE_BYTES).use { bos ->
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val read = bis.read(buffer)
                                        if (read <= 0) break
                                        bos.write(buffer, 0, read)
                                        bytesTransferred += read
                                        val now = SystemClock.elapsedRealtime()
                                        if (now - lastEmitMs >= 150L) {
                                            lastEmitMs = now
                                            emitProgress(safeName)
                                        }
                                    }
                                    bos.flush()
                                }
                            }
                        }
                        completedFiles++
                        emitProgress(safeName)
                        if (mode == TransferMode.MOVE) delete(listOf(item))
                    } catch (ce: CancellationException) {
                        runCatching { destDoc.delete() }
                        throw ce
                    } catch (t: Throwable) {
                        runCatching { destDoc.delete() }
                        throw t
                    }
                }
            }

            for (item in items) {
                copyItemToDest(item, destinationDirUri)
            }
            completedFiles
        }
    }

    override suspend fun compressToZip(
        items: List<FileItem>,
        destinationDirUri: Uri,
        archiveRawName: String,
        onProgress: (TransferProgressState) -> Unit
    ): Result<String> = engineFor(destinationDirUri).compressToZip(items, destinationDirUri, archiveRawName, onProgress)

    override suspend fun extractZip(
        zipItem: FileItem,
        destinationDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> = engineFor(destinationDirUri).extractZip(zipItem, destinationDirUri, onProgress)

    override suspend fun calculateFolderSize(dirUri: Uri): Result<FolderSizeStats> =
        engineFor(dirUri).calculateFolderSize(dirUri)

    override suspend fun computeChecksums(fileUri: Uri): Result<FileHashes> =
        engineFor(fileUri).computeChecksums(fileUri)

    override suspend fun loadDownsampledBitmap(uri: Uri, targetPx: Int, useCache: Boolean): Bitmap? =
        engineFor(uri).loadDownsampledBitmap(uri, targetPx, useCache)

    override suspend fun readTextPreview(uri: Uri, maxBytes: Int): Result<String> =
        engineFor(uri).readTextPreview(uri, maxBytes)

    override fun buildOpenFileIntent(item: FileItem): Intent =
        engineFor(item.uri).buildOpenFileIntent(item)

    override fun buildShareFileIntent(item: FileItem): Intent =
        engineFor(item.uri).buildShareFileIntent(item)

    private fun findChildDirUri(parentUri: Uri, childName: String): Uri? {
        return if (parentUri.scheme == "file") {
            val parent = localEngine.uriToFile(parentUri) ?: return null
            val child = File(parent, childName)
            if (child.exists() && child.isDirectory) Uri.fromFile(child) else null
        } else {
            val parentDoc = DocumentFile.fromTreeUri(context, parentUri) ?: return null
            parentDoc.findFile(childName)?.takeIf { it.isDirectory }?.uri
        }
    }

    private fun uniqueLocalFile(parent: File, desiredName: String): File {
        val initial = File(parent, desiredName)
        if (!initial.exists()) return initial
        val dot = desiredName.lastIndexOf('.')
        val base = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val ext = if (dot > 0) desiredName.substring(dot) else ""
        var i = 1
        while (i < 999) {
            val c = File(parent, "$base ($i)$ext")
            if (!c.exists()) return c
            i++
        }
        return File(parent, "${base}_${System.currentTimeMillis()}$ext")
    }

    private fun uniqueSafName(parent: DocumentFile, desiredName: String): String {
        if (parent.findFile(desiredName) == null) return desiredName
        val dot = desiredName.lastIndexOf('.')
        val base = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val ext = if (dot > 0) desiredName.substring(dot) else ""
        var i = 1
        while (i < 999) {
            val c = "$base ($i)$ext"
            if (parent.findFile(c) == null) return c
            i++
        }
        return "${base}_${System.currentTimeMillis()}$ext"
    }

    private fun guessMime(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    companion object {
        private const val BUFFER_SIZE_BYTES = 65536
    }
}

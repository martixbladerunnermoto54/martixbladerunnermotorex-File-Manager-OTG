package com.example.data.storage

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.LruCache
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.example.data.FileFormatting
import com.example.data.FileHashes
import com.example.data.FileItem
import com.example.data.FolderSizeStats
import com.example.data.SavedFolderRoot
import com.example.data.StorageUsageInfo
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.archive.ArchiveExtractionGuard
import com.example.data.archive.EntryValidationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/**
 * Direct Local / OS-Mounted Storage Volume implementation of [OtgVolumeEngine] for `file://` URIs
 * returned by public Android SDK APIs (`Environment.getExternalStorageDirectory()` and
 * `StorageManager.storageVolumes` when storage access is granted).
 *
 * Strictly zero hardcoded `/storage/` paths, zero root, zero main-thread I/O, 64 KB buffered
 * streaming for 4 GB+ safety, and automatic partial-file cleanup on failure/cancellation.
 */
class LocalFileStorageEngine(private val context: Context) : OtgVolumeEngine {

    private val thumbnailCache = object : LruCache<String, Bitmap>(MAX_THUMBNAIL_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    override fun takePersistablePermission(treeUri: Uri): Boolean = true

    override fun hasPersistedPermission(treeUri: Uri): Boolean {
        val file = uriToFile(treeUri) ?: return false
        return file.exists() && file.canRead()
    }

    override suspend fun resolveSavedRoot(treeUri: Uri): SavedFolderRoot? = withContext(Dispatchers.IO) {
        val file = uriToFile(treeUri) ?: return@withContext null
        if (!file.exists() || !file.isDirectory || !file.canRead()) return@withContext null
        val extRoot = runCatchingCancellable { Environment.getExternalStorageDirectory() }.getOrNull()
        val isPrimary = extRoot != null && file.canonicalPath.startsWith(extRoot.canonicalPath)
        val label = when {
            extRoot != null && file.canonicalPath == extRoot.canonicalPath -> "Internal Storage"
            else -> file.name.ifBlank { "Storage Volume" }
        }
        SavedFolderRoot(
            treeUri = treeUri,
            uriString = treeUri.toString(),
            displayName = label,
            isRemovableUsb = !isPrimary
        )
    }

    override suspend fun detectCapabilities(directoryUri: Uri): StorageCapabilities = withContext(Dispatchers.IO) {
        val dir = uriToFile(directoryUri)
        val readable = dir?.exists() == true && dir.canRead()
        val writable = dir?.exists() == true && dir.canWrite()
        val fsInfo = dir?.let { TransferPreflightValidator.detectMountedFilesystemForPath(it.path) }
        StorageCapabilities(
            providerName = "Android OS Volume",
            canRead = readable,
            canWrite = writable,
            canCreate = writable,
            canRename = writable,
            canDelete = writable,
            supportsCapacityQuery = readable,
            filesystemHint = fsInfo?.filesystemLabel ?: "OS-Managed",
            maxSingleFileBytes = fsInfo?.maxSingleFileBytes
        )
    }

    override suspend fun listFiles(directoryUri: Uri): Result<List<FileItem>> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val dir = uriToFile(directoryUri)
                ?: throw IOException("Invalid local storage directory.")
            if (!dir.exists() || !dir.isDirectory) {
                throw IOException("Directory does not exist or volume was unmounted.")
            }
            if (!dir.canRead()) {
                throw SecurityException("Permission denied reading ${dir.name}.")
            }
            val children = dir.listFiles()
                ?: throw SecurityException("Android OS restricted listing of ${dir.name}.")

            children.map { child ->
                coroutineContext.ensureActive()
                val isDir = child.isDirectory
                val mime = if (isDir) "vnd.android.document/directory" else guessMimeType(child.name)
                val size = if (isDir) 0L else child.length().coerceAtLeast(0L)
                val uri = Uri.fromFile(child)
                FileItem(
                    uri = uri,
                    uriString = uri.toString(),
                    name = child.name,
                    mimeType = mime,
                    sizeBytes = size,
                    lastModifiedMs = child.lastModified(),
                    isDirectory = isDir,
                    category = FileFormatting.classifyCategory(child.name, mime, isDir),
                    canRead = child.canRead(),
                    canWrite = child.canWrite()
                )
            }
        }
    }

    override suspend fun queryStorageUsage(treeUri: Uri, label: String): StorageUsageInfo? =
        withContext(Dispatchers.IO) {
            try {
                val dir = uriToFile(treeUri)?.takeIf { it.exists() } ?: return@withContext null
                val stat = StatFs(dir.path)
                val total = stat.totalBytes
                val avail = stat.availableBytes
                if (total <= 0L) return@withContext null
                val used = (total - avail).coerceAtLeast(0L)
                val frac = (used.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
                StorageUsageInfo(total, avail, used, frac, label)
            } catch (_: Exception) {
                null
            }
        }

    override suspend fun createDirectory(parentUri: Uri, rawName: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                val parent = uriToFile(parentUri) ?: throw IOException("Parent folder unavailable.")
                val safeName = FileFormatting.sanitizeName(rawName, "New_Folder")
                val target = File(parent, safeName)
                if (target.exists()) throw IOException("A folder named \"$safeName\" already exists.")
                if (!target.mkdir()) throw IOException("Unable to create folder \"$safeName\".")
                safeName
            }
        }

    override suspend fun createFile(
        parentUri: Uri,
        rawName: String,
        initialContent: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val parent = uriToFile(parentUri) ?: throw IOException("Parent folder unavailable.")
            val baseSafe = FileFormatting.sanitizeName(rawName, "note.txt")
            val finalName = if (baseSafe.contains('.')) baseSafe else "$baseSafe.txt"
            val target = resolveUniqueFile(parent, finalName)
            if (!target.createNewFile()) throw IOException("Could not create \"${target.name}\".")
            if (initialContent.isNotEmpty()) {
                BufferedOutputStream(FileOutputStream(target), BUFFER_SIZE_BYTES).use { out ->
                    out.write(initialContent.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
            target.name
        }
    }

    override suspend fun rename(itemUri: Uri, newRawName: String): Result<Boolean> =
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                val source = uriToFile(itemUri) ?: throw IOException("Item unavailable.")
                val parent = source.parentFile ?: throw IOException("Parent directory unavailable.")
                val safeName = FileFormatting.sanitizeName(newRawName)
                val dest = File(parent, safeName)
                if (dest.exists()) throw IOException("\"$safeName\" already exists.")
                if (!source.renameTo(dest)) throw IOException("Rename failed. Volume may be read-only.")
                true
            }
        }

    override suspend fun batchRename(
        items: List<FileItem>,
        prefix: String,
        suffix: String,
        appendCounter: Boolean
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            var count = 0
            items.forEachIndexed { idx, item ->
                coroutineContext.ensureActive()
                val source = uriToFile(item.uri) ?: return@forEachIndexed
                val parent = source.parentFile ?: return@forEachIndexed
                val newName = FileFormatting.applyBatchRenamePattern(
                    originalName = item.name,
                    isDirectory = item.isDirectory,
                    prefix = prefix,
                    suffix = suffix,
                    index = idx + 1,
                    appendCounter = appendCounter
                )
                val target = File(parent, newName)
                if (newName != item.name && !target.exists() && source.renameTo(target)) {
                    count++
                }
            }
            count
        }
    }

    override suspend fun delete(items: List<FileItem>): Result<Int> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            var deleted = 0
            for (item in items) {
                coroutineContext.ensureActive()
                val file = uriToFile(item.uri) ?: continue
                if (file.deleteRecursively()) deleted++
            }
            deleted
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
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val destDir = uriToFile(destinationDirUri)
                ?: throw IOException("Destination folder unavailable.")
            if (!destDir.exists() || !destDir.isDirectory || !destDir.canWrite()) {
                throw IOException("Destination folder is read-only or unavailable.")
            }

            val sources = items.mapNotNull { uriToFile(it.uri) }
            val destinationCanonicalPath = destDir.canonicalPath
            for (source in sources) {
                if (isSymbolicLink(source)) {
                    throw IOException("Symbolic links are not followed during file transfers: \"${source.name}\".")
                }
                if (source.isDirectory) {
                    val sourcePath = source.canonicalPath
                    if (destinationCanonicalPath == sourcePath ||
                        destinationCanonicalPath.startsWith(sourcePath + File.separator)
                    ) {
                        throw IOException("Cannot copy or move a folder into itself or one of its subfolders.")
                    }
                }
            }
            val (totalFilesRaw, totalBytes) = calculateRecursiveStats(sources)
            val totalFiles = totalFilesRaw.coerceAtLeast(1)

            val startMs = SystemClock.elapsedRealtime()
            var completedFiles = 0
            var bytesTransferred = 0L

            fun emitProgress(name: String) {
                val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                val elapsedSec = elapsedMs / 1000.0
                val bytesPerSec = bytesTransferred / elapsedSec
                val mbps = bytesPerSec / (1024.0 * 1024.0)
                val etaMs = if (totalBytes > bytesTransferred && bytesPerSec > 1024.0) {
                    (((totalBytes - bytesTransferred) / bytesPerSec) * 1000.0).toLong()
                } else null
                onProgress(
                    TransferProgressState(
                        isActive = true,
                        mode = mode,
                        currentFileName = name,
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

            val visitedSourceDirectories = HashSet<String>()
            suspend fun transferRecursive(src: File, targetParent: File) {
                coroutineContext.ensureActive()
                if (isSymbolicLink(src)) {
                    throw IOException("Symbolic links are not followed during file transfers: \"${src.name}\".")
                }
                val safeName = FileFormatting.sanitizeName(src.name)
                if (src.isDirectory) {
                    val canonicalPath = src.canonicalPath
                    if (!visitedSourceDirectories.add(canonicalPath)) {
                        throw IOException("A recursive directory or symbolic-link loop was detected at \"${src.name}\".")
                    }
                    val subDir = File(targetParent, safeName)
                    if (!subDir.exists() && !subDir.mkdirs()) {
                        throw IOException("Unable to create subfolder \"$safeName\".")
                    }
                    src.listFiles()?.forEach { child -> transferRecursive(child, subDir) }
                    if (mode == TransferMode.MOVE) src.delete()
                    return
                }

                emitProgress(safeName)
                val finalDest = resolveUniqueFile(targetParent, safeName)
                // Write to a temporary sibling file first so an interrupted transfer never corrupts an existing file
                val tempDest = File(targetParent, ".${finalDest.name}.bladerunner_tmp")
                val buffer = ByteArray(BUFFER_SIZE_BYTES)
                var lastEmitMs = 0L

                try {
                    BufferedInputStream(FileInputStream(src), BUFFER_SIZE_BYTES).use { bis ->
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
                    if (!tempDest.renameTo(finalDest)) {
                        throw IOException("Failed to finalize \"${finalDest.name}\".")
                    }
                    completedFiles++
                    emitProgress(safeName)
                    // Never delete source until destination write + finalize succeeded
                    if (mode == TransferMode.MOVE) src.delete()
                } catch (ce: CancellationException) {
                    runCatchingCancellable { tempDest.delete() }
                    throw ce
                } catch (t: Throwable) {
                    runCatchingCancellable { tempDest.delete() }
                    throw t
                }
            }

            for (src in sources) {
                transferRecursive(src, destDir)
            }
            completedFiles
        }
    }

    override suspend fun compressToZip(
        items: List<FileItem>,
        destinationDirUri: Uri,
        archiveRawName: String,
        onProgress: (TransferProgressState) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val destDir = uriToFile(destinationDirUri) ?: throw IOException("Destination folder unavailable.")
            val cleanBase = FileFormatting.sanitizeName(archiveRawName, "archive")
            val zipFileName = if (cleanBase.endsWith(".zip", ignoreCase = true)) cleanBase else "$cleanBase.zip"
            val zipFile = resolveUniqueFile(destDir, zipFileName)
            val sources = items.mapNotNull { uriToFile(it.uri) }
            val (totalFilesRaw, totalBytes) = calculateRecursiveStats(sources)
            val totalFiles = totalFilesRaw.coerceAtLeast(1)

            val startMs = SystemClock.elapsedRealtime()
            var completedFiles = 0
            var bytesProcessed = 0L

            fun emitProgress(name: String) {
                val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                val elapsedSec = elapsedMs / 1000.0
                val bytesPerSec = bytesProcessed / elapsedSec
                val mbps = bytesPerSec / (1024.0 * 1024.0)
                val etaMs = if (totalBytes > bytesProcessed && bytesPerSec > 1024.0) {
                    (((totalBytes - bytesProcessed) / bytesPerSec) * 1000.0).toLong()
                } else null
                onProgress(
                    TransferProgressState(
                        isActive = true,
                        mode = TransferMode.ZIP_COMPRESS,
                        currentFileName = name,
                        completedFiles = completedFiles,
                        totalFiles = totalFiles,
                        bytesTransferred = bytesProcessed,
                        totalBytes = totalBytes,
                        speedMBps = mbps,
                        elapsedMs = elapsedMs,
                        estimatedRemainingMs = etaMs
                    )
                )
            }

            try {
                val buffer = ByteArray(BUFFER_SIZE_BYTES)
                var lastEmitMs = 0L
                ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile), BUFFER_SIZE_BYTES)).use { zos ->
                    suspend fun writeEntry(file: File, prefix: String) {
                        coroutineContext.ensureActive()
                        val safeName = FileFormatting.sanitizeName(file.name)
                        val entryPath = if (prefix.isEmpty()) safeName else "$prefix/$safeName"
                        if (file.isDirectory) {
                            val children = file.listFiles().orEmpty()
                            if (children.isEmpty()) {
                                zos.putNextEntry(ZipEntry("$entryPath/"))
                                zos.closeEntry()
                            } else {
                                children.forEach { writeEntry(it, entryPath) }
                            }
                            return
                        }
                        emitProgress(safeName)
                        zos.putNextEntry(ZipEntry(entryPath))
                        BufferedInputStream(FileInputStream(file), BUFFER_SIZE_BYTES).use { bis ->
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = bis.read(buffer)
                                if (read <= 0) break
                                zos.write(buffer, 0, read)
                                bytesProcessed += read
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastEmitMs >= 150L) {
                                    lastEmitMs = now
                                    emitProgress(safeName)
                                }
                            }
                        }
                        zos.closeEntry()
                        completedFiles++
                        emitProgress(safeName)
                    }

                    sources.forEach { writeEntry(it, "") }
                    zos.finish()
                }
                zipFile.name
            } catch (t: Throwable) {
                runCatchingCancellable { zipFile.delete() }
                throw t
            }
        }
    }

    override suspend fun extractZip(
        zipItem: FileItem,
        destinationDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val zipFile = uriToFile(zipItem.uri) ?: throw IOException("ZIP file unavailable.")
            val destRoot = uriToFile(destinationDirUri) ?: throw IOException("Destination folder unavailable.")
            val folderBase = FileFormatting.sanitizeName(zipItem.name.substringBeforeLast('.'), "extracted_archive")
            val extractTargetDir = File(destRoot, folderBase).apply { mkdirs() }
            val canonicalRoot = extractTargetDir.canonicalPath

            val startMs = SystemClock.elapsedRealtime()
            var extractedCount = 0
            var bytesExtracted = 0L
            val totalHint = zipItem.sizeBytes.coerceAtLeast(1L)
            val buffer = ByteArray(BUFFER_SIZE_BYTES)
            var lastEmitMs = 0L

            fun emitProgress(entryName: String) {
                val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                val mbps = (bytesExtracted / (1024.0 * 1024.0)) / (elapsedMs / 1000.0)
                onProgress(
                    TransferProgressState(
                        isActive = true,
                        mode = TransferMode.ZIP_EXTRACT,
                        currentFileName = entryName,
                        completedFiles = extractedCount,
                        totalFiles = extractedCount + 1,
                        bytesTransferred = bytesExtracted.coerceAtMost(totalHint),
                        totalBytes = totalHint,
                        speedMBps = mbps,
                        elapsedMs = elapsedMs
                    )
                )
            }

            val guard = ArchiveExtractionGuard()
            ZipInputStream(BufferedInputStream(FileInputStream(zipFile), BUFFER_SIZE_BYTES)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    coroutineContext.ensureActive()
                    guard.recordEntryOpened()
                    val validation = guard.validateEntryPath(entry.name.orEmpty())
                    if (validation !is EntryValidationResult.Safe || validation.segments.isEmpty()) {
                        zis.closeEntry()
                        entry = zis.nextEntry
                        continue
                    }
                    var target = extractTargetDir
                    for (seg in validation.segments) {
                        target = File(target, seg)
                    }
                    if (!target.canonicalPath.startsWith(canonicalRoot + File.separator) &&
                        target.canonicalPath != canonicalRoot
                    ) {
                        zis.closeEntry()
                        entry = zis.nextEntry
                        continue
                    }

                    if (entry.isDirectory || entry.name.endsWith("/")) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        val uniqueOut = resolveUniqueFile(target.parentFile ?: extractTargetDir, target.name)
                        emitProgress(uniqueOut.name)
                        val compressedHint = entry.compressedSize
                        var entryBytes = 0L
                        try {
                            BufferedOutputStream(FileOutputStream(uniqueOut), BUFFER_SIZE_BYTES).use { bos ->
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val read = zis.read(buffer)
                                    if (read <= 0) break
                                    entryBytes += read
                                    guard.recordBytesWritten(read, entryBytes, compressedHint)
                                    bos.write(buffer, 0, read)
                                    bytesExtracted += read
                                    val now = SystemClock.elapsedRealtime()
                                    if (now - lastEmitMs >= 150L) {
                                        lastEmitMs = now
                                        emitProgress(uniqueOut.name)
                                    }
                                }
                                bos.flush()
                            }
                            extractedCount++
                        } catch (t: Throwable) {
                            runCatchingCancellable { uniqueOut.delete() }
                            throw t
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            extractedCount
        }
    }

    override suspend fun calculateFolderSize(dirUri: Uri): Result<FolderSizeStats> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val root = uriToFile(dirUri) ?: throw IOException("Folder unavailable.")
            var bytes = 0L
            var files = 0
            var folders = 0
            val visitedDirs = HashSet<String>()
            suspend fun walk(dir: File) {
                coroutineContext.ensureActive()
                val canonical = runCatchingCancellable { dir.canonicalPath }.getOrDefault(dir.absolutePath)
                if (!visitedDirs.add(canonical)) return
                dir.listFiles()?.forEach { child ->
                    if (child.isDirectory) {
                        folders++
                        walk(child)
                    } else {
                        files++
                        bytes += child.length().coerceAtLeast(0L)
                    }
                }
            }
            walk(root)
            FolderSizeStats(bytes, files, folders)
        }
    }

    override suspend fun computeChecksums(fileUri: Uri): Result<FileHashes> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val file = uriToFile(fileUri) ?: throw IOException("File unavailable.")
            val md5 = MessageDigest.getInstance("MD5")
            val sha1 = MessageDigest.getInstance("SHA-1")
            val sha256 = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER_SIZE_BYTES)
            BufferedInputStream(FileInputStream(file), BUFFER_SIZE_BYTES).use { bis ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = bis.read(buffer)
                    if (read <= 0) break
                    md5.update(buffer, 0, read)
                    sha1.update(buffer, 0, read)
                    sha256.update(buffer, 0, read)
                }
            }
            FileHashes(
                md5 = md5.digest().joinToString("") { "%02x".format(it) },
                sha1 = sha1.digest().joinToString("") { "%02x".format(it) },
                sha256 = sha256.digest().joinToString("") { "%02x".format(it) }
            )
        }
    }

    override suspend fun loadDownsampledBitmap(uri: Uri, targetPx: Int, useCache: Boolean): Bitmap? =
        withContext(Dispatchers.IO) {
            val cacheKey = "${uri}_$targetPx"
            if (useCache) thumbnailCache.get(cacheKey)?.let { return@withContext it }
            val file = uriToFile(uri) ?: return@withContext null
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                var sampleSize = 1
                while ((bounds.outWidth / (sampleSize * 2)) >= targetPx &&
                    (bounds.outHeight / (sampleSize * 2)) >= targetPx
                ) {
                    sampleSize *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = if (targetPx <= 256) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                }
                val bmp = BitmapFactory.decodeFile(file.path, opts)
                if (bmp != null && useCache) thumbnailCache.put(cacheKey, bmp)
                bmp
            } catch (_: Throwable) {
                null
            }
        }

    override suspend fun readTextPreview(uri: Uri, maxBytes: Int): Result<String> = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            val file = uriToFile(uri) ?: throw IOException("File unavailable.")
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            BufferedInputStream(FileInputStream(file), 16 * 1024).use { bis ->
                while (total < maxBytes) {
                    coroutineContext.ensureActive()
                    val toRead = minOf(buffer.size, maxBytes - total)
                    val read = bis.read(buffer, 0, toRead)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    total += read
                }
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    override fun buildOpenFileIntent(item: FileItem): Intent {
        val resolvedMime = item.mimeType.takeIf { it.isNotBlank() && it != "*/*" } ?: guessMimeType(item.name)
        val safeUri = toShareableContentUri(item.uri)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(safeUri, resolvedMime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(viewIntent, "Open ${item.name} with…").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    override fun buildShareFileIntent(item: FileItem): Intent {
        val resolvedMime = item.mimeType.takeIf { it.isNotBlank() && it != "*/*" } ?: guessMimeType(item.name)
        val safeUri = toShareableContentUri(item.uri)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            putExtra(Intent.EXTRA_STREAM, safeUri)
            putExtra(Intent.EXTRA_TITLE, item.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(shareIntent, "Share ${item.name}").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun toShareableContentUri(uri: Uri): Uri {
        val file = uriToFile(uri) ?: return uri
        return try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } catch (_: IllegalArgumentException) {
            uri
        }
    }

    fun uriToFile(uri: Uri): File? {
        if (uri.scheme != "file") return null
        val path = uri.path ?: return null
        return File(path)
    }

    private fun calculateRecursiveStats(files: List<File>): Pair<Int, Long> {
        var count = 0
        var bytes = 0L
        val visitedDirs = HashSet<String>()
        fun walk(f: File) {
            if (f.isDirectory) {
                val canonical = runCatchingCancellable { f.canonicalPath }.getOrDefault(f.absolutePath)
                if (!visitedDirs.add(canonical)) return
                f.listFiles()?.forEach { walk(it) }
            } else {
                count++
                bytes += f.length().coerceAtLeast(0L)
            }
        }
        files.forEach { walk(it) }
        return count to bytes
    }

    private fun resolveUniqueFile(parent: File, desiredName: String): File {
        val initial = File(parent, desiredName)
        if (!initial.exists()) return initial
        val dot = desiredName.lastIndexOf('.')
        val base = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val ext = if (dot > 0) desiredName.substring(dot) else ""
        var i = 1
        while (i < 999) {
            val candidate = File(parent, "$base ($i)$ext")
            if (!candidate.exists()) return candidate
            i++
        }
        return File(parent, "${base}_${System.currentTimeMillis()}$ext")
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    companion object {
        private const val BUFFER_SIZE_BYTES = 65536
        private const val MAX_THUMBNAIL_CACHE_KB = 16 * 1024
    }
}

private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Result.failure(failure)
    }

private fun isSymbolicLink(file: File): Boolean = try {
    val mode = Os.lstat(file.path).st_mode
    (mode and OsConstants.S_IFMT) == OsConstants.S_IFLNK
} catch (_: Exception) {
    false
}

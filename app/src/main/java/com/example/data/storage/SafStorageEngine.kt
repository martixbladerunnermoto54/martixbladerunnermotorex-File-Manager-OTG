package com.example.data.storage

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.system.Os
import android.util.LruCache
import androidx.documentfile.provider.DocumentFile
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
import com.example.data.transfer.TransferPathSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/**
 * Implementation A of [OtgVolumeEngine]: 100% Pure-Kotlin Android Storage Access Framework (SAF)
 * File, Archive, Checksum & Storage Analytics Engine.
 *
 * Strictly uses standard Android SDK APIs:
 * - `androidx.documentfile.provider.DocumentFile`
 * - `android.provider.DocumentsContract` & `android.content.ContentResolver`
 * - `java.util.zip` (`ZipOutputStream`, `ZipInputStream`)
 * - `java.security.MessageDigest` (single-pass MD5 & SHA-256)
 * - `android.system.Os.fstatvfs`
 *
 * Guarantees:
 * - All I/O runs strictly on `Dispatchers.IO`.
 * - Never calls `readBytes()` on user files; uses 65,536-byte (64 KB) buffered streams for 4 GB+ safety.
 * - Bounded 16 MB `LruCache` for downsampled image thumbnails.
 * - Automatic partial-file deletion on cancel, I/O error, or sudden USB OTG unplug.
 */
class SafStorageEngine(context: Context) : OtgVolumeEngine {

    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    // Bounded 16 MB LRU cache (keyed in KB) for safely downsampled thumbnails
    private val thumbnailCache = object : LruCache<String, Bitmap>(MAX_THUMBNAIL_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    override fun takePersistablePermission(treeUri: Uri): Boolean {
        return try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            resolver.takePersistableUriPermission(treeUri, flags)
            true
        } catch (_: SecurityException) {
            try {
                resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                true
            } catch (_: SecurityException) {
                false
            }
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    override fun hasPersistedPermission(treeUri: Uri): Boolean {
        return try {
            resolver.persistedUriPermissions.any { it.uri == treeUri && it.isReadPermission }
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveDocument(uri: Uri): DocumentFile? {
        return try {
            DocumentFile.fromTreeUri(appContext, uri)
        } catch (_: IllegalArgumentException) {
            runCatching { DocumentFile.fromSingleUri(appContext, uri) }.getOrNull()
        } catch (_: SecurityException) {
            null
        } catch (_: NullPointerException) {
            null
        } ?: try {
            DocumentFile.fromSingleUri(appContext, uri)
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun resolveSavedRoot(treeUri: Uri): SavedFolderRoot? = withContext(Dispatchers.IO) {
        try {
            val doc = DocumentFile.fromTreeUri(appContext, treeUri) ?: return@withContext null
            if (!doc.exists()) return@withContext null
            val treeDocId = try {
                DocumentsContract.getTreeDocumentId(treeUri)
            } catch (_: Exception) {
                treeUri.lastPathSegment.orEmpty()
            }
            val isRemovable = !treeDocId.startsWith("primary:", ignoreCase = true) && treeDocId.contains(":")
            val label = doc.name?.takeIf { it.isNotBlank() }
                ?: treeDocId.substringAfter(':').substringAfterLast('/').takeIf { it.isNotBlank() }
                ?: if (isRemovable) "USB OTG Drive" else "Local Storage"

            SavedFolderRoot(
                treeUri = treeUri,
                uriString = treeUri.toString(),
                displayName = label,
                isRemovableUsb = isRemovable
            )
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun detectCapabilities(directoryUri: Uri): StorageCapabilities = withContext(Dispatchers.IO) {
        // Fast single-row DocumentsContract metadata check first
        try {
            val docId = resolveDocumentId(directoryUri)
            if (docId != null) {
                val docUri = DocumentsContract.buildDocumentUriUsingTree(directoryUri, docId)
                val projection = arrayOf(
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_FLAGS
                )
                resolver.query(docUri, projection, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                        val flagsIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
                        val mime = if (mimeIdx >= 0 && !cursor.isNull(mimeIdx)) cursor.getString(mimeIdx) else ""
                        val flags = if (flagsIdx >= 0 && !cursor.isNull(flagsIdx)) cursor.getInt(flagsIdx) else 0
                        val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                        val canCreate = isDir && (flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE) != 0
                        val canWrite = canCreate || (flags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE) != 0
                        val canRename = (flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME) != 0
                        val canDelete = (flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0
                        return@withContext StorageCapabilities(
                            providerName = "Android SAF Provider",
                            canRead = true,
                            canWrite = canWrite,
                            canCreate = canCreate,
                            canRename = canRename,
                            canDelete = canDelete,
                            supportsCapacityQuery = true
                        )
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through to DocumentFile check
        }

        val doc = resolveDocument(directoryUri)
        val readable = doc?.exists() == true && doc.canRead()
        val writable = doc?.exists() == true && doc.canWrite()
        StorageCapabilities(
            providerName = "Android SAF Provider",
            canRead = readable,
            canWrite = writable,
            canCreate = writable,
            canRename = writable,
            canDelete = writable,
            supportsCapacityQuery = readable
        )
    }

    override suspend fun listFiles(directoryUri: Uri): Result<List<FileItem>> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            // Fast path: single Binder IPC cursor query via DocumentsContract (eliminates N*7 DocumentFile IPCs)
            val fastEntries = tryListFilesSingleCursor(directoryUri)
            if (fastEntries != null) {
                return@runSuspendCatching fastEntries
            }

            // Fallback path for non-standard SAF providers that don't support tree-child cursor queries
            val dir = resolveDocument(directoryUri)
                ?: throw IOException("Unable to access folder. Permission may have expired or USB was unplugged.")
            if (!dir.exists() || !dir.isDirectory) {
                throw IOException("Folder is no longer available. Re-mount the drive to continue.")
            }

            dir.listFiles().mapNotNull { child ->
                coroutineContext.ensureActive()
                val name = child.name ?: return@mapNotNull null
                val isDir = child.isDirectory
                val mime = if (isDir) {
                    DocumentsContract.Document.MIME_TYPE_DIR
                } else {
                    child.type ?: guessMimeType(name)
                }
                val size = if (isDir) 0L else child.length().coerceAtLeast(0L)
                val mod = child.lastModified()
                FileItem(
                    uri = child.uri,
                    uriString = child.uri.toString(),
                    name = name,
                    mimeType = mime,
                    sizeBytes = size,
                    lastModifiedMs = mod,
                    isDirectory = isDir,
                    category = FileFormatting.classifyCategory(name, mime, isDir),
                    canRead = child.canRead(),
                    canWrite = child.canWrite()
                )
            }
        }
    }

    /**
     * Resolves the SAF document ID for either a tree root URI or a nested document-within-tree URI.
     */
    private fun resolveDocumentId(directoryUri: Uri): String? {
        return try {
            if (DocumentsContract.isDocumentUri(appContext, directoryUri)) {
                DocumentsContract.getDocumentId(directoryUri)
            } else {
                DocumentsContract.getTreeDocumentId(directoryUri)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Queries all children of [directoryUri] in a single [ContentResolver.query] Binder call.
     * Returns null only if the provider does not support tree-child queries so caller can fall back.
     * SecurityException / IOException are rethrown so permission/unplug errors surface immediately.
     */
    private suspend fun tryListFilesSingleCursor(directoryUri: Uri): List<FileItem>? {
        val parentDocId = resolveDocumentId(directoryUri) ?: return null
        val childrenUri = try {
            DocumentsContract.buildChildDocumentsUriUsingTree(directoryUri, parentDocId)
        } catch (_: Exception) {
            return null
        }

        val cursor = try {
            resolver.query(childrenUri, CHILD_LIST_PROJECTION, null, null, null)
        } catch (se: SecurityException) {
            throw IOException("Storage permission expired or drive disconnected. Re-mount the folder.", se)
        } catch (_: IllegalArgumentException) {
            return null
        } catch (_: UnsupportedOperationException) {
            return null
        } ?: return null

        val items = ArrayList<FileItem>(cursor.count.coerceAtLeast(0))
        cursor.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            val flagsIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)

            if (idIdx < 0 || nameIdx < 0) return null

            while (c.moveToNext()) {
                coroutineContext.ensureActive()
                val docId = if (!c.isNull(idIdx)) c.getString(idIdx) else continue
                val name = if (!c.isNull(nameIdx)) c.getString(nameIdx) else continue
                if (docId.isNullOrEmpty() || name.isNullOrEmpty()) continue

                val rawMime = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) c.getString(mimeIdx) else null
                val isDir = rawMime == DocumentsContract.Document.MIME_TYPE_DIR
                val mime = if (isDir) {
                    DocumentsContract.Document.MIME_TYPE_DIR
                } else {
                    rawMime?.takeIf { it.isNotBlank() } ?: guessMimeType(name)
                }
                val size = if (isDir) {
                    0L
                } else if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                    c.getLong(sizeIdx).coerceAtLeast(0L)
                } else {
                    0L
                }
                val mod = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                val flags = if (flagsIdx >= 0 && !c.isNull(flagsIdx)) c.getInt(flagsIdx) else 0
                val canWrite = if (isDir) {
                    (flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE) != 0 ||
                        (flags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE) != 0
                } else {
                    (flags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE) != 0
                }

                val childUri = DocumentsContract.buildDocumentUriUsingTree(directoryUri, docId)
                items.add(
                    FileItem(
                        uri = childUri,
                        uriString = childUri.toString(),
                        name = name,
                        mimeType = mime,
                        sizeBytes = size,
                        lastModifiedMs = mod,
                        isDirectory = isDir,
                        category = FileFormatting.classifyCategory(name, mime, isDir),
                        canRead = true,
                        canWrite = canWrite
                    )
                )
            }
        }
        return items
    }

    override suspend fun queryStorageUsage(treeUri: Uri, label: String): StorageUsageInfo? =
        withContext(Dispatchers.IO) {
            // 1. Try DocumentsContract Roots cursor first (fast, metadata-only)
            try {
                val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val rootId = treeDocId.substringBefore(':')
                if (rootId.isNotBlank() && treeUri.authority != null) {
                    val rootsUri = DocumentsContract.buildRootsUri(treeUri.authority)
                    val projection = arrayOf(
                        DocumentsContract.Root.COLUMN_ROOT_ID,
                        DocumentsContract.Root.COLUMN_CAPACITY_BYTES,
                        DocumentsContract.Root.COLUMN_AVAILABLE_BYTES
                    )
                    resolver.query(rootsUri, projection, null, null, null)?.use { cursor ->
                        val idIdx = cursor.getColumnIndex(DocumentsContract.Root.COLUMN_ROOT_ID)
                        val capIdx = cursor.getColumnIndex(DocumentsContract.Root.COLUMN_CAPACITY_BYTES)
                        val availIdx = cursor.getColumnIndex(DocumentsContract.Root.COLUMN_AVAILABLE_BYTES)
                        while (cursor.moveToNext()) {
                            if (idIdx >= 0 && cursor.getString(idIdx) == rootId) {
                                val cap = if (capIdx >= 0 && !cursor.isNull(capIdx)) cursor.getLong(capIdx) else -1L
                                val avail = if (availIdx >= 0 && !cursor.isNull(availIdx)) cursor.getLong(availIdx) else -1L
                                if (cap > 0L && avail >= 0L) {
                                    val used = (cap - avail).coerceAtLeast(0L)
                                    val frac = (used.toDouble() / cap.toDouble()).toFloat().coerceIn(0f, 1f)
                                    return@withContext StorageUsageInfo(cap, avail, used, frac, label)
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Fall through to ParcelFileDescriptor + Os.fstatvfs
            }

            // 2. Fallback to ParcelFileDescriptor + Os.fstatvfs
            try {
                val doc = DocumentFile.fromTreeUri(appContext, treeUri) ?: return@withContext null
                val candidates = buildList {
                    add(doc.uri)
                    doc.listFiles().firstOrNull { it.isFile }?.uri?.let { add(it) }
                }
                for (uri in candidates) {
                    try {
                        resolver.openFileDescriptor(uri, "r")?.use { pfd ->
                            val stat = Os.fstatvfs(pfd.fileDescriptor)
                            val blockSize = if (stat.f_frsize > 0L) stat.f_frsize else stat.f_bsize
                            val total = stat.f_blocks * blockSize
                            val avail = stat.f_bavail * blockSize
                            if (total > 0L && avail in 0L..total) {
                                val used = (total - avail).coerceAtLeast(0L)
                                val frac = (used.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
                                return@withContext StorageUsageInfo(total, avail, used, frac, label)
                            }
                        }
                    } catch (_: Exception) {
                        // Next candidate
                    }
                }
            } catch (_: Exception) {
                // Provider does not expose volume statvfs
            }
            null
        }

    override suspend fun createDirectory(parentUri: Uri, rawName: String): Result<String> =
        withContext(Dispatchers.IO) {
            StorageSafetyHelpers.runSuspendCatching {
                val safeName = FileFormatting.sanitizeName(rawName, "New_Folder")
                val parent = resolveDocument(parentUri)
                    ?: throw IOException("Parent directory is not accessible.")
                val created = parent.createDirectory(safeName)
                    ?: throw IOException("Could not create folder \"$safeName\". Check write permissions.")
                created.name ?: safeName
            }
        }

    override suspend fun createFile(
        parentUri: Uri,
        rawName: String,
        initialContent: String
    ): Result<String> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val baseSafe = FileFormatting.sanitizeName(rawName, "note.txt")
            val finalName = if (baseSafe.contains('.')) baseSafe else "$baseSafe.txt"
            val parent = resolveDocument(parentUri)
                ?: throw IOException("Parent directory is not accessible.")
            val unique = StorageSafetyHelpers.resolveUniqueSafName(parent, finalName)
            val mime = if (unique.endsWith(".md", ignoreCase = true)) "text/markdown" else "text/plain"
            val created = parent.createFile(mime, unique)
                ?: throw IOException("Could not create file \"$unique\".")
            if (initialContent.isNotEmpty()) {
                StorageSafetyHelpers.openSafOutputStreamSafe(resolver, created.uri).use { handle ->
                    handle.outputStream.write(initialContent.toByteArray(Charsets.UTF_8))
                    handle.syncAndFlush()
                }
            }
            created.name ?: unique
        }
    }

    override suspend fun rename(itemUri: Uri, newRawName: String): Result<Boolean> =
        withContext(Dispatchers.IO) {
            StorageSafetyHelpers.runSuspendCatching {
                val safeName = FileFormatting.sanitizeName(newRawName)
                val target = resolveDocument(itemUri)
                    ?: throw IOException("Item is no longer accessible.")
                if (!target.renameTo(safeName)) {
                    throw IOException("Rename failed. Target name may already exist or volume is read-only.")
                }
                true
            }
        }

    override suspend fun batchRename(
        items: List<FileItem>,
        prefix: String,
        suffix: String,
        appendCounter: Boolean
    ): Result<Int> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            var renamedCount = 0
            items.forEachIndexed { idx, item ->
                coroutineContext.ensureActive()
                val newName = FileFormatting.applyBatchRenamePattern(
                    originalName = item.name,
                    isDirectory = item.isDirectory,
                    prefix = prefix,
                    suffix = suffix,
                    index = idx + 1,
                    appendCounter = appendCounter
                )
                val target = resolveDocument(item.uri)
                if (target != null && newName != item.name && target.renameTo(newName)) {
                    renamedCount++
                }
            }
            renamedCount
        }
    }

    override suspend fun delete(items: List<FileItem>): Result<Int> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            var deletedCount = 0
            for (item in items) {
                coroutineContext.ensureActive()
                val doc = resolveDocument(item.uri)
                if (doc != null && doc.delete()) {
                    deletedCount++
                }
            }
            if (items.isNotEmpty() && deletedCount == 0) {
                throw IOException("Unable to delete \"${items.first().name}\" on SAF volume. Check write permissions.")
            }
            deletedCount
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
        StorageSafetyHelpers.runSuspendCatching {
            val destDir = resolveDocument(destinationDirUri)
                ?: throw IOException("Destination folder is not accessible.")
            if (!destDir.exists() || !destDir.isDirectory || !destDir.canWrite()) {
                throw IOException("Destination folder is read-only or unavailable.")
            }

            val sourceDocs = items.mapNotNull { resolveDocument(it.uri) }
            val stats = calculateRecursiveStats(sourceDocs)
            val totalFiles = stats.first.coerceAtLeast(1)
            val totalBytes = stats.second

            val startMs = SystemClock.elapsedRealtime()
            var completedFiles = 0
            var bytesTransferred = 0L
            var lastUiEmitMs = 0L

            fun emitProgress(currentName: String, force: Boolean = false) {
                val now = SystemClock.elapsedRealtime()
                if (!force && lastUiEmitMs > 0L && (now - lastUiEmitMs) < 150L) return
                lastUiEmitMs = now
                val elapsedMs = (now - startMs).coerceAtLeast(1L)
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

            val visitedSourceDirs = HashSet<String>()
            val targetChildrenCache = HashMap<String, MutableMap<String, DocumentFile>>()

            fun cachedChildrenFor(parent: DocumentFile): MutableMap<String, DocumentFile> {
                return targetChildrenCache.getOrPut(parent.uri.toString()) {
                    val map = HashMap<String, DocumentFile>()
                    parent.listFiles().forEach { child ->
                        val childName = child.name
                        if (!childName.isNullOrBlank()) map[childName] = child
                    }
                    map
                }
            }

            suspend fun copyRecursive(source: DocumentFile, targetParent: DocumentFile) {
                coroutineContext.ensureActive()
                val safeName = FileFormatting.sanitizeName(source.name ?: "item")

                if (source.isDirectory) {
                    if (isSameOrDescendantSafUri(source.uri, targetParent.uri)) {
                        throw IOException("Cannot transfer folder \"$safeName\" into itself or a subfolder.")
                    }
                    val visitKey = providerScopedKey(source.uri)
                    if (!visitedSourceDirs.add(visitKey)) return
                    val parentMap = cachedChildrenFor(targetParent)
                    val existingSubDir = parentMap[safeName]?.takeIf { it.isDirectory }
                    val subDir = existingSubDir ?: targetParent.createDirectory(safeName)?.also { created ->
                        parentMap[safeName] = created
                        targetChildrenCache.putIfAbsent(created.uri.toString(), HashMap())
                    } ?: throw IOException("Unable to create subfolder \"$safeName\"")
                    for (child in source.listFiles()) {
                        copyRecursive(child, subDir)
                    }
                    if (mode == TransferMode.MOVE) source.delete()
                    return
                }

                emitProgress(safeName)
                val parentMap = cachedChildrenFor(targetParent)
                val targetName = if (safeName !in parentMap) {
                    safeName
                } else {
                    com.example.data.transfer.ConflictNameGenerator.generateUniqueName(safeName, parentMap.keys)
                }
                val mime = source.type ?: StorageSafetyHelpers.guessMimeType(targetName)
                val destFile = targetParent.createFile(mime, targetName)
                    ?: throw IOException("Unable to create \"$targetName\" on destination.")
                parentMap[targetName] = destFile

                try {
                    val buffer = ByteArray(BUFFER_SIZE_BYTES)
                    val input = resolver.openInputStream(source.uri)
                        ?: throw IOException("Stream unavailable for \"$safeName\" (drive unplugged?)")
                    input.use { rawIn ->
                        StorageSafetyHelpers.openSafOutputStreamSafe(resolver, destFile.uri).use { outHandle ->
                            BufferedInputStream(rawIn, BUFFER_SIZE_BYTES).use { bis ->
                                BufferedOutputStream(outHandle.outputStream, BUFFER_SIZE_BYTES).use { bos ->
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val read = bis.read(buffer)
                                        if (read <= 0) break
                                        bos.write(buffer, 0, read)
                                        bytesTransferred += read
                                        emitProgress(safeName)
                                    }
                                    bos.flush()
                                    outHandle.syncAndFlush()
                                }
                            }
                        }
                    }

                    completedFiles++
                    emitProgress(safeName)
                    if (mode == TransferMode.MOVE) source.delete()
                } catch (ce: CancellationException) {
                    runCatching { destFile.delete() }
                    parentMap.remove(targetName)
                    throw ce
                } catch (t: Throwable) {
                    runCatching { destFile.delete() }
                    parentMap.remove(targetName)
                    throw t
                }
            }

            for (doc in sourceDocs) {
                copyRecursive(doc, destDir)
            }
            emitProgress(sourceDocs.lastOrNull()?.name ?: "Done", force = true)
            completedFiles
        }
    }

    override suspend fun compressToZip(
        items: List<FileItem>,
        destinationDirUri: Uri,
        archiveRawName: String,
        onProgress: (TransferProgressState) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val destDir = resolveDocument(destinationDirUri)
                ?: throw IOException("Current folder is not writable.")
            val cleanBase = FileFormatting.sanitizeName(archiveRawName, "archive")
            val zipFileName = if (cleanBase.endsWith(".zip", ignoreCase = true)) cleanBase else "$cleanBase.zip"
            val uniqueZipName = StorageSafetyHelpers.resolveUniqueSafName(destDir, zipFileName)

            val sourceDocs = items.mapNotNull { resolveDocument(it.uri) }
            val stats = calculateRecursiveStats(sourceDocs)
            val totalFiles = stats.first.coerceAtLeast(1)
            val totalBytes = stats.second

            val zipDoc = destDir.createFile("application/zip", uniqueZipName)
                ?: throw IOException("Unable to create archive \"$uniqueZipName\".")

            val startMs = SystemClock.elapsedRealtime()
            var completedFiles = 0
            var bytesProcessed = 0L

            fun emitProgress(currentName: String) {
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
                        currentFileName = currentName,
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
                StorageSafetyHelpers.openSafOutputStreamSafe(resolver, zipDoc.uri).use { outHandle ->
                    val buffer = ByteArray(BUFFER_SIZE_BYTES)
                    var lastEmitMs = 0L

                    val visitedDirs = HashSet<String>()
                    ZipOutputStream(BufferedOutputStream(outHandle.outputStream, BUFFER_SIZE_BYTES)).use { zos ->
                        suspend fun writeEntry(doc: DocumentFile, pathPrefix: String) {
                            coroutineContext.ensureActive()
                            if (doc.uri == zipDoc.uri) return
                            val safeName = FileFormatting.sanitizeName(doc.name ?: "entry")
                            val entryPath = if (pathPrefix.isEmpty()) safeName else "$pathPrefix/$safeName"

                            if (doc.isDirectory) {
                                if (!visitedDirs.add(providerScopedKey(doc.uri))) return
                                val children = doc.listFiles()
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
                            val input = resolver.openInputStream(doc.uri)
                                ?: throw IOException("Cannot read \"$safeName\" while zipping.")
                            BufferedInputStream(input, BUFFER_SIZE_BYTES).use { bis ->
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

                        for (doc in sourceDocs) {
                            writeEntry(doc, "")
                        }
                        zos.finish()
                        zos.flush()
                        outHandle.syncAndFlush()
                    }
                }
                uniqueZipName
            } catch (ce: CancellationException) {
                runCatching { zipDoc.delete() }
                throw ce
            } catch (t: Throwable) {
                runCatching { zipDoc.delete() }
                throw t
            }
        }
    }

    override suspend fun extractZip(
        zipItem: FileItem,
        destinationDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val destRoot = resolveDocument(destinationDirUri)
                ?: throw IOException("Destination folder is not writable.")
            val folderBase = FileFormatting.sanitizeName(
                zipItem.name.substringBeforeLast('.'),
                "extracted_archive"
            )
            val extractTargetDir = destRoot.findFile(folderBase)?.takeIf { it.isDirectory }
                ?: destRoot.createDirectory(folderBase)
                ?: throw IOException("Unable to create extraction folder \"$folderBase\".")

            val startMs = SystemClock.elapsedRealtime()
            var extractedCount = 0
            var bytesExtracted = 0L
            val totalHintBytes = zipItem.sizeBytes.coerceAtLeast(1L)
            val buffer = ByteArray(BUFFER_SIZE_BYTES)
            var lastEmitMs = 0L

            fun emitProgress(entryName: String) {
                val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                val elapsedSec = elapsedMs / 1000.0
                val mbps = (bytesExtracted / (1024.0 * 1024.0)) / elapsedSec
                onProgress(
                    TransferProgressState(
                        isActive = true,
                        mode = TransferMode.ZIP_EXTRACT,
                        currentFileName = entryName,
                        completedFiles = extractedCount,
                        totalFiles = extractedCount + 1,
                        bytesTransferred = bytesExtracted.coerceAtMost(totalHintBytes),
                        totalBytes = totalHintBytes,
                        speedMBps = mbps,
                        elapsedMs = elapsedMs,
                        estimatedRemainingMs = null
                    )
                )
            }

            val rawIn = resolver.openInputStream(zipItem.uri)
                ?: throw IOException("Unable to open ZIP file \"${zipItem.name}\".")

            val guard = ArchiveExtractionGuard()
            ZipInputStream(BufferedInputStream(rawIn, BUFFER_SIZE_BYTES)).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    coroutineContext.ensureActive()
                    guard.recordEntryOpened()
                    val validation = guard.validateEntryPath(entry.name.orEmpty())
                    if (validation !is EntryValidationResult.Safe || validation.segments.isEmpty()) {
                        // Strict Zip-Slip / Windows drive / null-byte / depth protection
                        zis.closeEntry()
                        entry = zis.nextEntry
                        continue
                    }

                    val safeSegments = validation.segments
                    if (entry.isDirectory || entry.name.endsWith("/")) {
                        ensureNestedDir(extractTargetDir, safeSegments)
                    } else {
                        val parentSegments = safeSegments.dropLast(1)
                        val fileName = safeSegments.last()
                        val parentDir = ensureNestedDir(extractTargetDir, parentSegments)
                        val uniqueName = StorageSafetyHelpers.resolveUniqueSafName(parentDir, fileName)
                        val outDoc = parentDir.createFile(StorageSafetyHelpers.guessMimeType(uniqueName), uniqueName)
                            ?: throw IOException("Failed to create extracted file \"$uniqueName\".")

                        emitProgress(uniqueName)
                        val compressedHint = entry.compressedSize
                        var entryBytes = 0L
                        try {
                            StorageSafetyHelpers.openSafOutputStreamSafe(resolver, outDoc.uri).use { outHandle ->
                                BufferedOutputStream(outHandle.outputStream, BUFFER_SIZE_BYTES).use { bos ->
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
                                            emitProgress(uniqueName)
                                        }
                                    }
                                    bos.flush()
                                    outHandle.syncAndFlush()
                                }
                            }
                            extractedCount++
                        } catch (t: Throwable) {
                            runCatching { outDoc.delete() }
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

    override suspend fun computeChecksums(fileUri: Uri): Result<FileHashes> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val md5 = MessageDigest.getInstance("MD5")
            val sha1 = MessageDigest.getInstance("SHA-1")
            val sha256 = MessageDigest.getInstance("SHA-256")
            val crc32 = java.util.zip.CRC32()
            val buffer = ByteArray(BUFFER_SIZE_BYTES)
            val input = resolver.openInputStream(fileUri)
                ?: throw IOException("Cannot read file stream for checksum verification.")
            BufferedInputStream(input, BUFFER_SIZE_BYTES).use { bis ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = bis.read(buffer)
                    if (read <= 0) break
                    md5.update(buffer, 0, read)
                    sha1.update(buffer, 0, read)
                    sha256.update(buffer, 0, read)
                    crc32.update(buffer, 0, read)
                }
            }
            FileHashes(
                md5 = md5.digest().joinToString("") { String.format(java.util.Locale.US, "%02x", it) },
                sha1 = sha1.digest().joinToString("") { String.format(java.util.Locale.US, "%02x", it) },
                sha256 = sha256.digest().joinToString("") { String.format(java.util.Locale.US, "%02x", it) },
                crc32 = String.format(java.util.Locale.US, "%08x", crc32.value)
            )
        }
    }

    override suspend fun calculateFolderSize(dirUri: Uri): Result<FolderSizeStats> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val startDocId = resolveDocumentId(dirUri)
            val authority = dirUri.authority.orEmpty()
            if (startDocId != null) {
                var bytes = 0L
                var files = 0
                var folders = 0
                val visited = HashSet<String>()
                val queue = ArrayDeque<String>()
                visited.add("$authority|$startDocId")
                queue.add(startDocId)
                var usedFastPath = false

                while (queue.isNotEmpty()) {
                    coroutineContext.ensureActive()
                    val currentId = queue.removeFirst()
                    val childrenUri = try {
                        DocumentsContract.buildChildDocumentsUriUsingTree(dirUri, currentId)
                    } catch (_: Exception) {
                        null
                    } ?: continue

                    val cursor = try {
                        resolver.query(childrenUri, FOLDER_SIZE_PROJECTION, null, null, null)
                    } catch (_: Exception) {
                        null
                    }

                    if (cursor != null) {
                        usedFastPath = true
                        cursor.use { c ->
                            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                            val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                            while (c.moveToNext()) {
                                coroutineContext.ensureActive()
                                val mime = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) c.getString(mimeIdx) else null
                                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                    if (idIdx >= 0 && !c.isNull(idIdx)) {
                                        val childId = c.getString(idIdx)
                                        if (visited.add("$authority|$childId")) {
                                            folders++
                                            queue.add(childId)
                                        }
                                    } else {
                                        folders++
                                    }
                                } else {
                                    files++
                                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                                        bytes = TransferPreflightValidator.saturatedAdd(
                                            bytes,
                                            c.getLong(sizeIdx).coerceAtLeast(0L)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (usedFastPath) {
                    return@runSuspendCatching FolderSizeStats(totalBytes = bytes, fileCount = files, folderCount = folders)
                }
            }

            // Fallback via DocumentFile with provider-scoped cycle detection
            val root = resolveDocument(dirUri)
                ?: throw IOException("Folder is no longer accessible.")
            var bytes = 0L
            var files = 0
            var folders = 0
            val visitedFallback = HashSet<String>()

            suspend fun walk(doc: DocumentFile) {
                coroutineContext.ensureActive()
                if (!visitedFallback.add(providerScopedKey(doc.uri))) return
                for (child in doc.listFiles()) {
                    if (child.isDirectory) {
                        folders++
                        walk(child)
                    } else {
                        files++
                        bytes = TransferPreflightValidator.saturatedAdd(bytes, child.length().coerceAtLeast(0L))
                    }
                }
            }

            walk(root)
            FolderSizeStats(totalBytes = bytes, fileCount = files, folderCount = folders)
        }
    }

    override suspend fun loadDownsampledBitmap(uri: Uri, targetPx: Int, useCache: Boolean): Bitmap? =
        withContext(Dispatchers.IO) {
            val cacheKey = "${uri}_$targetPx"
            if (useCache) {
                thumbnailCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return@withContext it }
            }
            try {
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, boundsOpts)
                }
                val rawW = boundsOpts.outWidth
                val rawH = boundsOpts.outHeight
                if (rawW <= 0 || rawH <= 0) return@withContext null

                var sampleSize = 1
                while ((rawW / (sampleSize * 2)) >= targetPx && (rawH / (sampleSize * 2)) >= targetPx) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = if (targetPx <= 256) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                }
                val bitmap = resolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)
                }
                if (bitmap != null && useCache) {
                    thumbnailCache.put(cacheKey, bitmap)
                }
                bitmap
            } catch (_: Throwable) {
                null
            }
        }

    override suspend fun readTextPreview(uri: Uri, maxBytes: Int): Result<String> =
        withContext(Dispatchers.IO) {
            StorageSafetyHelpers.runSuspendCatching {
                val input = resolver.openInputStream(uri)
                    ?: throw IOException("Unable to read text file.")
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                BufferedInputStream(input, 16 * 1024).use { bis ->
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
        val resolvedMime = item.mimeType.takeIf { it.isNotBlank() && it != "*/*" }
            ?: StorageSafetyHelpers.guessMimeType(item.name)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(item.uri, resolvedMime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(viewIntent, "Open ${item.name} with…").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    override fun buildShareFileIntent(item: FileItem): Intent {
        val resolvedMime = item.mimeType.takeIf { it.isNotBlank() && it != "*/*" }
            ?: StorageSafetyHelpers.guessMimeType(item.name)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            putExtra(Intent.EXTRA_STREAM, item.uri)
            putExtra(Intent.EXTRA_TITLE, item.name)
            clipData = android.content.ClipData.newRawUri(item.name, item.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(shareIntent, "Share ${item.name}").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun providerScopedKey(uri: Uri): String {
        val authority = uri.authority.orEmpty()
        val docId = resolveDocumentId(uri)
        return if (docId != null) "$authority|$docId" else uri.toString()
    }

    private fun isSameOrDescendantSafUri(sourceUri: Uri, destUri: Uri): Boolean {
        if (sourceUri == destUri) return true
        if (sourceUri.authority != destUri.authority) return false
        val srcId = resolveDocumentId(sourceUri) ?: return false
        val dstId = resolveDocumentId(destUri) ?: return false
        return TransferPathSafety.isSameOrDescendantSafDocId(srcId, dstId)
    }

    private fun ensureNestedDir(root: DocumentFile, segments: List<String>): DocumentFile {
        var current = root
        for (segment in segments) {
            current = current.findFile(segment)?.takeIf { it.isDirectory }
                ?: current.createDirectory(segment)
                ?: throw IOException("Unable to create directory \"$segment\"")
        }
        return current
    }

    private fun calculateRecursiveStats(docs: List<DocumentFile>): Pair<Int, Long> {
        var files = 0
        var bytes = 0L
        val visited = HashSet<String>()
        fun walk(doc: DocumentFile) {
            if (doc.isDirectory) {
                if (!visited.add(providerScopedKey(doc.uri))) return
                doc.listFiles().forEach { walk(it) }
            } else {
                files++
                bytes = TransferPreflightValidator.saturatedAdd(bytes, doc.length().coerceAtLeast(0L))
            }
        }
        docs.forEach { walk(it) }
        return files to bytes
    }

    private fun guessMimeType(fileName: String): String = StorageSafetyHelpers.guessMimeType(fileName)

    companion object {
        private const val BUFFER_SIZE_BYTES = 262_144 // 256 KB high-speed streaming buffer
        private const val MAX_THUMBNAIL_CACHE_KB = 16 * 1024 // 16 MB bounded LRU cache

        private val CHILD_LIST_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS
        )

        private val FOLDER_SIZE_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
    }
}

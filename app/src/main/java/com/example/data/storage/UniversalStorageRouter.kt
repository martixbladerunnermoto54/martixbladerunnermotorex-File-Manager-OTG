package com.example.data.storage

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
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
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/**
 * Unified 3-tier storage router implementing [OtgVolumeEngine] across:
 * - **Tier 1:** Direct OS-mounted local & removable volumes (`file://` -> [LocalFileStorageEngine])
 * - **Tier 2:** Android Storage Access Framework (`content://` -> [SafStorageEngine])
 * - **Tier 3:** Pure-Kotlin Direct USB Host BOT/SCSI userspace storage (`usb://` -> [UsbBlockStorageEngine])
 *
 * Bridges cross-provider transfers across all three tiers (`file://` <-> `content://` <-> `usb://`)
 * using bounded 64 KiB streaming buffers, atomic temp-file writes, and zero-loss move semantics.
 */
class UniversalStorageRouter(context: Context) : OtgVolumeEngine {

    private val appContext: Context = context.applicationContext
    private val safEngine = SafStorageEngine(appContext)
    private val localEngine = LocalFileStorageEngine(appContext)
    val usbEngine = UsbBlockStorageEngine(appContext)
    private val resolver = appContext.contentResolver

    private fun engineFor(uri: Uri): OtgVolumeEngine = when (uri.scheme) {
        "file" -> localEngine
        UsbBlockStorageEngine.USB_SCHEME -> usbEngine
        else -> safEngine
    }

    /**
     * Opens a readable [InputStream] across all 3 tiers (`file://`, `content://`, `usb://`).
     */
    fun openInputStream(uri: Uri): InputStream? = when (uri.scheme) {
        "file" -> localEngine.uriToFile(uri)?.takeIf { it.exists() && it.isFile }?.let { FileInputStream(it) }
        UsbBlockStorageEngine.USB_SCHEME -> usbEngine.openInputStream(uri)
        else -> resolver.openInputStream(uri)
    }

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

    override suspend fun rename(itemUri: Uri, newRawName: String): Result<Boolean> {
        if (isMediaStoreUri(itemUri)) {
            return renameMediaStoreUri(itemUri, newRawName)
        }
        return engineFor(itemUri).rename(itemUri, newRawName)
    }

    override suspend fun batchRename(
        items: List<FileItem>,
        prefix: String,
        suffix: String,
        appendCounter: Boolean
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            if (items.isEmpty()) return@withContext Result.success(0)
            val fileItems = items.filter { it.uri.scheme == "file" }
            val usbItems = items.filter { it.uri.scheme == UsbBlockStorageEngine.USB_SCHEME }
            val safItems = items.filter { it.uri.scheme != "file" && it.uri.scheme != UsbBlockStorageEngine.USB_SCHEME }
            var renamed = 0
            if (fileItems.isNotEmpty()) {
                renamed += localEngine.batchRename(fileItems, prefix, suffix, appendCounter).getOrThrow()
            }
            if (usbItems.isNotEmpty()) {
                renamed += usbEngine.batchRename(usbItems, prefix, suffix, appendCounter).getOrThrow()
            }
            if (safItems.isNotEmpty()) {
                renamed += safEngine.batchRename(safItems, prefix, suffix, appendCounter).getOrThrow()
            }
            Result.success(renamed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun delete(items: List<FileItem>): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val fileItems = items.filter { it.uri.scheme == "file" }
            val usbItems = items.filter { it.uri.scheme == UsbBlockStorageEngine.USB_SCHEME }
            val mediaItems = items.filter { isMediaStoreUri(it.uri) }
            val safItems = items.filter {
                it.uri.scheme != "file" &&
                    it.uri.scheme != UsbBlockStorageEngine.USB_SCHEME &&
                    !isMediaStoreUri(it.uri)
            }
            var total = 0
            if (fileItems.isNotEmpty()) total += localEngine.delete(fileItems).getOrThrow()
            if (usbItems.isNotEmpty()) total += usbEngine.delete(usbItems).getOrThrow()
            if (mediaItems.isNotEmpty()) total += deleteMediaStoreItems(mediaItems)
            if (safItems.isNotEmpty()) total += safEngine.delete(safItems).getOrThrow()
            if (items.isNotEmpty() && total == 0) {
                throw IOException("Unable to delete \"${items.first().name}\". Storage may be read-only or permission denied.")
            }
            Result.success(total)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun isMediaStoreUri(uri: Uri): Boolean =
        uri.scheme == "content" && uri.authority == "media"

    private fun resolveMediaStoreLocalFile(uri: Uri): File? {
        return runCatching {
            resolver.query(uri, arrayOf("_data"), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex("_data")
                    val path = if (idx >= 0 && !cursor.isNull(idx)) cursor.getString(idx) else null
                    path?.takeIf { it.isNotBlank() }?.let { File(it) }
                } else null
            }
        }.getOrNull()
    }

    private suspend fun renameMediaStoreUri(itemUri: Uri, newRawName: String): Result<Boolean> =
        withContext(Dispatchers.IO) {
            StorageSafetyHelpers.runSuspendCatching {
                val safeName = FileFormatting.sanitizeName(newRawName)
                val localFile = resolveMediaStoreLocalFile(itemUri)
                if (localFile != null && localFile.exists()) {
                    val parent = localFile.parentFile ?: throw IOException("Parent folder unavailable.")
                    val dest = File(parent, safeName)
                    if (dest.exists()) throw IOException("\"$safeName\" already exists.")
                    if (localFile.renameTo(dest)) {
                        runCatching {
                            android.media.MediaScannerConnection.scanFile(
                                appContext,
                                arrayOf(localFile.absolutePath, dest.absolutePath),
                                null,
                                null
                            )
                        }
                        return@runSuspendCatching true
                    }
                }
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                }
                val updated = runCatching { resolver.update(itemUri, values, null, null) }.getOrDefault(0)
                if (updated <= 0) {
                    throw IOException("Rename failed. Grant All Files Access or open from Internal Storage to rename.")
                }
                true
            }
        }

    private suspend fun deleteMediaStoreItems(items: List<FileItem>): Int {
        var deleted = 0
        for (item in items) {
            coroutineContext.ensureActive()
            val localFile = resolveMediaStoreLocalFile(item.uri)
            val removedOnDisk = if (localFile != null && localFile.exists()) {
                localFile.deleteRecursively()
            } else false
            val removedInResolver = runCatching { resolver.delete(item.uri, null, null) > 0 }.getOrDefault(false)
            if (removedOnDisk || removedInResolver) {
                deleted++
            }
        }
        return deleted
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
        val destScheme = destinationDirUri.scheme
        val allSameScheme = items.all { it.uri.scheme == destScheme }

        return when {
            allSameScheme && destScheme == "file" ->
                localEngine.transferItems(items, destinationDirUri, mode, onProgress)
            allSameScheme && destScheme == UsbBlockStorageEngine.USB_SCHEME ->
                usbEngine.transferItems(items, destinationDirUri, mode, onProgress)
            allSameScheme && destScheme != "file" && destScheme != UsbBlockStorageEngine.USB_SCHEME ->
                safEngine.transferItems(items, destinationDirUri, mode, onProgress)
            else -> transferCrossProvider(items, destinationDirUri, mode, onProgress)
        }
    }

    /**
     * Streams files and folders across `file://` <-> `content://` <-> `usb://` boundaries
     * using bounded 64 KiB buffers.
     */
    private suspend fun transferCrossProvider(
        items: List<FileItem>,
        destinationDirUri: Uri,
        mode: TransferMode,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val destScheme = destinationDirUri.scheme
            var countedFiles = 0
            var countedBytes = 0L
            val countedDirs = HashSet<String>()
            suspend fun countRecursive(entry: FileItem) {
                coroutineContext.ensureActive()
                if (entry.isDirectory) {
                    val key = entry.uri.toString()
                    if (!countedDirs.add(key)) return
                    val children = listFiles(entry.uri).getOrDefault(emptyList())
                    for (child in children) countRecursive(child)
                } else {
                    countedFiles++
                    countedBytes = TransferPreflightValidator.saturatedAdd(countedBytes, entry.sizeBytes.coerceAtLeast(0L))
                }
            }
            for (item in items) countRecursive(item)
            val totalFiles = countedFiles.coerceAtLeast(1)
            val totalBytes = countedBytes
            val startMs = SystemClock.elapsedRealtime()
            var completedFiles = 0
            var bytesTransferred = 0L
            val copiedDirs = HashSet<String>()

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
                    if (isSameOrDescendantTarget(item.uri, targetDirUri)) {
                        throw IOException("Cannot transfer folder \"$safeName\" into itself.")
                    }
                    if (!copiedDirs.add(item.uri.toString())) return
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
                    openInputStream(item.uri)
                        ?: throw IOException("Source stream unavailable for \"$safeName\".")
                }

                when (destScheme) {
                    "file" -> {
                        val parentDir = localEngine.uriToFile(targetDirUri)
                            ?: throw IOException("Local destination folder unavailable.")
                        val finalDest = StorageSafetyHelpers.resolveUniqueLocalFile(parentDir, safeName)
                        val tempDest = File(parentDir, ".${finalDest.name}.${System.nanoTime()}.bladerunner_tmp")
                        try {
                            openSrc().use { sourceStream ->
                                BufferedInputStream(sourceStream, BUFFER_SIZE_BYTES).use { bis ->
                                    FileOutputStream(tempDest).use { rawFos ->
                                        BufferedOutputStream(rawFos, BUFFER_SIZE_BYTES).use { bos ->
                                            while (true) {
                                                coroutineContext.ensureActive()
                                                val read = bis.read(buffer)
                                                if (read <= 0) break
                                                bos.write(buffer, 0, read)
                                                bytesTransferred = TransferPreflightValidator.saturatedAdd(bytesTransferred, read.toLong())
                                                val now = SystemClock.elapsedRealtime()
                                                if (now - lastEmitMs >= 150L) {
                                                    lastEmitMs = now
                                                    emitProgress(safeName)
                                                }
                                            }
                                            bos.flush()
                                        }
                                        runCatching { rawFos.fd.sync() }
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
                    }

                    UsbBlockStorageEngine.USB_SCHEME -> {
                        val baseBytes = bytesTransferred
                        openSrc().use { sourceStream ->
                            BufferedInputStream(sourceStream, BUFFER_SIZE_BYTES).use { bis ->
                                usbEngine.writeStreamToUsb(
                                    parentDirUri = targetDirUri,
                                    fileName = safeName,
                                    inputStream = bis,
                                    expectedSizeBytes = item.sizeBytes
                                ) { written ->
                                    bytesTransferred = baseBytes + written
                                    val now = SystemClock.elapsedRealtime()
                                    if (now - lastEmitMs >= 150L) {
                                        lastEmitMs = now
                                        emitProgress(safeName)
                                    }
                                }
                            }
                        }
                        completedFiles++
                        emitProgress(safeName)
                        if (mode == TransferMode.MOVE) delete(listOf(item))
                    }

                    else -> {
                        val destDocDir = StorageSafetyHelpers.resolveSafDocument(appContext, targetDirUri)
                            ?: throw IOException("SAF destination folder unavailable.")
                        val uniqueName = StorageSafetyHelpers.resolveUniqueSafName(destDocDir, safeName)
                        val mime = item.mimeType.takeIf { it.isNotBlank() && it != "*/*" }
                            ?: StorageSafetyHelpers.guessMimeType(uniqueName)
                        val destDoc = destDocDir.createFile(mime, uniqueName)
                            ?: throw IOException("Cannot create \"$uniqueName\" on SAF volume.")
                        try {
                            openSrc().use { sourceStream ->
                                StorageSafetyHelpers.openSafOutputStreamSafe(resolver, destDoc.uri).use { outHandle ->
                                    BufferedInputStream(sourceStream, BUFFER_SIZE_BYTES).use { bis ->
                                        BufferedOutputStream(outHandle.outputStream, BUFFER_SIZE_BYTES).use { bos ->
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
                                            outHandle.syncAndFlush()
                                        }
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
            }

            for (item in items) {
                copyItemToDest(item, destinationDirUri)
            }
            Result.success(completedFiles)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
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

    private fun isSameOrDescendantTarget(sourceDirUri: Uri, destDirUri: Uri): Boolean {
        if (sourceDirUri == destDirUri) return true
        if (sourceDirUri.scheme == "file" && destDirUri.scheme == "file") {
            val src = localEngine.uriToFile(sourceDirUri) ?: return false
            val dst = localEngine.uriToFile(destDirUri) ?: return false
            return StorageSafetyHelpers.isSameOrDescendantLocalDir(src, dst)
        }
        if (sourceDirUri.scheme == UsbBlockStorageEngine.USB_SCHEME &&
            destDirUri.scheme == UsbBlockStorageEngine.USB_SCHEME
        ) {
            val src = UsbBlockStorageEngine.parseUsbUri(sourceDirUri) ?: return false
            val dst = UsbBlockStorageEngine.parseUsbUri(destDirUri) ?: return false
            return StorageSafetyHelpers.isSameOrDescendantUsbPath(
                src.deviceId, src.partitionIndex, src.path,
                dst.deviceId, dst.partitionIndex, dst.path
            )
        }
        return false
    }

    private fun findChildDirUri(parentUri: Uri, childName: String): Uri? {
        return when (parentUri.scheme) {
            "file" -> {
                val parent = localEngine.uriToFile(parentUri) ?: return null
                val child = File(parent, childName)
                if (child.exists() && child.isDirectory) Uri.fromFile(child) else null
            }
            UsbBlockStorageEngine.USB_SCHEME -> {
                val parsed = UsbBlockStorageEngine.parseUsbUri(parentUri) ?: return null
                val nextPath = if (parsed.path == "/") "/$childName" else "${parsed.path}/$childName"
                UsbBlockStorageEngine.buildUsbUri(parsed.deviceId, parsed.partitionIndex, nextPath)
            }
            else -> {
                val parentDoc = StorageSafetyHelpers.resolveSafDocument(appContext, parentUri) ?: return null
                parentDoc.findFile(childName)?.takeIf { it.isDirectory }?.uri
            }
        }
    }

    companion object {
        private const val BUFFER_SIZE_BYTES = 65536
    }
}

package com.example.data.storage

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.transfer.TransferVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

class UniversalStorageRouter(
    val context: Context,
    val usbEngine: UsbBlockStorageEngine
) {
    val writeRouteResolver = WriteRouteResolver(context, usbEngine)

    suspend fun listDirectory(dirUri: Uri, showHidden: Boolean = false): Result<List<FileItem>> =
        withContext(Dispatchers.IO) {
            StorageSafetyHelpers.runSuspendCatching {
                val items = when (dirUri.scheme) {
                    "file" -> {
                        val dir = File(dirUri.path.orEmpty())
                        if (!dir.exists() || !dir.isDirectory) {
                            throw IOException("Folder does not exist: ${dir.absolutePath}")
                        }
                        val list = dir.listFiles() ?: throw IOException("Cannot read folder (permission required).")
                        list.map { fileToFileItem(it) }
                    }
                    UsbBlockStorageEngine.USB_SCHEME -> {
                        usbEngine.listFiles(dirUri).getOrThrow()
                    }
                    "content" -> {
                        val doc = DocumentFile.fromTreeUri(context, dirUri)
                            ?: StorageSafetyHelpers.resolveSafDocument(context, dirUri)
                            ?: throw IOException("SAF folder is no longer accessible.")
                        doc.listFiles().mapNotNull { child ->
                            val name = child.name ?: return@mapNotNull null
                            val mime = child.type ?: if (child.isDirectory) "vnd.android.document/directory" else guessMime(name, false)
                            FileItem(
                                uri = child.uri,
                                uriString = child.uri.toString(),
                                name = name,
                                mimeType = mime,
                                sizeBytes = if (child.isDirectory) 0L else child.length().coerceAtLeast(0L),
                                lastModifiedMs = child.lastModified(),
                                isDirectory = child.isDirectory,
                                category = FileFormatting.classifyCategory(name, mime, child.isDirectory),
                                canRead = child.canRead(),
                                canWrite = child.canWrite()
                            )
                        }
                    }
                    else -> throw IOException("Unsupported URI scheme: ${dirUri.scheme}")
                }
                val filtered = if (showHidden) items else items.filterNot { it.isHidden }
                filtered.sortedWith(compareByDescending<FileItem> { it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) })
            }
        }

    fun openInputStream(uri: Uri): InputStream? = when (uri.scheme) {
        "file" -> runCatching { FileInputStream(File(uri.path.orEmpty())) }.getOrNull()
        UsbBlockStorageEngine.USB_SCHEME -> usbEngine.openInputStream(uri)
        "content" -> runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
        else -> null
    }

    suspend fun createFolder(parentDirUri: Uri, rawName: String): Result<String> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val safeName = FileFormatting.sanitizeName(rawName)
            when (parentDirUri.scheme) {
                "file" -> {
                    val parent = File(parentDirUri.path.orEmpty())
                    val target = File(parent, safeName)
                    if (target.exists()) throw IOException("Folder \"$safeName\" already exists.")
                    if (!target.mkdirs()) throw IOException("Could not create folder \"$safeName\".")
                    safeName
                }
                UsbBlockStorageEngine.USB_SCHEME -> {
                    usbEngine.createDirectory(parentDirUri, safeName)
                    safeName
                }
                "content" -> {
                    val parent = StorageSafetyHelpers.resolveSafDocument(context, parentDirUri)
                        ?: throw IOException("SAF folder unavailable.")
                    val created = parent.createDirectory(safeName)
                        ?: throw IOException("Could not create folder \"$safeName\".")
                    created.name ?: safeName
                }
                else -> throw IOException("Unsupported storage scheme.")
            }
        }
    }

    suspend fun renameItem(item: FileItem, rawNewName: String): Result<String> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val safeName = FileFormatting.sanitizeName(rawNewName)
            when (item.uri.scheme) {
                "file" -> {
                    val file = File(item.uri.path.orEmpty())
                    if (!file.exists()) throw IOException("Item no longer exists: ${item.name}")
                    val parent = file.parentFile ?: throw IOException("Missing parent")
                    val target = File(parent, safeName)
                    if (target.absolutePath == file.absolutePath) {
                        return@runSuspendCatching file.name
                    }
                    if (target.exists()) throw IOException("A file or folder named \"${safeName}\" already exists.")
                    if (!file.renameTo(target)) throw IOException("Could not rename \"${item.name}\".")
                    target.name
                }
                UsbBlockStorageEngine.USB_SCHEME -> {
                    if (!usbEngine.rename(item.uri, safeName)) throw IOException("Could not rename on USB drive.")
                    safeName
                }
                "content" -> {
                    val doc = StorageSafetyHelpers.resolveSafDocument(context, item.uri)
                        ?: throw IOException("Item no longer accessible.")
                    if (doc.name == safeName) return@runSuspendCatching safeName
                    val conflict = doc.parentFile?.findFile(safeName)
                    if (conflict != null && conflict.uri != doc.uri) {
                        throw IOException("A file or folder named \"${safeName}\" already exists.")
                    }
                    if (!doc.renameTo(safeName)) throw IOException("SAF provider denied rename.")
                    safeName
                }
                else -> throw IOException("Unsupported scheme.")
            }
        }
    }

    suspend fun deleteItem(item: FileItem): Result<Boolean> = deleteUri(item.uri)

    suspend fun deleteUri(uri: Uri): Result<Boolean> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            when (uri.scheme) {
                "file" -> {
                    val f = File(uri.path.orEmpty())
                    if (!f.exists()) true else if (f.isDirectory) f.deleteRecursively() else f.delete()
                }
                UsbBlockStorageEngine.USB_SCHEME -> usbEngine.delete(uri)
                "content" -> {
                    val doc = StorageSafetyHelpers.resolveSafDocument(context, uri)
                    val deletedDoc = doc?.delete() ?: false
                    if (deletedDoc) true
                    else runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
                }
                else -> false
            }
        }
    }

    suspend fun copyOrMoveFile(
        source: FileItem,
        destDirUri: Uri,
        isMove: Boolean,
        onBytes: (Long) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val destName = copyFileStream(source, destDirUri, onBytes)
            if (isMove) {
                val deleted = deleteUri(source.uri).getOrDefault(false)
                if (!deleted) {
                    throw IOException("Copied \"$destName\", but could not remove original \"${source.name}\".")
                }
            }
            destName
        }
    }

    private fun copyFileStream(source: FileItem, destDirUri: Uri, onBytes: (Long) -> Unit): String {
        val buf = ByteArray(TransferVerifier.STREAM_BUFFER_BYTES)
        return when (destDirUri.scheme) {
            "file" -> {
                val destDir = File(destDirUri.path.orEmpty())
                if (!destDir.exists() && !destDir.mkdirs()) throw IOException("Cannot create destination folder.")
                if (!destDir.isDirectory) throw IOException("Destination is not a folder.")
                val finalFile = uniqueLocalFile(destDir, source.name)
                val temp = File(destDir, StorageSafetyHelpers.buildSafTempName(source.name))
                var outputVerified = false
                try {
                    val input = openInputStream(source.uri) ?: throw IOException("Cannot read \"${source.name}\".")
                    val (copiedBytes, expectedHash) = input.use { stream ->
                        FileOutputStream(temp).use { fos ->
                            BufferedOutputStream(fos, TransferVerifier.STREAM_BUFFER_BYTES).use { bos ->
                                val result = TransferVerifier.copyAndHashSha256(stream, bos, onBytes)
                                bos.flush()
                                fos.fd.sync()
                                result
                            }
                        }
                    }
                    if (source.sizeBytes >= 0L && copiedBytes != source.sizeBytes) {
                        throw IOException("Copy size mismatch for ${source.name}: expected ${source.sizeBytes}, copied $copiedBytes.")
                    }
                    if (temp.length() != copiedBytes) throw IOException("Temporary copy size verification failed.")
                    val stagedHash = FileInputStream(temp).use { TransferVerifier.sha256Hex(it) }
                    if (!stagedHash.equals(expectedHash, ignoreCase = true)) {
                        throw IOException("Temporary copy SHA-256 verification failed.")
                    }
                    if (finalFile.exists()) throw IOException("Destination appeared during copy: ${finalFile.name}")
                    if (!temp.renameTo(finalFile)) {
                        if (finalFile.exists()) throw IOException("Destination appeared during copy: ${finalFile.name}")
                        temp.copyTo(finalFile, overwrite = false)
                    }
                    val finalHash = FileInputStream(finalFile).use { TransferVerifier.sha256Hex(it) }
                    if (finalFile.length() != copiedBytes || !finalHash.equals(expectedHash, ignoreCase = true)) {
                        finalFile.delete()
                        throw IOException("Final destination verification failed for ${finalFile.name}.")
                    }
                    if (temp.exists() && !temp.delete()) {
                        // The verified destination is safe; a leftover hidden temp is reported for cleanup.
                        throw IOException("Copy succeeded but temporary-file cleanup failed: ${temp.name}")
                    }
                    outputVerified = true
                    finalFile.name
                } catch (t: Throwable) {
                    temp.delete()
                    if (!outputVerified && finalFile.exists()) finalFile.delete()
                    throw t
                }
            }
            UsbBlockStorageEngine.USB_SCHEME -> {
                val input = openInputStream(source.uri) ?: throw IOException("Cannot read \"${source.name}\".")
                input.use { stream ->
                    usbEngine.writeStreamToUsb(destDirUri, source.name, stream, source.sizeBytes, onBytes)
                }
                source.name
            }
            "content" -> {
                val parent = StorageSafetyHelpers.resolveSafDocument(context, destDirUri)
                    ?: throw IOException("Destination SAF folder unavailable.")
                val uniqueName = uniqueSafName(parent, source.name)
                val created = parent.createFile(source.mimeType.ifBlank { "application/octet-stream" }, uniqueName)
                    ?: throw IOException("Cannot create \"$uniqueName\" in SAF folder.")
                try {
                    val input = openInputStream(source.uri) ?: throw IOException("Cannot read \"${source.name}\".")
                    val (copiedBytes, expectedHash) = input.use { stream ->
                        StorageSafetyHelpers.openSafOutputStreamSafe(context.contentResolver, created.uri).use { handle ->
                            val bos = BufferedOutputStream(handle.outputStream, TransferVerifier.STREAM_BUFFER_BYTES)
                            val result = TransferVerifier.copyAndHashSha256(stream, bos, onBytes)
                            bos.flush()
                            handle.syncAndFlush()
                            result
                        }
                    }
                    if (source.sizeBytes >= 0L && copiedBytes != source.sizeBytes) {
                        throw IOException("SAF copy size mismatch for ${source.name}: expected ${source.sizeBytes}, copied $copiedBytes.")
                    }
                    val readBack = context.contentResolver.openInputStream(created.uri)
                        ?: throw IOException("Cannot verify the copied SAF document.")
                    val actualHash = readBack.use { TransferVerifier.sha256Hex(it) }
                    val reportedLength = created.length()
                    if (!actualHash.equals(expectedHash, ignoreCase = true) ||
                        (reportedLength > 0L && reportedLength != copiedBytes)
                    ) {
                        throw IOException("SAF destination verification failed for ${created.name ?: uniqueName}.")
                    }
                    created.name ?: uniqueName
                } catch (t: Throwable) {
                    val removed = runCatching { created.delete() }.getOrDefault(false)
                    if (!removed) {
                        throw IOException(
                            "Transfer failed and the partial SAF item could not be deleted: ${created.name ?: uniqueName}.",
                            t
                        )
                    }
                    throw t
                }
            }
            else -> throw IOException("Unsupported destination scheme.")
        }
    }

    fun uniqueLocalFile(dir: File, name: String): File {
        var c = File(dir, name)
        if (!c.exists()) return c
        val stem = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) ".${name.substringAfterLast('.')}" else ""
        var i = 1
        while (c.exists()) {
            c = File(dir, "$stem ($i)$ext")
            i++
        }
        return c
    }

    fun uniqueSafName(parent: DocumentFile, name: String): String {
        if (parent.findFile(name) == null) return name
        val stem = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) ".${name.substringAfterLast('.')}" else ""
        var i = 1
        while (parent.findFile("$stem ($i)$ext") != null) i++
        return "$stem ($i)$ext"
    }

    fun defaultInternalRootUri(): Uri =
        Uri.fromFile(Environment.getExternalStorageDirectory())

    fun fileToFileItem(file: File): FileItem {
        val uri = Uri.fromFile(file)
        val mime = guessMime(file.name, file.isDirectory)
        return FileItem(
            uri = uri,
            uriString = uri.toString(),
            name = file.name,
            mimeType = mime,
            sizeBytes = if (file.isDirectory) 0L else file.length().coerceAtLeast(0L),
            lastModifiedMs = file.lastModified(),
            isDirectory = file.isDirectory,
            category = FileFormatting.classifyCategory(file.name, mime, file.isDirectory),
            canRead = file.canRead(),
            canWrite = file.canWrite()
        )
    }

    companion object {
        fun guessMime(name: String, isDirectory: Boolean): String {
            if (isDirectory) return "vnd.android.document/directory"
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return when (ext) {
                "mp4", "m4v" -> "video/mp4"
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                "mov" -> "video/quicktime"
                "avi" -> "video/x-msvideo"
                "mp3" -> "audio/mpeg"
                "wav" -> "audio/wav"
                "flac" -> "audio/flac"
                "m4a", "aac" -> "audio/mp4"
                "ogg", "opus" -> "audio/ogg"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "pdf" -> "application/pdf"
                "zip" -> "application/zip"
                "tar" -> "application/x-tar"
                "gz", "tgz" -> "application/gzip"
                "apk" -> "application/vnd.android.package-archive"
                "txt", "log", "md", "kt", "java", "json", "xml", "py", "js" -> "text/plain"
                "csv" -> "text/csv"
                else -> "application/octet-stream"
            }
        }
    }
}

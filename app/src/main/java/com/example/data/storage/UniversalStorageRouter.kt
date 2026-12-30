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
                    val parent = StorageSafetyHelpers.resolveSafDirectory(context, parentDirUri)
                        ?: throw IOException("SAF folder unavailable or read-only.")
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
                    val target = File(file.parentFile ?: throw IOException("Missing parent"), safeName)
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
            if (source.isDirectory) {
                throw IOException("Direct stream copy supports single files; open the folder to transfer its files.")
            }
            if (isMove && source.uri.scheme == "file" && destDirUri.scheme == "file") {
                val srcParent = File(source.uri.path.orEmpty()).parentFile?.canonicalPath
                val dstPath = File(destDirUri.path.orEmpty()).canonicalPath
                if (srcParent != null && srcParent == dstPath) {
                    throw IOException("\"${source.name}\" is already in this folder.")
                }
            }
            val (destName, bytesCopied) = copyFileStream(source, destDirUri, onBytes)
            if (isMove) {
                if (source.sizeBytes > 0L && bytesCopied != source.sizeBytes) {
                    throw IOException("Copy size mismatch ($bytesCopied of ${source.sizeBytes} bytes). Original kept safe.")
                }
                val deleted = deleteUri(source.uri).getOrDefault(false)
                if (!deleted) {
                    throw IOException("Copied \"$destName\", but could not remove original \"${source.name}\".")
                }
            }
            destName
        }
    }

    private suspend fun copyFileStream(source: FileItem, destDirUri: Uri, onBytes: (Long) -> Unit): Pair<String, Long> {
        val buf = ByteArray(TransferVerifier.STREAM_BUFFER_BYTES)
        val ctx = kotlin.coroutines.coroutineContext
        return when (destDirUri.scheme) {
            "file" -> {
                val destDir = File(destDirUri.path.orEmpty()).apply { if (!exists()) mkdirs() }
                val finalFile = uniqueLocalFile(destDir, source.name)
                val temp = File(destDir, StorageSafetyHelpers.buildSafTempName(source.name))
                try {
                    var total = 0L
                    val input = openInputStream(source.uri) ?: throw IOException("Cannot read \"${source.name}\".")
                    input.use { stream ->
                        BufferedInputStream(stream, TransferVerifier.STREAM_BUFFER_BYTES).use { bis ->
                            FileOutputStream(temp).use { fos ->
                                BufferedOutputStream(fos, TransferVerifier.STREAM_BUFFER_BYTES).use { bos ->
                                    while (true) {
                                        kotlinx.coroutines.Job.Key.let { ctx[it]?.let { j -> if (!j.isActive) throw kotlinx.coroutines.CancellationException() } }
                                        val n = bis.read(buf)
                                        if (n <= 0) break
                                        bos.write(buf, 0, n)
                                        total += n
                                        onBytes(total)
                                    }
                                    bos.flush()
                                }
                                runCatching { fos.fd.sync() }
                            }
                        }
                    }
                    if (!temp.renameTo(finalFile)) {
                        temp.copyTo(finalFile, overwrite = true)
                        temp.delete()
                    }
                    finalFile.name to total
                } catch (t: Throwable) {
                    temp.delete()
                    throw t
                }
            }
            UsbBlockStorageEngine.USB_SCHEME -> {
                var total = 0L
                val input = openInputStream(source.uri) ?: throw IOException("Cannot read \"${source.name}\".")
                input.use { stream ->
                    usbEngine.writeStreamToUsb(destDirUri, source.name, stream, source.sizeBytes) { bytes ->
                        total = bytes
                        onBytes(bytes)
                    }
                }
                source.name to if (total > 0L) total else source.sizeBytes
            }
            "content" -> {
                val parent = StorageSafetyHelpers.resolveSafDirectory(context, destDirUri)
                    ?: throw IOException("Destination SAF folder unavailable or read-only.")
                val uniqueName = uniqueSafName(parent, source.name)
                val created = parent.createFile(source.mimeType.ifBlank { "application/octet-stream" }, uniqueName)
                    ?: throw IOException("Cannot create \"$uniqueName\" in SAF folder.")
                try {
                    var total = 0L
                    val input = openInputStream(source.uri) ?: throw IOException("Cannot read \"${source.name}\".")
                    input.use { stream ->
                        StorageSafetyHelpers.openSafOutputStreamSafe(context.contentResolver, created.uri).use { handle ->
                            val bos = BufferedOutputStream(handle.outputStream, TransferVerifier.STREAM_BUFFER_BYTES)
                            while (true) {
                                kotlinx.coroutines.Job.Key.let { ctx[it]?.let { j -> if (!j.isActive) throw kotlinx.coroutines.CancellationException() } }
                                val n = stream.read(buf)
                                if (n <= 0) break
                                bos.write(buf, 0, n)
                                total += n
                                onBytes(total)
                            }
                            bos.flush()
                            handle.syncAndFlush()
                        }
                    }
                    (created.name ?: uniqueName) to total
                } catch (t: Throwable) {
                    runCatching { created.delete() }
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
        while (c.exists() && i <= 999) {
            c = File(dir, "$stem ($i)$ext")
            i++
        }
        return if (c.exists()) File(dir, "${stem}_${System.currentTimeMillis()}$ext") else c
    }

    fun uniqueSafName(parent: DocumentFile, name: String): String {
        if (parent.findFile(name) == null) return name
        val stem = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) ".${name.substringAfterLast('.')}" else ""
        var i = 1
        while (i <= 999 && parent.findFile("$stem ($i)$ext") != null) i++
        return if (i <= 999) "$stem ($i)$ext" else "${stem}_${System.currentTimeMillis()}$ext"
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

package com.example.data.storage

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.example.data.usb.normalizePath
import kotlinx.coroutines.CancellationException
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.SyncFailedException
import java.util.Locale

/**
 * Wraps a SAF [OutputStream] together with its optional [ParcelFileDescriptor] so callers can
 * invoke [syncAndFlush] (`FileDescriptor.sync()`) before closing to prevent removable USB/SD
 * cache loss on abrupt disconnect.
 */
class SafOutputHandle(
    val outputStream: OutputStream,
    private val pfd: ParcelFileDescriptor?
) : Closeable {
    fun syncAndFlush() {
        outputStream.flush()
        pfd?.let { descriptor ->
            StorageSafetyHelpers.syncFileDescriptorSafe(descriptor.fileDescriptor)
        }
    }

    override fun close() {
        var firstErr: Throwable? = null
        try {
            outputStream.close()
        } catch (t: Throwable) {
            firstErr = t
        }
        if (pfd != null) {
            try {
                pfd.close()
            } catch (t: Throwable) {
                if (firstErr == null) firstErr = t
            }
        }
        if (firstErr != null) throw firstErr
    }
}

/**
 * Shared cancellation-safe and path/URI safety utilities across all three storage tiers
 * (`file://`, SAF `content://`, and Tier-3 `usb://`).
 */
object StorageSafetyHelpers {

    /**
     * Executes [block] returning [Result], while ALWAYS rethrowing [CancellationException]
     * so structured Kotlin coroutine cancellation is never swallowed.
     */
    inline fun <T> runSuspendCatching(block: () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Returns true only when an `fsync` errno indicates a non-syncable virtual provider / pipe
     * (`EINVAL`, `ESPIPE`, `ENOTSUP`, `EBADF`, `EROFS`). Real I/O failures such as `EIO`, `ENOSPC`,
     * or `EDQUOT` return false so callers fail closed instead of dropping corrupt writes.
     */
    internal fun isNonFatalSyncErrno(errno: Int?): Boolean {
        return errno == OsConstants.EINVAL ||
            errno == OsConstants.ESPIPE ||
            errno == OsConstants.ENOTSUP ||
            errno == OsConstants.EBADF ||
            errno == OsConstants.EROFS
    }

    /**
     * Flushes a [FileDescriptor] to storage via [FileDescriptor.sync], tolerating only harmless
     * unsupported/pipe errors from virtual SAF providers while surfacing genuine I/O failures.
     */
    internal fun syncFileDescriptorSafe(fd: FileDescriptor) {
        try {
            fd.sync()
        } catch (sfe: SyncFailedException) {
            val errno = (sfe.cause as? ErrnoException)?.errno
            if (!isNonFatalSyncErrno(errno)) {
                throw IOException(
                    sfe.message ?: "Failed to sync written data to storage.",
                    sfe
                )
            }
        } catch (ee: ErrnoException) {
            if (!isNonFatalSyncErrno(ee.errno)) {
                throw IOException(
                    ee.message ?: "Failed to sync written data to storage.",
                    ee
                )
            }
        }
    }

    /**
     * Resolves a SAF [DocumentFile] safely for both tree root URIs and nested/single document URIs.
     */
    fun resolveSafDocument(context: Context, uri: Uri): DocumentFile? {
        return try {
            DocumentFile.fromTreeUri(context, uri)
        } catch (_: IllegalArgumentException) {
            runCatching { DocumentFile.fromSingleUri(context, uri) }.getOrNull()
        } catch (_: SecurityException) {
            null
        } catch (_: NullPointerException) {
            null
        } ?: runCatching { DocumentFile.fromSingleUri(context, uri) }.getOrNull()
    }

    /**
     * Opens a writable SAF stream using resilient mode fallbacks (`"wt"` -> `"w"` via
     * [ContentResolver.openFileDescriptor] for `fd.sync()` support, falling back to
     * [ContentResolver.openOutputStream]) to work reliably across OEM providers (ColorOS,
     * Realme UI, Samsung One UI, MIUI, Android TV).
     */
    fun openSafOutputStreamSafe(resolver: ContentResolver, uri: Uri): SafOutputHandle {
        val modes = listOf("wt", "w")
        var lastErr: Throwable? = null

        for (mode in modes) {
            try {
                val pfd = resolver.openFileDescriptor(uri, mode)
                if (pfd != null) {
                    val fos = FileOutputStream(pfd.fileDescriptor)
                    return SafOutputHandle(fos, pfd)
                }
            } catch (t: Throwable) {
                lastErr = t
            }
        }

        for (mode in modes) {
            try {
                val stream = resolver.openOutputStream(uri, mode)
                if (stream != null) {
                    return SafOutputHandle(stream, null)
                }
            } catch (t: Throwable) {
                lastErr = t
            }
        }

        throw IOException(
            lastErr?.message ?: "Unable to open writable SAF stream for destination file.",
            lastErr
        )
    }

    /**
     * Generates a clean alphanumeric temporary sibling name (no leading dot) so OEM SAF providers
     * that reject hidden dotfiles or auto-append extensions handle staged replacements cleanly.
     */
    fun buildSafTempName(targetName: String, token: Int = (System.nanoTime() and 0xFFFF).toInt()): String {
        val hex = token.and(0xFFFF).toString(16).padStart(4, '0')
        return "brtmp_${hex}_$targetName"
    }

    /**
     * Resolves a MIME type from [fileName]'s extension without crashing on unknown extensions.
     * Includes an explicit fallback map for API 24–29 OEM devices where [MimeTypeMap] omits
     * modern media, subtitle, Office, archive, and APK container types.
     */
    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isEmpty()) return "application/octet-stream"
        val platformMime = runCatching {
            MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext)
        }.getOrNull()
        if (!platformMime.isNullOrBlank()) return platformMime
        return FALLBACK_MIME_TYPES[ext] ?: "application/octet-stream"
    }

    private val FALLBACK_MIME_TYPES: Map<String, String> = mapOf(
        // Video
        "mkv" to "video/x-matroska",
        "avi" to "video/x-msvideo",
        "mov" to "video/quicktime",
        "wmv" to "video/x-ms-wmv",
        "flv" to "video/x-flv",
        "ts" to "video/mp2t",
        "m2ts" to "video/mp2t",
        "webm" to "video/webm",
        // Audio
        "mp3" to "audio/mpeg",
        "flac" to "audio/flac",
        "opus" to "audio/opus",
        "ogg" to "audio/ogg",
        "m4a" to "audio/mp4",
        "wav" to "audio/wav",
        "aac" to "audio/aac",
        // Images
        "webp" to "image/webp",
        "heic" to "image/heic",
        "heif" to "image/heif",
        "avif" to "image/avif",
        // Text, data & subtitles
        "json" to "application/json",
        "md" to "text/markdown",
        "yaml" to "application/x-yaml",
        "yml" to "application/x-yaml",
        "xml" to "application/xml",
        "csv" to "text/csv",
        "tsv" to "text/tab-separated-values",
        "srt" to "application/x-subrip",
        "vtt" to "text/vtt",
        "ass" to "text/x-ssa",
        "ssa" to "text/x-ssa",
        "lrc" to "text/plain",
        // Documents & Office
        "pdf" to "application/pdf",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "odt" to "application/vnd.oasis.opendocument.text",
        "ods" to "application/vnd.oasis.opendocument.spreadsheet",
        "odp" to "application/vnd.oasis.opendocument.presentation",
        // Packages & Archives
        "apk" to "application/vnd.android.package-archive",
        "xapk" to "application/octet-stream",
        "apks" to "application/octet-stream",
        "apkm" to "application/octet-stream",
        "zip" to "application/zip",
        "tar" to "application/x-tar",
        "gz" to "application/gzip",
        "tgz" to "application/gzip",
        "7z" to "application/x-7z-compressed",
        "rar" to "application/vnd.rar"
    )

    /**
     * Returns true when [destDir] is the exact same directory as [sourceDir] or a nested
     * descendant of [sourceDir] (canonical path aware, safe against prefix collisions like
     * `/dir` vs `/dir2`).
     */
    fun isSameOrDescendantLocalDir(sourceDir: File, destDir: File): Boolean {
        return runCatching {
            val srcCanon = sourceDir.canonicalPath.trimEnd(File.separatorChar)
            val dstCanon = destDir.canonicalPath.trimEnd(File.separatorChar)
            if (srcCanon.isEmpty() || dstCanon.isEmpty()) return@runCatching false
            dstCanon == srcCanon || dstCanon.startsWith("$srcCanon${File.separator}")
        }.getOrDefault(false)
    }

    /**
     * Returns true when the USB destination path is the same directory as or a descendant of
     * the USB source directory on the exact same physical device and partition.
     */
    fun isSameOrDescendantUsbPath(
        srcDeviceId: Int,
        srcPartition: Int,
        srcPath: String,
        dstDeviceId: Int,
        dstPartition: Int,
        dstPath: String
    ): Boolean {
        if (srcDeviceId != dstDeviceId || srcPartition != dstPartition) return false
        val normSrc = normalizePath(srcPath)
        val normDst = normalizePath(dstPath)
        if (normSrc == normDst) return true
        if (normSrc == "/") return true
        return normDst.startsWith("$normSrc/")
    }

    /**
     * Resolves a non-colliding sibling file inside local directory [parent].
     */
    fun resolveUniqueLocalFile(parent: File, desiredName: String): File {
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

    /**
     * Resolves a non-colliding sibling name inside SAF directory [parent].
     */
    fun resolveUniqueSafName(parent: DocumentFile, desiredName: String): String {
        if (parent.findFile(desiredName) == null) return desiredName
        val dot = desiredName.lastIndexOf('.')
        val base = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val ext = if (dot > 0) desiredName.substring(dot) else ""
        var counter = 1
        while (counter < 999) {
            val candidate = "$base ($counter)$ext"
            if (parent.findFile(candidate) == null) return candidate
            counter++
        }
        return "${base}_${System.currentTimeMillis()}$ext"
    }
}

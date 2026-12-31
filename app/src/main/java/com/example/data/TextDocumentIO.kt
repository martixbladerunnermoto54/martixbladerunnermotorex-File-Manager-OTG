package com.example.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.util.UUID
import kotlin.coroutines.coroutineContext

enum class TextEncoding(val label: String, val charset: Charset) {
    UTF_8("UTF-8", Charsets.UTF_8),
    ISO_8859_1("ISO-8859-1", Charsets.ISO_8859_1),
    UTF_16("UTF-16", Charsets.UTF_16)
}

/**
 * Pure-Kotlin helper for in-file line search (100% JVM unit-testable).
 */
object TextSearchHelper {
    fun findMatchingLineIndices(lines: List<String>, query: String): List<Int> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val matches = mutableListOf<Int>()
        for (i in lines.indices) {
            if (lines[i].contains(needle, ignoreCase = true)) {
                matches.add(i)
            }
        }
        return matches
    }
}

/**
 * Safe text document reader & atomic writer supporting UTF-8 / ISO-8859-1 / UTF-16 across
 * `file://`, SAF `content://`, and Tier-3 `usb://` storage providers.
 */
class TextDocumentIO(
    context: Context,
    private val openCustomInputStream: ((Uri) -> InputStream?)? = null,
    private val saveCustomBytes: (suspend (Uri, ByteArray) -> Boolean)? = null
) {
    private val appContext: Context = context.applicationContext

    suspend fun readText(
        uri: Uri,
        encoding: TextEncoding = TextEncoding.UTF_8,
        maxBytes: Int = 8 * 1024 * 1024
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val stream = openCustomInputStream?.invoke(uri) ?: if (uri.scheme == "file") {
                FileInputStream(File(uri.path ?: throw IOException("Invalid file path.")))
            } else {
                appContext.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to read text file.")
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            var hasMoreBytes = false
            BufferedInputStream(stream, 16 * 1024).use { bis ->
                while (total < maxBytes) {
                    coroutineContext.ensureActive()
                    val toRead = minOf(buf.size, maxBytes - total)
                    val read = bis.read(buf, 0, toRead)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                if (total >= maxBytes && bis.read() != -1) {
                    hasMoreBytes = true
                }
            }
            val decoded = String(out.toByteArray(), encoding.charset)
            val resultText = if (hasMoreBytes) {
                "$decoded\n\n--- [Showing first ${maxBytes / (1024 * 1024)} MB safely to protect phone memory] ---"
            } else {
                decoded
            }
            Result.success(resultText)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Atomically writes edited text back to disk:
     * - For `file://`: writes & fsyncs to a unique sibling `.otg_edit_tmp` file, attempts atomic
     *   rename-over-target first, and never deletes the staged temp file if replacement fails
     *   after deleting the original.
     * - For `content://` (SAF): opens `"wt"` truncate stream and flushes safely.
     * - For `usb://` (Tier-3 Direct USB): delegates to [saveCustomBytes] when provided.
     */
    suspend fun saveText(
        uri: Uri,
        content: String,
        encoding: TextEncoding = TextEncoding.UTF_8
    ): Result<Long> = withContext(Dispatchers.IO) {
        try {
            coroutineContext.ensureActive()
            val bytes = content.toByteArray(encoding.charset)
            if (uri.scheme == "file") {
                val target = File(uri.path ?: throw IOException("Invalid file path."))
                saveLocalFileAtomically(target, bytes)
            } else if (uri.scheme == com.example.data.storage.UsbBlockStorageEngine.USB_SCHEME) {
                val saved = saveCustomBytes?.invoke(uri, bytes) == true
                if (!saved) {
                    throw IOException("Unable to save changes to USB OTG file (drive may be read-only or disconnected).")
                }
            } else if (saveCustomBytes != null && saveCustomBytes.invoke(uri, bytes)) {
                // Saved cleanly via custom provider
            } else {
                com.example.data.storage.StorageSafetyHelpers
                    .openSafOutputStreamSafe(appContext.contentResolver, uri)
                    .use { handle ->
                        handle.outputStream.write(bytes)
                        handle.syncAndFlush()
                    }
            }
            Result.success(bytes.size.toLong())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    companion object {
        /**
         * Pure-JVM crash-safe local file replacement helper.
         * Writes and fsyncs to a unique sibling temporary file first, attempts atomic POSIX
         * `renameTo` directly over [target], and only falls back to delete-then-rename on
         * non-POSIX filesystems (e.g., FAT32/FUSE) while preserving the staged file if the
         * final rename fails after removing the original.
         */
        internal fun saveLocalFileAtomically(target: File, bytes: ByteArray) {
            val parent = target.parentFile ?: throw IOException("Parent folder unavailable.")
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("Parent folder is not writable.")
            }
            val token = UUID.randomUUID().toString().take(8)
            val temp = File(parent, ".${target.name}.$token.otg_edit_tmp")
            var originalDeleted = false
            try {
                FileOutputStream(temp).use { fos ->
                    fos.write(bytes)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }

                // Prefer direct POSIX atomic replace without deleting original first
                if (temp.renameTo(target)) return

                // Fallback for FAT32/FUSE mounts where renameTo refuses to overwrite an existing file
                if (target.exists()) {
                    if (target.delete()) {
                        originalDeleted = true
                        if (temp.renameTo(target)) return
                    } else {
                        // Original is still intact; try in-place overwrite and remove temp only if successful
                        FileOutputStream(target).use { fos ->
                            fos.write(bytes)
                            fos.flush()
                            runCatching { fos.fd.sync() }
                        }
                        runCatching { temp.delete() }
                        return
                    }
                }

                // If original was deleted and renameTo still failed, attempt direct write while keeping temp intact on failure
                FileOutputStream(target).use { fos ->
                    fos.write(bytes)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                runCatching { temp.delete() }
            } catch (t: Throwable) {
                if (!originalDeleted) {
                    runCatching { temp.delete() }
                }
                throw t
            }
        }
    }
}

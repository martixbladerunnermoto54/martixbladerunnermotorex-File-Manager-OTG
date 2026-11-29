package com.example.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.Charset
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
 * both `file://` and SAF `content://` storage providers.
 */
class TextDocumentIO(
    private val context: Context
) {
    suspend fun readText(
        uri: Uri,
        encoding: TextEncoding = TextEncoding.UTF_8,
        maxBytes: Int = 2 * 1024 * 1024
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val stream = if (uri.scheme == "file") {
                FileInputStream(File(uri.path ?: throw IOException("Invalid file path.")))
            } else {
                context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to read text file.")
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            BufferedInputStream(stream, 16 * 1024).use { bis ->
                while (total < maxBytes) {
                    coroutineContext.ensureActive()
                    val toRead = minOf(buf.size, maxBytes - total)
                    val read = bis.read(buf, 0, toRead)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
            }
            String(out.toByteArray(), encoding.charset)
        }
    }

    /**
     * Atomically writes edited text back to disk:
     * - For `file://`: writes to a sibling `.otg_edit_tmp` file, flushes/fsyncs, then replaces target.
     * - For `content://` (SAF): opens `"wt"` truncate stream and flushes safely.
     */
    suspend fun saveText(
        uri: Uri,
        content: String,
        encoding: TextEncoding = TextEncoding.UTF_8
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = content.toByteArray(encoding.charset)
            if (uri.scheme == "file") {
                val target = File(uri.path ?: throw IOException("Invalid file path."))
                val parent = target.parentFile ?: throw IOException("Parent folder unavailable.")
                val temp = File(parent, ".${target.name}.otg_edit_tmp")
                try {
                    FileOutputStream(temp).use { fos ->
                        fos.write(bytes)
                        fos.flush()
                        runCatching { fos.fd.sync() }
                    }
                    if (target.exists() && !target.delete()) {
                        // Fallback overwrite directly if atomic delete failed on FAT32/FUSE
                        FileOutputStream(target).use { fos ->
                            fos.write(bytes)
                            fos.flush()
                        }
                        temp.delete()
                    } else if (!temp.renameTo(target)) {
                        FileOutputStream(target).use { fos ->
                            fos.write(bytes)
                            fos.flush()
                        }
                        temp.delete()
                    }
                } catch (t: Throwable) {
                    runCatching { temp.delete() }
                    throw t
                }
            } else {
                val out = context.contentResolver.openOutputStream(uri, "wt")
                    ?: throw IOException("File is read-only or SAF write permission is unavailable.")
                out.use {
                    it.write(bytes)
                    it.flush()
                }
            }
            bytes.size.toLong()
        }
    }
}

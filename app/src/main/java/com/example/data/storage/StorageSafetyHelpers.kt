package com.example.data.storage

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

class SafeSafOutputHandle(
    val outputStream: OutputStream,
    private val pfd: ParcelFileDescriptor?
) : AutoCloseable {
    fun syncAndFlush() {
        // Do not hide flush/fsync errors: callers must not report a durable transfer on failure.
        outputStream.flush()
        pfd?.fileDescriptor?.sync()
    }

    override fun close() {
        var failure: IOException? = null
        try {
            outputStream.close()
        } catch (error: IOException) {
            failure = error
        }
        try {
            pfd?.close()
        } catch (error: IOException) {
            if (failure == null) failure = error else failure.addSuppressed(error)
        }
        failure?.let { throw it }
    }
}

object StorageSafetyHelpers {

    suspend fun <T> runSuspendCatching(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    fun buildSafTempName(targetName: String): String {
        val cleaned = targetName.trim().trimStart('.').replace(Regex("[^A-Za-z0-9._-]"), "_").take(36)
        return "brtmp_${System.nanoTime()}_${cleaned.ifBlank { "file" }}"
    }

    fun resolveSafDocument(context: Context, uri: Uri): DocumentFile? {
        if (uri.scheme != "content") return null
        return runCatching {
            DocumentFile.fromSingleUri(context, uri)?.takeIf { it.exists() }
                ?: DocumentFile.fromTreeUri(context, uri)
        }.getOrNull()
    }

    fun openSafOutputStreamSafe(resolver: ContentResolver, uri: Uri): SafeSafOutputHandle {
        val pfd = runCatching { resolver.openFileDescriptor(uri, "w") }.getOrNull()
        if (pfd != null) {
            return try {
                SafeSafOutputHandle(FileOutputStream(pfd.fileDescriptor), pfd)
            } catch (error: Throwable) {
                runCatching { pfd.close() }
                throw error
            }
        }
        val stream = resolver.openOutputStream(uri, "w")
            ?: resolver.openOutputStream(uri)
            ?: throw IOException("Unable to open SAF output stream for $uri")
        return SafeSafOutputHandle(stream, null)
    }
}

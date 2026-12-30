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
        runCatching { outputStream.flush() }
        runCatching { pfd?.fileDescriptor?.sync() }
    }

    override fun close() {
        runCatching { outputStream.flush() }
        runCatching { outputStream.close() }
        runCatching { pfd?.close() }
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
            DocumentFile.fromTreeUri(context, uri)?.takeIf { it.exists() }
                ?: DocumentFile.fromSingleUri(context, uri)?.takeIf { it.exists() }
        }.getOrNull()
    }

    fun resolveSafDirectory(context: Context, uri: Uri): DocumentFile? {
        if (uri.scheme != "content") return null
        return runCatching {
            DocumentFile.fromTreeUri(context, uri)?.takeIf { it.exists() && it.isDirectory }
        }.getOrNull()
    }

    fun openSafOutputStreamSafe(resolver: ContentResolver, uri: Uri): SafeSafOutputHandle {
        val pfd = runCatching { resolver.openFileDescriptor(uri, "w") }.getOrNull()
        if (pfd != null) {
            return SafeSafOutputHandle(FileOutputStream(pfd.fileDescriptor), pfd)
        }
        val stream = resolver.openOutputStream(uri, "w")
            ?: resolver.openOutputStream(uri)
            ?: throw IOException("Unable to open SAF output stream for $uri")
        return SafeSafOutputHandle(stream, null)
    }
}

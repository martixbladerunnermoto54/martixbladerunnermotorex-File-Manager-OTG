package com.example.data.network

import android.os.SystemClock
import androidx.compose.runtime.Immutable
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

@Immutable
data class DownloadTaskState(
    val id: String,
    val url: String,
    val fileName: String,
    val destPath: String,
    val bytesDone: Long,
    val bytesTotal: Long,
    val speedBytesPerSec: Long,
    val sha256: String = "",
    val status: String = "Queued",
    val error: String? = null
) {
    val progressFraction: Float
        get() = if (bytesTotal > 0L) (bytesDone.toFloat() / bytesTotal.toFloat()).coerceIn(0f, 1f) else 0f

    val etaSeconds: Long
        get() = if (speedBytesPerSec > 0L && bytesTotal > bytesDone) (bytesTotal - bytesDone) / speedBytesPerSec else -1L
}

/**
 * Resumable HTTP(S) Download Manager using standard `Range: bytes=` resume headers,
 * duplicate filename protection, speed/ETA telemetry, and SHA-256 integrity output.
 */
object DownloadManagerEngine {
    private const val BUF_SIZE = 65_536

    fun resolveUniqueTarget(dir: File, desiredName: String): File {
        dir.mkdirs()
        val safeName = desiredName.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "download.bin" }
        val candidate = File(dir, safeName)
        if (!candidate.exists()) return candidate
        val stem = candidate.nameWithoutExtension
        val ext = candidate.extension
        var i = 1
        while (i <= 999) {
            val next = File(dir, if (ext.isBlank()) "${stem}_$i" else "${stem}_$i.$ext")
            if (!next.exists()) return next
            i++
        }
        return File(dir, "${stem}_${System.currentTimeMillis()}${if (ext.isBlank()) "" else ".$ext"}")
    }

    fun inferFileNameFromUrl(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#').trimEnd('/')
        return clean.substringAfterLast('/').ifBlank { "download.bin" }
    }

    fun downloadWithResume(
        url: String,
        targetFile: File,
        offlineOnlyMode: Boolean,
        isCancelled: () -> Boolean,
        onProgress: (done: Long, total: Long, speedBps: Long) -> Unit
    ): Result<String> = runCatching {
        if (offlineOnlyMode) {
            throw IOException("Offline-Only Mode is ON. Turn it OFF before starting a download.")
        }
        val cleanUrl = WebDavClient.validateEndpointUrl(url)
        val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
        val existing = if (partFile.exists()) partFile.length() else 0L

        val conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
        }
        try {
            val code = conn.responseCode
            val resumeAccepted = (code == HttpURLConnection.HTTP_PARTIAL && existing > 0L)
            if (code == 416 && existing > 0L) {
                partFile.delete()
                throw IOException("Range rejected (HTTP 416). Cleared stale partial file — tap Start Download to retry.")
            }
            if (code !in 200..299 && !resumeAccepted) {
                throw IOException("HTTP $code returned for download.")
            }
            val startOffset = if (resumeAccepted) existing else 0L
            val contentLength = conn.contentLengthLong
            val total = if (contentLength > 0L) startOffset + contentLength else -1L
            var done = startOffset
            val startedMs = SystemClock.elapsedRealtime()
            val buf = ByteArray(BUF_SIZE)

            BufferedInputStream(conn.inputStream, BUF_SIZE).use { input ->
                FileOutputStream(partFile, resumeAccepted).use { out ->
                    var lastReport = 0L
                    while (true) {
                        if (isCancelled()) throw IOException("Download paused/cancelled.")
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastReport >= 150L) {
                            lastReport = now
                            val elapsedSec = ((now - startedMs).coerceAtLeast(1L)) / 1000.0
                            val speed = ((done - startOffset) / elapsedSec).toLong()
                            onProgress(done, total, speed)
                        }
                    }
                    out.fd.sync()
                }
            }
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }
            computeSha256(targetFile)
        } finally {
            conn.disconnect()
        }
    }

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUF_SIZE)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

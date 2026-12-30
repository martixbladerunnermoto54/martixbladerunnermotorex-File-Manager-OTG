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
    private val CONTENT_RANGE_PATTERN = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)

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
        val parentDir = targetFile.parentFile ?: throw IOException("Download destination has no parent folder.")
        if (!parentDir.exists() && !parentDir.mkdirs()) throw IOException("Cannot create download folder.")
        if (!parentDir.isDirectory) throw IOException("Download destination parent is not a directory.")
        if (targetFile.exists()) throw IOException("Download destination already exists; choose a new filename.")
        val partFile = File(parentDir, "${targetFile.name}.part")
        val existing = if (partFile.exists()) partFile.length() else 0L

        val conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
        }
        try {
            val code = conn.responseCode
            if (code == 416 && existing > 0L) {
                partFile.delete()
                throw IOException("Range rejected (HTTP 416). Cleared stale partial file — tap Start Download to retry.")
            }

            // A 206 response is valid only when we explicitly requested a range.
            // Accepting an unsolicited 206 as a fresh download would publish a truncated file.
            val resumeAccepted = code == HttpURLConnection.HTTP_PARTIAL && existing > 0L
            if (code == HttpURLConnection.HTTP_PARTIAL && !resumeAccepted) {
                throw IOException("Server returned HTTP 206 without a valid local resume offset.")
            }
            if (code != HttpURLConnection.HTTP_OK && !resumeAccepted) {
                throw IOException("HTTP $code returned for download; expected HTTP 200.")
            }

            var expectedResponseBytes = -1L
            var total = -1L
            val startOffset = if (resumeAccepted) existing else 0L
            if (resumeAccepted) {
                val contentRange = conn.getHeaderField("Content-Range")
                    ?: throw IOException("Server accepted resume without a Content-Range header.")
                val match = CONTENT_RANGE_PATTERN.matchEntire(contentRange.trim())
                    ?: throw IOException("Invalid Content-Range header: $contentRange")
                val rangeStart = match.groupValues[1].toLongOrNull()
                    ?: throw IOException("Invalid Content-Range start.")
                val rangeEnd = match.groupValues[2].toLongOrNull()
                    ?: throw IOException("Invalid Content-Range end.")
                val rangeTotal = match.groupValues[3].takeIf { it != "*" }?.toLongOrNull()
                    ?: throw IOException("Server did not provide the complete Content-Range total; resumed completion cannot be verified.")
                if (rangeStart != existing || rangeEnd < rangeStart ||
                    rangeEnd >= rangeTotal || rangeEnd + 1L != rangeTotal
                ) {
                    throw IOException("Content-Range does not cover the complete remaining file.")
                }
                expectedResponseBytes = rangeEnd - rangeStart + 1L
                val contentLength = conn.contentLengthLong
                if (contentLength >= 0L && contentLength != expectedResponseBytes) {
                    throw IOException("Content-Length does not match Content-Range.")
                }
                total = rangeTotal ?: -1L
            } else {
                val contentLength = conn.contentLengthLong
                if (contentLength >= 0L) total = contentLength
                expectedResponseBytes = contentLength
            }

            var done = startOffset
            var responseBytesRead = 0L
            val startedMs = SystemClock.elapsedRealtime()
            val buf = ByteArray(BUF_SIZE)

            BufferedInputStream(conn.inputStream, BUF_SIZE).use { input ->
                FileOutputStream(partFile, resumeAccepted).use { out ->
                    var lastReport = 0L
                    while (true) {
                        if (isCancelled()) throw IOException("Download paused/cancelled.")
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        out.write(buf, 0, n)
                        done += n
                        responseBytesRead += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastReport >= 150L) {
                            lastReport = now
                            val elapsedSec = ((now - startedMs).coerceAtLeast(1L)) / 1000.0
                            val speed = (responseBytesRead / elapsedSec).toLong()
                            onProgress(done, total, speed)
                        }
                    }
                    out.fd.sync()
                }
            }

            if (expectedResponseBytes >= 0L && responseBytesRead != expectedResponseBytes) {
                throw IOException("Incomplete download response: expected $expectedResponseBytes bytes, received $responseBytesRead.")
            }
            if (total >= 0L && done != total) {
                throw IOException("Incomplete download: expected $total bytes, received $done.")
            }
            if (targetFile.exists()) throw IOException("Download destination appeared before finalization.")
            if (!partFile.renameTo(targetFile)) {
                if (targetFile.exists()) throw IOException("Download destination appeared before finalization.")
                try {
                    partFile.copyTo(targetFile, overwrite = false)
                } catch (copyError: Throwable) {
                    targetFile.delete()
                    throw copyError
                }
                if (targetFile.length() != done) {
                    targetFile.delete()
                    throw IOException("Final download copy failed size verification.")
                }
                if (!partFile.delete()) throw IOException("Downloaded file copied, but temporary file cleanup failed.")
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

package com.example.data.transfer

import kotlinx.coroutines.ensureActive
import java.io.BufferedInputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * Outcome of post-transfer SHA-256 cryptographic verification.
 */
data class VerificationResult(
    val verified: Boolean,
    val sourceSha256: String,
    val destinationSha256: String,
    val bytesVerified: Long,
    val errorMessage: String? = null
)

/**
 * Streaming, bounded-memory (256 KB buffer) SHA-256 transfer integrity verifier.
 *
 * Designed for large files (4 GB+) on USB OTG drives and local storage without loading
 * entire payloads into heap memory.
 */
object TransferVerifier {

    const val STREAM_BUFFER_BYTES = 262_144

    fun newSha256Digest(): MessageDigest = MessageDigest.getInstance("SHA-256")

    fun digestToHex(digest: MessageDigest): String = bytesToHex(digest.digest())

    fun bytesToHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val hex = HEX_DIGITS
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }

    /**
     * Streams [input] in 64 KB chunks to compute its SHA-256 hash and exact byte count.
     * Supports cooperative coroutine cancellation between chunks.
     */
    suspend fun computeSha256(
        input: InputStream,
        bufferSize: Int = STREAM_BUFFER_BYTES
    ): Pair<String, Long> {
        val md = newSha256Digest()
        val buffer = ByteArray(bufferSize.coerceAtLeast(4096))
        var totalBytes = 0L
        BufferedInputStream(input, buffer.size).use { bis ->
            while (true) {
                coroutineContext.ensureActive()
                val read = bis.read(buffer)
                if (read <= 0) break
                md.update(buffer, 0, read)
                totalBytes += read
            }
        }
        return digestToHex(md) to totalBytes
    }

    /**
     * Verifies a destination stream against the expected SHA-256 computed during copy.
     */
    suspend fun verifyDestinationStream(
        expectedSourceSha256: String,
        destinationStream: InputStream
    ): VerificationResult {
        return try {
            val (destHash, bytesRead) = computeSha256(destinationStream)
            val matches = expectedSourceSha256.equals(destHash, ignoreCase = true)
            VerificationResult(
                verified = matches,
                sourceSha256 = expectedSourceSha256.lowercase(java.util.Locale.US),
                destinationSha256 = destHash.lowercase(java.util.Locale.US),
                bytesVerified = bytesRead,
                errorMessage = if (matches) null else "SHA-256 mismatch: expected ${expectedSourceSha256.take(12)}…, got ${destHash.take(12)}…"
            )
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            VerificationResult(
                verified = false,
                sourceSha256 = expectedSourceSha256.lowercase(java.util.Locale.US),
                destinationSha256 = "",
                bytesVerified = 0L,
                errorMessage = t.message ?: "Unable to read destination file for SHA-256 verification."
            )
        }
    }

    /**
     * Compares two streams directly by computing SHA-256 digests on both.
     */
    suspend fun verifyStreams(
        sourceStream: InputStream,
        destinationStream: InputStream
    ): VerificationResult {
        val (sourceHash, _) = computeSha256(sourceStream)
        return verifyDestinationStream(sourceHash, destinationStream)
    }

    private val HEX_DIGITS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )
}

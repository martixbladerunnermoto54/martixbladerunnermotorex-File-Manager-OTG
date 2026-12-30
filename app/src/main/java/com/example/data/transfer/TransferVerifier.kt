package com.example.data.transfer

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

object TransferVerifier {
    const val STREAM_BUFFER_BYTES: Int = 262_144 // 256 KiB high-speed transfer buffer

    fun copyAndHashSha256(
        input: InputStream,
        output: OutputStream,
        onProgress: (Long) -> Unit = {}
    ): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            output.write(buf, 0, n)
            digest.update(buf, 0, n)
            total += n
            onProgress(total)
        }
        output.flush()
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        return total to hex
    }

    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            digest.update(buf, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

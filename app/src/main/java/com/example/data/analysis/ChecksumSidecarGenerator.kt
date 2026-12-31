package com.example.data.analysis

import android.net.Uri
import com.example.data.FileHashes
import com.example.data.storage.OtgVolumeEngine
import java.util.Locale

enum class ChecksumSidecarFormat(
    val extension: String,
    val label: String
) {
    SHA256(".sha256", "SHA-256"),
    MD5(".md5", "MD5")
}

/**
 * Pure-Kotlin `.sha256` / `.md5` sidecar generator following GNU coreutils `sha256sum` / `md5sum` format:
 * `<lowercase_hex>  <filename>\n` (two spaces between hash and filename).
 */
object ChecksumSidecarGenerator {

    fun sidecarFileName(originalFileName: String, format: ChecksumSidecarFormat): String {
        return "${originalFileName}${format.extension}"
    }

    fun formatSidecarContent(
        originalFileName: String,
        hashes: FileHashes,
        format: ChecksumSidecarFormat
    ): String {
        val hex = when (format) {
            ChecksumSidecarFormat.SHA256 -> hashes.sha256
            ChecksumSidecarFormat.MD5 -> hashes.md5
        }.trim().lowercase(Locale.ROOT)
        return "$hex  $originalFileName\n"
    }

    suspend fun writeSidecarFile(
        volumeEngine: OtgVolumeEngine,
        parentDirUri: Uri,
        originalFileName: String,
        hashes: FileHashes,
        format: ChecksumSidecarFormat
    ): Result<String> {
        val name = sidecarFileName(originalFileName, format)
        val body = formatSidecarContent(originalFileName, hashes, format)
        return volumeEngine.createFile(parentDirUri, name, body)
    }
}

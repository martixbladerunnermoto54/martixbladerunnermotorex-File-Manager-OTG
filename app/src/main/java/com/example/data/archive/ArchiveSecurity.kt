package com.example.data.archive

import com.example.data.FileFormatting

/**
 * Security limits protecting archive inspection and extraction against
 * Zip-Slip path traversal, symlink escape, and decompression bombs.
 */
data class ArchiveSecurityPolicy(
    val maxTotalExtractedBytes: Long = 128L * 1024L * 1024L * 1024L, // 128 GiB for large SSD/OTG backups & games
    val maxEntryCount: Int = 250_000,
    val maxDirectoryDepth: Int = 64,
    val maxCompressionRatio: Double = 100.0,
    val ratioCheckThresholdBytes: Long = 1024L * 1024L, // 1 MiB before ratio enforcement
    val rejectSymlinks: Boolean = true
)

enum class ArchiveSecurityViolation {
    PATH_TRAVERSAL,
    ABSOLUTE_PATH,
    WINDOWS_DRIVE_PREFIX,
    NULL_BYTE,
    SYMLINK_REJECTED,
    MAX_DEPTH_EXCEEDED,
    MAX_ENTRIES_EXCEEDED,
    MAX_TOTAL_BYTES_EXCEEDED,
    COMPRESSION_BOMB_RATIO
}

sealed class EntryValidationResult {
    data class Safe(
        val normalizedRelativePath: String,
        val segments: List<String>
    ) : EntryValidationResult()

    data class Rejected(
        val code: ArchiveSecurityViolation,
        val reason: String
    ) : EntryValidationResult()
}

class ArchiveSecurityException(
    val violation: ArchiveSecurityViolation,
    message: String
) : SecurityException(message)

/**
 * Stateful per-operation guard enforcing path canonicalization, entry limits,
 * byte expansion ceilings, and compression-ratio bomb checks.
 */
class ArchiveExtractionGuard(
    val policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()
) {
    var entryCount: Int = 0
        private set

    var totalExtractedBytes: Long = 0L
        private set

    var totalScannedBytes: Long = 0L
        private set

    var rejectedEntries: Int = 0
        private set

    fun validateEntryPath(
        rawPath: String,
        isSymlink: Boolean = false
    ): EntryValidationResult {
        if (isSymlink && policy.rejectSymlinks) {
            rejectedEntries++
            return EntryValidationResult.Rejected(
                ArchiveSecurityViolation.SYMLINK_REJECTED,
                "Rejected symbolic/hard link entry \"$rawPath\" for extraction safety."
            )
        }
        if (rawPath.indexOf('\u0000') >= 0) {
            rejectedEntries++
            return EntryValidationResult.Rejected(
                ArchiveSecurityViolation.NULL_BYTE,
                "Rejected archive entry containing null byte."
            )
        }

        val normalized = rawPath.replace('\\', '/').trim()
        if (normalized.isEmpty()) {
            return EntryValidationResult.Safe("", emptyList())
        }
        if (normalized.startsWith("/")) {
            rejectedEntries++
            return EntryValidationResult.Rejected(
                ArchiveSecurityViolation.ABSOLUTE_PATH,
                "Rejected absolute archive path \"$rawPath\"."
            )
        }
        if (normalized.length >= 2 && normalized[0].isLetter() && normalized[1] == ':') {
            rejectedEntries++
            return EntryValidationResult.Rejected(
                ArchiveSecurityViolation.WINDOWS_DRIVE_PREFIX,
                "Rejected drive-prefixed archive path \"$rawPath\"."
            )
        }

        val rawSegments = normalized.split('/')
        if (rawSegments.any { it == ".." }) {
            rejectedEntries++
            return EntryValidationResult.Rejected(
                ArchiveSecurityViolation.PATH_TRAVERSAL,
                "Blocked Zip-Slip path traversal in \"$rawPath\"."
            )
        }

        val safeSegments = rawSegments
            .filter { it.isNotBlank() && it != "." }
            .map { FileFormatting.sanitizeName(it) }

        if (safeSegments.size > policy.maxDirectoryDepth) {
            rejectedEntries++
            return EntryValidationResult.Rejected(
                ArchiveSecurityViolation.MAX_DEPTH_EXCEEDED,
                "Archive entry depth (${safeSegments.size}) exceeds security limit (${policy.maxDirectoryDepth})."
            )
        }

        return EntryValidationResult.Safe(
            normalizedRelativePath = safeSegments.joinToString("/"),
            segments = safeSegments
        )
    }

    fun recordEntryOpened() {
        entryCount++
        if (entryCount > policy.maxEntryCount) {
            throw ArchiveSecurityException(
                ArchiveSecurityViolation.MAX_ENTRIES_EXCEEDED,
                "Archive exceeds maximum entry limit (${policy.maxEntryCount}). Possible archive bomb."
            )
        }
    }

    fun recordBytesWritten(
        chunkBytes: Int,
        entryExtractedSoFar: Long,
        entryCompressedSize: Long
    ) {
        if (chunkBytes <= 0) return
        totalExtractedBytes += chunkBytes.toLong()
        totalScannedBytes += chunkBytes.toLong()
        if (totalExtractedBytes > policy.maxTotalExtractedBytes) {
            throw ArchiveSecurityException(
                ArchiveSecurityViolation.MAX_TOTAL_BYTES_EXCEEDED,
                "Extraction halted: uncompressed output exceeds ${FileFormatting.formatFileSize(policy.maxTotalExtractedBytes)} security limit."
            )
        }
        if (entryCompressedSize > 0L && entryExtractedSoFar >= policy.ratioCheckThresholdBytes) {
            val ratio = entryExtractedSoFar.toDouble() / entryCompressedSize.toDouble()
            if (ratio > policy.maxCompressionRatio) {
                throw ArchiveSecurityException(
                    ArchiveSecurityViolation.COMPRESSION_BOMB_RATIO,
                    "Extraction halted: suspicious compression ratio (${ratio.toInt()}:1 > ${policy.maxCompressionRatio.toInt()}:1)."
                )
            }
        }
    }

    /**
     * Tracks non-extracted bytes (e.g. skipped TAR entries, padding, or metadata blocks)
     * against the archive byte ceiling so skipped payloads cannot hide a decompression bomb
     * while keeping [totalExtractedBytes] strictly equal to extracted file output.
     */
    fun recordBytesScanned(chunkBytes: Int) {
        if (chunkBytes <= 0) return
        totalScannedBytes += chunkBytes.toLong()
        if (totalScannedBytes > policy.maxTotalExtractedBytes) {
            throw ArchiveSecurityException(
                ArchiveSecurityViolation.MAX_TOTAL_BYTES_EXCEEDED,
                "Archive scan halted: stream exceeds ${FileFormatting.formatFileSize(policy.maxTotalExtractedBytes)} security limit."
            )
        }
    }
}

package com.example.data.archive

enum class ArchiveSecurityViolation {
    PATH_TRAVERSAL,
    ABSOLUTE_PATH,
    TOO_MANY_ENTRIES,
    SIZE_LIMIT_EXCEEDED,
    COMPRESSION_RATIO_EXCEEDED,
    SYMLINK_REJECTED,
    DEPTH_EXCEEDED
}

class ArchiveSecurityException(
    val violation: ArchiveSecurityViolation,
    override val message: String
) : SecurityException(message)

data class ArchiveSecurityPolicy(
    val maxTotalExtractedBytes: Long = 128L * 1024L * 1024L * 1024L, // 128 GiB
    val maxEntryCount: Int = 250_000,
    val maxDepth: Int = 64,
    val maxCompressionRatio: Double = 500.0,
    val rejectSymlinks: Boolean = true
)

sealed interface EntryValidationResult {
    data class Safe(val normalizedRelativePath: String) : EntryValidationResult
    data class Rejected(val code: ArchiveSecurityViolation, val reason: String) : EntryValidationResult
}

class ArchiveExtractionGuard(private val policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()) {
    private var openedEntries = 0
    private var totalWrittenBytes = 0L

    fun recordEntryOpened() {
        openedEntries++
        if (openedEntries > policy.maxEntryCount) {
            throw ArchiveSecurityException(
                ArchiveSecurityViolation.TOO_MANY_ENTRIES,
                "Archive exceeds max entry limit (${policy.maxEntryCount})."
            )
        }
    }

    fun validateEntryPath(rawPath: String): EntryValidationResult {
        if (rawPath.contains('\u0000')) {
            return EntryValidationResult.Rejected(
                ArchiveSecurityViolation.PATH_TRAVERSAL,
                "Null byte in archive entry path."
            )
        }
        val normalized = rawPath.replace('\\', '/')
        if (normalized.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(normalized)) {
            return EntryValidationResult.Rejected(
                ArchiveSecurityViolation.ABSOLUTE_PATH,
                "Blocked absolute path in archive: $rawPath"
            )
        }
        val segments = normalized.split('/')
        val clean = mutableListOf<String>()
        for (seg in segments) {
            when {
                seg.isEmpty() || seg == "." -> continue
                seg == ".." -> return EntryValidationResult.Rejected(
                    ArchiveSecurityViolation.PATH_TRAVERSAL,
                    "Blocked Zip-Slip path traversal in archive: $rawPath"
                )
                else -> clean.add(seg)
            }
        }
        if (clean.size > policy.maxDepth) {
            return EntryValidationResult.Rejected(
                ArchiveSecurityViolation.DEPTH_EXCEEDED,
                "Archive entry exceeds max nesting depth (${policy.maxDepth})."
            )
        }
        return EntryValidationResult.Safe(clean.joinToString("/"))
    }

    fun recordBytesWritten(deltaBytes: Int, entryBytesSoFar: Long, compressedSize: Long) {
        totalWrittenBytes += deltaBytes.coerceAtLeast(0)
        if (totalWrittenBytes > policy.maxTotalExtractedBytes) {
            throw ArchiveSecurityException(
                ArchiveSecurityViolation.SIZE_LIMIT_EXCEEDED,
                "Extracted data exceeds configured safety limit."
            )
        }
        if (compressedSize > 0L && entryBytesSoFar > 10L * 1024L * 1024L) {
            val ratio = entryBytesSoFar.toDouble() / compressedSize.toDouble()
            if (ratio > policy.maxCompressionRatio) {
                throw ArchiveSecurityException(
                    ArchiveSecurityViolation.COMPRESSION_RATIO_EXCEEDED,
                    "Suspicious compression ratio detected (${ratio.toInt()}x)."
                )
            }
        }
    }
}

package com.example.data.storage

import com.example.data.FileFormatting

data class StorageCapabilities(
    val providerName: String,
    val filesystemHint: String,
    val canRead: Boolean,
    val canWrite: Boolean,
    val canCreate: Boolean,
    val canRename: Boolean,
    val canDelete: Boolean,
    val maxSingleFileBytes: Long? = null
) {
    companion object {
        const val FAT32_MAX_FILE_BYTES: Long = 4_294_967_295L
    }
}

enum class PreflightErrorCode {
    READ_ONLY_DESTINATION,
    FAT32_FILE_TOO_LARGE,
    INSUFFICIENT_FREE_SPACE
}

sealed interface PreflightCheckResult {
    data object Passed : PreflightCheckResult
    data class Failed(
        val code: PreflightErrorCode,
        val message: String
    ) : PreflightCheckResult
}

object TransferPreflightValidator {
    const val FREE_SPACE_SAFETY_MARGIN_BYTES: Long = 16L * 1024L * 1024L

    fun validate(
        files: List<Pair<String, Long>>,
        destinationCapabilities: StorageCapabilities,
        destinationAvailableBytes: Long?,
        safetyMarginBytes: Long = FREE_SPACE_SAFETY_MARGIN_BYTES
    ): PreflightCheckResult {
        if (!destinationCapabilities.canWrite) {
            return PreflightCheckResult.Failed(
                PreflightErrorCode.READ_ONLY_DESTINATION,
                "${destinationCapabilities.providerName} is mounted Read-Only."
            )
        }
        val maxSingle = destinationCapabilities.maxSingleFileBytes
        if (maxSingle != null) {
            val oversized = files.firstOrNull { (_, size) -> size > maxSingle }
            if (oversized != null) {
                return PreflightCheckResult.Failed(
                    PreflightErrorCode.FAT32_FILE_TOO_LARGE,
                    "\"${oversized.first}\" (${FileFormatting.formatFileSize(oversized.second)}) exceeds ${destinationCapabilities.filesystemHint} single-file limit."
                )
            }
        }
        if (destinationAvailableBytes != null && destinationAvailableBytes >= 0L) {
            var totalPayload = 0L
            for ((_, size) in files) {
                totalPayload = saturatingAdd(totalPayload, size.coerceAtLeast(0L))
            }
            val required = saturatingAdd(totalPayload, safetyMarginBytes.coerceAtLeast(0L))
            if (destinationAvailableBytes < required) {
                return PreflightCheckResult.Failed(
                    PreflightErrorCode.INSUFFICIENT_FREE_SPACE,
                    "Need ${FileFormatting.formatFileSize(required)} free (includes ${FileFormatting.formatFileSize(safetyMarginBytes)} safety margin), only ${FileFormatting.formatFileSize(destinationAvailableBytes)} available."
                )
            }
        }
        return PreflightCheckResult.Passed
    }

    private fun saturatingAdd(a: Long, b: Long): Long =
        if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
}

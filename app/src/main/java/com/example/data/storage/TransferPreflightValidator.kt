package com.example.data.storage

import com.example.data.FileFormatting
import java.io.File
import java.util.Locale

enum class PreflightErrorCode {
    EMPTY_SOURCE,
    DESTINATION_READ_ONLY,
    FAT32_FILE_TOO_LARGE,
    INSUFFICIENT_FREE_SPACE
}

sealed class PreflightCheckResult {
    data class Passed(val warningMessage: String? = null) : PreflightCheckResult()
    data class Failed(
        val code: PreflightErrorCode,
        val title: String,
        val message: String
    ) : PreflightCheckResult()
}

data class DetectedFilesystemInfo(
    val filesystemLabel: String,
    val maxSingleFileBytes: Long?
)

/**
 * Pure-Kotlin pre-flight validator for file transfers and filesystem limit enforcement.
 * Validates:
 * 1. Read-only destination capability guard
 * 2. Exact FAT32 single-file ceiling (4,294,967,295 bytes = 4 GiB - 1 byte)
 * 3. Destination available free-space guard
 * 4. Read-only `/proc/self/mounts` filesystem type resolution for OS-mounted volumes
 */
object TransferPreflightValidator {

    /**
     * Safety headroom reserved on destination volumes (FAT32/exFAT/NTFS metadata & OS journaling).
     */
    const val FREE_SPACE_SAFETY_MARGIN_BYTES: Long = 16L * 1024L * 1024L

    /**
     * Validates a transfer batch before any destination file is created.
     *
     * @param files list of (fileName, fileSizeBytes) for individual non-directory files to write
     * @param destinationCapabilities dynamically detected capabilities of the target folder
     * @param destinationAvailableBytes free space on destination volume, or null if provider hides it
     * @param additionalDirectoryBytes optional extra bytes from nested entries
     * @param safetyMarginBytes optional headroom reserved beyond exact payload bytes
     */
    fun validate(
        files: List<Pair<String, Long>>,
        destinationCapabilities: StorageCapabilities?,
        destinationAvailableBytes: Long?,
        additionalDirectoryBytes: Long = 0L,
        safetyMarginBytes: Long = 0L
    ): PreflightCheckResult {
        if (files.isEmpty() && additionalDirectoryBytes <= 0L) {
            return PreflightCheckResult.Failed(
                code = PreflightErrorCode.EMPTY_SOURCE,
                title = "Nothing to transfer",
                message = "No source items were selected."
            )
        }

        if (destinationCapabilities?.canWrite == false) {
            return PreflightCheckResult.Failed(
                code = PreflightErrorCode.DESTINATION_READ_ONLY,
                title = "Destination is read-only",
                message = "${destinationCapabilities.providerName} does not allow writing to this folder."
            )
        }

        val maxSingleFile = destinationCapabilities?.maxSingleFileBytes
        if (maxSingleFile != null) {
            val oversized = files.firstOrNull { it.second > maxSingleFile }
            if (oversized != null) {
                val fsName = destinationCapabilities.filesystemHint.ifBlank { "FAT32" }
                return PreflightCheckResult.Failed(
                    code = PreflightErrorCode.FAT32_FILE_TOO_LARGE,
                    title = "$fsName 4 GB File Limit Exceeded",
                    message = "\"${oversized.first}\" (${FileFormatting.formatFileSize(oversized.second)}) exceeds the $fsName single-file limit of 4,294,967,295 bytes (4 GiB - 1 byte). Format the drive as exFAT or split the file before copying."
                )
            }
        }

        var totalRequiredBytes = additionalDirectoryBytes.coerceAtLeast(0L)
        for ((_, size) in files) {
            totalRequiredBytes = saturatedAdd(totalRequiredBytes, size.coerceAtLeast(0L))
        }
        val safeMargin = safetyMarginBytes.coerceAtLeast(0L)
        val requiredWithMargin = saturatedAdd(totalRequiredBytes, safeMargin)
        if (destinationAvailableBytes != null && requiredWithMargin > destinationAvailableBytes) {
            val marginSuffix = if (safeMargin > 0L) {
                " (+ ${FileFormatting.formatFileSize(safeMargin)} safety margin)"
            } else {
                ""
            }
            return PreflightCheckResult.Failed(
                code = PreflightErrorCode.INSUFFICIENT_FREE_SPACE,
                title = "Not Enough Free Space",
                message = "Transfer requires ${FileFormatting.formatFileSize(totalRequiredBytes)}$marginSuffix, but destination only has ${FileFormatting.formatFileSize(destinationAvailableBytes)} available."
            )
        }

        // Non-blocking advisory when a file > 4 GiB-1 is copied to an unknown removable filesystem
        val hasLargeFile = files.any { it.second > StorageCapabilities.FAT32_MAX_FILE_BYTES }
        val warning = if (hasLargeFile && maxSingleFile == null &&
            destinationCapabilities?.filesystemHint?.contains("OS-Managed", ignoreCase = true) == true
        ) {
            "File exceeds 4 GiB-1 byte — transfer will succeed on exFAT/NTFS/ext4, but FAT32 drives will reject it."
        } else {
            null
        }

        return PreflightCheckResult.Passed(warningMessage = warning)
    }

    /**
     * Maps a raw Linux/Android mount filesystem type token (e.g., `vfat`, `exfat`, `ntfs3`, `ext4`, `f2fs`)
     * to a clean display label and known single-file ceiling.
     */
    fun classifyFilesystemType(fsType: String): DetectedFilesystemInfo {
        return when (fsType.trim().lowercase(Locale.US)) {
            "vfat", "fat32", "msdos", "fat" -> DetectedFilesystemInfo(
                filesystemLabel = "FAT32",
                maxSingleFileBytes = StorageCapabilities.FAT32_MAX_FILE_BYTES
            )
            "exfat", "texfat", "sdfat" -> DetectedFilesystemInfo(
                filesystemLabel = "exFAT",
                maxSingleFileBytes = null
            )
            "ntfs", "ntfs3", "tntfs", "fuseblk" -> DetectedFilesystemInfo(
                filesystemLabel = "NTFS / FUSE Block",
                maxSingleFileBytes = null
            )
            "ext4" -> DetectedFilesystemInfo(
                filesystemLabel = "ext4",
                maxSingleFileBytes = null
            )
            "f2fs" -> DetectedFilesystemInfo(
                filesystemLabel = "F2FS",
                maxSingleFileBytes = null
            )
            "sdcardfs", "fuse" -> DetectedFilesystemInfo(
                filesystemLabel = "Android OS-Managed",
                maxSingleFileBytes = null
            )
            else -> DetectedFilesystemInfo(
                filesystemLabel = fsType.uppercase(Locale.US).ifBlank { "OS-Managed" },
                maxSingleFileBytes = null
            )
        }
    }

    /**
     * Resolves the most specific mounted filesystem entry for [targetPath] from lines in `/proc/self/mounts`.
     * Pure-Kotlin so it can be thoroughly tested on JVM without accessing host procfs.
     */
    fun resolveMountEntry(targetPath: String, mountLines: Sequence<String>): DetectedFilesystemInfo? {
        val normalizedTarget = targetPath.trimEnd('/').ifEmpty { "/" }
        var bestPrefixLen = -1
        var bestFsType: String? = null

        for (rawLine in mountLines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(' ')
            if (parts.size < 3) continue
            val mountPoint = parts[1].replace("\\040", " ").trimEnd('/').ifEmpty { "/" }
            val fsType = parts[2]

            val matches = normalizedTarget == mountPoint ||
                mountPoint == "/" ||
                normalizedTarget.startsWith("$mountPoint/")
            if (matches && mountPoint.length > bestPrefixLen) {
                bestPrefixLen = mountPoint.length
                bestFsType = fsType
            }
        }

        return bestFsType?.let { classifyFilesystemType(it) }
    }

    /**
     * Best-effort read-only lookup of the real kernel-mounted filesystem for a local `file://` path.
     * Never uses root and gracefully returns null if Android SELinux restricts `/proc/self/mounts`.
     */
    fun detectMountedFilesystemForPath(path: String): DetectedFilesystemInfo? {
        return try {
            val mountsFile = File("/proc/self/mounts")
            if (!mountsFile.exists() || !mountsFile.canRead()) return null
            mountsFile.useLines { lines -> resolveMountEntry(path, lines) }
        } catch (_: Throwable) {
            null
        }
    }

    internal fun saturatedAdd(a: Long, b: Long): Long {
        val left = a.coerceAtLeast(0L)
        val right = b.coerceAtLeast(0L)
        return if (Long.MAX_VALUE - left < right) Long.MAX_VALUE else left + right
    }
}

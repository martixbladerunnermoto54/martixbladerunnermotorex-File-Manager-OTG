package com.example.data.archive

import java.util.Locale

/**
 * Known archive & compressed container formats with explicit capability boundaries.
 */
enum class ArchiveFormat(
    val displayName: String,
    val primaryExtension: String,
    val extensions: Set<String>,
    val mimeType: String
) {
    ZIP(
        displayName = "ZIP / ZIP64",
        primaryExtension = ".zip",
        extensions = setOf(".zip", ".jar", ".apk", ".cbz", ".epub"),
        mimeType = "application/zip"
    ),
    TAR_GZ(
        displayName = "TAR.GZ (Gzipped Tar)",
        primaryExtension = ".tar.gz",
        extensions = setOf(".tar.gz", ".tgz"),
        mimeType = "application/gzip"
    ),
    TAR(
        displayName = "TAR (POSIX USTAR)",
        primaryExtension = ".tar",
        extensions = setOf(".tar"),
        mimeType = "application/x-tar"
    ),
    GZIP(
        displayName = "GZIP (.gz)",
        primaryExtension = ".gz",
        extensions = setOf(".gz"),
        mimeType = "application/gzip"
    ),
    SEVEN_ZIP(
        displayName = "7-Zip (.7z)",
        primaryExtension = ".7z",
        extensions = setOf(".7z"),
        mimeType = "application/x-7z-compressed"
    ),
    RAR(
        displayName = "RAR / RAR5 (.rar)",
        primaryExtension = ".rar",
        extensions = setOf(".rar"),
        mimeType = "application/vnd.rar"
    ),
    BZIP2(
        displayName = "BZIP2 (.bz2)",
        primaryExtension = ".bz2",
        extensions = setOf(".bz2", ".tar.bz2", ".tbz2"),
        mimeType = "application/x-bzip2"
    ),
    XZ(
        displayName = "XZ (.xz)",
        primaryExtension = ".xz",
        extensions = setOf(".xz", ".tar.xz", ".txz"),
        mimeType = "application/x-xz"
    ),
    ZSTD(
        displayName = "Zstandard (.zst)",
        primaryExtension = ".zst",
        extensions = setOf(".zst", ".tar.zst"),
        mimeType = "application/zstd"
    );

    companion object {
        val creatableFormats: List<ArchiveFormat> = listOf(ZIP, TAR_GZ, TAR)

        fun fromFileName(fileName: String): ArchiveFormat? {
            val lower = fileName.trim().lowercase(Locale.ROOT)
            // Check compound extensions before single extensions (.tar.gz before .gz)
            return when {
                lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> TAR_GZ
                lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") || lower.endsWith(".bz2") -> BZIP2
                lower.endsWith(".tar.xz") || lower.endsWith(".txz") || lower.endsWith(".xz") -> XZ
                lower.endsWith(".tar.zst") || lower.endsWith(".zst") -> ZSTD
                lower.endsWith(".tar") -> TAR
                lower.endsWith(".gz") -> GZIP
                lower.endsWith(".zip") || lower.endsWith(".jar") || lower.endsWith(".cbz") -> ZIP
                lower.endsWith(".7z") -> SEVEN_ZIP
                lower.endsWith(".rar") -> RAR
                else -> null
            }
        }
    }
}

enum class CompressionLevel(val label: String, val shortLabel: String, val deflateLevel: Int) {
    STORE("Store (0 — Fastest, No Compression)", "Store", 0),
    FAST("Fast (3 — Quick Deflate)", "Fast", 3),
    NORMAL("Normal (6 — Balanced)", "Normal", 6),
    MAXIMUM("Maximum (9 — Smallest Size)", "Max", 9)
}

/**
 * Capability matrix per Section 22: separates detection, browsing, extraction,
 * integrity testing, and creation honestly without overclaiming unsupported formats.
 */
data class ArchiveCapabilities(
    val format: ArchiveFormat,
    val canDetect: Boolean,
    val canBrowse: Boolean,
    val canExtract: Boolean,
    val canTestIntegrity: Boolean,
    val canCreate: Boolean,
    val supportNote: String
)

object ArchiveCapabilityRegistry {
    fun capabilitiesFor(format: ArchiveFormat): ArchiveCapabilities = when (format) {
        ArchiveFormat.ZIP -> ArchiveCapabilities(
            format = format,
            canDetect = true,
            canBrowse = true,
            canExtract = true,
            canTestIntegrity = true,
            canCreate = true,
            supportNote = "Full pure-Kotlin ZIP/ZIP64 browse, selective extract, CRC-32 integrity test, and Store/Fast/Normal/Max creation. Password-encrypted ZIP entries are detected and flagged."
        )
        ArchiveFormat.TAR_GZ -> ArchiveCapabilities(
            format = format,
            canDetect = true,
            canBrowse = true,
            canExtract = true,
            canTestIntegrity = true,
            canCreate = true,
            supportNote = "Full pure-Kotlin POSIX USTAR/PAX + GZIP browse, selective extract, header/stream integrity test, and .tar.gz creation."
        )
        ArchiveFormat.TAR -> ArchiveCapabilities(
            format = format,
            canDetect = true,
            canBrowse = true,
            canExtract = true,
            canTestIntegrity = true,
            canCreate = true,
            supportNote = "Full pure-Kotlin POSIX USTAR/PAX TAR browse, selective extract, header checksum integrity test, and .tar creation."
        )
        ArchiveFormat.GZIP -> ArchiveCapabilities(
            format = format,
            canDetect = true,
            canBrowse = true,
            canExtract = true,
            canTestIntegrity = true,
            canCreate = false,
            supportNote = "Single-file GZIP inspection, CRC/stream integrity test, and safe bounded decompression. Create multi-file compressed archives using TAR.GZ or ZIP."
        )
        ArchiveFormat.SEVEN_ZIP -> ArchiveCapabilities(
            format = format,
            canDetect = true,
            canBrowse = false,
            canExtract = false,
            canTestIntegrity = false,
            canCreate = false,
            supportNote = "UNSUPPORTED UNDER CURRENT ARCHITECTURE: Detected via 7z magic header, but LZMA/7z extraction/creation is not bundled in this zero-NDK pure-Kotlin build."
        )
        ArchiveFormat.RAR -> ArchiveCapabilities(
            format = format,
            canDetect = true,
            canBrowse = false,
            canExtract = false,
            canTestIntegrity = false,
            canCreate = false,
            supportNote = "UNSUPPORTED UNDER CURRENT ARCHITECTURE: Detected via RAR4/RAR5 magic header. RAR creation is proprietary and native/unrar decoders are excluded by zero-NDK policy."
        )
        ArchiveFormat.BZIP2, ArchiveFormat.XZ, ArchiveFormat.ZSTD -> ArchiveCapabilities(
            format = format,
            canDetect = true,
            canBrowse = false,
            canExtract = false,
            canTestIntegrity = false,
            canCreate = false,
            supportNote = "UNSUPPORTED UNDER CURRENT ARCHITECTURE: Recognized by magic-byte signature; native/third-party codec is not bundled in this pure-Kotlin build."
        )
    }
}

data class ArchiveEntryInfo(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val uncompressedSizeBytes: Long,
    val compressedSizeBytes: Long,
    val lastModifiedMs: Long,
    val crc32: Long? = null,
    val isEncrypted: Boolean = false,
    val isSymlink: Boolean = false
)

data class ArchiveIntegrityReport(
    val format: ArchiveFormat,
    val isValid: Boolean,
    val entriesChecked: Int,
    val totalUncompressedBytes: Long,
    val warnings: List<String> = emptyList(),
    val errorMessage: String? = null
)

data class ArchiveExtractionResult(
    val extractedFiles: Int,
    val extractedBytes: Long,
    val skippedUnsafeEntries: Int,
    val targetFolderName: String
)

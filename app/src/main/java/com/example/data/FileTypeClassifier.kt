package com.example.data

import com.example.data.archive.ArchiveFormat
import java.io.InputStream
import java.util.Locale

/**
 * Rich centralized file recognition result combining magic-byte signatures,
 * MIME metadata, and extension rules (with disguised-extension mismatch detection).
 */
data class FileTypeClassification(
    val formatName: String,
    val mimeType: String,
    val category: FileCategory,
    val archiveFormat: ArchiveFormat? = null,
    val detectedByMagicBytes: Boolean = false,
    val extensionMismatchWarning: String? = null
)

/**
 * Centralized pure-Kotlin file-type & magic-byte header classifier.
 * Never loads full files into memory; reads at most 512 bytes for header signatures
 * (including POSIX USTAR `"ustar"` magic at offset 257).
 */
object FileTypeClassifier {

    const val HEADER_SAMPLE_BYTES = 512

    fun readHeaderSample(input: InputStream, maxBytes: Int = HEADER_SAMPLE_BYTES): ByteArray {
        val buf = ByteArray(maxBytes)
        var offset = 0
        while (offset < maxBytes) {
            val read = input.read(buf, offset, maxBytes - offset)
            if (read <= 0) break
            offset += read
        }
        return if (offset == maxBytes) buf else buf.copyOf(offset)
    }

    fun classify(
        fileName: String,
        mimeHint: String? = null,
        isDirectory: Boolean = false,
        headerBytes: ByteArray? = null
    ): FileTypeClassification {
        if (isDirectory) {
            return FileTypeClassification(
                formatName = "Directory",
                mimeType = "vnd.android.document/directory",
                category = FileCategory.ALL
            )
        }

        val lowerName = fileName.trim().lowercase(Locale.ROOT)
        val extArchive = ArchiveFormat.fromFileName(fileName)
        val magicMatch = headerBytes?.takeIf { it.isNotEmpty() }?.let { detectByMagicBytes(it, lowerName) }

        if (magicMatch != null) {
            val mismatch = detectMismatchWarning(fileName, lowerName, extArchive, magicMatch)
            return magicMatch.copy(extensionMismatchWarning = mismatch)
        }

        // Fallback to extension + MIME classification
        if (extArchive != null) {
            return FileTypeClassification(
                formatName = extArchive.displayName,
                mimeType = extArchive.mimeType,
                category = if (lowerName.endsWith(".apk")) FileCategory.APKS else FileCategory.ARCHIVES,
                archiveFormat = extArchive,
                detectedByMagicBytes = false
            )
        }

        val resolvedMime = mimeHint?.takeIf { it.isNotBlank() && it != "*/*" } ?: "application/octet-stream"
        val category = FileFormatting.classifyCategory(fileName, resolvedMime, isDirectory = false)
        val ext = FileListSorter.extractExtension(fileName, isDirectory = false)
        val label = if (ext.isNotEmpty()) "${ext.uppercase(Locale.US)} File" else "Binary / Unknown"

        return FileTypeClassification(
            formatName = label,
            mimeType = resolvedMime,
            category = category,
            archiveFormat = null,
            detectedByMagicBytes = false
        )
    }

    private fun detectByMagicBytes(bytes: ByteArray, lowerName: String): FileTypeClassification? {
        fun startsWith(vararg sig: Int): Boolean {
            if (bytes.size < sig.size) return false
            for (i in sig.indices) {
                if ((bytes[i].toInt() and 0xFF) != sig[i]) return false
            }
            return true
        }

        fun matchesAt(offset: Int, ascii: String): Boolean {
            if (bytes.size < offset + ascii.length) return false
            for (i in ascii.indices) {
                if ((bytes[offset + i].toInt() and 0xFF) != ascii[i].code) return false
            }
            return true
        }

        // 1. Archive & container signatures
        if (startsWith(0x50, 0x4B, 0x03, 0x04) || startsWith(0x50, 0x4B, 0x05, 0x06) || startsWith(0x50, 0x4B, 0x07, 0x08)) {
            val isApk = lowerName.endsWith(".apk")
            return FileTypeClassification(
                formatName = if (isApk) "Android APK (ZIP Container)" else "ZIP Archive",
                mimeType = if (isApk) "application/vnd.android.package-archive" else "application/zip",
                category = if (isApk) FileCategory.APKS else FileCategory.ARCHIVES,
                archiveFormat = ArchiveFormat.ZIP,
                detectedByMagicBytes = true
            )
        }
        if (startsWith(0x1F, 0x8B)) {
            val isTarGz = lowerName.endsWith(".tar.gz") || lowerName.endsWith(".tgz")
            val fmt = if (isTarGz) ArchiveFormat.TAR_GZ else ArchiveFormat.GZIP
            return FileTypeClassification(
                formatName = fmt.displayName,
                mimeType = fmt.mimeType,
                category = FileCategory.ARCHIVES,
                archiveFormat = fmt,
                detectedByMagicBytes = true
            )
        }
        if (matchesAt(257, "ustar")) {
            return FileTypeClassification(
                formatName = ArchiveFormat.TAR.displayName,
                mimeType = ArchiveFormat.TAR.mimeType,
                category = FileCategory.ARCHIVES,
                archiveFormat = ArchiveFormat.TAR,
                detectedByMagicBytes = true
            )
        }
        if (startsWith(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)) {
            return FileTypeClassification(
                formatName = "RAR5 Archive",
                mimeType = ArchiveFormat.RAR.mimeType,
                category = FileCategory.ARCHIVES,
                archiveFormat = ArchiveFormat.RAR,
                detectedByMagicBytes = true
            )
        }
        if (startsWith(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)) {
            return FileTypeClassification(
                formatName = "RAR4 Archive",
                mimeType = ArchiveFormat.RAR.mimeType,
                category = FileCategory.ARCHIVES,
                archiveFormat = ArchiveFormat.RAR,
                detectedByMagicBytes = true
            )
        }
        if (startsWith(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)) {
            return FileTypeClassification(
                formatName = ArchiveFormat.SEVEN_ZIP.displayName,
                mimeType = ArchiveFormat.SEVEN_ZIP.mimeType,
                category = FileCategory.ARCHIVES,
                archiveFormat = ArchiveFormat.SEVEN_ZIP,
                detectedByMagicBytes = true
            )
        }
        if (startsWith(0x42, 0x5A, 0x68)) {
            return FileTypeClassification(
                formatName = ArchiveFormat.BZIP2.displayName,
                mimeType = ArchiveFormat.BZIP2.mimeType,
                category = FileCategory.ARCHIVES,
                archiveFormat = ArchiveFormat.BZIP2,
                detectedByMagicBytes = true
            )
        }
        if (startsWith(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00)) {
            return FileTypeClassification(
                formatName = ArchiveFormat.XZ.displayName,
                mimeType = ArchiveFormat.XZ.mimeType,
                category = FileCategory.ARCHIVES,
                archiveFormat = ArchiveFormat.XZ,
                detectedByMagicBytes = true
            )
        }
        if (startsWith(0x28, 0xB5, 0x2F, 0xFD)) {
            return FileTypeClassification(
                formatName = ArchiveFormat.ZSTD.displayName,
                mimeType = ArchiveFormat.ZSTD.mimeType,
                category = FileCategory.ARCHIVES,
                archiveFormat = ArchiveFormat.ZSTD,
                detectedByMagicBytes = true
            )
        }

        // 2. Images
        if (startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            return FileTypeClassification("PNG Image", "image/png", FileCategory.IMAGES, null, true)
        }
        if (startsWith(0xFF, 0xD8, 0xFF)) {
            return FileTypeClassification("JPEG Image", "image/jpeg", FileCategory.IMAGES, null, true)
        }
        if (matchesAt(0, "GIF87a") || matchesAt(0, "GIF89a")) {
            return FileTypeClassification("GIF Image", "image/gif", FileCategory.IMAGES, null, true)
        }
        if (matchesAt(0, "RIFF") && matchesAt(8, "WEBP")) {
            return FileTypeClassification("WebP Image", "image/webp", FileCategory.IMAGES, null, true)
        }
        if (startsWith(0x42, 0x4D)) {
            return FileTypeClassification("BMP Image", "image/bmp", FileCategory.IMAGES, null, true)
        }

        // 3. Documents, Media & System Binaries
        if (matchesAt(0, "%PDF-")) {
            return FileTypeClassification("PDF Document", "application/pdf", FileCategory.DOCUMENTS, null, true)
        }
        if (matchesAt(4, "ftyp")) {
            return FileTypeClassification("MP4 / ISO-BMFF Media", "video/mp4", FileCategory.VIDEOS, null, true)
        }
        if (matchesAt(0, "ID3") || (bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xE0) == 0xE0)) {
            return FileTypeClassification("MP3 Audio", "audio/mpeg", FileCategory.AUDIO, null, true)
        }
        if (matchesAt(0, "OggS")) {
            return FileTypeClassification("OGG Media", "audio/ogg", FileCategory.AUDIO, null, true)
        }
        if (matchesAt(0, "fLaC")) {
            return FileTypeClassification("FLAC Lossless Audio", "audio/flac", FileCategory.AUDIO, null, true)
        }
        if (matchesAt(0, "RIFF") && matchesAt(8, "WAVE")) {
            return FileTypeClassification("WAV Audio", "audio/wav", FileCategory.AUDIO, null, true)
        }
        if (matchesAt(0, "SQLite format 3\u0000")) {
            return FileTypeClassification("SQLite 3 Database", "application/vnd.sqlite3", FileCategory.DOCUMENTS, null, true)
        }
        if (startsWith(0x7F, 0x45, 0x4C, 0x46)) {
            return FileTypeClassification("ELF Executable / Binary", "application/x-executable", FileCategory.ALL, null, true)
        }
        if (matchesAt(0, "dex\n")) {
            return FileTypeClassification("Android DEX Bytecode", "application/octet-stream", FileCategory.APKS, null, true)
        }

        return null
    }

    private fun detectMismatchWarning(
        fileName: String,
        lowerName: String,
        extArchive: ArchiveFormat?,
        magic: FileTypeClassification
    ): String? {
        // ZIP container is legitimate for .docx/.xlsx/.pptx/.odt/.apk/.jar/.epub/.cbz
        if (magic.archiveFormat == ArchiveFormat.ZIP && (
                lowerName.endsWith(".docx") || lowerName.endsWith(".xlsx") ||
                    lowerName.endsWith(".pptx") || lowerName.endsWith(".odt") ||
                    lowerName.endsWith(".apk") || lowerName.endsWith(".jar") ||
                    lowerName.endsWith(".epub") || lowerName.endsWith(".cbz") ||
                    lowerName.endsWith(".zip")
                )
        ) {
            return null
        }

        if (extArchive != null && magic.archiveFormat != null && extArchive != magic.archiveFormat) {
            // Allow GZIP magic for .tar.gz
            if (!(extArchive == ArchiveFormat.TAR_GZ && magic.archiveFormat == ArchiveFormat.GZIP)) {
                return "Extension suggests ${extArchive.displayName}, but header bytes identify ${magic.formatName}."
            }
        }

        val ext = FileListSorter.extractExtension(fileName, isDirectory = false)
        if (ext == "jpg" || ext == "jpeg") {
            if (magic.mimeType == "image/png") {
                return "File is named .$ext, but magic bytes identify PNG Image."
            }
        } else if (ext == "png" && magic.mimeType == "image/jpeg") {
            return "File is named .png, but magic bytes identify JPEG Image."
        }
        return null
    }
}

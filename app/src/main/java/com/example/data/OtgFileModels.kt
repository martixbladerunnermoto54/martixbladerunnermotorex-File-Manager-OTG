package com.example.data

import android.net.Uri
import androidx.compose.runtime.Immutable
import com.example.data.analysis.ComparableDirEntry
import com.example.data.archive.ArchiveFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class WorkspaceTab(val label: String) {
    OTG_DRIVE("OTG USB DRIVE"),
    LOCAL_STORAGE("LOCAL STORAGE")
}

enum class FileCategory(val label: String) {
    ALL("All"),
    IMAGES("Images"),
    VIDEOS("Videos"),
    AUDIO("Audio"),
    DOCUMENTS("Documents"),
    APKS("APKs"),
    ARCHIVES("Archives"),
    LARGE_FILES("Large (>50 MB)")
}

@Immutable
data class FileItem(
    val uri: Uri,
    override val uriString: String,
    override val name: String,
    override val mimeType: String,
    override val sizeBytes: Long,
    override val lastModifiedMs: Long,
    override val isDirectory: Boolean,
    override val category: FileCategory,
    val canRead: Boolean,
    val canWrite: Boolean
) : SortableFileEntry, ComparableDirEntry {
    val extension: String
        get() = FileListSorter.extractExtension(name, isDirectory)

    val isHidden: Boolean
        get() = name.startsWith(".")

    val isLargeFile: Boolean
        get() = !isDirectory && sizeBytes >= LARGE_FILE_THRESHOLD_BYTES

    val isZipArchive: Boolean
        get() = !isDirectory && (extension == "zip" || mimeType.equals("application/zip", ignoreCase = true))

    val isArchiveContainer: Boolean
        get() = !isDirectory && extension != "apk" && ArchiveFormat.fromFileName(name) != null

    val isImagePreviewable: Boolean
        get() = !isDirectory && category == FileCategory.IMAGES

    val isTextPreviewable: Boolean
        get() = !isDirectory && sizeBytes <= MAX_TEXT_PREVIEW_BYTES && (
            mimeType.startsWith("text/", ignoreCase = true) ||
                mimeType.contains("json", ignoreCase = true) ||
                mimeType.contains("xml", ignoreCase = true) ||
                extension in textPreviewExts
            )

    companion object {
        const val LARGE_FILE_THRESHOLD_BYTES = 50L * 1024L * 1024L
        const val MAX_TEXT_PREVIEW_BYTES = 2L * 1024L * 1024L
        private val textPreviewExts = setOf(
            "txt", "log", "md", "json", "xml", "csv", "yaml", "yml", "ini", "cfg", "conf",
            "kt", "java", "py", "js", "ts", "html", "css", "sh", "c", "cpp", "h", "gradle", "properties"
        )
    }
}

@Immutable
data class SavedFolderRoot(
    val treeUri: Uri,
    val uriString: String,
    val displayName: String,
    val isRemovableUsb: Boolean
)

@Immutable
data class BreadcrumbItem(
    val label: String,
    val uri: Uri
)

@Immutable
data class StorageUsageInfo(
    val totalBytes: Long,
    val availableBytes: Long,
    val usedBytes: Long,
    val usedFraction: Float,
    val volumeLabel: String
)

enum class TransferMode(val label: String) {
    COPY("Copying"),
    MOVE("Moving"),
    ZIP_COMPRESS("Creating Archive"),
    ZIP_EXTRACT("Extracting Archive")
}

@Immutable
data class TransferProgressState(
    val isActive: Boolean = false,
    val mode: TransferMode = TransferMode.COPY,
    val currentFileName: String = "",
    val completedFiles: Int = 0,
    val totalFiles: Int = 0,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val speedMBps: Double = 0.0,
    val elapsedMs: Long = 0L,
    val estimatedRemainingMs: Long? = null
) {
    val progressFraction: Float
        get() = when {
            totalBytes > 0L -> (bytesTransferred.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            totalFiles > 0 -> (completedFiles.toFloat() / totalFiles.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

enum class HashMatchResult(val label: String) {
    EMPTY(""),
    MATCH_CRC32("MATCHES CRC32"),
    MATCH_MD5("MATCHES MD5"),
    MATCH_SHA1("MATCHES SHA-1"),
    MATCH_SHA256("MATCHES SHA-256"),
    MISMATCH("NO MATCH (HASH MISMATCH)")
}

@Immutable
data class FileHashes(
    val md5: String,
    val sha1: String = "",
    val sha256: String,
    val crc32: String = ""
) {
    fun verifyExpectedHash(expectedRaw: String): HashMatchResult {
        val cleaned = expectedRaw.trim().replace(" ", "").replace("-", "").lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return HashMatchResult.EMPTY
        return when {
            cleaned == sha256.lowercase(Locale.ROOT) -> HashMatchResult.MATCH_SHA256
            sha1.isNotEmpty() && cleaned == sha1.lowercase(Locale.ROOT) -> HashMatchResult.MATCH_SHA1
            cleaned == md5.lowercase(Locale.ROOT) -> HashMatchResult.MATCH_MD5
            crc32.isNotEmpty() && cleaned == crc32.lowercase(Locale.ROOT) -> HashMatchResult.MATCH_CRC32
            else -> HashMatchResult.MISMATCH
        }
    }
}

@Immutable
data class FolderSizeStats(
    val totalBytes: Long,
    val fileCount: Int,
    val folderCount: Int
)

object FileFormatting {
    private val imageExts = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "dng", "raw")
    private val videoExts = setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts", "flv")
    private val audioExts = setOf("mp3", "wav", "flac", "ogg", "m4a", "aac", "opus", "wma", "amr")
    private val docExts = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv",
        "json", "xml", "html", "rtf", "odt", "ods", "odp", "epub", "log", "kt", "java", "py", "sh", "yml", "yaml"
    )
    private val archiveExts = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst", "tgz", "iso")
    private val illegalChars = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]")

    fun classifyCategory(name: String, mimeType: String, isDirectory: Boolean): FileCategory {
        if (isDirectory) return FileCategory.ALL
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        val mime = mimeType.lowercase(Locale.US)
        return when {
            ext == "apk" || ext == "apks" || ext == "xapk" ||
                mime == "application/vnd.android.package-archive" -> FileCategory.APKS
            mime.startsWith("image/") || ext in imageExts -> FileCategory.IMAGES
            mime.startsWith("video/") || ext in videoExts -> FileCategory.VIDEOS
            mime.startsWith("audio/") || ext in audioExts -> FileCategory.AUDIO
            ext in archiveExts || mime.contains("zip") || mime.contains("compressed") ||
                mime.contains("archive") || mime.contains("gzip") -> FileCategory.ARCHIVES
            ext in docExts || mime.startsWith("text/") || mime == "application/pdf" ||
                mime.contains("document") || mime.contains("spreadsheet") ||
                mime.contains("presentation") -> FileCategory.DOCUMENTS
            else -> FileCategory.ALL
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 0L) return "0 B"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatDate(epochMs: Long): String {
        if (epochMs <= 0L) return "Unknown"
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return fmt.format(Date(epochMs))
    }

    fun formatDuration(durationMs: Long): String {
        val totalSec = (durationMs.coerceAtLeast(0L) / 1000L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return if (mins >= 60L) {
            val hrs = mins / 60L
            String.format(Locale.US, "%d:%02d:%02d", hrs, mins % 60L, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun sanitizeName(raw: String, fallback: String = "untitled"): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") return fallback
        val cleaned = trimmed.replace("..", "_").replace(illegalChars, "_").trim('.').trim()
        return cleaned.ifEmpty { fallback }.take(200)
    }

    fun applyBatchRenamePattern(
        originalName: String,
        isDirectory: Boolean,
        prefix: String,
        suffix: String,
        index: Int,
        appendCounter: Boolean
    ): String {
        val dot = if (isDirectory) -1 else originalName.lastIndexOf('.')
        val base = if (dot > 0) originalName.substring(0, dot) else originalName
        val ext = if (dot > 0) originalName.substring(dot) else ""
        val counterPart = if (appendCounter) String.format(Locale.US, "_%03d", index) else ""
        return sanitizeName("$prefix$base$suffix$counterPart$ext", originalName)
    }
}

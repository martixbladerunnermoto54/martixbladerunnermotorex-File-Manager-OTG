package com.example.data

import android.net.Uri
import androidx.compose.runtime.Immutable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FileCategory(val label: String) {
    ALL("All"),
    IMAGES("Images"),
    VIDEOS("Videos"),
    AUDIO("Audio"),
    DOCUMENTS("Documents"),
    ARCHIVES("Archives"),
    APKS("APKs"),
    LARGE_FILES("Large Files")
}

enum class NodeSource(val label: String) {
    LOCAL("Internal Storage"),
    SAF("Storage Provider"),
    USB_OTG("USB OTG")
}

enum class TransferMode(val label: String) {
    COPY("Copying"),
    MOVE("Moving"),
    DELETE("Deleting"),
    ZIP_COMPRESS("Compressing"),
    ZIP_EXTRACT("Extracting")
}

@Immutable
data class FileItem(
    val uri: Uri,
    val uriString: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val isDirectory: Boolean,
    val category: FileCategory,
    val canRead: Boolean = true,
    val canWrite: Boolean = true
) {
    val isHidden: Boolean get() = name.startsWith(".")
    val isLargeFile: Boolean get() = !isDirectory && sizeBytes >= LARGE_FILE_THRESHOLD_BYTES
    val isArchiveContainer: Boolean
        get() {
            if (isDirectory) return false
            val lower = name.lowercase(Locale.ROOT)
            return lower.endsWith(".zip") || lower.endsWith(".tar") || lower.endsWith(".gz") ||
                lower.endsWith(".tgz") || lower.endsWith(".tar.gz") || lower.endsWith(".xapk") ||
                lower.endsWith(".apks") || lower.endsWith(".apkm") || lower.endsWith(".jar")
        }

    fun toUnifiedNode(source: NodeSource = if (uri.scheme == "file") NodeSource.LOCAL else if (uri.scheme == "usb") NodeSource.USB_OTG else NodeSource.SAF): UnifiedNode =
        UnifiedNode(
            uriString = uriString,
            name = name,
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
            isDirectory = isDirectory,
            mimeType = mimeType,
            nodeSource = source,
            canRead = canRead,
            canWrite = canWrite
        )

    companion object {
        const val LARGE_FILE_THRESHOLD_BYTES = 50L * 1024L * 1024L
    }
}

@Immutable
data class SavedFolderRoot(
    val uriString: String,
    val displayName: String,
    val addedAtMs: Long = System.currentTimeMillis()
)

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
    val estimatedRemainingMs: Long = 0L
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (bytesTransferred.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        else if (totalFiles > 0) (completedFiles.toFloat() / totalFiles.toFloat()).coerceIn(0f, 1f)
        else 0f
}

object FileFormatting {
    private val INVALID_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "svg")
    private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "ts", "flv", "wmv")
    private val AUDIO_EXTS = setOf("mp3", "wav", "flac", "m4a", "aac", "ogg", "opus", "wma", "amr", "mid")
    private val ARCHIVE_EXTS = setOf("zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "jar")
    private val APK_EXTS = setOf("apk", "xapk", "apks", "apkm")
    private val DOC_EXTS = setOf(
        "pdf", "txt", "md", "csv", "json", "xml", "html", "htm", "log", "kt", "java",
        "py", "js", "ts", "css", "yml", "yaml", "ini", "conf", "sh", "sql",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "odp", "ods", "rtf", "epub"
    )

    fun formatFileSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatDate(epochMs: Long): String {
        if (epochMs <= 0L) return "Unknown date"
        val fmt = SimpleDateFormat("dd MMM yyyy", Locale.US)
        return fmt.format(Date(epochMs))
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L)) / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    fun sanitizeName(raw: String): String {
        val cleaned = raw.replace(INVALID_CHARS, "_").trim().trimEnd('.')
        return cleaned.ifBlank { "unnamed" }
    }

    fun classifyCategory(name: String, mimeType: String, isDirectory: Boolean): FileCategory {
        if (isDirectory) return FileCategory.ALL
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType.lowercase(Locale.ROOT)
        return when {
            ext in IMAGE_EXTS || mime.startsWith("image/") -> FileCategory.IMAGES
            ext in VIDEO_EXTS || mime.startsWith("video/") -> FileCategory.VIDEOS
            ext in AUDIO_EXTS || mime.startsWith("audio/") -> FileCategory.AUDIO
            ext in APK_EXTS || mime == "application/vnd.android.package-archive" -> FileCategory.APKS
            ext in ARCHIVE_EXTS || mime == "application/zip" || mime.contains("tar") || mime.contains("gzip") -> FileCategory.ARCHIVES
            ext in DOC_EXTS || mime.startsWith("text/") || mime == "application/pdf" -> FileCategory.DOCUMENTS
            else -> FileCategory.ALL
        }
    }
}

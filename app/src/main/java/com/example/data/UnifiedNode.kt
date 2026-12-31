package com.example.data

import androidx.compose.runtime.Immutable
import java.util.Locale

enum class NodeSource(val label: String) {
    LOCAL("Internal"),
    SAF("SAF / External"),
    USB_OTG("USB OTG"),
    ARCHIVE("Archive"),
    VAULT("Safe Vault"),
    SHIZUKU("Shizuku Bridge")
}

/**
 * Unified storage node abstracting Local Storage, SAF, Direct USB OTG,
 * Virtual Archives, and Safe Vault items into one immutable contract.
 */
@Immutable
data class UnifiedNode(
    val uriString: String,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val isDirectory: Boolean,
    val mimeType: String,
    val nodeSource: NodeSource,
    val archivePath: String? = null,
    val canRead: Boolean = true,
    val canWrite: Boolean = false
) {
    val extension: String
        get() = FileListSorter.extractExtension(name, isDirectory)

    val isVideoPlayable: Boolean
        get() = !isDirectory && (
            mimeType.startsWith("video/", ignoreCase = true) ||
                extension in VIDEO_EXTENSIONS
            )

    val isAudioPlayable: Boolean
        get() = !isDirectory && (
            mimeType.startsWith("audio/", ignoreCase = true) ||
                extension in AUDIO_EXTENSIONS
            )

    val isPdfDocument: Boolean
        get() = !isDirectory && (
            extension == "pdf" || mimeType.equals("application/pdf", ignoreCase = true)
            )

    val isOfficeDocument: Boolean
        get() = !isDirectory && extension in OFFICE_EXTENSIONS

    val isCsvDocument: Boolean
        get() = !isDirectory && extension in CSV_EXTENSIONS

    val isSubtitleFile: Boolean
        get() = !isDirectory && extension in SUBTITLE_EXTENSIONS

    val isCodeOrTextEditable: Boolean
        get() = !isDirectory && (
            mimeType.startsWith("text/", ignoreCase = true) ||
                mimeType.contains("json", ignoreCase = true) ||
                mimeType.contains("xml", ignoreCase = true) ||
                extension in EDITABLE_TEXT_EXTENSIONS
            )

    companion object {
        val VIDEO_EXTENSIONS = setOf(
            "mp4", "m4v", "mkv", "webm", "3gp", "3gpp", "ts", "mts", "m2ts",
            "mov", "avi", "flv", "wmv", "mpg", "mpeg", "ogv"
        )
        val AUDIO_EXTENSIONS = setOf(
            "mp3", "aac", "m4a", "flac", "wav", "ogg", "oga", "opus",
            "amr", "awb", "mid", "midi", "wma", "aiff", "mka"
        )
        val OFFICE_EXTENSIONS = setOf("docx", "xlsx", "pptx", "odt", "ods", "odp")
        val CSV_EXTENSIONS = setOf("csv", "tsv")
        val SUBTITLE_EXTENSIONS = setOf("srt", "vtt", "ass", "ssa")
        val EDITABLE_TEXT_EXTENSIONS = setOf(
            "txt", "log", "md", "markdown", "json", "xml", "csv", "tsv",
            "yaml", "yml", "ini", "cfg", "conf", "kt", "kts", "java",
            "py", "js", "ts", "html", "css", "sh", "properties", "gradle", "sql"
        )

        fun inferSource(uriString: String, archivePath: String? = null): NodeSource {
            if (!archivePath.isNullOrBlank()) return NodeSource.ARCHIVE
            val lower = uriString.lowercase(Locale.ROOT)
            return when {
                lower.startsWith("usb://") -> NodeSource.USB_OTG
                lower.startsWith("vault://") -> NodeSource.VAULT
                lower.startsWith("shizuku://") -> NodeSource.SHIZUKU
                lower.startsWith("content://") -> NodeSource.SAF
                else -> NodeSource.LOCAL
            }
        }
    }
}

fun FileItem.toUnifiedNode(archivePath: String? = null): UnifiedNode = UnifiedNode(
    uriString = uriString,
    name = name,
    sizeBytes = sizeBytes,
    lastModifiedMs = lastModifiedMs,
    isDirectory = isDirectory,
    mimeType = mimeType,
    nodeSource = UnifiedNode.inferSource(uriString, archivePath),
    archivePath = archivePath,
    canRead = canRead,
    canWrite = canWrite
)

package com.example.data

import androidx.compose.runtime.Immutable
import java.util.Locale

@Immutable
data class UnifiedNode(
    val uriString: String,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val isDirectory: Boolean,
    val mimeType: String,
    val nodeSource: NodeSource,
    val canRead: Boolean = true,
    val canWrite: Boolean = false
) {
    val extension: String
        get() = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    val isVideo: Boolean
        get() = !isDirectory && (extension in VIDEO_EXTENSIONS || mimeType.startsWith("video/"))

    val isAudio: Boolean
        get() = !isDirectory && (extension in AUDIO_EXTENSIONS || mimeType.startsWith("audio/"))

    val isImage: Boolean
        get() = !isDirectory && (extension in IMAGE_EXTENSIONS || mimeType.startsWith("image/"))

    val isPdf: Boolean
        get() = !isDirectory && (extension == "pdf" || mimeType == "application/pdf")

    val isArchive: Boolean
        get() = !isDirectory && extension in ARCHIVE_EXTENSIONS

    companion object {
        val AUDIO_EXTENSIONS = setOf("mp3", "wav", "flac", "m4a", "aac", "ogg", "opus", "wma", "amr", "mid")
        val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "ts", "flv", "wmv")
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
        val ARCHIVE_EXTENSIONS = setOf("zip", "tar", "gz", "tgz", "xapk", "apks", "apkm", "jar")
    }
}

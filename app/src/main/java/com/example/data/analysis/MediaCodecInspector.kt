package com.example.data.analysis

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.example.data.FileFormatting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale

data class MediaCodecReport(
    val containerLabel: String,
    val durationMs: Long,
    val overallBitrateBps: Long,
    val videoCodec: String? = null,
    val resolution: String? = null,
    val frameRateFps: Float? = null,
    val audioCodec: String? = null,
    val audioSampleRateHz: Int? = null,
    val audioChannelCount: Int? = null,
    val subtitleTracks: List<String> = emptyList()
) {
    fun formattedSummaryLines(): List<Pair<String, String>> {
        val rows = mutableListOf<Pair<String, String>>()
        rows.add("CONTAINER" to containerLabel)
        if (durationMs > 0L) rows.add("DURATION" to FileFormatting.formatDuration(durationMs))
        if (overallBitrateBps > 0L) {
            val kbps = overallBitrateBps / 1000L
            rows.add("BITRATE" to if (kbps >= 1000L) String.format(Locale.US, "%.2f Mbps", kbps / 1000.0) else "$kbps kbps")
        }
        if (videoCodec != null) {
            val vDetails = buildString {
                append(videoCodec)
                if (resolution != null) append(" • $resolution")
                if (frameRateFps != null && frameRateFps > 0f) {
                    append(String.format(Locale.US, " • %.2f fps", frameRateFps))
                }
            }
            rows.add("VIDEO TRACK" to vDetails)
        }
        if (audioCodec != null) {
            val aDetails = buildString {
                append(audioCodec)
                if (audioSampleRateHz != null && audioSampleRateHz > 0) {
                    append(String.format(Locale.US, " • %.1f kHz", audioSampleRateHz / 1000.0))
                }
                if (audioChannelCount != null && audioChannelCount > 0) {
                    val ch = when (audioChannelCount) {
                        1 -> "Mono"
                        2 -> "Stereo"
                        6 -> "5.1"
                        8 -> "7.1"
                        else -> "${audioChannelCount}ch"
                    }
                    append(" • $ch")
                }
            }
            rows.add("AUDIO TRACK" to aDetails)
        }
        if (subtitleTracks.isNotEmpty()) {
            rows.add("SUBTITLES" to subtitleTracks.joinToString(", "))
        }
        return rows
    }
}

/**
 * Pure Android-SDK offline Video & Audio Codec Analyzer using [MediaExtractor] and [MediaMetadataRetriever].
 * Supports Tier-1 (`file://`), Tier-2 (`content://`), and Tier-3 (`usb://` via bounded temp copy deleted in `finally`).
 */
class MediaCodecInspector(
    private val context: Context,
    private val openTieredStream: (Uri) -> InputStream?
) {
    companion object {
        private const val USB_PROBE_MAX_BYTES = 12L * 1024L * 1024L // Bounded 12 MB probe for Tier-3 USB streams
        private const val BUFFER_BYTES = 64 * 1024

        fun friendlyCodecName(mime: String?): String = when (mime?.lowercase(Locale.ROOT)) {
            "video/avc" -> "H.264 / AVC"
            "video/hevc" -> "H.265 / HEVC"
            "video/av01" -> "AV1"
            "video/x-vnd.on2.vp9" -> "VP9"
            "video/x-vnd.on2.vp8" -> "VP8"
            "video/mp4v-es" -> "MPEG-4 Visual"
            "video/mpeg2" -> "MPEG-2"
            "audio/mp4a-latm" -> "AAC"
            "audio/mpeg" -> "MP3"
            "audio/opus" -> "Opus"
            "audio/vorbis" -> "Vorbis"
            "audio/flac" -> "FLAC"
            "audio/ac3" -> "Dolby Digital (AC-3)"
            "audio/eac3" -> "Dolby Digital+ (E-AC-3)"
            "audio/raw" -> "PCM"
            "text/vtt" -> "WebVTT"
            "application/x-subrip" -> "SRT"
            else -> mime?.substringAfter('/')?.uppercase(Locale.ROOT) ?: "Unknown"
        }
    }

    suspend fun inspect(uri: Uri, fileName: String): Result<MediaCodecReport> = withContext(Dispatchers.IO) {
        var tempProbeFile: File? = null
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        try {
            when (uri.scheme) {
                "file" -> {
                    val path = uri.path ?: throw IllegalArgumentException("Invalid local media URI.")
                    extractor.setDataSource(path)
                    runCatching { retriever.setDataSource(path) }
                }
                "content" -> {
                    extractor.setDataSource(context, uri, null)
                    runCatching { retriever.setDataSource(context, uri) }
                }
                else -> {
                    // Tier-3 usb:// stream: copy bounded header/probe to app cache and delete in finally
                    tempProbeFile = File.createTempFile("br_media_probe_", ".tmp", context.cacheDir)
                    openTieredStream(uri)?.use { input ->
                        FileOutputStream(tempProbeFile).use { out ->
                            val buf = ByteArray(BUFFER_BYTES)
                            var written = 0L
                            while (written < USB_PROBE_MAX_BYTES) {
                                val read = input.read(buf)
                                if (read < 0) break
                                val toWrite = minOf(read.toLong(), USB_PROBE_MAX_BYTES - written).toInt()
                                out.write(buf, 0, toWrite)
                                written += toWrite
                            }
                        }
                    } ?: throw IllegalStateException("Unable to open USB media stream.")
                    extractor.setDataSource(tempProbeFile.absolutePath)
                    runCatching { retriever.setDataSource(tempProbeFile.absolutePath) }
                }
            }

            var videoCodec: String? = null
            var resolution: String? = null
            var fps: Float? = null
            var audioCodec: String? = null
            var sampleRate: Int? = null
            var channels: Int? = null
            var maxTrackDurationUs = 0L
            val subtitles = mutableListOf<String>()

            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    maxTrackDurationUs = maxOf(maxTrackDurationUs, fmt.getLong(MediaFormat.KEY_DURATION))
                }
                when {
                    mime.startsWith("video/") && videoCodec == null -> {
                        videoCodec = friendlyCodecName(mime)
                        val w = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else 0
                        val h = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else 0
                        if (w > 0 && h > 0) resolution = "${w}×${h}"
                        if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                            fps = runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }
                                .getOrElse { runCatching { fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrNull() }
                        }
                    }
                    mime.startsWith("audio/") && audioCodec == null -> {
                        audioCodec = friendlyCodecName(mime)
                        if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    mime.startsWith("text/") || mime.contains("sub") || mime.contains("cea-") -> {
                        val lang = if (fmt.containsKey(MediaFormat.KEY_LANGUAGE)) fmt.getString(MediaFormat.KEY_LANGUAGE) else null
                        val label = friendlyCodecName(mime)
                        subtitles.add(if (!lang.isNullOrBlank() && lang != "und") "$label ($lang)" else label)
                    }
                }
            }

            val retrieverDurationMs = runCatching {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            }.getOrDefault(0L)
            val durationMs = if (retrieverDurationMs > 0L) retrieverDurationMs else (maxTrackDurationUs / 1000L)
            val bitrateBps = runCatching {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
            }.getOrDefault(0L)
            val ext = fileName.substringAfterLast('.', "").uppercase(Locale.ROOT)
            val containerLabel = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                ?.let { if (ext.isNotEmpty()) "$ext ($it)" else it }
                ?: if (ext.isNotEmpty()) ext else "Media Container"

            Result.success(
                MediaCodecReport(
                    containerLabel = containerLabel,
                    durationMs = durationMs,
                    overallBitrateBps = bitrateBps,
                    videoCodec = videoCodec,
                    resolution = resolution,
                    frameRateFps = fps,
                    audioCodec = audioCodec,
                    audioSampleRateHz = sampleRate,
                    audioChannelCount = channels,
                    subtitleTracks = subtitles
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { extractor.release() }
            runCatching { retriever.release() }
            tempProbeFile?.let { runCatching { it.delete() } }
        }
    }
}

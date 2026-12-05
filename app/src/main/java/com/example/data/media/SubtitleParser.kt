package com.example.data.media

import androidx.compose.runtime.Immutable
import java.util.Locale

@Immutable
data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

/**
 * Pure-Kotlin offline subtitle parser supporting SubRip (.srt), WebVTT (.vtt),
 * and SubStation Alpha (.ass / .ssa) with clean tag stripping and O(log n) lookup.
 */
object SubtitleParser {

    private val SRT_TIME_REGEX =
        Regex("""(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})""")
    private val VTT_SHORT_TIME_REGEX =
        Regex("""(\d{2}):(\d{2})\.(\d{1,3})\s*-->\s*(\d{2}):(\d{2})\.(\d{1,3})""")
    private val ASS_TAG_REGEX = Regex("""\{[^}]*\}""")
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")

    fun parse(content: String, extension: String = "srt"): List<SubtitleCue> {
        val cleaned = content.removePrefix("\uFEFF")
        val ext = extension.lowercase(Locale.ROOT)
        return when {
            ext == "ass" || ext == "ssa" || cleaned.contains("[Events]", ignoreCase = true) ->
                parseAss(cleaned)
            ext == "vtt" || cleaned.trimStart().startsWith("WEBVTT", ignoreCase = true) ->
                parseSrtOrVtt(cleaned)
            else ->
                parseSrtOrVtt(cleaned)
        }
    }

    private fun parseSrtOrVtt(content: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val normalized = content.replace("\r\n", "\n").replace('\r', '\n')
        val blocks = normalized.split("\n\n")
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            var timeLineIndex = -1
            var startMs = -1L
            var endMs = -1L
            for (i in lines.indices) {
                val fullMatch = SRT_TIME_REGEX.find(lines[i])
                if (fullMatch != null) {
                    val g = fullMatch.groupValues
                    startMs = toMillis(g[1], g[2], g[3], g[4])
                    endMs = toMillis(g[5], g[6], g[7], g[8])
                    timeLineIndex = i
                    break
                }
                val shortMatch = VTT_SHORT_TIME_REGEX.find(lines[i])
                if (shortMatch != null) {
                    val g = shortMatch.groupValues
                    startMs = toMillis("0", g[1], g[2], g[3])
                    endMs = toMillis("0", g[4], g[5], g[6])
                    timeLineIndex = i
                    break
                }
            }
            if (timeLineIndex >= 0 && startMs >= 0L && endMs > startMs) {
                val rawText = lines.drop(timeLineIndex + 1).joinToString("\n")
                val plain = sanitizeSubtitleText(rawText)
                if (plain.isNotEmpty()) {
                    cues.add(SubtitleCue(startMs = startMs, endMs = endMs, text = plain))
                }
            }
        }
        return cues.sortedBy { it.startMs }
    }

    private fun parseAss(content: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        val normalized = content.replace("\r\n", "\n").replace('\r', '\n')
        for (rawLine in normalized.lines()) {
            val line = rawLine.trim()
            if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
            val payload = line.substringAfter(':').trim()
            // Standard ASS Dialogue format has 10 comma-separated fields; text is field 9+
            val parts = payload.split(',', limit = 10)
            if (parts.size < 10) continue
            val startMs = parseAssTimestamp(parts[1].trim())
            val endMs = parseAssTimestamp(parts[2].trim())
            if (startMs < 0L || endMs <= startMs) continue
            val plain = sanitizeSubtitleText(parts[9])
            if (plain.isNotEmpty()) {
                cues.add(SubtitleCue(startMs = startMs, endMs = endMs, text = plain))
            }
        }
        return cues.sortedBy { it.startMs }
    }

    private fun parseAssTimestamp(raw: String): Long {
        // Format: H:MM:SS.cc (centiseconds)
        val segments = raw.split(':', '.')
        if (segments.size < 4) return -1L
        val h = segments[0].toLongOrNull() ?: return -1L
        val m = segments[1].toLongOrNull() ?: return -1L
        val s = segments[2].toLongOrNull() ?: return -1L
        val cs = segments[3].padEnd(2, '0').take(2).toLongOrNull() ?: return -1L
        return ((h * 3600L) + (m * 60L) + s) * 1000L + (cs * 10L)
    }

    private fun toMillis(hStr: String, mStr: String, sStr: String, msStr: String): Long {
        val h = hStr.toLongOrNull() ?: 0L
        val m = mStr.toLongOrNull() ?: 0L
        val s = sStr.toLongOrNull() ?: 0L
        val ms = msStr.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return ((h * 3600L) + (m * 60L) + s) * 1000L + ms
    }

    private fun sanitizeSubtitleText(raw: String): String {
        return raw
            .replace("\\N", "\n")
            .replace("\\n", "\n")
            .replace(ASS_TAG_REGEX, "")
            .replace(HTML_TAG_REGEX, "")
            .trim()
    }

    /**
     * Fast binary-search cue lookup for smooth 60fps video subtitle overlays.
     */
    fun findCueAt(cues: List<SubtitleCue>, positionMs: Long): SubtitleCue? {
        if (cues.isEmpty() || positionMs < 0L) return null
        var low = 0
        var high = cues.lastIndex
        var candidate = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (cues[mid].startMs <= positionMs) {
                candidate = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        if (candidate < 0) return null
        // Check candidate and immediate neighbors for overlapping cues
        var idx = candidate
        while (idx >= 0 && idx >= candidate - 4) {
            val cue = cues[idx]
            if (positionMs in cue.startMs..cue.endMs) return cue
            idx--
        }
        return null
    }
}

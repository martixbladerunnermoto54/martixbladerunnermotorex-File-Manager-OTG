package com.example.data.media

import androidx.compose.runtime.Immutable

enum class VideoAspectMode(val label: String) {
    FIT("Fit"),
    FILL("Fill"),
    ORIGINAL_100("100% Original"),
    CENTERED("Centered"),
    STRETCH("Stretch"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3"),
    RATIO_21_9("21:9")
}

enum class VideoRepeatMode(val label: String) {
    OFF("Off"),
    REPEAT_ONE("Repeat One"),
    REPEAT_ALL("Repeat All")
}

object VideoViewportMath {
    const val MIN_ZOOM = 0.5f
    const val MAX_ZOOM = 4.0f
    const val ZOOM_STEP = 0.15f
    const val MIN_SUBTITLE_OFFSET_MS = -30_000L
    const val MAX_SUBTITLE_OFFSET_MS = 30_000L

    fun clampZoom(zoom: Float): Float = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
    fun stepZoomIn(current: Float): Float = clampZoom(current + ZOOM_STEP)
    fun stepZoomOut(current: Float): Float = clampZoom(current - ZOOM_STEP)
    fun clampSubtitleOffset(offsetMs: Long): Long = offsetMs.coerceIn(MIN_SUBTITLE_OFFSET_MS, MAX_SUBTITLE_OFFSET_MS)
    fun effectiveSubtitleLookupMs(positionMs: Long, offsetMs: Long): Long = (positionMs + offsetMs).coerceAtLeast(0L)
}

object AbLoopMath {
    fun nextState(currentPosMs: Long, startMs: Long?, endMs: Long?): Pair<Long?, Long?> = when {
        startMs == null -> currentPosMs.coerceAtLeast(0L) to null
        endMs == null -> {
            val s = minOf(startMs, currentPosMs)
            val e = maxOf(startMs, currentPosMs)
            if (e - s < 500L) s to (s + 1000L) else s to e
        }
        else -> null to null
    }

    fun shouldLoopBack(positionMs: Long, startMs: Long?, endMs: Long?): Boolean {
        if (startMs == null || endMs == null || endMs <= startMs) return false
        return positionMs >= endMs
    }
}

@Immutable
data class LyricLine(val timestampMs: Long, val text: String)

object LrcLyricsParser {
    private val TIMESTAMP_REGEX = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")

    fun parse(rawLrc: String): List<LyricLine> {
        if (rawLrc.isBlank()) return emptyList()
        val results = mutableListOf<LyricLine>()
        for (line in rawLrc.lineSequence()) {
            val matches = TIMESTAMP_REGEX.findAll(line).toList()
            if (matches.isEmpty()) continue
            val text = line.replace(TIMESTAMP_REGEX, "").trim()
            if (text.isEmpty()) continue
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: continue
                val sec = m.groupValues[2].toLongOrNull() ?: continue
                val fracRaw = m.groupValues.getOrNull(3).orEmpty()
                val ms = when (fracRaw.length) {
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    3 -> fracRaw.toLongOrNull() ?: 0L
                    else -> 0L
                }
                val totalMs = min * 60_000L + sec * 1_000L + ms
                results.add(LyricLine(totalMs, text))
            }
        }
        return results.sortedBy { it.timestampMs }
    }

    fun activeLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
        var active = -1
        for (i in lines.indices) {
            if (lines[i].timestampMs <= positionMs) active = i else break
        }
        return active
    }
}

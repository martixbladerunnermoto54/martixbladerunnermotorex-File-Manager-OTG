package com.example.data

data class RecentLocation(
    val label: String,
    val uriString: String,
    val isRemovableUsb: Boolean,
    val visitedAtMs: Long
)

/**
 * Pure-Kotlin bounded ring-buffer and serializer for recently visited folders.
 * Maintains exact recency order (newest first) without requiring external JSON libraries.
 */
object RecentLocationsTracker {
    const val MAX_ENTRIES = 10
    private const val FIELD_SEP = '|'
    private const val RECORD_SEP = '\n'

    fun recordVisit(
        current: List<RecentLocation>,
        label: String,
        uriString: String,
        isRemovableUsb: Boolean,
        visitedAtMs: Long
    ): List<RecentLocation> {
        val cleanUri = uriString.trim()
        if (cleanUri.isEmpty()) return current

        val cleanLabel = sanitizeLabel(label)
        val entry = RecentLocation(
            label = cleanLabel,
            uriString = cleanUri,
            isRemovableUsb = isRemovableUsb,
            visitedAtMs = visitedAtMs
        )

        return buildList(capacity = minOf(current.size + 1, MAX_ENTRIES)) {
            add(entry)
            for (item in current) {
                if (size >= MAX_ENTRIES) break
                if (item.uriString != cleanUri) {
                    add(item)
                }
            }
        }
    }

    fun serialize(locations: List<RecentLocation>): String {
        if (locations.isEmpty()) return ""
        return locations.take(MAX_ENTRIES).joinToString(RECORD_SEP.toString()) { loc ->
            val safeLabel = sanitizeLabel(loc.label)
            val safeUri = loc.uriString.replace("\n", "").replace("\r", "").trim()
            "${loc.visitedAtMs}$FIELD_SEP${loc.isRemovableUsb}$FIELD_SEP$safeLabel$FIELD_SEP$safeUri"
        }
    }

    fun deserialize(raw: String): List<RecentLocation> {
        if (raw.isBlank()) return emptyList()
        val seen = HashSet<String>()
        val result = ArrayList<RecentLocation>()
        for (line in raw.lineSequence()) {
            if (result.size >= MAX_ENTRIES) break
            if (line.isBlank()) continue
            val firstSep = line.indexOf(FIELD_SEP)
            if (firstSep <= 0) continue
            val secondSep = line.indexOf(FIELD_SEP, firstSep + 1)
            if (secondSep <= firstSep + 1) continue
            val thirdSep = line.indexOf(FIELD_SEP, secondSep + 1)
            if (thirdSep <= secondSep + 1 || thirdSep >= line.lastIndex) continue

            val timestamp = line.substring(0, firstSep).toLongOrNull() ?: continue
            val isUsb = line.substring(firstSep + 1, secondSep).toBooleanStrictOrNull() ?: false
            val label = line.substring(secondSep + 1, thirdSep).trim().ifEmpty { "Folder" }
            val uriString = line.substring(thirdSep + 1).trim()
            if (uriString.isEmpty() || !seen.add(uriString)) continue

            result.add(
                RecentLocation(
                    label = label,
                    uriString = uriString,
                    isRemovableUsb = isUsb,
                    visitedAtMs = timestamp
                )
            )
        }
        return result
    }

    private fun sanitizeLabel(raw: String): String =
        raw.replace(FIELD_SEP, ' ')
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .ifEmpty { "Folder" }
}

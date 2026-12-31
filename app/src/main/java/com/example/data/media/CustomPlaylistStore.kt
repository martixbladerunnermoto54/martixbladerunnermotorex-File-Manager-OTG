package com.example.data.media

import androidx.compose.runtime.Immutable
import com.example.data.NodeSource
import com.example.data.UnifiedNode
import java.util.UUID

@Immutable
data class CustomPlaylist(
    val id: String,
    val name: String,
    val createdAtMs: Long,
    val tracks: List<UnifiedNode>
)

/**
 * Pure-Kotlin JSON persistence codec & immutable helper for user-created Music Playlists.
 * Stored offline in DataStore Preferences (zero internet, zero org.json Android stub dependency).
 */
object CustomPlaylistStore {

    fun createPlaylist(
        existing: List<CustomPlaylist>,
        name: String,
        initialTracks: List<UnifiedNode> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): List<CustomPlaylist> {
        val cleanName = name.trim().ifEmpty { "My Playlist ${existing.size + 1}" }.take(60)
        val playlist = CustomPlaylist(
            id = UUID.randomUUID().toString(),
            name = cleanName,
            createdAtMs = nowMs,
            tracks = initialTracks.distinctBy { it.uriString }
        )
        return existing + playlist
    }

    fun renamePlaylist(existing: List<CustomPlaylist>, playlistId: String, newName: String): List<CustomPlaylist> {
        val clean = newName.trim().take(60)
        if (clean.isEmpty()) return existing
        return existing.map { pl ->
            if (pl.id == playlistId) pl.copy(name = clean) else pl
        }
    }

    fun deletePlaylist(existing: List<CustomPlaylist>, playlistId: String): List<CustomPlaylist> =
        existing.filterNot { it.id == playlistId }

    fun addTracksToPlaylist(
        existing: List<CustomPlaylist>,
        playlistId: String,
        tracksToAdd: List<UnifiedNode>
    ): List<CustomPlaylist> {
        if (tracksToAdd.isEmpty()) return existing
        return existing.map { pl ->
            if (pl.id != playlistId) {
                pl
            } else {
                val merged = LinkedHashMap<String, UnifiedNode>()
                pl.tracks.forEach { merged[it.uriString] = it }
                tracksToAdd.forEach { merged.putIfAbsent(it.uriString, it) }
                pl.copy(tracks = merged.values.toList())
            }
        }
    }

    fun removeTrackFromPlaylist(
        existing: List<CustomPlaylist>,
        playlistId: String,
        trackUriString: String
    ): List<CustomPlaylist> {
        return existing.map { pl ->
            if (pl.id != playlistId) pl
            else pl.copy(tracks = pl.tracks.filterNot { it.uriString == trackUriString })
        }
    }

    fun serialize(playlists: List<CustomPlaylist>): String {
        val sb = StringBuilder(256)
        sb.append('[')
        playlists.forEachIndexed { idx, pl ->
            if (idx > 0) sb.append(',')
            sb.append('{')
            sb.append("\"id\":"); appendJsonString(sb, pl.id)
            sb.append(",\"name\":"); appendJsonString(sb, pl.name)
            sb.append(",\"createdAtMs\":").append(pl.createdAtMs)
            sb.append(",\"tracks\":[")
            pl.tracks.forEachIndexed { tIdx, t ->
                if (tIdx > 0) sb.append(',')
                sb.append('{')
                sb.append("\"uri\":"); appendJsonString(sb, t.uriString)
                sb.append(",\"name\":"); appendJsonString(sb, t.name)
                sb.append(",\"size\":").append(t.sizeBytes)
                sb.append(",\"mod\":").append(t.lastModifiedMs)
                sb.append(",\"mime\":"); appendJsonString(sb, t.mimeType)
                sb.append(",\"src\":"); appendJsonString(sb, t.nodeSource.name)
                sb.append('}')
            }
            sb.append("]}")
        }
        sb.append(']')
        return sb.toString()
    }

    fun deserialize(raw: String): List<CustomPlaylist> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val parser = MinimalJsonReader(raw)
            val root = parser.readValue() as? List<*> ?: return emptyList()
            val list = mutableListOf<CustomPlaylist>()
            for (item in root) {
                val obj = item as? Map<*, *> ?: continue
                val id = (obj["id"] as? String)?.takeIf { it.isNotBlank() } ?: continue
                val name = (obj["name"] as? String)?.takeIf { it.isNotBlank() } ?: "Playlist"
                val createdAt = (obj["createdAtMs"] as? Number)?.toLong() ?: 0L
                val tracksRaw = obj["tracks"] as? List<*>
                val tracks = mutableListOf<UnifiedNode>()
                if (tracksRaw != null) {
                    for (tItem in tracksRaw) {
                        val tObj = tItem as? Map<*, *> ?: continue
                        val uri = (tObj["uri"] as? String)?.takeIf { it.isNotBlank() } ?: continue
                        val tName = (tObj["name"] as? String)?.takeIf { it.isNotBlank() } ?: "Track"
                        val srcName = (tObj["src"] as? String) ?: NodeSource.LOCAL.name
                        val src = NodeSource.entries.firstOrNull { it.name == srcName } ?: NodeSource.LOCAL
                        tracks.add(
                            UnifiedNode(
                                uriString = uri,
                                name = tName,
                                sizeBytes = (tObj["size"] as? Number)?.toLong() ?: 0L,
                                lastModifiedMs = (tObj["mod"] as? Number)?.toLong() ?: 0L,
                                isDirectory = false,
                                mimeType = (tObj["mime"] as? String) ?: "audio/*",
                                nodeSource = src,
                                canRead = true,
                                canWrite = false
                            )
                        )
                    }
                }
                list.add(CustomPlaylist(id = id, name = name, createdAtMs = createdAt, tracks = tracks))
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format(java.util.Locale.US, "\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    private class MinimalJsonReader(private val input: String) {
        private var pos = 0

        fun readValue(): Any? {
            skipWhitespace()
            if (pos >= input.length) return null
            return when (input[pos]) {
                '[' -> readArray()
                '{' -> readObject()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> readNumber()
            }
        }

        private fun readArray(): List<Any?> {
            pos++ // '['
            val result = mutableListOf<Any?>()
            skipWhitespace()
            if (pos < input.length && input[pos] == ']') {
                pos++
                return result
            }
            while (pos < input.length) {
                result.add(readValue())
                skipWhitespace()
                if (pos < input.length && input[pos] == ',') {
                    pos++
                } else if (pos < input.length && input[pos] == ']') {
                    pos++
                    break
                } else {
                    break
                }
            }
            return result
        }

        private fun readObject(): Map<String, Any?> {
            pos++ // '{'
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < input.length && input[pos] == '}') {
                pos++
                return result
            }
            while (pos < input.length) {
                skipWhitespace()
                if (pos >= input.length || input[pos] != '"') break
                val key = readString()
                skipWhitespace()
                if (pos < input.length && input[pos] == ':') pos++
                val value = readValue()
                result[key] = value
                skipWhitespace()
                if (pos < input.length && input[pos] == ',') {
                    pos++
                } else if (pos < input.length && input[pos] == '}') {
                    pos++
                    break
                } else {
                    break
                }
            }
            return result
        }

        private fun readString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < input.length) {
                val ch = input[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' && pos < input.length -> {
                        when (val esc = input[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> if (pos + 4 <= input.length) {
                                val hex = input.substring(pos, pos + 4)
                                pos += 4
                                hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun readNumber(): Number {
            val start = pos
            while (pos < input.length && input[pos] in "-0123456789.eE+") {
                pos++
            }
            val token = input.substring(start, pos)
            return token.toLongOrNull() ?: token.toDoubleOrNull() ?: 0L
        }

        private fun readLiteral(expected: String, value: Any?): Any? {
            if (input.startsWith(expected, pos)) {
                pos += expected.length
            }
            return value
        }

        private fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }
    }
}

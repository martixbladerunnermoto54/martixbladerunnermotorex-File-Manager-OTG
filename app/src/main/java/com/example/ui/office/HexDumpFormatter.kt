package com.example.ui.office

import java.util.Locale

object HexDumpFormatter {
    fun format(bytes: ByteArray, maxBytes: Int = 4096, bytesPerRow: Int = 16): List<String> {
        if (bytes.isEmpty()) return listOf("00000000: (empty)")
        val limit = minOf(bytes.size, maxBytes.coerceAtLeast(16))
        val rows = mutableListOf<String>()
        var offset = 0
        while (offset < limit) {
            val end = minOf(offset + bytesPerRow, limit)
            val sb = StringBuilder()
            sb.append(String.format(Locale.US, "%08X: ", offset))
            for (i in offset until offset + bytesPerRow) {
                if (i < end) {
                    sb.append(String.format(Locale.US, "%02X ", bytes[i].toInt() and 0xFF))
                } else {
                    sb.append("   ")
                }
            }
            sb.append("| ")
            for (i in offset until end) {
                val c = bytes[i].toInt() and 0xFF
                sb.append(if (c in 32..126) c.toChar() else '.')
            }
            rows.add(sb.toString())
            offset += bytesPerRow
        }
        if (bytes.size > limit) {
            rows.add("... (${bytes.size - limit} more bytes truncated)")
        }
        return rows
    }
}

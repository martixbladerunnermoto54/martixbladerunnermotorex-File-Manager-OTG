package com.example.data.productivity

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Lightweight, honest read-only Office document text/slide/table extractor.
 * Parses ZIP+XML containers directly for DOCX, XLSX, PPTX, and ODT without heavy office SDKs.
 * Never claims full Microsoft Office layout/editing fidelity.
 */
object OfficeReaderEngine {
    private const val BUF_SIZE = 16_384
    private const val MAX_ENTRIES = 500
    private const val MAX_ENTRY_BYTES = 2 * 1024 * 1024 // 2 MiB safety cap per XML entry

    private val P_TAG_REGEX = Regex("(?s)<(?:w|a|text):p[^>]*>")
    private val ROW_TAG_REGEX = Regex("(?s)<row[^>]*>")
    private val ANY_TAG_REGEX = Regex("(?s)<[^>]+>")
    private val SPACE_RUN_REGEX = Regex("[ \\t]+")
    private val BLANK_LINE_RUN_REGEX = Regex("\\n{3,}")

    fun isOfficePreviewable(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in setOf("docx", "xlsx", "pptx", "odt", "ods", "odp")
    }

    fun extractReadablePreview(file: File, maxChars: Int = 24_000): Result<String> = runCatching {
        val ext = file.extension.lowercase(Locale.US)
        val out = StringBuilder()
        out.append("[READ-ONLY PREVIEW • ").append(ext.uppercase(Locale.US)).append("]\n")
        out.append("Formatting, charts, and embedded media are omitted in lightweight offline preview.\n\n")

        ZipInputStream(BufferedInputStream(FileInputStream(file), BUF_SIZE)).use { zis ->
            var seenEntries = 0
            while (out.length < maxChars && seenEntries < MAX_ENTRIES) {
                val entry = zis.nextEntry ?: break
                seenEntries++
                if (entry.isDirectory) continue
                val name = entry.name
                val match = when (ext) {
                    "docx" -> name == "word/document.xml"
                    "pptx" -> name.startsWith("ppt/slides/slide") && name.endsWith(".xml")
                    "xlsx" -> name == "xl/sharedStrings.xml" || (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml"))
                    "odt", "ods", "odp" -> name == "content.xml"
                    else -> false
                }
                if (match) {
                    val xml = readBoundedUtf8(zis, MAX_ENTRY_BYTES)
                    val plain = xml
                        .replace(P_TAG_REGEX, "\n")
                        .replace(ROW_TAG_REGEX, "\n")
                        .replace(ANY_TAG_REGEX, " ")
                        .replace("&amp;", "&")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .replace("&quot;", "\"")
                        .replace("&apos;", "'")
                        .replace(SPACE_RUN_REGEX, " ")
                        .replace(BLANK_LINE_RUN_REGEX, "\n\n")
                        .trim()
                    if (plain.isNotEmpty()) {
                        if (ext == "pptx") out.append("\n--- ").append(name.substringAfterLast('/')).append(" ---\n")
                        out.append(plain).append('\n')
                    }
                }
            }
        }
        val result = out.toString()
        if (result.length > maxChars) result.take(maxChars) + "\n\n[Truncated for memory safety]" else result
    }

    private fun readBoundedUtf8(zis: ZipInputStream, maxBytes: Int): String {
        val baos = ByteArrayOutputStream(minOf(maxBytes, 65_536))
        val buf = ByteArray(BUF_SIZE)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buf.size, maxBytes - total)
            val n = zis.read(buf, 0, toRead)
            if (n <= 0) break
            baos.write(buf, 0, n)
            total += n
        }
        return baos.toString(Charsets.UTF_8.name())
    }
}

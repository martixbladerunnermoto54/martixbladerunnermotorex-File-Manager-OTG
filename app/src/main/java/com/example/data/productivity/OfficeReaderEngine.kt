package com.example.data.productivity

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

    fun isOfficePreviewable(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in setOf("docx", "xlsx", "pptx", "odt", "ods", "odp")
    }

    fun extractReadablePreview(file: File, maxChars: Int = 24_000): Result<String> = runCatching {
        val ext = file.extension.lowercase(Locale.US)
        val out = StringBuilder()
        out.append("[READ-ONLY PREVIEW • ").append(ext.uppercase(Locale.US)).append("]\n")
        out.append("Formatting, charts, and embedded media are omitted in lightweight offline preview.\n\n")

        ZipInputStream(FileInputStream(file)).use { zis ->
            while (out.length < maxChars) {
                val entry = zis.nextEntry ?: break
                val name = entry.name
                val match = when (ext) {
                    "docx" -> name == "word/document.xml"
                    "pptx" -> name.startsWith("ppt/slides/slide") && name.endsWith(".xml")
                    "xlsx" -> name == "xl/sharedStrings.xml" || (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml"))
                    "odt", "ods", "odp" -> name == "content.xml"
                    else -> false
                }
                if (match) {
                    val xml = zis.bufferedReader(Charsets.UTF_8).readText()
                    val plain = xml
                        .replace(Regex("(?s)<w:p[^>]*>"), "\n")
                        .replace(Regex("(?s)<a:p[^>]*>"), "\n")
                        .replace(Regex("(?s)<text:p[^>]*>"), "\n")
                        .replace(Regex("(?s)<row[^>]*>"), "\n")
                        .replace(Regex("(?s)<[^>]+>"), " ")
                        .replace("&amp;", "&")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .replace("&quot;", "\"")
                        .replace(Regex("[ \\t]+"), " ")
                        .replace(Regex("\\n{3,}"), "\n\n")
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
}

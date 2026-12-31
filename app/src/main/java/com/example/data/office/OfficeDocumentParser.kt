package com.example.data.office

import androidx.compose.runtime.Immutable
import com.example.data.CsvDelimiterMode
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

sealed interface OfficeBlock {
    @Immutable
    data class Heading(val text: String, val level: Int) : OfficeBlock

    @Immutable
    data class Paragraph(val text: String, val isBullet: Boolean = false) : OfficeBlock

    @Immutable
    data class Table(val rows: List<List<String>>) : OfficeBlock
}

@Immutable
data class SpreadsheetSheet(
    val name: String,
    val rows: List<List<String>>
)

@Immutable
data class PresentationSlide(
    val slideNumber: Int,
    val title: String,
    val bodyLines: List<String>,
    val speakerNotes: String = ""
)

sealed interface ParsedOfficeDocument {
    val fileName: String

    @Immutable
    data class WordDoc(
        override val fileName: String,
        val blocks: List<OfficeBlock>
    ) : ParsedOfficeDocument

    @Immutable
    data class SpreadsheetDoc(
        override val fileName: String,
        val sheets: List<SpreadsheetSheet>
    ) : ParsedOfficeDocument

    @Immutable
    data class PresentationDoc(
        override val fileName: String,
        val slides: List<PresentationSlide>
    ) : ParsedOfficeDocument
}

/**
 * 100% Pure-Kotlin offline OpenXML (.docx, .xlsx, .pptx), OpenDocument (.odt, .ods, .odp),
 * and RFC-4180 CSV/TSV parser. Zero native binaries, zero internet, XXE-hardened XML parsing.
 */
object OfficeDocumentParser {

    private const val MAX_ZIP_ENTRY_BYTES = 16 * 1024 * 1024 // 16 MB per XML entry guard
    private const val MAX_TOTAL_XML_BYTES = 48 * 1024 * 1024 // 48 MB total decompressed XML guard
    private const val MAX_XML_ENTRIES = 256
    private const val MAX_XLSX_ROWS = 5_000

    fun parseOfficeBytes(fileName: String, bytes: ByteArray): Result<ParsedOfficeDocument> = runCatching {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val zipEntries = readRelevantXmlEntries(bytes)
        when (ext) {
            "docx" -> parseDocx(fileName, zipEntries)
            "xlsx" -> parseXlsx(fileName, zipEntries)
            "pptx" -> parsePptx(fileName, zipEntries)
            "odt", "ods", "odp" -> parseOdf(fileName, ext, zipEntries)
            else -> throw IllegalArgumentException("Unsupported Office extension: .$ext")
        }
    }

    private fun readRelevantXmlEntries(bytes: ByteArray): Map<String, ByteArray> {
        val entries = mutableMapOf<String, ByteArray>()
        var totalAllBytes = 0
        var xmlEntryCount = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                if (!entry.isDirectory && name.endsWith(".xml", ignoreCase = true)) {
                    xmlEntryCount++
                    if (xmlEntryCount > MAX_XML_ENTRIES) {
                        throw IllegalStateException("Office archive contains too many XML parts (limit $MAX_XML_ENTRIES).")
                    }
                    val buf = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var totalEntry = 0
                    while (true) {
                        val read = zis.read(chunk)
                        if (read <= 0) break
                        totalEntry += read
                        totalAllBytes += read
                        if (totalEntry > MAX_ZIP_ENTRY_BYTES) {
                            throw IllegalStateException("XML part '$name' exceeds safe 16 MB reader limit.")
                        }
                        if (totalAllBytes > MAX_TOTAL_XML_BYTES) {
                            throw IllegalStateException("Decompressed Office XML exceeds safe 48 MB reader limit.")
                        }
                        buf.write(chunk, 0, read)
                    }
                    entries[name] = buf.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return entries
    }

    private fun parseXmlSecure(xmlBytes: ByteArray): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
            isExpandEntityReferences = false
            runCatching { isXIncludeAware = false }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes)).documentElement
    }

    private fun parseDocx(fileName: String, entries: Map<String, ByteArray>): ParsedOfficeDocument.WordDoc {
        val docXml = entries["word/document.xml"]
            ?: throw IllegalStateException("Missing word/document.xml inside DOCX archive.")
        val root = parseXmlSecure(docXml)
        val body = findFirstElementByLocalName(root, "body") ?: root
        val blocks = mutableListOf<OfficeBlock>()

        val children = body.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val elem = node as Element
            when (elem.localName) {
                "p" -> {
                    val text = extractAllText(elem, "t", "tab", "br").trim()
                    if (text.isNotEmpty()) {
                        val pStyle = findParagraphStyle(elem)
                        val isBullet = findFirstElementByLocalName(elem, "numPr") != null
                        val headingLevel = parseHeadingLevel(pStyle)
                        if (headingLevel > 0) {
                            blocks.add(OfficeBlock.Heading(text = text, level = headingLevel))
                        } else {
                            blocks.add(OfficeBlock.Paragraph(text = text, isBullet = isBullet))
                        }
                    }
                }
                "tbl" -> {
                    val rows = mutableListOf<List<String>>()
                    val rowNodes = elem.childNodes
                    for (r in 0 until rowNodes.length) {
                        val rNode = rowNodes.item(r)
                        if (rNode.nodeType == Node.ELEMENT_NODE && (rNode as Element).localName == "tr") {
                            val cells = mutableListOf<String>()
                            val cellNodes = rNode.childNodes
                            for (c in 0 until cellNodes.length) {
                                val cNode = cellNodes.item(c)
                                if (cNode.nodeType == Node.ELEMENT_NODE && (cNode as Element).localName == "tc") {
                                    cells.add(extractAllText(cNode, "t", "tab", "br").trim())
                                }
                            }
                            if (cells.isNotEmpty()) rows.add(cells)
                        }
                    }
                    if (rows.isNotEmpty()) {
                        blocks.add(OfficeBlock.Table(rows))
                    }
                }
            }
        }
        return ParsedOfficeDocument.WordDoc(fileName = fileName, blocks = blocks)
    }

    private fun parseXlsx(fileName: String, entries: Map<String, ByteArray>): ParsedOfficeDocument.SpreadsheetDoc {
        val sharedStrings = entries["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) } ?: emptyList()
        val sheetNames = entries["xl/workbook.xml"]?.let { parseWorkbookSheetNames(it) } ?: emptyList()

        val worksheetKeys = entries.keys
            .filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
            .sortedBy { extractTrailingNumber(it) }

        val sheets = worksheetKeys.mapIndexed { idx, key ->
            val xml = entries[key] ?: ByteArray(0)
            val rows = if (xml.isNotEmpty()) parseWorksheetRows(xml, sharedStrings) else emptyList()
            val sheetName = sheetNames.getOrElse(idx) { "Sheet ${idx + 1}" }
            SpreadsheetSheet(name = sheetName, rows = rows)
        }
        return ParsedOfficeDocument.SpreadsheetDoc(fileName = fileName, sheets = sheets)
    }

    private fun parseSharedStrings(xmlBytes: ByteArray): List<String> {
        val root = parseXmlSecure(xmlBytes)
        val result = mutableListOf<String>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE && (node as Element).localName == "si") {
                result.add(extractAllText(node, "t"))
            }
        }
        return result
    }

    private fun parseWorkbookSheetNames(xmlBytes: ByteArray): List<String> {
        val root = parseXmlSecure(xmlBytes)
        val names = mutableListOf<String>()
        collectElementsByLocalName(root, "sheet").forEach { elem ->
            val name = elem.getAttribute("name")
            if (name.isNotBlank()) names.add(name)
        }
        return names
    }

    private fun parseWorksheetRows(xmlBytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val root = parseXmlSecure(xmlBytes)
        val sheetData = findFirstElementByLocalName(root, "sheetData") ?: return emptyList()
        val parsedRows = mutableListOf<List<String>>()
        val rowElements = collectDirectChildrenByLocalName(sheetData, "row")
        var maxCols = 0

        val rawSparseRows = mutableListOf<Map<Int, String>>()
        for (rowElem in rowElements) {
            if (rawSparseRows.size >= MAX_XLSX_ROWS) break
            val cellMap = mutableMapOf<Int, String>()
            val cellElements = collectDirectChildrenByLocalName(rowElem, "c")
            var fallbackCol = 0
            for (cell in cellElements) {
                val ref = cell.getAttribute("r")
                val colIdx = if (ref.isNotBlank()) parseExcelColumnIndex(ref) else fallbackCol
                fallbackCol = colIdx + 1
                val cellType = cell.getAttribute("t")
                val valueText = when (cellType) {
                    "s" -> {
                        val rawIdx = findFirstElementByLocalName(cell, "v")?.textContent?.trim()?.toIntOrNull()
                        if (rawIdx != null) sharedStrings.getOrElse(rawIdx) { "" } else ""
                    }
                    "inlineStr" -> extractAllText(cell, "t")
                    "b" -> if (findFirstElementByLocalName(cell, "v")?.textContent?.trim() == "1") "TRUE" else "FALSE"
                    else -> findFirstElementByLocalName(cell, "v")?.textContent?.trim().orEmpty()
                }
                cellMap[colIdx] = valueText
                if (colIdx + 1 > maxCols) maxCols = colIdx + 1
            }
            rawSparseRows.add(cellMap)
        }

        val cappedCols = maxCols.coerceAtMost(64)
        for (sparse in rawSparseRows) {
            val row = List(cappedCols) { col -> sparse[col].orEmpty() }
            parsedRows.add(row)
        }
        return parsedRows
    }

    private fun parsePptx(fileName: String, entries: Map<String, ByteArray>): ParsedOfficeDocument.PresentationDoc {
        val slideKeys = entries.keys
            .filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
            .sortedBy { extractTrailingNumber(it) }

        val slides = slideKeys.mapIndexed { idx, key ->
            val slideNum = extractTrailingNumber(key).takeIf { it > 0 } ?: (idx + 1)
            val root = parseXmlSecure(entries[key] ?: ByteArray(0))
            val lines = mutableListOf<String>()
            collectElementsByLocalName(root, "p").forEach { pElem ->
                val text = extractAllText(pElem, "t").trim()
                if (text.isNotEmpty()) lines.add(text)
            }
            val title = lines.firstOrNull() ?: "Slide $slideNum"
            val body = if (lines.size > 1) lines.drop(1) else emptyList()
            val notesKey = "ppt/notesSlides/notesSlide$slideNum.xml"
            val notes = entries[notesKey]?.let { nBytes ->
                runCatching {
                    val nRoot = parseXmlSecure(nBytes)
                    collectElementsByLocalName(nRoot, "p")
                        .map { extractAllText(it, "t").trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString("\n")
                }.getOrDefault("")
            }.orEmpty()

            PresentationSlide(
                slideNumber = slideNum,
                title = title,
                bodyLines = body,
                speakerNotes = notes
            )
        }
        return ParsedOfficeDocument.PresentationDoc(fileName = fileName, slides = slides)
    }

    private fun parseOdf(
        fileName: String,
        ext: String,
        entries: Map<String, ByteArray>
    ): ParsedOfficeDocument {
        val contentXml = entries["content.xml"]
            ?: throw IllegalStateException("Missing content.xml inside .$ext archive.")
        val root = parseXmlSecure(contentXml)
        return when (ext) {
            "ods" -> {
                val tables = collectElementsByLocalName(root, "table")
                val sheets = tables.mapIndexed { idx, tbl ->
                    val name = tbl.getAttribute("table:name").ifBlank { "Sheet ${idx + 1}" }
                    val rows = mutableListOf<List<String>>()
                    for (row in collectDirectChildrenByLocalName(tbl, "table-row")) {
                        if (rows.size >= MAX_XLSX_ROWS) break
                        val expandedCells = mutableListOf<String>()
                        for (cell in collectDirectChildrenByLocalName(row, "table-cell")) {
                            val text = cell.textContent?.trim().orEmpty()
                            val rawColRepeat = cell.getAttribute("table:number-columns-repeated").toIntOrNull() ?: 1
                            if (text.isEmpty() && rawColRepeat > 32) {
                                // Skip huge trailing empty column runs (e.g. LibreOffice Calc 16380 blanks)
                                continue
                            }
                            val repeatCols = rawColRepeat.coerceIn(1, 32)
                            repeat(repeatCols) {
                                if (expandedCells.size < 64) {
                                    expandedCells.add(text)
                                }
                            }
                        }
                        // Trim trailing blank cells while keeping inner blank alignment intact
                        while (expandedCells.isNotEmpty() && expandedCells.last().isEmpty()) {
                            expandedCells.removeAt(expandedCells.lastIndex)
                        }
                        if (expandedCells.any { it.isNotEmpty() }) {
                            val rawRowRepeat = row.getAttribute("table:number-rows-repeated").toIntOrNull() ?: 1
                            val repeatRows = rawRowRepeat.coerceIn(1, 32)
                            repeat(repeatRows) {
                                if (rows.size < MAX_XLSX_ROWS) {
                                    rows.add(expandedCells.toList())
                                }
                            }
                        }
                    }
                    SpreadsheetSheet(name = name, rows = rows)
                }
                ParsedOfficeDocument.SpreadsheetDoc(fileName = fileName, sheets = sheets)
            }
            "odp" -> {
                val pages = collectElementsByLocalName(root, "page")
                val slides = pages.mapIndexed { idx, page ->
                    val texts = mutableListOf<String>()
                    fun walkSlide(node: Node) {
                        if (node.nodeType == Node.ELEMENT_NODE) {
                            val e = node as Element
                            if (e.localName == "h" || e.localName == "p") {
                                val t = e.textContent?.trim().orEmpty()
                                if (t.isNotEmpty()) texts.add(t)
                                return
                            }
                        }
                        val children = node.childNodes
                        for (i in 0 until children.length) walkSlide(children.item(i))
                    }
                    walkSlide(page)
                    PresentationSlide(
                        slideNumber = idx + 1,
                        title = texts.firstOrNull() ?: "Slide ${idx + 1}",
                        bodyLines = texts.drop(1)
                    )
                }
                ParsedOfficeDocument.PresentationDoc(fileName = fileName, slides = slides)
            }
            else -> {
                val blocks = mutableListOf<OfficeBlock>()
                fun walkDoc(node: Node) {
                    if (node.nodeType == Node.ELEMENT_NODE) {
                        val e = node as Element
                        when (e.localName) {
                            "h" -> {
                                val txt = e.textContent?.trim().orEmpty()
                                val level = e.getAttribute("text:outline-level").toIntOrNull()?.coerceIn(1, 4) ?: 1
                                if (txt.isNotEmpty()) blocks.add(OfficeBlock.Heading(txt, level))
                                return
                            }
                            "p" -> {
                                val txt = e.textContent?.trim().orEmpty()
                                if (txt.isNotEmpty()) blocks.add(OfficeBlock.Paragraph(txt))
                                return
                            }
                        }
                    }
                    val children = node.childNodes
                    for (i in 0 until children.length) walkDoc(children.item(i))
                }
                walkDoc(root)
                ParsedOfficeDocument.WordDoc(fileName = fileName, blocks = blocks)
            }
        }
    }

    // =========================================================================
    // CSV / TSV RFC-4180 PARSER & AUTO-DELIMITER DETECTOR
    // =========================================================================

    fun detectCsvDelimiter(rawText: String, mode: CsvDelimiterMode): Char {
        mode.delimiterChar?.let { return it }
        val sampleLines = rawText.lineSequence().filter { it.isNotBlank() }.take(5).toList()
        if (sampleLines.isEmpty()) return ','
        val candidates = listOf(',', ';', '\t')
        return candidates.maxByOrNull { delim ->
            sampleLines.sumOf { line -> line.count { it == delim } }
        } ?: ','
    }

    fun parseCsv(rawText: String, mode: CsvDelimiterMode = CsvDelimiterMode.AUTO): List<List<String>> {
        if (rawText.isEmpty()) return emptyList()
        val delimiter = detectCsvDelimiter(rawText, mode)
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        val len = rawText.length
        while (i < len) {
            val ch = rawText[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < len && rawText[i + 1] == '"') {
                        cell.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    cell.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    delimiter -> {
                        currentRow.add(cell.toString())
                        cell.clear()
                    }
                    '\r' -> {
                        if (i + 1 < len && rawText[i + 1] == '\n') i++
                        currentRow.add(cell.toString())
                        cell.clear()
                        rows.add(currentRow.toList())
                        currentRow.clear()
                    }
                    '\n' -> {
                        currentRow.add(cell.toString())
                        cell.clear()
                        rows.add(currentRow.toList())
                        currentRow.clear()
                    }
                    else -> cell.append(ch)
                }
            }
            i++
        }
        if (cell.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(cell.toString())
            rows.add(currentRow.toList())
        }
        return rows
    }

    fun parseExcelColumnIndex(cellRef: String): Int {
        var col = 0
        for (ch in cellRef) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return (col - 1).coerceAtLeast(0)
    }

    private fun extractTrailingNumber(path: String): Int {
        val base = path.substringAfterLast('/').substringBeforeLast('.')
        val digits = base.takeLastWhile { it.isDigit() }
        return digits.toIntOrNull() ?: 0
    }

    private fun findParagraphStyle(pElem: Element): String {
        val pStyle = findFirstElementByLocalName(pElem, "pStyle") ?: return ""
        val attrs = pStyle.attributes
        for (i in 0 until attrs.length) {
            val attr = attrs.item(i)
            if (attr.localName == "val" || attr.nodeName.endsWith(":val") || attr.nodeName == "val") {
                return attr.nodeValue.orEmpty()
            }
        }
        return ""
    }

    private fun parseHeadingLevel(style: String): Int {
        val lower = style.lowercase(Locale.ROOT)
        if (lower == "title") return 1
        if (lower.startsWith("heading")) {
            val num = lower.removePrefix("heading").trim().toIntOrNull()
            return (num ?: 1).coerceIn(1, 4)
        }
        return 0
    }

    private fun findFirstElementByLocalName(root: Element, localName: String): Element? {
        val list = root.getElementsByTagNameNS("*", localName)
        if (list.length > 0) return list.item(0) as? Element
        val fallback = root.getElementsByTagName(localName)
        return if (fallback.length > 0) fallback.item(0) as? Element else null
    }

    private fun collectElementsByLocalName(root: Element, localName: String): List<Element> {
        val result = mutableListOf<Element>()
        val list = root.getElementsByTagNameNS("*", localName)
        for (i in 0 until list.length) {
            val item = list.item(i)
            if (item is Element) result.add(item)
        }
        return result
    }

    private fun collectDirectChildrenByLocalName(parent: Element, localName: String): List<Element> {
        val result = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child is Element && child.localName == localName) {
                result.add(child)
            }
        }
        return result
    }

    private fun extractAllText(elem: Element, vararg textTags: String): String {
        val sb = StringBuilder()
        fun walk(node: Node) {
            if (node.nodeType == Node.ELEMENT_NODE) {
                val e = node as Element
                when (e.localName) {
                    "br" -> sb.append('\n')
                    "tab" -> sb.append('\t')
                    else -> {
                        if (e.localName in textTags) {
                            sb.append(e.textContent.orEmpty())
                            return
                        }
                    }
                }
            }
            val children = node.childNodes
            for (i in 0 until children.length) {
                walk(children.item(i))
            }
        }
        walk(elem)
        return sb.toString()
    }
}

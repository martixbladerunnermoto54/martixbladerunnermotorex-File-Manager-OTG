package com.example.ui.office

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.CsvDelimiterMode
import com.example.data.TextEncoding
import com.example.data.office.OfficeDocumentParser
import com.example.ui.TextViewerState
import com.example.ui.components.tvFocusOutline
import androidx.compose.foundation.shape.RoundedCornerShape
import com.example.ui.theme.TelemetryMonoSmall

/**
 * Pure-Kotlin classic Hex + ASCII dump formatter (100% JVM unit-testable).
 */
object HexDumpFormatter {
    fun format(
        bytes: ByteArray,
        maxBytes: Int = 64 * 1024,
        bytesPerRow: Int = 16
    ): List<String> {
        if (bytes.isEmpty()) return listOf("00000000: (empty)")
        val rowLen = bytesPerRow.coerceIn(8, 32)
        val limit = bytes.size.coerceAtMost(maxBytes.coerceAtLeast(rowLen))
        val rows = ArrayList<String>((limit / rowLen) + 2)
        val hexPart = StringBuilder(rowLen * 3)
        val asciiPart = StringBuilder(rowLen)
        var offset = 0
        while (offset < limit) {
            hexPart.setLength(0)
            asciiPart.setLength(0)
            val end = (offset + rowLen).coerceAtMost(limit)
            for (i in offset until offset + rowLen) {
                if (i < end) {
                    val b = bytes[i].toInt() and 0xFF
                    hexPart.append(String.format(java.util.Locale.US, "%02X ", b))
                    asciiPart.append(if (b in 32..126) b.toChar() else '.')
                } else {
                    hexPart.append("   ")
                    asciiPart.append(' ')
                }
            }
            rows.add(String.format(java.util.Locale.US, "%08X: %s| %s", offset, hexPart.toString(), asciiPart.toString()))
            offset += rowLen
        }
        if (bytes.size > limit) {
            rows.add("... truncated (showing $limit of ${bytes.size} bytes)")
        }
        return rows
    }
}

private enum class TextEditorViewMode {
    RAW,
    CSV_TABLE,
    MARKDOWN_PREVIEW,
    HEX_DUMP
}

/**
 * Upgraded Pro Text, Code, Markdown, Hex & CSV Viewer/Editor:
 * - Raw Text <-> Structured CSV Table <-> Markdown Preview <-> Hex Dump Inspector
 * - Undo / Redo history stack
 * - Line count, word wrap toggle, encoding selector (UTF-8 / ISO-8859-1 / UTF-16)
 * - In-file search with match count
 * - Save & Save-As support
 */
@Composable
fun ProTextAndCsvEditorOverlay(
    state: TextViewerState,
    defaultWordWrap: Boolean,
    defaultFontSizeSp: Int,
    csvDelimiterMode: CsvDelimiterMode,
    onSaveContent: (String, TextEncoding) -> Unit,
    onSaveAsCopy: (String, String, TextEncoding) -> Unit,
    onReloadWithEncoding: (TextEncoding) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = state.item.extension.lowercase(java.util.Locale.US)
    val isCsvLike = ext == "csv" || ext == "tsv"
    val isMarkdownLike = ext == "md" || ext == "markdown"

    var editedText by remember(state.item.uriString, state.content) { mutableStateOf(state.content) }
    val hasUnsavedChanges = state.item.canWrite && !state.isLoading && editedText != state.content
    var showDiscardDialog by remember { mutableStateOf(false) }
    val requestClose: () -> Unit = {
        if (hasUnsavedChanges) showDiscardDialog = true else onDismiss()
    }
    BackHandler(onBack = requestClose)

    var viewMode by remember(state.item.uriString) {
        mutableStateOf(
            when {
                isCsvLike -> TextEditorViewMode.CSV_TABLE
                else -> TextEditorViewMode.RAW
            }
        )
    }
    var wordWrap by remember(defaultWordWrap) { mutableStateOf(defaultWordWrap) }
    var fontSizeSp by remember(defaultFontSizeSp) { mutableIntStateOf(defaultFontSizeSp.coerceIn(11, 22)) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showSaveAsDialog by remember { mutableStateOf(false) }
    var saveAsFileName by remember(state.item.name) { mutableStateOf("copy_${state.item.name}") }

    val undoStack = remember(state.item.uriString) { mutableStateListOf<String>() }
    val redoStack = remember(state.item.uriString) { mutableStateListOf<String>() }

    val lineCount = remember(editedText) { if (editedText.isEmpty()) 0 else editedText.count { it == '\n' } + 1 }
    val searchMatchCount = remember(editedText, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            0
        } else {
            var count = 0
            var fromIdx = 0
            while (fromIdx <= editedText.length - q.length) {
                val found = editedText.indexOf(q, startIndex = fromIdx, ignoreCase = true)
                if (found < 0) break
                count++
                fromIdx = found + q.length
            }
            count
        }
    }
    val csvRows = remember(editedText, viewMode, csvDelimiterMode) {
        if (viewMode == TextEditorViewMode.CSV_TABLE) OfficeDocumentParser.parseCsv(editedText, csvDelimiterMode) else emptyList()
    }
    val hexRows = remember(editedText, viewMode, state.encoding) {
        if (viewMode == TextEditorViewMode.HEX_DUMP) {
            HexDumpFormatter.format(editedText.toByteArray(state.encoding.charset))
        } else {
            emptyList()
        }
    }

    fun applyTextEdit(newText: String) {
        if (newText == editedText) return
        if (undoStack.size >= 40) undoStack.removeAt(0)
        undoStack.add(editedText)
        redoStack.clear()
        editedText = newText
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Discard unsaved changes?") },
            text = { Text("You have unsaved edits in ${state.item.name}. Save them before closing or discard your changes.") },
            confirmButton = {
                Button(
                    onClick = {
                        showDiscardDialog = false
                        onSaveContent(editedText, state.encoding)
                        onDismiss()
                    }
                ) {
                    Text("Save & Close")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { showDiscardDialog = false }) {
                        Text("Keep Editing")
                    }
                    TextButton(
                        onClick = {
                            showDiscardDialog = false
                            onDismiss()
                        }
                    ) {
                        Text("Discard")
                    }
                }
            }
        )
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .testTag("pro_text_csv_editor_overlay")
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = requestClose, modifier = Modifier.tvFocusOutline().testTag("editor_close_btn")) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close editor")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.item.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$lineCount lines • ${editedText.length} chars • ${state.encoding.label}",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { showSearch = !showSearch }, modifier = Modifier.tvFocusOutline()) {
                    Icon(
                        if (showSearch) Icons.Rounded.Close else Icons.Rounded.Search,
                        contentDescription = "Search text"
                    )
                }
                if (state.item.canWrite) {
                    Button(
                        onClick = { onSaveContent(editedText, state.encoding) },
                        enabled = !state.isSaving && !state.isLoading,
                        modifier = Modifier.tvFocusOutline().testTag("editor_save_btn")
                    ) {
                        Text(if (state.isSaving) "Saving…" else "Save")
                    }
                }
            }

            // Secondary Toolbar (CSV Table / Undo / Redo / Wrap / Encoding / Save As)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isCsvLike || editedText.contains(',')) {
                    FilterChip(
                        selected = viewMode == TextEditorViewMode.CSV_TABLE,
                        onClick = {
                            viewMode = if (viewMode == TextEditorViewMode.CSV_TABLE) TextEditorViewMode.RAW else TextEditorViewMode.CSV_TABLE
                        },
                        label = { Text("CSV Table") },
                        modifier = Modifier.tvFocusOutline().testTag("editor_csv_toggle_chip")
                    )
                }
                if (isMarkdownLike) {
                    FilterChip(
                        selected = viewMode == TextEditorViewMode.MARKDOWN_PREVIEW,
                        onClick = {
                            viewMode = if (viewMode == TextEditorViewMode.MARKDOWN_PREVIEW) TextEditorViewMode.RAW else TextEditorViewMode.MARKDOWN_PREVIEW
                        },
                        label = { Text("Markdown") },
                        modifier = Modifier.tvFocusOutline().testTag("editor_markdown_toggle_chip")
                    )
                }
                FilterChip(
                    selected = viewMode == TextEditorViewMode.HEX_DUMP,
                    onClick = {
                        viewMode = if (viewMode == TextEditorViewMode.HEX_DUMP) TextEditorViewMode.RAW else TextEditorViewMode.HEX_DUMP
                    },
                    label = { Text("Hex View") },
                    modifier = Modifier.tvFocusOutline().testTag("editor_hex_toggle_chip")
                )
                OutlinedButton(
                    onClick = {
                        if (undoStack.isNotEmpty()) {
                            redoStack.add(editedText)
                            editedText = undoStack.removeAt(undoStack.lastIndex)
                        }
                    },
                    enabled = undoStack.isNotEmpty()
                ) {
                    Text("Undo")
                }
                OutlinedButton(
                    onClick = {
                        if (redoStack.isNotEmpty()) {
                            undoStack.add(editedText)
                            editedText = redoStack.removeAt(redoStack.lastIndex)
                        }
                    },
                    enabled = redoStack.isNotEmpty()
                ) {
                    Text("Redo")
                }
                FilterChip(
                    selected = wordWrap,
                    onClick = { wordWrap = !wordWrap },
                    label = { Text("Wrap") }
                )
                OutlinedButton(onClick = { fontSizeSp = if (fontSizeSp >= 20) 12 else fontSizeSp + 2 }) {
                    Text("${fontSizeSp}sp")
                }
                TextEncoding.entries.forEach { enc ->
                    FilterChip(
                        selected = state.encoding == enc,
                        onClick = { onReloadWithEncoding(enc) },
                        label = { Text(enc.label) }
                    )
                }
                if (state.item.canWrite) {
                    OutlinedButton(onClick = { showSaveAsDialog = true }) {
                        Text("Save As…")
                    }
                }
            }

            if (showSearch) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Find text…") },
                    trailingIcon = {
                        if (searchQuery.isNotBlank()) {
                            Text(
                                text = "$searchMatchCount hits",
                                style = TelemetryMonoSmall,
                                modifier = Modifier.padding(end = 10.dp)
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }

            HorizontalDivider()

            when {
                state.isLoading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }

                state.error != null -> {
                    Box(modifier = Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                        Text(state.error, color = MaterialTheme.colorScheme.error)
                    }
                }

                viewMode == TextEditorViewMode.CSV_TABLE -> {
                    val q = searchQuery.trim()
                    val filteredRows = remember(csvRows, q) {
                        if (q.isEmpty()) csvRows
                        else csvRows.filter { row -> row.any { it.contains(q, ignoreCase = true) } }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .horizontalScroll(rememberScrollState()),
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        itemsIndexed(filteredRows, key = { idx, _ -> "csv_r_$idx" }) { rIdx, row ->
                            Row(
                                modifier = Modifier.background(
                                    if (rIdx == 0) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                    else if (rIdx % 2 == 1) MaterialTheme.colorScheme.surfaceContainerLowest
                                    else MaterialTheme.colorScheme.surfaceContainerLow
                                )
                            ) {
                                Text(
                                    text = "${rIdx + 1}",
                                    style = TelemetryMonoSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .width(42.dp)
                                        .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                        .padding(8.dp)
                                )
                                row.forEach { cell ->
                                    Text(
                                        text = cell,
                                        fontSize = fontSizeSp.sp,
                                        fontWeight = if (rIdx == 0) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier
                                            .width(136.dp)
                                            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                            .padding(8.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                viewMode == TextEditorViewMode.HEX_DUMP -> {
                    val q = searchQuery.trim()
                    val visibleHex = remember(hexRows, q) {
                        if (q.isEmpty()) hexRows else hexRows.filter { it.contains(q, ignoreCase = true) }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .horizontalScroll(rememberScrollState())
                            .testTag("pro_editor_hex_list"),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        itemsIndexed(visibleHex, key = { idx, _ -> "hex_$idx" }) { _, row ->
                            Text(
                                text = row,
                                fontFamily = FontFamily.Monospace,
                                fontSize = (fontSizeSp - 2).coerceAtLeast(10).sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                viewMode == TextEditorViewMode.MARKDOWN_PREVIEW -> {
                    val blocks = remember(editedText) {
                        var inCodeBlock = false
                        val parsed = mutableListOf<Pair<String, String>>()
                        val codeAcc = StringBuilder()
                        editedText.lines().forEach { line ->
                            val trimmed = line.trim()
                            if (trimmed.startsWith("```")) {
                                if (inCodeBlock) {
                                    parsed.add("code" to codeAcc.toString().trimEnd())
                                    codeAcc.setLength(0)
                                    inCodeBlock = false
                                } else {
                                    inCodeBlock = true
                                }
                            } else if (inCodeBlock) {
                                codeAcc.appendLine(line)
                            } else if (trimmed.isNotEmpty()) {
                                parsed.add("line" to line)
                            }
                        }
                        if (codeAcc.isNotEmpty()) {
                            parsed.add("code" to codeAcc.toString().trimEnd())
                        }
                        parsed
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("pro_editor_markdown_list"),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(blocks, key = { idx, _ -> "md_$idx" }) { _, (kind, content) ->
                            if (kind == "code") {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = content,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = (fontSizeSp - 1).coerceAtLeast(11).sp,
                                        modifier = Modifier
                                            .horizontalScroll(rememberScrollState())
                                            .padding(12.dp)
                                    )
                                }
                            } else {
                                val trimmed = content.trimStart()
                                when {
                                    trimmed.startsWith("### ") -> Text(
                                        text = trimmed.removePrefix("### "),
                                        fontSize = (fontSizeSp + 3).sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    trimmed.startsWith("## ") -> Text(
                                        text = trimmed.removePrefix("## "),
                                        fontSize = (fontSizeSp + 5).sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    trimmed.startsWith("# ") -> {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                text = trimmed.removePrefix("# "),
                                                fontSize = (fontSizeSp + 8).sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            HorizontalDivider()
                                        }
                                    }
                                    trimmed.startsWith("- ") || trimmed.startsWith("* ") -> Text(
                                        text = "• ${trimmed.drop(2)}",
                                        fontSize = fontSizeSp.sp,
                                        lineHeight = (fontSizeSp + 6).sp,
                                        modifier = Modifier.padding(start = 8.dp)
                                    )
                                    trimmed.startsWith("> ") -> Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = trimmed.removePrefix("> "),
                                            fontSize = fontSizeSp.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(10.dp)
                                        )
                                    }
                                    else -> Text(
                                        text = content,
                                        fontSize = fontSizeSp.sp,
                                        lineHeight = (fontSizeSp + 6).sp
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    val editorModifier = if (wordWrap) {
                        Modifier.fillMaxSize().padding(10.dp)
                    } else {
                        Modifier.fillMaxSize().horizontalScroll(rememberScrollState()).padding(10.dp)
                    }
                    OutlinedTextField(
                        value = editedText,
                        onValueChange = { if (state.item.canWrite) applyTextEdit(it) },
                        readOnly = !state.item.canWrite,
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = fontSizeSp.sp,
                            lineHeight = (fontSizeSp + 6).sp
                        ),
                        modifier = editorModifier.testTag("pro_editor_text_field")
                    )
                }
            }
        }
    }

    if (showSaveAsDialog) {
        AlertDialog(
            onDismissRequest = { showSaveAsDialog = false },
            title = { Text("Save As Copy") },
            text = {
                OutlinedTextField(
                    value = saveAsFileName,
                    onValueChange = { saveAsFileName = it },
                    label = { Text("New file name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = saveAsFileName.trim()
                        if (trimmed.isNotEmpty()) {
                            onSaveAsCopy(trimmed, editedText, state.encoding)
                            showSaveAsDialog = false
                        }
                    }
                ) {
                    Text("Save Copy")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveAsDialog = false }) { Text("Cancel") }
            }
        )
    }
}

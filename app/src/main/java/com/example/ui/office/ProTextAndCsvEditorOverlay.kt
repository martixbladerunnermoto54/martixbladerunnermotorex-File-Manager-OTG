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
import com.example.ui.theme.TelemetryMonoSmall

/**
 * Upgraded Pro Text, Code & CSV Viewer/Editor:
 * - Raw Text <-> Structured CSV Table View toggle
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
    BackHandler(onBack = onDismiss)

    val ext = state.item.extension.lowercase()
    val isCsvLike = ext == "csv" || ext == "tsv"

    var editedText by remember(state.item.uriString, state.content) { mutableStateOf(state.content) }
    var isCsvTableMode by remember(state.item.uriString) { mutableStateOf(isCsvLike) }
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
        if (q.isEmpty()) 0 else Regex.escape(q).toRegex(RegexOption.IGNORE_CASE).findAll(editedText).count()
    }
    val csvRows = remember(editedText, isCsvTableMode, csvDelimiterMode) {
        if (isCsvTableMode) OfficeDocumentParser.parseCsv(editedText, csvDelimiterMode) else emptyList()
    }

    fun applyTextEdit(newText: String) {
        if (newText == editedText) return
        if (undoStack.size >= 40) undoStack.removeAt(0)
        undoStack.add(editedText)
        redoStack.clear()
        editedText = newText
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
                IconButton(onClick = onDismiss, modifier = Modifier.tvFocusOutline().testTag("editor_close_btn")) {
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
                        selected = isCsvTableMode,
                        onClick = { isCsvTableMode = !isCsvTableMode },
                        label = { Text(if (isCsvTableMode) "CSV Table" else "Raw Text") },
                        modifier = Modifier.tvFocusOutline().testTag("editor_csv_toggle_chip")
                    )
                }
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

                isCsvTableMode -> {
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

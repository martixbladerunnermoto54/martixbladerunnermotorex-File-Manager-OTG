package com.example.ui.office

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.widget.Toast
import java.util.Locale
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.UnifiedNode
import com.example.data.office.OfficeBlock
import com.example.data.office.ParsedOfficeDocument
import com.example.ui.components.tvFocusOutline
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall

data class OfficeReaderUiState(
    val isOpen: Boolean = false,
    val node: UnifiedNode? = null,
    val isLoading: Boolean = false,
    val parsedDocument: ParsedOfficeDocument? = null,
    val isPdfMode: Boolean = false,
    val pdfPageCount: Int = 0,
    val pdfCurrentPage: Int = 0,
    val pdfPageBitmap: Bitmap? = null,
    val errorMessage: String? = null
)

/**
 * Unified Offline Office & PDF Reader:
 * - DOCX / ODT: Headings, paragraphs, bullets, tables + search & font scaling
 * - XLSX / ODS: Sheet selector tabs + scrollable row/column grid + cell search
 * - PPTX / ODP: Slide-by-slide viewer + speaker notes toggle + slide navigation
 * - PDF: Paged PdfRenderer viewer with zoom, page jumper, and night-invert reading mode
 */
@Composable
fun OfflineOfficeReaderOverlay(
    state: OfficeReaderUiState,
    defaultFontSizeSp: Int,
    nightInvertEnabled: Boolean,
    onToggleNightInvert: (Boolean) -> Unit,
    onSelectPdfPage: (Int) -> Unit,
    onOpenExternalFallback: () -> Unit,
    onClose: () -> Unit
) {
    if (!state.isOpen) return
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    var searchQuery by remember(state.node?.uriString) { mutableStateOf("") }
    var showSearchBar by remember(state.node?.uriString) { mutableStateOf(false) }
    var fontSizeSp by remember(defaultFontSizeSp) { mutableIntStateOf(defaultFontSizeSp.coerceIn(12, 22)) }
    var pdfZoom by remember(state.node?.uriString) { mutableFloatStateOf(1.0f) }
    var isReadingAloud by remember(state.node?.uriString) { mutableStateOf(false) }
    var ttsEngine by remember { mutableStateOf<TextToSpeech?>(null) }

    LaunchedEffect(state.node?.uriString) {
        runCatching { ttsEngine?.stop() }
        isReadingAloud = false
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                ttsEngine?.stop()
                ttsEngine?.shutdown()
            }
            ttsEngine = null
        }
    }

    fun speakTextOffline(rawText: String) {
        val cleaned = rawText.trim()
        if (cleaned.isEmpty()) {
            Toast.makeText(context, "No readable text found", Toast.LENGTH_SHORT).show()
            return
        }
        val chunks = cleaned.chunked(3200).take(12)
        val existing = ttsEngine
        if (existing != null) {
            runCatching {
                existing.stop()
                chunks.forEachIndexed { idx, part ->
                    val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                    existing.speak(part, mode, null, "office_tts_$idx")
                }
                isReadingAloud = true
            }
            return
        }
        val mainHandler = Handler(Looper.getMainLooper())
        var created: TextToSpeech? = null
        created = TextToSpeech(context.applicationContext) { status ->
            mainHandler.post {
                if (ttsEngine !== created) return@post
                if (status == TextToSpeech.SUCCESS) {
                    runCatching {
                        created?.language = Locale.getDefault()
                        chunks.forEachIndexed { idx, part ->
                            val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                            created?.speak(part, mode, null, "office_tts_$idx")
                        }
                        isReadingAloud = true
                    }
                } else {
                    isReadingAloud = false
                    Toast.makeText(context, "Offline speech engine unavailable on this device", Toast.LENGTH_SHORT).show()
                }
            }
        }
        ttsEngine = created
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .testTag("offline_office_reader_overlay")
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Toolbar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.tvFocusOutline().testTag("office_reader_close_btn")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close document reader")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.node?.name ?: "Document Reader",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${state.node?.extension?.uppercase(Locale.US) ?: "DOC"} • 100% Offline Reader",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!state.isPdfMode) {
                    IconButton(
                        onClick = { showSearchBar = !showSearchBar },
                        modifier = Modifier.tvFocusOutline()
                    ) {
                        Icon(
                            if (showSearchBar) Icons.Rounded.Close else Icons.Rounded.Search,
                            contentDescription = "Search inside document"
                        )
                    }
                    if (state.parsedDocument != null) {
                        FilterChip(
                            selected = isReadingAloud,
                            onClick = {
                                if (isReadingAloud) {
                                    runCatching { ttsEngine?.stop() }
                                    isReadingAloud = false
                                } else {
                                    speakTextOffline(extractPlainTextFromOfficeDoc(state.parsedDocument))
                                }
                            },
                            label = { Text(if (isReadingAloud) "Stop" else "Read") },
                            modifier = Modifier.tvFocusOutline().testTag("office_read_aloud_btn")
                        )
                        OutlinedButton(
                            onClick = {
                                val fullText = extractPlainTextFromOfficeDoc(state.parsedDocument)
                                val truncated = fullText.length > 200_000
                                val safeText = if (truncated) fullText.take(200_000) else fullText
                                val copied = runCatching {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText(state.node?.name ?: "Document", safeText))
                                    true
                                }.getOrDefault(false)
                                val msg = when {
                                    !copied -> "Document text is too large for clipboard"
                                    truncated -> "Copied first 200,000 characters"
                                    else -> "Copied document text"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.testTag("office_copy_text_btn")
                        ) {
                            Text("Copy")
                        }
                    }
                    OutlinedButton(onClick = { fontSizeSp = if (fontSizeSp >= 20) 13 else fontSizeSp + 2 }) {
                        Text("${fontSizeSp}sp")
                    }
                } else {
                    FilterChip(
                        selected = nightInvertEnabled,
                        onClick = { onToggleNightInvert(!nightInvertEnabled) },
                        label = { Text("Night") }
                    )
                }
            }

            if (showSearchBar && !state.isPdfMode) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search inside document…") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .testTag("office_reader_search_input")
                )
            }

            HorizontalDivider()

            when {
                state.isLoading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator()
                            Text("Parsing document offline…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }

                state.errorMessage != null -> {
                    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text("Could Not Render Document", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(state.errorMessage, style = MaterialTheme.typography.bodySmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(onClick = onOpenExternalFallback, modifier = Modifier.weight(1f)) {
                                        Text("Open External")
                                    }
                                    OutlinedButton(onClick = onClose, modifier = Modifier.weight(1f)) {
                                        Text("Close")
                                    }
                                }
                            }
                        }
                    }
                }

                state.isPdfMode -> {
                    PdfPagedViewerContent(
                        pageCount = state.pdfPageCount,
                        currentPage = state.pdfCurrentPage,
                        pageBitmap = state.pdfPageBitmap,
                        zoom = pdfZoom,
                        nightInvert = nightInvertEnabled,
                        onChangeZoom = { pdfZoom = it },
                        onSelectPage = onSelectPdfPage
                    )
                }

                state.parsedDocument is ParsedOfficeDocument.WordDoc -> {
                    WordDocViewerContent(
                        doc = state.parsedDocument,
                        fontSizeSp = fontSizeSp,
                        searchQuery = searchQuery
                    )
                }

                state.parsedDocument is ParsedOfficeDocument.SpreadsheetDoc -> {
                    SpreadsheetViewerContent(
                        doc = state.parsedDocument,
                        fontSizeSp = fontSizeSp,
                        searchQuery = searchQuery
                    )
                }

                state.parsedDocument is ParsedOfficeDocument.PresentationDoc -> {
                    PresentationViewerContent(
                        doc = state.parsedDocument,
                        fontSizeSp = fontSizeSp,
                        searchQuery = searchQuery
                    )
                }
            }
        }
    }
}

@Composable
private fun WordDocViewerContent(
    doc: ParsedOfficeDocument.WordDoc,
    fontSizeSp: Int,
    searchQuery: String
) {
    val q = searchQuery.trim()
    val filteredBlocks = remember(doc, q) {
        if (q.isEmpty()) doc.blocks
        else doc.blocks.filter { block ->
            when (block) {
                is OfficeBlock.Heading -> block.text.contains(q, ignoreCase = true)
                is OfficeBlock.Paragraph -> block.text.contains(q, ignoreCase = true)
                is OfficeBlock.Table -> block.rows.any { r -> r.any { it.contains(q, ignoreCase = true) } }
            }
        }
    }

    if (filteredBlocks.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                text = if (q.isEmpty()) "This document contains no extractable text blocks." else "No paragraphs matched \"$q\".",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        itemsIndexed(filteredBlocks, key = { idx, _ -> "word_$idx" }) { _, block ->
            when (block) {
                is OfficeBlock.Heading -> {
                    val size = (fontSizeSp + (6 - block.level).coerceAtLeast(2)).sp
                    Text(
                        text = block.text,
                        fontSize = size,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                is OfficeBlock.Paragraph -> {
                    Text(
                        text = if (block.isBullet) "• ${block.text}" else block.text,
                        fontSize = fontSizeSp.sp,
                        lineHeight = (fontSizeSp + 7).sp
                    )
                }
                is OfficeBlock.Table -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                    ) {
                        block.rows.forEachIndexed { rIdx, row ->
                            Row(
                                modifier = Modifier.background(
                                    if (rIdx == 0) MaterialTheme.colorScheme.surfaceContainerHigh
                                    else MaterialTheme.colorScheme.surface
                                )
                            ) {
                                row.forEach { cell ->
                                    Text(
                                        text = cell,
                                        fontSize = (fontSizeSp - 1).coerceAtLeast(11).sp,
                                        fontWeight = if (rIdx == 0) FontWeight.SemiBold else FontWeight.Normal,
                                        modifier = Modifier
                                            .width(140.dp)
                                            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                            .padding(8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpreadsheetViewerContent(
    doc: ParsedOfficeDocument.SpreadsheetDoc,
    fontSizeSp: Int,
    searchQuery: String
) {
    if (doc.sheets.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No worksheets found in this spreadsheet.")
        }
        return
    }
    var selectedSheetIdx by remember(doc.fileName) { mutableIntStateOf(0) }
    val activeSheet = doc.sheets[selectedSheetIdx.coerceIn(0, doc.sheets.lastIndex)]
    val q = searchQuery.trim()
    val visibleRows = remember(activeSheet, q) {
        if (q.isEmpty()) activeSheet.rows
        else activeSheet.rows.filter { row -> row.any { it.contains(q, ignoreCase = true) } }
    }
    val horizontalScroll = rememberScrollState()

    Column(modifier = Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(doc.sheets) { idx, sheet ->
                FilterChip(
                    selected = idx == selectedSheetIdx,
                    onClick = { selectedSheetIdx = idx },
                    label = { Text("${sheet.name} (${sheet.rows.size})") },
                    modifier = Modifier.tvFocusOutline()
                )
            }
        }
        HorizontalDivider()
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .horizontalScroll(horizontalScroll),
            contentPadding = PaddingValues(12.dp)
        ) {
            itemsIndexed(visibleRows, key = { idx, _ -> "sheet_${selectedSheetIdx}_r$idx" }) { rIdx, row ->
                Row(
                    modifier = Modifier.background(
                        if (rIdx == 0) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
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
                            fontWeight = if (rIdx == 0) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .width(132.dp)
                                .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                .padding(8.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PresentationViewerContent(
    doc: ParsedOfficeDocument.PresentationDoc,
    fontSizeSp: Int,
    searchQuery: String
) {
    if (doc.slides.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No slides found in this presentation.")
        }
        return
    }
    var slideIndex by remember(doc.fileName) { mutableIntStateOf(0) }
    var showNotes by remember(doc.fileName) { mutableStateOf(true) }
    var isPresenterMode by remember(doc.fileName) { mutableStateOf(false) }
    var showSlideGrid by remember(doc.fileName) { mutableStateOf(false) }
    val q = searchQuery.trim()
    val filteredSlides = remember(doc, q) {
        if (q.isEmpty()) doc.slides
        else doc.slides.filter { s ->
            s.title.contains(q, ignoreCase = true) ||
                s.bodyLines.any { it.contains(q, ignoreCase = true) } ||
                s.speakerNotes.contains(q, ignoreCase = true)
        }
    }
    if (filteredSlides.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No slides matched \"$q\".")
        }
        return
    }
    val safeIdx = slideIndex.coerceIn(0, filteredSlides.lastIndex)
    val slide = filteredSlides[safeIdx]

    if (isPresenterMode) {
        BackHandler { isPresenterMode = false }
        var dragAccum by remember(safeIdx) { mutableFloatStateOf(0f) }
        Surface(
            color = Color(0xFF0A0D12),
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(safeIdx, filteredSlides.size) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (dragAccum < -70f && safeIdx < filteredSlides.lastIndex) {
                                slideIndex = safeIdx + 1
                            } else if (dragAccum > 70f && safeIdx > 0) {
                                slideIndex = safeIdx - 1
                            }
                            dragAccum = 0f
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            dragAccum += dragAmount
                        }
                    )
                }
                .testTag("ppt_presenter_mode_stage")
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(20.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PRESENTER • SLIDE ${slide.slideNumber} / ${doc.slides.size}",
                        style = TelemetryMonoSmall,
                        color = Color(0xFF80DEEA),
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedButton(onClick = { isPresenterMode = false }) {
                        Text("Exit Present", color = Color.White)
                    }
                }

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    item(key = "present_title") {
                        Text(
                            text = slide.title,
                            fontSize = (fontSizeSp + 10).sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        HorizontalDivider(color = Color.White.copy(alpha = 0.2f), modifier = Modifier.padding(top = 10.dp))
                    }
                    items(slide.bodyLines) { line ->
                        Text(
                            text = "• $line",
                            fontSize = (fontSizeSp + 3).sp,
                            lineHeight = (fontSizeSp + 11).sp,
                            color = Color(0xFFE6EDF3)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { if (safeIdx > 0) slideIndex = safeIdx - 1 },
                        enabled = safeIdx > 0,
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Text("← Prev", color = Color.White)
                    }
                    FilledTonalButton(
                        onClick = { if (safeIdx < filteredSlides.lastIndex) slideIndex = safeIdx + 1 },
                        enabled = safeIdx < filteredSlides.lastIndex,
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Text("Next →")
                    }
                }
            }
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "SLIDE ${slide.slideNumber} OF ${doc.slides.size}",
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = showSlideGrid,
                    onClick = { showSlideGrid = !showSlideGrid },
                    label = { Text("Slides") }
                )
                FilledTonalButton(
                    onClick = { isPresenterMode = true },
                    modifier = Modifier.testTag("ppt_start_presenter_btn")
                ) {
                    Text("Present")
                }
            }
        }

        if (showSlideGrid) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                itemsIndexed(filteredSlides) { idx, item ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (idx == safeIdx) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .width(132.dp)
                            .clickable {
                                slideIndex = idx
                                showSlideGrid = false
                            }
                            .padding(2.dp)
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Slide ${item.slideNumber}", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                            Text(item.title, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        GlassCard(
            modifier = Modifier.fillMaxWidth().weight(1f),
            shape = RoundedCornerShape(18.dp),
            elevated = true
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "slide_title") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = slide.title,
                            fontSize = (fontSizeSp + 6).sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        if (slide.speakerNotes.isNotBlank()) {
                            FilterChip(
                                selected = showNotes,
                                onClick = { showNotes = !showNotes },
                                label = { Text("Notes") }
                            )
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
                }
                items(slide.bodyLines) { line ->
                    Text(
                        text = "• $line",
                        fontSize = fontSizeSp.sp,
                        lineHeight = (fontSizeSp + 7).sp
                    )
                }
                if (showNotes && slide.speakerNotes.isNotBlank()) {
                    item(key = "speaker_notes") {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("SPEAKER NOTES", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                                Text(slide.speakerNotes, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = { if (safeIdx > 0) slideIndex = safeIdx - 1 },
                enabled = safeIdx > 0,
                modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline()
            ) {
                Text("Previous Slide")
            }
            FilledTonalButton(
                onClick = { if (safeIdx < filteredSlides.lastIndex) slideIndex = safeIdx + 1 },
                enabled = safeIdx < filteredSlides.lastIndex,
                modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline()
            ) {
                Text("Next Slide")
            }
        }
    }
}

private fun extractPlainTextFromOfficeDoc(doc: ParsedOfficeDocument): String = when (doc) {
    is ParsedOfficeDocument.WordDoc -> doc.blocks.joinToString("\n\n") { block ->
        when (block) {
            is OfficeBlock.Heading -> block.text
            is OfficeBlock.Paragraph -> if (block.isBullet) "• ${block.text}" else block.text
            is OfficeBlock.Table -> block.rows.joinToString("\n") { it.joinToString(" | ") }
        }
    }
    is ParsedOfficeDocument.SpreadsheetDoc -> doc.sheets.joinToString("\n\n") { sheet ->
        "[${sheet.name}]\n" + sheet.rows.joinToString("\n") { it.joinToString("\t") }
    }
    is ParsedOfficeDocument.PresentationDoc -> doc.slides.joinToString("\n\n") { slide ->
        buildString {
            appendLine("Slide ${slide.slideNumber}: ${slide.title}")
            slide.bodyLines.forEach { appendLine("• $it") }
            if (slide.speakerNotes.isNotBlank()) {
                appendLine("Notes: ${slide.speakerNotes}")
            }
        }.trim()
    }
}

@Composable
private fun PdfPagedViewerContent(
    pageCount: Int,
    currentPage: Int,
    pageBitmap: Bitmap?,
    zoom: Float,
    nightInvert: Boolean,
    onChangeZoom: (Float) -> Unit,
    onSelectPage: (Int) -> Unit
) {
    val invertColorFilter = remember {
        ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    -1f, 0f, 0f, 0f, 255f,
                    0f, -1f, 0f, 0f, 255f,
                    0f, 0f, -1f, 0f, 255f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "PAGE ${currentPage + 1} / ${pageCount.coerceAtLeast(1)}",
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1.0f to "100%", 1.4f to "140%", 1.8f to "180%").forEach { (z, label) ->
                    FilterChip(
                        selected = kotlin.math.abs(zoom - z) < 0.05f,
                        onClick = { onChangeZoom(z) },
                        label = { Text(label) }
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center
        ) {
            if (pageBitmap != null && !pageBitmap.isRecycled) {
                Image(
                    bitmap = pageBitmap.asImageBitmap(),
                    contentDescription = "PDF page ${currentPage + 1}",
                    contentScale = ContentScale.Fit,
                    colorFilter = if (nightInvert) invertColorFilter else null,
                    modifier = Modifier
                        .size(width = (360f * zoom).dp, height = (500f * zoom).dp)
                )
            } else {
                CircularProgressIndicator()
            }
        }

        if (pageCount > 1) {
            Slider(
                value = currentPage.toFloat(),
                onValueChange = { onSelectPage(it.toInt().coerceIn(0, pageCount - 1)) },
                valueRange = 0f..(pageCount - 1).toFloat(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { if (currentPage > 0) onSelectPage(currentPage - 1) },
                    enabled = currentPage > 0,
                    modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline()
                ) {
                    Text("Prev Page")
                }
                FilledTonalButton(
                    onClick = { if (currentPage < pageCount - 1) onSelectPage(currentPage + 1) },
                    enabled = currentPage < pageCount - 1,
                    modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline()
                ) {
                    Text("Next Page")
                }
            }
        }
    }
}

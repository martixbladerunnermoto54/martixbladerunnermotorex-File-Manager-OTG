package com.example.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.FileFormatting
import com.example.data.TextEncoding
import com.example.data.TextSearchHelper
import com.example.ui.ImageViewerState
import com.example.ui.TextViewerState
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.TelemetryMonoSmall
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Upgraded Built-in Image Viewer:
 * - Pinch-to-zoom, pan, double-tap zoom reset
 * - 90° clockwise rotation
 * - Previous / Next image navigation within the current folder
 * - Decoded pixel dimensions readout, Share, and Open External
 */
@Composable
fun BuiltInImageViewerDialog(
    state: ImageViewerState,
    onNavigateSibling: (delta: Int) -> Unit,
    onShare: () -> Unit,
    onOpenExternal: () -> Unit,
    onDismiss: () -> Unit
) {
    var scale by remember(state.item.uriString) { mutableFloatStateOf(1f) }
    var offset by remember(state.item.uriString) { mutableStateOf(Offset.Zero) }
    var rotationDegrees by remember(state.item.uriString) { mutableFloatStateOf(0f) }

    val hasMultiple = state.siblingImages.size > 1
    val canPrev = hasMultiple && state.currentIndex > 0
    val canNext = hasMultiple && state.currentIndex < state.siblingImages.lastIndex

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.Black
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.82f))
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("close_image_viewer_button")
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close viewer", tint = Color.White)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.item.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val dims = state.bitmap?.let { "${it.width}×${it.height} • " } ?: ""
                        val counter = if (hasMultiple) "${state.currentIndex + 1}/${state.siblingImages.size} • " else ""
                        Text(
                            text = "$counter$dims${FileFormatting.formatFileSize(state.item.sizeBytes)} • ${String.format(Locale.US, "%.1fx", scale)}",
                            style = TelemetryMonoSmall,
                            color = Color.White.copy(alpha = 0.74f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = { rotationDegrees = (rotationDegrees + 90f) % 360f },
                        modifier = Modifier.testTag("image_viewer_rotate_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Rotate 90 degrees", tint = Color.White)
                    }
                    IconButton(
                        onClick = onShare,
                        modifier = Modifier.testTag("image_viewer_share_button")
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = "Share image", tint = Color.White)
                    }
                    IconButton(
                        onClick = onOpenExternal,
                        modifier = Modifier.testTag("image_viewer_open_external_button")
                    ) {
                        Icon(CyberIcons.OpenExternal, contentDescription = "Open with external app", tint = Color.White)
                    }
                }

                var swipeDragAccumulator by remember(state.item.uriString) { mutableFloatStateOf(0f) }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .pointerInput(state.item.uriString, canPrev, canNext) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 5f)
                                scale = nextScale
                                if (nextScale > 1.05f) {
                                    swipeDragAccumulator = 0f
                                    offset = offset + pan
                                } else {
                                    offset = Offset.Zero
                                    if (zoom in 0.98f..1.02f && kotlin.math.abs(pan.x) > kotlin.math.abs(pan.y)) {
                                        swipeDragAccumulator += pan.x
                                        if (swipeDragAccumulator <= -140f && canNext) {
                                            swipeDragAccumulator = 0f
                                            onNavigateSibling(1)
                                        } else if (swipeDragAccumulator >= 140f && canPrev) {
                                            swipeDragAccumulator = 0f
                                            onNavigateSibling(-1)
                                        }
                                    }
                                }
                            }
                        }
                        .pointerInput(state.item.uriString) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1.05f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.5f
                                    }
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        state.isLoading -> CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        state.bitmap != null -> {
                            Image(
                                bitmap = state.bitmap.asImageBitmap(),
                                contentDescription = state.item.name,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer(
                                        scaleX = scale,
                                        scaleY = scale,
                                        translationX = offset.x,
                                        translationY = offset.y,
                                        rotationZ = rotationDegrees
                                    )
                            )
                        }
                        else -> {
                            Text(
                                text = state.error ?: "Unable to preview image",
                                color = Color.White.copy(alpha = 0.8f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }

                    if (hasMultiple) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = Color.Black.copy(alpha = 0.65f)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = { onNavigateSibling(-1) },
                                        enabled = canPrev,
                                        modifier = Modifier.testTag("image_viewer_prev_button")
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.ArrowBack,
                                            contentDescription = "Previous image",
                                            tint = if (canPrev) Color.White else Color.White.copy(alpha = 0.3f)
                                        )
                                    }
                                    Text(
                                        text = "${state.currentIndex + 1} / ${state.siblingImages.size}",
                                        style = TelemetryMonoSmall,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 8.dp)
                                    )
                                    IconButton(
                                        onClick = { onNavigateSibling(1) },
                                        enabled = canNext,
                                        modifier = Modifier.testTag("image_viewer_next_button")
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.ArrowForward,
                                            contentDescription = "Next image",
                                            tint = if (canNext) Color.White else Color.White.copy(alpha = 0.3f)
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
}

/**
 * Upgraded Built-in Text / Code / Log Reader & Safe Atomic Editor (< 2 MB):
 * - Virtualized `LazyColumn` line rendering (zero UI freeze on large files)
 * - In-file search with match counter & Next/Prev auto-scroll jumping
 * - Charset selector (`UTF-8`, `ISO-8859-1`, `UTF-16`)
 * - Safe Edit Mode with atomic save and unsaved-changes discard guard
 */
@Composable
fun BuiltInTextViewerDialog(
    state: TextViewerState,
    canEdit: Boolean,
    onChangeEncoding: (TextEncoding) -> Unit,
    onSaveContent: (String) -> Unit,
    onOpenExternal: () -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var copied by remember { mutableStateOf(false) }
    var isEditing by remember(state.item.uriString) { mutableStateOf(false) }
    var draftText by remember(state.item.uriString, state.content) { mutableStateOf(state.content) }
    var showUnsavedConfirm by remember { mutableStateOf(false) }
    var isFindOpen by remember(state.item.uriString) { mutableStateOf(false) }
    var findQuery by remember(state.item.uriString) { mutableStateOf("") }
    var activeMatchPos by remember(state.item.uriString, findQuery) { mutableIntStateOf(0) }

    val isDirty = isEditing && draftText != state.content
    val lines = remember(state.content) { state.content.lines() }
    val matchingLineIndices = remember(lines, findQuery) {
        TextSearchHelper.findMatchingLineIndices(lines, findQuery)
    }

    LaunchedEffect(activeMatchPos, matchingLineIndices) {
        if (matchingLineIndices.isNotEmpty()) {
            val targetLine = matchingLineIndices[activeMatchPos.coerceIn(0, matchingLineIndices.lastIndex)]
            listState.animateScrollToItem(targetLine)
        }
    }

    fun requestClose() {
        if (isDirty) {
            showUnsavedConfirm = true
        } else {
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = ::requestClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
            ) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = ::requestClose,
                        modifier = Modifier.testTag("close_text_viewer_button")
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close text viewer")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isDirty) "${state.item.name} •" else state.item.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = when {
                                state.isSaving -> "Saving atomically…"
                                copied -> "Copied to clipboard"
                                isDirty -> "Unsaved edits • ${state.encoding.label}"
                                else -> "${FileFormatting.formatFileSize(state.item.sizeBytes)} • ${lines.size} lines • ${state.encoding.label}"
                            },
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (!isEditing) {
                        IconButton(
                            onClick = { isFindOpen = !isFindOpen },
                            enabled = !state.isLoading && state.error == null,
                            modifier = Modifier.testTag("text_viewer_find_button")
                        ) {
                            Icon(Icons.Rounded.Search, contentDescription = "Find in file", modifier = Modifier.size(20.dp))
                        }
                    }
                    if (canEdit && !state.isLoading && state.error == null) {
                        if (isEditing) {
                            Button(
                                onClick = {
                                    onSaveContent(draftText)
                                    isEditing = false
                                },
                                enabled = !state.isSaving && isDirty,
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .testTag("text_editor_save_button")
                            ) {
                                Text("Save")
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    draftText = state.content
                                    isFindOpen = false
                                    isEditing = true
                                },
                                modifier = Modifier.testTag("text_editor_edit_button")
                            ) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Edit text file", modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(if (isEditing) draftText else state.content))
                            copied = true
                        },
                        enabled = !state.isLoading && state.content.isNotEmpty()
                    ) {
                        Icon(CyberIcons.Copy, contentDescription = "Copy file content", modifier = Modifier.size(20.dp))
                    }
                    IconButton(
                        onClick = onOpenExternal,
                        modifier = Modifier.testTag("text_viewer_open_external_button")
                    ) {
                        Icon(CyberIcons.OpenExternal, contentDescription = "Open with external app", modifier = Modifier.size(20.dp))
                    }
                }

                // Encoding selector bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("CHARSET:", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextEncoding.entries.forEach { enc ->
                        FilterChip(
                            selected = state.encoding == enc,
                            onClick = { if (!isDirty) onChangeEncoding(enc) },
                            enabled = !isDirty && !state.isLoading,
                            label = { Text(enc.label, style = TelemetryMonoSmall) },
                            modifier = Modifier.testTag("text_encoding_${enc.name.lowercase()}")
                        )
                    }
                }

                // In-file Find Bar
                if (isFindOpen && !isEditing) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = findQuery,
                            onValueChange = { findQuery = it },
                            placeholder = { Text("Find in file…") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("text_viewer_find_input")
                        )
                        val matchLabel = if (findQuery.isBlank()) "0"
                        else if (matchingLineIndices.isEmpty()) "0/0"
                        else "${activeMatchPos + 1}/${matchingLineIndices.size}"
                        Text(matchLabel, style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                        IconButton(
                            onClick = {
                                if (matchingLineIndices.isNotEmpty()) {
                                    activeMatchPos = if (activeMatchPos <= 0) matchingLineIndices.lastIndex else activeMatchPos - 1
                                }
                            },
                            enabled = matchingLineIndices.isNotEmpty()
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Previous match", modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = {
                                if (matchingLineIndices.isNotEmpty()) {
                                    activeMatchPos = (activeMatchPos + 1) % matchingLineIndices.size
                                }
                            },
                            enabled = matchingLineIndices.isNotEmpty()
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Next match", modifier = Modifier.size(18.dp))
                        }
                    }
                }

                // Body
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    when {
                        state.isLoading -> {
                            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                        }
                        state.error != null -> {
                            Text(
                                text = state.error,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }
                        isEditing -> {
                            OutlinedTextField(
                                value = draftText,
                                onValueChange = { draftText = it },
                                textStyle = TelemetryMonoSmall.copy(color = MaterialTheme.colorScheme.onSurface),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("text_editor_input")
                            )
                        }
                        else -> {
                            val activeLineIdx = matchingLineIndices.getOrNull(activeMatchPos)
                            val horizontalScroll = rememberScrollState()
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .horizontalScroll(horizontalScroll),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                itemsIndexed(lines, key = { idx, _ -> idx }) { idx, line ->
                                    val isMatch = findQuery.isNotBlank() && line.contains(findQuery, ignoreCase = true)
                                    val isActiveMatch = idx == activeLineIdx
                                    Row(
                                        modifier = Modifier
                                            .background(
                                                when {
                                                    isActiveMatch -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                                    isMatch -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)
                                                    else -> Color.Transparent
                                                }
                                            )
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = String.format(Locale.US, "%4d ", idx + 1),
                                            style = TelemetryMonoSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = line,
                                            style = TelemetryMonoSmall,
                                            color = MaterialTheme.colorScheme.onSurface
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

    if (showUnsavedConfirm) {
        AlertDialog(
            onDismissRequest = { showUnsavedConfirm = false },
            title = { Text("Discard unsaved changes?") },
            text = { Text("You have unsaved edits in \"${state.item.name}\". Save before closing or discard?") },
            confirmButton = {
                Button(
                    onClick = {
                        showUnsavedConfirm = false
                        scope.launch {
                            onSaveContent(draftText)
                            onDismiss()
                        }
                    }
                ) {
                    Text("Save & Close")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            showUnsavedConfirm = false
                            onDismiss()
                        }
                    ) {
                        Text("Discard", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { showUnsavedConfirm = false }) {
                        Text("Keep Editing")
                    }
                }
            }
        )
    }
}

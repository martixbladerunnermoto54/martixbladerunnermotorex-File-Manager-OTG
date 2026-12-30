package com.example.ui.office

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.exifinterface.media.ExifInterface
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.storage.UniversalStorageRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
fun TextHexEditorOverlay(
    item: FileItem,
    router: UniversalStorageRouter,
    onClose: () -> Unit
) {
    BackHandler { onClose() }
    val context = LocalContext.current
    var contentText by remember { mutableStateOf("") }
    var hexRows by remember { mutableStateOf<List<String>>(emptyList()) }
    var mode by remember { mutableStateOf("text") } // text | hex
    var truncatedNote by remember { mutableStateOf<String?>(null) }
    var ttsReady by remember { mutableStateOf(false) }

    val tts = remember(context) {
        TextToSpeech(context) { status ->
            Handler(Looper.getMainLooper()).post {
                ttsReady = (status == TextToSpeech.SUCCESS)
            }
        }
    }

    DisposableEffect(tts) {
        onDispose {
            runCatching {
                tts.stop()
                tts.shutdown()
            }
        }
    }

    LaunchedEffect(item.uriString) {
        withContext(Dispatchers.IO) {
            val maxBytes = 8 * 1024 * 1024 // 8 MB preview limit
            val bytes = router.openInputStream(item.uri)?.use { input ->
                val buf = ByteArray(minOf(maxBytes, 64 * 1024))
                val out = java.io.ByteArrayOutputStream()
                var total = 0
                while (total < maxBytes) {
                    val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                }
                if (item.sizeBytes > maxBytes) {
                    truncatedNote = "Showing first 8 MB of ${FileFormatting.formatFileSize(item.sizeBytes)}"
                }
                out.toByteArray()
            } ?: ByteArray(0)
            contentText = bytes.toString(Charsets.UTF_8)
            hexRows = HexDumpFormatter.format(bytes, maxBytes = 8192, bytesPerRow = 16)
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .testTag("text_hex_editor_overlay"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close viewer")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        truncatedNote ?: "${FileFormatting.formatFileSize(item.sizeBytes)} • UTF-8 / Hex",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (item.uri.scheme == "file" && item.canWrite && mode == "text") {
                    Button(onClick = {
                        val saved = runCatching {
                            File(item.uri.path.orEmpty()).writeText(contentText)
                        }.isSuccess
                        Toast.makeText(context, if (saved) "Saved" else "Save failed", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("Save")
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = mode == "text", onClick = { mode = "text" }, label = { Text("Text / Code") })
                FilterChip(selected = mode == "hex", onClick = { mode = "hex" }, label = { Text("Hex Dump") })
                OutlinedButton(
                    enabled = ttsReady && contentText.isNotBlank(),
                    onClick = {
                        tts.language = Locale.getDefault()
                        tts.speak(contentText.take(3000), TextToSpeech.QUEUE_FLUSH, null, "br_read")
                    }
                ) {
                    Text("Read Aloud")
                }
            }

            if (mode == "hex") {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(12.dp))
                        .padding(10.dp)
                ) {
                    items(hexRows) { row ->
                        Text(
                            text = row,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            } else {
                OutlinedTextField(
                    value = contentText,
                    onValueChange = { contentText = it },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            }
        }
    }
}

@Composable
fun PdfViewerOverlay(
    item: FileItem,
    router: UniversalStorageRouter,
    onClose: () -> Unit
) {
    BackHandler { onClose() }
    val context = LocalContext.current
    var pageIndex by remember { mutableIntStateOf(0) }
    var pageCount by remember { mutableIntStateOf(0) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(item.uriString, pageIndex) {
        withContext(Dispatchers.IO) {
            var tempCache: File? = null
            var pfd: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            try {
                pfd = if (item.uri.scheme == "file") {
                    ParcelFileDescriptor.open(File(item.uri.path.orEmpty()), ParcelFileDescriptor.MODE_READ_ONLY)
                } else {
                    val direct = runCatching { context.contentResolver.openFileDescriptor(item.uri, "r") }.getOrNull()
                    if (direct != null) {
                        direct
                    } else {
                        val tmp = File(context.cacheDir, "pdf_preview_${System.nanoTime()}.pdf")
                        tempCache = tmp
                        router.openInputStream(item.uri)?.use { input ->
                            tmp.outputStream().use { out -> input.copyTo(out) }
                        }
                        ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                    }
                }
                if (pfd == null) {
                    errorMsg = "Could not open PDF descriptor."
                    return@withContext
                }
                renderer = PdfRenderer(pfd)
                pageCount = renderer.pageCount
                if (pageCount > 0) {
                    val clamped = pageIndex.coerceIn(0, pageCount - 1)
                    renderer.openPage(clamped).use { page ->
                        val bmp = Bitmap.createBitmap(
                            (page.width * 1.5f).toInt().coerceAtLeast(1),
                            (page.height * 1.5f).toInt().coerceAtLeast(1),
                            Bitmap.Config.ARGB_8888
                        )
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bitmap = bmp
                    }
                }
            } catch (t: Throwable) {
                errorMsg = t.message ?: "Unable to render PDF."
            } finally {
                runCatching { renderer?.close() }
                runCatching { pfd?.close() }
                tempCache?.delete()
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().testTag("pdf_viewer_overlay"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close PDF")
                }
                Text(
                    "${item.name} (${pageIndex + 1}/$pageCount)",
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Bold
                )
            }
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().background(Color(0xFF1F2937), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                when {
                    errorMsg != null -> Text(errorMsg.orEmpty(), color = Color.White, modifier = Modifier.padding(16.dp))
                    bitmap != null -> Image(
                        bitmap = requireNotNull(bitmap).asImageBitmap(),
                        contentDescription = "PDF page",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(8.dp)
                    )
                    else -> Text("Rendering PDF…", color = Color.White)
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                OutlinedButton(enabled = pageIndex > 0, onClick = { pageIndex-- }) { Text("Prev Page") }
                Spacer(Modifier.width(12.dp))
                Button(enabled = pageIndex + 1 < pageCount, onClick = { pageIndex++ }) { Text("Next Page") }
            }
        }
    }
}

@Composable
fun ImageViewerOverlay(
    item: FileItem,
    router: UniversalStorageRouter,
    onClose: () -> Unit
) {
    BackHandler { onClose() }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var exifSummary by remember { mutableStateOf("") }
    var scale by remember { mutableFloatStateOf(1f) }

    LaunchedEffect(item.uriString) {
        withContext(Dispatchers.IO) {
            router.openInputStream(item.uri)?.use { stream ->
                bitmap = BitmapFactory.decodeStream(stream)
            }
            exifSummary = runCatching {
                router.openInputStream(item.uri)?.use { s ->
                    val exif = ExifInterface(s)
                    val model = exif.getAttribute(ExifInterface.TAG_MODEL) ?: "Unknown"
                    val date = exif.getAttribute(ExifInterface.TAG_DATETIME) ?: "N/A"
                    val w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                    val h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                    "${w}x${h} • $model • $date"
                }.orEmpty()
            }.getOrDefault("")
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .testTag("image_viewer_overlay")
    ) {
        bitmap?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = item.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(scaleX = scale, scaleY = scale)
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 5f)
                        }
                    }
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close image", tint = Color.White)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(item.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (exifSummary.isNotBlank()) {
                    Text(exifSummary, color = Color(0xFF90CAF9), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

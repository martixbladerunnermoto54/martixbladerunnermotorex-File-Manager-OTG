package com.example.ui.productivity

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.data.FileFormatting
import com.example.data.productivity.ImageOutputFormat
import com.example.data.productivity.ImageStudioEngine
import com.example.data.productivity.PdfStudioEngine
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProductivityStudioScreen(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val outputRoot = remember {
        File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir, "BladeRunnerStudio").apply { mkdirs() }
    }

    var status by remember { mutableStateOf("Outputs save locally to BladeRunnerStudio/") }
    var watermark by remember { mutableStateOf("") }
    var pageNumbers by remember { mutableStateOf(true) }
    var scanGrayscale by remember { mutableStateOf(true) }
    var imgFormat by remember { mutableStateOf(ImageOutputFormat.JPEG) }
    var pendingScanFile by remember { mutableStateOf<File?>(null) }

    val sensorCount = remember(context) {
        (context.getSystemService(android.content.Context.SENSOR_SERVICE) as? SensorManager)?.getSensorList(Sensor.TYPE_ALL)?.size ?: 0
    }

    fun copyUriToTemp(uri: Uri, prefix: String): File? {
        val rawExt = context.contentResolver.getType(uri)?.substringAfterLast('/')?.lowercase().orEmpty()
        val ext = rawExt.replace(Regex("[^a-z0-9]"), "").take(8).ifBlank { "bin" }
        val tmp = File(context.cacheDir, "${prefix}_${System.nanoTime()}.$ext")
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tmp).use { out -> input.copyTo(out) }
            }
            if (tmp.exists() && tmp.length() > 0L) tmp else {
                tmp.delete()
                null
            }
        }.onFailure { tmp.delete() }.getOrNull()
    }

    // Zero-permission Photo Picker for Image-to-PDF
    val multiImagePdfPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            status = "Building PDF from ${uris.size} image(s)…"
            val res = withContext(Dispatchers.IO) {
                val files = uris.mapNotNull { copyUriToTemp(it, "pdfimg") }
                try {
                    val outPdf = File(outputRoot, "Images_${System.currentTimeMillis()}.pdf")
                    PdfStudioEngine.imagesToPdf(files, outPdf, pageNumbers, watermark)
                        .map { "$it page(s) → ${outPdf.name}" }
                } finally {
                    files.forEach { it.delete() }
                }
            }
            status = res.getOrElse { "PDF failed: ${it.message}" }
            Toast.makeText(context, status, Toast.LENGTH_LONG).show()
        }
    }

    // Zero-permission Photo Picker for Image Studio conversion
    val singleImageConvertPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            status = "Converting image to ${imgFormat.label}…"
            val res = withContext(Dispatchers.IO) {
                val src = copyUriToTemp(uri, "imgconv")
                    ?: return@withContext Result.failure(IllegalStateException("Could not read image."))
                try {
                    val out = File(outputRoot, "Converted_${System.currentTimeMillis()}.${imgFormat.ext}")
                    ImageStudioEngine.transformImage(
                        source = src,
                        outputFile = out,
                        format = imgFormat,
                        quality = 82,
                        maxDimensionPx = 2048,
                        grayscaleScanFilter = scanGrayscale
                    ).map { "Saved ${it.name} (${FileFormatting.formatFileSize(it.length())})" }
                } finally {
                    src.delete()
                }
            }
            status = res.getOrElse { "Convert failed: ${it.message}" }
            Toast.makeText(context, status, Toast.LENGTH_LONG).show()
        }
    }

    // Camera capture for Document Scanner (requests CAMERA permission ONLY on tap!)
    val takePictureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { ok ->
        val raw = pendingScanFile
        pendingScanFile = null
        if (!ok || raw == null || !raw.exists()) {
            raw?.delete()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            status = "Enhancing scan & exporting PDF…"
            val res = withContext(Dispatchers.IO) {
                val enhanced = File(context.cacheDir, "scan_enh_${System.nanoTime()}.jpg")
                try {
                    ImageStudioEngine.transformImage(
                        source = raw,
                        outputFile = enhanced,
                        format = ImageOutputFormat.JPEG,
                        quality = 90,
                        maxDimensionPx = 2200,
                        grayscaleScanFilter = scanGrayscale
                    )
                    val outPdf = File(outputRoot, "Scan_${System.currentTimeMillis()}.pdf")
                    PdfStudioEngine.imagesToPdf(listOf(if (enhanced.exists()) enhanced else raw), outPdf, pageNumbers = true, watermark = watermark)
                        .map { "Scanned PDF saved: ${outPdf.name}" }
                } finally {
                    raw.delete()
                    enhanced.delete()
                }
            }
            status = res.getOrElse { "Scan failed: ${it.message}" }
            Toast.makeText(context, status, Toast.LENGTH_LONG).show()
        }
    }

    fun launchCameraScan() {
        val file = File(context.cacheDir, "scan_raw_${System.nanoTime()}.jpg")
        pendingScanFile = file
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            takePictureLauncher.launch(uri)
        }.onFailure {
            pendingScanFile = null
            file.delete()
            Toast.makeText(context, "No camera app available for scanning.", Toast.LENGTH_SHORT).show()
        }
    }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchCameraScan()
        else Toast.makeText(context, "Camera permission denied — scanner unavailable.", Toast.LENGTH_SHORT).show()
    }

    // Zero-permission PDF picker for PDF -> PNG Pages
    val pdfToImagesPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            status = "Rendering PDF pages to PNG…"
            val res = withContext(Dispatchers.IO) {
                val tmp = copyUriToTemp(uri, "pdfsrc")
                    ?: return@withContext Result.failure(IllegalStateException("Could not read PDF."))
                try {
                    val outDir = File(outputRoot, "PDF_Pages_${System.currentTimeMillis()}")
                    PdfStudioEngine.pdfToImages(tmp, outDir)
                        .map { "Exported ${it.size} PNG page(s) → ${outDir.name}/" }
                } finally {
                    tmp.delete()
                }
            }
            status = res.getOrElse { "PDF→PNG failed: ${it.message}" }
            Toast.makeText(context, status, Toast.LENGTH_LONG).show()
        }
    }

    // Zero-permission multi-PDF picker for Merge PDFs
    val mergePdfsPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.size < 2) {
            Toast.makeText(context, "Select at least 2 PDF files to merge.", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            status = "Merging ${uris.size} PDF files…"
            val res = withContext(Dispatchers.IO) {
                val temps = uris.mapNotNull { copyUriToTemp(it, "merge") }
                try {
                    val outPdf = File(outputRoot, "Merged_${System.currentTimeMillis()}.pdf")
                    PdfStudioEngine.mergePdfs(temps, outPdf)
                        .map { "Merged $it page(s) → ${outPdf.name}" }
                } finally {
                    temps.forEach { it.delete() }
                }
            }
            status = res.getOrElse { "Merge failed: ${it.message}" }
            Toast.makeText(context, status, Toast.LENGTH_LONG).show()
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("productivity_studio_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "ps_header") {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("PDF, Image & Scanner Studio", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(status, style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
            }
        }

        // Document Scanner & PDF Studio
        item(key = "ps_pdf_scanner") {
            GlassCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("DOCUMENT SCANNER & PDF STUDIO", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    OutlinedTextField(
                        value = watermark,
                        onValueChange = { watermark = it },
                        label = { Text("Optional Watermark Text") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Add page numbers", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = pageNumbers, onCheckedChange = { pageNumbers = it })
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("High-contrast B&W scan filter", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = scanGrayscale, onCheckedChange = { scanGrayscale = it })
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                                if (granted) launchCameraScan() else cameraPermLauncher.launch(Manifest.permission.CAMERA)
                            },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("ps_scan_camera_btn")
                        ) { Text("Scan to PDF") }
                        OutlinedButton(
                            onClick = {
                                multiImagePdfPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("ps_images_to_pdf_btn")
                        ) { Text("Images → PDF") }
                        OutlinedButton(
                            onClick = { mergePdfsPicker.launch(arrayOf("application/pdf")) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("ps_merge_pdfs_btn")
                        ) { Text("Merge PDFs") }
                        OutlinedButton(
                            onClick = { pdfToImagesPicker.launch(arrayOf("application/pdf")) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("ps_pdf_to_png_btn")
                        ) { Text("PDF → PNG") }
                    }
                }
            }
        }

        // Image Studio
        item(key = "ps_image") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("IMAGE CONVERTER & COMPRESSOR", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImageOutputFormat.entries.forEach { fmt ->
                            FilterChip(selected = imgFormat == fmt, onClick = { imgFormat = fmt }, label = { Text(fmt.label) })
                        }
                    }
                    Button(
                        onClick = {
                            singleImageConvertPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("ps_convert_image_btn")
                    ) { Text("Pick & Convert Image") }
                }
            }
        }

        // Device Information Center
        item(key = "ps_device_info") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("DEVICE INFORMATION CENTER", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "Device: ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                            "OS: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
                            "ABIs: ${Build.SUPPORTED_ABIS.joinToString()}\n" +
                            "CPU Cores: ${Runtime.getRuntime().availableProcessors()} • Sensors: $sensorCount\n" +
                            "Office Preview: Read-only DOCX/XLSX/PPTX/ODT text extractor included",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

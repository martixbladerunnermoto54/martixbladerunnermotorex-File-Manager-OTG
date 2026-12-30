package com.example.data.productivity

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Pure Android-SDK PDF Studio engine using `PdfRenderer` + `PdfDocument` (zero native bloat).
 * Supports Image-to-PDF, PDF-to-Images, Merge, Split/Extract, Rotate, Watermark, and Page Numbers.
 */
object PdfStudioEngine {

    fun imagesToPdf(
        images: List<File>,
        outputPdf: File,
        pageNumbers: Boolean = true,
        watermark: String = ""
    ): Result<Int> = runCatching {
        if (images.isEmpty()) throw IOException("Select at least one image.")
        outputPdf.parentFile?.mkdirs()
        val doc = PdfDocument()
        try {
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(120, 0, 120, 140)
                textSize = 24f
            }
            var count = 0
            images.forEachIndexed { idx, file ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                var sample = 1
                while (bounds.outWidth / sample > MAX_PAGE_DIM_PX * 2 || bounds.outHeight / sample > MAX_PAGE_DIM_PX * 2) {
                    sample *= 2
                }
                val bmp = BitmapFactory.decodeFile(
                    file.absolutePath,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                ) ?: return@forEachIndexed
                try {
                    val info = PdfDocument.PageInfo.Builder(bmp.width, bmp.height, idx + 1).create()
                    val page = doc.startPage(info)
                    page.canvas.drawBitmap(bmp, 0f, 0f, null)
                    if (watermark.isNotBlank()) {
                        page.canvas.drawText(watermark, 24f, bmp.height * 0.5f, textPaint)
                    }
                    if (pageNumbers) {
                        page.canvas.drawText("${idx + 1} / ${images.size}", bmp.width - 110f, bmp.height - 28f, textPaint)
                    }
                    doc.finishPage(page)
                    count++
                } finally {
                    bmp.recycle()
                }
            }
            if (count == 0) throw IOException("No readable images found.")
            FileOutputStream(outputPdf).use { doc.writeTo(it) }
            count
        } finally {
            doc.close()
        }
    }

    private const val MAX_PAGE_DIM_PX = 2600

    private fun boundedSize(pageWidth: Int, pageHeight: Int, desiredScale: Float): Pair<Int, Int> {
        val rawMax = maxOf(pageWidth * desiredScale, pageHeight * desiredScale)
        val effectiveScale = if (rawMax > MAX_PAGE_DIM_PX) MAX_PAGE_DIM_PX / maxOf(pageWidth, pageHeight).toFloat() else desiredScale
        return Pair(
            (pageWidth * effectiveScale).toInt().coerceAtLeast(1),
            (pageHeight * effectiveScale).toInt().coerceAtLeast(1)
        )
    }

    fun mergePdfs(
        inputs: List<File>,
        outputPdf: File,
        scale: Float = 1.5f
    ): Result<Int> = runCatching {
        if (inputs.size < 2) throw IOException("Select at least two PDF files to merge.")
        outputPdf.parentFile?.mkdirs()
        val outDoc = PdfDocument()
        var outPageNum = 1
        try {
            inputs.forEach { pdfFile ->
                ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        for (i in 0 until renderer.pageCount) {
                            renderer.openPage(i).use { page ->
                                val (w, h) = boundedSize(page.width, page.height, scale)
                                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                try {
                                    bmp.eraseColor(Color.WHITE)
                                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                    val info = PdfDocument.PageInfo.Builder(w, h, outPageNum++).create()
                                    val outPage = outDoc.startPage(info)
                                    outPage.canvas.drawBitmap(bmp, 0f, 0f, null)
                                    outDoc.finishPage(outPage)
                                } finally {
                                    bmp.recycle()
                                }
                            }
                        }
                    }
                }
            }
            FileOutputStream(outputPdf).use { outDoc.writeTo(it) }
            outPageNum - 1
        } finally {
            outDoc.close()
        }
    }

    fun extractOrRotatePages(
        inputPdf: File,
        outputPdf: File,
        selectedPageIndicesZeroBased: List<Int>,
        rotationDegrees: Float = 0f,
        watermark: String = "",
        addPageNumbers: Boolean = false
    ): Result<Int> = runCatching {
        outputPdf.parentFile?.mkdirs()
        val outDoc = PdfDocument()
        try {
            ParcelFileDescriptor.open(inputPdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val indices = selectedPageIndicesZeroBased.filter { it in 0 until renderer.pageCount }
                    if (indices.isEmpty()) throw IOException("No valid page indices selected.")
                    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(110, 20, 40, 60)
                        textSize = 22f
                    }
                    indices.forEachIndexed { pos, idx ->
                        renderer.openPage(idx).use { page ->
                            val (w, h) = boundedSize(page.width, page.height, 2f)
                            val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            raw.eraseColor(Color.WHITE)
                            page.render(raw, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            val transformed = if (rotationDegrees % 360f != 0f) {
                                val m = Matrix().apply { postRotate(rotationDegrees) }
                                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { raw.recycle() }
                            } else raw
                            try {
                                val info = PdfDocument.PageInfo.Builder(transformed.width, transformed.height, pos + 1).create()
                                val outPage = outDoc.startPage(info)
                                val canvas: Canvas = outPage.canvas
                                canvas.drawBitmap(transformed, 0f, 0f, null)
                                if (watermark.isNotBlank()) {
                                    canvas.drawText(watermark, 24f, transformed.height * 0.5f, textPaint)
                                }
                                if (addPageNumbers) {
                                    canvas.drawText("${pos + 1} / ${indices.size}", transformed.width - 96f, transformed.height - 24f, textPaint)
                                }
                                outDoc.finishPage(outPage)
                            } finally {
                                transformed.recycle()
                            }
                        }
                    }
                    FileOutputStream(outputPdf).use { outDoc.writeTo(it) }
                    indices.size
                }
            }
        } finally {
            outDoc.close()
        }
    }

    fun pdfToImages(inputPdf: File, outputDir: File): Result<List<File>> = runCatching {
        outputDir.mkdirs()
        val files = mutableListOf<File>()
        ParcelFileDescriptor.open(inputPdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                for (i in 0 until renderer.pageCount) {
                    renderer.openPage(i).use { page ->
                        val (w, h) = boundedSize(page.width, page.height, 2f)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        try {
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val out = File(outputDir, "${inputPdf.nameWithoutExtension}_p${i + 1}.png")
                            FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
                            files.add(out)
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
            }
        }
        files
    }
}

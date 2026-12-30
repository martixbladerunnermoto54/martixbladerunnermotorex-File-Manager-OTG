package com.example.data.productivity

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

enum class ImageOutputFormat(val label: String, val ext: String) {
    JPEG("JPEG", "jpg"),
    PNG("PNG", "png"),
    WEBP("WebP", "webp")
}

/**
 * Lightweight native-Bitmap Image Studio & Document Scan Enhancement engine.
 */
object ImageStudioEngine {

    fun transformImage(
        source: File,
        outputFile: File,
        format: ImageOutputFormat = ImageOutputFormat.JPEG,
        quality: Int = 85,
        maxDimensionPx: Int = 0,
        rotateDegrees: Float = 0f,
        grayscaleScanFilter: Boolean = false
    ): Result<File> = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, opts)
        val targetMax = if (maxDimensionPx > 0) maxDimensionPx else 4096
        var sample = 1
        while (opts.outWidth / sample > targetMax * 2 || opts.outHeight / sample > targetMax * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val original = BitmapFactory.decodeFile(source.absolutePath, decodeOpts)
            ?: throw IOException("Unable to decode image: ${source.name}")
        var working = original
        try {
            if (maxDimensionPx > 0 && (working.width > maxDimensionPx || working.height > maxDimensionPx)) {
                val scale = maxDimensionPx.toFloat() / maxOf(working.width, working.height).toFloat()
                val nw = (working.width * scale).toInt().coerceAtLeast(1)
                val nh = (working.height * scale).toInt().coerceAtLeast(1)
                val resized = Bitmap.createScaledBitmap(working, nw, nh, true)
                if (working !== original) working.recycle()
                working = resized
            }
            if (rotateDegrees % 360f != 0f) {
                val m = Matrix().apply { postRotate(rotateDegrees) }
                val rotated = Bitmap.createBitmap(working, 0, 0, working.width, working.height, m, true)
                if (working !== original) working.recycle()
                working = rotated
            }
            if (grayscaleScanFilter) {
                val enhanced = Bitmap.createBitmap(working.width, working.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(enhanced)
                val gray = ColorMatrix().apply { setSaturation(0f) }
                val contrast = ColorMatrix(
                    floatArrayOf(
                        1.35f, 0f, 0f, 0f, -35f,
                        0f, 1.35f, 0f, 0f, -35f,
                        0f, 0f, 1.35f, 0f, -35f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                gray.postConcat(contrast)
                val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(gray) }
                canvas.drawBitmap(working, 0f, 0f, paint)
                if (working !== original) working.recycle()
                working = enhanced
            }

            outputFile.parentFile?.mkdirs()
            val compressFmt = when (format) {
                ImageOutputFormat.JPEG -> Bitmap.CompressFormat.JPEG
                ImageOutputFormat.PNG -> Bitmap.CompressFormat.PNG
                ImageOutputFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
            }
            FileOutputStream(outputFile).use { fos ->
                working.compress(compressFmt, quality.coerceIn(10, 100), fos)
            }
            outputFile
        } finally {
            if (working !== original) working.recycle()
            original.recycle()
        }
    }
}

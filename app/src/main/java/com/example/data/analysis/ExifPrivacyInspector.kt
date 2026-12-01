@file:Suppress("ExifInterface")

package com.example.data.analysis

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.example.data.transfer.ConflictNameGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

data class ExifMetadataReport(
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val dateTimeOriginal: String? = null,
    val dimensions: String? = null,
    val exposureSummary: String? = null,
    val orientationLabel: String? = null,
    val hasGpsLocation: Boolean = false,
    val gpsSummary: String? = null,
    val hasSensitiveTags: Boolean = false
) {
    fun detailRows(): List<Pair<String, String>> {
        val rows = mutableListOf<Pair<String, String>>()
        val camera = listOfNotNull(cameraMake?.takeIf { it.isNotBlank() }, cameraModel?.takeIf { it.isNotBlank() })
            .joinToString(" ")
        if (camera.isNotBlank()) rows.add("CAMERA" to camera)
        if (!dateTimeOriginal.isNullOrBlank()) rows.add("CAPTURED" to dateTimeOriginal)
        if (!dimensions.isNullOrBlank()) rows.add("IMAGE SIZE" to dimensions)
        if (!exposureSummary.isNullOrBlank()) rows.add("EXPOSURE" to exposureSummary)
        if (!orientationLabel.isNullOrBlank()) rows.add("ORIENTATION" to orientationLabel)
        rows.add(
            "GPS LOCATION" to if (hasGpsLocation) {
                gpsSummary ?: "Embedded GPS coordinates detected"
            } else {
                "None embedded"
            }
        )
        return rows
    }
}

/**
 * Offline EXIF Metadata Viewer & One-Tap Atomic EXIF/GPS Privacy Stripper using built-in
 * Android SDK [android.media.ExifInterface] (API 24+, zero external Maven dependencies).
 *
 * Stripping ALWAYS writes a clean `<name>_clean.jpg` copy atomically (never corrupting the original photo).
 */
class ExifPrivacyInspector(
    private val context: Context,
    private val openTieredStream: (Uri) -> InputStream?
) {
    suspend fun readExif(uri: Uri): Result<ExifMetadataReport> = withContext(Dispatchers.IO) {
        try {
            val stream = openTieredStream(uri)
                ?: return@withContext Result.failure(IOException("Unable to open image stream for EXIF inspection."))
            stream.use { input ->
                val exif = ExifInterface(input)
                val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
                val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
                val dateTime = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                val width = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                val height = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                val dims = if (width > 0 && height > 0) "${width}×${height}" else null

                val fNum = exif.getAttribute(ExifInterface.TAG_F_NUMBER)
                val exp = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)
                val iso = exif.getAttribute("ISOSpeedRatings")
                val focal = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)
                val expSummary = listOfNotNull(
                    fNum?.let { "f/$it" },
                    exp?.let { "${it}s" },
                    iso?.let { "ISO $it" },
                    focal?.let { "${it}mm" }
                ).joinToString(" • ").ifBlank { null }

                val orientation = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)) {
                    ExifInterface.ORIENTATION_NORMAL -> "Normal (0°)"
                    ExifInterface.ORIENTATION_ROTATE_90 -> "Rotated 90° CW"
                    ExifInterface.ORIENTATION_ROTATE_180 -> "Rotated 180°"
                    ExifInterface.ORIENTATION_ROTATE_270 -> "Rotated 270° CW"
                    else -> null
                }

                val gpsLat = exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE)
                val gpsLon = exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE)
                val gpsLatRef = exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF).orEmpty()
                val gpsLonRef = exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF).orEmpty()
                val hasGps = !gpsLat.isNullOrBlank() && !gpsLon.isNullOrBlank()
                val gpsText = if (hasGps) {
                    "Present ($gpsLatRef / $gpsLonRef — strip recommended before sharing)"
                } else null

                val sensitive = hasGps || !make.isNullOrBlank() || !model.isNullOrBlank() || !dateTime.isNullOrBlank()
                Result.success(
                    ExifMetadataReport(
                        cameraMake = make,
                        cameraModel = model,
                        dateTimeOriginal = dateTime,
                        dimensions = dims,
                        exposureSummary = expSummary,
                        orientationLabel = orientation,
                        hasGpsLocation = hasGps,
                        gpsSummary = gpsText,
                        hasSensitiveTags = sensitive
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Atomically creates a metadata-stripped clean copy (`<base>_clean.jpg`) inside [parentDirUri]
     * by decoding pixels and re-encoding cleanly with zero EXIF/GPS/camera tags.
     */
    suspend fun stripExifToCleanCopy(
        sourceUri: Uri,
        sourceName: String,
        parentDirUri: Uri
    ): Result<String> = withContext(Dispatchers.IO) {
        val base = sourceName.substringBeforeLast('.', sourceName).ifBlank { "photo" }
        val ext = sourceName.substringAfterLast('.', "jpg").lowercase(Locale.ROOT)
        val isPng = ext == "png"
        val outExt = if (isPng) "png" else "jpg"
        val compressFmt = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val mime = if (isPng) "image/png" else "image/jpeg"
        val desiredName = "${base}_clean.$outExt"

        var decoded: Bitmap? = null
        var oriented: Bitmap? = null
        try {
            // Read EXIF orientation first so stripping tags never leaves portrait photos rotated sideways.
            val exifOrientation = openTieredStream(sourceUri)?.use { input ->
                runCatching {
                    ExifInterface(input).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL

            // Decode safely with bounded memory cap (max 4096 px longest edge to avoid OOM on low-RAM Realme 1)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openTieredStream(sourceUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                ?: return@withContext Result.failure(IOException("Unable to read source photo."))

            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (maxDim / sample > 4096) sample *= 2

            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            decoded = openTieredStream(sourceUri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return@withContext Result.failure(IOException("Unable to decode photo pixels."))

            val bitmapToEncode = applyExifOrientation(decoded, exifOrientation).also { transformed ->
                if (transformed !== decoded) {
                    oriented = transformed
                }
            }

            val finalName = when (parentDirUri.scheme) {
                "file" -> {
                    val dir = File(parentDirUri.path ?: throw IOException("Invalid destination folder."))
                    val existing = dir.list()?.toSet().orEmpty()
                    val unique = ConflictNameGenerator.generateUniqueName(desiredName, existing)
                    val temp = File(dir, ".${unique}.${System.nanoTime() and 0xFFFF}.br_tmp")
                    val target = File(dir, unique)
                    try {
                        FileOutputStream(temp).use { out ->
                            if (!bitmapToEncode.compress(compressFmt, 95, out)) {
                                throw IOException("Failed to encode clean image.")
                            }
                            out.flush()
                            runCatching { out.fd.sync() }
                        }
                        if (!temp.renameTo(target)) {
                            throw IOException("Failed to finalize clean image \"$unique\".")
                        }
                        unique
                    } catch (t: Throwable) {
                        runCatching { temp.delete() }
                        throw t
                    }
                }
                "content" -> {
                    val parentDoc = DocumentFile.fromTreeUri(context, parentDirUri)
                        ?: DocumentFile.fromSingleUri(context, parentDirUri)
                        ?: throw IOException("Destination SAF folder is not writable.")
                    val existing = parentDoc.listFiles().mapNotNull { it.name }.toSet()
                    val unique = ConflictNameGenerator.generateUniqueName(desiredName, existing)
                    val created = parentDoc.createFile(mime, unique)
                        ?: throw IOException("Unable to create clean copy \"$unique\" on SAF storage.")
                    try {
                        val out = context.contentResolver.openOutputStream(created.uri, "wt")
                            ?: throw IOException("Unable to open output stream for \"$unique\".")
                        out.use { stream ->
                            if (!bitmapToEncode.compress(compressFmt, 95, stream)) {
                                throw IOException("Failed to encode clean image.")
                            }
                            stream.flush()
                        }
                        created.name ?: unique
                    } catch (t: Throwable) {
                        runCatching { created.delete() }
                        throw t
                    }
                }
                else -> {
                    throw UnsupportedOperationException(
                        "Copy the photo to Local Storage or an SAF folder before stripping EXIF metadata."
                    )
                }
            }

            Result.success(finalName)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            oriented?.let { if (!it.isRecycled) it.recycle() }
            decoded?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun applyExifOrientation(source: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return source
        }
        return runCatching {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }.getOrDefault(source)
    }
}

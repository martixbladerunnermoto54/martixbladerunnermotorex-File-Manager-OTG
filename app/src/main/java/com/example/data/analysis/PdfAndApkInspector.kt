package com.example.data.analysis

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

data class PdfPreviewReport(
    val pageCount: Int,
    val renderedPageIndex: Int,
    val pageWidthPt: Int,
    val pageHeightPt: Int,
    val previewBitmap: Bitmap?
)

data class ApkPackageReport(
    val appLabel: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int?,
    val targetSdk: Int?,
    val requestedPermissions: List<String>,
    val signingCertSha256: String?
)

/**
 * Offline PDF Preview Renderer ([PdfRenderer]) and APK Package Inspector ([PackageManager.getPackageArchiveInfo]).
 * Zero external libraries; strictly closes every [PdfRenderer.Page], [PdfRenderer], [ParcelFileDescriptor],
 * and cleans up temporary cache copies in `finally`.
 */
class PdfAndApkInspector(
    private val context: Context,
    private val openTieredStream: (Uri) -> InputStream?
) {
    companion object {
        private const val BUFFER_BYTES = 64 * 1024
        private const val MAX_APK_CACHE_BYTES = 4L * 1024L * 1024L * 1024L // 4 GiB for large game APKs/bundles
        private const val MAX_PDF_CACHE_BYTES = 2L * 1024L * 1024L * 1024L // 2 GiB for large technical PDFs
        private const val MIN_INSPECT_HEADROOM_BYTES = 16L * 1024L * 1024L
        private const val MAX_PREVIEW_WIDTH_PX = 720

        fun formatSha256Fingerprint(certBytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
            return digest.joinToString(":") { b -> String.format(Locale.US, "%02X", b.toInt() and 0xFF) }
        }
    }

    suspend fun inspectPdf(
        uri: Uri,
        pageIndex: Int = 0
    ): Result<PdfPreviewReport> = withContext(Dispatchers.IO) {
        var tempFile: File? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        var page: PdfRenderer.Page? = null
        try {
            when (uri.scheme) {
                "file" -> {
                    val f = File(uri.path ?: throw IOException("Invalid PDF file URI."))
                    pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                    renderer = PdfRenderer(pfd)
                }
                "content" -> {
                    val contentPfd = runCatching {
                        context.contentResolver.openFileDescriptor(uri, "r")
                    }.getOrNull()
                    if (contentPfd != null) {
                        val directRenderer = runCatching { PdfRenderer(contentPfd) }.getOrNull()
                        if (directRenderer != null) {
                            pfd = contentPfd
                            renderer = directRenderer
                        } else {
                            // Non-seekable pipe provider (e.g. USB OTG stream): copy to seekable cache file
                            runCatching { contentPfd.close() }
                            tempFile = copyStreamToTempFile(uri, "br_pdf_", ".pdf", MAX_PDF_CACHE_BYTES)
                            pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
                            renderer = PdfRenderer(pfd)
                        }
                    } else {
                        tempFile = copyStreamToTempFile(uri, "br_pdf_", ".pdf", MAX_PDF_CACHE_BYTES)
                        pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        renderer = PdfRenderer(pfd)
                    }
                }
                else -> {
                    tempFile = copyStreamToTempFile(uri, "br_pdf_", ".pdf", MAX_PDF_CACHE_BYTES)
                    pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    renderer = PdfRenderer(pfd)
                }
            }
            val count = renderer.pageCount
            if (count <= 0) {
                return@withContext Result.success(PdfPreviewReport(0, 0, 0, 0, null))
            }
            val safeIndex = pageIndex.coerceIn(0, count - 1)
            page = renderer.openPage(safeIndex)
            val ptW = page.width.coerceAtLeast(1)
            val ptH = page.height.coerceAtLeast(1)
            val scale = (MAX_PREVIEW_WIDTH_PX.toFloat() / ptW.toFloat()).coerceIn(0.25f, 2.0f)
            val bmpW = (ptW * scale).toInt().coerceIn(64, MAX_PREVIEW_WIDTH_PX)
            val bmpH = (ptH * scale).toInt().coerceIn(64, 1280)

            val bitmap = createBitmap(bmpW, bmpH)
            Canvas(bitmap).drawColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

            Result.success(
                PdfPreviewReport(
                    pageCount = count,
                    renderedPageIndex = safeIndex,
                    pageWidthPt = ptW,
                    pageHeightPt = ptH,
                    previewBitmap = bitmap
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { page?.close() }
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            tempFile?.let { runCatching { it.delete() } }
        }
    }

    @Suppress("DEPRECATION")
    suspend fun inspectApk(uri: Uri): Result<ApkPackageReport> = withContext(Dispatchers.IO) {
        var tempApk: File? = null
        try {
            val apkPath: String = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                uri.path ?: throw IOException("Invalid APK path.")
            } else {
                tempApk = copyStreamToTempFile(uri, "br_apk_", ".apk", MAX_APK_CACHE_BYTES)
                tempApk.absolutePath
            }

            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNATURES
            }

            val pkgInfo: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apkPath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageArchiveInfo(apkPath, flags)
            } ?: return@withContext Result.failure(IOException("Unable to parse APK manifest (file may be corrupt or incomplete)."))

            val appInfo = pkgInfo.applicationInfo
            val label = if (appInfo != null) {
                appInfo.sourceDir = apkPath
                appInfo.publicSourceDir = apkPath
                runCatching { pm.getApplicationLabel(appInfo).toString() }.getOrElse { pkgInfo.packageName }
            } else {
                pkgInfo.packageName
            }

            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                pkgInfo.versionCode.toLong()
            }

            val minSdk = appInfo?.minSdkVersion
            val targetSdk = appInfo?.targetSdkVersion
            val permissions = pkgInfo.requestedPermissions?.toList().orEmpty().sorted()

            val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo = pkgInfo.signingInfo
                val sigs = if (signingInfo != null) {
                    if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
                    else signingInfo.signingCertificateHistory
                } else null
                sigs?.firstOrNull()?.toByteArray()
            } else {
                pkgInfo.signatures?.firstOrNull()?.toByteArray()
            }

            val certSha256 = certBytes?.let { formatSha256Fingerprint(it) }

            Result.success(
                ApkPackageReport(
                    appLabel = label,
                    packageName = pkgInfo.packageName,
                    versionName = pkgInfo.versionName ?: "Unknown",
                    versionCode = versionCode,
                    minSdk = minSdk,
                    targetSdk = targetSdk,
                    requestedPermissions = permissions,
                    signingCertSha256 = certSha256
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            tempApk?.let { runCatching { it.delete() } }
        }
    }

    private suspend fun copyStreamToTempFile(uri: Uri, prefix: String, suffix: String, maxBytes: Long): File {
        if (context.cacheDir.usableSpace < MIN_INSPECT_HEADROOM_BYTES) {
            throw IOException("Not enough temporary device storage to inspect this file.")
        }
        val temp = File.createTempFile(prefix, suffix, context.cacheDir)
        try {
            val stream = openTieredStream(uri)
                ?: throw IOException("Unable to open stream for inspection.")
            stream.use { input ->
                FileOutputStream(temp).use { out ->
                    val buf = ByteArray(BUFFER_BYTES)
                    var written = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        written += read
                        if (written > maxBytes) {
                            throw IOException("File exceeds offline inspector size cap (${maxBytes / (1024 * 1024)} MB).")
                        }
                        out.write(buf, 0, read)
                    }
                }
            }
            return temp
        } catch (t: Throwable) {
            runCatching { temp.delete() }
            throw t
        }
    }
}

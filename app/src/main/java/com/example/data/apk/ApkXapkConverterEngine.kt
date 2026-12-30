package com.example.data.apk

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.documentfile.provider.DocumentFile
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.archive.ArchiveExtractionGuard
import com.example.data.archive.ArchiveSecurityException
import com.example.data.archive.ArchiveSecurityViolation
import com.example.data.archive.ArchiveSecurityPolicy
import com.example.data.archive.EntryValidationResult
import com.example.data.storage.StorageSafetyHelpers
import com.example.data.storage.UniversalStorageRouter
import com.example.data.storage.UsbBlockStorageEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

data class XapkSplitEntry(
    val fileName: String,
    val id: String
)

data class XapkManifestInfo(
    val xapkVersion: Int = 2,
    val packageName: String,
    val appName: String,
    val versionCode: Long = 1L,
    val versionName: String = "1.0",
    val minSdkVersion: Int = 24,
    val targetSdkVersion: Int = 34,
    val totalSizeBytes: Long = 0L,
    val splitApks: List<XapkSplitEntry> = emptyList()
)

data class ApkConversionResult(
    val outputName: String,
    val outputFileCount: Int,
    val totalBytesWritten: Long,
    val packageName: String,
    val summary: String
)

/**
 * Pure-Kotlin offline APK <-> XAPK / APKS / APKM converter engine.
 *
 * Works across all 3 BladeRunner storage tiers (`file://`, SAF `content://`, and Direct USB OTG `usb://`)
 * using bounded 64 KiB streaming buffers, strict [ArchiveExtractionGuard] Zip-Slip protection,
 * and atomic/resilient output writes.
 */
class ApkXapkConverterEngine(
    context: Context,
    private val router: UniversalStorageRouter
) {
    private val appContext: Context = context.applicationContext

    /**
     * Packages one or more `.apk` (and optional `.obb`) [FileItem]s into a standards-compliant `.xapk`
     * bundle with `manifest.json` inside [outputDirUri] (supports Internal, SAF, and USB OTG).
     */
    suspend fun convertApksToXapk(
        sourceItems: List<FileItem>,
        outputDirUri: Uri,
        rawOutputName: String? = null,
        onProgress: (TransferProgressState) -> Unit = {}
    ): Result<ApkConversionResult> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val validItems = sourceItems.filter { !it.isDirectory && isApkOrObbName(it.name) }
            if (validItems.isEmpty()) {
                throw IOException("Select at least one .apk file to package into an .xapk bundle.")
            }
            val apkItems = validItems.filter { it.name.lowercase(Locale.US).endsWith(".apk") }
            if (apkItems.isEmpty()) {
                throw IOException("At least one .apk file is required to create an .xapk bundle.")
            }

            val primaryApk = choosePrimaryApk(apkItems)
            val baseStem = (rawOutputName?.takeIf { it.isNotBlank() } ?: primaryApk.name.substringBeforeLast('.'))
                .removeSuffix(".xapk")
                .removeSuffix(".apk")
            val safeXapkName = FileFormatting.sanitizeName(baseStem) + ".xapk"
            val totalInputBytes = validItems.sumOf { it.sizeBytes.coerceAtLeast(0L) }

            val stagingDir = File(appContext.cacheDir, "apk_xapk_${System.nanoTime()}").apply { mkdirs() }
            try {
                // Stage primary APK briefly only if we need PackageManager metadata on non-file URIs
                val primaryLocalFile: File? = if (primaryApk.uri.scheme == "file") {
                    primaryApk.uri.path?.let { File(it) }?.takeIf { it.exists() }
                } else {
                    val tempApk = File(stagingDir, "probe_base.apk")
                    router.openInputStream(primaryApk.uri)?.use { input ->
                        BufferedOutputStream(FileOutputStream(tempApk), BUFFER_SIZE).use { out ->
                            copyWithCancelCheck(input, out)
                        }
                    }
                    tempApk.takeIf { it.exists() && it.length() > 0L }
                }

                val parsedMeta = extractAndroidApkMetadata(primaryLocalFile, primaryApk.name)
                val usedEntryNames = HashSet<String>().apply { add("manifest.json") }
                val plannedEntries = validItems.map { item ->
                    val rawEntryPath = if (item.name.lowercase(Locale.US).endsWith(".obb")) {
                        "Android/obb/${parsedMeta.packageName}/${FileFormatting.sanitizeName(item.name)}"
                    } else {
                        FileFormatting.sanitizeName(item.name)
                    }
                    item to ensureUniqueZipPath(rawEntryPath, usedEntryNames)
                }
                val splitEntries = plannedEntries
                    .filter { (item, _) -> item.name.lowercase(Locale.US).endsWith(".apk") }
                    .mapIndexed { index, (item, uniqueEntryPath) ->
                        val splitId = inferSplitId(
                            fileName = uniqueEntryPath,
                            isPrimary = (item.uriString == primaryApk.uriString),
                            index = index
                        )
                        XapkSplitEntry(fileName = uniqueEntryPath, id = splitId)
                    }
                val manifest = parsedMeta.copy(
                    totalSizeBytes = totalInputBytes,
                    splitApks = splitEntries
                )
                val manifestBytes = buildXapkManifestJson(manifest).toByteArray(Charsets.UTF_8)

                val stagedXapk = File(stagingDir, safeXapkName)
                val startMs = SystemClock.elapsedRealtime()
                var bytesProcessed = 0L

                ZipOutputStream(BufferedOutputStream(FileOutputStream(stagedXapk), BUFFER_SIZE)).use { zos ->
                    // 1. Write manifest.json
                    zos.putNextEntry(ZipEntry("manifest.json"))
                    zos.write(manifestBytes)
                    zos.closeEntry()

                    // 2. Stream every APK and optional OBB into the XAPK archive
                    plannedEntries.forEachIndexed { idx, (item, uniqueEntryPath) ->
                        coroutineContext.ensureActive()
                        zos.putNextEntry(ZipEntry(uniqueEntryPath))
                        val input = router.openInputStream(item.uri)
                            ?: throw IOException("Unable to read \"${item.name}\" for XAPK packaging.")
                        input.use { stream ->
                            val buf = ByteArray(BUFFER_SIZE)
                            var lastEmit = 0L
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = stream.read(buf)
                                if (n <= 0) break
                                zos.write(buf, 0, n)
                                bytesProcessed += n
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastEmit >= 120L) {
                                    lastEmit = now
                                    emitProgress(
                                        onProgress = onProgress,
                                        mode = TransferMode.ZIP_COMPRESS,
                                        fileName = "Packaging ${item.name}",
                                        index = idx + 1,
                                        totalItems = validItems.size,
                                        bytesDone = bytesProcessed,
                                        totalBytes = totalInputBytes.coerceAtLeast(bytesProcessed),
                                        startMs = startMs
                                    )
                                }
                            }
                        }
                        zos.closeEntry()
                    }
                }

                // 3. Commit the finished XAPK bundle into destination tier (file://, SAF, or usb://)
                val finalSize = stagedXapk.length()
                val writtenName = commitStagedFileToDestination(
                    stagedFile = stagedXapk,
                    destDirUri = outputDirUri,
                    targetFileName = safeXapkName,
                    mimeType = "application/octet-stream",
                    onBytesCommitted = { written ->
                        emitProgress(
                            onProgress = onProgress,
                            mode = TransferMode.ZIP_COMPRESS,
                            fileName = "Saving $safeXapkName",
                            index = validItems.size,
                            totalItems = validItems.size,
                            bytesDone = written,
                            totalBytes = finalSize.coerceAtLeast(written),
                            startMs = startMs
                        )
                    }
                )

                emitProgress(
                    onProgress = onProgress,
                    mode = TransferMode.ZIP_COMPRESS,
                    fileName = writtenName,
                    index = validItems.size,
                    totalItems = validItems.size,
                    bytesDone = finalSize,
                    totalBytes = finalSize,
                    startMs = startMs
                )

                ApkConversionResult(
                    outputName = writtenName,
                    outputFileCount = 1,
                    totalBytesWritten = finalSize,
                    packageName = manifest.packageName,
                    summary = "Created $writtenName (${apkItems.size} APK${if (apkItems.size == 1) "" else "s"}, ${FileFormatting.formatFileSize(finalSize)})"
                )
            } finally {
                stagingDir.deleteRecursively()
            }
        }
    }

    /**
     * Converts an `.xapk`, `.apks`, or `.apkm` bundle into standalone `.apk` file(s) inside [outputDirUri].
     * - Single-APK bundle -> extracts directly as `<bundleName>.apk`.
     * - Multi-split APK / OBB bundle -> creates `<bundleName>_APKs/` folder and extracts all APKs + OBBs cleanly.
     */
    suspend fun convertXapkToApks(
        xapkItem: FileItem,
        outputDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit = {}
    ): Result<ApkConversionResult> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val baseStem = FileFormatting.sanitizeName(
                xapkItem.name
                    .substringBeforeLast('.')
                    .ifBlank { "converted_app" }
            )
            val stagingDir = File(appContext.cacheDir, "xapk_to_apk_${System.nanoTime()}").apply { mkdirs() }
            try {
                // Stage source locally if needed so we can perform a 2-pass inspect + safe extract cleanly across USB/SAF
                val sourceZipFile: File = if (xapkItem.uri.scheme == "file" && !xapkItem.uri.path.isNullOrBlank()) {
                    File(xapkItem.uri.path.orEmpty()).takeIf { it.exists() }
                        ?: throw IOException("Source bundle not found: ${xapkItem.name}")
                } else {
                    val tempZip = File(stagingDir, "source_bundle.xapk")
                    val input = router.openInputStream(xapkItem.uri)
                        ?: throw IOException("Unable to open \"${xapkItem.name}\".")
                    input.use { stream ->
                        BufferedOutputStream(FileOutputStream(tempZip), BUFFER_SIZE).use { out ->
                            copyWithCancelCheck(stream, out)
                        }
                    }
                    tempZip
                }

                val extractedDir = File(stagingDir, "extracted").apply { mkdirs() }
                val startMs = SystemClock.elapsedRealtime()
                val localResult = convertLocalXapkToApks(
                    xapkFile = sourceZipFile,
                    outputDir = extractedDir,
                    baseOutputName = baseStem,
                    onBytesExtracted = { done, total, currentName ->
                        emitProgress(
                            onProgress = onProgress,
                            mode = TransferMode.ZIP_EXTRACT,
                            fileName = "Extracting $currentName",
                            index = 1,
                            totalItems = 1,
                            bytesDone = done,
                            totalBytes = total.coerceAtLeast(done),
                            startMs = startMs
                        )
                    }
                )

                // Commit extracted file(s) to target destination tier
                val topChildren = extractedDir.listFiles()?.toList().orEmpty()
                if (topChildren.size == 1 && topChildren.first().isFile) {
                    val singleApk = topChildren.first()
                    val singleSize = singleApk.length()
                    commitStagedFileToDestination(
                        stagedFile = singleApk,
                        destDirUri = outputDirUri,
                        targetFileName = singleApk.name,
                        mimeType = "application/vnd.android.package-archive",
                        onBytesCommitted = { written ->
                            emitProgress(
                                onProgress = onProgress,
                                mode = TransferMode.ZIP_EXTRACT,
                                fileName = "Saving ${singleApk.name}",
                                index = 1,
                                totalItems = 1,
                                bytesDone = written,
                                totalBytes = singleSize.coerceAtLeast(written),
                                startMs = startMs
                            )
                        }
                    )
                } else {
                    val folderName = "${baseStem}_APKs"
                    val targetSubDirUri = createOrResolveSubdirectory(outputDirUri, folderName, uniqueIfExists = true)
                    commitDirectoryRecursive(
                        sourceDir = extractedDir,
                        destDirUri = targetSubDirUri
                    )
                }

                localResult
            } finally {
                stagingDir.deleteRecursively()
            }
        }
    }

    private fun extractAndroidApkMetadata(apkFile: File?, fallbackFileName: String): XapkManifestInfo {
        val fallbackStem = fallbackFileName.substringBeforeLast('.').ifBlank { "app" }
        val fallbackPkg = "com.app.${fallbackStem.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "bundle" }}"
        if (apkFile == null || !apkFile.exists()) {
            return XapkManifestInfo(packageName = fallbackPkg, appName = fallbackStem)
        }
        return runCatching {
            val pm = appContext.packageManager
            val pkgInfo: PackageInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
            }
            if (pkgInfo == null) {
                XapkManifestInfo(packageName = fallbackPkg, appName = fallbackStem)
            } else {
                val appInfo = pkgInfo.applicationInfo
                if (appInfo != null) {
                    appInfo.sourceDir = apkFile.absolutePath
                    appInfo.publicSourceDir = apkFile.absolutePath
                }
                val label = appInfo?.loadLabel(pm)?.toString()?.trim().takeIf { !it.isNullOrBlank() }
                    ?: fallbackStem
                val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pkgInfo.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    pkgInfo.versionCode.toLong()
                }
                val minSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    appInfo?.minSdkVersion ?: 24
                } else 24
                val targetSdk = appInfo?.targetSdkVersion ?: 34
                XapkManifestInfo(
                    packageName = pkgInfo.packageName.ifBlank { fallbackPkg },
                    appName = label,
                    versionCode = vCode.coerceAtLeast(1L),
                    versionName = pkgInfo.versionName?.ifBlank { "1.0" } ?: "1.0",
                    minSdkVersion = minSdk,
                    targetSdkVersion = targetSdk
                )
            }
        }.getOrElse {
            XapkManifestInfo(packageName = fallbackPkg, appName = fallbackStem)
        }
    }

    private suspend fun commitStagedFileToDestination(
        stagedFile: File,
        destDirUri: Uri,
        targetFileName: String,
        mimeType: String,
        onBytesCommitted: (Long) -> Unit = {}
    ): String {
        coroutineContext.ensureActive()
        return when (destDirUri.scheme) {
            "file" -> {
                val destDir = File(destDirUri.path.orEmpty())
                if (!destDir.exists() && !destDir.mkdirs()) {
                    throw IOException("Unable to create destination folder: ${destDir.absolutePath}")
                }
                val destFile = resolveUniqueLocalFile(destDir, targetFileName)
                val destinationWasAbsent = !destFile.exists()
                var destinationVerified = false
                val temp = File(destDir, ".br_conv_${System.nanoTime()}.tmp")
                try {
                    BufferedInputStream(FileInputStream(stagedFile), BUFFER_SIZE).use { input ->
                        FileOutputStream(temp).use { fos ->
                            BufferedOutputStream(fos, BUFFER_SIZE).use { bos ->
                                copyWithCancelCheck(input, bos, onBytesCommitted)
                                bos.flush()
                                fos.fd.sync()
                            }
                        }
                    }
                    if (temp.length() != stagedFile.length()) {
                        throw IOException("Staged APK copy size verification failed.")
                    }
                    if (destFile.exists()) throw IOException("Destination appeared during APK conversion.")
                    if (!temp.renameTo(destFile)) {
                        if (destFile.exists()) throw IOException("Destination appeared during APK conversion.")
                        temp.copyTo(destFile, overwrite = false)
                    }
                    if (destFile.length() != stagedFile.length()) {
                        destFile.delete()
                        throw IOException("Final APK destination size verification failed.")
                    }
                    destinationVerified = true
                    if (temp.exists()) temp.delete()
                    destFile.name
                } catch (t: Throwable) {
                    temp.delete()
                    if (destinationWasAbsent && !destinationVerified && destFile.exists()) destFile.delete()
                    throw t
                }
            }

            UsbBlockStorageEngine.USB_SCHEME -> {
                val uniqueUsbName = resolveUniqueUsbName(destDirUri, targetFileName, isDir = false)
                BufferedInputStream(FileInputStream(stagedFile), BUFFER_SIZE).use { input ->
                    router.usbEngine.writeStreamToUsb(
                        parentDirUri = destDirUri,
                        fileName = uniqueUsbName,
                        inputStream = input,
                        expectedSizeBytes = stagedFile.length(),
                        onBytesWritten = onBytesCommitted
                    )
                }
                uniqueUsbName
            }

            else -> {
                val parentDoc = StorageSafetyHelpers.resolveSafDocument(appContext, destDirUri)
                    ?: throw IOException("Destination SAF folder is no longer accessible.")
                val uniqueName = resolveUniqueSafName(parentDoc, targetFileName)
                val created = parentDoc.createFile(mimeType, uniqueName)
                    ?: throw IOException("Unable to create \"$uniqueName\" in SAF folder.")
                try {
                    StorageSafetyHelpers.openSafOutputStreamSafe(appContext.contentResolver, created.uri).use { handle ->
                        BufferedInputStream(FileInputStream(stagedFile), BUFFER_SIZE).use { input ->
                            val bos = BufferedOutputStream(handle.outputStream, BUFFER_SIZE)
                            copyWithCancelCheck(input, bos, onBytesCommitted)
                            bos.flush()
                            handle.syncAndFlush()
                        }
                    }
                    val reportedLength = created.length()
                    if (reportedLength > 0L && reportedLength != stagedFile.length()) {
                        throw IOException("SAF APK copy size verification failed.")
                    }
                    created.name ?: uniqueName
                } catch (t: Throwable) {
                    runCatching { created.delete() }
                    throw t
                }
            }
        }
    }

    private suspend fun createOrResolveSubdirectory(
        parentUri: Uri,
        folderName: String,
        uniqueIfExists: Boolean = false
    ): Uri {
        val safeName = FileFormatting.sanitizeName(folderName)
        return when (parentUri.scheme) {
            "file" -> {
                val parent = File(parentUri.path.orEmpty())
                val dir = if (uniqueIfExists) resolveUniqueLocalDir(parent, safeName) else File(parent, safeName)
                if (!dir.exists() && !dir.mkdirs()) {
                    throw IOException("Unable to create output folder \"$safeName\".")
                }
                Uri.fromFile(dir)
            }
            UsbBlockStorageEngine.USB_SCHEME -> {
                val parsed = UsbBlockStorageEngine.parseUsbUri(parentUri)
                    ?: throw IOException("Invalid USB destination URI.")
                val existing = router.usbEngine.listFiles(parentUri).getOrDefault(emptyList())
                val targetName = if (uniqueIfExists) {
                    resolveUniqueNameFromSet(safeName, existing.map { it.name }.toSet(), isDir = true)
                } else {
                    safeName
                }
                val alreadyDir = existing.firstOrNull { it.isDirectory && it.name.equals(targetName, ignoreCase = true) }
                if (alreadyDir != null) {
                    alreadyDir.uri
                } else {
                    router.usbEngine.createDirectory(parentUri, targetName)
                    val childPath = if (parsed.path == "/") "/$targetName" else "${parsed.path}/$targetName"
                    UsbBlockStorageEngine.buildUsbUri(parsed.deviceId, parsed.partitionIndex, childPath)
                }
            }
            else -> {
                val parentDoc = StorageSafetyHelpers.resolveSafDocument(appContext, parentUri)
                    ?: throw IOException("Destination SAF folder unavailable.")
                val targetName = if (uniqueIfExists) {
                    var candidate = safeName
                    var idx = 1
                    while (parentDoc.findFile(candidate) != null) {
                        candidate = "$safeName ($idx)"
                        idx++
                    }
                    candidate
                } else {
                    safeName
                }
                val sub = parentDoc.findFile(targetName)?.takeIf { it.isDirectory }
                    ?: parentDoc.createDirectory(targetName)
                    ?: throw IOException("Unable to create \"$targetName\" in SAF folder.")
                sub.uri
            }
        }
    }

    private suspend fun resolveUniqueUsbName(parentUri: Uri, name: String, isDir: Boolean): String {
        val existingNames = router.usbEngine.listFiles(parentUri)
            .getOrDefault(emptyList())
            .map { it.name }
            .toSet()
        return resolveUniqueNameFromSet(name, existingNames, isDir)
    }

    private fun resolveUniqueNameFromSet(name: String, existingNames: Set<String>, isDir: Boolean): String {
        if (existingNames.none { it.equals(name, ignoreCase = true) }) return name
        val stem = if (isDir) name else name.substringBeforeLast('.', name)
        val ext = if (!isDir && name.contains('.')) ".${name.substringAfterLast('.')}" else ""
        var idx = 1
        while (true) {
            val candidate = "$stem ($idx)$ext"
            if (existingNames.none { it.equals(candidate, ignoreCase = true) }) return candidate
            idx++
        }
    }

    private suspend fun commitDirectoryRecursive(sourceDir: File, destDirUri: Uri) {
        val children = sourceDir.listFiles() ?: return
        for (child in children) {
            coroutineContext.ensureActive()
            if (child.isDirectory) {
                val subUri = createOrResolveSubdirectory(destDirUri, child.name, uniqueIfExists = false)
                commitDirectoryRecursive(child, subUri)
            } else {
                val mime = if (child.name.lowercase(Locale.US).endsWith(".apk")) {
                    "application/vnd.android.package-archive"
                } else {
                    "application/octet-stream"
                }
                commitStagedFileToDestination(
                    stagedFile = child,
                    destDirUri = destDirUri,
                    targetFileName = child.name,
                    mimeType = mime
                )
            }
        }
    }

    private suspend fun copyWithCancelCheck(
        input: InputStream,
        output: BufferedOutputStream,
        onBytesCopied: (Long) -> Unit = {}
    ) {
        val buf = ByteArray(BUFFER_SIZE)
        var total = 0L
        var lastEmit = 0L
        while (true) {
            coroutineContext.ensureActive()
            val n = input.read(buf)
            if (n <= 0) break
            output.write(buf, 0, n)
            total += n
            val now = SystemClock.elapsedRealtime()
            if (now - lastEmit >= 120L) {
                lastEmit = now
                onBytesCopied(total)
            }
        }
        onBytesCopied(total)
    }

    private fun resolveUniqueLocalFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isNotEmpty() && name.contains('.')) ".$it" else "" }
        var idx = 1
        while (candidate.exists()) {
            candidate = File(dir, "$stem ($idx)$ext")
            idx++
        }
        return candidate
    }

    private fun resolveUniqueLocalDir(parent: File, name: String): File {
        var candidate = File(parent, name)
        if (!candidate.exists()) return candidate
        var idx = 1
        while (candidate.exists()) {
            candidate = File(parent, "$name ($idx)")
            idx++
        }
        return candidate
    }

    private fun resolveUniqueSafName(parentDoc: DocumentFile, name: String): String {
        if (parentDoc.findFile(name) == null) return name
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isNotEmpty() && name.contains('.')) ".$it" else "" }
        var idx = 1
        while (parentDoc.findFile("$stem ($idx)$ext") != null) {
            idx++
        }
        return "$stem ($idx)$ext"
    }

    private fun emitProgress(
        onProgress: (TransferProgressState) -> Unit,
        mode: TransferMode,
        fileName: String,
        index: Int,
        totalItems: Int,
        bytesDone: Long,
        totalBytes: Long,
        startMs: Long
    ) {
        val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
        val elapsedSec = elapsedMs / 1000.0
        val speedMBps = (bytesDone / (1024.0 * 1024.0)) / elapsedSec
        onProgress(
            TransferProgressState(
                isActive = true,
                mode = mode,
                currentFileName = fileName,
                completedFiles = index,
                totalFiles = totalItems,
                bytesTransferred = bytesDone,
                totalBytes = totalBytes,
                speedMBps = speedMBps,
                elapsedMs = elapsedMs
            )
        )
    }

    companion object {
        private const val BUFFER_SIZE = 65_536

        fun isApkFile(name: String): Boolean =
            name.lowercase(Locale.US).endsWith(".apk")

        fun isXapkBundleFile(name: String): Boolean {
            val lower = name.lowercase(Locale.US)
            return lower.endsWith(".xapk") || lower.endsWith(".apks") || lower.endsWith(".apkm")
        }

        fun isApkOrObbName(name: String): Boolean {
            val lower = name.lowercase(Locale.US)
            return lower.endsWith(".apk") || lower.endsWith(".obb")
        }

        private fun choosePrimaryApk(apks: List<FileItem>): FileItem =
            apks.firstOrNull { it.name.equals("base.apk", ignoreCase = true) }
                ?: apks.firstOrNull { !it.name.lowercase(Locale.US).startsWith("config.") && !it.name.lowercase(Locale.US).startsWith("split_config.") }
                ?: apks.maxByOrNull { it.sizeBytes }
                ?: apks.first()

        private fun inferSplitId(fileName: String, isPrimary: Boolean, index: Int): String {
            if (isPrimary) return "base"
            val stem = fileName.substringBeforeLast('.')
            return stem.ifBlank { "split_$index" }
        }

        private fun ensureUniqueZipPath(path: String, used: MutableSet<String>): String {
            if (used.add(path)) return path
            val stem = path.substringBeforeLast('.', path)
            val ext = path.substringAfterLast('.', "").let { if (it.isNotEmpty() && path.contains('.')) ".$it" else "" }
            var i = 1
            while (true) {
                val next = "${stem}_$i$ext"
                if (used.add(next)) return next
                i++
            }
        }

        /**
         * Pure-Kotlin JSON generator for XAPK v2 `manifest.json` (zero `org.json` dependency).
         */
        fun buildXapkManifestJson(info: XapkManifestInfo): String {
            fun esc(s: String): String = buildString(s.length + 8) {
                for (ch in s) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        else -> append(ch)
                    }
                }
            }
            val splitsJson = info.splitApks.joinToString(",\n    ") { split ->
                """{"file": "${esc(split.fileName)}", "id": "${esc(split.id)}"}"""
            }
            return buildString {
                append("{\n")
                append("  \"xapk_version\": ").append(info.xapkVersion).append(",\n")
                append("  \"package_name\": \"").append(esc(info.packageName)).append("\",\n")
                append("  \"name\": \"").append(esc(info.appName)).append("\",\n")
                append("  \"version_code\": \"").append(info.versionCode).append("\",\n")
                append("  \"version_name\": \"").append(esc(info.versionName)).append("\",\n")
                append("  \"min_sdk_version\": \"").append(info.minSdkVersion).append("\",\n")
                append("  \"target_sdk_version\": \"").append(info.targetSdkVersion).append("\",\n")
                append("  \"total_size\": ").append(info.totalSizeBytes).append(",\n")
                append("  \"split_apks\": [\n")
                if (splitsJson.isNotEmpty()) {
                    append("    ").append(splitsJson).append("\n")
                }
                append("  ]\n")
                append("}\n")
            }
        }

        /**
         * Pure-Kotlin parser for XAPK `manifest.json` (100% JVM-testable).
         */
        fun parseXapkManifestJson(json: String): XapkManifestInfo? {
            if (json.isBlank()) return null
            fun extractString(key: String): String? {
                val regex = Regex("\"$key\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
                return regex.find(json)?.groupValues?.getOrNull(1)
                    ?.replace("\\\"", "\"")
                    ?.replace("\\\\", "\\")
            }
            fun extractLong(key: String): Long? {
                val numRegex = Regex("\"$key\"\\s*:\\s*\"?(\\d+)\"?")
                return numRegex.find(json)?.groupValues?.getOrNull(1)?.toLongOrNull()
            }
            val pkg = extractString("package_name")?.takeIf { it.isNotBlank() } ?: return null
            val name = extractString("name")?.takeIf { it.isNotBlank() } ?: pkg
            val splitRegex = Regex("""\{\s*"file"\s*:\s*"([^"]+)"\s*,\s*"id"\s*:\s*"([^"]+)"\s*\}""")
            val splits = splitRegex.findAll(json).map { m ->
                XapkSplitEntry(fileName = m.groupValues[1], id = m.groupValues[2])
            }.toList()
            return XapkManifestInfo(
                xapkVersion = extractLong("xapk_version")?.toInt() ?: 2,
                packageName = pkg,
                appName = name,
                versionCode = extractLong("version_code") ?: 1L,
                versionName = extractString("version_name") ?: "1.0",
                minSdkVersion = extractLong("min_sdk_version")?.toInt() ?: 24,
                targetSdkVersion = extractLong("target_sdk_version")?.toInt() ?: 34,
                totalSizeBytes = extractLong("total_size") ?: 0L,
                splitApks = splits
            )
        }

        /**
         * Pure-JVM local APK(s) -> XAPK packager (used directly by unit tests and local fast-path).
         */
        fun convertLocalApksToXapk(
            apkFiles: List<File>,
            outputXapkFile: File,
            packageName: String = "com.example.packaged",
            appName: String = outputXapkFile.nameWithoutExtension,
            versionCode: Long = 1L,
            versionName: String = "1.0"
        ): ApkConversionResult {
            val valid = apkFiles.filter { it.exists() && it.isFile && isApkOrObbName(it.name) }
            if (valid.isEmpty()) throw IOException("No valid .apk files provided.")
            val totalSize = valid.sumOf { it.length() }
            val splits = valid.filter { isApkFile(it.name) }.mapIndexed { idx, file ->
                val isPrimary = idx == 0 || file.name.equals("base.apk", ignoreCase = true)
                XapkSplitEntry(fileName = FileFormatting.sanitizeName(file.name), id = inferSplitId(file.name, isPrimary, idx))
            }
            val manifest = XapkManifestInfo(
                packageName = packageName,
                appName = appName,
                versionCode = versionCode,
                versionName = versionName,
                totalSizeBytes = totalSize,
                splitApks = splits
            )
            outputXapkFile.parentFile?.mkdirs()
            val used = HashSet<String>().apply { add("manifest.json") }
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outputXapkFile), BUFFER_SIZE)).use { zos ->
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write(buildXapkManifestJson(manifest).toByteArray(Charsets.UTF_8))
                zos.closeEntry()
                for (file in valid) {
                    val entryPath = if (file.name.lowercase(Locale.US).endsWith(".obb")) {
                        "Android/obb/$packageName/${FileFormatting.sanitizeName(file.name)}"
                    } else {
                        FileFormatting.sanitizeName(file.name)
                    }
                    zos.putNextEntry(ZipEntry(ensureUniqueZipPath(entryPath, used)))
                    BufferedInputStream(FileInputStream(file), BUFFER_SIZE).use { input ->
                        input.copyTo(zos, BUFFER_SIZE)
                    }
                    zos.closeEntry()
                }
            }
            val written = outputXapkFile.length()
            return ApkConversionResult(
                outputName = outputXapkFile.name,
                outputFileCount = 1,
                totalBytesWritten = written,
                packageName = packageName,
                summary = "Created ${outputXapkFile.name} (${splits.size} APK${if (splits.size == 1) "" else "s"})"
            )
        }

        /**
         * Pure-JVM local XAPK / APKS / APKM -> APK(s) extractor with strict Zip-Slip protection.
         */
        fun convertLocalXapkToApks(
            xapkFile: File,
            outputDir: File,
            baseOutputName: String = xapkFile.nameWithoutExtension,
            policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy(),
            onBytesExtracted: (bytesDone: Long, totalBytes: Long, currentName: String) -> Unit = { _, _, _ -> }
        ): ApkConversionResult {
            if (!xapkFile.exists() || !xapkFile.isFile) {
                throw IOException("Source XAPK bundle not found: ${xapkFile.name}")
            }
            if (!outputDir.exists() && !outputDir.mkdirs()) throw IOException("Cannot create XAPK staging folder.")
            if (!outputDir.isDirectory) throw IOException("XAPK staging path is not a directory.")

            // Pass 1: inspect and drain every entry so the security guard sees all decompressed bytes.
            val inspectGuard = ArchiveExtractionGuard(policy)
            var manifestInfo: XapkManifestInfo? = null
            val apkEntryPaths = mutableListOf<String>()
            val obbEntryPaths = mutableListOf<String>()

            ZipInputStream(BufferedInputStream(FileInputStream(xapkFile), BUFFER_SIZE)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    inspectGuard.recordEntryOpened()
                    val validation = inspectGuard.validateEntryPath(entry.name)
                    if (validation is EntryValidationResult.Rejected) {
                        throw ArchiveSecurityException(validation.code, validation.reason)
                    }
                    val safePath = (validation as EntryValidationResult.Safe).normalizedRelativePath
                    val lower = safePath.lowercase(Locale.US)
                    val isManifest = lower == "manifest.json"
                    val manifestBytes = if (isManifest) ByteArrayOutputStream() else null
                    var entryBytes = 0L
                    val buf = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val n = zis.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        entryBytes += n
                        inspectGuard.recordBytesWritten(n, entryBytes, entry.compressedSize)
                        if (manifestBytes != null) {
                            if (entryBytes > 256L * 1024L) {
                                throw IOException("XAPK manifest exceeds the 256 KiB safety limit.")
                            }
                            manifestBytes.write(buf, 0, n)
                        }
                    }
                    if (entry.size >= 0L && entryBytes != entry.size) {
                        throw IOException("XAPK entry size mismatch: ${entry.name}.")
                    }
                    if (isManifest && manifestBytes != null) {
                        manifestInfo = parseXapkManifestJson(manifestBytes.toString(Charsets.UTF_8.name()))
                    } else if (!entry.isDirectory && safePath.isNotEmpty()) {
                        when {
                            lower.endsWith(".apk") -> apkEntryPaths.add(safePath)
                            lower.endsWith(".obb") -> obbEntryPaths.add(safePath)
                        }
                    }
                    zis.closeEntry()
                }
            }

            if (apkEntryPaths.isEmpty()) {
                throw IOException("No .apk files found inside \"${xapkFile.name}\".")
            }

            val isSingleStandaloneApk = apkEntryPaths.size == 1 && obbEntryPaths.isEmpty()
            val extractGuard = ArchiveExtractionGuard(policy)
            val totalHint = xapkFile.length().coerceAtLeast(1L)
            var extractedCount = 0
            var totalBytesWritten = 0L
            val extractedNames = mutableListOf<String>()
            val cleanBase = FileFormatting.sanitizeName(baseOutputName.ifBlank { "converted" })

            // Pass 2: extract only APK/OBB payloads, while still draining and guarding every entry.
            val extractedPaths = mutableSetOf<String>()
            val canonicalOutputRoot = outputDir.canonicalFile
            ZipInputStream(BufferedInputStream(FileInputStream(xapkFile), BUFFER_SIZE)).use { zis ->
                val buf = ByteArray(BUFFER_SIZE)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    extractGuard.recordEntryOpened()
                    val validation = extractGuard.validateEntryPath(entry.name)
                    if (validation is EntryValidationResult.Rejected) {
                        throw ArchiveSecurityException(validation.code, validation.reason)
                    }
                    val safePath = (validation as EntryValidationResult.Safe).normalizedRelativePath
                    val lower = safePath.lowercase(Locale.US)
                    val isPayload = !entry.isDirectory && (lower.endsWith(".apk") || lower.endsWith(".obb"))
                    val destFile = if (isPayload) {
                        val relativeOutput = if (isSingleStandaloneApk && lower.endsWith(".apk")) {
                            "$cleanBase.apk"
                        } else {
                            safePath
                        }
                        val target = File(canonicalOutputRoot, relativeOutput)
                        val canonicalTarget = target.canonicalPath
                        if (canonicalTarget != target.absolutePath ||
                            !canonicalTarget.startsWith(canonicalOutputRoot.path + File.separator)
                        ) {
                            throw ArchiveSecurityException(
                                ArchiveSecurityViolation.PATH_TRAVERSAL,
                                "Blocked path escape or symbolic-link redirection: $safePath"
                            )
                        }
                        val parent = target.parentFile ?: throw IOException("Invalid XAPK output path.")
                        if (!parent.exists() && !parent.mkdirs()) {
                            throw IOException("Cannot create XAPK output directory: ${parent.absolutePath}")
                        }
                        if (!parent.isDirectory) throw IOException("XAPK output parent is not a directory.")
                        if (target.exists()) throw IOException("Duplicate XAPK output path: ${target.name}")
                        if (!extractedPaths.add(canonicalTarget)) {
                            throw IOException("Duplicate XAPK entry path: $safePath")
                        }
                        target
                    } else null

                    var entryBytes = 0L
                    if (destFile != null) {
                        FileOutputStream(destFile).use { fos ->
                            BufferedOutputStream(fos, BUFFER_SIZE).use { out ->
                                while (true) {
                                    val n = zis.read(buf)
                                    if (n < 0) break
                                    if (n == 0) continue
                                    entryBytes += n
                                    extractGuard.recordBytesWritten(n, entryBytes, entry.compressedSize)
                                    out.write(buf, 0, n)
                                    totalBytesWritten += n
                                }
                                out.flush()
                                fos.fd.sync()
                            }
                        }
                        if (entry.size >= 0L && entryBytes != entry.size) {
                            throw IOException("Extracted XAPK entry size mismatch: ${entry.name}.")
                        }
                        extractedCount++
                        extractedNames.add(destFile.name)
                        onBytesExtracted(totalBytesWritten, totalHint, destFile.name)
                    } else {
                        while (true) {
                            val n = zis.read(buf)
                            if (n < 0) break
                            if (n == 0) continue
                            entryBytes += n
                            extractGuard.recordBytesWritten(n, entryBytes, entry.compressedSize)
                        }
                        if (entry.size >= 0L && entryBytes != entry.size) {
                            throw IOException("Inspected XAPK entry size mismatch: ${entry.name}.")
                        }
                    }
                    zis.closeEntry()
                }
            }

            val pkg = manifestInfo?.packageName ?: cleanBase
            val outputLabel = if (isSingleStandaloneApk) {
                extractedNames.firstOrNull() ?: "$cleanBase.apk"
            } else {
                "${cleanBase}_APKs"
            }
            return ApkConversionResult(
                outputName = outputLabel,
                outputFileCount = extractedCount,
                totalBytesWritten = totalBytesWritten,
                packageName = pkg,
                summary = if (isSingleStandaloneApk) {
                    "Converted to $outputLabel (${FileFormatting.formatFileSize(totalBytesWritten)})"
                } else {
                    "Extracted $extractedCount files ($pkg) into $outputLabel"
                }
            )
        }
    }
}

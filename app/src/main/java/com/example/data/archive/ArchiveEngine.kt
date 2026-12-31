package com.example.data.archive

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.documentfile.provider.DocumentFile
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.FileTypeClassification
import com.example.data.FileTypeClassifier
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.storage.OtgVolumeEngine
import com.example.data.storage.TransferPreflightValidator
import com.example.data.storage.UniversalStorageRouter
import com.example.data.storage.UsbBlockStorageEngine
import com.example.data.transfer.ConflictNameGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

data class ArchiveInspectionResult(
    val item: FileItem,
    val classification: FileTypeClassification,
    val format: ArchiveFormat,
    val capabilities: ArchiveCapabilities,
    val entries: List<ArchiveEntryInfo> = emptyList(),
    val requiresPassword: Boolean = false,
    val hasUnsupportedWinZipAes: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Android `file://`, SAF `content://`, and Tier-3 `usb://` facade over the pure-Kotlin archive engines
 * ([ZipArchiveEngine], [TarGzipArchiveEngine]), [FileTypeClassifier], and [ArchiveExtractionGuard].
 */
class ArchiveEngine(
    context: Context,
    private val volumeEngine: OtgVolumeEngine
) {
    private val appContext: Context = context.applicationContext
    private val resolver get() = appContext.contentResolver

    suspend fun classifyFile(item: FileItem): FileTypeClassification = withContext(Dispatchers.IO) {
        if (item.isDirectory) {
            return@withContext FileTypeClassifier.classify(
                fileName = item.name,
                mimeHint = item.mimeType,
                isDirectory = true
            )
        }
        val header = runCatching {
            openInput(item.uri).use { FileTypeClassifier.readHeaderSample(it) }
        }.getOrNull()
        FileTypeClassifier.classify(
            fileName = item.name,
            mimeHint = item.mimeType,
            isDirectory = false,
            headerBytes = header
        )
    }

    /**
     * Inspects an archive via magic-byte header recognition, resolves its honest capability matrix,
     * and lists its internal entries WITHOUT extracting anything to storage.
     */
    suspend fun inspectArchive(
        item: FileItem,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()
    ): ArchiveInspectionResult = withContext(Dispatchers.IO) {
        val classification = classifyFile(item)
        val format = classification.archiveFormat
            ?: ArchiveFormat.fromFileName(item.name)
            ?: ArchiveFormat.ZIP
        val capabilities = ArchiveCapabilityRegistry.capabilitiesFor(format)

        if (!capabilities.canBrowse) {
            return@withContext ArchiveInspectionResult(
                item = item,
                classification = classification,
                format = format,
                capabilities = capabilities,
                entries = emptyList(),
                errorMessage = null
            )
        }

        return@withContext try {
            var requiresPassword = false
            var hasUnsupportedAes = false
            val entries = when (format) {
                ArchiveFormat.ZIP -> {
                    val summary = ZipCryptoEngine.inspectZip(
                        openStream = { openInput(item.uri) },
                        policy = policy
                    )
                    requiresPassword = summary.hasTraditionalPkware
                    hasUnsupportedAes = summary.hasWinZipAes
                    summary.entries
                }
                ArchiveFormat.TAR -> openInput(item.uri).use { input ->
                    TarGzipArchiveEngine.listTarEntries(input, isGzipped = false, policy = policy)
                }
                ArchiveFormat.TAR_GZ -> openInput(item.uri).use { input ->
                    TarGzipArchiveEngine.listTarEntries(input, isGzipped = true, policy = policy)
                }
                ArchiveFormat.GZIP -> {
                    val innerName = deriveSingleGzipOutputName(item.name)
                    listOf(
                        ArchiveEntryInfo(
                            path = innerName,
                            name = innerName,
                            isDirectory = false,
                            uncompressedSizeBytes = item.sizeBytes,
                            compressedSizeBytes = item.sizeBytes,
                            lastModifiedMs = item.lastModifiedMs
                        )
                    )
                }
                else -> emptyList()
            }
            ArchiveInspectionResult(
                item = item,
                classification = classification,
                format = format,
                capabilities = capabilities,
                entries = entries,
                requiresPassword = requiresPassword,
                hasUnsupportedWinZipAes = hasUnsupportedAes
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ArchiveInspectionResult(
                item = item,
                classification = classification,
                format = format,
                capabilities = capabilities,
                entries = emptyList(),
                errorMessage = t.message ?: "Unable to browse archive entries."
            )
        }
    }

    suspend fun testIntegrity(
        item: FileItem,
        format: ArchiveFormat,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()
    ): ArchiveIntegrityReport = withContext(Dispatchers.IO) {
        val caps = ArchiveCapabilityRegistry.capabilitiesFor(format)
        if (!caps.canTestIntegrity) {
            return@withContext ArchiveIntegrityReport(
                format = format,
                isValid = false,
                entriesChecked = 0,
                totalUncompressedBytes = 0L,
                errorMessage = caps.supportNote
            )
        }
        try {
            when (format) {
                ArchiveFormat.ZIP -> openInput(item.uri).use { ZipArchiveEngine.testIntegrity(it, policy) }
                ArchiveFormat.TAR -> openInput(item.uri).use {
                    TarGzipArchiveEngine.testTarIntegrity(it, isGzipped = false, policy = policy)
                }
                ArchiveFormat.TAR_GZ -> openInput(item.uri).use {
                    TarGzipArchiveEngine.testTarIntegrity(it, isGzipped = true, policy = policy)
                }
                ArchiveFormat.GZIP -> openInput(item.uri).use {
                    TarGzipArchiveEngine.testSingleGzipIntegrity(it, policy)
                }
                else -> ArchiveIntegrityReport(
                    format = format,
                    isValid = false,
                    entriesChecked = 0,
                    totalUncompressedBytes = 0L,
                    errorMessage = caps.supportNote
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ArchiveIntegrityReport(
                format = format,
                isValid = false,
                entriesChecked = 0,
                totalUncompressedBytes = 0L,
                errorMessage = t.message ?: "Integrity check failed."
            )
        }
    }

    /**
     * Safely extracts all or [selectedPaths] entries into [destinationDirUri] (supporting both
     * `file://` and SAF `content://` trees) with Zip-Slip & archive-bomb protection and partial-file cleanup.
     */
    suspend fun extractArchive(
        item: FileItem,
        format: ArchiveFormat,
        destinationDirUri: Uri,
        extractIntoSubfolder: Boolean,
        selectedPaths: Set<String>? = null,
        password: CharArray? = null,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy(),
        onProgress: (TransferProgressState) -> Unit
    ): Result<ArchiveExtractionResult> = withContext(Dispatchers.IO) {
        val caps = ArchiveCapabilityRegistry.capabilitiesFor(format)
        if (!caps.canExtract) {
            return@withContext Result.failure(UnsupportedOperationException(caps.supportNote))
        }

        val startMs = SystemClock.elapsedRealtime()
        fun emitProgress(currentName: String, completedFiles: Int, extractedBytes: Long) {
            val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            val mbps = (extractedBytes / (1024.0 * 1024.0)) / (elapsed / 1000.0)
            onProgress(
                TransferProgressState(
                    isActive = true,
                    mode = TransferMode.ZIP_EXTRACT,
                    currentFileName = currentName,
                    completedFiles = completedFiles,
                    totalFiles = selectedPaths?.size ?: completedFiles.coerceAtLeast(1),
                    bytesTransferred = extractedBytes,
                    totalBytes = item.sizeBytes.coerceAtLeast(extractedBytes),
                    speedMBps = mbps,
                    elapsedMs = elapsed
                )
            )
        }

        try {
            val sink = createExtractionSink(destinationDirUri, item.name, extractIntoSubfolder && format != ArchiveFormat.GZIP)

            val result = when (format) {
                ArchiveFormat.ZIP -> {
                    if (password != null && password.isNotEmpty()) {
                        ZipCryptoEngine.extractEncryptedZip(
                            openStream = { openInput(item.uri) },
                            password = password,
                            selectedPaths = selectedPaths,
                            policy = policy,
                            ensureDirectory = { segs -> sink.ensureDirectory(segs) },
                            writeFileEntry = { segs, body -> sink.writeFile(segs, body) },
                            onProgress = { name, files, bytes -> emitProgress(name, files, bytes) }
                        )
                    } else {
                        openInput(item.uri).use { input ->
                            ZipArchiveEngine.extractZip(
                                input = input,
                                selectedPaths = selectedPaths,
                                policy = policy,
                                ensureDirectory = { segs -> sink.ensureDirectory(segs) },
                                writeFileEntry = { segs, body -> sink.writeFile(segs, body) },
                                onProgress = { name, files, bytes -> emitProgress(name, files, bytes) }
                            )
                        }
                    }
                }
                ArchiveFormat.TAR -> openInput(item.uri).use { input ->
                    TarGzipArchiveEngine.extractTar(
                        input = input,
                        isGzipped = false,
                        selectedPaths = selectedPaths,
                        policy = policy,
                        ensureDirectory = { segs -> sink.ensureDirectory(segs) },
                        writeFileEntry = { segs, body -> sink.writeFile(segs, body) },
                        onProgress = { name, files, bytes -> emitProgress(name, files, bytes) }
                    )
                }
                ArchiveFormat.TAR_GZ -> openInput(item.uri).use { input ->
                    TarGzipArchiveEngine.extractTar(
                        input = input,
                        isGzipped = true,
                        selectedPaths = selectedPaths,
                        policy = policy,
                        ensureDirectory = { segs -> sink.ensureDirectory(segs) },
                        writeFileEntry = { segs, body -> sink.writeFile(segs, body) },
                        onProgress = { name, files, bytes -> emitProgress(name, files, bytes) }
                    )
                }
                ArchiveFormat.GZIP -> {
                    val outName = deriveSingleGzipOutputName(item.name)
                    var extractedBytes = 0L
                    sink.writeFile(listOf(outName)) { out ->
                        openInput(item.uri).use { input ->
                            extractedBytes = TarGzipArchiveEngine.extractSingleGzip(
                                input = input,
                                output = out,
                                policy = policy,
                                onProgress = { bytes -> emitProgress(outName, 0, bytes) }
                            )
                        }
                    }
                    ArchiveExtractionResult(
                        extractedFiles = 1,
                        extractedBytes = extractedBytes,
                        skippedUnsafeEntries = 0,
                        targetFolderName = sink.rootFolderLabel
                    )
                }
                else -> throw UnsupportedOperationException(caps.supportNote)
            }

            Result.success(result.copy(targetFolderName = sink.rootFolderLabel))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Creates a `.zip`, `.tar.gz`, or `.tar` archive in [destinationDirUri] from [items]
     * with clean partial-file deletion on failure or cancellation.
     */
    suspend fun createArchive(
        items: List<FileItem>,
        destinationDirUri: Uri,
        archiveRawName: String,
        format: ArchiveFormat,
        compressionLevel: CompressionLevel = CompressionLevel.NORMAL,
        onProgress: (TransferProgressState) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        val caps = ArchiveCapabilityRegistry.capabilitiesFor(format)
        if (!caps.canCreate) {
            return@withContext Result.failure(UnsupportedOperationException(caps.supportNote))
        }
        if (items.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("No files selected to archive."))
        }

        val normalizedName = ensureFormatExtension(archiveRawName, format)
        val sources = mutableListOf<ArchiveSourceItem>()
        var totalBytes = 0L
        var totalFiles = 0
        val visitedDirs = HashSet<String>()

        suspend fun collectRecursive(item: FileItem, prefix: String) {
            ensureActive()
            val relPath = if (prefix.isEmpty()) item.name else "$prefix/${item.name}"
            if (item.isDirectory) {
                if (!visitedDirs.add(item.uri.toString())) return
                sources.add(
                    ArchiveSourceItem(
                        relativePath = relPath,
                        isDirectory = true,
                        sizeBytes = 0L,
                        lastModifiedMs = item.lastModifiedMs
                    )
                )
                val children = volumeEngine.listFiles(item.uri).getOrElse { emptyList() }
                for (child in children) {
                    collectRecursive(child, relPath)
                }
            } else {
                totalBytes = TransferPreflightValidator.saturatedAdd(totalBytes, item.sizeBytes.coerceAtLeast(0L))
                totalFiles++
                sources.add(
                    ArchiveSourceItem(
                        relativePath = relPath,
                        isDirectory = false,
                        sizeBytes = item.sizeBytes.coerceAtLeast(0L),
                        lastModifiedMs = item.lastModifiedMs,
                        openStream = { openInput(item.uri) }
                    )
                )
            }
        }

        for (item in items) {
            collectRecursive(item, "")
        }

        val startMs = SystemClock.elapsedRealtime()
        fun emitProgress(currentName: String, completedFiles: Int, bytesProcessed: Long) {
            val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            val mbps = (bytesProcessed / (1024.0 * 1024.0)) / (elapsed / 1000.0)
            onProgress(
                TransferProgressState(
                    isActive = true,
                    mode = TransferMode.ZIP_COMPRESS,
                    currentFileName = currentName,
                    completedFiles = completedFiles,
                    totalFiles = totalFiles.coerceAtLeast(1),
                    bytesTransferred = bytesProcessed,
                    totalBytes = totalBytes.coerceAtLeast(bytesProcessed),
                    speedMBps = mbps,
                    elapsedMs = elapsed
                )
            )
        }

        val createdTarget = createOutputArchiveFile(destinationDirUri, normalizedName, format.mimeType)
        try {
            createdTarget.openOutput().use { out ->
                when (format) {
                    ArchiveFormat.ZIP -> ZipArchiveEngine.createZip(
                        sources = sources,
                        output = out,
                        compressionLevel = compressionLevel,
                        onProgress = { name, done, bytes -> emitProgress(name, done, bytes) }
                    )
                    ArchiveFormat.TAR -> TarGzipArchiveEngine.createTar(
                        sources = sources,
                        output = out,
                        gzip = false,
                        onProgress = { name, done, bytes -> emitProgress(name, done, bytes) }
                    )
                    ArchiveFormat.TAR_GZ -> TarGzipArchiveEngine.createTar(
                        sources = sources,
                        output = out,
                        gzip = true,
                        onProgress = { name, done, bytes -> emitProgress(name, done, bytes) }
                    )
                    else -> throw UnsupportedOperationException(caps.supportNote)
                }
            }
            createdTarget.commit()
            Result.success(createdTarget.finalName)
        } catch (ce: CancellationException) {
            createdTarget.deletePartial()
            throw ce
        } catch (t: Throwable) {
            createdTarget.deletePartial()
            Result.failure(t)
        }
    }

    private fun openInput(uri: Uri): InputStream {
        val router = volumeEngine as? com.example.data.storage.UniversalStorageRouter
        if (router != null) {
            return router.openInputStream(uri)
                ?: throw IOException("Unable to open input stream for $uri.")
        }
        return if (uri.scheme == "file") {
            val path = uri.path ?: throw IOException("Invalid local file URI.")
            FileInputStream(File(path))
        } else {
            resolver.openInputStream(uri) ?: throw IOException("Unable to open input stream for $uri.")
        }
    }

    private interface ExtractionSink {
        val rootFolderLabel: String
        suspend fun ensureDirectory(segments: List<String>)
        suspend fun writeFile(segments: List<String>, writeBody: suspend (OutputStream) -> Unit)
    }

    private suspend fun createExtractionSink(
        destinationDirUri: Uri,
        archiveName: String,
        createSubfolder: Boolean
    ): ExtractionSink {
        val baseFolderName = stripArchiveExtensions(archiveName)
        return when (destinationDirUri.scheme) {
            "file" -> {
                val destRoot = File(destinationDirUri.path ?: throw IOException("Invalid destination path."))
                if (!destRoot.exists() && !destRoot.mkdirs()) {
                    throw IOException("Destination folder is not writable.")
                }
                val effectiveRoot = if (createSubfolder) {
                    val existing = destRoot.list()?.toSet().orEmpty()
                    val unique = ConflictNameGenerator.generateUniqueName(baseFolderName, existing)
                    File(destRoot, unique).also { it.mkdirs() }
                } else {
                    destRoot
                }
                val canonicalRoot = effectiveRoot.canonicalPath
                object : ExtractionSink {
                    override val rootFolderLabel: String = effectiveRoot.name
                    override suspend fun ensureDirectory(segments: List<String>) {
                        val dir = resolveSafeLocalTarget(effectiveRoot, canonicalRoot, segments)
                        dir.mkdirs()
                    }

                    override suspend fun writeFile(segments: List<String>, writeBody: suspend (OutputStream) -> Unit) {
                        val target = resolveSafeLocalTarget(effectiveRoot, canonicalRoot, segments)
                        target.parentFile?.mkdirs()
                        try {
                            FileOutputStream(target).use { out -> writeBody(out) }
                        } catch (t: Throwable) {
                            runCatching { target.delete() }
                            throw t
                        }
                    }
                }
            }

            UsbBlockStorageEngine.USB_SCHEME -> {
                val usbEngine = (volumeEngine as? UniversalStorageRouter)?.usbEngine
                    ?: throw IOException("Direct USB OTG storage router is unavailable.")
                val effectiveRootUri = if (createSubfolder) {
                    val existing = usbEngine.listDirectoryNames(destinationDirUri)
                    val unique = ConflictNameGenerator.generateUniqueName(baseFolderName, existing)
                    usbEngine.ensureDirectoryPath(destinationDirUri, listOf(unique))
                } else {
                    destinationDirUri
                }
                val label = if (createSubfolder) {
                    UsbBlockStorageEngine.parseUsbUri(effectiveRootUri)?.path?.substringAfterLast('/')?.ifBlank { baseFolderName }
                        ?: baseFolderName
                } else {
                    UsbBlockStorageEngine.parseUsbUri(destinationDirUri)?.path?.substringAfterLast('/')?.ifBlank { "USB Drive" }
                        ?: "USB Drive"
                }
                val dirCache = HashMap<String, Uri>()
                dirCache[""] = effectiveRootUri

                object : ExtractionSink {
                    override val rootFolderLabel: String = label

                    private suspend fun getOrCreateUsbDir(segments: List<String>): Uri {
                        if (segments.isEmpty()) return effectiveRootUri
                        val key = segments.joinToString("/")
                        dirCache[key]?.let { return it }
                        val created = usbEngine.ensureDirectoryPath(effectiveRootUri, segments)
                        dirCache[key] = created
                        return created
                    }

                    override suspend fun ensureDirectory(segments: List<String>) {
                        getOrCreateUsbDir(segments)
                    }

                    override suspend fun writeFile(segments: List<String>, writeBody: suspend (OutputStream) -> Unit) {
                        val parentSegments = if (segments.size > 1) segments.dropLast(1) else emptyList()
                        val fileName = FileFormatting.sanitizeName(segments.last())
                        val parentDirUri = getOrCreateUsbDir(parentSegments)
                        val tempStage = File(appContext.cacheDir, "arc_usb_extract_${System.nanoTime()}.tmp")
                        if (appContext.cacheDir.usableSpace < 32L * 1024L * 1024L) {
                            throw IOException("Low internal cache space — free space on phone storage before extracting to USB OTG.")
                        }
                        try {
                            FileOutputStream(tempStage).use { out -> writeBody(out) }
                            val len = tempStage.length()
                            BufferedInputStream(FileInputStream(tempStage), 262_144).use { input ->
                                usbEngine.writeStreamToUsb(parentDirUri, fileName, input, len)
                            }
                        } finally {
                            runCatching { tempStage.delete() }
                        }
                    }
                }
            }

            else -> {
                val baseDoc = resolveSafDirectory(destinationDirUri)
                    ?: throw IOException("Unable to access SAF destination folder.")
                val effectiveDoc = if (createSubfolder) {
                    val existing = baseDoc.listFiles().mapNotNull { it.name }.toSet()
                    val unique = ConflictNameGenerator.generateUniqueName(baseFolderName, existing)
                    baseDoc.createDirectory(unique)
                        ?: throw IOException("Unable to create extraction folder \"$unique\".")
                } else {
                    baseDoc
                }
                val dirCache = HashMap<String, DocumentFile>()
                dirCache[""] = effectiveDoc
                object : ExtractionSink {
                    override val rootFolderLabel: String = effectiveDoc.name ?: baseFolderName

                    private fun getOrCreateDir(segments: List<String>): DocumentFile {
                        var current = effectiveDoc
                        val keyBuilder = StringBuilder()
                        for (seg in segments) {
                            if (keyBuilder.isNotEmpty()) keyBuilder.append('/')
                            keyBuilder.append(seg)
                            val key = keyBuilder.toString()
                            current = dirCache[key] ?: run {
                                val existing = current.findFile(seg)
                                val nextDir = if (existing != null && existing.isDirectory) {
                                    existing
                                } else {
                                    current.createDirectory(seg)
                                        ?: throw IOException("Failed to create folder \"$seg\" on SAF storage.")
                                }
                                dirCache[key] = nextDir
                                nextDir
                            }
                        }
                        return current
                    }

                    override suspend fun ensureDirectory(segments: List<String>) {
                        getOrCreateDir(segments)
                    }

                    override suspend fun writeFile(segments: List<String>, writeBody: suspend (OutputStream) -> Unit) {
                        val parentSegments = if (segments.size > 1) segments.dropLast(1) else emptyList()
                        val fileName = segments.last()
                        val parentDir = getOrCreateDir(parentSegments)
                        val existingDoc = parentDir.findFile(fileName)?.takeIf { !it.isDirectory }
                        val stagedName = if (existingDoc != null) {
                            ".${fileName}.${System.nanoTime() and 0xFFFF}.br_arc_tmp"
                        } else {
                            fileName
                        }
                        val created = parentDir.createFile("application/octet-stream", stagedName)
                            ?: throw IOException("Unable to create extracted file \"$fileName\".")
                        var deletedOld = false
                        try {
                            val out = resolver.openOutputStream(created.uri, "wt")
                                ?: throw IOException("Unable to open output stream for \"$fileName\".")
                            out.use { writeBody(it) }
                            if (existingDoc != null) {
                                if (!existingDoc.delete()) {
                                    throw IOException("Unable to replace existing \"$fileName\" on SAF volume.")
                                }
                                deletedOld = true
                                if (!created.renameTo(fileName)) {
                                    throw IOException(
                                        "Extracted \"$fileName\" but SAF rename failed; output preserved as \"$stagedName\"."
                                    )
                                }
                            }
                        } catch (t: Throwable) {
                            if (!deletedOld) {
                                runCatching { created.delete() }
                            }
                            throw t
                        }
                    }
                }
            }
        }
    }

    private fun resolveSafeLocalTarget(root: File, canonicalRoot: String, segments: List<String>): File {
        var current = root
        for (seg in segments) {
            current = File(current, seg)
        }
        val canonicalTarget = current.canonicalPath
        if (canonicalTarget != canonicalRoot && !canonicalTarget.startsWith("$canonicalRoot${File.separator}")) {
            throw ArchiveSecurityException(
                ArchiveSecurityViolation.PATH_TRAVERSAL,
                "Blocked local path traversal target: $canonicalTarget"
            )
        }
        return current
    }

    private data class OutputArchiveHandle(
        val finalName: String,
        val openOutput: () -> OutputStream,
        val commit: suspend () -> Unit = {},
        val deletePartial: () -> Unit
    )

    private suspend fun createOutputArchiveFile(
        destinationDirUri: Uri,
        desiredName: String,
        mimeType: String
    ): OutputArchiveHandle {
        return when (destinationDirUri.scheme) {
            "file" -> {
                val dir = File(destinationDirUri.path ?: throw IOException("Invalid destination path."))
                if (!dir.exists() && !dir.mkdirs()) throw IOException("Cannot write to destination directory.")
                val existing = dir.list()?.toSet().orEmpty()
                val unique = ConflictNameGenerator.generateUniqueName(desiredName, existing)
                val file = File(dir, unique)
                OutputArchiveHandle(
                    finalName = unique,
                    openOutput = { FileOutputStream(file) },
                    deletePartial = { runCatching { if (file.exists()) file.delete() } }
                )
            }

            UsbBlockStorageEngine.USB_SCHEME -> {
                val usbEngine = (volumeEngine as? UniversalStorageRouter)?.usbEngine
                    ?: throw IOException("Direct USB OTG storage router is unavailable.")
                val existing = usbEngine.listDirectoryNames(destinationDirUri)
                val unique = ConflictNameGenerator.generateUniqueName(desiredName, existing)
                if (appContext.cacheDir.usableSpace < 32L * 1024L * 1024L) {
                    throw IOException("Low internal cache space — free space on phone storage before creating an archive on USB OTG.")
                }
                val tempStage = File(appContext.cacheDir, "arc_usb_create_${System.nanoTime()}.tmp")
                OutputArchiveHandle(
                    finalName = unique,
                    openOutput = { FileOutputStream(tempStage) },
                    commit = {
                        try {
                            val len = tempStage.length()
                            BufferedInputStream(FileInputStream(tempStage), 262_144).use { input ->
                                usbEngine.writeStreamToUsb(destinationDirUri, unique, input, len)
                            }
                        } finally {
                            runCatching { tempStage.delete() }
                        }
                    },
                    deletePartial = { runCatching { tempStage.delete() } }
                )
            }

            else -> {
                val parent = resolveSafDirectory(destinationDirUri)
                    ?: throw IOException("Unable to open SAF destination folder.")
                val existing = parent.listFiles().mapNotNull { it.name }.toSet()
                val unique = ConflictNameGenerator.generateUniqueName(desiredName, existing)
                val created = parent.createFile(mimeType, unique)
                    ?: throw IOException("Unable to create archive \"$unique\" on SAF storage.")
                OutputArchiveHandle(
                    finalName = created.name ?: unique,
                    openOutput = {
                        resolver.openOutputStream(created.uri, "wt")
                            ?: throw IOException("Unable to write to \"$unique\".")
                    },
                    deletePartial = { runCatching { created.delete() } }
                )
            }
        }
    }

    private fun resolveSafDirectory(uri: Uri): DocumentFile? {
        return DocumentFile.fromTreeUri(appContext, uri) ?: DocumentFile.fromSingleUri(appContext, uri)
    }

    companion object {
        fun ensureFormatExtension(rawName: String, format: ArchiveFormat): String {
            val cleanedBase = stripArchiveExtensions(FileFormatting.sanitizeName(rawName, "archive"))
            return "$cleanedBase${format.primaryExtension}"
        }

        fun stripArchiveExtensions(fileName: String): String {
            val lower = fileName.lowercase(Locale.ROOT)
            val matched = listOf(".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".tgz", ".tbz2", ".txz", ".zip", ".tar", ".gz", ".7z", ".rar", ".bz2", ".xz", ".zst")
                .firstOrNull { lower.endsWith(it) }
            return if (matched != null && fileName.length > matched.length) {
                fileName.dropLast(matched.length)
            } else {
                fileName.substringBeforeLast('.', fileName).ifBlank { "extracted" }
            }
        }

        fun deriveSingleGzipOutputName(fileName: String): String {
            return if (fileName.lowercase(Locale.ROOT).endsWith(".gz") && fileName.length > 3) {
                fileName.dropLast(3)
            } else {
                "${fileName}.out"
            }
        }
    }
}

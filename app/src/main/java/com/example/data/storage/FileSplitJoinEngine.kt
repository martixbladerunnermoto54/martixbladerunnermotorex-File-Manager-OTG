package com.example.data.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.example.data.FileItem
import com.example.data.transfer.ConflictNameGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class SplitPartInfo(
    val baseFileName: String,
    val partNumber: Int
)

enum class SplitChunkPreset(val label: String, val bytes: Long) {
    MB_10("10 MB", 10L * 1024L * 1024L),
    MB_100("100 MB", 100L * 1024L * 1024L),
    MB_500("500 MB", 500L * 1024L * 1024L),
    GB_2("2 GB", 2L * 1024L * 1024L * 1024L),
    FAT32_SAFE("3.9 GB (FAT32-Safe)", 3_900L * 1024L * 1024L)
}

/**
 * Pure-Kotlin streaming File Split & Join core (ideal for splitting >4 GB files for FAT32 USB drives).
 */
object FileSplitJoinCore {

    private const val BUFFER_BYTES = 65_536
    private val PART_REGEX = Regex("^(.+)\\.part(\\d{3,4})$", RegexOption.IGNORE_CASE)

    fun calculatePartCount(fileSizeBytes: Long, chunkSizeBytes: Long): Int {
        if (fileSizeBytes <= 0L || chunkSizeBytes <= 0L) return 0
        val quotient = fileSizeBytes / chunkSizeBytes
        val remainder = fileSizeBytes % chunkSizeBytes
        val totalParts = quotient + if (remainder > 0L) 1L else 0L
        return totalParts.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun partFileName(originalName: String, partNumber1Based: Int): String =
        String.format(Locale.US, "%s.part%03d", originalName, partNumber1Based)

    fun parsePartName(fileName: String): SplitPartInfo? {
        val match = PART_REGEX.matchEntire(fileName.trim()) ?: return null
        val base = match.groupValues[1]
        val num = match.groupValues[2].toIntOrNull() ?: return null
        return if (base.isNotEmpty() && num >= 1) SplitPartInfo(base, num) else null
    }

    suspend fun splitStream(
        input: InputStream,
        chunkSizeBytes: Long,
        openPartOutput: suspend (partIndex1Based: Int) -> OutputStream,
        onProgress: (partIndex: Int, totalBytesWritten: Long) -> Unit = { _, _ -> }
    ): Int {
        require(chunkSizeBytes > 0L) { "Chunk size must be positive." }
        val buffer = ByteArray(BUFFER_BYTES)
        var partIndex = 0
        var totalWritten = 0L

        BufferedInputStream(input, BUFFER_BYTES).use { bis ->
            var pendingFirstRead = bis.read(buffer, 0, minOf(buffer.size.toLong(), chunkSizeBytes).toInt())
            while (pendingFirstRead > 0) {
                coroutineContext.ensureActive()
                partIndex++
                var partRemaining = chunkSizeBytes
                BufferedOutputStream(openPartOutput(partIndex), BUFFER_BYTES).use { bos ->
                    bos.write(buffer, 0, pendingFirstRead)
                    partRemaining -= pendingFirstRead
                    totalWritten += pendingFirstRead
                    onProgress(partIndex, totalWritten)

                    while (partRemaining > 0L) {
                        coroutineContext.ensureActive()
                        val toRead = minOf(buffer.size.toLong(), partRemaining).toInt()
                        val n = bis.read(buffer, 0, toRead)
                        if (n <= 0) {
                            pendingFirstRead = -1
                            break
                        }
                        bos.write(buffer, 0, n)
                        partRemaining -= n
                        totalWritten += n
                        onProgress(partIndex, totalWritten)
                    }
                    bos.flush()
                }
                if (pendingFirstRead > 0) {
                    pendingFirstRead = bis.read(buffer, 0, minOf(buffer.size.toLong(), chunkSizeBytes).toInt())
                }
            }
        }
        return partIndex
    }

    suspend fun joinStreams(
        partStreams: List<() -> InputStream>,
        output: OutputStream,
        onProgress: (partIndex: Int, totalBytesWritten: Long) -> Unit = { _, _ -> }
    ): Long {
        val buffer = ByteArray(BUFFER_BYTES)
        var totalWritten = 0L
        BufferedOutputStream(output, BUFFER_BYTES).use { bos ->
            partStreams.forEachIndexed { idx, opener ->
                coroutineContext.ensureActive()
                BufferedInputStream(opener(), BUFFER_BYTES).use { bis ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = bis.read(buffer)
                        if (n <= 0) break
                        bos.write(buffer, 0, n)
                        totalWritten += n
                        onProgress(idx + 1, totalWritten)
                    }
                }
            }
            bos.flush()
        }
        return totalWritten
    }
}

/**
 * Android `file://`, SAF `content://`, and Tier-3 `usb://` File Split & Join engine with automatic partial cleanup.
 */
class FileSplitJoinEngine(
    context: Context,
    private val openCustomInputStream: ((Uri) -> InputStream?)? = null,
    private val usbBlockEngine: UsbBlockStorageEngine? = null
) {
    private val appContext: Context = context.applicationContext
    private val resolver get() = appContext.contentResolver

    suspend fun splitFile(
        source: FileItem,
        destinationDirUri: Uri,
        chunkSizeBytes: Long,
        onProgress: (partIndex: Int, bytesWritten: Long) -> Unit = { _, _ -> }
    ): Result<Int> = withContext(Dispatchers.IO) {
        val createdCleanups = mutableListOf<suspend () -> Unit>()
        val createdCommits = mutableListOf<suspend () -> Unit>()
        try {
            val existingNamesCache = loadExistingNames(destinationDirUri).toMutableSet()
            val parts = openInput(source.uri).use { input ->
                FileSplitJoinCore.splitStream(
                    input = input,
                    chunkSizeBytes = chunkSizeBytes,
                    openPartOutput = { partIndex ->
                        val partName = FileSplitJoinCore.partFileName(source.name, partIndex)
                        val handle = createOutputFile(destinationDirUri, partName, existingNamesCache)
                        existingNamesCache.add(handle.finalName)
                        createdCleanups.add(handle.delete)
                        createdCommits.add(handle.commit)
                        handle.openOutput()
                    },
                    onProgress = onProgress
                )
            }
            for (commitFn in createdCommits) {
                commitFn()
            }
            Result.success(parts)
        } catch (ce: CancellationException) {
            createdCleanups.forEach { runCatching { it() } }
            throw ce
        } catch (t: Throwable) {
            createdCleanups.forEach { runCatching { it() } }
            Result.failure(t)
        }
    }

    suspend fun joinParts(
        orderedParts: List<FileItem>,
        outputFileName: String,
        destinationDirUri: Uri,
        onProgress: (partIndex: Int, bytesWritten: Long) -> Unit = { _, _ -> }
    ): Result<String> = withContext(Dispatchers.IO) {
        if (orderedParts.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("No split parts found to join."))
        }
        val handle = createOutputFile(destinationDirUri, outputFileName)
        try {
            handle.openOutput().use { out ->
                FileSplitJoinCore.joinStreams(
                    partStreams = orderedParts.map { part -> { openInput(part.uri) } },
                    output = out,
                    onProgress = onProgress
                )
            }
            handle.commit()
            Result.success(handle.finalName)
        } catch (ce: CancellationException) {
            runCatching { handle.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { handle.delete() }
            Result.failure(t)
        }
    }

    private fun openInput(uri: Uri): InputStream {
        openCustomInputStream?.invoke(uri)?.let { return it }
        return if (uri.scheme == "file") {
            FileInputStream(File(uri.path ?: throw IOException("Invalid file URI.")))
        } else {
            resolver.openInputStream(uri) ?: throw IOException("Unable to read source stream.")
        }
    }

    private data class OutputHandle(
        val finalName: String,
        val openOutput: () -> OutputStream,
        val commit: suspend () -> Unit = {},
        val delete: suspend () -> Unit
    )

    private suspend fun loadExistingNames(destinationDirUri: Uri): Set<String> {
        return when (destinationDirUri.scheme) {
            "file" -> {
                val dir = File(destinationDirUri.path ?: return emptySet())
                dir.list()?.toSet().orEmpty()
            }
            UsbBlockStorageEngine.USB_SCHEME -> {
                usbBlockEngine?.listDirectoryNames(destinationDirUri).orEmpty()
            }
            else -> {
                val dir = DocumentFile.fromTreeUri(appContext, destinationDirUri)
                    ?: DocumentFile.fromSingleUri(appContext, destinationDirUri)
                    ?: return emptySet()
                dir.listFiles().mapNotNull { it.name }.toSet()
            }
        }
    }

    private suspend fun createOutputFile(
        destinationDirUri: Uri,
        desiredName: String,
        cachedExistingNames: Set<String>? = null
    ): OutputHandle {
        return when (destinationDirUri.scheme) {
            "file" -> {
                val dir = File(destinationDirUri.path ?: throw IOException("Invalid destination path."))
                if (!dir.exists() && !dir.mkdirs()) throw IOException("Destination folder is not writable.")
                val existing = cachedExistingNames ?: dir.list()?.toSet().orEmpty()
                val unique = ConflictNameGenerator.generateUniqueName(desiredName, existing)
                val file = File(dir, unique)
                OutputHandle(
                    finalName = unique,
                    openOutput = { FileOutputStream(file) },
                    delete = { if (file.exists()) file.delete() }
                )
            }
            UsbBlockStorageEngine.USB_SCHEME -> {
                val usb = usbBlockEngine
                    ?: throw IOException("Direct USB OTG storage engine is unavailable for split/join output.")
                val existing = cachedExistingNames ?: usb.listDirectoryNames(destinationDirUri)
                val unique = ConflictNameGenerator.generateUniqueName(desiredName, existing)
                val tempStage = File(appContext.cacheDir, "split_usb_${System.nanoTime()}.tmp")
                OutputHandle(
                    finalName = unique,
                    openOutput = { FileOutputStream(tempStage) },
                    commit = {
                        try {
                            val len = tempStage.length()
                            BufferedInputStream(FileInputStream(tempStage), 65_536).use { input ->
                                usb.writeStreamToUsb(destinationDirUri, unique, input, len)
                            }
                        } finally {
                            runCatching { tempStage.delete() }
                        }
                    },
                    delete = {
                        runCatching { tempStage.delete() }
                        runCatching { usb.deleteEntryAt(destinationDirUri, unique) }
                    }
                )
            }
            else -> {
                val dir = DocumentFile.fromTreeUri(appContext, destinationDirUri)
                    ?: DocumentFile.fromSingleUri(appContext, destinationDirUri)
                    ?: throw IOException("Unable to access SAF destination folder.")
                val existing = cachedExistingNames ?: dir.listFiles().mapNotNull { it.name }.toSet()
                val unique = ConflictNameGenerator.generateUniqueName(desiredName, existing)
                val created = dir.createFile("application/octet-stream", unique)
                    ?: throw IOException("Unable to create \"$unique\" on SAF storage.")
                OutputHandle(
                    finalName = created.name ?: unique,
                    openOutput = {
                        resolver.openOutputStream(created.uri, "wt")
                            ?: throw IOException("Unable to open write stream for \"$unique\".")
                    },
                    delete = { created.delete() }
                )
            }
        }
    }
}

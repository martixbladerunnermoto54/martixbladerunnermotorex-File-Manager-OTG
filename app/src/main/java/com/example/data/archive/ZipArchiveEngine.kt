package com.example.data.archive

import kotlinx.coroutines.ensureActive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/**
 * Pure-Kotlin input descriptor for archive creation (decoupled from Android Uri/DocumentFile).
 */
data class ArchiveSourceItem(
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val openStream: (() -> InputStream)? = null
)

/**
 * Pure-Kotlin ZIP / ZIP64 archive engine using standard JDK `java.util.zip` streams
 * with bounded 64 KB buffers, Zip-Slip & archive-bomb protection, selective extraction,
 * compression-level selection, and CRC-32 / DEFLATE integrity testing.
 */
object ZipArchiveEngine {

    private const val BUFFER_BYTES = 65_536

    /**
     * Lists entries inside a ZIP archive WITHOUT extracting any files to storage.
     */
    suspend fun listEntries(
        input: InputStream,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()
    ): List<ArchiveEntryInfo> {
        val guard = ArchiveExtractionGuard(policy)
        val entries = mutableListOf<ArchiveEntryInfo>()

        ZipInputStream(BufferedInputStream(input, BUFFER_BYTES)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                coroutineContext.ensureActive()
                guard.recordEntryOpened()
                val rawName = entry.name.orEmpty()
                val normalized = rawName.replace('\\', '/').trimEnd('/')
                val displayName = normalized.substringAfterLast('/', normalized)
                entries.add(
                    ArchiveEntryInfo(
                        path = rawName.replace('\\', '/'),
                        name = displayName.ifBlank { rawName },
                        isDirectory = entry.isDirectory || rawName.endsWith("/"),
                        uncompressedSizeBytes = entry.size.coerceAtLeast(0L),
                        compressedSizeBytes = entry.compressedSize.coerceAtLeast(0L),
                        lastModifiedMs = entry.time.coerceAtLeast(0L),
                        crc32 = if (entry.crc >= 0L) entry.crc else null
                    )
                )
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return entries
    }

    /**
     * Verifies ZIP archive integrity by streaming every entry through `ZipInputStream`
     * (which checks DEFLATE streams and CRC-32 checksums) and validating security bounds.
     */
    suspend fun testIntegrity(
        input: InputStream,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()
    ): ArchiveIntegrityReport {
        val guard = ArchiveExtractionGuard(policy)
        val warnings = mutableListOf<String>()
        val buffer = ByteArray(BUFFER_BYTES)
        var entriesChecked = 0
        var totalUncompressed = 0L

        return try {
            ZipInputStream(BufferedInputStream(input, BUFFER_BYTES)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    coroutineContext.ensureActive()
                    guard.recordEntryOpened()
                    val validation = guard.validateEntryPath(entry.name.orEmpty())
                    if (validation is EntryValidationResult.Rejected) {
                        warnings.add(validation.reason)
                    }
                    var entryBytes = 0L
                    if (!entry.isDirectory) {
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = zis.read(buffer)
                            if (read <= 0) break
                            entryBytes += read
                            totalUncompressed += read
                            guard.recordBytesWritten(
                                chunkBytes = read,
                                entryExtractedSoFar = entryBytes,
                                entryCompressedSize = entry.compressedSize
                            )
                        }
                    }
                    entriesChecked++
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            ArchiveIntegrityReport(
                format = ArchiveFormat.ZIP,
                isValid = true,
                entriesChecked = entriesChecked,
                totalUncompressedBytes = totalUncompressed,
                warnings = warnings
            )
        } catch (se: ArchiveSecurityException) {
            ArchiveIntegrityReport(
                format = ArchiveFormat.ZIP,
                isValid = false,
                entriesChecked = entriesChecked,
                totalUncompressedBytes = totalUncompressed,
                warnings = warnings,
                errorMessage = se.message
            )
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            val encryptedHint = if (t.message?.contains("encrypted", ignoreCase = true) == true) {
                "Archive appears password-encrypted (encrypted ZIP extraction is not supported)."
            } else {
                t.message ?: "ZIP archive is corrupted or truncated."
            }
            ArchiveIntegrityReport(
                format = ArchiveFormat.ZIP,
                isValid = false,
                entriesChecked = entriesChecked,
                totalUncompressedBytes = totalUncompressed,
                warnings = warnings,
                errorMessage = encryptedHint
            )
        }
    }

    /**
     * Streams source items into a ZIP/ZIP64 archive with configurable [CompressionLevel].
     */
    suspend fun createZip(
        sources: List<ArchiveSourceItem>,
        output: OutputStream,
        compressionLevel: CompressionLevel = CompressionLevel.NORMAL,
        onProgress: (currentName: String, completedFiles: Int, bytesProcessed: Long) -> Unit = { _, _, _ -> }
    ): Int {
        val buffer = ByteArray(BUFFER_BYTES)
        var completedFiles = 0
        var bytesProcessed = 0L

        ZipOutputStream(BufferedOutputStream(output, BUFFER_BYTES)).use { zos ->
            zos.setLevel(compressionLevel.deflateLevel)

            for (src in sources) {
                coroutineContext.ensureActive()
                val cleanPath = src.relativePath.replace('\\', '/').trimStart('/')
                if (cleanPath.isEmpty()) continue

                if (src.isDirectory) {
                    val dirEntry = ZipEntry(if (cleanPath.endsWith("/")) cleanPath else "$cleanPath/").apply {
                        if (src.lastModifiedMs > 0L) time = src.lastModifiedMs
                    }
                    zos.putNextEntry(dirEntry)
                    zos.closeEntry()
                    continue
                }

                val displayName = cleanPath.substringAfterLast('/')
                onProgress(displayName, completedFiles, bytesProcessed)
                val entry = ZipEntry(cleanPath).apply {
                    if (src.lastModifiedMs > 0L) time = src.lastModifiedMs
                }
                zos.putNextEntry(entry)
                val inStream = src.openStream?.invoke()
                    ?: throw IllegalStateException("Missing input stream for \"$cleanPath\".")
                BufferedInputStream(inStream, BUFFER_BYTES).use { bis ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = bis.read(buffer)
                        if (read <= 0) break
                        zos.write(buffer, 0, read)
                        bytesProcessed += read
                        onProgress(displayName, completedFiles, bytesProcessed)
                    }
                }
                zos.closeEntry()
                completedFiles++
                onProgress(displayName, completedFiles, bytesProcessed)
            }
            zos.finish()
        }
        return completedFiles
    }

    /**
     * Extracts all or selected entries from a ZIP stream with strict [ArchiveExtractionGuard] enforcement.
     */
    suspend fun extractZip(
        input: InputStream,
        selectedPaths: Set<String>? = null,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy(),
        ensureDirectory: suspend (segments: List<String>) -> Unit,
        writeFileEntry: suspend (
            segments: List<String>,
            writeBody: suspend (OutputStream) -> Unit
        ) -> Unit,
        onProgress: (currentName: String, extractedFiles: Int, extractedBytes: Long) -> Unit = { _, _, _ -> }
    ): ArchiveExtractionResult {
        val guard = ArchiveExtractionGuard(policy)
        val buffer = ByteArray(BUFFER_BYTES)
        val normalizedSelection = selectedPaths?.map { it.replace('\\', '/').trimEnd('/') }?.toSet()
        var extractedFiles = 0

        ZipInputStream(BufferedInputStream(input, BUFFER_BYTES)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                coroutineContext.ensureActive()
                guard.recordEntryOpened()
                val rawNormalized = entry.name.orEmpty().replace('\\', '/').trimEnd('/')
                val matchesSelection = normalizedSelection == null ||
                    rawNormalized in normalizedSelection ||
                    normalizedSelection.any { sel -> rawNormalized.startsWith("$sel/") }

                if (matchesSelection) {
                    when (val validation = guard.validateEntryPath(entry.name.orEmpty())) {
                        is EntryValidationResult.Rejected -> {
                            // Strictly skip unsafe entry (Zip-Slip / traversal / drive prefix / depth)
                        }
                        is EntryValidationResult.Safe -> {
                            if (validation.segments.isNotEmpty()) {
                                if (entry.isDirectory || entry.name.endsWith("/")) {
                                    ensureDirectory(validation.segments)
                                } else {
                                    val compressedHint = entry.compressedSize
                                    val fileName = validation.segments.last()
                                    onProgress(fileName, extractedFiles, guard.totalExtractedBytes)
                                    writeFileEntry(validation.segments) { out ->
                                        var entryBytes = 0L
                                        BufferedOutputStream(out, BUFFER_BYTES).use { bos ->
                                            while (true) {
                                                coroutineContext.ensureActive()
                                                val read = zis.read(buffer)
                                                if (read <= 0) break
                                                entryBytes += read
                                                guard.recordBytesWritten(read, entryBytes, compressedHint)
                                                bos.write(buffer, 0, read)
                                                onProgress(fileName, extractedFiles, guard.totalExtractedBytes)
                                            }
                                            bos.flush()
                                        }
                                    }
                                    extractedFiles++
                                    onProgress(fileName, extractedFiles, guard.totalExtractedBytes)
                                }
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        return ArchiveExtractionResult(
            extractedFiles = extractedFiles,
            extractedBytes = guard.totalExtractedBytes,
            skippedUnsafeEntries = guard.rejectedEntries,
            targetFolderName = ""
        )
    }
}

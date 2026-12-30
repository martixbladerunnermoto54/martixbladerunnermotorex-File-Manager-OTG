package com.example.data.archive

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.zip.Zip64Mode
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale

enum class ArchiveFormat(val ext: String, val label: String, val supported: Boolean = true) {
    ZIP("zip", "ZIP (Standard)"),
    ZIP64("zip", "ZIP64 (>4 GiB)"),
    TAR("tar", "TAR (Uncompressed)"),
    TAR_GZ("tar.gz", "TAR.GZ (Gzipped Tar)"),
    BZIP2("tar.bz2", "TAR.BZ2 (BZip2 Tar)")
}

enum class ConflictResolution(val label: String) {
    RENAME("Keep Both (Rename)"),
    SKIP("Skip Existing"),
    OVERWRITE("Overwrite")
}

data class SmartArchiveSettings(
    val smartReplacementEnabled: Boolean = true,
    val replaceExistingArchiveAfterCompress: Boolean = true,
    val deleteOriginalArchiveAfterExtract: Boolean = false,
    val preserveOriginalFiles: Boolean = true
)

/**
 * Multi-format pure-Java archive engine powered by Apache Commons Compress 1.27.1.
 * Genuinely supports ZIP, ZIP64, TAR, TAR.GZ, GZIP, and TAR.BZ2 with zero native `.so` libraries.
 * (7z, RAR, and XZ are intentionally NOT exposed as writable formats without audited codecs.)
 */
object MultiFormatArchiveEngine {
    private const val BUF_SIZE = 131_072

    fun detectFormat(fileName: String): ArchiveFormat? {
        val lower = fileName.lowercase(Locale.US)
        return when {
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> ArchiveFormat.TAR_GZ
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") -> ArchiveFormat.BZIP2
            lower.endsWith(".tar") -> ArchiveFormat.TAR
            lower.endsWith(".zip") || lower.endsWith(".zipx") -> ArchiveFormat.ZIP
            else -> null
        }
    }

    fun unsupportedFormatNote(fileName: String): String? {
        val lower = fileName.lowercase(Locale.US)
        return when {
            lower.endsWith(".7z") -> "7Z requires an external codec not bundled in this pure-Java build."
            lower.endsWith(".rar") -> "RAR extraction requires a separate proprietary/native codec not bundled here."
            lower.endsWith(".xz") || lower.endsWith(".tar.xz") -> "XZ requires org.tukaani:xz which is not bundled in this build."
            else -> null
        }
    }

    fun compress(
        sources: List<File>,
        outputFile: File,
        format: ArchiveFormat,
        level: ZipCompressionLevel = ZipCompressionLevel.BALANCED,
        smartSettings: SmartArchiveSettings = SmartArchiveSettings(),
        onProgress: (doneBytes: Long, totalBytes: Long, name: String) -> Unit = { _, _, _ -> }
    ): ArchiveOperationResult {
        val validSources = sources.filter { it.exists() }.distinctBy { it.canonicalPath }
        if (validSources.isEmpty()) throw IOException("No valid files or folders selected.")
        val parentDir = outputFile.parentFile ?: throw IOException("Invalid output folder.")
        parentDir.mkdirs()

        val outputCanonical = outputFile.canonicalPath
        val packedFiles = mutableListOf<Pair<File, String>>()
        for (src in validSources) {
            if (src.isDirectory) {
                val baseParent = src.parentFile?.canonicalFile ?: src.canonicalFile
                src.walkTopDown().forEach { child ->
                    if (child.isFile && child.canonicalPath != outputCanonical) {
                        val rel = child.canonicalFile.relativeTo(baseParent).path.replace('\\', '/')
                        packedFiles.add(child to rel)
                    }
                }
            } else if (src.canonicalPath != outputCanonical) {
                packedFiles.add(src to src.name)
            }
        }
        if (packedFiles.isEmpty()) throw IOException("No files found to compress.")

        val totalBytes = packedFiles.sumOf { it.first.length().coerceAtLeast(0L) }.coerceAtLeast(1L)
        val tempFile = File(parentDir, ".br_arc_${System.nanoTime()}.tmp")
        var doneBytes = 0L
        val buf = ByteArray(BUF_SIZE)

        try {
            FileOutputStream(tempFile).use { fos ->
                BufferedOutputStream(fos, BUF_SIZE).use { bos ->
                    when (format) {
                        ArchiveFormat.ZIP, ArchiveFormat.ZIP64 -> {
                            ZipArchiveOutputStream(bos).use { zos ->
                                zos.setLevel(level.deflaterLevel)
                                zos.setUseZip64(if (format == ArchiveFormat.ZIP64) Zip64Mode.Always else Zip64Mode.AsNeeded)
                                packedFiles.forEach { (file, entryName) ->
                                    val entry = ZipArchiveEntry(file, entryName)
                                    zos.putArchiveEntry(entry)
                                    FileInputStream(file).use { input ->
                                        while (true) {
                                            val n = input.read(buf)
                                            if (n <= 0) break
                                            zos.write(buf, 0, n)
                                            doneBytes += n
                                            onProgress(doneBytes, totalBytes, file.name)
                                        }
                                    }
                                    zos.closeArchiveEntry()
                                }
                                zos.finish()
                            }
                        }
                        ArchiveFormat.TAR -> writeTarStream(bos, packedFiles, buf) { d, name ->
                            doneBytes = d; onProgress(doneBytes, totalBytes, name)
                        }
                        ArchiveFormat.TAR_GZ -> GzipCompressorOutputStream(bos).use { gzos ->
                            writeTarStream(gzos, packedFiles, buf) { d, name ->
                                doneBytes = d; onProgress(doneBytes, totalBytes, name)
                            }
                        }
                        ArchiveFormat.BZIP2 -> BZip2CompressorOutputStream(bos).use { bzos ->
                            writeTarStream(bzos, packedFiles, buf) { d, name ->
                                doneBytes = d; onProgress(doneBytes, totalBytes, name)
                            }
                        }
                    }
                    bos.flush()
                }
                runCatching { fos.fd.sync() }
            }

            if (!tempFile.exists() || tempFile.length() == 0L) {
                throw IOException("Created archive is empty; original files preserved.")
            }

            // Verify archive readability before replacing any existing file or removing originals
            val verifiedOk = verifyCreatedArchive(tempFile, format, packedFiles.size)
            if (!verifiedOk) {
                throw IOException("New archive failed integrity verification; originals kept untouched.")
            }

            // Atomic / safe replacement of existing archive with the same name
            val targetExists = outputFile.exists()
            if (targetExists && smartSettings.smartReplacementEnabled && !smartSettings.replaceExistingArchiveAfterCompress) {
                throw IOException("Destination archive already exists and 'Replace Existing Archive' is OFF.")
            }
            val backupFile = if (targetExists) File(parentDir, ".br_bak_${System.nanoTime()}.tmp") else null
            if (targetExists && backupFile != null && !outputFile.renameTo(backupFile)) {
                throw IOException("Cannot stage existing archive for safe replacement.")
            }
            if (!tempFile.renameTo(outputFile)) {
                runCatching { tempFile.copyTo(outputFile, overwrite = true); tempFile.delete() }.onFailure {
                    backupFile?.renameTo(outputFile)
                    throw IOException("Failed to finalize new archive; original restored.")
                }
            }
            backupFile?.delete()

            val canDeleteSources = smartSettings.smartReplacementEnabled && !smartSettings.preserveOriginalFiles
            var deletedCount = 0
            val failedDeletes = mutableListOf<String>()
            if (canDeleteSources) {
                val outPath = outputFile.canonicalPath
                validSources.forEach { src ->
                    val containsOutput = src.isDirectory && (outPath == src.canonicalPath || outPath.startsWith(src.canonicalPath + File.separator))
                    if (containsOutput) {
                        failedDeletes.add("${src.name} (contains output archive)")
                    } else if (src.canonicalPath != outPath) {
                        val ok = if (src.isDirectory) src.deleteRecursively() else src.delete()
                        if (ok) deletedCount++ else failedDeletes.add(src.name)
                    }
                }
            }

            return ArchiveOperationResult(
                outputPath = outputFile.absolutePath,
                outputName = outputFile.name,
                entryCount = packedFiles.size,
                totalBytes = outputFile.length(),
                verified = true,
                deletedSourcesCount = deletedCount,
                failedDeletions = failedDeletes,
                summary = "Created ${outputFile.name} (${format.label}, ${packedFiles.size} file(s))${if (deletedCount > 0) " • removed $deletedCount source(s)" else ""}"
            )
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    fun extractTarBased(
        archiveFile: File,
        destDir: File,
        format: ArchiveFormat,
        conflict: ConflictResolution = ConflictResolution.RENAME,
        smartSettings: SmartArchiveSettings = SmartArchiveSettings(),
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()
    ): ArchiveOperationResult {
        destDir.mkdirs()
        val guard = ArchiveExtractionGuard(policy)
        val buf = ByteArray(BUF_SIZE)
        var count = 0
        var totalWritten = 0L

        BufferedInputStream(FileInputStream(archiveFile), BUF_SIZE).use { bis ->
            val decompressed = when (format) {
                ArchiveFormat.TAR -> bis
                ArchiveFormat.TAR_GZ -> GzipCompressorInputStream(bis)
                ArchiveFormat.BZIP2 -> BZip2CompressorInputStream(bis)
                else -> throw IOException("Use ArchiveEngine for ZIP extraction.")
            }
            TarArchiveInputStream(decompressed).use { tis ->
                while (true) {
                    val entry = tis.nextEntry ?: break
                    guard.recordEntryOpened()
                    val check = guard.validateEntryPath(entry.name)
                    if (check is EntryValidationResult.Rejected) {
                        throw ArchiveSecurityException(check.code, check.reason)
                    }
                    val sanitized = (check as EntryValidationResult.Safe).normalizedRelativePath
                    val target = File(destDir, sanitized)
                    val destCanonical = destDir.canonicalPath + File.separator
                    if (!target.canonicalPath.startsWith(destCanonical) && target.canonicalPath != destDir.canonicalPath) {
                        throw ArchiveSecurityException(ArchiveSecurityViolation.PATH_TRAVERSAL, "Blocked Zip-Slip path: ${entry.name}")
                    }
                    if (entry.isSymbolicLink || entry.isLink) {
                        continue
                    }
                    if (entry.isDirectory) {
                        target.mkdirs()
                        continue
                    }
                    target.parentFile?.mkdirs()
                    val resolved = resolveConflict(target, conflict) ?: continue
                    try {
                        FileOutputStream(resolved).use { fos ->
                            var entryBytes = 0L
                            while (true) {
                                val n = tis.read(buf)
                                if (n <= 0) break
                                fos.write(buf, 0, n)
                                entryBytes += n
                                totalWritten += n
                                guard.recordBytesWritten(n, entryBytes, entry.size)
                            }
                            if (entry.size > 0L && entryBytes != entry.size) {
                                throw IOException("Truncated TAR entry: ${entry.name} ($entryBytes of ${entry.size} bytes)")
                            }
                        }
                    } catch (t: Throwable) {
                        resolved.delete()
                        throw t
                    }
                    count++
                }
            }
        }

        val shouldDeleteSource = smartSettings.smartReplacementEnabled && smartSettings.deleteOriginalArchiveAfterExtract
        val deleted = if (shouldDeleteSource && count > 0) archiveFile.delete() else false

        return ArchiveOperationResult(
            outputPath = destDir.absolutePath,
            outputName = destDir.name,
            entryCount = count,
            totalBytes = totalWritten,
            verified = count > 0,
            deletedSourcesCount = if (deleted) 1 else 0,
            failedDeletions = if (shouldDeleteSource && !deleted) listOf(archiveFile.name) else emptyList(),
            summary = "Extracted $count file(s) from ${archiveFile.name}${if (deleted) " • old archive deleted" else ""}"
        )
    }

    private fun writeTarStream(
        out: java.io.OutputStream,
        files: List<Pair<File, String>>,
        buf: ByteArray,
        onProgress: (Long, String) -> Unit
    ) {
        var done = 0L
        TarArchiveOutputStream(out).use { tos ->
            tos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            tos.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            files.forEach { (file, entryName) ->
                val entry = TarArchiveEntry(file, entryName)
                tos.putArchiveEntry(entry)
                FileInputStream(file).use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        tos.write(buf, 0, n)
                        done += n
                        onProgress(done, file.name)
                    }
                }
                tos.closeArchiveEntry()
            }
            tos.finish()
        }
    }

    private fun verifyCreatedArchive(file: File, format: ArchiveFormat, expectedFiles: Int): Boolean = runCatching {
        when (format) {
            ArchiveFormat.ZIP, ArchiveFormat.ZIP64 -> {
                java.util.zip.ZipFile(file).use { zf ->
                    var count = 0
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (!e.isDirectory) count++
                    }
                    count >= expectedFiles
                }
            }
            ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.BZIP2 -> {
                BufferedInputStream(FileInputStream(file), BUF_SIZE).use { bis ->
                    val decomp = when (format) {
                        ArchiveFormat.TAR -> bis
                        ArchiveFormat.TAR_GZ -> GzipCompressorInputStream(bis)
                        else -> BZip2CompressorInputStream(bis)
                    }
                    TarArchiveInputStream(decomp).use { tis ->
                        var count = 0
                        while (true) {
                            val e = tis.nextEntry ?: break
                            if (!e.isDirectory) count++
                        }
                        count >= expectedFiles
                    }
                }
            }
        }
    }.getOrDefault(false)

    private fun resolveConflict(target: File, policy: ConflictResolution): File? {
        if (!target.exists()) return target
        return when (policy) {
            ConflictResolution.OVERWRITE -> target
            ConflictResolution.SKIP -> null
            ConflictResolution.RENAME -> {
                val parent = target.parentFile ?: return target
                val stem = target.nameWithoutExtension
                val ext = target.extension
                var i = 1
                while (i <= 999) {
                    val candidate = File(parent, if (ext.isBlank()) "${stem}_$i" else "${stem}_$i.$ext")
                    if (!candidate.exists()) return candidate
                    i++
                }
                File(parent, "${stem}_${System.currentTimeMillis()}${if (ext.isBlank()) "" else ".$ext"}")
            }
        }
    }
}

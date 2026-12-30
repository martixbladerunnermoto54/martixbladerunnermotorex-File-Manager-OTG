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
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID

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
        val tempFile = File(parentDir, ".br_arc_${UUID.randomUUID()}.tmp")
        var doneBytes = 0L
        val buf = ByteArray(BUF_SIZE)

        try {
            FileOutputStream(tempFile).use { fos ->
                BufferedOutputStream(fos, BUF_SIZE).use { bos ->
                    when (format) {
                        ArchiveFormat.ZIP, ArchiveFormat.ZIP64 -> {
                            ZipArchiveOutputStream(NonClosingOutputStream(bos)).use { zos ->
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
                        ArchiveFormat.TAR_GZ -> GzipCompressorOutputStream(NonClosingOutputStream(bos)).use { gzos ->
                            writeTarStream(gzos, packedFiles, buf) { d, name ->
                                doneBytes = d; onProgress(doneBytes, totalBytes, name)
                            }
                        }
                        ArchiveFormat.BZIP2 -> BZip2CompressorOutputStream(NonClosingOutputStream(bos)).use { bzos ->
                            writeTarStream(bzos, packedFiles, buf) { d, name ->
                                doneBytes = d; onProgress(doneBytes, totalBytes, name)
                            }
                        }
                    }
                    bos.flush()
                    fos.fd.sync()
                }
            }

            if (!tempFile.exists() || tempFile.length() == 0L) {
                throw IOException("Created archive is empty; original files preserved.")
            }

            // Verify archive readability before replacing any existing file or removing originals
            val verifiedOk = verifyCreatedArchive(tempFile, format, packedFiles.size)
            if (!verifiedOk) {
                throw IOException("New archive failed integrity verification; originals kept untouched.")
            }

            // Never replace an existing archive unless the user explicitly enabled replacement.
            val targetExists = outputFile.exists()
            if (targetExists && !smartSettings.replaceExistingArchiveAfterCompress) {
                throw IOException("Destination archive already exists and 'Replace Existing Archive' is OFF.")
            }
            commitStagedFile(tempFile, outputFile, allowReplace = smartSettings.replaceExistingArchiveAfterCompress)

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
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw IOException("Cannot create extraction folder: ${destDir.absolutePath}")
        }
        if (!destDir.isDirectory) throw IOException("Extraction destination is not a directory.")
        val canonicalRoot = destDir.canonicalFile
        val guard = ArchiveExtractionGuard(policy)
        val buf = ByteArray(BUF_SIZE)
        val extractedFiles = mutableListOf<Pair<File, Long>>()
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
                    if (sanitized.isEmpty()) {
                        if (entry.isDirectory) continue
                        throw ArchiveSecurityException(
                            ArchiveSecurityViolation.PATH_TRAVERSAL,
                            "Archive entry resolves to the destination root."
                        )
                    }

                    // Never materialize links, devices, FIFOs, or other special tar entries.
                    if (entry.isSymbolicLink || entry.isLink || entry.isCharacterDevice ||
                        entry.isBlockDevice || entry.isFIFO || (!entry.isDirectory && !entry.isFile)
                    ) {
                        throw ArchiveSecurityException(
                            ArchiveSecurityViolation.SYMLINK_REJECTED,
                            "Unsupported link or special tar entry: ${entry.name}"
                        )
                    }

                    val target = File(canonicalRoot, sanitized)
                    val expectedPath = target.absolutePath
                    if (target.canonicalPath != expectedPath ||
                        !(expectedPath.startsWith(canonicalRoot.path + File.separator))
                    ) {
                        throw ArchiveSecurityException(
                            ArchiveSecurityViolation.PATH_TRAVERSAL,
                            "Blocked path escape or symbolic-link redirection: ${entry.name}"
                        )
                    }

                    if (entry.isDirectory) {
                        if (target.exists() && !target.isDirectory) {
                            throw IOException("Cannot create directory over an existing file: ${target.name}")
                        }
                        if (!target.exists() && !target.mkdirs()) {
                            throw IOException("Cannot create extraction directory: ${target.absolutePath}")
                        }
                        continue
                    }

                    val parent = target.parentFile ?: throw IOException("Invalid extraction target.")
                    if (parent.exists() && !parent.isDirectory) {
                        throw IOException("Extraction parent is not a directory: ${parent.absolutePath}")
                    }
                    if (!parent.exists() && !parent.mkdirs()) {
                        throw IOException("Cannot create extraction folder: ${parent.absolutePath}")
                    }
                    if (target.exists() && target.isDirectory) {
                        throw IOException("Cannot overwrite a directory with archive file: ${target.name}")
                    }

                    val resolved = resolveConflict(target, conflict) ?: continue
                    val temp = File(parent, ".br_tar_${UUID.randomUUID()}.tmp")
                    val backup = File(parent, ".br_tar_${UUID.randomUUID()}.bak")
                    var backupCreated = false
                    var entryBytes = 0L
                    try {
                        FileOutputStream(temp).use { fos ->
                            while (true) {
                                val n = tis.read(buf)
                                if (n < 0) break
                                if (n == 0) continue
                                fos.write(buf, 0, n)
                                entryBytes += n
                                totalWritten += n
                                guard.recordBytesWritten(n, entryBytes, -1L)
                            }
                            fos.flush()
                            fos.fd.sync()
                        }
                        if (entry.size >= 0L && entryBytes != entry.size) {
                            throw IOException(
                                "Tar entry size mismatch for ${entry.name}: expected ${entry.size}, received $entryBytes."
                            )
                        }

                        if (resolved.exists()) {
                            if (!resolved.renameTo(backup)) {
                                throw IOException("Cannot stage existing file before replacement: ${resolved.name}")
                            }
                            backupCreated = true
                        }
                        if (!temp.renameTo(resolved)) {
                            if (backupCreated && !backup.renameTo(resolved)) {
                                throw IOException("Replacement failed; previous file is preserved at ${backup.absolutePath}.")
                            }
                            backupCreated = false
                            throw IOException("Cannot commit extracted file: ${resolved.absolutePath}")
                        }
                        if (backupCreated) backup.delete()
                        backupCreated = false
                        extractedFiles.add(resolved to entryBytes)
                    } finally {
                        temp.delete()
                        if (!backupCreated && backup.exists()) backup.delete()
                    }
                }
            }
        }

        val verified = extractedFiles.isNotEmpty() && extractedFiles.all { (file, expected) ->
            file.isFile && file.length() == expected
        }
        if (!verified) throw IOException("TAR extraction verification failed; source archive was preserved.")

        val shouldDeleteSource = smartSettings.smartReplacementEnabled && smartSettings.deleteOriginalArchiveAfterExtract
        val deleted = if (shouldDeleteSource) archiveFile.delete() else false

        return ArchiveOperationResult(
            outputPath = destDir.absolutePath,
            outputName = destDir.name,
            entryCount = extractedFiles.size,
            totalBytes = totalWritten,
            verified = true,
            deletedSourcesCount = if (deleted) 1 else 0,
            failedDeletions = if (shouldDeleteSource && !deleted) listOf(archiveFile.name) else emptyList(),
            summary = "Extracted ${extractedFiles.size} file(s) from ${archiveFile.name}${if (deleted) " • old archive deleted" else ""}"
        )
    }

    private fun writeTarStream(
        out: java.io.OutputStream,
        files: List<Pair<File, String>>,
        buf: ByteArray,
        onProgress: (Long, String) -> Unit
    ) {
        var done = 0L
        TarArchiveOutputStream(NonClosingOutputStream(out)).use { tos ->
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

    /**
     * Replaces an existing archive only after the new staged file is complete.
     * If the replacement fails, the previous archive is restored or left in a named backup.
     */
    private fun commitStagedFile(tempFile: File, targetFile: File, allowReplace: Boolean) {
        val parent = targetFile.parentFile ?: throw IOException("Invalid archive output folder.")
        val backup = File(parent, ".br_replace_${UUID.randomUUID()}.bak")
        var backupCreated = false
        try {
            if (targetFile.exists()) {
                if (!allowReplace) throw IOException("Destination archive appeared and replacement is disabled.")
                if (targetFile.isDirectory) throw IOException("Cannot replace a directory with an archive.")
                if (!targetFile.renameTo(backup)) throw IOException("Cannot stage existing archive before replacement.")
                backupCreated = true
            }
            if (!tempFile.renameTo(targetFile)) {
                try {
                    tempFile.copyTo(targetFile, overwrite = false)
                    if (targetFile.length() != tempFile.length()) {
                        throw IOException("New archive copy verification failed.")
                    }
                    if (!tempFile.delete()) throw IOException("Cannot remove staged archive temporary file.")
                } catch (copyError: Throwable) {
                    targetFile.delete()
                    if (backupCreated && !backup.renameTo(targetFile)) {
                        throw IOException("Replacement failed; previous archive remains at ${backup.absolutePath}.", copyError)
                    }
                    backupCreated = false
                    throw copyError
                }
            }
            if (backupCreated) backup.delete()
            backupCreated = false
        } catch (error: Throwable) {
            if (backupCreated && backup.exists() && !targetFile.exists()) {
                if (!backup.renameTo(targetFile)) {
                    throw IOException("Replacement failed; previous archive remains at ${backup.absolutePath}.", error)
                }
            }
            throw error
        } finally {
            tempFile.delete()
        }
    }

    /** Prevent nested archive compressors from closing the caller-owned stream before fsync. */
    private class NonClosingOutputStream(output: OutputStream) : FilterOutputStream(output) {
        override fun close() {
            flush()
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

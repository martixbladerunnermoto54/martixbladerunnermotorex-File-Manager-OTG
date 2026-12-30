package com.example.data.archive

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
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class ZipCompressionLevel(val label: String, val deflaterLevel: Int) {
    STORE("Store (0 - Fastest)", Deflater.NO_COMPRESSION),
    FAST("Fast (1)", Deflater.BEST_SPEED),
    BALANCED("Balanced (6)", Deflater.DEFAULT_COMPRESSION),
    MAX("Maximum (9 - Smallest)", Deflater.BEST_COMPRESSION)
}

data class ArchiveEntryInfo(
    val path: String,
    val isDirectory: Boolean,
    val uncompressedSize: Long,
    val compressedSize: Long,
    val crc: Long
)

data class ArchiveOperationResult(
    val outputPath: String,
    val outputName: String,
    val entryCount: Int,
    val totalBytes: Long,
    val verified: Boolean,
    val deletedSourcesCount: Int,
    val failedDeletions: List<String> = emptyList(),
    val summary: String
)

data class ArchiveIntegrityReport(
    val archiveName: String,
    val totalEntries: Int,
    val corruptedEntries: List<String>,
    val isHealthy: Boolean
)

/**
 * High-performance offline Archive Engine (ZIP / GZ / TAR) with:
 * - Atomic save + verified delete-source toggle for BOTH Extract and Compress
 * - Self-protection: NEVER deletes a source if output write or verification fails,
 *   and refuses to delete a folder that contains the destination archive
 * - Same-name simultaneous replacement using temp staging + verification + atomic swap
 * - Selectable compression level (Store 0, Fast 1, Balanced 6, Max 9)
 * - CRC32 & Zip-Slip integrity tester
 */
object ArchiveEngine {
    private const val BUFFER_SIZE = 131_072

    fun inspectZip(archiveFile: File): List<ArchiveEntryInfo> {
        val out = mutableListOf<ArchiveEntryInfo>()
        ZipFile(archiveFile).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                out.add(
                    ArchiveEntryInfo(
                        path = e.name,
                        isDirectory = e.isDirectory,
                        uncompressedSize = e.size.coerceAtLeast(0L),
                        compressedSize = e.compressedSize.coerceAtLeast(0L),
                        crc = e.crc
                    )
                )
            }
        }
        return out
    }

    fun testZipIntegrity(
        archiveFile: File,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()
    ): ArchiveIntegrityReport {
        val guard = ArchiveExtractionGuard(policy)
        val corrupted = mutableListOf<String>()
        var count = 0
        val buf = ByteArray(BUFFER_SIZE)
        ZipFile(archiveFile).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                guard.recordEntryOpened()
                val check = guard.validateEntryPath(e.name)
                if (check is EntryValidationResult.Rejected) {
                    corrupted.add("${e.name} (${check.code.name})")
                    continue
                }
                count++
                if (!e.isDirectory) {
                    val crc = CRC32()
                    var readTotal = 0L
                    val ok = runCatching {
                        zf.getInputStream(e).use { input ->
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                crc.update(buf, 0, n)
                                readTotal += n
                                guard.recordBytesWritten(n, readTotal, e.compressedSize)
                            }
                        }
                        if (e.crc != -1L && crc.value != e.crc) {
                            corrupted.add("${e.name} (CRC mismatch)")
                        }
                        true
                    }.getOrElse {
                        corrupted.add("${e.name} (${it.message ?: "Read error"})")
                        false
                    }
                    if (!ok && corrupted.isEmpty()) corrupted.add(e.name)
                }
            }
        }
        return ArchiveIntegrityReport(
            archiveName = archiveFile.name,
            totalEntries = count,
            corruptedEntries = corrupted,
            isHealthy = corrupted.isEmpty()
        )
    }

    /**
     * Compresses [sources] into [outputZipFile] using [level].
     * When [deleteSourcesAfterVerify] is true, deletes each original file/folder ONLY after the
     * output archive is flushed, fsync'd, and passes [verifyArchive] (readable ZipFile + entry count check).
     * Safely supports same-name replacement (e.g., replacing an existing archive in-place).
     */
    fun compressToZip(
        sources: List<File>,
        outputZipFile: File,
        level: ZipCompressionLevel = ZipCompressionLevel.BALANCED,
        deleteSourcesAfterVerify: Boolean = false,
        verifyArchive: Boolean = true,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy(),
        onProgress: (doneBytes: Long, totalBytes: Long, currentName: String) -> Unit = { _, _, _ -> }
    ): ArchiveOperationResult {
        val validSources = sources.filter { it.exists() }.distinctBy { it.canonicalPath }
        if (validSources.isEmpty()) {
            throw IOException("No valid files or folders selected for compression.")
        }

        val parentDir = outputZipFile.parentFile ?: throw IOException("Invalid output folder.")
        if (!parentDir.exists() && !parentDir.mkdirs()) {
            throw IOException("Cannot create output folder: ${parentDir.absolutePath}")
        }

        val outputCanonical = outputZipFile.canonicalPath
        val filesToPack = mutableListOf<Pair<File, String>>()
        for (src in validSources) {
            if (src.isDirectory) {
                val baseParent = src.parentFile?.canonicalFile ?: src.canonicalFile
                src.walkTopDown().forEach { child ->
                    if (child.isFile && child.canonicalPath != outputCanonical) {
                        val rel = child.canonicalFile.relativeTo(baseParent).path.replace('\\', '/')
                        filesToPack.add(child to rel)
                    }
                }
            } else if (src.canonicalPath != outputCanonical) {
                filesToPack.add(src to src.name)
            }
        }
        if (filesToPack.isEmpty()) {
            throw IOException("Selected item(s) contain no files to compress.")
        }

        val totalInputBytes = filesToPack.sumOf { it.first.length().coerceAtLeast(0L) }.coerceAtLeast(1L)
        val tempFile = File(parentDir, ".br_zip_${System.nanoTime()}.tmp")
        var packedBytes = 0L
        var entriesWritten = 0
        val buf = ByteArray(BUFFER_SIZE)

        var verified = false
        try {
            FileOutputStream(tempFile).use { fos ->
                BufferedOutputStream(fos, BUFFER_SIZE).use { bos ->
                    ZipOutputStream(NonClosingOutputStream(bos)).use { zos ->
                        zos.setLevel(level.deflaterLevel)
                        val seenNames = HashSet<String>()
                        for ((file, rawEntryName) in filesToPack) {
                            var entryName = rawEntryName
                            if (!seenNames.add(entryName)) {
                                val stem = entryName.substringBeforeLast('.', entryName)
                                val ext = if (entryName.contains('.')) ".${entryName.substringAfterLast('.')}" else ""
                                var idx = 1
                                while (!seenNames.add("${stem}_$idx$ext")) idx++
                                entryName = "${stem}_$idx$ext"
                            }
                            zos.putNextEntry(ZipEntry(entryName))
                            BufferedInputStream(FileInputStream(file), BUFFER_SIZE).use { input ->
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    zos.write(buf, 0, n)
                                    packedBytes += n
                                    onProgress(packedBytes, totalInputBytes, file.name)
                                }
                            }
                            zos.closeEntry()
                            entriesWritten++
                        }
                        zos.finish()
                    }
                    bos.flush()
                    fos.fd.sync()
                }
            }

            // Verification BEFORE replacing or deleting ANY source file
            verified = if (verifyArchive) {
                val report = testZipIntegrity(tempFile, policy)
                if (!report.isHealthy || report.totalEntries < entriesWritten) {
                    throw IOException(
                        "Archive verification failed (${report.corruptedEntries.firstOrNull() ?: "entry count mismatch"}). Originals were NOT deleted."
                    )
                }
                true
            } else {
                tempFile.exists() && tempFile.length() > 0L
            }

            if (!verified) {
                throw IOException("Output archive could not be verified. Originals were NOT deleted.")
            }

            // Atomic replace / commit final file
            if (outputZipFile.exists()) {
                val backupFile = File(parentDir, ".br_bak_${System.nanoTime()}.tmp")
                if (outputZipFile.renameTo(backupFile)) {
                    if (tempFile.renameTo(outputZipFile)) {
                        backupFile.delete()
                    } else {
                        backupFile.renameTo(outputZipFile)
                        throw IOException("Failed to swap archive into destination.")
                    }
                } else {
                    tempFile.copyTo(outputZipFile, overwrite = true)
                    tempFile.delete()
                }
            } else if (!tempFile.renameTo(outputZipFile)) {
                tempFile.copyTo(outputZipFile, overwrite = true)
                tempFile.delete()
            }
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }

        // Delete sources simultaneously ONLY after output is safely saved & verified
        var deletedCount = 0
        val failedDeletes = mutableListOf<String>()
        if (deleteSourcesAfterVerify && verified) {
            val outCanon = outputZipFile.canonicalPath
            for (src in validSources) {
                val srcCanon = src.canonicalPath
                // Self-protection: never delete the output archive or a parent folder that contains it!
                if (srcCanon == outCanon || (src.isDirectory && outCanon.startsWith(srcCanon + File.separator))) {
                    failedDeletes.add("${src.name} (contains destination archive)")
                    continue
                }
                val ok = if (src.isDirectory) src.deleteRecursively() else src.delete()
                if (ok) deletedCount++ else failedDeletes.add(src.name)
            }
        }

        val finalSize = outputZipFile.length()
        val deleteNote = if (deleteSourcesAfterVerify) {
            " • Deleted $deletedCount original(s)"
        } else ""
        return ArchiveOperationResult(
            outputPath = outputZipFile.absolutePath,
            outputName = outputZipFile.name,
            entryCount = entriesWritten,
            totalBytes = finalSize,
            verified = verified,
            deletedSourcesCount = deletedCount,
            failedDeletions = failedDeletes,
            summary = "Saved ${outputZipFile.name} ($entriesWritten files)$deleteNote"
        )
    }

    /**
     * Extracts a ZIP/XAPK/JAR/GZ archive into [destinationDir].
     * When [deleteArchiveAfterVerify] is true, deletes [archiveFile] ONLY after all entries are
     * extracted cleanly, flushed, and verified present with matching sizes.
     * Supports [extractToSameName]: when true and archive holds a single root file, keeps the
     * archive's base stem name cleanly alongside the original location.
     */
    fun extractArchive(
        archiveFile: File,
        destinationDir: File,
        deleteArchiveAfterVerify: Boolean = false,
        verifyAfterExtract: Boolean = true,
        preserveSameBaseName: Boolean = false,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy(),
        onProgress: (doneBytes: Long, totalBytes: Long, currentName: String) -> Unit = { _, _, _ -> }
    ): ArchiveOperationResult {
        if (!archiveFile.exists() || !archiveFile.isFile) {
            throw IOException("Archive not found: ${archiveFile.name}")
        }
        if (!destinationDir.exists() && !destinationDir.mkdirs()) {
            throw IOException("Cannot create extraction folder: ${destinationDir.absolutePath}")
        }

        val lower = archiveFile.name.lowercase(Locale.ROOT)
        val extractedFiles = mutableListOf<Pair<File, Long>>()
        var totalWritten = 0L

        if (lower.endsWith(".gz") && !lower.endsWith(".tar.gz")) {
            val targetName = archiveFile.name.removeSuffix(".gz").removeSuffix(".GZ")
                .ifBlank { archiveFile.nameWithoutExtension + ".out" }
            val outFile = File(destinationDir, targetName)
            val tempFile = File(destinationDir, ".br_gz_${UUID.randomUUID()}.tmp")
            val totalHint = archiveFile.length().coerceAtLeast(1L)
            val guard = ArchiveExtractionGuard(policy)
            guard.recordEntryOpened()
            try {
                GZIPInputStream(BufferedInputStream(FileInputStream(archiveFile), BUFFER_SIZE)).use { gzis ->
                    FileOutputStream(tempFile).use { fos ->
                        BufferedOutputStream(fos, BUFFER_SIZE).use { bos ->
                            val buf = ByteArray(BUFFER_SIZE)
                            while (true) {
                                val n = gzis.read(buf)
                                if (n <= 0) break
                                bos.write(buf, 0, n)
                                totalWritten += n
                                guard.recordBytesWritten(n, totalWritten, -1L)
                                onProgress(totalWritten, totalHint, targetName)
                            }
                            bos.flush()
                            fos.fd.sync()
                        }
                    }
                }
                commitStagedFile(tempFile, outFile)
                extractedFiles.add(outFile to totalWritten)
            } catch (t: Throwable) {
                tempFile.delete()
                throw t
            }
        } else {
            val guard = ArchiveExtractionGuard(policy)
            val totalHint = archiveFile.length().coerceAtLeast(1L)
            val canonRoot = destinationDir.canonicalPath
            val baseStem = archiveFile.name.substringBeforeLast('.', archiveFile.name)

            // Peek entry count if preserveSameBaseName is enabled
            val singleFileRename: String? = if (preserveSameBaseName) {
                val nonDirs = runCatching {
                    inspectZip(archiveFile).filterNot { it.isDirectory }
                }.getOrDefault(emptyList())
                if (nonDirs.size == 1) {
                    val onlyExt = nonDirs[0].path.substringAfterLast('.', "")
                    if (onlyExt.isNotBlank()) "$baseStem.$onlyExt" else baseStem
                } else null
            } else null

            ZipInputStream(BufferedInputStream(FileInputStream(archiveFile), BUFFER_SIZE)).use { zis ->
                val buf = ByteArray(BUFFER_SIZE)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    guard.recordEntryOpened()
                    val validation = guard.validateEntryPath(entry.name)
                    if (validation is EntryValidationResult.Rejected) {
                        throw ArchiveSecurityException(validation.code, validation.reason)
                    }
                    val safeRel = (validation as EntryValidationResult.Safe).normalizedRelativePath
                    if (safeRel.isEmpty()) {
                        zis.closeEntry()
                        continue
                    }

                    val effectiveRel = singleFileRename ?: safeRel
                    val targetFile = File(destinationDir.canonicalFile, effectiveRel)
                    val expectedPath = targetFile.absolutePath
                    val canonTarget = targetFile.canonicalPath
                    if (canonTarget != expectedPath ||
                        (!canonTarget.startsWith(canonRoot + File.separator) && canonTarget != canonRoot)
                    ) {
                        throw ArchiveSecurityException(
                            ArchiveSecurityViolation.PATH_TRAVERSAL,
                            "Blocked path escape or symbolic-link redirection: $safeRel"
                        )
                    }

                    if (entry.isDirectory) {
                        if (targetFile.exists() && !targetFile.isDirectory) {
                            throw IOException("Cannot create directory over an existing file: ${targetFile.name}")
                        }
                        if (!targetFile.exists() && !targetFile.mkdirs()) {
                            throw IOException("Cannot create extraction directory: ${targetFile.absolutePath}")
                        }
                    } else {
                        val parent = targetFile.parentFile ?: throw IOException("Invalid extraction target.")
                        if (parent.exists() && !parent.isDirectory) {
                            throw IOException("Extraction parent is not a directory: ${parent.absolutePath}")
                        }
                        if (!parent.exists() && !parent.mkdirs()) {
                            throw IOException("Cannot create extraction folder: ${parent.absolutePath}")
                        }
                        if (targetFile.exists() && targetFile.isDirectory) {
                            throw IOException("Cannot overwrite a directory with archive file: ${targetFile.name}")
                        }
                        val tempEntry = File(parent, ".br_ext_${UUID.randomUUID()}.tmp")
                        var entryBytes = 0L
                        try {
                            FileOutputStream(tempEntry).use { fos ->
                                BufferedOutputStream(fos, BUFFER_SIZE).use { bos ->
                                    while (true) {
                                        val n = zis.read(buf)
                                        if (n <= 0) break
                                        entryBytes += n
                                        totalWritten += n
                                        guard.recordBytesWritten(n, entryBytes, entry.compressedSize)
                                        bos.write(buf, 0, n)
                                    }
                                    bos.flush()
                                    fos.fd.sync()
                                }
                            }
                            commitStagedFile(tempEntry, targetFile)
                            extractedFiles.add(targetFile to entryBytes)
                            onProgress(totalWritten, totalHint, targetFile.name)
                        } catch (t: Throwable) {
                            tempEntry.delete()
                            throw t
                        }
                    }
                    zis.closeEntry()
                }
            }
        }

        // Verify EVERY extracted file exists with exact byte length before deleting the source archive
        val filesPresent = extractedFiles.isNotEmpty() && extractedFiles.all { (file, _) ->
            file.isFile
        }
        val contentsMatch = filesPresent && extractedFiles.all { (file, expectedLen) ->
            file.length() == expectedLen
        }
        if (verifyAfterExtract && !contentsMatch) {
            throw IOException("Extraction verification failed. Source archive \"${archiveFile.name}\" was NOT deleted.")
        }
        // When verification is disabled, do not label the result verified and never delete the source.
        val verified = verifyAfterExtract && contentsMatch

        var deletedCount = 0
        val failedDeletes = mutableListOf<String>()
        if (deleteArchiveAfterVerify && verified) {
            val archCanon = archiveFile.canonicalPath
            val overwrittenByExtract = extractedFiles.any { (f, _) -> f.canonicalPath == archCanon }
            if (overwrittenByExtract) {
                failedDeletes.add("${archiveFile.name} (replaced in-place)")
            } else if (archiveFile.delete()) {
                deletedCount = 1
            } else {
                failedDeletes.add(archiveFile.name)
            }
        }

        val deleteNote = if (deletedCount > 0) " • Original archive deleted" else ""
        return ArchiveOperationResult(
            outputPath = destinationDir.absolutePath,
            outputName = destinationDir.name,
            entryCount = extractedFiles.size,
            totalBytes = totalWritten,
            verified = verified,
            deletedSourcesCount = deletedCount,
            failedDeletions = failedDeletes,
            summary = "Extracted ${extractedFiles.size} file(s)$deleteNote"
        )
    }

    /** Closing a compressor must not close the caller-owned file stream before fsync. */
    private class NonClosingOutputStream(output: OutputStream) : FilterOutputStream(output) {
        override fun close() {
            flush()
        }
    }

    /**
     * Replaces a completed staged file without deleting the old destination first.
     * A failed copy/rename restores the previous file when one existed.
     */
    private fun commitStagedFile(tempFile: File, targetFile: File) {
        val parent = targetFile.parentFile ?: throw IOException("Invalid output folder.")
        val backup = File(parent, ".br_replace_${UUID.randomUUID()}.bak")
        var backupCreated = false
        try {
            if (targetFile.exists()) {
                if (targetFile.isDirectory) throw IOException("Cannot replace a directory with a file.")
                if (!targetFile.renameTo(backup)) {
                    throw IOException("Cannot stage existing file before replacement: ${targetFile.name}")
                }
                backupCreated = true
            }

            if (!tempFile.renameTo(targetFile)) {
                try {
                    tempFile.copyTo(targetFile, overwrite = false)
                    if (targetFile.length() != tempFile.length()) {
                        throw IOException("Staged replacement size verification failed.")
                    }
                    if (!tempFile.delete()) throw IOException("Cannot remove staged temporary file.")
                } catch (copyError: Throwable) {
                    targetFile.delete()
                    if (backupCreated && !backup.renameTo(targetFile)) {
                        throw IOException(
                            "Replacement failed; previous file remains at ${backup.absolutePath}.",
                            copyError
                        )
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
                    throw IOException("Replacement failed; previous file remains at ${backup.absolutePath}.", error)
                }
            }
            throw error
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Re-compresses an existing archive at a new [targetLevel], atomically replacing it
     * or saving a new copy (with optional delete-source after CRC32 verification).
     */
    fun recompressZip(
        sourceZip: File,
        outputZip: File,
        targetLevel: ZipCompressionLevel,
        deleteSourceAfterVerify: Boolean
    ): ArchiveOperationResult {
        val tempDir = File(sourceZip.parentFile ?: outputZip.parentFile, ".br_repack_${System.nanoTime()}").apply { mkdirs() }
        return try {
            val extracted = extractArchive(sourceZip, tempDir, deleteArchiveAfterVerify = false, verifyAfterExtract = true)
            if (!extracted.verified) throw IOException("Failed to verify intermediate archive contents.")
            val children = tempDir.listFiles()?.toList().orEmpty()
            val result = compressToZip(
                sources = children,
                outputZipFile = outputZip,
                level = targetLevel,
                deleteSourcesAfterVerify = false,
                verifyArchive = true
            )
            var deleted = 0
            if (deleteSourceAfterVerify && result.verified && sourceZip.canonicalPath != outputZip.canonicalPath) {
                if (sourceZip.delete()) deleted = 1
            }
            result.copy(
                deletedSourcesCount = deleted,
                summary = if (deleted > 0) "Re-packed ${outputZip.name} (${targetLevel.label}) • Old archive deleted"
                else "Re-packed ${outputZip.name} (${targetLevel.label})"
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}

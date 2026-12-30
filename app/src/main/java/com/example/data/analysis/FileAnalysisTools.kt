package com.example.data.analysis

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

data class DuplicateGroup(
    val sha256: String,
    val sizeBytes: Long,
    val files: List<File>
) {
    val wastedBytes: Long get() = sizeBytes * (files.size - 1).coerceAtLeast(0)
}

data class FileHashReport(
    val fileName: String,
    val sizeBytes: Long,
    val md5: String,
    val sha1: String,
    val sha256: String
)

object FileAnalysisTools {
    private const val BUF_SIZE = 131_072

    fun computeHashes(file: File): FileHashReport {
        val md5 = MessageDigest.getInstance("MD5")
        val sha1 = MessageDigest.getInstance("SHA-1")
        val sha256 = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUF_SIZE)
        BufferedInputStream(FileInputStream(file), BUF_SIZE).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md5.update(buf, 0, n)
                sha1.update(buf, 0, n)
                sha256.update(buf, 0, n)
            }
        }
        return FileHashReport(
            fileName = file.name,
            sizeBytes = file.length(),
            md5 = md5.digest().toHex(),
            sha1 = sha1.digest().toHex(),
            sha256 = sha256.digest().toHex()
        )
    }

    fun findDuplicates(rootDir: File, maxFiles: Int = 2000): List<DuplicateGroup> {
        if (!rootDir.exists() || !rootDir.canRead()) return emptyList()
        val bySize = HashMap<Long, MutableList<File>>()
        var scanned = 0
        rootDir.walkTopDown()
            .maxDepth(6)
            .onEnter { !it.name.startsWith(".") && it.name != "Android" }
            .forEach { file ->
                if (scanned >= maxFiles) return@forEach
                if (file.isFile && file.length() > 0L) {
                    bySize.getOrPut(file.length()) { mutableListOf() }.add(file)
                    scanned++
                }
            }
        val groups = mutableListOf<DuplicateGroup>()
        for ((size, candidates) in bySize) {
            if (candidates.size < 2) continue
            val byHash = candidates.groupBy { runCatching { quickSha256(it) }.getOrNull() }
            byHash.forEach { (hash, matched) ->
                if (hash != null && matched.size >= 2) {
                    groups.add(DuplicateGroup(hash, size, matched))
                }
            }
        }
        return groups.sortedByDescending { it.wastedBytes }
    }

    fun findEmptyFolders(rootDir: File, maxFolders: Int = 200): List<File> {
        if (!rootDir.exists() || !rootDir.canRead()) return emptyList()
        val empties = mutableListOf<File>()
        rootDir.walkBottomUp()
            .onEnter { !it.name.startsWith(".") && it.name != "Android" }
            .forEach { dir ->
                if (empties.size >= maxFolders) return@forEach
                if (dir.isDirectory && dir.canonicalPath != rootDir.canonicalPath) {
                    val children = dir.listFiles()
                    if (children != null && children.isEmpty()) {
                        empties.add(dir)
                    }
                }
            }
        return empties
    }

    fun splitFile(
        source: File,
        outputDir: File,
        chunkBytes: Long,
        deleteSourceAfterVerify: Boolean = false
    ): List<File> {
        if (chunkBytes < 1024L) throw IOException("Chunk size must be at least 1 KB.")
        outputDir.mkdirs()
        val parts = mutableListOf<File>()
        val buf = ByteArray(BUF_SIZE)
        var partIndex = 1
        var totalWritten = 0L
        BufferedInputStream(FileInputStream(source), BUF_SIZE).use { input ->
            while (true) {
                val partFile = File(outputDir, "${source.name}.part${partIndex.toString().padStart(3, '0')}")
                var writtenThisPart = 0L
                var sawData = false
                BufferedOutputStream(FileOutputStream(partFile), BUF_SIZE).use { out ->
                    while (writtenThisPart < chunkBytes) {
                        val toRead = minOf(buf.size.toLong(), chunkBytes - writtenThisPart).toInt()
                        val n = input.read(buf, 0, toRead)
                        if (n <= 0) break
                        sawData = true
                        out.write(buf, 0, n)
                        writtenThisPart += n
                        totalWritten += n
                    }
                    out.flush()
                }
                if (!sawData) {
                    partFile.delete()
                    break
                }
                parts.add(partFile)
                partIndex++
            }
        }
        if (deleteSourceAfterVerify && totalWritten == source.length() && parts.isNotEmpty()) {
            source.delete()
        }
        return parts
    }

    fun joinParts(
        firstPart: File,
        outputFile: File,
        deletePartsAfterVerify: Boolean = false
    ): File {
        val parent = firstPart.parentFile ?: throw IOException("Invalid part folder.")
        val basePrefix = firstPart.name.substringBeforeLast(".part")
        val parts = parent.listFiles()
            ?.filter { it.isFile && it.name.startsWith("$basePrefix.part") }
            ?.sortedBy { it.name }
            .orEmpty()
        if (parts.isEmpty()) throw IOException("No .part files found for $basePrefix")
        val expectedTotal = parts.sumOf { it.length() }
        val buf = ByteArray(BUF_SIZE)
        var written = 0L
        BufferedOutputStream(FileOutputStream(outputFile), BUF_SIZE).use { out ->
            for (part in parts) {
                BufferedInputStream(FileInputStream(part), BUF_SIZE).use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        written += n
                    }
                }
            }
            out.flush()
        }
        if (deletePartsAfterVerify && written == expectedTotal && outputFile.exists()) {
            parts.forEach { it.delete() }
        }
        return outputFile
    }

    fun planBatchRename(
        names: List<String>,
        prefix: String,
        suffix: String,
        findText: String,
        replaceText: String,
        addNumbers: Boolean
    ): List<Pair<String, String>> = names.mapIndexed { idx, oldName ->
        val stem = oldName.substringBeforeLast('.', oldName)
        val ext = if (oldName.contains('.')) ".${oldName.substringAfterLast('.')}" else ""
        val replaced = if (findText.isNotEmpty()) stem.replace(findText, replaceText) else stem
        val num = if (addNumbers) "_${(idx + 1).toString().padStart(3, '0')}" else ""
        val nextName = "${prefix}${replaced}${suffix}${num}${ext}"
        oldName to nextName
    }

    private fun quickSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUF_SIZE)
        BufferedInputStream(FileInputStream(file), BUF_SIZE).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(Locale.US, it) }
}

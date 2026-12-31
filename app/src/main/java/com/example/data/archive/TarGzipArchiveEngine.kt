package com.example.data.archive

import kotlinx.coroutines.ensureActive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.coroutineContext

/**
 * 100% Pure-Kotlin POSIX USTAR / GNU-LongName / PAX TAR & GZIP engine.
 *
 * Zero NDK, zero external dependencies:
 * - Browses `.tar`, `.tar.gz`, `.tgz`, and `.gz` without extracting
 * - Validates TAR 512-byte header checksums & GZIP CRC-32/ISIZE trailers
 * - Rejects symlinks (`'2'`), hardlinks (`'1'`), path traversal, and decompression bombs
 * - Creates valid POSIX USTAR `.tar` and `.tar.gz` archives streaming in 64 KB chunks
 */
object TarGzipArchiveEngine {

    private const val TAR_BLOCK_SIZE = 512
    private const val BUFFER_BYTES = 262_144
    const val MAX_USTAR_FILE_SIZE_BYTES = 8_589_934_591L // 077777777777 octal (8 GiB - 1)

    private data class ParsedTarHeader(
        val path: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val typeFlag: Byte,
        val isDirectory: Boolean,
        val isSymlinkOrHardlink: Boolean
    )

    suspend fun listTarEntries(
        input: InputStream,
        isGzipped: Boolean,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()
    ): List<ArchiveEntryInfo> {
        val guard = ArchiveExtractionGuard(policy)
        val entries = mutableListOf<ArchiveEntryInfo>()
        val baseStream = BufferedInputStream(input, BUFFER_BYTES)
        val tarStream: InputStream = if (isGzipped) GZIPInputStream(baseStream, BUFFER_BYTES) else baseStream

        tarStream.use { stream ->
            var pendingLongName: String? = null
            val headerBlock = ByteArray(TAR_BLOCK_SIZE)
            while (true) {
                coroutineContext.ensureActive()
                val read = readFullyOrEof(stream, headerBlock)
                if (read == 0 || isAllZero(headerBlock)) break
                if (read < TAR_BLOCK_SIZE) throw IOException("Truncated TAR header block.")

                verifyHeaderChecksum(headerBlock)
                val parsed = parseHeader(headerBlock, pendingLongName)
                pendingLongName = null

                when (parsed.typeFlag.toInt().toChar()) {
                    'L' -> {
                        pendingLongName = readMetaPayloadString(stream, parsed.sizeBytes, guard)
                        skipPadding(stream, parsed.sizeBytes, guard)
                    }
                    'x', 'g' -> {
                        val pax = readMetaPayloadString(stream, parsed.sizeBytes, guard)
                        skipPadding(stream, parsed.sizeBytes, guard)
                        parsePaxPath(pax)?.let { pendingLongName = it }
                    }
                    else -> {
                        guard.recordEntryOpened()
                        val normalized = parsed.path.replace('\\', '/').trimEnd('/')
                        entries.add(
                            ArchiveEntryInfo(
                                path = parsed.path.replace('\\', '/'),
                                name = normalized.substringAfterLast('/', normalized),
                                isDirectory = parsed.isDirectory,
                                uncompressedSizeBytes = parsed.sizeBytes,
                                compressedSizeBytes = parsed.sizeBytes,
                                lastModifiedMs = parsed.lastModifiedMs,
                                isSymlink = parsed.isSymlinkOrHardlink
                            )
                        )
                        skipBytesExact(stream, parsed.sizeBytes, guard)
                        skipPadding(stream, parsed.sizeBytes, guard)
                    }
                }
            }
        }
        return entries
    }

    suspend fun testTarIntegrity(
        input: InputStream,
        isGzipped: Boolean,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()
    ): ArchiveIntegrityReport {
        val fmt = if (isGzipped) ArchiveFormat.TAR_GZ else ArchiveFormat.TAR
        val guard = ArchiveExtractionGuard(policy)
        val warnings = mutableListOf<String>()
        val buffer = ByteArray(BUFFER_BYTES)
        var entriesChecked = 0
        var totalUncompressed = 0L

        return try {
            val baseStream = BufferedInputStream(input, BUFFER_BYTES)
            val tarStream: InputStream = if (isGzipped) GZIPInputStream(baseStream, BUFFER_BYTES) else baseStream
            tarStream.use { stream ->
                var pendingLongName: String? = null
                val headerBlock = ByteArray(TAR_BLOCK_SIZE)
                while (true) {
                    coroutineContext.ensureActive()
                    val read = readFullyOrEof(stream, headerBlock)
                    if (read == 0 || isAllZero(headerBlock)) break
                    if (read < TAR_BLOCK_SIZE) throw IOException("Truncated TAR header.")

                    verifyHeaderChecksum(headerBlock)
                    val parsed = parseHeader(headerBlock, pendingLongName)
                    pendingLongName = null

                    when (parsed.typeFlag.toInt().toChar()) {
                        'L' -> {
                            pendingLongName = readMetaPayloadString(stream, parsed.sizeBytes, guard)
                            skipPadding(stream, parsed.sizeBytes, guard)
                        }
                        'x', 'g' -> {
                            val pax = readMetaPayloadString(stream, parsed.sizeBytes, guard)
                            skipPadding(stream, parsed.sizeBytes, guard)
                            parsePaxPath(pax)?.let { pendingLongName = it }
                        }
                        else -> {
                            guard.recordEntryOpened()
                            val validation = guard.validateEntryPath(parsed.path, isSymlink = parsed.isSymlinkOrHardlink)
                            if (validation is EntryValidationResult.Rejected) {
                                warnings.add(validation.reason)
                            }
                            var remaining = parsed.sizeBytes
                            var entryRead = 0L
                            while (remaining > 0L) {
                                coroutineContext.ensureActive()
                                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                                val n = stream.read(buffer, 0, toRead)
                                if (n <= 0) throw EOFException("Unexpected end of TAR payload for \"${parsed.path}\".")
                                remaining -= n
                                entryRead += n
                                totalUncompressed += n
                                guard.recordBytesWritten(n, entryRead, -1L)
                            }
                            skipPadding(stream, parsed.sizeBytes, guard)
                            entriesChecked++
                        }
                    }
                }
            }
            ArchiveIntegrityReport(
                format = fmt,
                isValid = true,
                entriesChecked = entriesChecked,
                totalUncompressedBytes = totalUncompressed,
                warnings = warnings
            )
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            ArchiveIntegrityReport(
                format = fmt,
                isValid = false,
                entriesChecked = entriesChecked,
                totalUncompressedBytes = totalUncompressed,
                warnings = warnings,
                errorMessage = t.message ?: "Archive integrity verification failed."
            )
        }
    }

    suspend fun extractTar(
        input: InputStream,
        isGzipped: Boolean,
        selectedPaths: Set<String>? = null,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy(),
        ensureDirectory: suspend (segments: List<String>) -> Unit,
        writeFileEntry: suspend (segments: List<String>, writeBody: suspend (OutputStream) -> Unit) -> Unit,
        onProgress: (currentName: String, extractedFiles: Int, extractedBytes: Long) -> Unit = { _, _, _ -> }
    ): ArchiveExtractionResult {
        val guard = ArchiveExtractionGuard(policy)
        val buffer = ByteArray(BUFFER_BYTES)
        val normalizedSelection = selectedPaths?.map { it.replace('\\', '/').trimEnd('/') }?.toSet()
        var extractedFiles = 0

        val baseStream = BufferedInputStream(input, BUFFER_BYTES)
        val tarStream: InputStream = if (isGzipped) GZIPInputStream(baseStream, BUFFER_BYTES) else baseStream

        tarStream.use { stream ->
            var pendingLongName: String? = null
            val headerBlock = ByteArray(TAR_BLOCK_SIZE)
            while (true) {
                coroutineContext.ensureActive()
                val read = readFullyOrEof(stream, headerBlock)
                if (read == 0 || isAllZero(headerBlock)) break
                if (read < TAR_BLOCK_SIZE) throw IOException("Truncated TAR header.")

                verifyHeaderChecksum(headerBlock)
                val parsed = parseHeader(headerBlock, pendingLongName)
                pendingLongName = null

                when (parsed.typeFlag.toInt().toChar()) {
                    'L' -> {
                        pendingLongName = readMetaPayloadString(stream, parsed.sizeBytes, guard)
                        skipPadding(stream, parsed.sizeBytes, guard)
                    }
                    'x', 'g' -> {
                        val pax = readMetaPayloadString(stream, parsed.sizeBytes, guard)
                        skipPadding(stream, parsed.sizeBytes, guard)
                        parsePaxPath(pax)?.let { pendingLongName = it }
                    }
                    else -> {
                        guard.recordEntryOpened()
                        val rawNormalized = parsed.path.replace('\\', '/').trimEnd('/')
                        val matchesSelection = normalizedSelection == null ||
                            rawNormalized in normalizedSelection ||
                            normalizedSelection.any { sel -> rawNormalized.startsWith("$sel/") }

                        val validation = if (matchesSelection) {
                            guard.validateEntryPath(parsed.path, isSymlink = parsed.isSymlinkOrHardlink)
                        } else null

                        if (validation is EntryValidationResult.Safe && validation.segments.isNotEmpty()) {
                            if (parsed.isDirectory) {
                                ensureDirectory(validation.segments)
                                skipBytesExact(stream, parsed.sizeBytes, guard)
                            } else {
                                val fileName = validation.segments.last()
                                onProgress(fileName, extractedFiles, guard.totalExtractedBytes)
                                writeFileEntry(validation.segments) { out ->
                                    var remaining = parsed.sizeBytes
                                    var entryWritten = 0L
                                    BufferedOutputStream(out, BUFFER_BYTES).use { bos ->
                                        while (remaining > 0L) {
                                            coroutineContext.ensureActive()
                                            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                                            val n = stream.read(buffer, 0, toRead)
                                            if (n <= 0) throw EOFException("Unexpected end of TAR file payload.")
                                            remaining -= n
                                            entryWritten += n
                                            guard.recordBytesWritten(n, entryWritten, -1L)
                                            bos.write(buffer, 0, n)
                                            onProgress(fileName, extractedFiles, guard.totalExtractedBytes)
                                        }
                                        bos.flush()
                                    }
                                }
                                extractedFiles++
                                onProgress(fileName, extractedFiles, guard.totalExtractedBytes)
                            }
                        } else {
                            skipBytesExact(stream, parsed.sizeBytes, guard)
                        }
                        skipPadding(stream, parsed.sizeBytes, guard)
                    }
                }
            }
        }

        return ArchiveExtractionResult(
            extractedFiles = extractedFiles,
            extractedBytes = guard.totalExtractedBytes,
            skippedUnsafeEntries = guard.rejectedEntries,
            targetFolderName = ""
        )
    }

    /**
     * Tests single-file GZIP stream CRC-32 integrity and security byte limits.
     */
    suspend fun testSingleGzipIntegrity(
        input: InputStream,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()
    ): ArchiveIntegrityReport {
        val guard = ArchiveExtractionGuard(policy)
        val buffer = ByteArray(BUFFER_BYTES)
        var totalOut = 0L
        return try {
            GZIPInputStream(BufferedInputStream(input, BUFFER_BYTES), BUFFER_BYTES).use { gzis ->
                while (true) {
                    coroutineContext.ensureActive()
                    val n = gzis.read(buffer)
                    if (n <= 0) break
                    totalOut += n
                    guard.recordBytesWritten(n, totalOut, -1L)
                }
            }
            ArchiveIntegrityReport(
                format = ArchiveFormat.GZIP,
                isValid = true,
                entriesChecked = 1,
                totalUncompressedBytes = totalOut
            )
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            ArchiveIntegrityReport(
                format = ArchiveFormat.GZIP,
                isValid = false,
                entriesChecked = 0,
                totalUncompressedBytes = totalOut,
                errorMessage = t.message ?: "GZIP stream is corrupted or exceeds safety limit."
            )
        }
    }

    /**
     * Decompresses a single-file `.gz` stream safely with [ArchiveExtractionGuard] byte limits.
     */
    suspend fun extractSingleGzip(
        input: InputStream,
        output: OutputStream,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy(),
        onProgress: (extractedBytes: Long) -> Unit = {}
    ): Long {
        val guard = ArchiveExtractionGuard(policy)
        val buffer = ByteArray(BUFFER_BYTES)
        var totalOut = 0L
        GZIPInputStream(BufferedInputStream(input, BUFFER_BYTES), BUFFER_BYTES).use { gzis ->
            BufferedOutputStream(output, BUFFER_BYTES).use { bos ->
                while (true) {
                    coroutineContext.ensureActive()
                    val n = gzis.read(buffer)
                    if (n <= 0) break
                    totalOut += n
                    guard.recordBytesWritten(n, totalOut, -1L)
                    bos.write(buffer, 0, n)
                    onProgress(totalOut)
                }
                bos.flush()
            }
        }
        return totalOut
    }

    /**
     * Creates a valid POSIX USTAR `.tar` or `.tar.gz` archive from [sources].
     */
    suspend fun createTar(
        sources: List<ArchiveSourceItem>,
        output: OutputStream,
        gzip: Boolean,
        onProgress: (currentName: String, completedFiles: Int, bytesProcessed: Long) -> Unit = { _, _, _ -> }
    ): Int {
        val buffer = ByteArray(BUFFER_BYTES)
        var completedFiles = 0
        var bytesProcessed = 0L

        val bufferedOut = BufferedOutputStream(output, BUFFER_BYTES)
        val tarOut: OutputStream = if (gzip) GZIPOutputStream(bufferedOut, BUFFER_BYTES) else bufferedOut

        tarOut.use { out ->
            for (src in sources) {
                coroutineContext.ensureActive()
                val rawPath = src.relativePath.replace('\\', '/').trimStart('/')
                if (rawPath.isEmpty()) continue
                val tarPath = if (src.isDirectory && !rawPath.endsWith("/")) "$rawPath/" else rawPath

                val pathBytes = tarPath.toByteArray(Charsets.UTF_8)
                if (pathBytes.size > 100) {
                    // Emit GNU LongName ('L') metadata block before the actual header
                    val longPayload = pathBytes + byteArrayOf(0)
                    val longHeader = buildUstarHeader(
                        path = "././@LongLink",
                        sizeBytes = longPayload.size.toLong(),
                        lastModifiedMs = src.lastModifiedMs,
                        typeFlag = 'L'.code.toByte()
                    )
                    out.write(longHeader)
                    out.write(longPayload)
                    writePadding(out, longPayload.size.toLong())
                }

                val entrySize = if (src.isDirectory) 0L else src.sizeBytes.coerceAtLeast(0L)
                if (entrySize > MAX_USTAR_FILE_SIZE_BYTES) {
                    throw IOException(
                        "File \"$tarPath\" exceeds the POSIX USTAR 8 GiB single-entry size limit."
                    )
                }
                val header = buildUstarHeader(
                    path = tarPath,
                    sizeBytes = entrySize,
                    lastModifiedMs = src.lastModifiedMs,
                    typeFlag = if (src.isDirectory) '5'.code.toByte() else '0'.code.toByte()
                )
                out.write(header)

                if (!src.isDirectory) {
                    val displayName = tarPath.substringAfterLast('/')
                    onProgress(displayName, completedFiles, bytesProcessed)
                    val inStream = src.openStream?.invoke()
                        ?: throw IllegalStateException("Missing stream for \"$tarPath\".")
                    var writtenForEntry = 0L
                    BufferedInputStream(inStream, BUFFER_BYTES).use { bis ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = bis.read(buffer)
                            if (n <= 0) break
                            out.write(buffer, 0, n)
                            writtenForEntry += n
                            bytesProcessed += n
                            onProgress(displayName, completedFiles, bytesProcessed)
                        }
                    }
                    if (writtenForEntry != src.sizeBytes) {
                        throw IOException("Source size changed during TAR write for \"$displayName\".")
                    }
                    writePadding(out, writtenForEntry)
                    completedFiles++
                    onProgress(displayName, completedFiles, bytesProcessed)
                }
            }

            // Standard TAR end-of-archive marker: two consecutive 512-byte zero blocks
            out.write(ByteArray(TAR_BLOCK_SIZE * 2))
            out.flush()
        }
        return completedFiles
    }

    private fun buildUstarHeader(
        path: String,
        sizeBytes: Long,
        lastModifiedMs: Long,
        typeFlag: Byte
    ): ByteArray {
        val header = ByteArray(TAR_BLOCK_SIZE)
        val pathBytes = path.toByteArray(Charsets.UTF_8)
        System.arraycopy(pathBytes, 0, header, 0, minOf(pathBytes.size, 100))

        val mode = if (typeFlag == '5'.code.toByte()) "0000755" else "0000644"
        writeAscii(header, 100, mode, 8)
        writeAscii(header, 108, "0000000", 8) // uid
        writeAscii(header, 116, "0000000", 8) // gid
        writeOctal(header, 124, sizeBytes, 12)
        val mtimeSec = (lastModifiedMs / 1000L).coerceAtLeast(0L)
        writeOctal(header, 136, mtimeSec, 12)

        // Checksum field filled with spaces during computation
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        header[156] = typeFlag

        writeAscii(header, 257, "ustar", 6)
        header[263] = '0'.code.toByte()
        header[264] = '0'.code.toByte()

        var sum = 0L
        for (b in header) sum += (b.toInt() and 0xFF)
        val checksumStr = sum.toString(8).padStart(6, '0')
        writeAscii(header, 148, checksumStr, 7)
        header[155] = ' '.code.toByte()
        return header
    }

    private fun verifyHeaderChecksum(header: ByteArray) {
        val stored = parseOctal(header, 148, 8)
        var unsignedSum = 0L
        var signedSum = 0L
        for (i in 0 until TAR_BLOCK_SIZE) {
            val b = if (i in 148 until 156) ' '.code.toByte() else header[i]
            unsignedSum += (b.toInt() and 0xFF)
            signedSum += b.toInt()
        }
        if (stored != unsignedSum && stored != signedSum) {
            throw IOException("Invalid TAR header checksum (expected $stored, computed $unsignedSum).")
        }
    }

    private fun parseHeader(header: ByteArray, overridePath: String?): ParsedTarHeader {
        val namePart = readNullTerminatedUtf8(header, 0, 100)
        val prefixPart = readNullTerminatedUtf8(header, 345, 155)
        val combinedName = overridePath ?: if (prefixPart.isNotEmpty()) "$prefixPart/$namePart" else namePart
        val size = parseOctal(header, 124, 12).coerceAtLeast(0L)
        val mtimeSec = parseOctal(header, 136, 12).coerceAtLeast(0L)
        val typeFlag = header[156]
        val typeChar = typeFlag.toInt().toChar()
        val isDir = typeChar == '5' || combinedName.endsWith("/")
        val isLink = typeChar == '1' || typeChar == '2'
        return ParsedTarHeader(
            path = combinedName,
            sizeBytes = size,
            lastModifiedMs = mtimeSec * 1000L,
            typeFlag = typeFlag,
            isDirectory = isDir,
            isSymlinkOrHardlink = isLink
        )
    }

    private suspend fun readMetaPayloadString(
        stream: InputStream,
        size: Long,
        guard: ArchiveExtractionGuard? = null
    ): String {
        if (size <= 0L) return ""
        val capped = size.coerceIn(0L, 64 * 1024L).toInt()
        val bytes = ByteArray(capped)
        val read = readFullyOrEof(stream, bytes)
        if (read < capped) {
            throw EOFException("Unexpected end of TAR metadata payload (expected $capped bytes, read $read).")
        }
        if (read > 0) guard?.recordBytesScanned(read)
        if (size > capped) skipBytesExact(stream, size - capped, guard)
        return String(bytes, 0, read, Charsets.UTF_8).trimEnd('\u0000')
    }

    private fun parsePaxPath(paxText: String): String? {
        for (line in paxText.split('\n')) {
            val spaceIdx = line.indexOf(' ')
            if (spaceIdx > 0) {
                val kv = line.substring(spaceIdx + 1)
                if (kv.startsWith("path=")) {
                    return kv.removePrefix("path=")
                }
            }
        }
        return null
    }

    private fun readNullTerminatedUtf8(buf: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val max = (offset + length).coerceAtMost(buf.size)
        while (end < max && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, Charsets.UTF_8)
    }

    internal fun parseOctal(buf: ByteArray, offset: Int, length: Int): Long {
        var result = 0L
        var i = offset
        val end = (offset + length).coerceAtMost(buf.size)
        while (i < end && (buf[i] == ' '.code.toByte() || buf[i] == 0.toByte())) i++
        while (i < end) {
            val b = buf[i]
            if (b == ' '.code.toByte() || b == 0.toByte()) break
            val c = b.toInt().toChar()
            if (c in '0'..'7') {
                if (result > (Long.MAX_VALUE ushr 3)) {
                    throw IOException("Malformed TAR header: octal numeric field overflows 64-bit integer.")
                }
                result = (result shl 3) + (c - '0')
            } else {
                throw IOException("Malformed TAR header: invalid octal digit '$c'.")
            }
            i++
        }
        return result
    }

    private fun writeAscii(buf: ByteArray, offset: Int, text: String, maxLen: Int) {
        val bytes = text.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, buf, offset, minOf(bytes.size, maxLen))
    }

    private fun writeOctal(buf: ByteArray, offset: Int, value: Long, fieldLen: Int) {
        val digits = fieldLen - 1
        val oct = value.toString(8).padStart(digits, '0').takeLast(digits)
        writeAscii(buf, offset, oct, digits)
        buf[offset + digits] = 0
    }

    private fun writePadding(out: OutputStream, bytesWritten: Long) {
        val rem = (bytesWritten % TAR_BLOCK_SIZE).toInt()
        if (rem != 0) {
            out.write(ByteArray(TAR_BLOCK_SIZE - rem))
        }
    }

    private suspend fun skipPadding(stream: InputStream, payloadSize: Long, guard: ArchiveExtractionGuard? = null) {
        if (payloadSize <= 0L) return
        val rem = (payloadSize % TAR_BLOCK_SIZE)
        if (rem != 0L) {
            skipBytesExact(stream, TAR_BLOCK_SIZE - rem, guard)
        }
    }

    private suspend fun skipBytesExact(stream: InputStream, count: Long, guard: ArchiveExtractionGuard? = null) {
        var remaining = count.coerceAtLeast(0L)
        val discard = ByteArray(8192)
        while (remaining > 0L) {
            coroutineContext.ensureActive()
            val toRead = minOf(discard.size.toLong(), remaining).toInt()
            val n = stream.read(discard, 0, toRead)
            if (n <= 0) {
                throw EOFException("Unexpected end of TAR payload or padding ($remaining byte(s) missing).")
            }
            remaining -= n
            guard?.recordBytesScanned(n)
        }
    }

    private fun readFullyOrEof(stream: InputStream, dest: ByteArray): Int {
        var total = 0
        while (total < dest.size) {
            val n = stream.read(dest, total, dest.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun isAllZero(block: ByteArray): Boolean = block.all { it == 0.toByte() }
}

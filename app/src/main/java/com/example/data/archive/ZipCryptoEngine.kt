package com.example.data.archive

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.coroutines.coroutineContext

/**
 * Encryption classification for a ZIP archive entry.
 */
enum class ZipEncryptionKind {
    NONE,
    TRADITIONAL_PKWARE,
    WINZIP_AES_UNSUPPORTED
}

/**
 * Summary of encryption state across a ZIP container.
 */
data class ZipEncryptionSummary(
    val hasEncryptedEntries: Boolean,
    val hasTraditionalPkware: Boolean,
    val hasWinZipAes: Boolean,
    val entries: List<ArchiveEntryInfo>
)

/**
 * Thrown when an encrypted ZIP password is missing, incorrect, or uses an unsupported scheme (WinZip AES).
 */
class ZipPasswordException(
    message: String,
    val isUnsupportedAes: Boolean = false
) : IOException(message)

/**
 * Pure-Kotlin PKWARE Traditional ZIP Crypto (ZipCrypto) cipher & streaming local-header reader/extractor.
 *
 * - Zero external Maven dependencies, zero NDK/JNI.
 * - Supports decrypting & extracting traditional PKWARE password-protected ZIP entries (`STORE` & `DEFLATE`)
 *   using a bounded 64 KiB buffer and [ArchiveExtractionGuard] Zip-Slip + bomb protection.
 * - Explicitly detects WinZip AES (`method == 99` or extra field `0x9901`) and fails honestly with a clear message.
 * - Passwords are kept strictly in memory (`CharArray` / ephemeral `ByteArray`) and NEVER persisted to disk.
 */
object ZipCryptoEngine {

    private const val STREAM_BUFFER_BYTES = 64 * 1024
    private const val SIG_LOCAL_FILE_HEADER = 0x04034B50
    private const val SIG_DATA_DESCRIPTOR = 0x08074B50
    private const val SIG_CENTRAL_DIR_HEADER = 0x02014B50
    private const val SIG_END_OF_CENTRAL_DIR = 0x06054B50
    private const val FLAG_ENCRYPTED = 0x0001
    private const val FLAG_DATA_DESCRIPTOR = 0x0008
    private const val FLAG_UTF8 = 0x0800
    private const val METHOD_STORED = 0
    private const val METHOD_DEFLATED = 8
    private const val METHOD_WINZIP_AES = 99
    private const val EXTRA_ID_WINZIP_AES = 0x9901

    // Standard IEEE 802.3 CRC-32 lookup table used by PKWARE ZipCrypto key schedule
    private val CRC32_TABLE: IntArray = IntArray(256).apply {
        for (n in 0 until 256) {
            var c = n
            for (k in 0 until 8) {
                c = if ((c and 1) != 0) {
                    0xEDB88320.toInt() xor (c ushr 1)
                } else {
                    c ushr 1
                }
            }
            this[n] = c
        }
    }

    /**
     * Stateful PKWARE ZipCrypto stream cipher.
     */
    internal class ZipCryptoCipher(passwordBytes: ByteArray) {
        private var key0: Int = 0x12345678
        private var key1: Int = 0x23456789
        private var key2: Int = 0x34567890

        init {
            for (b in passwordBytes) {
                updateKeys(b.toInt() and 0xFF)
            }
        }

        private fun crc32Step(oldCrc: Int, byteVal: Int): Int {
            return (oldCrc ushr 8) xor CRC32_TABLE[(oldCrc xor byteVal) and 0xFF]
        }

        private fun updateKeys(plainByte: Int) {
            key0 = crc32Step(key0, plainByte and 0xFF)
            key1 = (key1 + (key0 and 0xFF)) * 134775813 + 1
            key2 = crc32Step(key2, (key1 ushr 24) and 0xFF)
        }

        private fun decryptKeyByte(): Int {
            val temp = (key2 or 2) and 0xFFFF
            return ((temp * (temp xor 1)) ushr 8) and 0xFF
        }

        fun decryptByte(cipherByte: Int): Int {
            val plain = (cipherByte xor decryptKeyByte()) and 0xFF
            updateKeys(plain)
            return plain
        }

        fun encryptByte(plainByte: Int): Int {
            val cipher = (plainByte xor decryptKeyByte()) and 0xFF
            updateKeys(plainByte and 0xFF)
            return cipher
        }
    }

    private data class RawZipRecord(
        val name: String,
        val flags: Int,
        val method: Int,
        val dosTime: Int,
        val dosDate: Int,
        val crc32: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val encryptionKind: ZipEncryptionKind,
        val localHeaderOffset: Long
    )

    /**
     * Inspects a ZIP file's Central Directory (preferred, falls back to local headers) without extracting data,
     * identifying encrypted entries and distinguishing Traditional PKWARE vs. WinZip AES.
     */
    suspend fun inspectZip(
        openStream: () -> InputStream,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy()
    ): ZipEncryptionSummary {
        val rawBytes = openStream().use { input ->
            // Read bounded central directory via streaming to locate EOCD safely.
            // For very large ZIPs (> 128 MiB), fall back to ZipInputStream inspection if unencrypted.
            readBoundedOrNull(input, maxBytes = 128 * 1024 * 1024)
        }
        if (rawBytes == null) {
            // Very large ZIP (> 32 MiB): inspect via standard streaming ZipArchiveEngine
            val entries = openStream().use { ZipArchiveEngine.listEntries(it, policy) }
            val anyEnc = entries.any { it.isEncrypted }
            return ZipEncryptionSummary(
                hasEncryptedEntries = anyEnc,
                hasTraditionalPkware = anyEnc,
                hasWinZipAes = false,
                entries = entries
            )
        }

        val guard = ArchiveExtractionGuard(policy)
        val records = parseCentralDirectory(rawBytes, policy)
        var hasTraditional = false
        var hasAes = false
        val entries = records.mapNotNull { rec ->
            coroutineContext.ensureActive()
            if (rec.encryptionKind == ZipEncryptionKind.TRADITIONAL_PKWARE) hasTraditional = true
            if (rec.encryptionKind == ZipEncryptionKind.WINZIP_AES_UNSUPPORTED) hasAes = true
            val isDir = rec.name.endsWith("/")
            val validated = guard.validateEntryPath(rec.name)
            val safePath = when (validated) {
                is EntryValidationResult.Safe -> validated.normalizedRelativePath.ifEmpty { rec.name.trimStart('/') }
                is EntryValidationResult.Rejected -> rec.name.trimStart('/')
            }
            ArchiveEntryInfo(
                path = safePath,
                name = safePath.substringAfterLast('/').ifEmpty { safePath },
                isDirectory = isDir,
                uncompressedSizeBytes = rec.uncompressedSize.coerceAtLeast(0L),
                compressedSizeBytes = rec.compressedSize.coerceAtLeast(0L),
                lastModifiedMs = dosTimeToMillis(rec.dosTime, rec.dosDate),
                isEncrypted = rec.encryptionKind != ZipEncryptionKind.NONE
            )
        }

        return ZipEncryptionSummary(
            hasEncryptedEntries = hasTraditional || hasAes,
            hasTraditionalPkware = hasTraditional,
            hasWinZipAes = hasAes,
            entries = entries
        )
    }

    /**
     * Extracts a password-protected Traditional PKWARE ZIP archive with full Zip-Slip & archive-bomb protection.
     */
    suspend fun extractEncryptedZip(
        openStream: () -> InputStream,
        password: CharArray,
        selectedPaths: Set<String>? = null,
        policy: ArchiveSecurityPolicy = ArchiveSecurityPolicy(),
        ensureDirectory: suspend (List<String>) -> Unit,
        writeFileEntry: suspend (List<String>, suspend (OutputStream) -> Unit) -> Unit,
        onProgress: (currentName: String, completedFiles: Int, extractedBytes: Long) -> Unit = { _, _, _ -> }
    ): ArchiveExtractionResult {
        val zipBytes = openStream().use { readBoundedOrNull(it, maxBytes = 256 * 1024 * 1024) }
            ?: throw ZipPasswordException(
                "Password-protected ZIP exceeds the 256 MB in-memory decryption safety cap."
            )

        val records = parseCentralDirectory(zipBytes, policy)
        if (records.any { it.encryptionKind == ZipEncryptionKind.WINZIP_AES_UNSUPPORTED }) {
            throw ZipPasswordException(
                "This ZIP uses WinZip AES encryption, which is not supported in the offline pure-Kotlin engine. Standard PKWARE ZIP passwords are supported.",
                isUnsupportedAes = true
            )
        }

        val guard = ArchiveExtractionGuard(policy)
        val encodedPwd = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(password))
        val pwdBytes = ByteArray(encodedPwd.remaining()).also { encodedPwd.get(it) }
        if (encodedPwd.hasArray()) {
            encodedPwd.array().fill(0)
        }
        var totalExtractedBytes = 0L
        var extractedFiles = 0
        var skippedUnsafe = 0
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        val decryptInBuf = ByteArray(STREAM_BUFFER_BYTES)

        try {
            for (record in records) {
                coroutineContext.ensureActive()
                guard.recordEntryOpened()
                val isDir = record.name.endsWith("/")
                val validated = guard.validateEntryPath(record.name)
                if (validated !is EntryValidationResult.Safe) {
                    skippedUnsafe++
                    continue
                }
                val safePath = validated.normalizedRelativePath
                val segments = validated.segments
                if (segments.isEmpty()) continue
                if (selectedPaths != null && safePath !in selectedPaths && !isDir) {
                    continue
                }

                if (isDir) {
                    if (selectedPaths == null || safePath in selectedPaths) {
                        ensureDirectory(segments)
                    }
                    continue
                }

                // Locate local file header & data payload (64-bit overflow safe)
                val lfhOffsetLong = record.localHeaderOffset
                if (lfhOffsetLong < 0L || lfhOffsetLong + 30L > zipBytes.size.toLong()) {
                    throw IOException("Corrupt ZIP local header offset for \"${record.name}\".")
                }
                val lfhOffset = lfhOffsetLong.toInt()
                val lfh = ByteBuffer.wrap(zipBytes, lfhOffset, 30).slice().order(ByteOrder.LITTLE_ENDIAN)
                if (lfh.getInt(0) != SIG_LOCAL_FILE_HEADER) {
                    throw IOException("Invalid ZIP local header signature for \"${record.name}\".")
                }
                val lfhNameLen = lfh.getShort(26).toInt() and 0xFFFF
                val lfhExtraLen = lfh.getShort(28).toInt() and 0xFFFF
                val dataStartLong = lfhOffsetLong + 30L + lfhNameLen.toLong() + lfhExtraLen.toLong()
                val compLenLong = record.compressedSize
                if (dataStartLong < 0L || compLenLong < 0L || dataStartLong + compLenLong > zipBytes.size.toLong()) {
                    throw IOException("Truncated ZIP payload for \"${record.name}\".")
                }
                val dataStart = dataStartLong.toInt()
                val compLen = compLenLong.toInt()

                val isEncrypted = record.encryptionKind == ZipEncryptionKind.TRADITIONAL_PKWARE
                val cipher = if (isEncrypted) ZipCryptoCipher(pwdBytes) else null
                var payloadOffset = dataStart
                var payloadLength = compLen

                if (isEncrypted && cipher != null) {
                    if (payloadLength < 12) {
                        throw ZipPasswordException("Corrupt encrypted entry header in \"${record.name}\".")
                    }
                    var lastHeaderPlain = 0
                    for (i in 0 until 12) {
                        lastHeaderPlain = cipher.decryptByte(zipBytes[payloadOffset + i].toInt() and 0xFF)
                    }
                    val expectedCheck = if ((record.flags and FLAG_DATA_DESCRIPTOR) != 0) {
                        (record.dosTime ushr 8) and 0xFF
                    } else {
                        ((record.crc32 ushr 24) and 0xFFL).toInt()
                    }
                    if (lastHeaderPlain != expectedCheck) {
                        throw ZipPasswordException("Incorrect ZIP password for \"${record.name}\".")
                    }
                    payloadOffset += 12
                    payloadLength -= 12
                }

                val crcVerifier = CRC32()
                var entryOutBytes = 0L

                writeFileEntry(segments) { out ->
                    when (record.method) {
                        METHOD_STORED -> {
                            var pos = 0
                            while (pos < payloadLength) {
                                coroutineContext.ensureActive()
                                val chunk = minOf(buffer.size, payloadLength - pos)
                                if (cipher != null) {
                                    for (i in 0 until chunk) {
                                        buffer[i] = cipher.decryptByte(zipBytes[payloadOffset + pos + i].toInt() and 0xFF).toByte()
                                    }
                                } else {
                                    zipBytes.copyInto(buffer, 0, payloadOffset + pos, payloadOffset + pos + chunk)
                                }
                                entryOutBytes += chunk
                                totalExtractedBytes += chunk
                                guard.recordBytesWritten(
                                    chunkBytes = chunk,
                                    entryExtractedSoFar = entryOutBytes,
                                    entryCompressedSize = record.compressedSize
                                )
                                crcVerifier.update(buffer, 0, chunk)
                                out.write(buffer, 0, chunk)
                                pos += chunk
                                onProgress(safePath, extractedFiles, totalExtractedBytes)
                            }
                        }

                        METHOD_DEFLATED -> {
                            val inflater = Inflater(true)
                            try {
                                var pos = 0
                                while (!inflater.finished()) {
                                    coroutineContext.ensureActive()
                                    if (inflater.needsInput()) {
                                        if (pos >= payloadLength) break
                                        val chunk = minOf(decryptInBuf.size, payloadLength - pos)
                                        if (cipher != null) {
                                            for (i in 0 until chunk) {
                                                decryptInBuf[i] = cipher.decryptByte(
                                                    zipBytes[payloadOffset + pos + i].toInt() and 0xFF
                                                ).toByte()
                                            }
                                        } else {
                                            zipBytes.copyInto(decryptInBuf, 0, payloadOffset + pos, payloadOffset + pos + chunk)
                                        }
                                        inflater.setInput(decryptInBuf, 0, chunk)
                                        pos += chunk
                                    }
                                    val n = inflater.inflate(buffer)
                                    if (n > 0) {
                                        entryOutBytes += n
                                        totalExtractedBytes += n
                                        guard.recordBytesWritten(
                                            chunkBytes = n,
                                            entryExtractedSoFar = entryOutBytes,
                                            entryCompressedSize = record.compressedSize
                                        )
                                        crcVerifier.update(buffer, 0, n)
                                        out.write(buffer, 0, n)
                                        onProgress(safePath, extractedFiles, totalExtractedBytes)
                                    } else if (inflater.needsDictionary()) {
                                        break
                                    }
                                }
                            } catch (e: java.util.zip.DataFormatException) {
                                throw ZipPasswordException(
                                    "Incorrect ZIP password or corrupt compressed stream in \"${record.name}\"."
                                )
                            } finally {
                                inflater.end()
                                decryptInBuf.fill(0)
                            }
                        }

                        else -> throw IOException("Unsupported ZIP compression method ${record.method} in \"${record.name}\".")
                    }
                }

                if (record.crc32 != 0L && crcVerifier.value != record.crc32) {
                    throw ZipPasswordException("CRC mismatch for \"${record.name}\" — wrong password or corrupted archive.")
                }

                extractedFiles++
                onProgress(safePath, extractedFiles, totalExtractedBytes)
            }
        } finally {
            pwdBytes.fill(0)
        }

        return ArchiveExtractionResult(
            extractedFiles = extractedFiles,
            extractedBytes = totalExtractedBytes,
            skippedUnsafeEntries = skippedUnsafe,
            targetFolderName = ""
        )
    }

    /**
     * Pure-Kotlin helper that produces a valid Traditional PKWARE password-protected ZIP byte array
     * (used for round-trip JVM tests and offline encrypted ZIP creation).
     */
    fun createEncryptedZip(
        entries: Map<String, ByteArray>,
        password: CharArray,
        deflate: Boolean = true
    ): ByteArray {
        val pwdBytes = String(password).toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        val centralDir = ByteArrayOutputStream()
        var entryCount = 0

        try {
            for ((rawName, plainData) in entries) {
                val nameBytes = rawName.toByteArray(Charsets.UTF_8)
                val crc = CRC32().apply { update(plainData) }.value
                val rawPayload = if (deflate) deflateRaw(plainData) else plainData
                val method = if (deflate) METHOD_DEFLATED else METHOD_STORED
                val flags = FLAG_ENCRYPTED or FLAG_UTF8

                // Build 12-byte PKWARE encryption header (11 salt bytes + 1 CRC high-byte verifier)
                val cipher = ZipCryptoCipher(pwdBytes)
                val encryptedBody = ByteArray(12 + rawPayload.size)
                val checkByte = ((crc ushr 24) and 0xFFL).toInt()
                for (i in 0 until 11) {
                    val salt = ((i * 37 + rawName.length * 13 + 0x5A) and 0xFF)
                    encryptedBody[i] = cipher.encryptByte(salt).toByte()
                }
                encryptedBody[11] = cipher.encryptByte(checkByte).toByte()
                for (i in rawPayload.indices) {
                    encryptedBody[12 + i] = cipher.encryptByte(rawPayload[i].toInt() and 0xFF).toByte()
                }

                val localOffset = out.size()
                val lfh = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
                lfh.putInt(SIG_LOCAL_FILE_HEADER)
                lfh.putShort(20) // version needed 2.0
                lfh.putShort(flags.toShort())
                lfh.putShort(method.toShort())
                lfh.putShort(0) // dos time
                lfh.putShort(0x5421.toShort()) // dos date (2022-01-01)
                lfh.putInt(crc.toInt())
                lfh.putInt(encryptedBody.size)
                lfh.putInt(plainData.size)
                lfh.putShort(nameBytes.size.toShort())
                lfh.putShort(0) // extra len

                out.write(lfh.array())
                out.write(nameBytes)
                out.write(encryptedBody)

                val cdh = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
                cdh.putInt(SIG_CENTRAL_DIR_HEADER)
                cdh.putShort(20) // version made by
                cdh.putShort(20) // version needed
                cdh.putShort(flags.toShort())
                cdh.putShort(method.toShort())
                cdh.putShort(0) // dos time
                cdh.putShort(0x5421.toShort()) // dos date
                cdh.putInt(crc.toInt())
                cdh.putInt(encryptedBody.size)
                cdh.putInt(plainData.size)
                cdh.putShort(nameBytes.size.toShort())
                cdh.putShort(0) // extra len
                cdh.putShort(0) // comment len
                cdh.putShort(0) // disk number
                cdh.putShort(0) // internal attrs
                cdh.putInt(0)   // external attrs
                cdh.putInt(localOffset)

                centralDir.write(cdh.array())
                centralDir.write(nameBytes)
                entryCount++
            }

            val cdOffset = out.size()
            val cdBytes = centralDir.toByteArray()
            out.write(cdBytes)

            val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
            eocd.putInt(SIG_END_OF_CENTRAL_DIR)
            eocd.putShort(0)
            eocd.putShort(0)
            eocd.putShort(entryCount.toShort())
            eocd.putShort(entryCount.toShort())
            eocd.putInt(cdBytes.size)
            eocd.putInt(cdOffset)
            eocd.putShort(0)
            out.write(eocd.array())
            return out.toByteArray()
        } finally {
            pwdBytes.fill(0)
        }
    }

    private fun deflateRaw(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        try {
            deflater.setInput(input)
            deflater.finish()
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) baos.write(buf, 0, n) else break
            }
            return baos.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun parseCentralDirectory(
        zipBytes: ByteArray,
        policy: ArchiveSecurityPolicy
    ): List<RawZipRecord> {
        if (zipBytes.size < 22) throw EOFException("File is too small to be a valid ZIP archive.")

        // Search backwards up to 65,557 bytes for EOCD signature 0x06054B50
        val minSearch = (zipBytes.size - 22 - 65535).coerceAtLeast(0)
        var eocdPos = -1
        for (pos in (zipBytes.size - 22) downTo minSearch) {
            if (readIntLe(zipBytes, pos) == SIG_END_OF_CENTRAL_DIR) {
                eocdPos = pos
                break
            }
        }
        if (eocdPos < 0) throw IOException("ZIP End-of-Central-Directory record not found.")

        val eocd = ByteBuffer.wrap(zipBytes, eocdPos, 22).slice().order(ByteOrder.LITTLE_ENDIAN)
        val totalEntries = eocd.getShort(10).toInt() and 0xFFFF
        val cdSize = eocd.getInt(12).toLong() and 0xFFFFFFFFL
        val cdOffset = eocd.getInt(16).toLong() and 0xFFFFFFFFL

        if (cdOffset < 0 || cdOffset + cdSize > zipBytes.size) {
            throw IOException("Corrupt ZIP Central Directory bounds.")
        }

        val records = mutableListOf<RawZipRecord>()
        var cursor = cdOffset.toInt()
        val end = (cdOffset + cdSize).toInt()
        var count = 0

        while (cursor + 46 <= end && count < totalEntries) {
            count++
            if (count > policy.maxEntryCount) {
                throw ArchiveSecurityException(
                    ArchiveSecurityViolation.MAX_ENTRIES_EXCEEDED,
                    "ZIP exceeds maximum entry safety limit (${policy.maxEntryCount})."
                )
            }
            val cdh = ByteBuffer.wrap(zipBytes, cursor, 46).slice().order(ByteOrder.LITTLE_ENDIAN)
            if (cdh.getInt(0) != SIG_CENTRAL_DIR_HEADER) break

            val flags = cdh.getShort(8).toInt() and 0xFFFF
            val method = cdh.getShort(10).toInt() and 0xFFFF
            val dosTime = cdh.getShort(12).toInt() and 0xFFFF
            val dosDate = cdh.getShort(14).toInt() and 0xFFFF
            val crc = cdh.getInt(16).toLong() and 0xFFFFFFFFL
            val compSize = cdh.getInt(20).toLong() and 0xFFFFFFFFL
            val uncompSize = cdh.getInt(24).toLong() and 0xFFFFFFFFL
            val nameLen = cdh.getShort(28).toInt() and 0xFFFF
            val extraLen = cdh.getShort(30).toInt() and 0xFFFF
            val commentLen = cdh.getShort(32).toInt() and 0xFFFF
            val localOffset = cdh.getInt(42).toLong() and 0xFFFFFFFFL

            val nameStart = cursor + 46
            if (nameStart + nameLen + extraLen + commentLen > zipBytes.size) break

            val charset = if ((flags and FLAG_UTF8) != 0) Charsets.UTF_8 else Charsets.ISO_8859_1
            val name = String(zipBytes, nameStart, nameLen, charset)
            val hasAesExtra = hasExtraFieldId(zipBytes, nameStart + nameLen, extraLen, EXTRA_ID_WINZIP_AES)

            val encKind = when {
                (flags and FLAG_ENCRYPTED) == 0 -> ZipEncryptionKind.NONE
                method == METHOD_WINZIP_AES || hasAesExtra -> ZipEncryptionKind.WINZIP_AES_UNSUPPORTED
                else -> ZipEncryptionKind.TRADITIONAL_PKWARE
            }

            records.add(
                RawZipRecord(
                    name = name,
                    flags = flags,
                    method = method,
                    dosTime = dosTime,
                    dosDate = dosDate,
                    crc32 = crc,
                    compressedSize = compSize,
                    uncompressedSize = uncompSize,
                    encryptionKind = encKind,
                    localHeaderOffset = localOffset
                )
            )
            cursor = nameStart + nameLen + extraLen + commentLen
        }
        return records
    }

    private fun hasExtraFieldId(data: ByteArray, offset: Int, length: Int, targetId: Int): Boolean {
        var pos = offset
        val limit = (offset + length).coerceAtMost(data.size)
        while (pos + 4 <= limit) {
            val id = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
            val size = (data[pos + 2].toInt() and 0xFF) or ((data[pos + 3].toInt() and 0xFF) shl 8)
            if (id == targetId) return true
            pos += 4 + size
        }
        return false
    }

    private fun readIntLe(buf: ByteArray, off: Int): Int {
        return (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or
            ((buf[off + 3].toInt() and 0xFF) shl 24)
    }

    private fun readBoundedOrNull(input: InputStream, maxBytes: Int): ByteArray? {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            baos.write(buf, 0, n)
        }
        return baos.toByteArray()
    }

    private fun dosTimeToMillis(dosTime: Int, dosDate: Int): Long {
        if (dosDate == 0 && dosTime == 0) return 0L
        val year = ((dosDate ushr 9) and 0x7F) + 1980
        val month = ((dosDate ushr 5) and 0x0F).coerceIn(1, 12)
        val day = (dosDate and 0x1F).coerceIn(1, 31)
        val hour = ((dosTime ushr 11) and 0x1F).coerceIn(0, 23)
        val minute = ((dosTime ushr 5) and 0x3F).coerceIn(0, 59)
        val second = ((dosTime and 0x1F) * 2).coerceIn(0, 59)
        return java.util.GregorianCalendar(year, month - 1, day, hour, minute, second).timeInMillis
    }
}

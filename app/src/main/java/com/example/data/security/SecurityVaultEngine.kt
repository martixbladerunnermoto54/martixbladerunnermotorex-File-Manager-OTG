package com.example.data.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.Immutable
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Immutable
data class FileSignatureReport(
    val fileName: String,
    val detectedType: String,
    val magicHex: String,
    val suspiciousWarning: String?
)

/**
 * Security & Credential Vault utilities:
 * - Android Keystore AES-256-GCM encryption for optional WebDAV/server credentials (zero plaintext storage)
 * - Magic-byte file signature inspection (not a full antivirus — honestly labeled)
 * - Suspicious double-extension warning (e.g., invoice.pdf.apk)
 */
object SecurityVaultEngine {
    private const val KEY_ALIAS = "bladerunner_otg_vault_key"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encryptSecret(plaintext: String): Result<String> = runCatching {
        if (plaintext.isEmpty()) return@runCatching ""
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val packed = ByteArray(1 + iv.size + ciphertext.size)
        packed[0] = iv.size.toByte()
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(ciphertext, 0, packed, 1 + iv.size, ciphertext.size)
        Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    fun decryptSecret(encoded: String): Result<String> = runCatching {
        if (encoded.isEmpty()) return@runCatching ""
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size > 1) { "Corrupted encrypted secret payload." }
        val ivLen = packed[0].toInt() and 0xFF
        require(ivLen in 12..16 && 1 + ivLen < packed.size) { "Invalid IV length in encrypted secret." }
        val iv = packed.copyOfRange(1, 1 + ivLen)
        val ciphertext = packed.copyOfRange(1 + ivLen, packed.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    fun inspectFileSignature(file: File): FileSignatureReport {
        val header = ByteArray(16)
        val readCount = runCatching {
            FileInputStream(file).use { it.read(header) }
        }.getOrDefault(0).coerceAtLeast(0)
        val slice = header.copyOf(readCount)
        val hex = slice.joinToString(" ") { String.format(Locale.US, "%02X", it) }
        val detected = classifyMagicBytes(slice)
        val warning = detectSuspiciousExtension(file.name, detected)
        return FileSignatureReport(
            fileName = file.name,
            detectedType = detected,
            magicHex = hex.ifBlank { "(empty)" },
            suspiciousWarning = warning
        )
    }

    fun classifyMagicBytes(bytes: ByteArray): String {
        if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() && bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()) {
            return "ZIP / APK / DOCX / XLSX / PPTX container"
        }
        if (bytes.size >= 4 && bytes[0] == 0x25.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x44.toByte() && bytes[3] == 0x46.toByte()) {
            return "PDF Document"
        }
        if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) {
            return "PNG Image"
        }
        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return "JPEG Image"
        }
        if (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) {
            return "GZIP Archive"
        }
        if (bytes.size >= 3 && bytes[0] == 0x42.toByte() && bytes[1] == 0x5A.toByte() && bytes[2] == 0x68.toByte()) {
            return "BZIP2 Archive"
        }
        if (bytes.size >= 4 && bytes[0] == 0x7F.toByte() && bytes[1] == 0x45.toByte() && bytes[2] == 0x4C.toByte() && bytes[3] == 0x46.toByte()) {
            return "ELF Binary / Native Executable"
        }
        if (bytes.size >= 6 && bytes[0] == 0x37.toByte() && bytes[1] == 0x7A.toByte() && bytes[2] == 0xBC.toByte() && bytes[3] == 0xAF.toByte()) {
            return "7-Zip Archive"
        }
        if (bytes.size >= 6 && bytes[0] == 0x52.toByte() && bytes[1] == 0x61.toByte() && bytes[2] == 0x72.toByte() && bytes[3] == 0x21.toByte()) {
            return "RAR Archive"
        }
        if (bytes.size >= 12 && String(bytes.copyOfRange(0, 4), Charsets.US_ASCII) == "RIFF" &&
            String(bytes.copyOfRange(8, 12), Charsets.US_ASCII) == "WEBP"
        ) {
            return "WebP Image"
        }
        if (bytes.size >= 4 && String(bytes.copyOfRange(0, 4), Charsets.US_ASCII) == "GIF8") {
            return "GIF Image"
        }
        return "Unknown / Plain Text"
    }

    fun detectSuspiciousExtension(fileName: String, detectedType: String): String? {
        val lower = fileName.lowercase(Locale.US)
        val riskyExec = listOf(".apk", ".sh", ".dex", ".jar", ".exe", ".bat", ".scr")
        val decoyDocs = listOf(".pdf", ".jpg", ".jpeg", ".png", ".txt", ".docx", ".xlsx", ".mp4", ".mp3")
        val matchedExec = riskyExec.firstOrNull { lower.endsWith(it) }
        if (matchedExec != null) {
            val stem = lower.removeSuffix(matchedExec)
            if (decoyDocs.any { stem.endsWith(it) }) {
                return "Warning: Double extension detected ($fileName). Disguised executable or installer."
            }
        }
        if (detectedType.startsWith("ELF") && decoyDocs.any { lower.endsWith(it) }) {
            return "Warning: Binary executable header masked with a document/media extension."
        }
        return null
    }
}

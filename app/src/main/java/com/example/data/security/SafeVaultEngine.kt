package com.example.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.compose.runtime.Immutable
import com.example.data.compat.PlatformCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Immutable
data class VaultEntry(
    val id: String,
    val originalName: String,
    val mimeType: String,
    val originalSizeBytes: Long,
    val lockedAtMs: Long,
    val originalUriString: String
)

/**
 * Pure-Kotlin AES-256-GCM cryptographic primitives & PBKDF2-SHA256 PIN hashing.
 * 100% JVM unit-testable and compatible from Android 8.0 (API 26) through Android 17 (API 37).
 */
object VaultCrypto {
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ITERATIONS = 30_000
    private const val PBKDF2_KEY_BITS = 256
    private const val KEYSTORE_ALIAS = "bladerunner_otg_vault_aes256_v1"

    fun generateSaltHex(bytes: Int = 16): String {
        val raw = ByteArray(bytes)
        SecureRandom().nextBytes(raw)
        return raw.joinToString("") { "%02x".format(it) }
    }

    fun hashPin(pin: String, saltHex: String): String {
        val spec = PBEKeySpec(pin.toCharArray(), saltHex.toByteArray(Charsets.UTF_8), PBKDF2_ITERATIONS, PBKDF2_KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val derived = factory.generateSecret(spec).encoded
        spec.clearPassword()
        return derived.joinToString("") { "%02x".format(it) }
    }

    fun verifyPin(pin: String, saltHex: String, expectedHashHex: String): Boolean {
        if (pin.isEmpty() || saltHex.isEmpty() || expectedHashHex.isEmpty()) return false
        val actual = hashPin(pin, saltHex)
        return MessageDigest.isEqual(
            actual.toByteArray(Charsets.UTF_8),
            expectedHashHex.toByteArray(Charsets.UTF_8)
        )
    }

    fun generateRawAes256Key(): SecretKey {
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        return keyGen.generateKey()
    }

    fun encryptBytes(key: SecretKey, plainBytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = ByteArray(GCM_IV_LENGTH)
        SecureRandom().nextBytes(iv)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val encrypted = cipher.doFinal(plainBytes)
        return iv + encrypted
    }

    fun decryptBytes(key: SecretKey, ivPlusCiphertext: ByteArray): ByteArray {
        require(ivPlusCiphertext.size > GCM_IV_LENGTH) { "Corrupted encrypted vault payload." }
        val iv = ivPlusCiphertext.copyOfRange(0, GCM_IV_LENGTH)
        val ciphertext = ivPlusCiphertext.copyOfRange(GCM_IV_LENGTH, ivPlusCiphertext.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    /**
     * Resolves hardware-backed AndroidKeyStore AES-256-GCM key on API 26+ (Android 8–17),
     * falling back cleanly to a private derived key if KeyStore hardware is unavailable.
     */
    fun getOrCreateAndroidVaultKey(context: Context): SecretKey {
        if (PlatformCompat.supportsKeyStoreAes256Gcm()) {
            val keystoreResult = runCatching {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
                if (existing != null) return@runCatching existing

                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                val builder = KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(false)
                kg.init(builder.build())
                kg.generateKey()
            }.getOrNull()
            if (keystoreResult != null) return keystoreResult
        }

        // App-private fallback key for emulators/API 24-25 lacking KeyStore GCM support
        val keyFile = File(context.filesDir, ".vault_key.bin")
        val keyBytes = if (keyFile.exists() && keyFile.length() == 32L) {
            keyFile.readBytes()
        } else {
            val generated = ByteArray(32).also { SecureRandom().nextBytes(it) }
            keyFile.writeBytes(generated)
            generated
        }
        return SecretKeySpec(keyBytes, "AES")
    }
}

/**
 * Offline AES-256-GCM Encrypted Safe Folder storage manager.
 */
class SafeVaultEngine(private val context: Context) {

    private val vaultDir: File
        get() = File(context.filesDir, "safe_vault").apply { if (!exists()) mkdirs() }

    private val manifestFile: File
        get() = File(vaultDir, "manifest.idx")

    suspend fun listEntries(): List<VaultEntry> = withContext(Dispatchers.IO) {
        if (!manifestFile.exists()) return@withContext emptyList()
        manifestFile.readLines(Charsets.UTF_8)
            .mapNotNull { line -> parseManifestLine(line) }
            .filter { File(vaultDir, "${it.id}.enc").exists() }
            .sortedByDescending { it.lockedAtMs }
    }

    suspend fun lockFile(
        sourceStream: InputStream,
        displayName: String,
        mimeType: String,
        originalSizeBytes: Long,
        originalUriString: String
    ): Result<VaultEntry> = withContext(Dispatchers.IO) {
        runCatching {
            val plain = sourceStream.use { it.readBytes() }
            val key = VaultCrypto.getOrCreateAndroidVaultKey(context)
            val encrypted = VaultCrypto.encryptBytes(key, plain)
            val id = UUID.randomUUID().toString().replace("-", "").take(16)
            val outFile = File(vaultDir, "$id.enc")
            outFile.writeBytes(encrypted)

            val entry = VaultEntry(
                id = id,
                originalName = displayName,
                mimeType = mimeType,
                originalSizeBytes = if (originalSizeBytes > 0L) originalSizeBytes else plain.size.toLong(),
                lockedAtMs = System.currentTimeMillis(),
                originalUriString = originalUriString
            )
            val current = listEntries() + entry
            saveManifest(current)
            entry
        }
    }

    suspend fun decryptToOutputStream(entry: VaultEntry, destination: OutputStream): Result<Long> =
        withContext(Dispatchers.IO) {
            runCatching {
                val encFile = File(vaultDir, "${entry.id}.enc")
                require(encFile.exists()) { "Encrypted vault blob not found." }
                val key = VaultCrypto.getOrCreateAndroidVaultKey(context)
                val plain = VaultCrypto.decryptBytes(key, encFile.readBytes())
                destination.use { out ->
                    out.write(plain)
                    out.flush()
                }
                plain.size.toLong()
            }
        }

    suspend fun deleteEntry(entry: VaultEntry): Boolean = withContext(Dispatchers.IO) {
        val blob = File(vaultDir, "${entry.id}.enc")
        if (blob.exists()) blob.delete()
        val remaining = listEntries().filterNot { it.id == entry.id }
        saveManifest(remaining)
        true
    }

    private fun saveManifest(entries: List<VaultEntry>) {
        val lines = entries.map { e ->
            val safeName = e.originalName.replace('|', '_')
            val safeMime = e.mimeType.replace('|', '_')
            val safeUri = e.originalUriString.replace('|', '_')
            "${e.id}|$safeName|$safeMime|${e.originalSizeBytes}|${e.lockedAtMs}|$safeUri"
        }
        manifestFile.writeText(lines.joinToString("\n"), Charsets.UTF_8)
    }

    private fun parseManifestLine(line: String): VaultEntry? {
        val parts = line.split('|')
        if (parts.size < 6) return null
        return VaultEntry(
            id = parts[0],
            originalName = parts[1],
            mimeType = parts[2],
            originalSizeBytes = parts[3].toLongOrNull() ?: 0L,
            lockedAtMs = parts[4].toLongOrNull() ?: 0L,
            originalUriString = parts[5]
        )
    }
}

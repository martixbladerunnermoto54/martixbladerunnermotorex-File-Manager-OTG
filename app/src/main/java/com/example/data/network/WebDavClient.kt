package com.example.data.network

import android.util.Base64
import androidx.compose.runtime.Immutable
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

@Immutable
data class WebDavProfile(
    val id: String,
    val label: String,
    val baseUrl: String,
    val username: String,
    val encryptedPassword: String
)

@Immutable
data class RemoteWebDavEntry(
    val name: String,
    val href: String,
    val isDirectory: Boolean,
    val sizeBytes: Long
)

/**
 * Pure-JDK HTTPS WebDAV client (PROPFIND / GET / PUT / MKCOL / DELETE).
 * Every network call explicitly enforces the user's Offline-Only Mode kill-switch.
 */
object WebDavClient {
    private const val TIMEOUT_MS = 12_000
    private const val BUF_SIZE = 65_536

    fun validateEndpointUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        val lower = trimmed.lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            throw IOException("Endpoint URL must start with https:// (recommended) or http://")
        }
        val parsed = URL(trimmed)
        if (parsed.host.isNullOrBlank()) throw IOException("Invalid server hostname.")
        return trimmed
    }

    fun testConnection(
        endpointUrl: String,
        username: String,
        password: String,
        offlineOnlyMode: Boolean
    ): Result<String> = runCatching {
        ensureOnline(offlineOnlyMode)
        val cleanUrl = validateEndpointUrl(endpointUrl)
        val conn = openConnection(cleanUrl, "PROPFIND", username, password).apply {
            setRequestProperty("Depth", "0")
        }
        try {
            val code = conn.responseCode
            when {
                code in 200..299 -> "Connected (HTTP $code — WebDAV ready)"
                code == 401 -> throw IOException("Authentication failed (HTTP 401). Check username/password.")
                code == 403 -> throw IOException("Access denied (HTTP 403).")
                code == 404 -> throw IOException("Endpoint not found (HTTP 404).")
                else -> throw IOException("Server returned HTTP $code.")
            }
        } finally {
            conn.disconnect()
        }
    }

    private const val MAX_PROPFIND_BYTES = 2 * 1024 * 1024
    private val RESPONSE_BLOCK_REGEX = Regex("(?is)<(?:[a-z0-9]+:)?response[^>]*>(.*?)</(?:[a-z0-9]+:)?response>")
    private val HREF_REGEX = Regex("(?is)<(?:[a-z0-9]+:)?href[^>]*>(.*?)</(?:[a-z0-9]+:)?href>")
    private val COLLECTION_REGEX = Regex("(?is)<(?:[a-z0-9]+:)?collection\\s*/?>")
    private val CONTENT_LENGTH_REGEX = Regex("(?is)<(?:[a-z0-9]+:)?getcontentlength[^>]*>(\\d+)</(?:[a-z0-9]+:)?getcontentlength>")

    fun listFolder(
        endpointUrl: String,
        username: String,
        password: String,
        offlineOnlyMode: Boolean
    ): Result<List<RemoteWebDavEntry>> = runCatching {
        ensureOnline(offlineOnlyMode)
        val cleanUrl = validateEndpointUrl(endpointUrl)
        val conn = openConnection("$cleanUrl/", "PROPFIND", username, password).apply {
            setRequestProperty("Depth", "1")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("PROPFIND failed (HTTP $code).")
            val xml = BufferedInputStream(conn.inputStream, BUF_SIZE).use { input ->
                val baos = java.io.ByteArrayOutputStream()
                val buf = ByteArray(BUF_SIZE)
                var total = 0
                while (total < MAX_PROPFIND_BYTES) {
                    val n = input.read(buf, 0, minOf(buf.size, MAX_PROPFIND_BYTES - total))
                    if (n <= 0) break
                    baos.write(buf, 0, n)
                    total += n
                }
                baos.toString(Charsets.UTF_8.name())
            }
            parsePropfindResponse(xml, cleanUrl)
        } finally {
            conn.disconnect()
        }
    }

    fun downloadFile(
        fileUrl: String,
        destFile: File,
        username: String,
        password: String,
        offlineOnlyMode: Boolean
    ): Result<Long> = runCatching {
        ensureOnline(offlineOnlyMode)
        val cleanUrl = validateEndpointUrl(fileUrl)
        val conn = openConnection(cleanUrl, "GET", username, password)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Download failed (HTTP $code).")
            destFile.parentFile?.mkdirs()
            var written = 0L
            BufferedInputStream(conn.inputStream, BUF_SIZE).use { input ->
                BufferedOutputStream(FileOutputStream(destFile), BUF_SIZE).use { out ->
                    val buf = ByteArray(BUF_SIZE)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        written += n
                    }
                }
            }
            written
        } finally {
            conn.disconnect()
        }
    }

    fun uploadFile(
        destUrl: String,
        sourceFile: File,
        username: String,
        password: String,
        offlineOnlyMode: Boolean
    ): Result<Int> = runCatching {
        ensureOnline(offlineOnlyMode)
        val cleanUrl = validateEndpointUrl(destUrl)
        val conn = openConnection(cleanUrl, "PUT", username, password).apply {
            doOutput = true
            setFixedLengthStreamingMode(sourceFile.length())
        }
        try {
            BufferedInputStream(FileInputStream(sourceFile), BUF_SIZE).use { input ->
                BufferedOutputStream(conn.outputStream, BUF_SIZE).use { out ->
                    val buf = ByteArray(BUF_SIZE)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Upload failed (HTTP $code).")
            code
        } finally {
            conn.disconnect()
        }
    }

    fun parsePropfindResponse(xml: String, baseUrl: String): List<RemoteWebDavEntry> {
        val basePath = runCatching { URL(baseUrl).path.trimEnd('/') }.getOrDefault("")
        return RESPONSE_BLOCK_REGEX.findAll(xml).mapNotNull { match ->
            val block = match.groupValues[1]
            val href = HREF_REGEX.find(block)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
            if (href.trimEnd('/') == basePath || href.trimEnd('/').isEmpty()) return@mapNotNull null
            val isDir = COLLECTION_REGEX.containsMatchIn(block)
            val len = CONTENT_LENGTH_REGEX.find(block)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val rawName = href.trimEnd('/').substringAfterLast('/').ifBlank { href }
            val name = runCatching { java.net.URLDecoder.decode(rawName, Charsets.UTF_8.name()) }.getOrDefault(rawName)
            RemoteWebDavEntry(name = name, href = href, isDirectory = isDir, sizeBytes = len)
        }.toList()
    }

    private fun openConnection(url: String, method: String, user: String, pass: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = TIMEOUT_MS
        conn.readTimeout = TIMEOUT_MS
        if (user.isNotBlank() || pass.isNotBlank()) {
            val token = Base64.encodeToString("$user:$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            conn.setRequestProperty("Authorization", "Basic $token")
        }
        return conn
    }

    private fun ensureOnline(offlineOnlyMode: Boolean) {
        if (offlineOnlyMode) {
            throw IOException("Offline-Only Mode is ON. Disable it in Permissions or Network tab before connecting.")
        }
    }
}

package com.example.data.storage

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Strictly local, non-exported read-only [ContentProvider] that streams files directly from
 * Tier-3 userspace USB OTG drives (NTFS / exFAT / FAT32 / ext4) to external Android video, audio,
 * or document apps (including TCL Android TV media players) via a bounded 64 KiB reliable pipe
 * without copying the entire file to internal storage first.
 */
class OtgStreamContentProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val entry = lookupEntry(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row = Array<Any?>(cols.size) { idx ->
            when (cols[idx]) {
                OpenableColumns.DISPLAY_NAME -> entry.displayName
                OpenableColumns.SIZE -> entry.sizeBytes
                else -> null
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun getType(uri: Uri): String {
        val entry = lookupEntry(uri) ?: return "application/octet-stream"
        val ext = entry.displayName.substringAfterLast('.', "").lowercase(Locale.US)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode.contains("w", ignoreCase = true)) {
            throw SecurityException("Tier-3 OTG stream provider is strictly read-only.")
        }
        val entry = lookupEntry(uri)
            ?: throw FileNotFoundException("Tier-3 OTG stream token expired or USB drive ejected.")

        val pipe = ParcelFileDescriptor.createReliablePipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]

        try {
            streamExecutor.execute {
                var closedWithError = false
                try {
                    entry.streamOpener().use { input ->
                        // Use FileOutputStream(writeEnd.fileDescriptor) so we can call
                        // writeEnd.closeWithError(...) BEFORE closing the ParcelFileDescriptor
                        // on read failure; otherwise AutoCloseOutputStream would close normally
                        // and hide USB disconnects as clean EOF from video players.
                        val out = FileOutputStream(writeEnd.fileDescriptor)
                        val buf = ByteArray(STREAM_BUFFER_BYTES)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                        }
                        out.flush()
                    }
                } catch (e: IOException) {
                    // Consumer closing the read end early (seek/cancel) throws EPIPE — treat cleanly,
                    // while propagating genuine USB read failures via closeWithError().
                    closedWithError = true
                    runCatching { writeEnd.closeWithError(e.message ?: "USB OTG read interrupted") }
                } catch (t: Throwable) {
                    closedWithError = true
                    runCatching { writeEnd.closeWithError(t.message ?: "USB OTG stream error") }
                } finally {
                    if (!closedWithError) {
                        runCatching { writeEnd.close() }
                    }
                }
            }
        } catch (t: Throwable) {
            runCatching { writeEnd.close() }
            runCatching { readEnd.close() }
            throw FileNotFoundException("Unable to start OTG media stream: ${t.message}")
        }
        return readEnd
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private fun lookupEntry(uri: Uri): StreamRegistration? {
        val token = uri.pathSegments.firstOrNull() ?: return null
        return synchronized(activeStreams) { activeStreams[token] }
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 262_144
        private const val MAX_ACTIVE_TOKENS = 64
        private val workerCounter = AtomicInteger(1)

        // Bounded daemon pool starts up to 4 concurrent OTG streams immediately while
        // automatically expiring idle worker threads after 30 seconds.
        private val streamExecutor = ThreadPoolExecutor(
            4,
            4,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(16)
        ) { runnable ->
            Thread(runnable, "br-otg-stream-${workerCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }.apply {
            allowCoreThreadTimeOut(true)
        }

        data class StreamRegistration(
            val deviceId: Int,
            val displayName: String,
            val sizeBytes: Long,
            val streamOpener: () -> InputStream
        )

        // Access-ordered LRU map ensures active TV/phone playback tokens are never wiped
        // when the user opens additional files.
        private val activeStreams = object : LinkedHashMap<String, StreamRegistration>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, StreamRegistration>?): Boolean {
                return size > MAX_ACTIVE_TOKENS
            }
        }

        fun authority(packageName: String): String = "$packageName.otgstream"

        fun registerStream(
            packageName: String,
            deviceId: Int,
            displayName: String,
            sizeBytes: Long,
            streamOpener: () -> InputStream
        ): Uri {
            val token = java.util.UUID.randomUUID().toString()
            synchronized(activeStreams) {
                activeStreams[token] = StreamRegistration(deviceId, displayName, sizeBytes, streamOpener)
            }
            return Uri.Builder()
                .scheme("content")
                .authority(authority(packageName))
                .appendPath(token)
                .appendPath(displayName)
                .build()
        }

        fun revokeDeviceStreams(deviceId: Int) {
            synchronized(activeStreams) {
                val it = activeStreams.entries.iterator()
                while (it.hasNext()) {
                    if (it.next().value.deviceId == deviceId) {
                        it.remove()
                    }
                }
            }
        }
    }
}

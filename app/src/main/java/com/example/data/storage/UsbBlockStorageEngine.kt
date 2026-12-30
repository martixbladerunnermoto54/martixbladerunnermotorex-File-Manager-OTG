package com.example.data.storage

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import com.example.data.FileCategory
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.transfer.TransferVerifier
import com.example.data.usb.NtfsMountMode
import com.example.data.usb.UserspaceFileSystem
import com.example.data.usb.UserspaceFsType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

data class ParsedUsbUri(
    val deviceId: Int,
    val partitionIndex: Int,
    val path: String
)

@Immutable
data class MountedUsbPartition(
    val deviceId: Int,
    val partitionIndex: Int,
    val displayName: String,
    val fsType: UserspaceFsType,
    val totalBytes: Long,
    val freeBytes: Long,
    val isReadOnly: Boolean,
    val isDirtyVolume: Boolean = false,
    val canUnlockNtfsOverride: Boolean = false,
    val ntfsMountMode: NtfsMountMode? = null,
    val rootUri: Uri
)

class UsbBlockStorageEngine(private val context: Context) {

    private val _mountedPartitions = MutableStateFlow<List<MountedUsbPartition>>(emptyList())
    val mountedPartitions: StateFlow<List<MountedUsbPartition>> = _mountedPartitions.asStateFlow()

    private val _connectedUsbDevices = MutableStateFlow<List<UsbDevice>>(emptyList())
    val connectedUsbDevices: StateFlow<List<UsbDevice>> = _connectedUsbDevices.asStateFlow()

    private val mountedSystems = ConcurrentHashMap<String, UserspaceFileSystem>()

    fun refreshConnectedDevices() {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val devices = usbManager.deviceList.values.toList()
        _connectedUsbDevices.value = devices
    }

    fun registerMountedSession(deviceId: Int, partitionIndex: Int, fs: UserspaceFileSystem) {
        val key = "$deviceId:$partitionIndex"
        mountedSystems[key] = fs
        val info = fs.volumeInfo
        val partition = MountedUsbPartition(
            deviceId = deviceId,
            partitionIndex = partitionIndex,
            displayName = info.volumeLabel,
            fsType = info.fsType,
            totalBytes = info.totalBytes,
            freeBytes = info.freeBytes,
            isReadOnly = info.isReadOnly,
            isDirtyVolume = info.ntfsMountMode == NtfsMountMode.READ_ONLY_DIRTY_FALLBACK,
            canUnlockNtfsOverride = info.canForceMountWritable,
            ntfsMountMode = info.ntfsMountMode,
            rootUri = buildUsbUri(deviceId, partitionIndex, "/")
        )
        _mountedPartitions.value = _mountedPartitions.value
            .filterNot { it.deviceId == deviceId && it.partitionIndex == partitionIndex } + partition
    }

    fun unmountPartition(deviceId: Int, partitionIndex: Int) {
        val key = "$deviceId:$partitionIndex"
        mountedSystems.remove(key)?.sync()
        _mountedPartitions.value = _mountedPartitions.value
            .filterNot { it.deviceId == deviceId && it.partitionIndex == partitionIndex }
    }

    fun setUserReadOnlyLock(deviceId: Int, partitionIndex: Int, locked: Boolean): Boolean {
        val key = "$deviceId:$partitionIndex"
        val fs = mountedSystems[key] ?: return false
        val ok = fs.setUserReadOnlyLock(locked)
        if (ok) registerMountedSession(deviceId, partitionIndex, fs)
        return ok
    }

    fun listFiles(dirUri: Uri): Result<List<FileItem>> = runCatching {
        val parsed = parseUsbUri(dirUri) ?: throw IOException("Invalid USB URI")
        val fs = mountedSystems["${parsed.deviceId}:${parsed.partitionIndex}"]
            ?: throw IOException("USB drive is no longer mounted.")
        fs.listDirectory(parsed.path).map { entry ->
            val childUri = buildUsbUri(parsed.deviceId, parsed.partitionIndex, entry.path)
            val mime = if (entry.isDirectory) "vnd.android.document/directory" else "application/octet-stream"
            FileItem(
                uri = childUri,
                uriString = childUri.toString(),
                name = entry.name,
                mimeType = mime,
                sizeBytes = entry.sizeBytes,
                lastModifiedMs = entry.lastModifiedMs,
                isDirectory = entry.isDirectory,
                category = FileFormatting.classifyCategory(entry.name, mime, entry.isDirectory),
                canRead = true,
                canWrite = !fs.volumeInfo.isReadOnly
            )
        }
    }

    fun openInputStream(fileUri: Uri): InputStream? {
        val parsed = parseUsbUri(fileUri) ?: return null
        val fs = mountedSystems["${parsed.deviceId}:${parsed.partitionIndex}"] ?: return null
        return runCatching { fs.openInputStream(parsed.path) }.getOrNull()
    }

    fun writeStreamToUsb(
        parentDirUri: Uri,
        fileName: String,
        inputStream: InputStream,
        expectedSizeBytes: Long = -1L,
        onBytesWritten: (Long) -> Unit = {}
    ): String {
        val parsed = parseUsbUri(parentDirUri) ?: throw IOException("Invalid USB URI")
        val fs = mountedSystems["${parsed.deviceId}:${parsed.partitionIndex}"]
            ?: throw IOException("USB drive is no longer mounted.")

        return synchronized(fs) {
            val uniqueName = uniqueUsbName(fs, parsed.path, fileName)
            val targetPath = if (parsed.path == "/") "/$uniqueName" else "${parsed.path.trimEnd('/')}/$uniqueName"
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                val digestInput = DigestInputStream(inputStream, digest)
                val written = fs.writeFile(parsed.path, uniqueName, digestInput, expectedSizeBytes, onBytesWritten)
                if (expectedSizeBytes >= 0L && written.sizeBytes != expectedSizeBytes) {
                    throw IOException("USB write size mismatch: expected $expectedSizeBytes, wrote ${written.sizeBytes}.")
                }
                if (!fs.sync()) throw IOException("USB drive did not confirm a cache flush after writing.")
                val expectedHash = digest.digest().joinToString("") { "%02x".format(it) }
                val actualHash = fs.openInputStream(written.path).use { TransferVerifier.sha256Hex(it) }
                if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                    throw IOException("USB write SHA-256 verification failed for $uniqueName.")
                }
                uniqueName
            } catch (error: Throwable) {
                val cleanup = runCatching {
                    if (fs.stat(targetPath) != null) {
                        if (!fs.delete(targetPath)) throw IOException("Could not remove incomplete USB output.")
                        if (!fs.sync()) throw IOException("Could not flush USB cleanup.")
                    }
                }
                cleanup.exceptionOrNull()?.let {
                    error.addSuppressed(IOException("A partial USB file may remain at $targetPath.", it))
                }
                throw error
            }
        }
    }

    private fun uniqueUsbName(fs: UserspaceFileSystem, parentPath: String, requestedName: String): String {
        val safeName = FileFormatting.sanitizeName(requestedName)
        fun fullPath(name: String): String =
            if (parentPath == "/") "/$name" else "${parentPath.trimEnd('/')}/$name"
        if (fs.stat(fullPath(safeName)) == null) return safeName

        val dot = safeName.lastIndexOf('.').takeIf { it > 0 }
        val stem = if (dot == null) safeName else safeName.substring(0, dot)
        val extension = if (dot == null) "" else safeName.substring(dot)
        for (index in 1..999) {
            val candidate = "$stem ($index)$extension"
            if (fs.stat(fullPath(candidate)) == null) return candidate
        }
        throw IOException("Could not find a unique USB destination name for $safeName.")
    }

    fun createDirectory(parentDirUri: Uri, name: String) {
        val parsed = parseUsbUri(parentDirUri) ?: throw IOException("Invalid USB URI")
        val fs = mountedSystems["${parsed.deviceId}:${parsed.partitionIndex}"]
            ?: throw IOException("USB drive is no longer mounted.")
        fs.createDirectory(parsed.path, name)
        if (!fs.sync()) throw IOException("USB drive did not confirm a cache flush after creating the folder.")
    }

    fun rename(itemUri: Uri, newName: String): Boolean {
        val parsed = parseUsbUri(itemUri) ?: return false
        val fs = mountedSystems["${parsed.deviceId}:${parsed.partitionIndex}"] ?: return false
        val ok = fs.rename(parsed.path, newName)
        return if (ok) fs.sync() else false
    }

    fun delete(itemUri: Uri): Boolean {
        val parsed = parseUsbUri(itemUri) ?: return false
        val fs = mountedSystems["${parsed.deviceId}:${parsed.partitionIndex}"] ?: return false
        val ok = fs.delete(parsed.path)
        return if (ok) fs.sync() else false
    }

    companion object {
        const val USB_SCHEME = "usb"

        fun buildUsbUri(deviceId: Int, partitionIndex: Int, path: String): Uri {
            val clean = if (path.startsWith("/")) path else "/$path"
            return "$USB_SCHEME://$deviceId/$partitionIndex$clean".toUri()
        }

        fun parseUsbUri(uri: Uri): ParsedUsbUri? {
            if (uri.scheme != USB_SCHEME) return null
            val devId = uri.host?.toIntOrNull() ?: return null
            val segments = uri.pathSegments
            if (segments.isEmpty()) return null
            val partIdx = segments[0].toIntOrNull() ?: return null
            val rest = segments.drop(1)
            val path = if (rest.isEmpty()) "/" else "/" + rest.joinToString("/")
            return ParsedUsbUri(devId, partIdx, path)
        }
    }
}

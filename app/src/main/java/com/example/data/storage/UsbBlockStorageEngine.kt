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
import com.example.data.usb.NtfsMountMode
import com.example.data.usb.UserspaceFileSystem
import com.example.data.usb.UserspaceFsType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.io.InputStream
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
            canUnlockNtfsOverride = info.ntfsMountMode == NtfsMountMode.READ_ONLY_DIRTY_FALLBACK,
            ntfsMountMode = info.ntfsMountMode,
            rootUri = buildUsbUri(deviceId, partitionIndex, "/")
        )
        _mountedPartitions.update { list ->
            list.filterNot { it.deviceId == deviceId && it.partitionIndex == partitionIndex } + partition
        }
    }

    fun unmountPartition(deviceId: Int, partitionIndex: Int) {
        val key = "$deviceId:$partitionIndex"
        mountedSystems.remove(key)?.sync()
        _mountedPartitions.update { list ->
            list.filterNot { it.deviceId == deviceId && it.partitionIndex == partitionIndex }
        }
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
            val mime = UniversalStorageRouter.guessMime(entry.name, entry.isDirectory)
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
    ) {
        val parsed = parseUsbUri(parentDirUri) ?: throw IOException("Invalid USB URI")
        val fs = mountedSystems["${parsed.deviceId}:${parsed.partitionIndex}"]
            ?: throw IOException("USB drive is no longer mounted.")
        if (fs.volumeInfo.isReadOnly) {
            throw IOException("${fs.volumeInfo.volumeLabel} is mounted Read-Only. Write blocked to protect data.")
        }
        fs.writeFile(parsed.path, fileName, inputStream, expectedSizeBytes, onBytesWritten)
        fs.sync()
    }

    fun createDirectory(parentDirUri: Uri, name: String) {
        val parsed = parseUsbUri(parentDirUri) ?: throw IOException("Invalid USB URI")
        val fs = mountedSystems["${parsed.deviceId}:${parsed.partitionIndex}"]
            ?: throw IOException("USB drive is no longer mounted.")
        fs.createDirectory(parsed.path, name)
        fs.sync()
    }

    fun rename(itemUri: Uri, newName: String): Boolean {
        val parsed = parseUsbUri(itemUri) ?: return false
        val fs = mountedSystems["${parsed.deviceId}:${parsed.partitionIndex}"] ?: return false
        val ok = fs.rename(parsed.path, newName)
        if (ok) fs.sync()
        return ok
    }

    fun delete(itemUri: Uri): Boolean {
        val parsed = parseUsbUri(itemUri) ?: return false
        val fs = mountedSystems["${parsed.deviceId}:${parsed.partitionIndex}"] ?: return false
        val ok = fs.delete(parsed.path)
        if (ok) fs.sync()
        return ok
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

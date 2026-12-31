package com.example.data.storage

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import com.example.data.FileFormatting
import com.example.data.FileHashes
import com.example.data.FileItem
import com.example.data.FolderSizeStats
import com.example.data.SavedFolderRoot
import com.example.data.StorageUsageInfo
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.archive.ArchiveExtractionGuard
import com.example.data.archive.ArchiveSecurityPolicy
import com.example.data.usb.NtfsMountMode
import com.example.data.usb.NtfsSafetyReport
import com.example.data.usb.NtfsUserspaceFileSystem
import com.example.data.usb.PartitionScheme
import com.example.data.usb.PartitionTableParser
import com.example.data.usb.PureKotlinUsbBlockBridge
import com.example.data.usb.RawBlockBridge
import com.example.data.usb.RawBlockSession
import com.example.data.usb.StorageCompatibilityEngine
import com.example.data.usb.StorageCompatibilityReport
import com.example.data.usb.UsbHardwareTelemetry
import com.example.data.usb.UsbPartitionDescriptor
import com.example.data.usb.UserspaceFileSystem
import com.example.data.usb.UserspaceFilesystemDetector
import com.example.data.usb.UserspaceFsEntry
import com.example.data.usb.UserspaceFsType
import com.example.data.usb.UserspaceVolumeInfo
import com.example.data.usb.VirtualSandboxFileSystem
import com.example.data.usb.joinPath
import com.example.data.usb.normalizePath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.concurrent.withLock
import kotlin.coroutines.coroutineContext

@Immutable
data class MountedUsbPartitionSummary(
    val deviceId: Int,
    val partitionIndex: Int,
    val rootUri: Uri,
    val displayName: String,
    val vendorProduct: String,
    val usbSpeedLabel: String,
    val partitionScheme: PartitionScheme,
    val fsType: UserspaceFsType,
    val totalBytes: Long,
    val usedBytes: Long,
    val freeBytes: Long,
    val isReadOnly: Boolean,
    val isVirtualSandbox: Boolean,
    val compatibilityReport: StorageCompatibilityReport,
    val isDirtyVolume: Boolean = false,
    val canUnlockNtfsOverride: Boolean = false,
    val ntfsMountMode: NtfsMountMode? = null,
    val ntfsSafetyReport: NtfsSafetyReport? = null
) {
    val usedFraction: Float
        get() = if (totalBytes > 0L) (usedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f) else 0f

    val canToggleUserReadOnly: Boolean
        get() = fsType == UserspaceFsType.NTFS &&
            (ntfsMountMode == NtfsMountMode.READ_WRITE || ntfsMountMode == NtfsMountMode.READ_ONLY_USER_LOCKED)
}

/**
 * Tier-3 Pure-Kotlin Direct USB Host (`usb://`) storage engine implementing [OtgVolumeEngine].
 *
 * URI format: `usb://<deviceId>/<partitionIndex>/<encodedPath>`
 * Example: `usb://1002/0/Movies/Demo.mkv`
 *
 * Also hosts the toggleable **Virtual OTG Test Sandbox** (simulated NTFS, exFAT, and FAT32 drives)
 * so users and reviewers can inspect storage capacity bars, pen-drive vs. device compatibility
 * cards, and >4 GiB FAT32 warnings inside AI Studio's emulator even without physical USB hardware.
 */
class UsbBlockStorageEngine(
    context: Context,
    private val blockBridge: RawBlockBridge = PureKotlinUsbBlockBridge()
) : OtgVolumeEngine {

    private val appContext: Context = context.applicationContext

    private data class MountedPartitionHandle(
        val deviceId: Int,
        val partition: UsbPartitionDescriptor,
        val fs: UserspaceFileSystem,
        val vendorProduct: String,
        val usbSpeedLabel: String,
        val isVirtualSandbox: Boolean,
        val hasOsKernelMount: Boolean,
        val compatibility: StorageCompatibilityReport
    )

    private data class MountedDeviceSession(
        val deviceId: Int,
        val blockSession: RawBlockSession?,
        val mutex: Mutex = Mutex(),
        val ioLock: ReentrantLock = ReentrantLock(),
        val ejected: AtomicBoolean = AtomicBoolean(false),
        val partitions: MutableMap<Int, MountedPartitionHandle> = LinkedHashMap(),
        val isVirtualSandbox: Boolean = false
    ) {
        suspend inline fun <T> withDeviceLock(crossinline block: () -> T): T =
            mutex.withLock {
                ioLock.withLock {
                    if (ejected.get()) throw IOException("USB drive was safely ejected or disconnected.")
                    block()
                }
            }
    }

    private val sessions = ConcurrentHashMap<Int, MountedDeviceSession>()

    private val _mountedPartitions = MutableStateFlow<List<MountedUsbPartitionSummary>>(emptyList())
    val mountedPartitions: StateFlow<List<MountedUsbPartitionSummary>> = _mountedPartitions.asStateFlow()

    private val _isVirtualSandboxEnabled = MutableStateFlow(false)
    val isVirtualSandboxEnabled: StateFlow<Boolean> = _isVirtualSandboxEnabled.asStateFlow()

    /**
     * Mounts a physical USB Mass Storage BOT device using an authorized [UsbDeviceConnection].
     */
    suspend fun mountPhysicalDevice(
        device: UsbDevice,
        connection: UsbDeviceConnection,
        telemetry: UsbHardwareTelemetry?,
        hasOsKernelMount: Boolean
    ): Result<List<MountedUsbPartitionSummary>> = withContext(Dispatchers.IO) {
        var openedSession: RawBlockSession? = null
        var registered = false
        try {
            // Close any previous session for the same deviceId cleanly
            ejectDevice(device.deviceId)

            val session = blockBridge.openBlockDevice(device, connection).getOrThrow()
            openedSession = session
            val partitions = PartitionTableParser.parse(session)
            if (partitions.isEmpty()) {
                return@withContext Result.failure(
                    IOException("No MBR, GPT, or Superfloppy partition found on ${device.productName ?: "USB drive"}.")
                )
            }

            val devSession = MountedDeviceSession(
                deviceId = device.deviceId,
                blockSession = session,
                isVirtualSandbox = false
            )
            val vendorProduct = telemetry?.let { "${it.manufacturerName} ${it.productName}".trim() }
                ?: session.vendorProductLabel
            val speedLabel = telemetry?.speedIndicator ?: "USB Host BOT/SCSI"

            val mountErrors = mutableListOf<String>()
            for (part in partitions) {
                UserspaceFilesystemDetector.detectAndMount(session, part).fold(
                    onSuccess = { fs ->
                        val info = fs.volumeInfo
                        val compat = StorageCompatibilityEngine.evaluate(
                            driveLabel = info.volumeLabel,
                            detectedFs = info.fsType,
                            partitionScheme = part.scheme,
                            hasOsKernelMount = hasOsKernelMount,
                            hasSafAccess = hasOsKernelMount,
                            isWriteProtectedHardware = session.isReadOnly,
                            isVirtualSandbox = false,
                            isDirtyVolumeReadOnly = info.isDirtyVolume && info.isReadOnly
                        )
                        devSession.partitions[part.index] = MountedPartitionHandle(
                            deviceId = device.deviceId,
                            partition = part,
                            fs = fs,
                            vendorProduct = vendorProduct,
                            usbSpeedLabel = speedLabel,
                            isVirtualSandbox = false,
                            hasOsKernelMount = hasOsKernelMount,
                            compatibility = compat
                        )
                    },
                    onFailure = { err ->
                        mountErrors.add(err.message ?: "Unsupported partition ${part.index + 1}")
                    }
                )
            }

            if (devSession.partitions.isEmpty()) {
                return@withContext Result.failure(
                    IOException(
                        mountErrors.joinToString("; ").ifBlank {
                            "USB drive partitions could not be mounted as FAT, exFAT, NTFS, or ext2/3/4."
                        }
                    )
                )
            }

            sessions[device.deviceId] = devSession
            registered = true
            publishMountedSnapshot()
            val created = _mountedPartitions.value.filter { it.deviceId == device.deviceId }
            Result.success(created)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            if (!registered) {
                if (openedSession != null) {
                    runCatching { openedSession.close() }
                } else {
                    runCatching { connection.close() }
                }
            }
        }
    }

    /**
     * Toggles the **Virtual OTG Test Sandbox** (AI Studio Emulator / Preview Mode) containing
     * simulated NTFS (128 GB), exFAT (64 GB), and FAT32 (32 GB, including a >4 GiB test video
     * item to test FAT32 single-file warnings) pen drives.
     */
    suspend fun setVirtualSandboxEnabled(enabled: Boolean): List<MountedUsbPartitionSummary> =
        withContext(Dispatchers.IO) {
            if (!enabled) {
                listOf(SANDBOX_NTFS_ID, SANDBOX_EXFAT_ID, SANDBOX_FAT32_ID).forEach { id ->
                    ejectDeviceInternal(id)
                }
                _isVirtualSandboxEnabled.value = false
                publishMountedSnapshot()
                return@withContext emptyList()
            }

            val ntfsFiles = mapOf(
                "/README_NTFS.txt" to (
                    "Virtual NTFS Pen Drive (Preview Sandbox)\nMounted via Pure-Kotlin Tier-3 Full Read/Write NTFS Driver.\nSupports creating, copying, moving, renaming, deleting, and files > 4 GiB without root.\n".toByteArray() to 176L
                ),
                "/Movies/BladeRunner_4K_Sample.mkv" to (
                    "SAMPLE_MKV_STREAM_PLACEHOLDER".toByteArray() to (5L * 1024L * 1024L * 1024L + 320L * 1024L * 1024L)
                ),
                "/Backups/Phone_Export_Notes.md" to (
                    "# Offline Backup Notes\n- Filesystem: NTFS\n- Mode: Full Read/Write Userspace\n".toByteArray() to 79L
                )
            )
            mountSandboxDrive(
                deviceId = SANDBOX_NTFS_ID,
                vendorProduct = "SanDisk Ultra Dual (Virtual NTFS)",
                speedLabel = "USB 3.1 SuperSpeed (Sandbox)",
                scheme = PartitionScheme.GPT,
                volumeInfo = UserspaceVolumeInfo(
                    fsType = UserspaceFsType.NTFS,
                    volumeLabel = "SANDBOX_NTFS_128G",
                    totalBytes = 128L * 1024L * 1024L * 1024L,
                    freeBytes = 46L * 1024L * 1024L * 1024L,
                    isReadOnly = false,
                    maxSingleFileBytes = null,
                    warningNote = "Virtual NTFS Sandbox • Full Read/Write NTFS userspace bridge (>4 GiB file support).",
                    ntfsMountMode = NtfsMountMode.READ_WRITE,
                    ntfsSafetyReport = NtfsSafetyReport(
                        mountMode = NtfsMountMode.READ_WRITE,
                        flags = emptySet(),
                        diagnosticSummary = "Clean NTFS volume (Virtual Sandbox)."
                    )
                ),
                files = ntfsFiles
            )

            val exfatFiles = mapOf(
                "/README_EXFAT.txt" to (
                    "Virtual exFAT Pen Drive (Preview Sandbox)\nMounted via Pure-Kotlin Tier-3 Full Read/Write exFAT Driver (>4 GiB file support without tapping Android's Format popup).\n".toByteArray() to 146L
                ),
                "/TV_Media/Documentary_HDR.mp4" to (
                    "SAMPLE_EXFAT_VIDEO_STREAM".toByteArray() to (6L * 1024L * 1024L * 1024L)
                ),
                "/Photos/Camera_Test_Info.txt" to (
                    "exFAT supports files larger than 4 GiB natively with full Read/Write.\n".toByteArray() to 70L
                )
            )
            mountSandboxDrive(
                deviceId = SANDBOX_EXFAT_ID,
                vendorProduct = "Samsung BAR Plus (Virtual exFAT)",
                speedLabel = "USB 3.1 SuperSpeed (Sandbox)",
                scheme = PartitionScheme.MBR,
                volumeInfo = UserspaceVolumeInfo(
                    fsType = UserspaceFsType.EXFAT,
                    volumeLabel = "SANDBOX_EXFAT_64G",
                    totalBytes = 64L * 1024L * 1024L * 1024L,
                    freeBytes = 21L * 1024L * 1024L * 1024L,
                    isReadOnly = false,
                    maxSingleFileBytes = null,
                    warningNote = "Virtual exFAT Sandbox • Full Read/Write exFAT userspace bridge (>4 GiB file support)."
                ),
                files = exfatFiles
            )

            val fat32Files = mapOf(
                "/README_FAT32.txt" to (
                    "Virtual FAT32 Pen Drive (Preview Sandbox)\nSupports full Pure-Kotlin Read/Write + automatic 4 GiB - 1 byte single-file warning.\n".toByteArray() to 132L
                ),
                "/Documents/OTG_Checklist.txt" to (
                    "1. Never tap Format on Android system prompt\n2. Use Split/Join for files >= 4 GiB on FAT32\n3. Always tap Safely Eject OTG before unplugging\n".toByteArray() to 143L
                ),
                "/Large_Test_4.6GB_ISO_Warning.iso" to (
                    "VIRTUAL_LARGE_ISO_MARKER".toByteArray() to (4L * 1024L * 1024L * 1024L + 600L * 1024L * 1024L)
                )
            )
            mountSandboxDrive(
                deviceId = SANDBOX_FAT32_ID,
                vendorProduct = "Kingston DataTraveler (Virtual FAT32)",
                speedLabel = "USB 2.0 High-Speed (Sandbox)",
                scheme = PartitionScheme.MBR,
                volumeInfo = UserspaceVolumeInfo(
                    fsType = UserspaceFsType.FAT32,
                    volumeLabel = "SANDBOX_FAT32_32G",
                    totalBytes = 32L * 1024L * 1024L * 1024L,
                    freeBytes = 9L * 1024L * 1024L * 1024L,
                    isReadOnly = false,
                    maxSingleFileBytes = StorageCapabilities.FAT32_MAX_FILE_BYTES,
                    warningNote = "Virtual FAT32 Sandbox • Full Read/Write + 4 GiB single-file limit demonstration."
                ),
                files = fat32Files
            )

            _isVirtualSandboxEnabled.value = true
            publishMountedSnapshot()
            _mountedPartitions.value.filter { it.isVirtualSandbox }
        }

    private fun mountSandboxDrive(
        deviceId: Int,
        vendorProduct: String,
        speedLabel: String,
        scheme: PartitionScheme,
        volumeInfo: UserspaceVolumeInfo,
        files: Map<String, Pair<ByteArray, Long>>
    ) {
        val fs = VirtualSandboxFileSystem(volumeInfo, files)
        val part = UsbPartitionDescriptor(
            index = 0,
            scheme = scheme,
            startLba = 2048L,
            sectorCount = (volumeInfo.totalBytes / 512L).coerceAtLeast(1L),
            typeHint = volumeInfo.fsType.label,
            label = volumeInfo.volumeLabel
        )
        val compat = StorageCompatibilityEngine.evaluate(
            driveLabel = volumeInfo.volumeLabel,
            detectedFs = volumeInfo.fsType,
            partitionScheme = scheme,
            hasOsKernelMount = false,
            hasSafAccess = false,
            isWriteProtectedHardware = false,
            isVirtualSandbox = true
        )
        val devSession = MountedDeviceSession(
            deviceId = deviceId,
            blockSession = null,
            isVirtualSandbox = true
        )
        devSession.partitions[0] = MountedPartitionHandle(
            deviceId = deviceId,
            partition = part,
            fs = fs,
            vendorProduct = vendorProduct,
            usbSpeedLabel = speedLabel,
            isVirtualSandbox = true,
            hasOsKernelMount = false,
            compatibility = compat
        )
        sessions[deviceId] = devSession
    }

    /**
     * Safely flushes SCSI write caches, revokes open stream tokens, closes filesystems,
     * and releases the underlying `UsbDeviceConnection`.
     */
    suspend fun ejectDevice(deviceId: Int): Result<Unit> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            ejectDeviceInternal(deviceId)
            publishMountedSnapshot()
        }
    }

    private suspend fun ejectDeviceInternal(deviceId: Int) {
        val devSession = sessions.remove(deviceId) ?: return
        devSession.ejected.set(true)
        OtgStreamContentProvider.revokeDeviceStreams(deviceId)
        devSession.mutex.withLock {
            devSession.ioLock.withLock {
                devSession.partitions.values.forEach { handle ->
                    runCatching { handle.fs.sync() }
                    runCatching { handle.fs.close() }
                }
                devSession.partitions.clear()
                runCatching { devSession.blockSession?.syncCache() }
                runCatching { devSession.blockSession?.close() }
            }
        }
    }

    suspend fun ejectAllPhysicalDevices() {
        val ids = sessions.values.filter { !it.isVirtualSandbox }.map { it.deviceId }
        for (id in ids) {
            ejectDevice(id)
        }
    }

    /**
     * Per-session "Force Read-Only" toggle for clean NTFS volumes.
     * Dirty, hibernated, or hardware write-protected volumes cannot be unlocked to Read/Write on Android.
     */
    suspend fun setPartitionUserReadOnlyLock(
        deviceId: Int,
        partitionIndex: Int,
        locked: Boolean
    ): Result<MountedUsbPartitionSummary> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val devSession = sessions[deviceId] ?: throw IOException("USB drive is no longer mounted.")
            val handle = devSession.partitions[partitionIndex]
                ?: throw IOException("USB partition ${partitionIndex + 1} is not mounted.")
            val ok = devSession.withDeviceLock {
                when (val fs = handle.fs) {
                    is NtfsUserspaceFileSystem -> {
                        val updated = fs.setUserReadOnlyLock(locked)
                        if (updated) fs.sync()
                        updated
                    }
                    is VirtualSandboxFileSystem -> fs.setUserReadOnlyLock(locked)
                    else -> throw UnsupportedOperationException(
                        "Per-session Force Read-Only toggle is supported on NTFS partitions."
                    )
                }
            }
            if (!ok) {
                throw UnsupportedOperationException(
                    "This NTFS volume is locked Read-Only to protect data (dirty flag, Windows Fast Startup, or hardware lock). Connect it to a Windows PC and run chkdsk to re-enable writing."
                )
            }
            val info = handle.fs.volumeInfo
            val updatedCompat = StorageCompatibilityEngine.evaluate(
                driveLabel = info.volumeLabel,
                detectedFs = info.fsType,
                partitionScheme = handle.partition.scheme,
                hasOsKernelMount = handle.hasOsKernelMount,
                hasSafAccess = handle.hasOsKernelMount,
                isWriteProtectedHardware = devSession.blockSession?.isReadOnly == true,
                isVirtualSandbox = handle.isVirtualSandbox,
                isDirtyVolumeReadOnly = info.isDirtyVolume && info.isReadOnly
            )
            devSession.partitions[partitionIndex] = handle.copy(compatibility = updatedCompat)
            publishMountedSnapshot()
            _mountedPartitions.value.firstOrNull { it.deviceId == deviceId && it.partitionIndex == partitionIndex }
                ?: throw IOException("Partition summary unavailable after updating NTFS lock state.")
        }
    }

    /**
     * Explicit user-initiated override to unlock Read/Write on a dirty/hibernated NTFS drive.
     * Never triggered automatically at mount time; requires explicit tap on "Unlock R/W Override".
     */
    suspend fun unlockNtfsDirtyOverride(
        deviceId: Int,
        partitionIndex: Int
    ): Result<MountedUsbPartitionSummary> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val devSession = sessions[deviceId] ?: throw IOException("USB drive is no longer mounted.")
            val handle = devSession.partitions[partitionIndex]
                ?: throw IOException("USB partition ${partitionIndex + 1} is not mounted.")
            val unlocked = devSession.withDeviceLock {
                when (val fs = handle.fs) {
                    is NtfsUserspaceFileSystem -> fs.enableDirtyOverrideReadWrite()
                    else -> throw UnsupportedOperationException("NTFS dirty override applies only to NTFS partitions.")
                }
            }
            if (!unlocked) {
                throw UnsupportedOperationException(
                    "Unable to unlock Read/Write: drive reports hardware write-protection or incomplete NTFS metadata."
                )
            }
            val info = handle.fs.volumeInfo
            val updatedCompat = StorageCompatibilityEngine.evaluate(
                driveLabel = info.volumeLabel,
                detectedFs = info.fsType,
                partitionScheme = handle.partition.scheme,
                hasOsKernelMount = handle.hasOsKernelMount,
                hasSafAccess = handle.hasOsKernelMount,
                isWriteProtectedHardware = devSession.blockSession?.isReadOnly == true,
                isVirtualSandbox = handle.isVirtualSandbox,
                isDirtyVolumeReadOnly = false
            )
            devSession.partitions[partitionIndex] = handle.copy(compatibility = updatedCompat)
            publishMountedSnapshot()
            _mountedPartitions.value.firstOrNull { it.deviceId == deviceId && it.partitionIndex == partitionIndex }
                ?: throw IOException("Partition summary unavailable after unlocking NTFS override.")
        }
    }

    /**
     * Attempts an atomic same-partition move/rename without copying file bytes (e.g. NTFS/Sandbox).
     * Returns `true` if moved atomically, or `false` if caller should fall back to copy + delete.
     */
    suspend fun moveSamePartition(
        sourceUri: Uri,
        destDirUri: Uri,
        newName: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        StorageSafetyHelpers.runSuspendCatching {
            val src = parseUsbUri(sourceUri) ?: return@runSuspendCatching false
            val dst = parseUsbUri(destDirUri) ?: return@runSuspendCatching false
            if (src.deviceId != dst.deviceId || src.partitionIndex != dst.partitionIndex) {
                return@runSuspendCatching false
            }
            val devSession = sessions[src.deviceId] ?: throw IOException("USB drive ejected.")
            val handle = devSession.partitions[src.partitionIndex] ?: throw IOException("USB partition missing.")
            requireWritable(handle, "moving items")
            val safeName = FileFormatting.sanitizeName(newName)
            val moved = devSession.withDeviceLock {
                val ok = handle.fs.move(src.path, dst.path, safeName)
                if (ok) handle.fs.sync()
                ok
            }
            if (moved) publishMountedSnapshot()
            moved
        }
    }

    private fun publishMountedSnapshot() {
        val list = sessions.values.flatMap { devSession ->
            devSession.partitions.values.map { h ->
                val info = h.fs.volumeInfo
                MountedUsbPartitionSummary(
                    deviceId = h.deviceId,
                    partitionIndex = h.partition.index,
                    rootUri = buildUsbUri(h.deviceId, h.partition.index, "/"),
                    displayName = info.volumeLabel,
                    vendorProduct = h.vendorProduct,
                    usbSpeedLabel = h.usbSpeedLabel,
                    partitionScheme = h.partition.scheme,
                    fsType = info.fsType,
                    totalBytes = info.totalBytes,
                    usedBytes = info.usedBytes,
                    freeBytes = info.freeBytes,
                    isReadOnly = info.isReadOnly,
                    isVirtualSandbox = h.isVirtualSandbox,
                    compatibilityReport = h.compatibility,
                    isDirtyVolume = info.isDirtyVolume,
                    canUnlockNtfsOverride = info.canForceMountWritable,
                    ntfsMountMode = info.ntfsMountMode,
                    ntfsSafetyReport = info.ntfsSafetyReport
                )
            }
        }.sortedWith(compareBy<MountedUsbPartitionSummary> { it.isVirtualSandbox }.thenBy { it.deviceId }.thenBy { it.partitionIndex })
        _mountedPartitions.value = list
    }

    fun openInputStream(uri: Uri): InputStream? {
        val parsed = parseUsbUri(uri) ?: return null
        val devSession = sessions[parsed.deviceId] ?: return null
        if (devSession.ejected.get()) return null
        val handle = devSession.partitions[parsed.partitionIndex] ?: return null
        val delegate = devSession.ioLock.withLock {
            if (devSession.ejected.get()) return null
            handle.fs.openInputStream(parsed.path)
        }
        return LockedUsbInputStream(delegate, devSession)
    }

    /**
     * Synchronizes blocking USB stream reads against [MountedDeviceSession.ioLock] per read call so
     * concurrent directory refreshes or Safe Eject cannot corrupt in-flight SCSI BOT transfers.
     */
    private class LockedUsbInputStream(
        private val delegate: InputStream,
        private val devSession: MountedDeviceSession
    ) : InputStream() {
        private val closed = AtomicBoolean(false)

        override fun read(): Int {
            if (closed.get() || devSession.ejected.get()) {
                throw IOException("USB drive was safely ejected or disconnected.")
            }
            return devSession.ioLock.withLock {
                if (closed.get() || devSession.ejected.get()) {
                    throw IOException("USB drive was safely ejected or disconnected.")
                }
                delegate.read()
            }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (closed.get() || devSession.ejected.get()) {
                throw IOException("USB drive was safely ejected or disconnected.")
            }
            return devSession.ioLock.withLock {
                if (closed.get() || devSession.ejected.get()) {
                    throw IOException("USB drive was safely ejected or disconnected.")
                }
                delegate.read(b, off, len)
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            devSession.ioLock.withLock {
                runCatching { delegate.close() }
            }
        }
    }

    private fun requireWritable(handle: MountedPartitionHandle, operationLabel: String) {
        val info = handle.fs.volumeInfo
        if (info.isReadOnly) {
            when (info.ntfsMountMode) {
                NtfsMountMode.READ_ONLY_DIRTY_FALLBACK -> throw UnsupportedOperationException(
                    "Mounted Read-Only to Protect Data: this NTFS drive was not safely ejected or has Windows Fast Startup enabled. Connect it to a Windows PC and run chkdsk (or safely eject) before $operationLabel."
                )
                NtfsMountMode.READ_ONLY_USER_LOCKED -> throw UnsupportedOperationException(
                    "NTFS drive is locked Read-Only for this session (Force Read-Only is enabled). Disable Force Read-Only in drive options before $operationLabel."
                )
                NtfsMountMode.READ_ONLY_HARDWARE -> throw UnsupportedOperationException(
                    "USB drive is hardware write-protected and does not allow $operationLabel."
                )
                else -> throw UnsupportedOperationException(buildReadOnlyMessage(info.fsType, operationLabel))
            }
        }
    }

    suspend fun writeStreamToUsb(
        parentDirUri: Uri,
        fileName: String,
        inputStream: InputStream,
        expectedSizeBytes: Long,
        onBytesWritten: (Long) -> Unit = {}
    ): UserspaceFsEntry = withContext(Dispatchers.IO) {
        val parsed = parseUsbUri(parentDirUri) ?: throw IOException("Invalid USB destination URI.")
        val devSession = sessions[parsed.deviceId] ?: throw IOException("USB drive is no longer mounted.")
        val handle = devSession.partitions[parsed.partitionIndex]
            ?: throw IOException("USB partition is no longer mounted.")
        requireWritable(handle, "writing files")
        val written = devSession.withDeviceLock {
            val entry = handle.fs.writeFile(parsed.path, fileName, inputStream, expectedSizeBytes, onBytesWritten)
            handle.fs.sync()
            entry
        }
        publishMountedSnapshot()
        written
    }

    suspend fun ensureDirectoryPath(parentDirUri: Uri, segments: List<String>): Uri = withContext(Dispatchers.IO) {
        val parsed = parseUsbUri(parentDirUri) ?: throw IOException("Invalid USB destination URI.")
        val devSession = sessions[parsed.deviceId] ?: throw IOException("USB drive is no longer mounted.")
        val handle = devSession.partitions[parsed.partitionIndex]
            ?: throw IOException("USB partition is no longer mounted.")
        requireWritable(handle, "creating folders")
        val finalPath = devSession.withDeviceLock {
            val path = ensureDirectoryPathLocked(handle.fs, parsed.path, segments)
            handle.fs.sync()
            path
        }
        publishMountedSnapshot()
        buildUsbUri(parsed.deviceId, parsed.partitionIndex, finalPath)
    }

    suspend fun listDirectoryNames(dirUri: Uri): Set<String> = withContext(Dispatchers.IO) {
        val parsed = parseUsbUri(dirUri) ?: return@withContext emptySet()
        val devSession = sessions[parsed.deviceId] ?: return@withContext emptySet()
        val handle = devSession.partitions[parsed.partitionIndex] ?: return@withContext emptySet()
        devSession.withDeviceLock {
            runCatching { handle.fs.listDirectory(parsed.path).map { it.name }.toSet() }
                .getOrDefault(emptySet())
        }
    }

    suspend fun deleteEntryAt(parentDirUri: Uri, fileName: String): Boolean = withContext(Dispatchers.IO) {
        val parsed = parseUsbUri(parentDirUri) ?: return@withContext false
        val devSession = sessions[parsed.deviceId] ?: return@withContext false
        val handle = devSession.partitions[parsed.partitionIndex] ?: return@withContext false
        if (handle.fs.volumeInfo.isReadOnly) return@withContext false
        val targetPath = joinPath(parsed.path, fileName)
        val ok = devSession.withDeviceLock {
            val res = handle.fs.delete(targetPath)
            if (res) handle.fs.sync()
            res
        }
        if (ok) publishMountedSnapshot()
        ok
    }

    private fun ensureDirectoryPathLocked(
        fs: UserspaceFileSystem,
        basePath: String,
        segments: List<String>
    ): String {
        var currentPath = normalizePath(basePath)
        for (rawSeg in segments) {
            val seg = FileFormatting.sanitizeName(rawSeg)
            if (seg.isBlank()) continue
            val existing = runCatching { fs.listDirectory(currentPath) }
                .getOrDefault(emptyList())
                .firstOrNull { it.isDirectory && it.name.equals(seg, ignoreCase = true) }
            currentPath = existing?.path ?: fs.createDirectory(currentPath, seg).path
        }
        return currentPath
    }

    // ========================================================================
    // OtgVolumeEngine Implementation for `usb://` URIs
    // ========================================================================

    override fun takePersistablePermission(treeUri: Uri): Boolean = parseUsbUri(treeUri) != null

    override fun hasPersistedPermission(treeUri: Uri): Boolean {
        val parsed = parseUsbUri(treeUri) ?: return false
        return sessions[parsed.deviceId]?.partitions?.containsKey(parsed.partitionIndex) == true
    }

    override suspend fun resolveSavedRoot(treeUri: Uri): SavedFolderRoot? {
        val parsed = parseUsbUri(treeUri) ?: return null
        val handle = sessions[parsed.deviceId]?.partitions?.get(parsed.partitionIndex) ?: return null
        val info = handle.fs.volumeInfo
        val tag = if (handle.isVirtualSandbox) "${info.volumeLabel} (Sandbox)" else info.volumeLabel
        return SavedFolderRoot(
            treeUri = buildUsbUri(parsed.deviceId, parsed.partitionIndex, "/"),
            uriString = buildUsbUri(parsed.deviceId, parsed.partitionIndex, "/").toString(),
            displayName = tag,
            isRemovableUsb = true
        )
    }

    override suspend fun detectCapabilities(directoryUri: Uri): StorageCapabilities {
        val parsed = parseUsbUri(directoryUri)
            ?: return StorageCapabilities(providerName = "Tier-3 Direct USB", canRead = false, canWrite = false)
        val handle = sessions[parsed.deviceId]?.partitions?.get(parsed.partitionIndex)
            ?: return StorageCapabilities(providerName = "USB Ejected", canRead = false, canWrite = false)
        val info = handle.fs.volumeInfo
        val writable = !info.isReadOnly
        return StorageCapabilities(
            providerName = if (handle.isVirtualSandbox) "Virtual OTG Sandbox (${info.fsType.label})" else "Tier-3 Direct USB (${info.fsType.label})",
            canRead = true,
            canWrite = writable,
            canCreate = writable,
            canRename = writable,
            canDelete = writable,
            supportsCapacityQuery = info.totalBytes > 0L,
            filesystemHint = info.fsType.label,
            maxSingleFileBytes = info.maxSingleFileBytes
        )
    }

    override suspend fun listFiles(directoryUri: Uri): Result<List<FileItem>> = withContext(Dispatchers.IO) {
        try {
            val parsed = parseUsbUri(directoryUri)
                ?: return@withContext Result.failure(IOException("Invalid USB URI."))
            val devSession = sessions[parsed.deviceId]
                ?: return@withContext Result.failure(IOException("USB drive is disconnected or safely ejected."))
            val handle = devSession.partitions[parsed.partitionIndex]
                ?: return@withContext Result.failure(IOException("USB partition ${parsed.partitionIndex + 1} not mounted."))

            val entries = devSession.withDeviceLock {
                handle.fs.listDirectory(parsed.path)
            }
            val items = entries.map { e -> toFileItem(parsed.deviceId, parsed.partitionIndex, e) }
            Result.success(items)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun queryStorageUsage(treeUri: Uri, label: String): StorageUsageInfo? = withContext(Dispatchers.IO) {
        val parsed = parseUsbUri(treeUri) ?: return@withContext null
        val devSession = sessions[parsed.deviceId] ?: return@withContext null
        val handle = devSession.partitions[parsed.partitionIndex] ?: return@withContext null
        val info = runCatching { devSession.withDeviceLock { handle.fs.volumeInfo } }.getOrNull() ?: return@withContext null
        if (info.totalBytes <= 0L) return@withContext null
        val used = info.usedBytes
        val frac = (used.toDouble() / info.totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        StorageUsageInfo(
            totalBytes = info.totalBytes,
            availableBytes = info.freeBytes,
            usedBytes = used,
            usedFraction = frac,
            volumeLabel = "${info.volumeLabel} (${info.fsType.label})"
        )
    }

    override suspend fun createDirectory(parentUri: Uri, rawName: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val parsed = parseUsbUri(parentUri) ?: throw IOException("Invalid USB URI.")
            val devSession = sessions[parsed.deviceId] ?: throw IOException("USB drive ejected.")
            val handle = devSession.partitions[parsed.partitionIndex] ?: throw IOException("Partition missing.")
            requireWritable(handle, "creating folders")
            val safe = FileFormatting.sanitizeName(rawName)
            val created = devSession.withDeviceLock {
                val entry = handle.fs.createDirectory(parsed.path, safe)
                handle.fs.sync()
                entry
            }
            publishMountedSnapshot()
            Result.success(created.name)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun createFile(parentUri: Uri, rawName: String, initialContent: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val parsed = parseUsbUri(parentUri) ?: throw IOException("Invalid USB URI.")
                val devSession = sessions[parsed.deviceId] ?: throw IOException("USB drive ejected.")
                val handle = devSession.partitions[parsed.partitionIndex] ?: throw IOException("Partition missing.")
                requireWritable(handle, "creating files")
                val safe = FileFormatting.sanitizeName(rawName)
                val bytes = initialContent.toByteArray(Charsets.UTF_8)
                val created = devSession.withDeviceLock {
                    val entry = handle.fs.writeFile(
                        parentPath = parsed.path,
                        name = safe,
                        inputStream = ByteArrayInputStream(bytes),
                        expectedSizeBytes = bytes.size.toLong()
                    )
                    handle.fs.sync()
                    entry
                }
                publishMountedSnapshot()
                Result.success(created.name)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    override suspend fun rename(itemUri: Uri, newRawName: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val parsed = parseUsbUri(itemUri) ?: throw IOException("Invalid USB URI.")
            val devSession = sessions[parsed.deviceId] ?: throw IOException("USB drive ejected.")
            val handle = devSession.partitions[parsed.partitionIndex] ?: throw IOException("Partition missing.")
            requireWritable(handle, "renaming items")
            val safe = FileFormatting.sanitizeName(newRawName)
            val ok = devSession.withDeviceLock {
                val res = handle.fs.rename(parsed.path, safe)
                handle.fs.sync()
                res
            }
            Result.success(ok)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun batchRename(
        items: List<FileItem>,
        prefix: String,
        suffix: String,
        appendCounter: Boolean
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            var count = 0
            items.forEachIndexed { idx, item ->
                coroutineContext.ensureActive()
                val newName = FileFormatting.applyBatchRenamePattern(
                    originalName = item.name,
                    isDirectory = item.isDirectory,
                    prefix = prefix,
                    suffix = suffix,
                    index = idx + 1,
                    appendCounter = appendCounter
                )
                if (newName != item.name && rename(item.uri, newName).getOrDefault(false)) {
                    count++
                }
            }
            Result.success(count)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun delete(items: List<FileItem>): Result<Int> = withContext(Dispatchers.IO) {
        try {
            var deleted = 0
            for (item in items) {
                coroutineContext.ensureActive()
                val parsed = parseUsbUri(item.uri) ?: continue
                val devSession = sessions[parsed.deviceId] ?: continue
                val handle = devSession.partitions[parsed.partitionIndex] ?: continue
                requireWritable(handle, "deleting items")
                val ok = devSession.withDeviceLock {
                    val res = handle.fs.delete(parsed.path)
                    handle.fs.sync()
                    res
                }
                if (ok) deleted++
            }
            publishMountedSnapshot()
            Result.success(deleted)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun copyFile(
        items: List<FileItem>,
        destinationDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> = transferItems(items, destinationDirUri, TransferMode.COPY, onProgress)

    override suspend fun moveFile(
        items: List<FileItem>,
        destinationDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> = transferItems(items, destinationDirUri, TransferMode.MOVE, onProgress)

    override suspend fun transferItems(
        items: List<FileItem>,
        destinationDirUri: Uri,
        mode: TransferMode,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val destParsed = parseUsbUri(destinationDirUri) ?: throw IOException("Invalid USB destination URI.")
            val destSession = sessions[destParsed.deviceId] ?: throw IOException("Destination USB drive ejected.")
            val destHandle = destSession.partitions[destParsed.partitionIndex]
                ?: throw IOException("Destination USB partition not mounted.")
            requireWritable(destHandle, "writing files")

            var completed = 0
            val totalFiles = items.size.coerceAtLeast(1)
            val startMs = SystemClock.elapsedRealtime()
            var bytesDone = 0L
            val visitedSourcePaths = HashSet<String>()

            suspend fun copyRecursive(item: FileItem, targetPath: String) {
                coroutineContext.ensureActive()
                val srcParsed = parseUsbUri(item.uri) ?: throw IOException("Invalid USB source URI.")

                if (item.isDirectory) {
                    if (StorageSafetyHelpers.isSameOrDescendantUsbPath(
                            srcDeviceId = srcParsed.deviceId,
                            srcPartition = srcParsed.partitionIndex,
                            srcPath = srcParsed.path,
                            dstDeviceId = destParsed.deviceId,
                            dstPartition = destParsed.partitionIndex,
                            dstPath = targetPath
                        )
                    ) {
                        throw IOException("Cannot transfer folder \"${item.name}\" into itself.")
                    }
                    val visitKey = "${srcParsed.deviceId}:${srcParsed.partitionIndex}:${srcParsed.path}"
                    if (!visitedSourcePaths.add(visitKey)) return

                    val created = destSession.withDeviceLock {
                        destHandle.fs.createDirectory(targetPath, item.name)
                    }
                    val children = listFiles(item.uri).getOrDefault(emptyList())
                    for (child in children) {
                        copyRecursive(child, created.path)
                    }
                    if (mode == TransferMode.MOVE) delete(listOf(item))
                    return
                }

                val srcSession = sessions[srcParsed.deviceId] ?: throw IOException("Source USB drive ejected.")
                val srcHandle = srcSession.partitions[srcParsed.partitionIndex] ?: throw IOException("Source partition missing.")

                val progressEmitter: (Long) -> Unit = { written ->
                    val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                    val totalSoFar = TransferPreflightValidator.saturatedAdd(bytesDone, written)
                    onProgress(
                        TransferProgressState(
                            isActive = true,
                            mode = mode,
                            currentFileName = item.name,
                            completedFiles = completed,
                            totalFiles = totalFiles,
                            bytesTransferred = totalSoFar,
                            totalBytes = maxOf(item.sizeBytes, totalSoFar),
                            speedMBps = (totalSoFar / (elapsed / 1000.0)) / (1024.0 * 1024.0),
                            elapsedMs = elapsed
                        )
                    )
                }

                val srcBytes = if (srcSession === destSession) {
                    // Same USB device: stage safely to cacheDir first so reads and writes do not interleave
                    val stageFile = File(appContext.cacheDir, "usb_stage_${System.nanoTime()}.tmp")
                    try {
                        var stagedLen = 0L
                        val buf = ByteArray(BUFFER_SIZE_BYTES)
                        srcSession.withDeviceLock {
                            srcHandle.fs.openInputStream(srcParsed.path).use { input ->
                                BufferedOutputStream(FileOutputStream(stageFile), BUFFER_SIZE_BYTES).use { bos ->
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val read = input.read(buf)
                                        if (read <= 0) break
                                        bos.write(buf, 0, read)
                                        stagedLen += read
                                    }
                                    bos.flush()
                                }
                            }
                        }
                        destSession.withDeviceLock {
                            BufferedInputStream(FileInputStream(stageFile), BUFFER_SIZE_BYTES).use { stagedIn ->
                                destHandle.fs.writeFile(
                                    parentPath = targetPath,
                                    name = item.name,
                                    inputStream = stagedIn,
                                    expectedSizeBytes = stagedLen,
                                    onBytesWritten = progressEmitter
                                )
                            }
                        }
                    } finally {
                        runCatching { stageFile.delete() }
                    }
                } else {
                    // Distinct USB devices: lock in deterministic ascending deviceId order to prevent AB-BA deadlocks
                    val firstSession = if (srcSession.deviceId < destSession.deviceId) srcSession else destSession
                    val secondSession = if (srcSession.deviceId < destSession.deviceId) destSession else srcSession
                    firstSession.mutex.withLock {
                        secondSession.mutex.withLock {
                            firstSession.ioLock.withLock {
                                secondSession.ioLock.withLock {
                                    srcHandle.fs.openInputStream(srcParsed.path).use { input ->
                                        destHandle.fs.writeFile(
                                            parentPath = targetPath,
                                            name = item.name,
                                            inputStream = input,
                                            expectedSizeBytes = item.sizeBytes,
                                            onBytesWritten = progressEmitter
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                bytesDone = TransferPreflightValidator.saturatedAdd(bytesDone, srcBytes.sizeBytes)
                completed++
                if (mode == TransferMode.MOVE) delete(listOf(item))
            }

            for (item in items) {
                copyRecursive(item, destParsed.path)
            }
            destSession.withDeviceLock { destHandle.fs.sync() }
            publishMountedSnapshot()
            Result.success(completed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun compressToZip(
        items: List<FileItem>,
        destinationDirUri: Uri,
        archiveRawName: String,
        onProgress: (TransferProgressState) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        val tempZipFile = File(appContext.cacheDir, "usb_zip_create_${System.nanoTime()}.tmp")
        try {
            val destParsed = parseUsbUri(destinationDirUri) ?: throw IOException("Invalid USB destination URI.")
            val destSession = sessions[destParsed.deviceId] ?: throw IOException("USB drive ejected.")
            val destHandle = destSession.partitions[destParsed.partitionIndex] ?: throw IOException("Partition missing.")
            requireWritable(destHandle, "creating ZIP archives")
            val safeName = FileFormatting.sanitizeName(archiveRawName).let {
                if (it.endsWith(".zip", ignoreCase = true)) it else "$it.zip"
            }
            val outputKey = "${destParsed.deviceId}:${destParsed.partitionIndex}:${joinPath(destParsed.path, safeName)}"
            val visitedDirs = HashSet<String>()
            val buf = ByteArray(BUFFER_SIZE_BYTES)
            val startMs = SystemClock.elapsedRealtime()
            var bytesProcessed = 0L
            var completedFiles = 0

            ZipOutputStream(BufferedOutputStream(FileOutputStream(tempZipFile), BUFFER_SIZE_BYTES)).use { zos ->
                suspend fun addRecursive(item: FileItem, prefix: String) {
                    coroutineContext.ensureActive()
                    val parsed = parseUsbUri(item.uri)
                    val itemKey = parsed?.let { "${it.deviceId}:${it.partitionIndex}:${it.path}" }
                    if (itemKey != null && itemKey == outputKey) return

                    val entryName = if (prefix.isEmpty()) item.name else "$prefix/${item.name}"
                    if (item.isDirectory) {
                        if (itemKey != null && !visitedDirs.add(itemKey)) return
                        zos.putNextEntry(ZipEntry("$entryName/"))
                        zos.closeEntry()
                        val children = listFiles(item.uri).getOrDefault(emptyList())
                        for (child in children) {
                            addRecursive(child, entryName)
                        }
                    } else {
                        val srcSession = parsed?.let { sessions[it.deviceId] }
                        val srcHandle = parsed?.let { srcSession?.partitions?.get(it.partitionIndex) }
                        if (srcSession == null || srcHandle == null) return
                        zos.putNextEntry(ZipEntry(entryName))
                        srcSession.mutex.withLock {
                            srcHandle.fs.openInputStream(parsed.path).use { input ->
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val read = input.read(buf)
                                    if (read <= 0) break
                                    zos.write(buf, 0, read)
                                    bytesProcessed = TransferPreflightValidator.saturatedAdd(bytesProcessed, read.toLong())
                                }
                            }
                        }
                        zos.closeEntry()
                        completedFiles++
                        val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                        onProgress(
                            TransferProgressState(
                                isActive = true,
                                mode = TransferMode.ZIP_COMPRESS,
                                currentFileName = item.name,
                                completedFiles = completedFiles,
                                totalFiles = maxOf(items.size, completedFiles),
                                bytesTransferred = bytesProcessed,
                                totalBytes = bytesProcessed,
                                speedMBps = (bytesProcessed / (1024.0 * 1024.0)) / (elapsed / 1000.0),
                                elapsedMs = elapsed
                            )
                        )
                    }
                }

                for (item in items) {
                    addRecursive(item, "")
                }
            }

            val zipSize = tempZipFile.length()
            destSession.mutex.withLock {
                BufferedInputStream(FileInputStream(tempZipFile), BUFFER_SIZE_BYTES).use { zipIn ->
                    destHandle.fs.writeFile(destParsed.path, safeName, zipIn, zipSize)
                }
                destHandle.fs.sync()
            }
            publishMountedSnapshot()
            Result.success(safeName)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { tempZipFile.delete() }
        }
    }

    override suspend fun extractZip(
        zipItem: FileItem,
        destinationDirUri: Uri,
        onProgress: (TransferProgressState) -> Unit
    ): Result<Int> = withContext(Dispatchers.IO) {
        val tempZipSource = File(appContext.cacheDir, "usb_zip_src_${System.nanoTime()}.tmp")
        try {
            val destParsed = parseUsbUri(destinationDirUri) ?: throw IOException("Invalid USB destination URI.")
            val destSession = sessions[destParsed.deviceId] ?: throw IOException("USB drive ejected.")
            val destHandle = destSession.partitions[destParsed.partitionIndex] ?: throw IOException("Partition missing.")
            requireWritable(destHandle, "extracting ZIP archives")
            val srcParsed = parseUsbUri(zipItem.uri) ?: throw IOException("Invalid USB ZIP URI.")
            val srcSession = sessions[srcParsed.deviceId] ?: throw IOException("Source USB drive ejected.")
            val srcHandle = srcSession.partitions[srcParsed.partitionIndex] ?: throw IOException("Source USB partition missing.")

            // Stage source ZIP to cacheDir first so reading and writing on the same USB drive never deadlock or interleave SCSI BOT commands
            val buf = ByteArray(BUFFER_SIZE_BYTES)
            srcSession.mutex.withLock {
                srcHandle.fs.openInputStream(srcParsed.path).use { rawIn ->
                    BufferedOutputStream(FileOutputStream(tempZipSource), BUFFER_SIZE_BYTES).use { bos ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = rawIn.read(buf)
                            if (n <= 0) break
                            bos.write(buf, 0, n)
                        }
                        bos.flush()
                    }
                }
            }

            val guard = ArchiveExtractionGuard(ArchiveSecurityPolicy())
            var extracted = 0
            var totalWritten = 0L
            val startMs = SystemClock.elapsedRealtime()

            BufferedInputStream(FileInputStream(tempZipSource), BUFFER_SIZE_BYTES).use { rawIn ->
                ZipInputStream(rawIn).use { zis ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val entry = zis.nextEntry ?: break
                        guard.recordEntryOpened()
                        val validation = guard.validateEntryPath(entry.name)
                        if (validation is com.example.data.archive.EntryValidationResult.Rejected) {
                            throw com.example.data.archive.ArchiveSecurityException(
                                validation.code,
                                validation.reason
                            )
                        }
                        val segments = (validation as com.example.data.archive.EntryValidationResult.Safe).segments
                        if (entry.isDirectory) {
                            destSession.mutex.withLock {
                                ensureDirectoryPathLocked(destHandle.fs, destParsed.path, segments)
                            }
                        } else if (segments.isNotEmpty()) {
                            val parentSegments = if (segments.size > 1) segments.dropLast(1) else emptyList()
                            val fileName = FileFormatting.sanitizeName(segments.last())
                            val entryTemp = File(appContext.cacheDir, "usb_zip_entry_${System.nanoTime()}.tmp")
                            try {
                                var entryBytes = 0L
                                BufferedOutputStream(FileOutputStream(entryTemp), BUFFER_SIZE_BYTES).use { entryOut ->
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val read = zis.read(buf)
                                        if (read <= 0) break
                                        entryBytes += read
                                        guard.recordBytesWritten(
                                            chunkBytes = read,
                                            entryExtractedSoFar = entryBytes,
                                            entryCompressedSize = entry.compressedSize
                                        )
                                        entryOut.write(buf, 0, read)
                                        totalWritten = TransferPreflightValidator.saturatedAdd(totalWritten, read.toLong())
                                    }
                                    entryOut.flush()
                                }
                                destSession.mutex.withLock {
                                    val parentUsbPath = ensureDirectoryPathLocked(destHandle.fs, destParsed.path, parentSegments)
                                    BufferedInputStream(FileInputStream(entryTemp), BUFFER_SIZE_BYTES).use { entryIn ->
                                        destHandle.fs.writeFile(parentUsbPath, fileName, entryIn, entryBytes)
                                    }
                                }
                                extracted++
                                val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                                onProgress(
                                    TransferProgressState(
                                        isActive = true,
                                        mode = TransferMode.ZIP_EXTRACT,
                                        currentFileName = fileName,
                                        completedFiles = extracted,
                                        totalFiles = extracted,
                                        bytesTransferred = totalWritten,
                                        totalBytes = maxOf(zipItem.sizeBytes, totalWritten),
                                        speedMBps = (totalWritten / (1024.0 * 1024.0)) / (elapsed / 1000.0),
                                        elapsedMs = elapsed
                                    )
                                )
                            } finally {
                                runCatching { entryTemp.delete() }
                            }
                        }
                        zis.closeEntry()
                    }
                }
            }
            destSession.mutex.withLock { destHandle.fs.sync() }
            publishMountedSnapshot()
            Result.success(extracted)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { tempZipSource.delete() }
        }
    }

    override suspend fun calculateFolderSize(dirUri: Uri): Result<FolderSizeStats> = withContext(Dispatchers.IO) {
        try {
            var totalBytes = 0L
            var files = 0
            var folders = 0
            val visitedPaths = HashSet<String>()
            suspend fun walk(uri: Uri, depth: Int) {
                coroutineContext.ensureActive()
                if (depth > 16) return
                val parsed = parseUsbUri(uri)
                val key = parsed?.let { "${it.deviceId}:${it.partitionIndex}:${it.path}" } ?: uri.toString()
                if (!visitedPaths.add(key)) return
                val children = listFiles(uri).getOrDefault(emptyList())
                for (c in children) {
                    if (c.isDirectory) {
                        folders++
                        walk(c.uri, depth + 1)
                    } else {
                        files++
                        totalBytes = TransferPreflightValidator.saturatedAdd(totalBytes, c.sizeBytes.coerceAtLeast(0L))
                    }
                }
            }
            walk(dirUri, 0)
            Result.success(FolderSizeStats(totalBytes, files, folders))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun computeChecksums(fileUri: Uri): Result<FileHashes> = withContext(Dispatchers.IO) {
        try {
            val stream = openInputStream(fileUri) ?: throw IOException("Unable to open USB file for hashing.")
            val md5 = MessageDigest.getInstance("MD5")
            val sha1 = MessageDigest.getInstance("SHA-1")
            val sha256 = MessageDigest.getInstance("SHA-256")
            val crc32 = java.util.zip.CRC32()
            val buf = ByteArray(BUFFER_SIZE_BYTES)
            stream.use { input ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buf)
                    if (read <= 0) break
                    md5.update(buf, 0, read)
                    sha1.update(buf, 0, read)
                    sha256.update(buf, 0, read)
                    crc32.update(buf, 0, read)
                }
            }
            Result.success(
                FileHashes(
                    md5 = md5.digest().joinToString("") { String.format(java.util.Locale.US, "%02x", it) },
                    sha1 = sha1.digest().joinToString("") { String.format(java.util.Locale.US, "%02x", it) },
                    sha256 = sha256.digest().joinToString("") { String.format(java.util.Locale.US, "%02x", it) },
                    crc32 = String.format(java.util.Locale.US, "%08x", crc32.value)
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun loadDownsampledBitmap(uri: Uri, targetPx: Int, useCache: Boolean): Bitmap? =
        withContext(Dispatchers.IO) {
            StorageSafetyHelpers.runSuspendCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runSuspendCatching null
                var sample = 1
                while (bounds.outWidth / sample > targetPx * 2 || bounds.outHeight / sample > targetPx * 2) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }.getOrNull()
        }

    override suspend fun readTextPreview(uri: Uri, maxBytes: Int): Result<String> = withContext(Dispatchers.IO) {
        try {
            val stream = openInputStream(uri) ?: throw IOException("Unable to read USB file.")
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var remaining = maxBytes
            stream.use { input ->
                while (remaining > 0) {
                    coroutineContext.ensureActive()
                    val r = input.read(buf, 0, minOf(buf.size, remaining))
                    if (r <= 0) break
                    out.write(buf, 0, r)
                    remaining -= r
                }
            }
            Result.success(out.toString(Charsets.UTF_8.name()))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override fun buildOpenFileIntent(item: FileItem): Intent {
        val streamUri = buildLocalStreamUri(item)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(streamUri, item.mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    override fun buildShareFileIntent(item: FileItem): Intent {
        val streamUri = buildLocalStreamUri(item)
        return Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = item.mimeType.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, streamUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            "Share ${item.name}"
        )
    }

    private fun buildLocalStreamUri(item: FileItem): Uri {
        val parsed = parseUsbUri(item.uri)
            ?: return item.uri
        return OtgStreamContentProvider.registerStream(
            packageName = appContext.packageName,
            deviceId = parsed.deviceId,
            displayName = item.name,
            sizeBytes = item.sizeBytes,
            streamOpener = {
                openInputStream(item.uri) ?: throw IOException("USB stream unavailable for ${item.name}")
            }
        )
    }

    private fun toFileItem(deviceId: Int, partitionIndex: Int, entry: UserspaceFsEntry): FileItem {
        val uri = buildUsbUri(deviceId, partitionIndex, entry.path)
        val mime = if (entry.isDirectory) "vnd.android.document/directory" else StorageSafetyHelpers.guessMimeType(entry.name)
        return FileItem(
            uri = uri,
            uriString = uri.toString(),
            name = entry.name,
            mimeType = mime,
            sizeBytes = entry.sizeBytes,
            lastModifiedMs = entry.lastModifiedMs,
            isDirectory = entry.isDirectory,
            category = FileFormatting.classifyCategory(entry.name, mime, entry.isDirectory),
            canRead = true,
            canWrite = !entry.isReadOnly
        )
    }

    data class ParsedUsbUri(
        val deviceId: Int,
        val partitionIndex: Int,
        val path: String
    )

    companion object {
        const val USB_SCHEME = "usb"
        private const val BUFFER_SIZE_BYTES = 65_536
        const val SANDBOX_NTFS_ID = -9001
        const val SANDBOX_EXFAT_ID = -9002
        const val SANDBOX_FAT32_ID = -9003

        fun buildReadOnlyMessage(fsType: UserspaceFsType, operationLabel: String): String =
            "${fsType.label} is mounted Read-Only and does not allow $operationLabel. Copy files to Internal Storage or a FAT32 drive instead."

        fun buildUsbUri(deviceId: Int, partitionIndex: Int, path: String): Uri {
            val norm = normalizePath(path)
            val builder = Uri.Builder()
                .scheme(USB_SCHEME)
                .authority(deviceId.toString())
                .appendPath(partitionIndex.toString())
            if (norm != "/") {
                norm.trim('/').split('/').filter { it.isNotEmpty() }.forEach { seg ->
                    builder.appendPath(seg)
                }
            }
            return builder.build()
        }

        fun parseUsbUri(uri: Uri): ParsedUsbUri? {
            if (uri.scheme != USB_SCHEME) return null
            val deviceId = uri.authority?.toIntOrNull() ?: return null
            val segments = uri.pathSegments
            if (segments.isEmpty()) return null
            val partIdx = segments[0].toIntOrNull() ?: return null
            val path = if (segments.size <= 1) "/" else "/" + segments.drop(1).joinToString("/")
            return ParsedUsbUri(deviceId, partIdx, normalizePath(path))
        }
    }
}

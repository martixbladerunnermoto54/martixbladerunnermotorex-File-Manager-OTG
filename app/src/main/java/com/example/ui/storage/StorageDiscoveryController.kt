package com.example.ui.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.data.analysis.StorageAnalyzer
import com.example.data.storage.DeviceStorageDiscovery
import com.example.data.storage.DiscoveredExternalVolume
import com.example.data.storage.InternalDeviceStorageSummary
import com.example.data.storage.MountedUsbPartitionSummary
import com.example.data.storage.OtgVolumeEngine
import com.example.data.storage.StorageAccessCoordinator
import com.example.data.storage.StorageAccessSnapshot
import com.example.data.storage.StorageVolumeMonitor
import com.example.data.storage.UsbBlockStorageEngine
import com.example.data.usb.RawUsbHardwareInspector
import com.example.data.usb.UsbHardwareTelemetry
import com.example.ui.StorageAnalysisUiState
import com.example.ui.StorageRecoveryBannerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Pure-Kotlin state transitions for pending direct USB OTG mount requests across
 * asynchronous detach and multi-device permission broadcasts.
 */
object UsbPendingMountResolver {
    fun onDeviceDetached(pendingDeviceId: Int?, detachedDeviceId: Int?): Int? {
        if (pendingDeviceId == null) return null
        return if (detachedDeviceId == null || detachedDeviceId == pendingDeviceId) null else pendingDeviceId
    }

    /**
     * Returns `(nextPendingDeviceId, deviceIdToAutoMount)`.
     * Unrelated device permission broadcasts leave a pending mount for another device intact.
     */
    fun onPermissionResult(
        pendingDeviceId: Int?,
        resolvedDeviceId: Int?,
        granted: Boolean
    ): Pair<Int?, Int?> {
        if (pendingDeviceId == null) return null to null
        if (resolvedDeviceId != null && resolvedDeviceId != pendingDeviceId) {
            return pendingDeviceId to null
        }
        return if (granted) null to pendingDeviceId else null to null
    }
}

/**
 * Focused controller owning USB OTG hardware discovery, Tier-3 direct USB BOT/SCSI mounting,
 * Virtual OTG Sandbox toggle, OS storage volume monitoring, storage recovery banners,
 * and bounded storage analysis.
 */
class StorageDiscoveryController(
    context: Context,
    private val volumeEngine: OtgVolumeEngine,
    private val usbBlockEngine: UsbBlockStorageEngine,
    val storageCoordinator: StorageAccessCoordinator,
    private val scope: CoroutineScope,
    private val onUsbDetachedCancelTransfers: () -> Boolean,
    private val isViewingOtgTab: () -> Boolean,
    private val onRefreshActiveDirectory: () -> Unit,
    private val onMountedUsbPartitionReady: (MountedUsbPartitionSummary) -> Unit = {},
    private val onUsbStateChanged: () -> Unit = {},
    private val onNotice: (String) -> Unit
) {
    private val deviceDiscovery = DeviceStorageDiscovery(context, storageCoordinator)
    private val volumeMonitor = StorageVolumeMonitor(context, deviceDiscovery, scope)
    private val storageAnalyzer = StorageAnalyzer(volumeEngine)

    private val _storageAccess = MutableStateFlow(storageCoordinator.currentSnapshot())
    val storageAccess: StateFlow<StorageAccessSnapshot> = _storageAccess.asStateFlow()

    private val _storageRecoveryBanner = MutableStateFlow<StorageRecoveryBannerState?>(null)
    val storageRecoveryBanner: StateFlow<StorageRecoveryBannerState?> = _storageRecoveryBanner.asStateFlow()

    private val _storageAnalysisState = MutableStateFlow<StorageAnalysisUiState?>(null)
    val storageAnalysisState: StateFlow<StorageAnalysisUiState?> = _storageAnalysisState.asStateFlow()

    private var analysisJob: Job? = null
    private var directMountJob: Job? = null
    private var pendingDirectMountDeviceId: Int? = null

    private val usbInspector = RawUsbHardwareInspector(
        context = context,
        onUsbAttached = { info ->
            volumeMonitor.refreshNow()
            if (_storageRecoveryBanner.value?.isUsbDisconnect == true) {
                _storageRecoveryBanner.value = null
            }
            onNotice("OTG CONNECTED: ${info.productName} (${info.deviceRole.label})")
            onUsbStateChanged()
        },
        onUsbDetached = { detachedDeviceId, label ->
            pendingDirectMountDeviceId = UsbPendingMountResolver.onDeviceDetached(
                pendingDeviceId = pendingDirectMountDeviceId,
                detachedDeviceId = detachedDeviceId
            )
            if (directMountJob?.isActive == true) {
                directMountJob?.cancel()
            }
            onNotice("OTG DETACHED: $label")
            val hadActiveTransfer = onUsbDetachedCancelTransfers()
            val shouldRefreshBrowser = isViewingOtgTab() || hadActiveTransfer
            if (shouldRefreshBrowser) {
                _storageRecoveryBanner.value = StorageRecoveryBannerState(
                    title = "USB OTG Disconnected ($label)",
                    message = if (hadActiveTransfer) {
                        "Active transfer was safely cancelled and partial destination files were cleaned up. Reconnect the drive to resume."
                    } else {
                        "External USB drive was detached. Reconnect the drive and mount via Direct USB OTG or SAF when ready."
                    },
                    canRemountSaf = true,
                    isUsbDisconnect = true
                )
            }
            scope.launch {
                if (detachedDeviceId != null) {
                    usbBlockEngine.ejectDevice(detachedDeviceId)
                } else {
                    usbBlockEngine.ejectAllPhysicalDevices()
                }
                volumeMonitor.refreshNow()
                if (shouldRefreshBrowser) {
                    onRefreshActiveDirectory()
                }
                onUsbStateChanged()
            }
        },
        onUsbPermissionResult = { deviceId, deviceName, granted ->
            val (nextPending, autoMountId) = UsbPendingMountResolver.onPermissionResult(
                pendingDeviceId = pendingDirectMountDeviceId,
                resolvedDeviceId = deviceId,
                granted = granted
            )
            pendingDirectMountDeviceId = nextPending
            if (granted) {
                onNotice("USB host access granted for $deviceName")
                if (autoMountId != null) {
                    mountDirectUsbDevice(autoMountId)
                }
            } else {
                onNotice("USB permission declined for $deviceName (SAF browsing still works)")
            }
            onUsbStateChanged()
        }
    )

    val usbDevices: StateFlow<List<UsbHardwareTelemetry>> = usbInspector.connectedDevices
    val isUsbHostSupported: Boolean = usbInspector.isUsbHostSupported
    val internalStorage: StateFlow<InternalDeviceStorageSummary?> = volumeMonitor.internalStorage
    val externalVolumes: StateFlow<List<DiscoveredExternalVolume>> = volumeMonitor.externalVolumes
    val mountedUsbPartitions: StateFlow<List<MountedUsbPartitionSummary>> = usbBlockEngine.mountedPartitions
    val isVirtualSandboxEnabled: StateFlow<Boolean> = usbBlockEngine.isVirtualSandboxEnabled

    fun start() {
        usbInspector.startMonitoring()
        volumeMonitor.start()
    }

    fun stop() {
        usbInspector.stopMonitoring()
        volumeMonitor.stop()
        analysisJob?.cancel()
        directMountJob?.cancel()
    }

    fun refreshAll() {
        _storageAccess.value = storageCoordinator.currentSnapshot()
        usbInspector.refreshDevices()
        volumeMonitor.refreshNow()
    }

    fun refreshVolumesOnly() {
        volumeMonitor.refreshNow()
    }

    fun legacyPermissionsToRequest(): Array<String> = storageCoordinator.legacyPermissionsToRequest()

    fun buildAllFilesAccessSettingsIntent(): Intent = storageCoordinator.buildAllFilesAccessSettingsIntent()

    fun requestUsbHardwarePermission(deviceId: Int) {
        if (!usbInspector.requestUsbPermission(deviceId)) {
            onNotice("USB device is no longer attached.")
        }
    }

    /**
     * Mounts an attached USB Mass Storage device via Tier-3 Pure-Kotlin BOT/SCSI userspace driver.
     * Requests Android `UsbManager` permission first if not yet granted.
     */
    fun mountDirectUsbDevice(deviceId: Int) {
        val telemetry = usbDevices.value.firstOrNull { it.deviceId == deviceId }
        if (telemetry == null) {
            onNotice("USB device is no longer connected.")
            return
        }
        if (!telemetry.hasUsbPermission) {
            pendingDirectMountDeviceId = deviceId
            if (!usbInspector.requestUsbPermission(deviceId)) {
                pendingDirectMountDeviceId = null
                onNotice("Unable to request USB Host permission for ${telemetry.productName}.")
            } else {
                onNotice("Approve USB permission prompt to mount ${telemetry.productName} directly…")
            }
            return
        }

        if (directMountJob?.isActive == true) {
            onNotice("Direct USB mount already in progress…")
            return
        }
        val opened = usbInspector.openAuthorizedUsbDevice(deviceId)
        if (opened == null) {
            onNotice("Unable to open USB connection for ${telemetry.productName}.")
            return
        }
        val (device, connection) = opened
        val hasOsMount = externalVolumes.value.isNotEmpty()
        try {
            directMountJob = scope.launch {
                onNotice("Mounting ${telemetry.productName} via Tier-3 Direct USB OTG…")
                usbBlockEngine.mountPhysicalDevice(device, connection, telemetry, hasOsMount).fold(
                    onSuccess = { partitions ->
                        val first = partitions.firstOrNull()
                        if (first != null) {
                            onNotice("MOUNTED DIRECT OTG: ${first.displayName} (${first.fsType.label} • ${if (first.isReadOnly) "Safe Read-Only" else "Read/Write"})")
                            onMountedUsbPartitionReady(first)
                        }
                    },
                    onFailure = { err ->
                        if (err is CancellationException) throw err
                        onNotice("Direct USB mount failed: ${err.message ?: "Unsupported or busy drive"}")
                    }
                )
            }
        } catch (t: Throwable) {
            runCatching { connection.close() }
            onNotice("Direct USB mount failed: ${t.message ?: "Unable to schedule mount"}")
        }
    }

    fun setNtfsUserReadOnlyLock(deviceId: Int, partitionIndex: Int, locked: Boolean) {
        scope.launch {
            usbBlockEngine.setPartitionUserReadOnlyLock(deviceId, partitionIndex, locked).fold(
                onSuccess = { summary ->
                    val status = if (locked) "Force Read-Only ENABLED" else "Read/Write RESTORED"
                    onNotice("NTFS $status: ${summary.displayName}")
                    onRefreshActiveDirectory()
                    onUsbStateChanged()
                },
                onFailure = { err ->
                    onNotice(err.message ?: "Unable to change NTFS Read-Only lock state.")
                }
            )
        }
    }

    fun unlockNtfsReadWriteOverride(deviceId: Int, partitionIndex: Int) {
        scope.launch {
            usbBlockEngine.unlockNtfsDirtyOverride(deviceId, partitionIndex).fold(
                onSuccess = { summary ->
                    onNotice("NTFS R/W OVERRIDE UNLOCKED: ${summary.displayName} (always Safe Eject before unplugging)")
                    onRefreshActiveDirectory()
                    onUsbStateChanged()
                },
                onFailure = { err ->
                    onNotice("Unable to unlock NTFS Read/Write: ${err.message ?: "Drive may be hardware write-protected"}")
                }
            )
        }
    }

    fun safelyEjectUsbDevice(deviceId: Int) {
        scope.launch {
            usbBlockEngine.ejectDevice(deviceId).fold(
                onSuccess = {
                    onNotice("SAFELY EJECTED OTG: Write caches flushed & USB handle released. Safe to unplug.")
                    onRefreshActiveDirectory()
                },
                onFailure = { err ->
                    onNotice("Eject warning: ${err.message ?: "USB handle closed"}")
                }
            )
        }
    }

    fun toggleVirtualOtgSandbox(enabled: Boolean) {
        scope.launch {
            val drives = usbBlockEngine.setVirtualSandboxEnabled(enabled)
            if (enabled) {
                onNotice("Virtual OTG Sandbox enabled (${drives.size} simulated NTFS / exFAT / FAT32 drives)")
            } else {
                onNotice("Virtual OTG Sandbox disabled")
                onRefreshActiveDirectory()
            }
        }
    }

    fun clearRecoveryBanner() {
        _storageRecoveryBanner.value = null
    }

    fun showAccessLostBanner(explained: String, isOtgTab: Boolean) {
        _storageRecoveryBanner.value = StorageRecoveryBannerState(
            title = "Storage Permission or Drive Access Lost",
            message = explained,
            canRemountSaf = true,
            isUsbDisconnect = isOtgTab
        )
    }

    fun openStorageAnalysis(candidate: Pair<Uri, String>?) {
        if (candidate == null) {
            _storageAnalysisState.value = StorageAnalysisUiState(
                targetLabel = "Storage",
                isScanning = false,
                error = "No browsable storage root yet. Enable Internal Storage access or mount a folder via SAF first."
            )
            return
        }

        val (rootUri, label) = candidate
        analysisJob?.cancel()
        _storageAnalysisState.value = StorageAnalysisUiState(targetLabel = label, isScanning = true)
        analysisJob = scope.launch {
            storageAnalyzer.analyzeVolume(rootUri, label).fold(
                onSuccess = { report ->
                    if (_storageAnalysisState.value != null) {
                        _storageAnalysisState.value = StorageAnalysisUiState(
                            targetLabel = label,
                            isScanning = false,
                            report = report
                        )
                    }
                },
                onFailure = { err ->
                    if (err is CancellationException) return@fold
                    if (_storageAnalysisState.value != null) {
                        _storageAnalysisState.value = StorageAnalysisUiState(
                            targetLabel = label,
                            isScanning = false,
                            error = storageCoordinator.explainStorageError(err, rootUri.toString())
                        )
                    }
                }
            )
        }
    }

    fun closeStorageAnalysis() {
        analysisJob?.cancel()
        _storageAnalysisState.value = null
    }
}

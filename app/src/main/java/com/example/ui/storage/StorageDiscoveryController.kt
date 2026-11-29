package com.example.ui.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.data.analysis.StorageAnalyzer
import com.example.data.storage.DeviceStorageDiscovery
import com.example.data.storage.DiscoveredExternalVolume
import com.example.data.storage.InternalDeviceStorageSummary
import com.example.data.storage.OtgVolumeEngine
import com.example.data.storage.StorageAccessCoordinator
import com.example.data.storage.StorageAccessSnapshot
import com.example.data.storage.StorageVolumeMonitor
import com.example.data.usb.RawUsbHardwareInspector
import com.example.data.usb.UsbHardwareTelemetry
import com.example.ui.StorageAnalysisUiState
import com.example.ui.StorageRecoveryBannerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Focused controller owning USB OTG hardware discovery, OS storage volume monitoring,
 * API-level storage access snapshots, storage recovery banners, and bounded storage analysis.
 * Extracted from [com.example.ui.FileManagerViewModel] to maintain clean separation of concerns.
 */
class StorageDiscoveryController(
    context: Context,
    private val volumeEngine: OtgVolumeEngine,
    val storageCoordinator: StorageAccessCoordinator,
    private val scope: CoroutineScope,
    private val onUsbDetachedCancelTransfers: () -> Boolean,
    private val isViewingOtgTab: () -> Boolean,
    private val onRefreshActiveDirectory: () -> Unit,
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

    private val usbInspector = RawUsbHardwareInspector(
        context = context,
        onUsbAttached = { info ->
            volumeMonitor.refreshNow()
            if (_storageRecoveryBanner.value?.isUsbDisconnect == true) {
                _storageRecoveryBanner.value = null
            }
            onNotice("OTG CONNECTED: ${info.productName} (${info.deviceRole.label})")
        },
        onUsbDetached = { label ->
            volumeMonitor.refreshNow()
            onNotice("OTG DETACHED: $label")
            val hadActiveTransfer = onUsbDetachedCancelTransfers()
            if (isViewingOtgTab() || hadActiveTransfer) {
                _storageRecoveryBanner.value = StorageRecoveryBannerState(
                    title = "USB OTG Disconnected ($label)",
                    message = if (hadActiveTransfer) {
                        "Active transfer was safely cancelled and partial destination files were cleaned up. Reconnect the drive and re-mount via SAF to resume."
                    } else {
                        "External USB drive was detached. Reconnect the drive and tap Re-mount (SAF) when ready."
                    },
                    canRemountSaf = true,
                    isUsbDisconnect = true
                )
                onRefreshActiveDirectory()
            }
        },
        onUsbPermissionResult = { deviceName, granted ->
            if (granted) {
                onNotice("USB telemetry access granted for $deviceName")
            } else {
                onNotice("USB permission declined for $deviceName (SAF browsing still works)")
            }
        }
    )

    val usbDevices: StateFlow<List<UsbHardwareTelemetry>> = usbInspector.connectedDevices
    val isUsbHostSupported: Boolean = usbInspector.isUsbHostSupported
    val internalStorage: StateFlow<InternalDeviceStorageSummary?> = volumeMonitor.internalStorage
    val externalVolumes: StateFlow<List<DiscoveredExternalVolume>> = volumeMonitor.externalVolumes

    fun start() {
        usbInspector.startMonitoring()
        volumeMonitor.start()
    }

    fun stop() {
        usbInspector.stopMonitoring()
        volumeMonitor.stop()
        analysisJob?.cancel()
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
                    _storageAnalysisState.value = StorageAnalysisUiState(
                        targetLabel = label,
                        isScanning = false,
                        report = report
                    )
                },
                onFailure = { err ->
                    _storageAnalysisState.value = StorageAnalysisUiState(
                        targetLabel = label,
                        isScanning = false,
                        error = storageCoordinator.explainStorageError(err, rootUri.toString())
                    )
                }
            )
        }
    }

    fun closeStorageAnalysis() {
        analysisJob?.cancel()
        _storageAnalysisState.value = null
    }
}

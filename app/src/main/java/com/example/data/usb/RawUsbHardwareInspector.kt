package com.example.data.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class UsbEndpointTelemetry(
    val addressHex: String,
    val directionLabel: String,
    val transferTypeLabel: String,
    val maxPacketSizeBytes: Int
)

data class UsbHardwareTelemetry(
    val deviceId: Int,
    val deviceName: String,
    val productName: String,
    val manufacturerName: String,
    val serialNumber: String?,
    val vendorIdHex: String,
    val productIdHex: String,
    val usbVersionLabel: String,
    val speedIndicator: String,
    val interfaceCount: Int,
    val interfaceSummary: String,
    val classSubclassProtocol: String,
    val isMassStorage: Boolean,
    val isScsiTransparent: Boolean,
    val isBulkOnlyTransport: Boolean,
    val isUas: Boolean = false,
    val isCardReader: Boolean = false,
    val isHub: Boolean,
    val isMtp: Boolean = false,
    val isPtpOrCamera: Boolean,
    val deviceRole: UsbDeviceRole = UsbDeviceRole.OTHER,
    val advisoryNote: String = "",
    val bulkInEndpoints: List<UsbEndpointTelemetry>,
    val bulkOutEndpoints: List<UsbEndpointTelemetry>,
    val maxEndpointPacketBytes: Int,
    val hasUsbPermission: Boolean,
    val rawBridgeProbe: RawBlockProbeResult
) {
    val vidPidTag: String
        get() = "0x$vendorIdHex:0x$productIdHex"

    val massStorageComplianceTag: String
        get() = when (deviceRole) {
            UsbDeviceRole.CARD_READER -> if (isBulkOnlyTransport) "Card Reader • MSC / BOT" else "Card Reader • MSC"
            UsbDeviceRole.MASS_STORAGE_UAS -> "MSC • SCSI (0x06) • UAS (0x62)"
            UsbDeviceRole.MASS_STORAGE_BOT -> "MSC • SCSI (0x06) • BOT (0x50)"
            UsbDeviceRole.MASS_STORAGE_GENERIC -> "USB Mass Storage (MSC)"
            UsbDeviceRole.MTP_DEVICE -> "MTP Media Transfer (Non-Block)"
            UsbDeviceRole.PTP_CAMERA -> "PTP / Camera (Non-Block)"
            UsbDeviceRole.USB_HUB -> "USB Hub"
            else -> interfaceSummary
        }
}

/**
 * Pure-Kotlin standard Android SDK USB OTG Hardware Inspector (`UsbManager`, `UsbDevice`,
 * `UsbInterface`, `UsbEndpoint`).
 *
 * Registers a dynamic `BroadcastReceiver` for:
 * - `UsbManager.ACTION_USB_DEVICE_ATTACHED`
 * - `UsbManager.ACTION_USB_DEVICE_DETACHED`
 * - Custom USB permission broadcast (`ACTION_USB_PERMISSION`) using `PendingIntent.FLAG_MUTABLE`
 *   on Android 12+ and `0` on older SDKs.
 */
class RawUsbHardwareInspector(
    context: Context,
    val rawBlockBridge: RawBlockBridge = PureKotlinUsbBlockBridge(),
    private val onUsbAttached: (UsbHardwareTelemetry) -> Unit,
    private val onUsbDetached: (deviceId: Int?, label: String) -> Unit,
    private val onUsbPermissionResult: (deviceId: Int?, deviceName: String, granted: Boolean) -> Unit = { _, _, _ -> }
) {
    private val appContext: Context = context.applicationContext

    private val usbManager: UsbManager? =
        appContext.getSystemService(Context.USB_SERVICE) as? UsbManager

    val isUsbHostSupported: Boolean =
        appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)

    private val _connectedDevices = MutableStateFlow<List<UsbHardwareTelemetry>>(emptyList())
    val connectedDevices: StateFlow<List<UsbHardwareTelemetry>> = _connectedDevices.asStateFlow()

    private val usbPermissionAction: String = "${appContext.packageName}.USB_PERMISSION"
    private val isSystemReceiverRegistered = AtomicBoolean(false)
    private val isPermissionReceiverRegistered = AtomicBoolean(false)

    private val usbSystemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val device = extractUsbDevice(intent)
                    refreshDevices()
                    device?.let { onUsbAttached(inspectDevice(it)) }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device = extractUsbDevice(intent)
                    val label = runCatching { device?.productName?.takeIf { it.isNotBlank() } }.getOrNull()
                        ?: device?.deviceName
                        ?: "USB OTG Device"
                    refreshDevices()
                    onUsbDetached(device?.deviceId, label)
                }
            }
        }
    }

    /**
     * Separate receiver registered with [ContextCompat.RECEIVER_EXPORTED] so Stock Android 13–16+
     * `com.android.systemui` can deliver the custom `PendingIntent` USB permission callback across UIDs.
     * Always cross-checks [UsbManager.hasPermission] to prevent spoofed broadcasts.
     */
    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != usbPermissionAction) return
            val device = extractUsbDevice(intent)
            val extraGranted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val verifiedGranted = extraGranted && (device == null || usbManager?.hasPermission(device) == true)
            refreshDevices()
            val label = runCatching { device?.productName?.takeIf { it.isNotBlank() } }.getOrNull()
                ?: device?.deviceName
                ?: "USB Device"
            onUsbPermissionResult(device?.deviceId, label, verifiedGranted)
        }
    }

    fun startMonitoring() {
        refreshDevices()
        if (isSystemReceiverRegistered.compareAndSet(false, true)) {
            val systemFilter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            try {
                ContextCompat.registerReceiver(
                    appContext,
                    usbSystemReceiver,
                    systemFilter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            } catch (_: Exception) {
                isSystemReceiverRegistered.set(false)
            }
        }
        if (isPermissionReceiverRegistered.compareAndSet(false, true)) {
            val permFilter = IntentFilter(usbPermissionAction)
            try {
                ContextCompat.registerReceiver(
                    appContext,
                    usbPermissionReceiver,
                    permFilter,
                    ContextCompat.RECEIVER_EXPORTED
                )
            } catch (_: Exception) {
                isPermissionReceiverRegistered.set(false)
            }
        }
    }

    fun stopMonitoring() {
        if (isSystemReceiverRegistered.compareAndSet(true, false)) {
            try {
                appContext.unregisterReceiver(usbSystemReceiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered
            }
        }
        if (isPermissionReceiverRegistered.compareAndSet(true, false)) {
            try {
                appContext.unregisterReceiver(usbPermissionReceiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered
            }
        }
    }

    fun refreshDevices() {
        val manager = usbManager
        if (manager == null) {
            _connectedDevices.value = emptyList()
            return
        }
        val list = try {
            manager.deviceList.values
                .map { inspectDevice(it) }
                .sortedWith(compareByDescending<UsbHardwareTelemetry> { it.isMassStorage }.thenBy { it.deviceId })
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        _connectedDevices.value = list
    }

    fun requestUsbPermission(deviceId: Int): Boolean {
        val manager = usbManager ?: return false
        return try {
            val device = manager.deviceList.values.firstOrNull { it.deviceId == deviceId } ?: return false
            if (manager.hasPermission(device)) {
                refreshDevices()
                val label = runCatching { device.productName?.takeIf { it.isNotBlank() } }.getOrNull()
                    ?: device.deviceName
                onUsbPermissionResult(device.deviceId, label, true)
                return true
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val permIntent = Intent(usbPermissionAction).setPackage(appContext.packageName)
            val pendingIntent = PendingIntent.getBroadcast(appContext, deviceId, permIntent, flags)
            manager.requestPermission(device, pendingIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Opens an authorized [android.hardware.usb.UsbDeviceConnection] for Tier-3 BOT/SCSI mounting.
     * Returns null if device is detached or permission is not yet granted.
     */
    fun openAuthorizedUsbDevice(deviceId: Int): Pair<UsbDevice, android.hardware.usb.UsbDeviceConnection>? {
        val manager = usbManager ?: return null
        return try {
            val device = manager.deviceList.values.firstOrNull { it.deviceId == deviceId } ?: return null
            if (!manager.hasPermission(device)) return null
            val conn = manager.openDevice(device) ?: return null
            device to conn
        } catch (_: Exception) {
            null
        }
    }

    private fun extractUsbDevice(intent: Intent): UsbDevice? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun inspectDevice(device: UsbDevice): UsbHardwareTelemetry {
        var maxPacket = 0
        val bulkIn = mutableListOf<UsbEndpointTelemetry>()
        val bulkOut = mutableListOf<UsbEndpointTelemetry>()
        val interfaceSnapshots = mutableListOf<UsbInterfaceDescriptorSnapshot>()

        var primaryClass = device.deviceClass
        var primarySubclass = device.deviceSubclass
        var primaryProtocol = device.deviceProtocol

        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            val ifaceIsMsc = iface.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE
            if (i == 0 || ifaceIsMsc) {
                primaryClass = iface.interfaceClass
                primarySubclass = iface.interfaceSubclass
                primaryProtocol = iface.interfaceProtocol
            }

            var ifaceBulkIn = 0
            var ifaceBulkOut = 0
            var ifaceMaxPacket = 0
            for (epIdx in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(epIdx)
                if (ep.maxPacketSize > maxPacket) {
                    maxPacket = ep.maxPacketSize
                }
                if (ep.maxPacketSize > ifaceMaxPacket) {
                    ifaceMaxPacket = ep.maxPacketSize
                }
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    val telemetry = toEndpointTelemetry(ep)
                    if (ep.direction == UsbConstants.USB_DIR_IN) {
                        ifaceBulkIn++
                        bulkIn.add(telemetry)
                    } else {
                        ifaceBulkOut++
                        bulkOut.add(telemetry)
                    }
                }
            }

            interfaceSnapshots.add(
                UsbInterfaceDescriptorSnapshot(
                    interfaceClass = iface.interfaceClass,
                    interfaceSubclass = iface.interfaceSubclass,
                    interfaceProtocol = iface.interfaceProtocol,
                    interfaceName = runCatching { iface.name }.getOrNull(),
                    bulkInCount = ifaceBulkIn,
                    bulkOutCount = ifaceBulkOut,
                    maxPacketSizeBytes = ifaceMaxPacket
                )
            )
        }

        val cspHex = String.format(
            Locale.US,
            "0x%02X / 0x%02X / 0x%02X",
            primaryClass,
            primarySubclass,
            primaryProtocol
        )

        val hasPerm = try {
            usbManager?.hasPermission(device) == true
        } catch (_: Exception) {
            false
        }

        // Serial number requires USB permission on Android 10+ (SecurityException otherwise)
        val serial = if (hasPerm) {
            try {
                device.serialNumber?.takeIf { it.isNotBlank() }
            } catch (_: SecurityException) {
                null
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        val rawVersion = try {
            device.version.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }

        val speedIndicator = when {
            maxPacket >= 1024 || (rawVersion?.startsWith("3.") == true) -> "USB 3.x SuperSpeed"
            maxPacket >= 512 || (rawVersion?.startsWith("2.") == true) -> "USB 2.0 High-Speed"
            maxPacket > 0 -> "USB 1.1 Full-Speed"
            else -> "USB Bus Attached"
        }

        val product = try {
            device.productName?.takeIf { it.isNotBlank() } ?: "USB Device"
        } catch (_: Exception) {
            "USB Device"
        }

        val manufacturer = try {
            device.manufacturerName?.takeIf { it.isNotBlank() } ?: "Generic USB Vendor"
        } catch (_: Exception) {
            "Generic USB Vendor"
        }

        val classification = UsbDeviceClassifier.classify(
            deviceClass = device.deviceClass,
            deviceSubclass = device.deviceSubclass,
            deviceProtocol = device.deviceProtocol,
            productName = product,
            manufacturerName = manufacturer,
            interfaces = interfaceSnapshots
        )

        // Never treat MTP, PTP, Hub, or non-MSC devices as raw block storage
        val probeResult = if (classification.role.isBlockStorageCapable) {
            rawBlockBridge.probeRawDevice(device)
        } else {
            RawBlockProbeResult(
                supported = false,
                transportLabel = classification.role.label,
                notes = classification.advisoryNote
            )
        }

        return UsbHardwareTelemetry(
            deviceId = device.deviceId,
            deviceName = device.deviceName,
            productName = product,
            manufacturerName = manufacturer,
            serialNumber = serial,
            vendorIdHex = String.format(Locale.US, "%04X", device.vendorId),
            productIdHex = String.format(Locale.US, "%04X", device.productId),
            usbVersionLabel = rawVersion?.let { "USB $it" } ?: speedIndicator,
            speedIndicator = speedIndicator,
            interfaceCount = device.interfaceCount,
            interfaceSummary = classification.interfaceSummary,
            classSubclassProtocol = cspHex,
            isMassStorage = classification.isMassStorage,
            isScsiTransparent = classification.isScsiTransparent,
            isBulkOnlyTransport = classification.isBulkOnlyTransport,
            isUas = classification.isUas,
            isCardReader = classification.isCardReader,
            isHub = classification.isHub,
            isMtp = classification.isMtp,
            isPtpOrCamera = classification.isPtp,
            deviceRole = classification.role,
            advisoryNote = classification.advisoryNote,
            bulkInEndpoints = bulkIn,
            bulkOutEndpoints = bulkOut,
            maxEndpointPacketBytes = maxPacket,
            hasUsbPermission = hasPerm,
            rawBridgeProbe = probeResult
        )
    }

    private fun toEndpointTelemetry(ep: UsbEndpoint): UsbEndpointTelemetry {
        val dir = if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"
        val type = when (ep.type) {
            UsbConstants.USB_ENDPOINT_XFER_BULK -> "BULK"
            UsbConstants.USB_ENDPOINT_XFER_INT -> "INT"
            UsbConstants.USB_ENDPOINT_XFER_ISOC -> "ISOC"
            else -> "CTRL"
        }
        return UsbEndpointTelemetry(
            addressHex = String.format(Locale.US, "0x%02X", ep.address),
            directionLabel = dir,
            transferTypeLabel = type,
            maxPacketSizeBytes = ep.maxPacketSize
        )
    }

}

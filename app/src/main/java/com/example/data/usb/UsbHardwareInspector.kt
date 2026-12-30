package com.example.data.usb

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

@Immutable
data class UsbEndpointSummary(
    val addressHex: String,
    val direction: String,
    val transferType: String,
    val maxPacketSize: Int
)

@Immutable
data class UsbInterfaceSummary(
    val id: Int,
    val className: String,
    val endpoints: List<UsbEndpointSummary>
)

@Immutable
data class UsbDeviceReport(
    val deviceId: Int,
    val deviceName: String,
    val vendorIdHex: String,
    val productIdHex: String,
    val manufacturer: String,
    val product: String,
    val isMassStorage: Boolean,
    val hasPermission: Boolean,
    val interfaces: List<UsbInterfaceSummary>
)

@Immutable
data class FsCompatibilityRow(
    val name: String,
    val readSupport: String,
    val writeSupport: String,
    val notes: String
)

@Immutable
data class StorageBenchmarkResult(
    val targetLabel: String,
    val sizeMb: Int,
    val writeMbPerSec: Double,
    val readMbPerSec: Double
)

object UsbHardwareInspector {

    fun hasUsbHostSupport(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)

    fun inspectConnectedDevices(context: Context): List<UsbDeviceReport> {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
        return usbManager.deviceList.values.map { device ->
            val hasPerm = usbManager.hasPermission(device)
            val ifaces = buildList {
                for (i in 0 until device.interfaceCount) {
                    val iface = device.getInterface(i)
                    val eps = buildList {
                        for (j in 0 until iface.endpointCount) {
                            val ep = iface.getEndpoint(j)
                            add(
                                UsbEndpointSummary(
                                    addressHex = String.format(Locale.US, "0x%02X", ep.address),
                                    direction = if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT",
                                    transferType = when (ep.type) {
                                        UsbConstants.USB_ENDPOINT_XFER_BULK -> "BULK"
                                        UsbConstants.USB_ENDPOINT_XFER_INT -> "INTERRUPT"
                                        UsbConstants.USB_ENDPOINT_XFER_ISOC -> "ISOCHRONOUS"
                                        else -> "CONTROL"
                                    },
                                    maxPacketSize = ep.maxPacketSize
                                )
                            )
                        }
                    }
                    add(
                        UsbInterfaceSummary(
                            id = iface.id,
                            className = describeUsbClass(iface.interfaceClass),
                            endpoints = eps
                        )
                    )
                }
            }
            val isMsc = device.deviceClass == UsbConstants.USB_CLASS_MASS_STORAGE ||
                ifaces.any { it.className.contains("Mass Storage") }
            UsbDeviceReport(
                deviceId = device.deviceId,
                deviceName = device.deviceName,
                vendorIdHex = String.format(Locale.US, "0x%04X", device.vendorId),
                productIdHex = String.format(Locale.US, "0x%04X", device.productId),
                manufacturer = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) device.manufacturerName else null
                }.getOrNull().orEmpty().ifBlank { "Unknown Manufacturer" },
                product = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) device.productName else null
                }.getOrNull().orEmpty().ifBlank { "USB Device" },
                isMassStorage = isMsc,
                hasPermission = hasPerm,
                interfaces = ifaces
            )
        }
    }

    fun filesystemCompatibilityMatrix(): List<FsCompatibilityRow> = listOf(
        FsCompatibilityRow(
            name = "FAT32",
            readSupport = "Android OS / SAF provider",
            writeSupport = "Provider-dependent (4 GiB - 1 byte max file)",
            notes = "A writable OS/SAF route must be confirmed for the selected drive; direct raw USB block access is not currently wired."
        ),
        FsCompatibilityRow(
            name = "exFAT",
            readSupport = "Android OS / SAF provider; userspace parser implemented",
            writeSupport = "Provider-dependent; direct userspace block route not connected",
            notes = "Supports files over 4 GiB at the filesystem level. This app must not claim direct userspace write until a real USB block session is mounted."
        ),
        FsCompatibilityRow(
            name = "NTFS",
            readSupport = "Android OS / SAF provider; userspace parser implemented",
            writeSupport = "Provider-dependent; unsafe/unclean volumes Read-Only",
            notes = "Direct userspace block transport is not currently connected. Dirty, hibernated, or unclean NTFS volumes remain Read-Only because journal replay is not implemented."
        ),
        FsCompatibilityRow(
            name = "ext4",
            readSupport = "OS-dependent / Limited",
            writeSupport = "Provider-dependent; raw writes unavailable without a supported mount",
            notes = "No root or native block driver is used. Only report writing when the active OS/SAF provider confirms it."
        )
    )

    fun runSequentialBenchmark(targetDir: File, sizeMb: Int = 8): StorageBenchmarkResult {
        val clampedMb = sizeMb.coerceIn(1, 32)
        val totalBytes = clampedMb * 1024L * 1024L
        val chunk = ByteArray(131_072) { (it and 0x5A).toByte() }
        val tempFile = File(targetDir, ".br_bench_${System.nanoTime()}.tmp")
        try {
            val writeStart = SystemClock.elapsedRealtime()
            FileOutputStream(tempFile).use { fos ->
                var left = totalBytes
                while (left > 0L) {
                    val toWrite = minOf(chunk.size.toLong(), left).toInt()
                    fos.write(chunk, 0, toWrite)
                    left -= toWrite
                }
                fos.fd.sync()
            }
            val writeMs = (SystemClock.elapsedRealtime() - writeStart).coerceAtLeast(1L)

            val readStart = SystemClock.elapsedRealtime()
            FileInputStream(tempFile).use { fis ->
                while (fis.read(chunk) > 0) {
                    // Drain buffer for sequential read measurement
                }
            }
            val readMs = (SystemClock.elapsedRealtime() - readStart).coerceAtLeast(1L)

            return StorageBenchmarkResult(
                targetLabel = targetDir.name.ifBlank { "Storage" },
                sizeMb = clampedMb,
                writeMbPerSec = (clampedMb * 1000.0) / writeMs,
                readMbPerSec = (clampedMb * 1000.0) / readMs
            )
        } finally {
            tempFile.delete()
        }
    }

    private fun describeUsbClass(usbClass: Int): String = when (usbClass) {
        UsbConstants.USB_CLASS_MASS_STORAGE -> "Mass Storage (MSC)"
        UsbConstants.USB_CLASS_HUB -> "USB Hub"
        UsbConstants.USB_CLASS_HID -> "Human Interface (HID)"
        UsbConstants.USB_CLASS_AUDIO -> "Audio"
        UsbConstants.USB_CLASS_VIDEO -> "Video"
        UsbConstants.USB_CLASS_COMM -> "Communications"
        UsbConstants.USB_CLASS_STILL_IMAGE -> "Still Image / MTP"
        else -> "Class 0x${String.format(Locale.US, "%02X", usbClass)}"
    }
}

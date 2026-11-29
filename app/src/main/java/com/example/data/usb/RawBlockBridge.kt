package com.example.data.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection

/**
 * Clean, zero-NDK extension boundary for future raw USB Mass Storage block drivers
 * (such as `libaums` Bulk-Only Transport or an external `ntfs-3g` / exFAT module).
 *
 * UI screens and ViewModels never depend on any native or block-layer symbols directly;
 * external block providers can implement this interface and register into the repository
 * without altering any Compose screen.
 */
interface RawBlockBridge {
    val bridgeName: String
    val isAvailable: Boolean

    /**
     * Probes an attached USB Mass Storage device for raw block-level capability.
     */
    fun probeRawDevice(device: UsbDevice): RawBlockProbeResult

    /**
     * Opens a raw block session using an authorized [UsbDeviceConnection].
     */
    fun openBlockDevice(device: UsbDevice, connection: UsbDeviceConnection): Result<RawBlockSession>
}

data class RawBlockProbeResult(
    val supported: Boolean,
    val transportLabel: String,
    val notes: String
)

interface RawBlockSession : AutoCloseable {
    val sectorSizeBytes: Int
    val totalSectors: Long

    /**
     * Reads [sectorCount] logical blocks starting at [lba] into a preallocated [destination] buffer.
     */
    fun readSectors(lba: Long, sectorCount: Int, destination: ByteArray): Int
}

/**
 * Default 100% pure-Kotlin SAF-first bridge shipped in the ultra-lightweight build.
 * Preserves the raw-block architecture contract while keeping APK size minimal and NDK-free.
 */
class SafDefaultRawBlockBridge : RawBlockBridge {
    override val bridgeName: String = "Android OS SAF Storage Bridge (Pure Kotlin)"
    override val isAvailable: Boolean = false

    override fun probeRawDevice(device: UsbDevice): RawBlockProbeResult {
        return RawBlockProbeResult(
            supported = false,
            transportLabel = "SAF Kernel Mount Mode",
            notes = "OS kernel handles FAT32/exFAT/NTFS mounting via Storage Access Framework. Plug in libaums/raw-block module here if custom user-space filesystem access is needed."
        )
    }

    override fun openBlockDevice(
        device: UsbDevice,
        connection: UsbDeviceConnection
    ): Result<RawBlockSession> {
        return Result.failure(
            UnsupportedOperationException("Raw user-space block driver not bundled in pure-Kotlin SAF build.")
        )
    }
}

package com.example.data.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection

/**
 * Zero-NDK, pure-Kotlin extension boundary for raw USB Mass Storage block drivers.
 *
 * UI screens and ViewModels never depend on any native or block-layer symbols directly;
 * Tier-3 userspace drivers implement this interface and register into the storage router.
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
    val isReadOnly: Boolean get() = true
    val vendorProductLabel: String get() = "USB Mass Storage"

    /**
     * Reads [sectorCount] logical blocks starting at [lba] into a preallocated [destination] buffer.
     */
    fun readSectors(lba: Long, sectorCount: Int, destination: ByteArray): Int

    /**
     * Writes [sectorCount] logical blocks starting at [lba] from [source].
     */
    fun writeSectors(lba: Long, sectorCount: Int, source: ByteArray): Int {
        throw UnsupportedOperationException("Block session is read-only.")
    }

    /**
     * Flushes volatile device write caches via SCSI SYNCHRONIZE CACHE (10).
     */
    fun syncCache(): Boolean = true
}

/**
 * Pure-Kotlin Tier-3 USB Host BOT/SCSI block bridge using Android's standard `UsbManager`
 * and `UsbDeviceConnection` APIs (zero NDK, zero JNI, zero root).
 */
class PureKotlinUsbBlockBridge : RawBlockBridge {
    override val bridgeName: String = "BladeRunner Pure-Kotlin USB BOT/SCSI Bridge"
    override val isAvailable: Boolean = true

    override fun probeRawDevice(device: UsbDevice): RawBlockProbeResult {
        val bot = UsbBulkBlockSession.findBotInterface(device)
        return if (bot != null) {
            RawBlockProbeResult(
                supported = true,
                transportLabel = "Tier-3 Pure-Kotlin USB BOT/SCSI Ready",
                notes = "Supports direct MBR/GPT discovery, FAT12/16/32, exFAT, and clean NTFS Read/Write (with dirty-NTFS & ext2/3/4 Safe Read-Only) without OS kernel mounting."
            )
        } else {
            RawBlockProbeResult(
                supported = false,
                transportLabel = "SAF / OS Kernel Mode Only",
                notes = "Device does not expose a SCSI Bulk-Only Transport (0x08/0x06/0x50) interface; use Android SAF mount instead."
            )
        }
    }

    override fun openBlockDevice(
        device: UsbDevice,
        connection: UsbDeviceConnection
    ): Result<RawBlockSession> = UsbBulkBlockSession.open(device, connection)
}

/**
 * Retained fallback SAF-only bridge for tests or configurations where Tier-3 raw USB is disabled.
 */
class SafDefaultRawBlockBridge : RawBlockBridge {
    override val bridgeName: String = "Android OS SAF Storage Bridge (Pure Kotlin)"
    override val isAvailable: Boolean = false

    override fun probeRawDevice(device: UsbDevice): RawBlockProbeResult {
        return RawBlockProbeResult(
            supported = false,
            transportLabel = "SAF Kernel Mount Mode",
            notes = "OS kernel handles FAT32/exFAT/NTFS mounting via Storage Access Framework."
        )
    }

    override fun openBlockDevice(
        device: UsbDevice,
        connection: UsbDeviceConnection
    ): Result<RawBlockSession> {
        return Result.failure(
            UnsupportedOperationException("Raw user-space block driver disabled in SAF-only bridge.")
        )
    }
}

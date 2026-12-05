package com.example

import com.example.data.diagnostics.HealthCheckEnvironmentInput
import com.example.data.diagnostics.HealthCheckStatus
import com.example.data.diagnostics.OtgStorageHealthChecker
import com.example.data.diagnostics.StorageIntegrityProbeResult
import com.example.data.storage.AndroidStorageTier
import com.example.data.storage.StorageAccessSnapshot
import com.example.data.usb.RawBlockProbeResult
import com.example.data.usb.UsbDeviceRole
import com.example.data.usb.UsbEndpointTelemetry
import com.example.data.usb.UsbHardwareTelemetry
import com.example.data.usb.UserspaceFsType
import com.example.data.usb.UserspaceVolumeInfo
import com.example.data.usb.VirtualSandboxFileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class Phase14ReconstructionTest {

    private fun baseStorageAccess(hasAllFiles: Boolean = true): StorageAccessSnapshot =
        StorageAccessSnapshot(
            sdkInt = 36,
            tier = AndroidStorageTier.MODERN_HARDENED_USB,
            isAllFilesAccessSupported = true,
            hasAllFilesAccess = hasAllFiles,
            needsLegacyRuntimePermissions = false,
            hasLegacyStoragePermissions = false,
            osRestrictionAdvisory = "SAF active"
        )

    private fun passingProbe(): StorageIntegrityProbeResult =
        StorageIntegrityProbeResult(
            cacheProbePassed = true,
            cacheBytesVerified = 4096,
            cacheSha256Prefix = "a1b2c3d4e5f6",
            cacheLatencyMs = 4L
        )

    private fun sampleUsbMsc(deviceId: Int = 1001, hasPermission: Boolean = true): UsbHardwareTelemetry =
        UsbHardwareTelemetry(
            deviceId = deviceId,
            deviceName = "/dev/bus/usb/001/002",
            productName = "SanDisk Ultra USB 3.0",
            manufacturerName = "SanDisk",
            serialNumber = if (hasPermission) "SN12345" else null,
            vendorIdHex = "0781",
            productIdHex = "5581",
            usbVersionLabel = "USB 3.0",
            speedIndicator = "USB 3.x SuperSpeed",
            interfaceCount = 1,
            interfaceSummary = "Mass Storage (MSC)",
            classSubclassProtocol = "0x08 / 0x06 / 0x50",
            isMassStorage = true,
            isScsiTransparent = true,
            isBulkOnlyTransport = true,
            isHub = false,
            isPtpOrCamera = false,
            deviceRole = UsbDeviceRole.MASS_STORAGE_BOT,
            bulkInEndpoints = listOf(UsbEndpointTelemetry("0x81", "IN", "BULK", 1024)),
            bulkOutEndpoints = listOf(UsbEndpointTelemetry("0x02", "OUT", "BULK", 1024)),
            maxEndpointPacketBytes = 1024,
            hasUsbPermission = hasPermission,
            rawBridgeProbe = RawBlockProbeResult(true, "MSC BOT", "Ready")
        )

    @Test
    fun healthCheck_reportsFailWhenUsbHostNotSupported() {
        val report = OtgStorageHealthChecker.evaluateReport(
            HealthCheckEnvironmentInput(
                hasUsbHostFeature = false,
                hasLeanbackTvFeature = false,
                androidRelease = "16",
                apiLevel = 36,
                supportedAbis = listOf("arm64-v8a"),
                storageAccess = baseStorageAccess(),
                internalStorage = null,
                externalVolumes = emptyList(),
                usbDevices = emptyList(),
                mountedUsbPartitions = emptyList(),
                isVirtualSandboxEnabled = false,
                integrityProbe = passingProbe(),
                totalDurationMs = 8L
            )
        )

        assertEquals(HealthCheckStatus.FAIL, report.overallStatus)
        val hostCheck = report.checks.first { it.id == "usb_host_capability" }
        assertEquals(HealthCheckStatus.FAIL, hostCheck.status)
        assertNotNull(hostCheck.actionHint)
    }

    @Test
    fun healthCheck_flagsMissingUsbPermissionWithInlineActionDeviceId() {
        val report = OtgStorageHealthChecker.evaluateReport(
            HealthCheckEnvironmentInput(
                hasUsbHostFeature = true,
                hasLeanbackTvFeature = true,
                androidRelease = "16",
                apiLevel = 36,
                supportedAbis = listOf("arm64-v8a"),
                storageAccess = baseStorageAccess(),
                internalStorage = null,
                externalVolumes = emptyList(),
                usbDevices = listOf(sampleUsbMsc(deviceId = 42, hasPermission = false)),
                mountedUsbPartitions = emptyList(),
                isVirtualSandboxEnabled = false,
                integrityProbe = passingProbe(),
                totalDurationMs = 12L
            )
        )

        assertEquals(HealthCheckStatus.WARN, report.overallStatus)
        val permCheck = report.checks.first { it.id == "usb_runtime_permission" }
        assertEquals(HealthCheckStatus.WARN, permCheck.status)
        assertEquals(42, permCheck.pendingUsbDeviceId)
    }

    @Test
    fun healthCheck_reportsFailWhenCacheIntegrityProbeFails() {
        val failedProbe = StorageIntegrityProbeResult(
            cacheProbePassed = false,
            cacheBytesVerified = 4096,
            cacheSha256Prefix = "",
            cacheLatencyMs = 3L,
            cacheErrorMessage = "ENOSPC: disk full"
        )
        val report = OtgStorageHealthChecker.evaluateReport(
            HealthCheckEnvironmentInput(
                hasUsbHostFeature = true,
                hasLeanbackTvFeature = false,
                androidRelease = "16",
                apiLevel = 36,
                supportedAbis = listOf("arm64-v8a"),
                storageAccess = baseStorageAccess(),
                internalStorage = null,
                externalVolumes = emptyList(),
                usbDevices = emptyList(),
                mountedUsbPartitions = emptyList(),
                isVirtualSandboxEnabled = false,
                integrityProbe = failedProbe,
                totalDurationMs = 5L
            )
        )

        assertEquals(HealthCheckStatus.FAIL, report.overallStatus)
        val probeItem = report.checks.first { it.id == "rw_integrity_probe" }
        assertEquals(HealthCheckStatus.FAIL, probeItem.status)
        assertTrue(probeItem.detail.contains("ENOSPC"))
    }

    @Test
    fun healthCheck_formatsCleanOfflineTextReport() {
        val report = OtgStorageHealthChecker.evaluateReport(
            HealthCheckEnvironmentInput(
                hasUsbHostFeature = true,
                hasLeanbackTvFeature = true,
                androidRelease = "16",
                apiLevel = 36,
                supportedAbis = listOf("arm64-v8a"),
                storageAccess = baseStorageAccess(),
                internalStorage = null,
                externalVolumes = emptyList(),
                usbDevices = emptyList(),
                mountedUsbPartitions = emptyList(),
                isVirtualSandboxEnabled = false,
                integrityProbe = passingProbe(),
                generatedAtMs = 1_700_000_000_000L,
                totalDurationMs = 9L
            )
        )

        val formatted = OtgStorageHealthChecker.formatTextReport(report)
        assertTrue(formatted.contains("STORAGE & USB HEALTH CHECK REPORT"))
        assertTrue(formatted.contains("USB Host API & Device Profile"))
        assertTrue(formatted.contains("Read/Write & SHA-256 Integrity Probe"))
    }

    @Test
    fun modularizedVirtualSandboxFileSystem_supportsReadWriteAndDelete() {
        val fs = VirtualSandboxFileSystem(
            volumeInfo = UserspaceVolumeInfo(
                fsType = UserspaceFsType.FAT32,
                volumeLabel = "TEST_USB",
                totalBytes = 1024L * 1024L,
                freeBytes = 512L * 1024L,
                isReadOnly = false,
                maxSingleFileBytes = 4_294_967_295L
            ),
            initialFiles = mapOf("/readme.txt" to ("hello".toByteArray() to 5L))
        )

        val created = fs.writeFile("/", "notes.txt", ByteArrayInputStream("otg-ok".toByteArray()), 6L)
        assertEquals("/notes.txt", created.path)
        assertEquals(2, fs.listDirectory("/").size)
        val readBack = fs.openInputStream("/notes.txt").use { it.readBytes().toString(Charsets.UTF_8) }
        assertEquals("otg-ok", readBack)
        assertTrue(fs.delete("/notes.txt"))
        assertEquals(1, fs.listDirectory("/").size)
    }
}

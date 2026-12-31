package com.example.data.usb

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import com.example.BuildConfig
import com.example.data.FileFormatting
import com.example.data.storage.DiscoveredExternalVolume
import com.example.data.storage.InternalDeviceStorageSummary
import com.example.data.storage.MountedUsbPartitionSummary
import com.example.data.storage.StorageAccessSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DiagnosticReportPayload(
    val appVersionName: String,
    val appVersionCode: Int,
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val apiLevel: Int,
    val supportedAbis: List<String>,
    val hasUsbHostFeature: Boolean,
    val hasLeanbackTvFeature: Boolean,
    val storageAccess: StorageAccessSnapshot,
    val internalStorage: InternalDeviceStorageSummary?,
    val externalVolumes: List<DiscoveredExternalVolume>,
    val usbHardwareDevices: List<UsbHardwareTelemetry>,
    val mountedUsbPartitions: List<MountedUsbPartitionSummary>,
    val virtualSandboxEnabled: Boolean,
    val generatedTimestampMs: Long = System.currentTimeMillis()
)

/**
 * Pure-Kotlin offline Device & USB OTG Diagnostic Report builder + local `.txt` exporter.
 * Zero network permission, zero personal filenames exposed (volume/hardware metadata only).
 */
object DeviceDiagnosticExporter {

    fun formatReportText(payload: DiagnosticReportPayload): String {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
            .format(Date(payload.generatedTimestampMs))

        return buildString {
            appendLine("============================================================")
            appendLine("BLADERUNNER // OTG — OFFLINE DEVICE & USB DIAGNOSTIC REPORT")
            appendLine("============================================================")
            appendLine("Generated:       $dateStr")
            appendLine("App Version:     ${payload.appVersionName} (versionCode ${payload.appVersionCode})")
            appendLine("Privacy Mode:    100% Offline • Zero INTERNET Permission • Zero Telemetry")
            appendLine()
            appendLine("--- DEVICE PROFILE ---")
            appendLine("Manufacturer:    ${payload.manufacturer}")
            appendLine("Model:           ${payload.model}")
            appendLine("Android OS:      Android ${payload.androidRelease} (API ${payload.apiLevel})")
            appendLine("Supported ABIs:  ${payload.supportedAbis.joinToString(", ").ifBlank { "N/A" }}")
            appendLine("USB Host API:    ${if (payload.hasUsbHostFeature) "Supported" else "Not Advertised"}")
            appendLine("Android TV UI:   ${if (payload.hasLeanbackTvFeature) "Leanback Detected" else "Handheld / Tablet"}")
            appendLine()
            appendLine("--- STORAGE ACCESS TIER ---")
            appendLine("Tier:            ${payload.storageAccess.tier.label}")
            appendLine("All Files (R+):  ${if (payload.storageAccess.isAllFilesAccessSupported) (if (payload.storageAccess.hasAllFilesAccess) "Granted" else "Not Granted (SAF Active)") else "N/A (API < 30)"}")
            appendLine("Legacy Perms:    ${if (payload.storageAccess.needsLegacyRuntimePermissions) (if (payload.storageAccess.hasLegacyStoragePermissions) "Granted" else "Not Granted") else "Not Required (API >= 30)"}")
            appendLine("OS Advisory:     ${payload.storageAccess.osRestrictionAdvisory}")
            appendLine()
            appendLine("--- INTERNAL STORAGE ---")
            val internal = payload.internalStorage
            if (internal != null) {
                appendLine("Label:           ${internal.deviceDisplayName}")
                appendLine("Capacity:        ${FileFormatting.formatFileSize(internal.usedBytes)} used / ${FileFormatting.formatFileSize(internal.totalBytes)} total (${FileFormatting.formatFileSize(internal.availableBytes)} free)")
                appendLine("Direct Browse:   ${internal.rootDirectoryUri != null}")
            } else {
                appendLine("Status:          Unavailable")
            }
            appendLine()
            appendLine("--- OS-DISCOVERED EXTERNAL VOLUMES (${payload.externalVolumes.size}) ---")
            if (payload.externalVolumes.isEmpty()) {
                appendLine("(None reported by Android StorageManager)")
            } else {
                payload.externalVolumes.forEachIndexed { i, vol ->
                    appendLine("[$i] ${vol.displayName} • state=${vol.state} • directBrowse=${vol.canBrowseDirectly}")
                }
            }
            appendLine()
            appendLine("--- USB HOST HARDWARE (${payload.usbHardwareDevices.size}) ---")
            if (payload.usbHardwareDevices.isEmpty()) {
                appendLine("(No USB Mass Storage devices currently attached)")
            } else {
                payload.usbHardwareDevices.forEachIndexed { i, dev ->
                    val label = dev.productName.ifBlank { dev.deviceName }
                    appendLine("[$i] $label • ${dev.vidPidTag} • massStorage=${dev.isMassStorage} • permission=${dev.hasUsbPermission}")
                }
            }
            appendLine()
            appendLine("--- TIER-3 USERSPACE USB PARTITIONS (${payload.mountedUsbPartitions.size}) ---")
            appendLine("Virtual Sandbox: ${if (payload.virtualSandboxEnabled) "ENABLED (Preview Mode)" else "Disabled"}")
            if (payload.mountedUsbPartitions.isEmpty()) {
                appendLine("(No Tier-3 direct USB partitions currently mounted)")
            } else {
                payload.mountedUsbPartitions.forEachIndexed { i, p ->
                    val mode = if (p.isReadOnly) "READ-ONLY" else "READ/WRITE"
                    appendLine("[$i] ${p.displayName} • FS=${p.fsType.label} ($mode) • ${p.compatibilityReport.verdict.label}")
                    appendLine("    Space: ${FileFormatting.formatFileSize(p.freeBytes)} free / ${FileFormatting.formatFileSize(p.totalBytes)} total")
                    appendLine("    Compatibility: ${p.compatibilityReport.summaryMessage}")
                }
            }
            appendLine()
            appendLine("============================================================")
            appendLine("END OF DIAGNOSTIC REPORT")
            appendLine("============================================================")
        }
    }

    suspend fun exportToLocalFile(
        context: Context,
        storageAccess: StorageAccessSnapshot,
        internalStorage: InternalDeviceStorageSummary?,
        externalVolumes: List<DiscoveredExternalVolume>,
        usbDevices: List<UsbHardwareTelemetry>,
        mountedUsbPartitions: List<MountedUsbPartitionSummary>,
        virtualSandboxEnabled: Boolean
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val pm = context.packageManager
            val payload = DiagnosticReportPayload(
                appVersionName = BuildConfig.VERSION_NAME,
                appVersionCode = BuildConfig.VERSION_CODE,
                manufacturer = Build.MANUFACTURER ?: "Unknown",
                model = Build.MODEL ?: "Unknown",
                androidRelease = Build.VERSION.RELEASE ?: "Unknown",
                apiLevel = Build.VERSION.SDK_INT,
                supportedAbis = Build.SUPPORTED_ABIS?.toList().orEmpty(),
                hasUsbHostFeature = pm.hasSystemFeature(PackageManager.FEATURE_USB_HOST),
                hasLeanbackTvFeature = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK),
                storageAccess = storageAccess,
                internalStorage = internalStorage,
                externalVolumes = externalVolumes,
                usbHardwareDevices = usbDevices,
                mountedUsbPartitions = mountedUsbPartitions,
                virtualSandboxEnabled = virtualSandboxEnabled
            )

            val reportText = formatReportText(payload)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(payload.generatedTimestampMs))
            val fileName = "BladeRunner_OTG_Diagnostics_$stamp.txt"

            // Try public Downloads if directly writable; otherwise save to app-scoped external Documents (zero extra perms)
            val publicDownloads = runCatching {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            }.getOrNull()
            val targetDir = when {
                publicDownloads != null && publicDownloads.exists() && publicDownloads.canWrite() -> publicDownloads
                else -> context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
            }
            if (!targetDir.exists()) targetDir.mkdirs()

            val outFile = File(targetDir, fileName)
            val tempFile = File(targetDir, ".$fileName.br_tmp")
            try {
                FileOutputStream(tempFile).use { it.write(reportText.toByteArray(Charsets.UTF_8)) }
                if (!tempFile.renameTo(outFile)) {
                    outFile.writeText(reportText, Charsets.UTF_8)
                    runCatching { tempFile.delete() }
                }
            } catch (t: Throwable) {
                runCatching { tempFile.delete() }
                throw t
            }

            Result.success(outFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}

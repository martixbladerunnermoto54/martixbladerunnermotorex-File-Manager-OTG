package com.example.data.diagnostics

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import com.example.data.FileFormatting
import com.example.data.storage.DiscoveredExternalVolume
import com.example.data.storage.InternalDeviceStorageSummary
import com.example.data.storage.MountedUsbPartitionSummary
import com.example.data.storage.StorageAccessSnapshot
import com.example.data.storage.UsbBlockStorageEngine
import com.example.data.usb.UsbHardwareTelemetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class HealthCheckStatus(val badgeLabel: String) {
    PASS("PASS"),
    WARN("WARN"),
    FAIL("FAIL"),
    INFO("INFO")
}

data class HealthCheckItem(
    val id: String,
    val title: String,
    val status: HealthCheckStatus,
    val summary: String,
    val detail: String,
    val latencyMs: Long? = null,
    val actionHint: String? = null,
    val pendingUsbDeviceId: Int? = null
)

data class OtgHealthCheckReport(
    val generatedAtMs: Long,
    val overallStatus: HealthCheckStatus,
    val summaryHeadline: String,
    val checks: List<HealthCheckItem>,
    val totalDurationMs: Long
)

data class StorageIntegrityProbeResult(
    val cacheProbePassed: Boolean,
    val cacheBytesVerified: Int,
    val cacheSha256Prefix: String,
    val cacheLatencyMs: Long,
    val cacheErrorMessage: String? = null,
    val usbRootProbesAttempted: Int = 0,
    val usbRootProbesPassed: Int = 0,
    val usbProbeLatencyMs: Long = 0L,
    val usbProbeErrorMessage: String? = null
)

data class HealthCheckEnvironmentInput(
    val hasUsbHostFeature: Boolean,
    val hasLeanbackTvFeature: Boolean,
    val androidRelease: String,
    val apiLevel: Int,
    val supportedAbis: List<String>,
    val storageAccess: StorageAccessSnapshot,
    val internalStorage: InternalDeviceStorageSummary?,
    val externalVolumes: List<DiscoveredExternalVolume>,
    val usbDevices: List<UsbHardwareTelemetry>,
    val mountedUsbPartitions: List<MountedUsbPartitionSummary>,
    val isVirtualSandboxEnabled: Boolean,
    val integrityProbe: StorageIntegrityProbeResult,
    val generatedAtMs: Long = System.currentTimeMillis(),
    val totalDurationMs: Long = 0L
)

/**
 * Pure-Kotlin interactive OTG & Storage self-diagnostic engine.
 * Performs non-destructive USB bus inspection, permission verification, partition/filesystem
 * health evaluation, and a 4 KiB SHA-256 read/write integrity probe inside app cache.
 */
object OtgStorageHealthChecker {

    private const val PROBE_SIZE_BYTES = 4096

    suspend fun runFullCheck(
        context: Context,
        storageAccess: StorageAccessSnapshot,
        internalStorage: InternalDeviceStorageSummary?,
        externalVolumes: List<DiscoveredExternalVolume>,
        usbDevices: List<UsbHardwareTelemetry>,
        mountedUsbPartitions: List<MountedUsbPartitionSummary>,
        usbBlockEngine: UsbBlockStorageEngine,
        isVirtualSandboxEnabled: Boolean
    ): OtgHealthCheckReport = withContext(Dispatchers.IO) {
        val startedMs = System.currentTimeMillis()
        val pm = context.packageManager
        val hasUsbHost = runCatching { pm.hasSystemFeature(PackageManager.FEATURE_USB_HOST) }.getOrDefault(false)
        val hasLeanback = runCatching { pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) }.getOrDefault(false)

        val integrityProbe = executeNonDestructiveProbes(
            cacheDir = context.cacheDir,
            mountedUsbPartitions = mountedUsbPartitions,
            usbBlockEngine = usbBlockEngine
        )

        val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
        evaluateReport(
            HealthCheckEnvironmentInput(
                hasUsbHostFeature = hasUsbHost,
                hasLeanbackTvFeature = hasLeanback,
                androidRelease = Build.VERSION.RELEASE ?: "Unknown",
                apiLevel = Build.VERSION.SDK_INT,
                supportedAbis = Build.SUPPORTED_ABIS?.toList().orEmpty(),
                storageAccess = storageAccess,
                internalStorage = internalStorage,
                externalVolumes = externalVolumes,
                usbDevices = usbDevices,
                mountedUsbPartitions = mountedUsbPartitions,
                isVirtualSandboxEnabled = isVirtualSandboxEnabled,
                integrityProbe = integrityProbe,
                generatedAtMs = System.currentTimeMillis(),
                totalDurationMs = elapsed
            )
        )
    }

    /**
     * Pure-JVM deterministic evaluator so every diagnostic scenario can be unit tested cleanly.
     */
    fun evaluateReport(input: HealthCheckEnvironmentInput): OtgHealthCheckReport {
        val checks = mutableListOf<HealthCheckItem>()

        // 1. Android USB Host Hardware & Form Factor
        val formFactor = if (input.hasLeanbackTvFeature) "Android TV (Leanback)" else "Phone / Tablet"
        val abiSummary = input.supportedAbis.take(3).joinToString(", ").ifBlank { "N/A" }
        checks.add(
            if (input.hasUsbHostFeature) {
                HealthCheckItem(
                    id = "usb_host_capability",
                    title = "USB Host API & Device Profile",
                    status = HealthCheckStatus.PASS,
                    summary = "USB Host supported • $formFactor",
                    detail = "Android ${input.androidRelease} (API ${input.apiLevel}) • ABIs: $abiSummary • Pure-Kotlin USB stack ready."
                )
            } else {
                HealthCheckItem(
                    id = "usb_host_capability",
                    title = "USB Host API & Device Profile",
                    status = HealthCheckStatus.FAIL,
                    summary = "USB Host API not advertised on this device",
                    detail = "Android ${input.androidRelease} (API ${input.apiLevel}) • $formFactor • FEATURE_USB_HOST returned false.",
                    actionHint = "Direct USB OTG requires Android USB Host hardware support. You can still browse internal storage or OS-mounted SAF drives."
                )
            }
        )

        // 2. USB Bus & Mass-Storage Enumeration
        val mscDevices = input.usbDevices.filter { it.isMassStorage }
        val nonMscDevices = input.usbDevices.filterNot { it.isMassStorage }
        checks.add(
            when {
                mscDevices.isNotEmpty() -> {
                    val primary = mscDevices.first()
                    val details = mscDevices.joinToString("\n") { dev ->
                        "${dev.productName} (${dev.vidPidTag}) • ${dev.massStorageComplianceTag} • ${dev.classSubclassProtocol} • IN:${dev.bulkInEndpoints.size}/OUT:${dev.bulkOutEndpoints.size}"
                    }
                    HealthCheckItem(
                        id = "usb_bus_enumeration",
                        title = "USB Bus & Mass-Storage Enumeration",
                        status = HealthCheckStatus.PASS,
                        summary = "${mscDevices.size} USB Mass Storage device(s) detected (${primary.vidPidTag})",
                        detail = details
                    )
                }
                nonMscDevices.isNotEmpty() -> {
                    val details = nonMscDevices.joinToString("\n") { dev ->
                        "${dev.productName} (${dev.vidPidTag}) • ${dev.massStorageComplianceTag} (${dev.classSubclassProtocol})"
                    }
                    HealthCheckItem(
                        id = "usb_bus_enumeration",
                        title = "USB Bus & Mass-Storage Enumeration",
                        status = HealthCheckStatus.WARN,
                        summary = "${nonMscDevices.size} USB device(s) attached, none exposing Mass Storage (MSC)",
                        detail = details,
                        actionHint = "Hubs, MTP phones, and PTP cameras do not expose raw SCSI block storage. Connect a USB flash drive, SSD, or SD card reader."
                    )
                }
                else -> {
                    HealthCheckItem(
                        id = "usb_bus_enumeration",
                        title = "USB Bus & Mass-Storage Enumeration",
                        status = HealthCheckStatus.INFO,
                        summary = "No physical USB OTG drive currently attached",
                        detail = if (input.isVirtualSandboxEnabled) {
                            "Virtual OTG Sandbox preview is enabled. Plug in a physical USB drive or OTG adapter to inspect live descriptors."
                        } else {
                            "UsbManager reports 0 attached USB devices."
                        },
                        actionHint = "Ensure your OTG adapter is firmly seated and OTG power is enabled in Android system settings if using a phone that disables OTG while idle."
                    )
                }
            }
        )

        // 3. USB Runtime Permission State
        val unpermittedMsc = mscDevices.firstOrNull { !it.hasUsbPermission }
        checks.add(
            when {
                mscDevices.isEmpty() -> HealthCheckItem(
                    id = "usb_runtime_permission",
                    title = "USB Runtime Permission",
                    status = HealthCheckStatus.INFO,
                    summary = "Waiting for a USB Mass Storage device",
                    detail = "Android grants per-device USB Host permission only while a USB drive is connected."
                )
                unpermittedMsc != null -> HealthCheckItem(
                    id = "usb_runtime_permission",
                    title = "USB Runtime Permission",
                    status = HealthCheckStatus.WARN,
                    summary = "Permission required for ${unpermittedMsc.productName} (${unpermittedMsc.vidPidTag})",
                    detail = "UsbManager.hasPermission() returned false. Direct SCSI/BOT partition mounting cannot start until permission is granted.",
                    actionHint = "Tap 'Grant USB Permission' below to approve access and auto-refresh diagnostics.",
                    pendingUsbDeviceId = unpermittedMsc.deviceId
                )
                else -> HealthCheckItem(
                    id = "usb_runtime_permission",
                    title = "USB Runtime Permission",
                    status = HealthCheckStatus.PASS,
                    summary = "Authorized for all ${mscDevices.size} attached USB storage device(s)",
                    detail = mscDevices.joinToString(", ") { "${it.productName} (${it.vidPidTag})" }
                )
            }
        )

        // 4. Storage / SAF Access & Partition / Filesystem Probe
        val fsCount = input.mountedUsbPartitions.size + input.externalVolumes.size
        val storageDetailLines = buildList {
            add("Access Tier: ${input.storageAccess.tier.label}")
            input.internalStorage?.let { internal ->
                add(
                    "Internal (${internal.deviceDisplayName}): ${FileFormatting.formatFileSize(internal.availableBytes)} free / ${FileFormatting.formatFileSize(internal.totalBytes)} • Direct=${internal.canBrowseDirectly}"
                )
            }
            input.externalVolumes.forEach { vol ->
                add("OS Volume: ${vol.displayName} • ${vol.filesystemHint} • ${if (vol.isReadOnly) "Read-Only" else "Read/Write"}")
            }
            input.mountedUsbPartitions.forEach { part ->
                val mode = if (part.isReadOnly) "Safe Read-Only" else "Read/Write"
                val tag = if (part.isVirtualSandbox) " [Sandbox]" else ""
                add("Tier-3 USB: ${part.displayName}$tag • ${part.fsType.label} ($mode) • ${part.compatibilityReport.verdict.label}")
            }
        }
        val storageStatus = when {
            input.internalStorage == null && fsCount == 0 -> HealthCheckStatus.WARN
            mscDevices.isNotEmpty() && fsCount == 0 -> HealthCheckStatus.WARN
            !input.storageAccess.hasAllFilesAccess && input.storageAccess.isAllFilesAccessSupported -> HealthCheckStatus.PASS
            else -> HealthCheckStatus.PASS
        }
        val storageSummary = when {
            input.mountedUsbPartitions.isNotEmpty() -> {
                val fsLabels = input.mountedUsbPartitions.map { it.fsType.label }.distinct().joinToString(", ")
                "${input.mountedUsbPartitions.size} USB partition(s) mounted ($fsLabels) • ${input.storageAccess.tier.label}"
            }
            input.externalVolumes.isNotEmpty() -> {
                "${input.externalVolumes.size} OS removable volume(s) ready • ${input.storageAccess.tier.label}"
            }
            mscDevices.isNotEmpty() -> {
                "USB attached but not mounted yet • ${input.storageAccess.tier.label}"
            }
            else -> {
                "Internal & SAF storage ready • ${input.storageAccess.tier.label}"
            }
        }
        val storageHint = when {
            mscDevices.isNotEmpty() && fsCount == 0 ->
                "Do NOT tap Android's 'Format' popup. Use 'Mount Direct USB OTG' on the Home Dashboard to mount FAT12/16/32, exFAT, or NTFS (Full R/W) and ext2-4 (Safe Read-Only)."
            input.mountedUsbPartitions.any { it.isReadOnly } ->
                "One or more mounted partitions are in Safe Read-Only mode (dirty/hibernated NTFS, user-locked, write-protected hardware, or ext2/3/4). Use Drive Options to toggle Read-Only lock or run chkdsk on Windows."
            else -> null
        }
        checks.add(
            HealthCheckItem(
                id = "storage_and_filesystems",
                title = "Storage Permissions & Filesystem Probe",
                status = storageStatus,
                summary = storageSummary,
                detail = storageDetailLines.joinToString("\n"),
                actionHint = storageHint
            )
        )

        // 5. Read/Write & SHA-256 Integrity Probe
        val probe = input.integrityProbe
        val totalProbeLatency = probe.cacheLatencyMs + probe.usbProbeLatencyMs
        val probeCheck = when {
            !probe.cacheProbePassed -> HealthCheckItem(
                id = "rw_integrity_probe",
                title = "Read/Write & SHA-256 Integrity Probe",
                status = HealthCheckStatus.FAIL,
                summary = "Local cache read/write verification failed",
                detail = probe.cacheErrorMessage ?: "Unable to write or verify 4 KiB SHA-256 probe file.",
                latencyMs = totalProbeLatency,
                actionHint = "Free up internal storage space and verify BladeRunner OTG has access to its app cache."
            )
            probe.usbRootProbesAttempted > 0 && probe.usbRootProbesPassed < probe.usbRootProbesAttempted -> HealthCheckItem(
                id = "rw_integrity_probe",
                title = "Read/Write & SHA-256 Integrity Probe",
                status = HealthCheckStatus.WARN,
                summary = "Local SHA-256 PASS • USB root probe ${probe.usbRootProbesPassed}/${probe.usbRootProbesAttempted} OK",
                detail = "Cache 4 KiB SHA-256 (${probe.cacheSha256Prefix}…) verified in ${probe.cacheLatencyMs} ms. USB issue: ${probe.usbProbeErrorMessage ?: "Root directory read returned an error."}",
                latencyMs = totalProbeLatency,
                actionHint = "Reconnect the USB OTG drive or safely eject and re-mount it if the bus dropped."
            )
            else -> {
                val usbSuffix = if (probe.usbRootProbesAttempted > 0) {
                    " • ${probe.usbRootProbesPassed}/${probe.usbRootProbesAttempted} USB root probe(s) OK (${probe.usbProbeLatencyMs} ms)"
                } else {
                    ""
                }
                HealthCheckItem(
                    id = "rw_integrity_probe",
                    title = "Read/Write & SHA-256 Integrity Probe",
                    status = HealthCheckStatus.PASS,
                    summary = "4 KiB SHA-256 verified (${probe.cacheSha256Prefix}…)$usbSuffix",
                    detail = "Wrote, hashed, read back, and cleaned up ${probe.cacheBytesVerified} bytes in ${probe.cacheLatencyMs} ms with exact digest match.",
                    latencyMs = totalProbeLatency
                )
            }
        }
        checks.add(probeCheck)

        val overall = when {
            checks.any { it.status == HealthCheckStatus.FAIL } -> HealthCheckStatus.FAIL
            checks.any { it.status == HealthCheckStatus.WARN } -> HealthCheckStatus.WARN
            else -> HealthCheckStatus.PASS
        }

        val headline = when (overall) {
            HealthCheckStatus.FAIL -> "Critical hardware or storage check failed — review hints below."
            HealthCheckStatus.WARN -> "Action recommended — check highlighted warnings below."
            else -> "All active OTG, storage, and SHA-256 integrity checks passed."
        }

        return OtgHealthCheckReport(
            generatedAtMs = input.generatedAtMs,
            overallStatus = overall,
            summaryHeadline = headline,
            checks = checks,
            totalDurationMs = input.totalDurationMs
        )
    }

    fun formatTextReport(report: OtgHealthCheckReport): String {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
            .format(Date(report.generatedAtMs))
        return buildString {
            appendLine("============================================================")
            appendLine("BLADERUNNER // OTG — STORAGE & USB HEALTH CHECK REPORT")
            appendLine("============================================================")
            appendLine("Generated:       $dateStr")
            appendLine("Overall Verdict: ${report.overallStatus.badgeLabel} (${report.totalDurationMs} ms)")
            appendLine("Summary:         ${report.summaryHeadline}")
            appendLine()
            report.checks.forEachIndexed { idx, item ->
                val latency = item.latencyMs?.let { " [${it} ms]" } ?: ""
                appendLine("[${idx + 1}] ${item.status.badgeLabel} — ${item.title}$latency")
                appendLine("    Summary: ${item.summary}")
                item.detail.lines().forEach { line ->
                    appendLine("    Detail:  $line")
                }
                item.actionHint?.let { hint ->
                    appendLine("    FixHint: $hint")
                }
                appendLine()
            }
            appendLine("============================================================")
        }
    }

    suspend fun exportHealthReportToFile(
        context: Context,
        report: OtgHealthCheckReport
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val text = formatTextReport(report)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(report.generatedAtMs))
            val fileName = "BladeRunner_OTG_HealthCheck_$stamp.txt"
            val publicDownloads = runCatching {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            }.getOrNull()
            val targetDir = when {
                publicDownloads != null && publicDownloads.exists() && publicDownloads.canWrite() -> publicDownloads
                else -> context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
            }
            if (!targetDir.exists()) targetDir.mkdirs()

            val outFile = File(targetDir, fileName)
            val tmpFile = File(targetDir, ".$fileName.br_tmp")
            try {
                FileOutputStream(tmpFile).use { it.write(text.toByteArray(Charsets.UTF_8)) }
                if (!tmpFile.renameTo(outFile)) {
                    outFile.writeText(text, Charsets.UTF_8)
                    runCatching { tmpFile.delete() }
                }
            } catch (t: Throwable) {
                runCatching { tmpFile.delete() }
                throw t
            }
            Result.success(outFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun executeNonDestructiveProbes(
        cacheDir: File,
        mountedUsbPartitions: List<MountedUsbPartitionSummary>,
        usbBlockEngine: UsbBlockStorageEngine
    ): StorageIntegrityProbeResult {
        val cacheStart = System.currentTimeMillis()
        val probeFile = File(cacheDir, "otg_health_probe_${System.nanoTime()}.br_tmp")
        var cachePassed = false
        var shaPrefix = ""
        var cacheError: String? = null

        try {
            val pattern = ByteArray(PROBE_SIZE_BYTES) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
            val expectedDigest = sha256Hex(pattern)
            FileOutputStream(probeFile).use { out ->
                out.write(pattern)
                out.flush()
            }
            val readBack = probeFile.readBytes()
            val actualDigest = sha256Hex(readBack)
            cachePassed = readBack.size == PROBE_SIZE_BYTES && actualDigest == expectedDigest
            shaPrefix = actualDigest.take(12)
            if (!cachePassed) {
                cacheError = "Read-back digest mismatch (expected ${expectedDigest.take(12)}, got ${actualDigest.take(12)})."
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            cacheError = t.message ?: t.javaClass.simpleName
        } finally {
            runCatching { if (probeFile.exists()) probeFile.delete() }
        }
        val cacheElapsed = (System.currentTimeMillis() - cacheStart).coerceAtLeast(1L)

        // Non-destructive root listing probe on mounted Tier-3 USB partitions
        var usbAttempted = 0
        var usbPassed = 0
        var usbError: String? = null
        val usbStart = System.currentTimeMillis()
        for (part in mountedUsbPartitions) {
            usbAttempted++
            val listResult = usbBlockEngine.listFiles(part.rootUri)
            if (listResult.isSuccess) {
                usbPassed++
            } else if (usbError == null) {
                usbError = listResult.exceptionOrNull()?.message ?: "Unable to read ${part.displayName}"
            }
        }
        val usbElapsed = if (usbAttempted > 0) (System.currentTimeMillis() - usbStart).coerceAtLeast(1L) else 0L

        return StorageIntegrityProbeResult(
            cacheProbePassed = cachePassed,
            cacheBytesVerified = PROBE_SIZE_BYTES,
            cacheSha256Prefix = shaPrefix,
            cacheLatencyMs = cacheElapsed,
            cacheErrorMessage = cacheError,
            usbRootProbesAttempted = usbAttempted,
            usbRootProbesPassed = usbPassed,
            usbProbeLatencyMs = usbElapsed,
            usbProbeErrorMessage = usbError
        )
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }
}

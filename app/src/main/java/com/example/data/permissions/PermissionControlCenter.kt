package com.example.data.permissions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.core.net.toUri

enum class PermissionCategory(val code: String, val title: String) {
    STORAGE("A", "Storage & SAF Access"),
    NETWORK("B", "Network & Offline Control"),
    APK_INSTALL("C", "APK Installation"),
    CAMERA_AUDIO("D", "Camera & Media Capture"),
    NOTIFICATIONS("E", "Notifications"),
    BACKGROUND("F", "Background Execution"),
    USB_HARDWARE("G", "USB OTG & Hardware"),
    LOCAL_NETWORK("H", "Local Network Discovery")
}

enum class PermissionStatus(val label: String) {
    GRANTED("Granted"),
    DENIED("Not Granted"),
    PERMANENTLY_DENIED("Blocked in Settings"),
    NOT_REQUIRED_API("Not Required on API"),
    HARDWARE_MISSING("Hardware Unavailable"),
    OFFLINE_GUARDED("Disabled by Offline Mode")
}

enum class PermissionActionKind {
    NONE,
    REQUEST_RUNTIME,
    OPEN_ALL_FILES_SETTINGS,
    OPEN_INSTALL_UNKNOWN_SETTINGS,
    OPEN_NOTIFICATION_SETTINGS,
    OPEN_BATTERY_SETTINGS,
    OPEN_APP_DETAILS_SETTINGS,
    TOGGLE_OFFLINE_MODE
}

@Immutable
data class PermissionEntry(
    val id: String,
    val category: PermissionCategory,
    val title: String,
    val reason: String,
    val manifestKey: String,
    val status: PermissionStatus,
    val actionKind: PermissionActionKind,
    val runtimePermission: String? = null
)

object PermissionControlCenter {

    fun auditAll(
        context: Context,
        offlineOnlyMode: Boolean,
        requestedOnceIds: Set<String> = emptySet()
    ): List<PermissionEntry> {
        val entries = mutableListOf<PermissionEntry>()
        val pm = context.packageManager

        // A. Storage
        val allFilesStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Environment.isExternalStorageManager()) PermissionStatus.GRANTED else PermissionStatus.DENIED
        } else {
            val readOk = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            if (readOk) PermissionStatus.GRANTED else PermissionStatus.DENIED
        }
        entries.add(
            PermissionEntry(
                id = "storage_all_files",
                category = PermissionCategory.STORAGE,
                title = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "All Files Access (Android 11+)" else "Legacy Storage Access",
                reason = "Needed to browse, copy, compress, verify, and manage files outside SAF folders across internal storage and SD cards.",
                manifestKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "MANAGE_EXTERNAL_STORAGE" else "READ/WRITE_EXTERNAL_STORAGE",
                status = allFilesStatus,
                actionKind = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    PermissionActionKind.OPEN_ALL_FILES_SETTINGS
                } else {
                    PermissionActionKind.REQUEST_RUNTIME
                },
                runtimePermission = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) Manifest.permission.READ_EXTERNAL_STORAGE else null
            )
        )

        val persistedSafCount = runCatching { context.contentResolver.persistedUriPermissions.size }.getOrDefault(0)
        entries.add(
            PermissionEntry(
                id = "storage_saf_grants",
                category = PermissionCategory.STORAGE,
                title = "SAF Tree Grants ($persistedSafCount pinned)",
                reason = "Zero-permission Storage Access Framework grants for SD cards, USB OTG drives, and installed cloud document providers.",
                manifestKey = "ACTION_OPEN_DOCUMENT_TREE",
                status = if (persistedSafCount > 0) PermissionStatus.GRANTED else PermissionStatus.DENIED,
                actionKind = PermissionActionKind.NONE
            )
        )

        // B. Network
        val hasNetworkConn = isNetworkConnected(context)
        entries.add(
            PermissionEntry(
                id = "network_internet",
                category = PermissionCategory.NETWORK,
                title = "Internet & WebDAV / Download Access",
                reason = "Manifest declares INTERNET for optional HTTPS WebDAV & Download Manager only. Offline-Only Mode stays ON by default; zero hidden network calls.",
                manifestKey = "INTERNET / ACCESS_NETWORK_STATE",
                status = when {
                    offlineOnlyMode -> PermissionStatus.OFFLINE_GUARDED
                    hasNetworkConn -> PermissionStatus.GRANTED
                    else -> PermissionStatus.DENIED
                },
                actionKind = PermissionActionKind.TOGGLE_OFFLINE_MODE
            )
        )

        // C. APK Installation
        val installAllowed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            pm.canRequestPackageInstalls()
        } else {
            true
        }
        entries.add(
            PermissionEntry(
                id = "apk_install_unknown",
                category = PermissionCategory.APK_INSTALL,
                title = "Install Unknown Apps (PackageInstaller)",
                reason = "Allows initiating Android's official system confirmation sheet for APK, APKS, and XAPK installs. Silent installs are never possible.",
                manifestKey = "REQUEST_INSTALL_PACKAGES",
                status = when {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.O -> PermissionStatus.NOT_REQUIRED_API
                    installAllowed -> PermissionStatus.GRANTED
                    else -> PermissionStatus.DENIED
                },
                actionKind = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    PermissionActionKind.OPEN_INSTALL_UNKNOWN_SETTINGS
                } else {
                    PermissionActionKind.NONE
                }
            )
        )

        // D. Camera & Media
        val hasCamera = pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        val camGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        entries.add(
            PermissionEntry(
                id = "camera_scanner",
                category = PermissionCategory.CAMERA_AUDIO,
                title = "Camera (Document Scanner)",
                reason = "Requested ONLY when you open the Document Scanner to capture pages for local PDF conversion.",
                manifestKey = "CAMERA",
                status = when {
                    !hasCamera -> PermissionStatus.HARDWARE_MISSING
                    camGranted -> PermissionStatus.GRANTED
                    "camera_scanner" in requestedOnceIds -> PermissionStatus.PERMANENTLY_DENIED
                    else -> PermissionStatus.DENIED
                },
                actionKind = when {
                    !hasCamera -> PermissionActionKind.NONE
                    "camera_scanner" in requestedOnceIds && !camGranted -> PermissionActionKind.OPEN_APP_DETAILS_SETTINGS
                    else -> PermissionActionKind.REQUEST_RUNTIME
                },
                runtimePermission = Manifest.permission.CAMERA
            )
        )

        // E. Notifications
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        entries.add(
            PermissionEntry(
                id = "notifications_post",
                category = PermissionCategory.NOTIFICATIONS,
                title = "Notifications (Transfers & Media)",
                reason = "Displays live progress for file transfers, archive tasks, downloads, and lock-screen media playback controls.",
                manifestKey = "POST_NOTIFICATIONS",
                status = when {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> PermissionStatus.NOT_REQUIRED_API
                    notifGranted -> PermissionStatus.GRANTED
                    "notifications_post" in requestedOnceIds -> PermissionStatus.PERMANENTLY_DENIED
                    else -> PermissionStatus.DENIED
                },
                actionKind = when {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> PermissionActionKind.NONE
                    "notifications_post" in requestedOnceIds && !notifGranted -> PermissionActionKind.OPEN_NOTIFICATION_SETTINGS
                    else -> PermissionActionKind.REQUEST_RUNTIME
                },
                runtimePermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.POST_NOTIFICATIONS else null
            )
        )

        // F. Background Execution
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBattery = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && powerManager != null) {
            powerManager.isIgnoringBatteryOptimizations(context.packageName)
        } else true
        entries.add(
            PermissionEntry(
                id = "bg_foreground_services",
                category = PermissionCategory.BACKGROUND,
                title = "Foreground Services & Battery",
                reason = "Declares mediaPlayback and dataSync foreground service types. Disabling battery optimization is optional for very large transfers.",
                manifestKey = "FOREGROUND_SERVICE_MEDIA_PLAYBACK / DATA_SYNC",
                status = if (ignoringBattery) PermissionStatus.GRANTED else PermissionStatus.DENIED,
                actionKind = PermissionActionKind.OPEN_BATTERY_SETTINGS
            )
        )

        // G. USB OTG
        val hasUsbHost = pm.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        val (usbCount, usbGrantedCount) = runCatching {
            val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
            val devices = manager?.deviceList?.values.orEmpty()
            devices.size to devices.count { manager?.hasPermission(it) == true }
        }.getOrDefault(0 to 0)
        entries.add(
            PermissionEntry(
                id = "usb_host_otg",
                category = PermissionCategory.USB_HARDWARE,
                title = "USB OTG Host Access ($usbGrantedCount/$usbCount permitted)",
                reason = "Android USB access is granted per device, not merely because a drive is attached. This inspector can enumerate device descriptors; a connected storage transport must request consent before data transfer. No root or native kernel drivers are used.",
                manifestKey = "android.hardware.usb.host",
                status = when {
                    !hasUsbHost -> PermissionStatus.HARDWARE_MISSING
                    usbCount > 0 && usbGrantedCount == usbCount -> PermissionStatus.GRANTED
                    else -> PermissionStatus.DENIED
                },
                actionKind = PermissionActionKind.NONE
            )
        )

        // H. Local Network Discovery
        entries.add(
            PermissionEntry(
                id = "local_network_lan",
                category = PermissionCategory.LOCAL_NETWORK,
                title = "Local Network / Wi-Fi Inspection",
                reason = "Active Wi-Fi state is checked only when you connect a user-configured WebDAV/LAN host. Zero automatic LAN scanning or beacons.",
                manifestKey = "ACCESS_NETWORK_STATE",
                status = if (offlineOnlyMode) PermissionStatus.OFFLINE_GUARDED else PermissionStatus.GRANTED,
                actionKind = PermissionActionKind.TOGGLE_OFFLINE_MODE
            )
        )

        return entries
    }

    fun isNetworkConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun buildSettingsIntent(context: Context, action: PermissionActionKind): Intent? {
        val pkgUri = "package:${context.packageName}".toUri()
        return when (action) {
            PermissionActionKind.OPEN_ALL_FILES_SETTINGS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkgUri)
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
                }
            }
            PermissionActionKind.OPEN_INSTALL_UNKNOWN_SETTINGS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri)
                } else null
            }
            PermissionActionKind.OPEN_NOTIFICATION_SETTINGS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                } else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
            }
            PermissionActionKind.OPEN_BATTERY_SETTINGS -> {
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            }
            PermissionActionKind.OPEN_APP_DETAILS_SETTINGS -> {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
            }
            PermissionActionKind.NONE,
            PermissionActionKind.REQUEST_RUNTIME,
            PermissionActionKind.TOGGLE_OFFLINE_MODE -> null
        }
    }
}

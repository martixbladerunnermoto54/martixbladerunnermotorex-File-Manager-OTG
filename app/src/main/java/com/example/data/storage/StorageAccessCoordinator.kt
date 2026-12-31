package com.example.data.storage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.net.toUri

enum class AndroidStorageTier(val label: String) {
    LEGACY_SCOPED_TRANSITION("Android 7–10 (Legacy + SAF)"),
    SCOPED_ALL_FILES_OPTIONAL("Android 11–12 (Scoped + Optional All Files)"),
    RESTRICTED_APP_DIRS("Android 13–14 (SAF + Protected /Android/data)"),
    MODERN_HARDENED_USB("Android 15–17+ (Hardened USB & SAF)")
}

/**
 * Pure-Kotlin API tier classification (100% JVM unit-testable without Android framework stubs).
 */
object StorageAccessTierResolver {
    fun resolveTier(sdkInt: Int): AndroidStorageTier = when {
        sdkInt <= 29 -> AndroidStorageTier.LEGACY_SCOPED_TRANSITION
        sdkInt <= 32 -> AndroidStorageTier.SCOPED_ALL_FILES_OPTIONAL
        sdkInt <= 34 -> AndroidStorageTier.RESTRICTED_APP_DIRS
        else -> AndroidStorageTier.MODERN_HARDENED_USB
    }

    fun supportsAllFilesAccess(sdkInt: Int): Boolean = sdkInt >= 30

    fun needsLegacyRuntimePermissions(sdkInt: Int): Boolean = sdkInt <= 29
}

data class StorageAccessSnapshot(
    val sdkInt: Int,
    val tier: AndroidStorageTier,
    val isAllFilesAccessSupported: Boolean,
    val hasAllFilesAccess: Boolean,
    val needsLegacyRuntimePermissions: Boolean,
    val hasLegacyStoragePermissions: Boolean,
    val osRestrictionAdvisory: String
) {
    val isEnhancedStorageGranted: Boolean
        get() = if (isAllFilesAccessSupported) hasAllFilesAccess else hasLegacyStoragePermissions
}

/**
 * Version-aware storage & permission coordinator adapting cleanly across Android 7–17 (API 24–37+).
 *
 * - Android 7–10 (API <= 29): Supports standard `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE`
 *   (with `requestLegacyExternalStorage="true"` on Android 10) alongside `ACTION_OPEN_DOCUMENT_TREE`.
 * - Android 11–17+ (API >= 30): Keeps SAF (`ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission`)
 *   as the primary zero-permission workflow and offers optional `MANAGE_EXTERNAL_STORAGE` via
 *   `Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`.
 * - Translates OS `SecurityException` cases (`/Android/data`, `/Android/obb`, or USB data locked while
 *   screen is locked) into clear user guidance without freezing or crashing.
 */
class StorageAccessCoordinator(private val context: Context) {

    fun currentSnapshot(): StorageAccessSnapshot {
        val sdk = Build.VERSION.SDK_INT
        val tier = StorageAccessTierResolver.resolveTier(sdk)

        val supportsAllFiles = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Environment.isExternalStorageManager()
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }

        val legacyGranted = if (sdk <= Build.VERSION_CODES.Q) {
            hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE) &&
                hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            true
        }

        val advisory = when (tier) {
            AndroidStorageTier.LEGACY_SCOPED_TRANSITION ->
                "Android ${Build.VERSION.RELEASE} (API $sdk): SAF mounts USB OTG drives directly; legacy storage permission helps access local folders."

            AndroidStorageTier.SCOPED_ALL_FILES_OPTIONAL ->
                "Android ${Build.VERSION.RELEASE} (API $sdk): SAF mounts USB OTG with zero broad permissions. Optional All Files Access unlocks wider local inspection."

            AndroidStorageTier.RESTRICTED_APP_DIRS ->
                "Android ${Build.VERSION.RELEASE} (API $sdk): OS restricts /Android/data and /Android/obb paths for security. Use SAF to mount user folders and USB OTG drives."

            AndroidStorageTier.MODERN_HARDENED_USB ->
                "Android ${Build.VERSION.RELEASE} (API $sdk): OS restricts /Android/data, /Android/obb, and blocks USB data transfers while the screen is locked. Keep screen unlocked during OTG transfers."
        }

        return StorageAccessSnapshot(
            sdkInt = sdk,
            tier = tier,
            isAllFilesAccessSupported = supportsAllFiles,
            hasAllFilesAccess = hasAllFiles,
            needsLegacyRuntimePermissions = StorageAccessTierResolver.needsLegacyRuntimePermissions(sdk),
            hasLegacyStoragePermissions = legacyGranted,
            osRestrictionAdvisory = advisory
        )
    }

    fun legacyPermissionsToRequest(): Array<String> = arrayOf(
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.WRITE_EXTERNAL_STORAGE
    )

    fun buildAllFilesAccessSettingsIntent(): Intent {
        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = "package:${context.packageName}".toUri()
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appSpecific = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = "package:${context.packageName}".toUri()
            }
            if (appSpecific.resolveActivity(context.packageManager) != null) {
                appSpecific
            } else {
                val allApps = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                if (allApps.resolveActivity(context.packageManager) != null) {
                    allApps
                } else {
                    appDetails
                }
            }
        } else {
            appDetails
        }
    }

    fun explainStorageError(throwable: Throwable, uriHint: String? = null): String {
        val raw = throwable.message.orEmpty()
        val combined = "$raw ${uriHint.orEmpty()}"
        return when {
            combined.contains("/Android/data", ignoreCase = true) ||
                combined.contains("/Android/obb", ignoreCase = true) ||
                combined.contains("Android%2Fdata", ignoreCase = true) ||
                combined.contains("Android%2Fobb", ignoreCase = true) ->
                "Android OS blocks direct access to protected /Android/data and /Android/obb directories on modern Android versions."

            throwable is SecurityException ->
                "Access denied by Android OS. Re-select the folder via SAF or unlock the device if USB data protection is active."

            else -> raw.ifBlank { "Storage volume became unavailable. Check OTG connection and retry." }
        }
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
}

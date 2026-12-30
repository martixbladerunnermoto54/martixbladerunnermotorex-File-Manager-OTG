package com.example.data.storage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.core.net.toUri

@Immutable
data class StorageAccessSnapshot(
    val isAllFilesAccessSupported: Boolean,
    val isEnhancedStorageGranted: Boolean,
    val hasLegacyReadPermission: Boolean,
    val hasLegacyWritePermission: Boolean
)

class StorageAccessCoordinator(private val context: Context) {

    fun currentSnapshot(): StorageAccessSnapshot {
        val allFilesSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val legacyRead = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        val legacyWrite = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        val enhanced = if (allFilesSupported) {
            runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
        } else {
            legacyRead
        }
        return StorageAccessSnapshot(
            isAllFilesAccessSupported = allFilesSupported,
            isEnhancedStorageGranted = enhanced,
            hasLegacyReadPermission = legacyRead,
            hasLegacyWritePermission = legacyWrite
        )
    }

    fun buildAllFilesSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = "package:${context.packageName}".toUri()
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}

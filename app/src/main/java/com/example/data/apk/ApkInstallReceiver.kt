package com.example.data.apk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast

class ApkInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT) return
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: "APK"
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                ApkManagerEngine.recordHistory(context, fileName, fileName, "SUCCESS", "Installed successfully.")
                Toast.makeText(context, "Installed $fileName", Toast.LENGTH_SHORT).show()
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                ApkManagerEngine.recordHistory(context, fileName, fileName, "CANCELLED", "Installation cancelled by user.")
                Toast.makeText(context, "Install cancelled: $fileName", Toast.LENGTH_SHORT).show()
            }
            else -> {
                val friendly = message.ifBlank { "PackageInstaller rejected APK (code $status)." }
                ApkManagerEngine.recordHistory(context, fileName, fileName, "FAILED", friendly)
                Toast.makeText(context, "Install failed: $friendly", Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "com.aistudio.otgmaster.vqxkzn.ACTION_APK_INSTALL_RESULT"
        const val EXTRA_FILE_NAME = "extra_file_name"
    }
}

package com.example.data.tools

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Immutable
data class InstalledAppSummary(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val isSystemApp: Boolean,
    val baseApkPath: String,
    val splitApkPaths: List<String>,
    val totalApkSizeBytes: Long
) {
    val hasSplitApks: Boolean get() = splitApkPaths.isNotEmpty()
    val exportExtension: String get() = if (hasSplitApks) "apks" else "apk"
}

/**
 * Play-Policy-Compliant App Manager & Split-APK Exporter.
 * Uses targeted ACTION_MAIN + CATEGORY_LAUNCHER queries (no QUERY_ALL_PACKAGES or
 * REQUEST_INSTALL_PACKAGES) and streams single .apk or split .apks bundles directly
 * to Internal Storage or mounted USB OTG drives.
 */
class AppManagerEngine(private val context: Context) {

    suspend fun loadLaunchableApps(includeSystemApps: Boolean): List<InstalledAppSummary> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }

            val seenPackages = HashSet<String>()
            val results = mutableListOf<InstalledAppSummary>()

            for (ri in resolved) {
                val pkgName = ri.activityInfo?.packageName ?: continue
                if (!seenPackages.add(pkgName)) continue
                val appInfo = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getApplicationInfo(pkgName, PackageManager.ApplicationInfoFlags.of(0L))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getApplicationInfo(pkgName, 0)
                    }
                }.getOrNull() ?: continue

                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                if (!includeSystemApps && isSystem) continue

                val pkgInfo = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageInfo(pkgName, PackageManager.PackageInfoFlags.of(0L))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(pkgName, 0)
                    }
                }.getOrNull()

                val basePath = appInfo.publicSourceDir ?: appInfo.sourceDir ?: continue
                val splitPaths = appInfo.splitPublicSourceDirs?.toList().orEmpty()
                val baseSize = File(basePath).takeIf { it.exists() }?.length() ?: 0L
                val splitsSize = splitPaths.sumOf { p -> File(p).takeIf { it.exists() }?.length() ?: 0L }

                val vCode = if (pkgInfo != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        pkgInfo.longVersionCode
                    } else {
                        @Suppress("DEPRECATION")
                        pkgInfo.versionCode.toLong()
                    }
                } else {
                    0L
                }

                results.add(
                    InstalledAppSummary(
                        packageName = pkgName,
                        appName = pm.getApplicationLabel(appInfo).toString(),
                        versionName = pkgInfo?.versionName ?: "1.0",
                        versionCode = vCode,
                        isSystemApp = isSystem,
                        baseApkPath = basePath,
                        splitApkPaths = splitPaths,
                        totalApkSizeBytes = baseSize + splitsSize
                    )
                )
            }

            results.sortedBy { it.appName.lowercase(Locale.US) }
        }

    /**
     * Exports either a standalone `.apk` (single APK app) or an `.apks` ZIP bundle
     * containing `base.apk` plus all split APK files to [destination].
     */
    suspend fun exportAppToStream(
        app: InstalledAppSummary,
        destination: OutputStream
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val baseFile = File(app.baseApkPath)
            require(baseFile.exists() && baseFile.canRead()) {
                "APK source file is not readable on this device."
            }
            var bytesWritten = 0L
            val buffer = ByteArray(64 * 1024)
            if (!app.hasSplitApks) {
                destination.use { out ->
                    FileInputStream(baseFile).use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            bytesWritten += read
                        }
                    }
                    out.flush()
                }
            } else {
                ZipOutputStream(destination).use { zos ->
                    val allFiles = listOf("base.apk" to baseFile) +
                        app.splitApkPaths.mapIndexed { idx, path ->
                            val f = File(path)
                            val entryName = f.name.ifBlank { "split_$idx.apk" }
                            entryName to f
                        }
                    val usedEntries = HashSet<String>()
                    for ((rawEntryName, apkFile) in allFiles) {
                        if (!apkFile.exists() || !apkFile.canRead()) continue
                        var entryName = rawEntryName
                        if (!usedEntries.add(entryName)) {
                            val stem = rawEntryName.substringBeforeLast('.', rawEntryName)
                            val ext = if (rawEntryName.contains('.')) ".${rawEntryName.substringAfterLast('.')}" else ""
                            var dup = 1
                            while (!usedEntries.add("${stem}_$dup$ext")) {
                                dup++
                            }
                            entryName = "${stem}_$dup$ext"
                        }
                        zos.putNextEntry(ZipEntry(entryName))
                        FileInputStream(apkFile).use { input ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                zos.write(buffer, 0, read)
                                bytesWritten += read
                            }
                        }
                        zos.closeEntry()
                    }
                    zos.finish()
                }
            }
            bytesWritten
        }
    }
}

package com.example.data.apk

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

enum class VersionRelation(val label: String) {
    NEW_INSTALL("New Install"),
    UPDATE("Update Available"),
    SAME("Same Version"),
    DOWNGRADE("Downgrade")
}

@Immutable
data class ApkInspectionReport(
    val filePath: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val appName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val certSha256: String,
    val fileSha256: String,
    val supportedAbis: List<String>,
    val installedVersionName: String?,
    val relation: VersionRelation,
    val isValid: Boolean,
    val errorNote: String? = null
)

@Immutable
data class InstalledAppSummary(
    val appName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val isSystemApp: Boolean,
    val sourceApkPath: String,
    val apkSizeBytes: Long
)

@Immutable
data class InstallHistoryRecord(
    val packageName: String,
    val fileName: String,
    val status: String,
    val message: String,
    val timestampMs: Long
)

object ApkManagerEngine {
    private const val HISTORY_FILE = "apk_install_history.json"
    private const val BUF_SIZE = 131_072

    fun canRequestInstalls(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.packageManager.canRequestPackageInstalls() else true

    fun unknownSourcesSettingsIntent(context: Context): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
        } else null

    fun inspectApkFile(context: Context, apkFile: File): ApkInspectionReport {
        if (!apkFile.exists() || apkFile.length() == 0L) {
            return invalidReport(apkFile, "APK file is missing or empty.")
        }
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val pkgInfo = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        }.getOrNull() ?: return invalidReport(apkFile, "Corrupt or unreadable APK archive.")

        val appInfo = pkgInfo.applicationInfo?.apply {
            sourceDir = apkFile.absolutePath
            publicSourceDir = apkFile.absolutePath
        }
        val appName = runCatching { appInfo?.loadLabel(pm)?.toString() }.getOrNull().orEmpty().ifBlank { apkFile.nameWithoutExtension }
        val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode else @Suppress("DEPRECATION") pkgInfo.versionCode.toLong()
        val certSha = extractCertSha256(pkgInfo)
        val fileSha = sha256Of(apkFile)
        val abis = detectApkAbis(apkFile)

        val installed = runCatching { pm.getPackageInfo(pkgInfo.packageName, 0) }.getOrNull()
        val installedCode = installed?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
        }
        val relation = when {
            installedCode == null -> VersionRelation.NEW_INSTALL
            vCode > installedCode -> VersionRelation.UPDATE
            vCode == installedCode -> VersionRelation.SAME
            else -> VersionRelation.DOWNGRADE
        }

        return ApkInspectionReport(
            filePath = apkFile.absolutePath,
            fileName = apkFile.name,
            fileSizeBytes = apkFile.length(),
            appName = appName,
            packageName = pkgInfo.packageName,
            versionName = pkgInfo.versionName ?: "?",
            versionCode = vCode,
            minSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) appInfo?.minSdkVersion ?: 0 else 0,
            targetSdk = appInfo?.targetSdkVersion ?: 0,
            certSha256 = certSha,
            fileSha256 = fileSha,
            supportedAbis = abis,
            installedVersionName = installed?.versionName,
            relation = relation,
            isValid = true
        )
    }

    fun listInstalledApps(context: Context, includeSystem: Boolean = false): List<InstalledAppSummary> {
        val pm = context.packageManager
        val apps = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        return apps.mapNotNull { info ->
            val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (!includeSystem && isSys) return@mapNotNull null
            val pInfo = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull()
            val vCode = pInfo?.let {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
            } ?: 0L
            val srcFile = File(info.sourceDir)
            InstalledAppSummary(
                appName = runCatching { info.loadLabel(pm).toString() }.getOrDefault(info.packageName),
                packageName = info.packageName,
                versionName = pInfo?.versionName ?: "?",
                versionCode = vCode,
                isSystemApp = isSys,
                sourceApkPath = info.sourceDir,
                apkSizeBytes = if (srcFile.exists()) srcFile.length() else 0L
            )
        }.sortedBy { it.appName.lowercase(Locale.US) }
    }

    fun exportInstalledApk(app: InstalledAppSummary, destDir: File): Result<File> = runCatching {
        val src = File(app.sourceApkPath)
        if (!src.exists() || !src.canRead()) throw IOException("Android does not permit reading APK for ${app.packageName}.")
        destDir.mkdirs()
        val safeName = "${app.appName}_${app.versionName}.apk".replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dest = File(destDir, safeName)
        src.copyTo(dest, overwrite = true)
        dest
    }

    fun buildUninstallIntent(packageName: String): Intent =
        Intent(Intent.ACTION_DELETE, Uri.fromParts("package", packageName, null))

    /**
     * Initiates an official Android PackageInstaller session for single or split APKs.
     * ALWAYS triggers Android's system confirmation sheet — zero silent installation.
     */
    fun installApkSession(context: Context, apkFiles: List<File>, label: String): Result<Int> = runCatching {
        if (!canRequestInstalls(context)) {
            throw SecurityException("Enable 'Install unknown apps' for BladeRunner OTG first.")
        }
        val valid = apkFiles.filter { it.exists() && it.length() > 0L }
        if (valid.isEmpty()) throw IOException("No valid APK files provided.")

        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val totalSize = valid.sumOf { it.length() }
        params.setSize(totalSize)
        val sessionId = installer.createSession(params)

        installer.openSession(sessionId).use { session ->
            val buf = ByteArray(BUF_SIZE)
            valid.forEachIndexed { idx, file ->
                val splitName = if (idx == 0) "base.apk" else file.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                session.openWrite(splitName, 0, file.length()).use { out ->
                    FileInputStream(file).use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                    }
                    session.fsync(out)
                }
            }
            val callbackIntent = Intent(context, ApkInstallReceiver::class.java).apply {
                action = ApkInstallReceiver.ACTION_INSTALL_RESULT
                putExtra(ApkInstallReceiver.EXTRA_FILE_NAME, label)
            }
            val pendingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pending = PendingIntent.getBroadcast(context, sessionId, callbackIntent, pendingFlags)
            session.commit(pending.intentSender)
        }
        recordHistory(context, label, label, "SUBMITTED", "Sent to Android PackageInstaller for confirmation.")
        sessionId
    }

    fun recordHistory(context: Context, packageName: String, fileName: String, status: String, message: String) {
        runCatching {
            val file = File(context.applicationContext.filesDir, HISTORY_FILE)
            val current = readHistory(context).toMutableList()
            current.add(0, InstallHistoryRecord(packageName, fileName, status, message, System.currentTimeMillis()))
            val arr = JSONArray()
            current.take(60).forEach { r ->
                arr.put(
                    JSONObject()
                        .put("pkg", r.packageName)
                        .put("file", r.fileName)
                        .put("status", r.status)
                        .put("msg", r.message)
                        .put("ts", r.timestampMs)
                )
            }
            file.writeText(arr.toString(), Charsets.UTF_8)
        }
    }

    fun readHistory(context: Context): List<InstallHistoryRecord> = runCatching {
        val file = File(context.applicationContext.filesDir, HISTORY_FILE)
        if (!file.exists()) return emptyList()
        val arr = JSONArray(file.readText(Charsets.UTF_8))
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(InstallHistoryRecord(o.optString("pkg"), o.optString("file"), o.optString("status"), o.optString("msg"), o.optLong("ts")))
            }
        }
    }.getOrDefault(emptyList())

    private fun extractCertSha256(pkgInfo: PackageInfo): String {
        val sigBytes = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo = pkgInfo.signingInfo
                if (signingInfo != null) {
                    val list = if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners else signingInfo.signingCertificateHistory
                    list.firstOrNull()?.toByteArray()
                } else null
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.signatures?.firstOrNull()?.toByteArray()
            }
        }.getOrNull() ?: return "Unavailable"
        return MessageDigest.getInstance("SHA-256").digest(sigBytes).joinToString("") { "%02X".format(it) }.take(24) + "…"
    }

    private fun sha256Of(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUF_SIZE)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun detectApkAbis(apkFile: File): List<String> = runCatching {
        val abis = LinkedHashSet<String>()
        ZipInputStream(java.io.BufferedInputStream(FileInputStream(apkFile), BUF_SIZE)).use { zis ->
            var seen = 0
            while (seen < 20_000) {
                val e = zis.nextEntry ?: break
                seen++
                if (e.name.startsWith("lib/")) {
                    val abi = e.name.removePrefix("lib/").substringBefore('/')
                    if (abi.isNotBlank()) abis.add(abi)
                }
            }
        }
        if (abis.isEmpty()) listOf("Universal (pure Java/Kotlin)") else abis.toList()
    }.getOrDefault(emptyList())

    private fun invalidReport(file: File, note: String) = ApkInspectionReport(
        filePath = file.absolutePath,
        fileName = file.name,
        fileSizeBytes = file.length(),
        appName = file.name,
        packageName = "unknown",
        versionName = "?",
        versionCode = 0L,
        minSdk = 0,
        targetSdk = 0,
        certSha256 = "Unavailable",
        fileSha256 = "",
        supportedAbis = emptyList(),
        installedVersionName = null,
        relation = VersionRelation.NEW_INSTALL,
        isValid = false,
        errorNote = note
    )
}

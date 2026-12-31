package com.example.data.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class InternalDeviceStorageSummary(
    val deviceDisplayName: String,
    val manufacturer: String,
    val model: String,
    val androidVersionLabel: String,
    val totalBytes: Long,
    val availableBytes: Long,
    val usedBytes: Long,
    val usedFraction: Float,
    val rootDirectoryUri: Uri?,
    val downloadsDirectoryUri: Uri?,
    val canBrowseDirectly: Boolean
)

data class DiscoveredExternalVolume(
    val id: String,
    val displayName: String,
    val uuid: String?,
    val state: String,
    val isMounted: Boolean,
    val isReadOnly: Boolean,
    val filesystemHint: String,
    val totalBytes: Long?,
    val availableBytes: Long?,
    val usedBytes: Long?,
    val usedFraction: Float?,
    val directBrowseUri: Uri?,
    val canBrowseDirectly: Boolean
)

/**
 * Discovers real internal storage and OS-mounted removable volumes (USB OTG flash drives,
 * SD card readers, MicroSD cards) using standard public Android SDK APIs:
 * `Build`, `Environment`, `StatFs`, and `StorageManager.storageVolumes`.
 *
 * Never fabricates fictional capacities, device names, or filesystem labels.
 */
class DeviceStorageDiscovery(
    private val context: Context,
    private val accessCoordinator: StorageAccessCoordinator
) {

    fun resolveDeviceDisplayName(): String {
        val rawMfg = Build.MANUFACTURER?.trim().orEmpty()
        val rawModel = Build.MODEL?.trim().orEmpty()
        if (rawModel.isEmpty() && rawMfg.isEmpty()) return "Android Device"
        if (rawMfg.isEmpty()) return formatTitleToken(rawModel)
        if (rawModel.isEmpty()) return formatTitleToken(rawMfg)
        return if (rawModel.startsWith(rawMfg, ignoreCase = true)) {
            formatTitleToken(rawModel)
        } else {
            "${formatTitleToken(rawMfg)} $rawModel"
        }
    }

    suspend fun inspectInternalStorage(): InternalDeviceStorageSummary = withContext(Dispatchers.IO) {
        val snapshot = accessCoordinator.currentSnapshot()
        val canDirectBrowse = snapshot.isEnhancedStorageGranted

        val dataStat = runCatching {
            val targetPath = Environment.getExternalStorageDirectory()?.takeIf { it.exists() }
                ?: Environment.getDataDirectory()
            StatFs(targetPath.path)
        }.getOrNull()

        val total = dataStat?.totalBytes?.coerceAtLeast(0L) ?: 0L
        val avail = dataStat?.availableBytes?.coerceAtLeast(0L) ?: 0L
        val used = (total - avail).coerceAtLeast(0L)
        val fraction = if (total > 0L) (used.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f) else 0f

        val extDir = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        val dlDir = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()

        val directReadable = canDirectBrowse && extDir != null && extDir.exists() && extDir.canRead()

        InternalDeviceStorageSummary(
            deviceDisplayName = resolveDeviceDisplayName(),
            manufacturer = formatTitleToken(Build.MANUFACTURER.orEmpty().ifBlank { "Android" }),
            model = Build.MODEL.orEmpty().ifBlank { "Device" },
            androidVersionLabel = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            totalBytes = total,
            availableBytes = avail,
            usedBytes = used,
            usedFraction = fraction,
            rootDirectoryUri = if (directReadable) Uri.fromFile(extDir) else null,
            downloadsDirectoryUri = if (directReadable && dlDir != null && dlDir.exists()) Uri.fromFile(dlDir) else null,
            canBrowseDirectly = directReadable
        )
    }

    suspend fun discoverExternalVolumes(): List<DiscoveredExternalVolume> = withContext(Dispatchers.IO) {
        val storageManager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            ?: return@withContext emptyList()
        val snapshot = accessCoordinator.currentSnapshot()
        val hasDirectAccess = snapshot.isEnhancedStorageGranted
        val legacyExternalAppDirs: List<String> = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            runCatching { context.getExternalFilesDirs(null)?.mapNotNull { it?.absolutePath }.orEmpty() }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }

        try {
            storageManager.storageVolumes
                .filter { it.isRemovable }
                .mapIndexed { idx, vol ->
                    val desc = runCatching { vol.getDescription(context) }.getOrNull()
                        ?.takeIf { it.isNotBlank() } ?: "Removable Drive ${idx + 1}"
                    val state = runCatching { vol.state }.getOrDefault(Environment.MEDIA_UNKNOWN)
                    val mounted = state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY
                    val readOnly = state == Environment.MEDIA_MOUNTED_READ_ONLY
                    val uuid = runCatching { vol.uuid }.getOrNull()

                    val dir: File? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        runCatching { vol.directory }.getOrNull()
                    } else {
                        resolveLegacyVolumeDirectory(uuid, legacyExternalAppDirs)
                    }

                    val stat = if (mounted && dir != null && dir.exists()) {
                        runCatching { StatFs(dir.path) }.getOrNull()
                    } else null

                    val total = stat?.totalBytes?.takeIf { it > 0L }
                    val avail = stat?.availableBytes?.takeIf { it >= 0L }
                    val used = if (total != null && avail != null) (total - avail).coerceAtLeast(0L) else null
                    val fraction = if (total != null && used != null && total > 0L) {
                        (used.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
                    } else null

                    val directBrowseable = hasDirectAccess && mounted && dir != null && dir.exists() && dir.canRead()
                    val detectedFs = if (mounted && dir != null) {
                        TransferPreflightValidator.detectMountedFilesystemForPath(dir.path)?.filesystemLabel
                    } else null

                    DiscoveredExternalVolume(
                        id = uuid ?: "${desc}_$idx",
                        displayName = desc,
                        uuid = uuid,
                        state = state,
                        isMounted = mounted,
                        isReadOnly = readOnly || (dir != null && !dir.canWrite()),
                        filesystemHint = when {
                            detectedFs != null -> "$detectedFs (OS-Mounted)"
                            mounted -> "OS-Mounted (SAF / Kernel)"
                            else -> "Unmounted ($state)"
                        },
                        totalBytes = total,
                        availableBytes = avail,
                        usedBytes = used,
                        usedFraction = fraction,
                        directBrowseUri = if (directBrowseable) Uri.fromFile(dir) else null,
                        canBrowseDirectly = directBrowseable
                    )
                }
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun resolveLegacyVolumeDirectory(uuid: String?, appExternalDirs: List<String>): File? {
        if (!uuid.isNullOrBlank()) {
            for (path in appExternalDirs) {
                val root = extractRemovableRootFromAppExternalDir(path, expectedUuid = uuid)
                if (root != null) {
                    val file = File(root)
                    if (file.exists()) return file
                }
            }
            val directCandidate = File("/storage/$uuid")
            if (directCandidate.exists()) return directCandidate
        }
        return null
    }

    private fun formatTitleToken(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        // Preserve acronyms like HMD, OPPO, ASUS, ZTE
        if (trimmed.length <= 4 && trimmed.all { it.isUpperCase() || it.isDigit() }) return trimmed
        return trimmed.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
        }
    }

    companion object {
        /**
         * Pure-Kotlin helper extracting `/storage/<UUID>` from an Android 8–10 app-specific
         * external files directory like `/storage/4A3B-9C1D/Android/data/com.pkg/files`.
         */
        fun extractRemovableRootFromAppExternalDir(
            appExternalDirPath: String,
            expectedUuid: String? = null
        ): String? {
            val idx = appExternalDirPath.indexOf("/Android/data/")
            if (idx <= 0) return null
            val candidateRoot = appExternalDirPath.substring(0, idx).trimEnd('/')
            val parsed = WriteRouteResolver.parseRemovableMountPath(candidateRoot) ?: return null
            val foundUuid = parsed.first
            if (expectedUuid != null && !foundUuid.equals(expectedUuid, ignoreCase = true)) {
                return null
            }
            return "/storage/$foundUuid"
        }

        /**
         * Builds the official Stock Android 10–16+ `StorageVolume.createOpenDocumentTreeIntent()`
         * targeted directly at the removable USB OTG / SD volume matching [volumeUuid] (or the
         * first mounted removable volume if [volumeUuid] is null and only one is attached).
         * Returns `null` on API < 29 or if no matching removable volume is mounted.
         */
        fun buildOpenDocumentTreeIntentForVolume(context: Context, volumeUuid: String?): Intent? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            val storageManager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                ?: return null
            return runCatching {
                val mountedRemovable = storageManager.storageVolumes.filter { vol ->
                    vol.isRemovable &&
                        (vol.state == Environment.MEDIA_MOUNTED || vol.state == Environment.MEDIA_MOUNTED_READ_ONLY)
                }
                val target = when {
                    !volumeUuid.isNullOrBlank() -> mountedRemovable.firstOrNull { vol ->
                        vol.uuid?.equals(volumeUuid, ignoreCase = true) == true
                    }
                    mountedRemovable.size == 1 -> mountedRemovable.first()
                    else -> null
                }
                target?.createOpenDocumentTreeIntent()
            }.getOrNull()
        }
    }
}

package com.example.data.storage

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.compose.runtime.Immutable
import java.io.File

@Immutable
data class StorageVolumeCard(
    val id: String,
    val label: String,
    val path: String,
    val isRemovable: Boolean,
    val totalBytes: Long,
    val freeBytes: Long,
    val isWritable: Boolean
)

object DeviceStorageDiscovery {

    fun discoverVolumes(context: Context): List<StorageVolumeCard> {
        val result = mutableListOf<StorageVolumeCard>()
        val internalRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        if (internalRoot != null && internalRoot.exists()) {
            val (total, free) = readStat(internalRoot.absolutePath)
            result.add(
                StorageVolumeCard(
                    id = "internal",
                    label = "Internal Storage",
                    path = internalRoot.absolutePath,
                    isRemovable = false,
                    totalBytes = total,
                    freeBytes = free,
                    isWritable = internalRoot.canWrite()
                )
            )
        }

        // Discover removable SD cards / mounted USB volumes from app-specific external dirs
        val seenPaths = HashSet<String>().apply { internalRoot?.absolutePath?.let(::add) }
        val appDirs = runCatching { context.getExternalFilesDirs(null) }.getOrNull().orEmpty()
        appDirs.forEach { appDir ->
            val rootPath = appDir?.absolutePath?.let { extractRemovableRootFromAppExternalDir(it, null) }
            if (rootPath != null && seenPaths.add(rootPath)) {
                val file = File(rootPath)
                if (file.exists()) {
                    val (total, free) = readStat(rootPath)
                    result.add(
                        StorageVolumeCard(
                            id = rootPath,
                            label = "Removable (${file.name})",
                            path = rootPath,
                            isRemovable = true,
                            totalBytes = total,
                            freeBytes = free,
                            isWritable = file.canWrite()
                        )
                    )
                }
            }
        }

        // Check StorageManager volumes on Android 7+
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        runCatching {
            sm?.storageVolumes?.forEach { vol ->
                if (vol.isRemovable) {
                    val uuid = vol.uuid
                    val path = if (!uuid.isNullOrBlank()) "/storage/$uuid" else null
                    if (path != null && seenPaths.add(path)) {
                        val file = File(path)
                        if (file.exists()) {
                            val (total, free) = readStat(path)
                            result.add(
                                StorageVolumeCard(
                                    id = uuid.orEmpty(),
                                    label = vol.getDescription(context) ?: "External Drive",
                                    path = path,
                                    isRemovable = true,
                                    totalBytes = total,
                                    freeBytes = free,
                                    isWritable = file.canWrite()
                                )
                            )
                        }
                    }
                }
            }
        }

        return result
    }

    /**
     * Pure-JVM helper extracting `/storage/XXXX-XXXX` from an app-specific external path
     * like `/storage/4A3B-9C1D/Android/data/com.example/files`.
     */
    fun extractRemovableRootFromAppExternalDir(
        appExternalDirPath: String,
        expectedUuid: String?
    ): String? {
        val norm = appExternalDirPath.replace('\\', '/')
        val regex = Regex("^/storage/([0-9A-Za-z._-]+)/Android/data/.*$")
        val match = regex.matchEntire(norm) ?: return null
        val uuid = match.groupValues[1]
        if (uuid.equals("emulated", ignoreCase = true) || uuid.equals("self", ignoreCase = true)) {
            return null
        }
        if (!expectedUuid.isNullOrBlank() && !uuid.equals(expectedUuid, ignoreCase = true)) {
            return null
        }
        return "/storage/$uuid"
    }

    fun readStat(path: String): Pair<Long, Long> = runCatching {
        val stat = StatFs(path)
        stat.totalBytes to stat.availableBytes
    }.getOrDefault(0L to 0L)
}

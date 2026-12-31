package com.example.data.storage

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.example.data.SavedFolderRoot
import com.example.data.usb.NtfsMountMode
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Snapshot of a persisted SAF tree grant used for pure-Kotlin route matching & unit tests.
 */
data class PersistedSafGrantDescriptor(
    val treeUriString: String,
    val volumeUuid: String?,
    val displayName: String,
    val isWritable: Boolean,
    val treeBasePath: String = ""
)

/**
 * Snapshot of an active direct USB OTG partition used for pure-Kotlin route matching & unit tests.
 */
data class ActiveUsbPartitionDescriptor(
    val deviceId: Int,
    val partitionIndex: Int,
    val displayName: String,
    val isWritable: Boolean,
    val isDirtyNtfs: Boolean = false,
    val canUnlockNtfsOverride: Boolean = false,
    val ntfsMountMode: NtfsMountMode? = null,
    val rootUriString: String = "usb://$deviceId/$partitionIndex/"
)

/**
 * Deterministic automatic write-path router for BladeRunner OTG (Android 7–16, phones/tablets/TV).
 *
 * Route precedence when writing to an external/removable path:
 * 1. Direct writable `file://` path (Internal Storage or OEM-writable external mount).
 * 2. Persisted writable SAF Document Tree matching the removable volume's UUID (`/storage/XXXX-XXXX/...`)
 *    and covering the target subpath (root or deepest matching subfolder grant), automatically
 *    translating nested relative subpaths without duplicating folder segments!
 * 3. Active writable Tier-3 Direct USB OTG session (`usb://`) when connected.
 * 4. Structured [WriteRouteResolution.NeedsUserAction] prompt (SAF picker or USB OTG mode) — never looping silently!
 */
class WriteRouteResolver(
    private val context: Context,
    private val usbEngine: UsbBlockStorageEngine
) {
    private val directWriteProbeCache = ConcurrentHashMap<String, Pair<Long, Boolean>>()

    fun invalidateProbeCache() {
        directWriteProbeCache.clear()
    }

    fun resolveForUri(
        destinationUri: Uri,
        savedRoots: List<SavedFolderRoot>,
        hasPhysicalUsbAttached: Boolean,
        createMissingDirectories: Boolean = true
    ): WriteRouteResolution {
        val safGrants = buildSafGrantDescriptors(savedRoots)
        val usbParts = usbEngine.mountedPartitions.value.map { part ->
            ActiveUsbPartitionDescriptor(
                deviceId = part.deviceId,
                partitionIndex = part.partitionIndex,
                displayName = part.displayName,
                isWritable = !part.isReadOnly,
                isDirtyNtfs = part.isDirtyVolume,
                canUnlockNtfsOverride = part.canUnlockNtfsOverride,
                ntfsMountMode = part.ntfsMountMode,
                rootUriString = part.rootUri.toString()
            )
        }

        val scheme = destinationUri.scheme.orEmpty()
        return when (scheme) {
            "file" -> {
                val path = destinationUri.path.orEmpty()
                val dir = File(path)
                val isInternal = isInternalStoragePath(path)
                val directWritable = canWriteDirectly(dir)
                if (directWritable) {
                    WriteRouteResolution.Resolved(
                        routeKind = WriteRouteKind.DIRECT_FILE_PATH,
                        targetKind = if (isInternal) StorageTargetKind.INTERNAL_STORAGE else StorageTargetKind.REMOVABLE_SD_OR_USB_OS,
                        effectiveUri = destinationUri,
                        displaySummary = if (isInternal) "Internal Storage (File Path)" else "External Volume (File Path)"
                    )
                } else {
                    resolveRemovableFallback(
                        rawFilePath = path,
                        originalUri = destinationUri,
                        safGrants = safGrants,
                        usbPartitions = usbParts,
                        hasPhysicalUsbAttached = hasPhysicalUsbAttached,
                        safSubpathMapper = { grantUriStr, relSubpath ->
                            mapSafSubpath(grantUriStr, relSubpath, createMissingDirectories)?.let { it to it.toString() }
                        },
                        usbSubpathBuilder = { devId, partIdx, relSubpath ->
                            val built = UsbBlockStorageEngine.buildUsbUri(devId, partIdx, "/$relSubpath")
                            built to built.toString()
                        }
                    )
                }
            }

            UsbBlockStorageEngine.USB_SCHEME -> {
                val parsed = UsbBlockStorageEngine.parseUsbUri(destinationUri)
                val part = parsed?.let { p ->
                    usbParts.firstOrNull { it.deviceId == p.deviceId && it.partitionIndex == p.partitionIndex }
                }
                resolveUsbTarget(
                    originalUri = destinationUri,
                    partition = part
                )
            }

            "content" -> {
                val doc = StorageSafetyHelpers.resolveSafDocument(context, destinationUri)
                if (doc != null && doc.exists() && doc.canWrite()) {
                    WriteRouteResolution.Resolved(
                        routeKind = WriteRouteKind.SAF_DOCUMENT_TREE,
                        targetKind = StorageTargetKind.SAF_TREE,
                        effectiveUri = doc.uri,
                        displaySummary = "SAF Folder Access (${doc.name ?: "External Folder"})"
                    )
                } else {
                    WriteRouteResolution.NeedsUserAction(
                        targetKind = StorageTargetKind.SAF_TREE,
                        originalUri = destinationUri,
                        primaryAction = WriteRecoveryAction.REQUEST_SAF_FOLDER,
                        secondaryAction = if (hasPhysicalUsbAttached) WriteRecoveryAction.USE_USB_OTG_BRIDGE else WriteRecoveryAction.NONE,
                        title = "Re-authorize External Folder (SAF)",
                        message = "Android revoked or restricted write permission for this folder. Tap Grant Folder Access (SAF) to restore full Read/Write."
                    )
                }
            }

            else -> WriteRouteResolution.BlockedReadOnly(
                targetKind = StorageTargetKind.MEDIA_STORE,
                originalUri = destinationUri,
                title = "Read-Only Virtual Category",
                reason = "This smart category view is read-only. Open a folder in Internal Storage, SD Card, or USB OTG to write files."
            )
        }
    }

    /**
     * Lightweight badge label for the browser header showing the active write route for [currentUri].
     */
    fun describeRouteBadge(
        currentUri: Uri?,
        savedRoots: List<SavedFolderRoot>,
        hasPhysicalUsbAttached: Boolean
    ): WriteRouteKind {
        if (currentUri == null) return WriteRouteKind.READ_ONLY
        return resolveForUri(
            destinationUri = currentUri,
            savedRoots = savedRoots,
            hasPhysicalUsbAttached = hasPhysicalUsbAttached,
            createMissingDirectories = false
        ).routeKind
    }

    private fun buildSafGrantDescriptors(savedRoots: List<SavedFolderRoot>): List<PersistedSafGrantDescriptor> {
        val result = mutableListOf<PersistedSafGrantDescriptor>()
        val seen = HashSet<String>()

        // 1. Live persisted URI permissions from ContentResolver
        runCatching {
            context.contentResolver.persistedUriPermissions.forEach { perm ->
                if (perm.isWritePermission) {
                    val uriStr = perm.uri.toString()
                    if (seen.add(uriStr)) {
                        val parsedGrant = extractSafVolumeAndBasePath(uriStr)
                        val uuid = parsedGrant?.first
                        val basePath = parsedGrant?.second.orEmpty()
                        val name = savedRoots.firstOrNull { it.uriString == uriStr }?.displayName ?: (uuid ?: "External Storage")
                        result.add(
                            PersistedSafGrantDescriptor(
                                treeUriString = uriStr,
                                volumeUuid = uuid,
                                displayName = name,
                                isWritable = true,
                                treeBasePath = basePath
                            )
                        )
                    }
                }
            }
        }

        // 2. Saved roots fallback
        savedRoots.forEach { root ->
            if (root.uriString.startsWith("content://") && seen.add(root.uriString)) {
                val parsed = root.uriString.toUri()
                val doc = StorageSafetyHelpers.resolveSafDocument(context, parsed)
                val writable = doc != null && doc.exists() && doc.canWrite()
                val parsedGrant = extractSafVolumeAndBasePath(root.uriString)
                result.add(
                    PersistedSafGrantDescriptor(
                        treeUriString = root.uriString,
                        volumeUuid = parsedGrant?.first,
                        displayName = root.displayName,
                        isWritable = writable,
                        treeBasePath = parsedGrant?.second.orEmpty()
                    )
                )
            }
        }
        return result
    }

    private fun mapSafSubpath(
        treeUriString: String,
        relativeSubpath: String,
        createMissingDirectories: Boolean
    ): Uri? {
        val treeUri = treeUriString.toUri()
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        if (!rootDoc.exists() || !rootDoc.canWrite()) return null
        val segments = relativeSubpath.trim('/').split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return rootDoc.uri

        var current = rootDoc
        for (segment in segments) {
            val child = current.findFile(segment)
                ?: if (createMissingDirectories) current.createDirectory(segment) else return null
            if (child == null || !child.isDirectory) return null
            current = child
        }
        return current.uri
    }

    private fun canWriteDirectly(dir: File): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        if (!dir.canWrite()) return false
        // On Android 10+, File.canWrite() can return true on removable /storage/XXXX-XXXX
        // even when POSIX open(O_CREAT) fails with EACCES; perform a short-TTL cached probe!
        if (!isInternalStoragePath(dir.absolutePath)) {
            val cacheKey = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            val nowMs = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(System.currentTimeMillis())
            directWriteProbeCache[cacheKey]?.let { (ts, result) ->
                if ((nowMs - ts) in 0L..PROBE_CACHE_TTL_MS) {
                    return result
                }
            }
            val writable = runCatching {
                val probe = File(dir, ".br_probe_${System.nanoTime()}")
                val created = probe.createNewFile()
                if (created) probe.delete()
                created
            }.getOrDefault(false)
            directWriteProbeCache[cacheKey] = nowMs to writable
            return writable
        }
        return true
    }

    private fun isInternalStoragePath(path: String): Boolean {
        val primary = runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrNull().orEmpty()
        return path.startsWith("/storage/emulated/") ||
            path.startsWith("/sdcard") ||
            (primary.isNotBlank() && path.startsWith(primary))
    }

    companion object {
        private const val PROBE_CACHE_TTL_MS = 5_000L
        private val REMOVABLE_STORAGE_REGEX = Regex("^/storage/([0-9A-Za-z._-]+)(?:/(.*))?$")

        /**
         * Extracts `(volumeUuid, relativeSubpath)` from a removable mount path like
         * `/storage/1A2B-3C4D/Movies/Action` -> `("1A2B-3C4D", "Movies/Action")`.
         * Returns `null` for `/storage/emulated/...` or `/storage/self/...`.
         */
        fun parseRemovableMountPath(rawPath: String): Pair<String, String>? {
            val normalized = rawPath.trimEnd('/')
            val match = REMOVABLE_STORAGE_REGEX.matchEntire(normalized) ?: return null
            val uuid = match.groupValues[1]
            if (uuid.equals("emulated", ignoreCase = true) || uuid.equals("self", ignoreCase = true)) {
                return null
            }
            val sub = match.groupValues.getOrNull(2).orEmpty().trim('/')
            return uuid to sub
        }

        /**
         * Extracts `(volumeUuid, baseSubpath)` from a SAF tree/document URI string.
         * Examples:
         * - `.../tree/1A2B-3C4D%3A` -> `("1A2B-3C4D", "")`
         * - `.../tree/1A2B-3C4D%3AMovies%2F4K` -> `("1A2B-3C4D", "Movies/4K")`
         */
        fun extractSafVolumeAndBasePath(uriString: String): Pair<String, String>? {
            val decoded = runCatching { java.net.URLDecoder.decode(uriString, "UTF-8") }.getOrDefault(uriString)
            val marker = "/tree/"
            val idx = decoded.indexOf(marker)
            if (idx < 0) return null
            val afterTree = decoded.substring(idx + marker.length)
            val docId = afterTree.substringBefore("/document/")
            val colonIdx = docId.indexOf(':')
            val volume = (if (colonIdx > 0) docId.substring(0, colonIdx) else docId).trim()
            if (volume.isEmpty()) return null
            val basePath = if (colonIdx >= 0) {
                docId.substring(colonIdx + 1).trim('/')
            } else {
                ""
            }
            return volume to basePath
        }

        /**
         * Extracts the storage volume UUID (e.g. `1A2B-3C4D` or `primary`) from a SAF tree/document URI string.
         */
        fun extractSafVolumeUuid(uriString: String): String? =
            extractSafVolumeAndBasePath(uriString)?.first

        /**
         * Computes the relative path inside a SAF grant whose tree base path is [grantBasePath]
         * to reach [targetSubpath].
         * - Root grant (`grantBasePath == ""`) covers every path -> returns normalized [targetSubpath].
         * - Subfolder grant (`grantBasePath == "Movies"`) covers `"Movies"` -> `""`, and `"Movies/Action"` -> `"Action"`.
         * - Sibling or parent outside the grant (`targetSubpath == "DCIM"` or `"MoviesExtra"`) -> returns `null`!
         */
        fun computeRelativeSubpathForGrant(targetSubpath: String, grantBasePath: String): String? {
            val normTarget = targetSubpath.trim('/')
            val normBase = grantBasePath.trim('/')
            if (normBase.isEmpty()) return normTarget
            if (normTarget.equals(normBase, ignoreCase = true)) return ""
            val prefix = "$normBase/"
            return if (normTarget.startsWith(prefix, ignoreCase = true)) {
                normTarget.substring(prefix.length).trim('/')
            } else {
                null
            }
        }

        /**
         * Pure-Kotlin deterministic fallback router for read-only `/storage/XXXX-XXXX/...` paths.
         * Fully unit-testable on the JVM without Android runtime stubs.
         */
        fun resolveRemovableFallback(
            rawFilePath: String,
            originalUri: Uri?,
            safGrants: List<PersistedSafGrantDescriptor>,
            usbPartitions: List<ActiveUsbPartitionDescriptor>,
            hasPhysicalUsbAttached: Boolean,
            safSubpathMapper: (treeUriString: String, relativeSubpath: String) -> Pair<Uri?, String>?,
            usbSubpathBuilder: (deviceId: Int, partitionIndex: Int, relativeSubpath: String) -> Pair<Uri?, String>
        ): WriteRouteResolution {
            val parsed = parseRemovableMountPath(rawFilePath)
            val uuid = parsed?.first
            val relSubpath = parsed?.second.orEmpty()

            // 1. Prefer deepest matching persisted writable SAF grant covering (uuid, relSubpath)
            if (uuid != null) {
                val matchingGrants = safGrants
                    .asSequence()
                    .filter { grant ->
                        grant.isWritable && grant.volumeUuid != null && grant.volumeUuid.equals(uuid, ignoreCase = true)
                    }
                    .mapNotNull { grant ->
                        val effectiveBase = grant.treeBasePath.ifBlank {
                            extractSafVolumeAndBasePath(grant.treeUriString)?.second.orEmpty()
                        }
                        val grantRelative = computeRelativeSubpathForGrant(relSubpath, effectiveBase)
                        if (grantRelative != null) Triple(grant, grantRelative, effectiveBase.length) else null
                    }
                    .sortedByDescending { it.third }
                    .toList()

                for ((grant, grantRelative, _) in matchingGrants) {
                    val mapped = safSubpathMapper(grant.treeUriString, grantRelative)
                    if (mapped != null) {
                        return WriteRouteResolution.Resolved(
                            routeKind = WriteRouteKind.SAF_DOCUMENT_TREE,
                            targetKind = StorageTargetKind.REMOVABLE_SD_OR_USB_OS,
                            effectiveUri = mapped.first,
                            effectiveUriString = mapped.second,
                            displaySummary = "Auto-routed via SAF Folder Access (${grant.displayName})"
                        )
                    }
                }
            }

            // 2. Fallback to an active writable Direct USB OTG partition ONLY when the volume identity matches.
            // Never silently redirect a read-only SD/USB path onto a different attached USB drive.
            val writableUsb = usbPartitions.filter { it.isWritable }
            val matchedUsb = if (uuid != null) {
                writableUsb.firstOrNull { it.displayName.equals(uuid, ignoreCase = true) }
            } else {
                null
            }
            if (matchedUsb != null) {
                val mappedUsb = usbSubpathBuilder(matchedUsb.deviceId, matchedUsb.partitionIndex, relSubpath)
                return WriteRouteResolution.Resolved(
                    routeKind = WriteRouteKind.USB_OTG_BRIDGE,
                    targetKind = StorageTargetKind.DIRECT_USB_OTG,
                    effectiveUri = mappedUsb.first,
                    effectiveUriString = mappedUsb.second,
                    displaySummary = "Auto-routed via Direct USB OTG (${matchedUsb.displayName})"
                )
            }

            // 3. No automatic writable route -> present clean, non-looping user recovery action
            return WriteRouteResolution.NeedsUserAction(
                targetKind = StorageTargetKind.REMOVABLE_SD_OR_USB_OS,
                originalUri = originalUri,
                primaryAction = WriteRecoveryAction.REQUEST_SAF_FOLDER,
                secondaryAction = if (hasPhysicalUsbAttached || usbPartitions.isNotEmpty()) {
                    WriteRecoveryAction.USE_USB_OTG_BRIDGE
                } else {
                    WriteRecoveryAction.NONE
                },
                title = "Unlock Write Access for External Drive",
                message = buildString {
                    append("Android mounted ")
                    append(uuid ?: "this external drive")
                    append(" read-only at the file-path level. Grant one-time SAF Folder Access to enable full Read/Write, Copy, Move, Rename, and Delete.")
                },
                volumeHint = uuid
            )
        }

        /**
         * Pure-Kotlin deterministic route evaluator for `usb://` partitions.
         */
        fun resolveUsbTarget(
            originalUri: Uri?,
            partition: ActiveUsbPartitionDescriptor?
        ): WriteRouteResolution {
            if (partition == null) {
                return WriteRouteResolution.BlockedReadOnly(
                    targetKind = StorageTargetKind.DIRECT_USB_OTG,
                    originalUri = originalUri,
                    title = "USB Drive Not Mounted",
                    reason = "This USB OTG partition is no longer mounted. Reconnect the drive and try again."
                )
            }
            if (partition.isWritable) {
                return WriteRouteResolution.Resolved(
                    routeKind = WriteRouteKind.USB_OTG_BRIDGE,
                    targetKind = StorageTargetKind.DIRECT_USB_OTG,
                    effectiveUri = originalUri,
                    effectiveUriString = originalUri?.toString() ?: partition.rootUriString,
                    displaySummary = "USB OTG Bridge (${partition.displayName})"
                )
            }
            val reason = when (partition.ntfsMountMode) {
                NtfsMountMode.READ_ONLY_DIRTY_FALLBACK ->
                    "Mounted Read-Only to protect data because this NTFS drive was not safely ejected or has Windows Fast Startup enabled. Run chkdsk on Windows or tap Unlock NTFS R/W Override."
                NtfsMountMode.READ_ONLY_USER_LOCKED ->
                    "Force Read-Only lock is currently enabled for this NTFS drive. Toggle Force Read-Only off in the drive menu to write."
                NtfsMountMode.READ_ONLY_HARDWARE ->
                    "This drive reports hardware write-protection or incomplete metadata."
                null, NtfsMountMode.READ_WRITE ->
                    "${partition.displayName} is mounted Read-Only."
            }
            return WriteRouteResolution.BlockedReadOnly(
                targetKind = StorageTargetKind.DIRECT_USB_OTG,
                originalUri = originalUri,
                title = if (partition.isDirtyNtfs) "NTFS Mounted Read-Only" else "USB Drive Read-Only",
                reason = reason,
                ntfsMountMode = partition.ntfsMountMode,
                canUnlockOverride = partition.canUnlockNtfsOverride,
                usbDeviceId = partition.deviceId,
                usbPartitionIndex = partition.partitionIndex
            )
        }

        /**
         * Helper to build an initial SAF picker hint URI for `/storage/XXXX-XXXX` on Android 8+.
         */
        fun buildSafInitialTreeHintUri(volumeUuid: String?): Uri? {
            if (volumeUuid.isNullOrBlank()) return null
            return runCatching {
                DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents",
                    "$volumeUuid:"
                )
            }.getOrNull()
        }
    }
}

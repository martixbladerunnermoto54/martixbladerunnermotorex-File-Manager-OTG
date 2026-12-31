package com.example.data.storage

import android.net.Uri
import androidx.compose.runtime.Immutable
import com.example.data.usb.NtfsMountMode
import java.io.IOException

/**
 * Active write-route transport used by BladeRunner OTG for the current destination folder.
 */
enum class WriteRouteKind(
    val displayLabel: String,
    val badgeLabel: String
) {
    DIRECT_FILE_PATH("File Path", "File Path"),
    SAF_DOCUMENT_TREE("SAF Folder Access", "SAF Folder Access"),
    USB_OTG_BRIDGE("USB OTG Bridge", "USB OTG Bridge"),
    READ_ONLY("Read-Only", "Read-Only")
}

/**
 * Explicit user recovery action surfaced when a destination cannot be written automatically.
 */
enum class WriteRecoveryAction(val label: String) {
    REQUEST_SAF_FOLDER("Grant Folder Access (SAF)"),
    USE_USB_OTG_BRIDGE("Switch to USB OTG Mode"),
    UNLOCK_NTFS_OVERRIDE("Unlock NTFS R/W Override"),
    NONE("Continue Read-Only")
}

/**
 * Classification of the destination URI's underlying Android storage tier.
 */
enum class StorageTargetKind {
    INTERNAL_STORAGE,
    REMOVABLE_SD_OR_USB_OS,
    SAF_TREE,
    DIRECT_USB_OTG,
    MEDIA_STORE
}

/**
 * Deterministic outcome produced by [WriteRouteResolver] before executing any write operation
 * (create folder, copy/paste, move, rename, delete, extract, or APK/XAPK conversion).
 */
sealed interface WriteRouteResolution {
    val routeKind: WriteRouteKind
    val targetKind: StorageTargetKind

    data class Resolved(
        override val routeKind: WriteRouteKind,
        override val targetKind: StorageTargetKind,
        val effectiveUri: Uri?,
        val effectiveUriString: String = effectiveUri?.toString().orEmpty(),
        val displaySummary: String
    ) : WriteRouteResolution

    data class NeedsUserAction(
        override val targetKind: StorageTargetKind,
        val originalUri: Uri?,
        val primaryAction: WriteRecoveryAction,
        val secondaryAction: WriteRecoveryAction = WriteRecoveryAction.NONE,
        val title: String,
        val message: String,
        val volumeHint: String? = null
    ) : WriteRouteResolution {
        override val routeKind: WriteRouteKind = WriteRouteKind.READ_ONLY
    }

    data class BlockedReadOnly(
        override val targetKind: StorageTargetKind,
        val originalUri: Uri?,
        val title: String,
        val reason: String,
        val ntfsMountMode: NtfsMountMode? = null,
        val canUnlockOverride: Boolean = false,
        val usbDeviceId: Int? = null,
        val usbPartitionIndex: Int? = null
    ) : WriteRouteResolution {
        override val routeKind: WriteRouteKind = WriteRouteKind.READ_ONLY
    }
}

/**
 * Structured storage failure categories mapped from low-level Android / USB / SAF exceptions.
 */
enum class StorageErrorCode {
    PERMISSION_REQUIRED,
    READ_ONLY_FILESYSTEM,
    NTFS_DIRTY_READ_ONLY,
    INSUFFICIENT_SPACE,
    FAT32_FILE_TOO_LARGE,
    DEVICE_DISCONNECTED,
    NAME_CONFLICT,
    INVALID_NAME,
    IO_FAILURE
}

@Immutable
data class StorageDiagnosticError(
    val code: StorageErrorCode,
    val title: String,
    val userMessage: String,
    val suggestedAction: WriteRecoveryAction = WriteRecoveryAction.NONE
)

/**
 * Pure-Kotlin classifier that converts raw [Throwable] instances from File/SAF/USB operations
 * into concise, actionable [StorageDiagnosticError] diagnostics for users and tests.
 */
object StorageDiagnosticMapper {

    fun classify(throwable: Throwable, targetHint: String? = null): StorageDiagnosticError {
        val raw = buildString {
            append(throwable.message.orEmpty())
            throwable.cause?.message?.let {
                append(' ')
                append(it)
            }
        }
        val lower = raw.lowercase(java.util.Locale.US)
        val label = targetHint?.takeIf { it.isNotBlank() } ?: "target storage"

        return when {
            lower.contains("enospc") || lower.contains("no space left") || lower.contains("not enough free space") ||
                lower.contains("insufficient space") -> StorageDiagnosticError(
                code = StorageErrorCode.INSUFFICIENT_SPACE,
                title = "Not Enough Free Space",
                userMessage = "There is not enough free space on $label to complete this operation."
            )

            lower.contains("4 gib") || lower.contains("fat32") && lower.contains("limit") -> StorageDiagnosticError(
                code = StorageErrorCode.FAT32_FILE_TOO_LARGE,
                title = "FAT32 4 GiB File Limit",
                userMessage = "FAT32 limits single files to 4 GiB - 1 byte. Use Split/Join or an exFAT/NTFS drive for larger files."
            )

            lower.contains("dirty") || lower.contains("fast startup") || lower.contains("hibernat") -> StorageDiagnosticError(
                code = StorageErrorCode.NTFS_DIRTY_READ_ONLY,
                title = "NTFS Mounted Read-Only",
                userMessage = "This NTFS volume was mounted Read-Only to protect data. Run chkdsk on Windows or tap Unlock R/W Override.",
                suggestedAction = WriteRecoveryAction.UNLOCK_NTFS_OVERRIDE
            )

            lower.contains("ejected") || lower.contains("disconnected") || lower.contains("no longer mounted") ||
                lower.contains("usb pipe") || lower.contains("bulk transfer failed") || lower.contains("endpoint") -> StorageDiagnosticError(
                code = StorageErrorCode.DEVICE_DISCONNECTED,
                title = "USB Drive Disconnected",
                userMessage = "The USB OTG drive stopped responding or was unplugged. Reconnect the drive and try again."
            )

            throwable is SecurityException || lower.contains("eacces") || lower.contains("eperm") ||
                lower.contains("permission denied") || lower.contains("saf") && lower.contains("grant") -> StorageDiagnosticError(
                code = StorageErrorCode.PERMISSION_REQUIRED,
                title = "Folder Write Access Required",
                userMessage = "Android requires Storage Access Framework (SAF) permission to write to $label.",
                suggestedAction = WriteRecoveryAction.REQUEST_SAF_FOLDER
            )

            throwable is UnsupportedOperationException || lower.contains("erofs") ||
                lower.contains("read-only") || lower.contains("read only") || lower.contains("write-protected") -> StorageDiagnosticError(
                code = StorageErrorCode.READ_ONLY_FILESYSTEM,
                title = "Read-Only Storage",
                userMessage = raw.ifBlank { "$label is currently mounted Read-Only." },
                suggestedAction = if (lower.contains("usb") || lower.contains("removable")) {
                    WriteRecoveryAction.REQUEST_SAF_FOLDER
                } else {
                    WriteRecoveryAction.NONE
                }
            )

            lower.contains("already exists") -> StorageDiagnosticError(
                code = StorageErrorCode.NAME_CONFLICT,
                title = "Item Already Exists",
                userMessage = raw.ifBlank { "An item with that name already exists in $label." }
            )

            lower.contains("invalid") && lower.contains("name") -> StorageDiagnosticError(
                code = StorageErrorCode.INVALID_NAME,
                title = "Invalid Name",
                userMessage = raw.ifBlank { "The entered name contains unsupported filesystem characters." }
            )

            else -> StorageDiagnosticError(
                code = StorageErrorCode.IO_FAILURE,
                title = "Storage Operation Failed",
                userMessage = raw.ifBlank {
                    if (throwable is IOException) "I/O failure while accessing $label."
                    else "Unexpected error while accessing $label."
                }
            )
        }
    }
}

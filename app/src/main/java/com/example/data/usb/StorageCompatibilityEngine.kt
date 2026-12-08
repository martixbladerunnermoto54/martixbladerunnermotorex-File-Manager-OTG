package com.example.data.usb

import androidx.compose.runtime.Immutable
import com.example.data.storage.StorageCapabilities

enum class CompatibilityVerdict(val label: String) {
    MATCHED_NATIVE("Matched / Native Compatible"),
    BRIDGE_COMPATIBLE("Bridge-Compatible via BladeRunner OTG"),
    LIMITATION_NOTICE("Mismatch / Limitation Notice")
}

@Immutable
data class StorageCompatibilityReport(
    val driveLabel: String,
    val detectedDriveFormat: String,
    val partitionSchemeLabel: String,
    val deviceOsSupportLabel: String,
    val bladeRunnerAccessLabel: String,
    val verdict: CompatibilityVerdict,
    val summaryMessage: String,
    val limitationNote: String?,
    val showDoNotFormatWarning: Boolean,
    val fat32FourGibWarning: Boolean,
    val isReadOnly: Boolean,
    val isVirtualSandbox: Boolean = false
)

/**
 * Pure-Kotlin analyzer comparing a connected USB pen drive's actual formatted filesystem
 * against the host phone/TV's OS mount capability and BladeRunner OTG's 3-tier access modes.
 */
object StorageCompatibilityEngine {

    fun evaluate(
        driveLabel: String,
        detectedFs: UserspaceFsType,
        partitionScheme: PartitionScheme,
        hasOsKernelMount: Boolean,
        hasSafAccess: Boolean,
        isWriteProtectedHardware: Boolean = false,
        isVirtualSandbox: Boolean = false,
        isDirtyVolumeReadOnly: Boolean = false
    ): StorageCompatibilityReport {
        val osSupportLabel = when {
            hasOsKernelMount && hasSafAccess -> "Native OS Mounted + SAF Tree Access"
            hasOsKernelMount -> "Native OS Mounted"
            hasSafAccess -> "SAF Tree Access"
            else -> "Unsupported / Unmounted by Device OS"
        }

        val brAccessLabel = when {
            hasOsKernelMount -> "Tier-1/2 Native OS & SAF Read/Write"
            detectedFs.supportsWrite && !isWriteProtectedHardware && !isDirtyVolumeReadOnly ->
                "Tier-3 Direct USB OTG Read/Write (${detectedFs.label})"
            detectedFs != UserspaceFsType.UNKNOWN ->
                "Tier-3 Direct USB OTG Safe Read-Only (${detectedFs.label})"
            else -> "Direct USB Detected (Unrecognized Partition)"
        }

        val showDoNotFormat = !hasOsKernelMount && detectedFs != UserspaceFsType.UNKNOWN
        val isFat32Limit = detectedFs == UserspaceFsType.FAT32 || detectedFs == UserspaceFsType.FAT16 || detectedFs == UserspaceFsType.FAT12
        val effectiveReadOnly = isWriteProtectedHardware || isDirtyVolumeReadOnly || (!hasOsKernelMount && !detectedFs.supportsWrite)

        val verdict: CompatibilityVerdict
        val summary: String
        val limitation: String?

        when {
            hasOsKernelMount && !isWriteProtectedHardware -> {
                verdict = CompatibilityVerdict.MATCHED_NATIVE
                summary = "Both your device OS and BladeRunner OTG support ${detectedFs.label} natively."
                limitation = if (isFat32Limit) {
                    "FAT32 caps single files at 4 GiB - 1 byte (${StorageCapabilities.FAT32_MAX_FILE_BYTES} B). Use Split/Join for larger videos or ISOs."
                } else null
            }

            !hasOsKernelMount && (detectedFs == UserspaceFsType.NTFS || detectedFs == UserspaceFsType.EXFAT) && !isWriteProtectedHardware && !isDirtyVolumeReadOnly -> {
                verdict = CompatibilityVerdict.BRIDGE_COMPATIBLE
                summary = "Your device OS did not mount this ${detectedFs.label} drive natively, so BladeRunner OTG provides Direct USB Read/Write (files > 4 GiB supported)."
                limitation = "Always tap 'Safely Eject OTG' before unplugging so ${detectedFs.label} metadata and buffers are flushed cleanly."
            }

            !hasOsKernelMount && detectedFs == UserspaceFsType.NTFS && isDirtyVolumeReadOnly && !isWriteProtectedHardware -> {
                verdict = CompatibilityVerdict.BRIDGE_COMPATIBLE
                summary = "Mounted Read-Only to Protect Data: this NTFS drive was not safely ejected or has Windows Fast Startup enabled."
                limitation = "Connect it to a Windows PC and run chkdsk (or safely eject), or tap 'Unlock R/W Override' if you accept overriding the dirty flag."
            }

            !hasOsKernelMount && (detectedFs == UserspaceFsType.FAT32 || detectedFs == UserspaceFsType.FAT16 || detectedFs == UserspaceFsType.FAT12) && !isWriteProtectedHardware -> {
                verdict = CompatibilityVerdict.BRIDGE_COMPATIBLE
                summary = "Android did not mount this ${detectedFs.label} drive automatically, so BladeRunner OTG provides Direct USB Read/Write."
                limitation = "FAT32 single-file limit is 4 GiB - 1 byte. Use Split/Join before copying files >= 4 GiB."
            }

            !hasOsKernelMount && (detectedFs == UserspaceFsType.EXT2 || detectedFs == UserspaceFsType.EXT3 || detectedFs == UserspaceFsType.EXT4) -> {
                verdict = CompatibilityVerdict.BRIDGE_COMPATIBLE
                summary = "Your device OS lacks portable ${detectedFs.label} mount support; BladeRunner OTG bridges access via Pure-Kotlin USB OTG Safe Read-Only mode."
                limitation = "Safe Read-Only mode protects the drive's ${detectedFs.label} metadata/journal. You can browse, copy files to phone storage, and stream media offline without reformatting."
            }

            else -> {
                verdict = CompatibilityVerdict.LIMITATION_NOTICE
                summary = if (isWriteProtectedHardware) {
                    "USB drive reports hardware write-protection (read-only switch or locked controller)."
                } else {
                    "Partition format (${detectedFs.label}) could not be recognized as FAT/exFAT/NTFS/ext4 (may be RAW, BitLocker-encrypted, or require more USB bus power)."
                }
                limitation = "Verify the pen drive on a PC or try a powered USB OTG hub if the drive disconnects under load."
            }
        }

        return StorageCompatibilityReport(
            driveLabel = driveLabel,
            detectedDriveFormat = detectedFs.label,
            partitionSchemeLabel = partitionScheme.label,
            deviceOsSupportLabel = osSupportLabel,
            bladeRunnerAccessLabel = brAccessLabel,
            verdict = verdict,
            summaryMessage = summary,
            limitationNote = limitation,
            showDoNotFormatWarning = showDoNotFormat,
            fat32FourGibWarning = isFat32Limit,
            isReadOnly = effectiveReadOnly,
            isVirtualSandbox = isVirtualSandbox
        )
    }

    /**
     * Evaluates an OS-mounted external volume (from `StorageManager` / `DeviceStorageDiscovery`)
     * when raw USB block inspection is not active.
     */
    fun evaluateOsMountedVolume(
        driveLabel: String,
        filesystemHint: String,
        isReadOnly: Boolean,
        canBrowseDirectly: Boolean
    ): StorageCompatibilityReport {
        val fs = when {
            filesystemHint.contains("exfat", ignoreCase = true) -> UserspaceFsType.EXFAT
            filesystemHint.contains("ntfs", ignoreCase = true) -> UserspaceFsType.NTFS
            filesystemHint.contains("fat32", ignoreCase = true) || filesystemHint.contains("vfat", ignoreCase = true) -> UserspaceFsType.FAT32
            filesystemHint.contains("ext4", ignoreCase = true) -> UserspaceFsType.EXT4
            else -> UserspaceFsType.FAT32
        }
        return evaluate(
            driveLabel = driveLabel,
            detectedFs = fs,
            partitionScheme = PartitionScheme.MBR,
            hasOsKernelMount = true,
            hasSafAccess = !canBrowseDirectly,
            isWriteProtectedHardware = isReadOnly,
            isVirtualSandbox = false
        )
    }
}

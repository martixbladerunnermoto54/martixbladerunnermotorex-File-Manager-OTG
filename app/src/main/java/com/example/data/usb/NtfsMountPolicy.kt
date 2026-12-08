package com.example.data.usb

import androidx.compose.runtime.Immutable

/**
 * Explicit mount-safety states for pure-Kotlin userspace NTFS volumes over USB OTG.
 *
 * Clean NTFS volumes mount [READ_WRITE] by default; any unclean journal, dirty bit,
 * resize-log flag, active Windows Fast Startup hibernation signature, or inspection
 * failure automatically downgrades the volume to [READ_ONLY_DIRTY_FALLBACK].
 */
enum class NtfsMountMode(
    val chipLabel: String,
    val isWritable: Boolean
) {
    READ_WRITE(chipLabel = "NTFS • R/W", isWritable = true),
    READ_ONLY_DIRTY_FALLBACK(chipLabel = "NTFS • Read-Only", isWritable = false),
    READ_ONLY_USER_LOCKED(chipLabel = "NTFS • Read-Only", isWritable = false),
    READ_ONLY_HARDWARE(chipLabel = "NTFS • Read-Only", isWritable = false);

    val isDirtyProtectionFallback: Boolean
        get() = this == READ_ONLY_DIRTY_FALLBACK

    val isUserLocked: Boolean
        get() = this == READ_ONLY_USER_LOCKED
}

/**
 * Individual safety findings recorded by [NtfsSafetyInspector] at mount time.
 */
enum class NtfsSafetyFlag(val summary: String) {
    VOLUME_IS_DIRTY("NTFS VOLUME_IS_DIRTY (0x0001) flag set"),
    VOLUME_RESIZE_LOG_FILE("NTFS VOLUME_RESIZE_LOG_FILE (0x0002) flag set"),
    HIBERNATION_ACTIVE("Windows Fast Startup / hibernation signature detected in hiberfil.sys"),
    UNCLEAN_LOG_FILE("Unclean NTFS \$LogFile journal restart state detected"),
    INCOMPLETE_METADATA("Required NTFS system metadata (\$MFT / \$Root / \$Bitmap) incomplete"),
    HARDWARE_WRITE_PROTECTED("USB block device reports hardware write protection"),
    INSPECTION_FAILED("Mount-time NTFS safety inspection failed or timed out")
}

/**
 * Immutable mount-time safety report exposed to the mount manager and Jetpack Compose UI.
 */
@Immutable
data class NtfsSafetyReport(
    val mountMode: NtfsMountMode,
    val flags: Set<NtfsSafetyFlag> = emptySet(),
    val volumeFlagsRaw: Int = 0,
    val isHibernated: Boolean = false,
    val isLogFileUnclean: Boolean = false,
    val inspectionTimedOut: Boolean = false,
    val bannerTitle: String? = null,
    val bannerMessage: String? = null,
    val diagnosticSummary: String = ""
) {
    val isCleanForWrite: Boolean
        get() = mountMode == NtfsMountMode.READ_WRITE

    val shouldShowDirtyProtectionBanner: Boolean
        get() = mountMode == NtfsMountMode.READ_ONLY_DIRTY_FALLBACK

    companion object {
        const val DIRTY_BANNER_TITLE = "Mounted Read-Only to Protect Data"
        const val DIRTY_BANNER_MESSAGE =
            "This NTFS drive was not safely ejected or has Windows Fast Startup enabled. Connect it to a Windows PC and run chkdsk (or safely eject) to re-enable writing."

        fun clean(volumeFlagsRaw: Int = 0): NtfsSafetyReport = NtfsSafetyReport(
            mountMode = NtfsMountMode.READ_WRITE,
            flags = emptySet(),
            volumeFlagsRaw = volumeFlagsRaw,
            diagnosticSummary = "Clean NTFS volume verified (\$Volume, \$LogFile, and hibernation checks passed)."
        )

        fun dirtyFallback(
            flags: Set<NtfsSafetyFlag>,
            volumeFlagsRaw: Int = 0,
            isHibernated: Boolean = false,
            isLogFileUnclean: Boolean = false,
            inspectionTimedOut: Boolean = false,
            detailOverride: String? = null
        ): NtfsSafetyReport {
            val summary = detailOverride ?: flags.joinToString("; ") { it.summary }
                .ifBlank { "NTFS volume failed safety verification and was mounted Read-Only." }
            return NtfsSafetyReport(
                mountMode = NtfsMountMode.READ_ONLY_DIRTY_FALLBACK,
                flags = flags,
                volumeFlagsRaw = volumeFlagsRaw,
                isHibernated = isHibernated,
                isLogFileUnclean = isLogFileUnclean,
                inspectionTimedOut = inspectionTimedOut,
                bannerTitle = DIRTY_BANNER_TITLE,
                bannerMessage = DIRTY_BANNER_MESSAGE,
                diagnosticSummary = summary
            )
        }

        fun hardwareReadOnly(
            flags: Set<NtfsSafetyFlag>,
            volumeFlagsRaw: Int = 0,
            summary: String
        ): NtfsSafetyReport = NtfsSafetyReport(
            mountMode = NtfsMountMode.READ_ONLY_HARDWARE,
            flags = flags,
            volumeFlagsRaw = volumeFlagsRaw,
            diagnosticSummary = summary
        )
    }
}

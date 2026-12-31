package com.example.data.usb

import com.example.data.usb.NtfsBinaryCodec.VOLUME_FLAG_DIRTY
import com.example.data.usb.NtfsBinaryCodec.VOLUME_FLAG_RESIZE_LOG_FILE
import java.io.InputStream

/**
 * Mount-time NTFS safety inspector executed before enabling userspace Read/Write access.
 *
 * Inspects:
 * 1. `$Volume` (`$VOLUME_INFORMATION` 0x70) flags: `VOLUME_IS_DIRTY` (`0x0001`) and
 *    `VOLUME_RESIZE_LOG_FILE` (`0x0002`).
 * 2. Windows Fast Startup / hibernation state via root `hiberfil.sys` active signatures
 *    (`HIBR`, `WAKE`, `hibr`, `wake`).
 * 3. `$LogFile` (MFT #2) restart-page journal state (`RSTR` active client list / unclean flag).
 *
 * Never performs journal replay or clears dirty bits on Android. If any condition is detected,
 * or if inspection throws or exceeds [timeoutMs], immediately falls back to
 * [NtfsMountMode.READ_ONLY_DIRTY_FALLBACK].
 */
object NtfsSafetyInspector {

    const val DEFAULT_TIMEOUT_MS: Long = 2_500L
    private const val HIBERFIL_HEADER_BYTES = 16
    private const val LOGFILE_HEADER_BYTES = 4096

    /**
     * Evaluates mount-time safety from raw NTFS metadata readers with strict exception & time guards.
     */
    fun inspect(
        isHardwareReadOnly: Boolean,
        hasWritableMetadata: Boolean,
        readVolumeInfoFlags: () -> Int?,
        readHiberfilHeader: () -> ByteArray?,
        readLogFileHeader: () -> ByteArray?,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        clockMs: () -> Long = { System.currentTimeMillis() }
    ): NtfsSafetyReport {
        if (isHardwareReadOnly) {
            return NtfsSafetyReport.hardwareReadOnly(
                flags = setOf(NtfsSafetyFlag.HARDWARE_WRITE_PROTECTED),
                summary = "USB drive is hardware write-protected. Mounted Read-Only."
            )
        }
        if (!hasWritableMetadata) {
            return NtfsSafetyReport.hardwareReadOnly(
                flags = setOf(NtfsSafetyFlag.INCOMPLETE_METADATA),
                summary = "NTFS metadata (\$MFT, \$Root, or \$Bitmap) is incomplete. Mounted Read-Only for safety."
            )
        }

        val startMs = clockMs()
        val detectedFlags = LinkedHashSet<NtfsSafetyFlag>()
        var volumeFlagsRaw = 0
        var isHibernated = false
        var isLogUnclean = false

        fun isTimedOut(): Boolean = (clockMs() - startMs) > timeoutMs

        return try {
            // 1. Inspect $Volume ($VOLUME_INFORMATION flags)
            val rawFlags = readVolumeInfoFlags()
            if (isTimedOut()) {
                return NtfsSafetyReport.dirtyFallback(
                    flags = setOf(NtfsSafetyFlag.INSPECTION_FAILED),
                    inspectionTimedOut = true,
                    detailOverride = "NTFS \$Volume safety check timed out; mounted Read-Only to protect data."
                )
            }
            if (rawFlags == null) {
                return NtfsSafetyReport.dirtyFallback(
                    flags = setOf(NtfsSafetyFlag.INSPECTION_FAILED),
                    detailOverride = "NTFS \$Volume metadata could not be read; mounted Read-Only to protect data."
                )
            }
            volumeFlagsRaw = rawFlags
            if ((rawFlags and VOLUME_FLAG_DIRTY) != 0) {
                detectedFlags.add(NtfsSafetyFlag.VOLUME_IS_DIRTY)
            }
            if ((rawFlags and VOLUME_FLAG_RESIZE_LOG_FILE) != 0) {
                detectedFlags.add(NtfsSafetyFlag.VOLUME_RESIZE_LOG_FILE)
            }

            // 2. Inspect root hiberfil.sys for active Windows Fast Startup / hibernation
            // (null means hiberfil.sys is legitimately absent on the volume; read errors throw)
            val hiberHeader = readHiberfilHeader()
            if (isTimedOut()) {
                return NtfsSafetyReport.dirtyFallback(
                    flags = detectedFlags + NtfsSafetyFlag.INSPECTION_FAILED,
                    volumeFlagsRaw = volumeFlagsRaw,
                    inspectionTimedOut = true,
                    detailOverride = "NTFS hibernation inspection timed out; mounted Read-Only to protect data."
                )
            }
            if (hiberHeader != null && hasActiveHibernationSignature(hiberHeader)) {
                isHibernated = true
                detectedFlags.add(NtfsSafetyFlag.HIBERNATION_ACTIVE)
            }

            // 3. Inspect $LogFile restart page for active/unclean journal state
            val logHeader = readLogFileHeader()
            if (isTimedOut()) {
                return NtfsSafetyReport.dirtyFallback(
                    flags = detectedFlags + NtfsSafetyFlag.INSPECTION_FAILED,
                    volumeFlagsRaw = volumeFlagsRaw,
                    isHibernated = isHibernated,
                    inspectionTimedOut = true,
                    detailOverride = "NTFS \$LogFile inspection timed out; mounted Read-Only to protect data."
                )
            }
            if (logHeader == null) {
                return NtfsSafetyReport.dirtyFallback(
                    flags = detectedFlags + NtfsSafetyFlag.INSPECTION_FAILED,
                    volumeFlagsRaw = volumeFlagsRaw,
                    isHibernated = isHibernated,
                    detailOverride = "NTFS \$LogFile metadata could not be read; mounted Read-Only to protect data."
                )
            }
            if (isLogFileHeaderUnclean(logHeader)) {
                isLogUnclean = true
                detectedFlags.add(NtfsSafetyFlag.UNCLEAN_LOG_FILE)
            }

            if (detectedFlags.isNotEmpty()) {
                NtfsSafetyReport.dirtyFallback(
                    flags = detectedFlags,
                    volumeFlagsRaw = volumeFlagsRaw,
                    isHibernated = isHibernated,
                    isLogFileUnclean = isLogUnclean
                )
            } else {
                NtfsSafetyReport.clean(volumeFlagsRaw = volumeFlagsRaw)
            }
        } catch (t: Throwable) {
            NtfsSafetyReport.dirtyFallback(
                flags = detectedFlags + NtfsSafetyFlag.INSPECTION_FAILED,
                volumeFlagsRaw = volumeFlagsRaw,
                isHibernated = isHibernated,
                isLogFileUnclean = isLogUnclean,
                detailOverride = "NTFS safety inspection failed (${t.message ?: t.javaClass.simpleName}); mounted Read-Only to protect data."
            )
        }
    }

    /**
     * Checks whether the first bytes of `hiberfil.sys` match an active Windows hibernation or
     * Fast Startup header (`HIBR`, `WAKE`, `hibr`, `wake`). Zeroed headers indicate an inactive file.
     */
    fun hasActiveHibernationSignature(header: ByteArray): Boolean {
        if (header.size < 4) return false
        val magic = String(header, 0, 4, Charsets.US_ASCII)
        return magic == "HIBR" || magic == "WAKE" || magic == "hibr" || magic == "wake"
    }

    /**
     * Evaluates an NTFS `$LogFile` first restart page (up to 4 KiB).
     *
     * Clean cases:
     * - Empty / all `0x00` / all `0xFF` (freshly formatted or zeroed journal)
     * - `"RSTR"` restart page with no active clients (`clientInUseList == 0xFFFF`) AND
     *   clean unmount flag (`RESTART_VOLUME_IS_CLEAN = 0x0002`) or `flags == 0x0000` with `clientInUseList == 0xFFFF`.
     *
     * Unclean cases (fail closed):
     * - Truncated header (< 4 bytes) or unrecognized non-zero / non-`0xFF` magic
     * - `"RSTR"` restart page where `clientInUseList != 0xFFFF` (an active log client did not close cleanly)
     * - `"CHKD"` (chkdsk in progress / pending repair)
     */
    fun isLogFileHeaderUnclean(header: ByteArray): Boolean {
        if (header.size < 4) return true
        val allZero = header.all { it == 0.toByte() }
        val allFf = header.all { (it.toInt() and 0xFF) == 0xFF }
        if (allZero || allFf) return false

        val magic = String(header, 0, 4, Charsets.US_ASCII)
        if (magic == "CHKD") return true
        if (magic != "RSTR") return true

        // Standard NTFS RSTR restart page header: restart_area_offset is u16 LE at offset 0x18 (24)
        if (header.size < 32) return true
        val restartAreaOffset = readU16Le(header, 24)
        if (restartAreaOffset < 28 || restartAreaOffset + 24 > header.size) {
            return true
        }
        // Within RESTART_AREA:
        // +0x00 (8B): current_lsn
        // +0x08 (2B): log_clients
        // +0x0A (2B): client_free_list
        // +0x0C (2B): client_in_use_list (0xFFFF = NO_CLIENT -> clean)
        // +0x0E (2B): flags (bit 0x0002 = RESTART_VOLUME_IS_CLEAN on NTFS 3.1+)
        val clientInUseList = readU16Le(header, restartAreaOffset + 12)
        return clientInUseList != 0xFFFF
    }

    internal fun readPrefixSafely(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArray(maxBytes)
        var total = 0
        stream.use { input ->
            while (total < maxBytes) {
                val n = input.read(out, total, maxBytes - total)
                if (n <= 0) break
                total += n
            }
        }
        return if (total == maxBytes) out else out.copyOf(total)
    }

    internal const val HIBERFIL_PREFIX_LEN = HIBERFIL_HEADER_BYTES
    internal const val LOGFILE_PREFIX_LEN = LOGFILE_HEADER_BYTES
}

package com.example.data.usb

import com.example.data.usb.NtfsBinaryCodec.ATTR_BITMAP
import com.example.data.usb.NtfsBinaryCodec.ATTR_DATA
import com.example.data.usb.NtfsBinaryCodec.ATTR_FILE_NAME
import com.example.data.usb.NtfsBinaryCodec.ATTR_INDEX_ALLOCATION
import com.example.data.usb.NtfsBinaryCodec.ATTR_INDEX_ROOT
import com.example.data.usb.NtfsBinaryCodec.ATTR_STANDARD_INFO
import com.example.data.usb.NtfsBinaryCodec.ATTR_VOLUME_INFO
import com.example.data.usb.NtfsBinaryCodec.ATTR_VOLUME_NAME
import com.example.data.usb.NtfsBinaryCodec.I30_NAME
import com.example.data.usb.NtfsBinaryCodec.IndexEntryRecord
import com.example.data.usb.NtfsBinaryCodec.MFT_FLAG_DIRECTORY
import com.example.data.usb.NtfsBinaryCodec.MFT_FLAG_IN_USE
import com.example.data.usb.NtfsBinaryCodec.NtfsDataRun
import com.example.data.usb.NtfsBinaryCodec.VOLUME_FLAG_DIRTY
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

/**
 * Pure-Kotlin NTFS 3.x Read/Write Userspace Filesystem Driver for Android USB OTG (zero root, zero NDK).
 *
 * Supports:
 * - Fragmented `$MFT` mapping, USA fixup validation & stamping, `$Bitmap` cluster allocation/freeing
 * - Streaming resident & non-resident `$DATA` read/write/overwrite (large 4 GB+ video/ISO safe)
 * - `$INDEX_ROOT` (`0x90`) + `$INDEX_ALLOCATION` (`0xA0` multi-level `INDX` B-tree) read & update
 * - Directory creation, atomic same-volume rename & move, and recursive delete
 * - Safe dirty-volume detection with explicit user opt-in [clearDirtyFlagAndEnableWrite]
 * - Explicit SCSI cache flushing via [sync]
 */
class NtfsUserspaceFileSystem private constructor(
    private val slice: PartitionBlockSlice,
    private val bytesPerSector: Int,
    private val clusterSizeBytes: Int,
    private val indexBlockSize: Int,
    private val totalBytes: Long,
    private val mftStartByte: Long,
    private val mftRecordSize: Int,
    private val label: String,
    private var mftDataRuns: List<NtfsDataRun>,
    private val initialSafetyReport: NtfsSafetyReport,
    @Volatile private var userReadOnlyLocked: Boolean = false,
    @Volatile private var dirtyOverrideUnlocked: Boolean = false,
    @Volatile private var freeBytesCached: Long
) : UserspaceFileSystem {

    private val totalClusters: Long = (totalBytes / clusterSizeBytes).coerceAtLeast(1L)
    private val vcnPerIndexBlock: Long =
        if (indexBlockSize >= clusterSizeBytes) (indexBlockSize / clusterSizeBytes).toLong().coerceAtLeast(1L) else 1L
    private val residentWriteLimit: Int = (mftRecordSize - 448).coerceIn(128, 512)

    val mountMode: NtfsMountMode
        get() = when {
            userReadOnlyLocked -> NtfsMountMode.READ_ONLY_USER_LOCKED
            dirtyOverrideUnlocked && !slice.isReadOnly -> NtfsMountMode.READ_WRITE
            initialSafetyReport.mountMode != NtfsMountMode.READ_WRITE -> initialSafetyReport.mountMode
            else -> NtfsMountMode.READ_WRITE
        }

    val safetyReport: NtfsSafetyReport
        get() = when {
            mountMode == NtfsMountMode.READ_ONLY_USER_LOCKED -> initialSafetyReport.copy(
                mountMode = NtfsMountMode.READ_ONLY_USER_LOCKED,
                diagnosticSummary = "Read-Only lock enabled by user for this session."
            )
            dirtyOverrideUnlocked -> initialSafetyReport.copy(
                mountMode = NtfsMountMode.READ_WRITE,
                diagnosticSummary = "User explicitly unlocked Read/Write Override on this NTFS volume."
            )
            else -> initialSafetyReport
        }

    private val readOnlyState: Boolean
        get() = !mountMode.isWritable

    private val canOverrideDirtyToWritable: Boolean
        get() = mountMode == NtfsMountMode.READ_ONLY_DIRTY_FALLBACK &&
            !slice.isReadOnly &&
            !initialSafetyReport.flags.contains(NtfsSafetyFlag.INCOMPLETE_METADATA)

    private data class ParsedMftRecord(
        val recordNumber: Long,
        val sequenceNumber: Int,
        val previousUsn: Int,
        val isDirectory: Boolean,
        val fileName: String,
        val parentRecordNumber: Long,
        val fileSize: Long,
        val lastModifiedMs: Long,
        val residentData: ByteArray?,
        val nonResidentRuns: List<NtfsDataRun>,
        val indexRootEntries: List<IndexEntryRecord>,
        val indexAllocationRuns: List<NtfsDataRun>,
        val indexBitmapResident: ByteArray?,
        val indexBitmapRuns: List<NtfsDataRun>,
        val mftBitmapResident: ByteArray?,
        val mftBitmapRuns: List<NtfsDataRun>,
        val rawAttributes: List<NtfsBinaryCodec.RawAttribute>
    )

    override val volumeInfo: UserspaceVolumeInfo
        get() {
            val activeMode = mountMode
            val report = safetyReport
            val warning = when (activeMode) {
                NtfsMountMode.READ_ONLY_DIRTY_FALLBACK ->
                    report.bannerMessage ?: NtfsSafetyReport.DIRTY_BANNER_MESSAGE
                NtfsMountMode.READ_ONLY_USER_LOCKED ->
                    "Force Read-Only is enabled for this NTFS drive. Disable it in the drive menu to allow writes."
                NtfsMountMode.READ_ONLY_HARDWARE ->
                    report.diagnosticSummary.ifBlank { "NTFS volume is hardware or metadata read-only." }
                NtfsMountMode.READ_WRITE -> null
            }
            return UserspaceVolumeInfo(
                fsType = UserspaceFsType.NTFS,
                volumeLabel = label,
                totalBytes = totalBytes,
                freeBytes = freeBytesCached.coerceIn(0L, totalBytes),
                isReadOnly = !activeMode.isWritable,
                maxSingleFileBytes = null,
                warningNote = warning,
                isDirtyVolume = activeMode == NtfsMountMode.READ_ONLY_DIRTY_FALLBACK,
                canForceMountWritable = canOverrideDirtyToWritable,
                ntfsMountMode = activeMode,
                ntfsSafetyReport = report
            )
        }

    /**
     * Per-session **Force Read-Only** lock toggle.
     * - Clean volumes (or user-overridden volumes) can be locked to [NtfsMountMode.READ_ONLY_USER_LOCKED]
     *   and unlocked back to [NtfsMountMode.READ_WRITE].
     * - Dirty/hibernated volumes stay locked until explicitly overridden via [enableDirtyOverrideReadWrite].
     */
    @Synchronized
    fun setUserReadOnlyLock(locked: Boolean): Boolean {
        if (!locked && !initialSafetyReport.isCleanForWrite && !dirtyOverrideUnlocked) {
            return false
        }
        userReadOnlyLocked = locked
        if (locked) {
            runCatching { sync() }
        }
        return true
    }

    /**
     * Explicit user-initiated override to unlock Read/Write mode on a dirty NTFS drive.
     * Never invoked automatically at mount time; only triggered when the user explicitly taps
     * "Unlock R/W Override".
     *
     * Note: Clearing `VOLUME_IS_DIRTY` / `VOLUME_RESIZE_LOG_FILE` does NOT replay `$LogFile`.
     * Running `chkdsk` on Windows remains the recommended repair path.
     *
     * Fails closed (returns `false` and stays Read-Only) if `$Volume` (MFT #3) cannot be read,
     * does not contain a valid `$VOLUME_INFORMATION` attribute, fails to write, or fails to sync.
     */
    @Synchronized
    fun enableDirtyOverrideReadWrite(): Boolean {
        if (slice.isReadOnly || initialSafetyReport.flags.contains(NtfsSafetyFlag.INCOMPLETE_METADATA)) {
            return false
        }
        val clearedResult = runCatching {
            val volRec = readMftRecord(3L)
                ?: throw IOException("Unable to read NTFS \$Volume record (#3).")
            var updatedVolumeInfo = false
            val updatedAttrs = volRec.rawAttributes.map { attr ->
                if (!attr.nonResident && attr.type == ATTR_VOLUME_INFO) {
                    val copy = attr.rawBytes.copyOf()
                    val valOff = readU16Le(copy, 20)
                    if (valOff + 12 <= copy.size) {
                        val currentFlags = readU16Le(copy, valOff + 10)
                        val cleared = currentFlags and (VOLUME_FLAG_DIRTY or NtfsBinaryCodec.VOLUME_FLAG_RESIZE_LOG_FILE).inv()
                        writeU16Le(copy, valOff + 10, cleared)
                        updatedVolumeInfo = true
                    }
                    attr.copy(rawBytes = copy)
                } else {
                    attr
                }
            }
            if (!updatedVolumeInfo) {
                throw IOException("NTFS \$VOLUME_INFORMATION attribute missing or truncated.")
            }
            val stamped = NtfsBinaryCodec.buildMftRecord(
                recordNumber = 3L,
                sequenceNumber = volRec.sequenceNumber,
                flags = MFT_FLAG_IN_USE,
                attributes = updatedAttrs.map { it.rawBytes },
                mftRecordSize = mftRecordSize,
                bytesPerSector = bytesPerSector,
                previousUsn = volRec.previousUsn
            )
            writeMftRecordRaw(3L, stamped)
            if (!slice.sync()) {
                throw IOException("USB block device sync failed after updating \$Volume flags.")
            }
            true
        }
        if (clearedResult.getOrDefault(false) != true) {
            return false
        }
        dirtyOverrideUnlocked = true
        userReadOnlyLocked = false
        return true
    }

    /** Backward-compatible alias for [enableDirtyOverrideReadWrite]. */
    @Synchronized
    fun clearDirtyFlagAndEnableWrite(): Boolean = enableDirtyOverrideReadWrite()

    override fun listDirectory(path: String): List<UserspaceFsEntry> {
        val norm = normalizePath(path)
        val dirRecNum = resolveRecordNumber(norm)
            ?: throw IOException("NTFS directory not found: $norm")
        return listChildrenOfRecord(dirRecNum, norm)
    }

    override fun stat(path: String): UserspaceFsEntry? {
        val norm = normalizePath(path)
        if (norm == "/") return UserspaceFsEntry("/", label, true, 0L, 0L, readOnlyState)
        val parent = parentPathOf(norm)
        val name = norm.substringAfterLast('/')
        return runCatching {
            listDirectory(parent).firstOrNull { it.name.equals(name, ignoreCase = true) }
        }.getOrNull()
    }

    override fun openInputStream(path: String): InputStream {
        val norm = normalizePath(path)
        val recNum = resolveRecordNumber(norm) ?: throw IOException("NTFS file not found: $norm")
        val rec = readMftRecord(recNum) ?: throw IOException("Unable to read NTFS MFT record #$recNum.")
        if (rec.isDirectory) throw IOException("Path is a directory: $norm")
        if (rec.residentData != null) {
            return ByteArrayInputStream(rec.residentData)
        }
        if (rec.nonResidentRuns.isEmpty() || rec.fileSize <= 0L) {
            return ByteArrayInputStream(ByteArray(0))
        }
        return NtfsRunsInputStream(slice, rec.nonResidentRuns, clusterSizeBytes, rec.fileSize)
    }

    @Synchronized
    override fun createDirectory(parentPath: String, name: String): UserspaceFsEntry {
        ensureWritable("creating folders")
        val cleanName = validateEntryName(name)
        val normParent = normalizePath(parentPath)
        val parentRecNum = resolveRecordNumber(normParent)
            ?: throw IOException("NTFS parent folder not found: $normParent")
        val parentRec = readMftRecord(parentRecNum)
            ?: throw IOException("Unable to read NTFS parent folder #$parentRecNum.")
        if (!parentRec.isDirectory) throw IOException("Parent path is not a folder: $normParent")

        if (findChildRecordNumber(parentRecNum, cleanName) != null) {
            throw IOException("\"$cleanName\" already exists.")
        }

        val nowMs = System.currentTimeMillis()
        val (newRecNum, newSeqNum) = allocateMftRecord()
        val stdInfoAttr = NtfsBinaryCodec.buildResidentAttribute(
            type = ATTR_STANDARD_INFO,
            body = NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = true)
        )
        val fnBody = NtfsBinaryCodec.buildFileNameBody(
            parentRecordNum = parentRecNum,
            parentSequenceNum = parentRec.sequenceNumber,
            name = cleanName,
            isDirectory = true,
            allocatedSize = 0L,
            realSize = 0L,
            nowEpochMs = nowMs
        )
        val fnAttr = NtfsBinaryCodec.buildResidentAttribute(type = ATTR_FILE_NAME, body = fnBody)
        val emptyRootBody = NtfsBinaryCodec.buildIndexRootBody(
            entriesBytes = listOf(NtfsBinaryCodec.buildTerminalIndexEntry()),
            isLargeIndex = false,
            indexBlockSize = indexBlockSize,
            clusterSizeBytes = clusterSizeBytes
        )
        val indexRootAttr = NtfsBinaryCodec.buildResidentAttribute(
            type = ATTR_INDEX_ROOT,
            body = emptyRootBody,
            name = I30_NAME
        )

        val rawMft = NtfsBinaryCodec.buildMftRecord(
            recordNumber = newRecNum,
            sequenceNumber = newSeqNum,
            flags = MFT_FLAG_IN_USE or MFT_FLAG_DIRECTORY,
            attributes = listOf(stdInfoAttr, fnAttr, indexRootAttr),
            mftRecordSize = mftRecordSize,
            bytesPerSector = bytesPerSector
        )
        writeMftRecordRaw(newRecNum, rawMft)

        val newEntry = IndexEntryRecord(
            recordNumber = newRecNum,
            sequenceNumber = newSeqNum,
            fileNameBody = fnBody,
            fileName = cleanName,
            namespace = 0x03
        )
        addIndexEntryToDir(parentRecNum, newEntry)
        sync()
        return UserspaceFsEntry(
            path = joinPath(normParent, cleanName),
            name = cleanName,
            isDirectory = true,
            sizeBytes = 0L,
            lastModifiedMs = nowMs,
            isReadOnly = false
        )
    }

    @Synchronized
    override fun writeFile(
        parentPath: String,
        name: String,
        inputStream: InputStream,
        expectedSizeBytes: Long,
        onBytesWritten: (Long) -> Unit
    ): UserspaceFsEntry {
        ensureWritable("writing files")
        val cleanName = validateEntryName(name)
        val normParent = normalizePath(parentPath)
        val parentRecNum = resolveRecordNumber(normParent)
            ?: throw IOException("NTFS parent folder not found: $normParent")
        val parentRec = readMftRecord(parentRecNum)
            ?: throw IOException("Unable to read NTFS parent folder #$parentRecNum.")
        if (!parentRec.isDirectory) throw IOException("Destination path is not a folder: $normParent")

        val existingRecNum = findChildRecordNumber(parentRecNum, cleanName)
        val existingRec = existingRecNum?.let { readMftRecord(it) }
        if (existingRec != null && existingRec.isDirectory) {
            throw IOException("Cannot overwrite folder \"$cleanName\" with a file.")
        }

        // Probe first bytes up to residentWriteLimit + 1 to decide resident vs streamed non-resident
        val probeBuf = ByteArray(residentWriteLimit + 1)
        var probeLen = 0
        var reachedEof = false
        while (probeLen < probeBuf.size) {
            val n = inputStream.read(probeBuf, probeLen, probeBuf.size - probeLen)
            if (n <= 0) {
                reachedEof = true
                break
            }
            probeLen += n
        }

        val allocatedRuns = mutableListOf<NtfsDataRun>()
        var totalWritten = 0L
        var residentBytes: ByteArray? = null

        try {
            if (reachedEof && probeLen <= residentWriteLimit) {
                residentBytes = probeBuf.copyOf(probeLen)
                totalWritten = probeLen.toLong()
                if (totalWritten > 0L) onBytesWritten(totalWritten)
            } else {
                // Stream cluster-aligned chunks directly to freshly allocated NTFS clusters (zero OOM!)
                val clustersPerBatch = (65_536 / clusterSizeBytes).coerceAtLeast(1)
                val batchBytes = clustersPerBatch * clusterSizeBytes
                val chunkBuf = ByteArray(batchBytes)
                var buffered = 0

                fun flushChunk(bytesToWrite: Int) {
                    if (bytesToWrite <= 0) return
                    val neededClusters = ((bytesToWrite.toLong() + clusterSizeBytes - 1L) / clusterSizeBytes)
                    val runs = allocateClusters(neededClusters)
                    allocatedRuns.addAll(runs)
                    val paddedLen = (neededClusters * clusterSizeBytes).toInt()
                    if (bytesToWrite < paddedLen) {
                        chunkBuf.fill(0, bytesToWrite, paddedLen)
                    }
                    var srcOff = 0
                    for (run in runs) {
                        val runBytes = (run.clusterCount * clusterSizeBytes).toInt()
                        val diskOff = run.lcn * clusterSizeBytes
                        slice.writeBytes(diskOff, chunkBuf.copyOfRange(srcOff, srcOff + runBytes))
                        srcOff += runBytes
                    }
                    totalWritten += bytesToWrite.toLong()
                    onBytesWritten(totalWritten)
                }

                // Seed with probe bytes first
                var probeConsumed = 0
                while (probeConsumed < probeLen) {
                    val copy = minOf(batchBytes - buffered, probeLen - probeConsumed)
                    System.arraycopy(probeBuf, probeConsumed, chunkBuf, buffered, copy)
                    buffered += copy
                    probeConsumed += copy
                    if (buffered == batchBytes) {
                        flushChunk(buffered)
                        buffered = 0
                    }
                }
                while (!reachedEof) {
                    val n = inputStream.read(chunkBuf, buffered, batchBytes - buffered)
                    if (n <= 0) break
                    buffered += n
                    if (buffered == batchBytes) {
                        flushChunk(buffered)
                        buffered = 0
                    }
                }
                if (buffered > 0) {
                    flushChunk(buffered)
                }
            }
        } catch (t: Throwable) {
            if (allocatedRuns.isNotEmpty()) {
                runCatching { freeClusters(allocatedRuns) }
            }
            throw t
        }

        val coalescedRuns = NtfsBinaryCodec.coalesceRuns(allocatedRuns)
        val allocSize = if (residentBytes != null) {
            NtfsBinaryCodec.align8(residentBytes.size).toLong()
        } else {
            coalescedRuns.sumOf { it.clusterCount } * clusterSizeBytes.toLong()
        }

        val nowMs = System.currentTimeMillis()
        val targetRecNum: Long
        val targetSeqNum: Int
        val prevUsn: Int
        val oldRunsToFree: List<NtfsDataRun>

        if (existingRec != null) {
            targetRecNum = existingRec.recordNumber
            targetSeqNum = existingRec.sequenceNumber
            prevUsn = existingRec.previousUsn
            oldRunsToFree = existingRec.nonResidentRuns
        } else {
            val allocated = allocateMftRecord()
            targetRecNum = allocated.first
            targetSeqNum = allocated.second
            prevUsn = 0
            oldRunsToFree = emptyList()
        }

        val stdInfoAttr = NtfsBinaryCodec.buildResidentAttribute(
            type = ATTR_STANDARD_INFO,
            body = NtfsBinaryCodec.buildStandardInfoBody(nowMs, isDirectory = false)
        )
        val fnBody = NtfsBinaryCodec.buildFileNameBody(
            parentRecordNum = parentRecNum,
            parentSequenceNum = parentRec.sequenceNumber,
            name = cleanName,
            isDirectory = false,
            allocatedSize = allocSize,
            realSize = totalWritten,
            nowEpochMs = nowMs
        )
        val fnAttr = NtfsBinaryCodec.buildResidentAttribute(type = ATTR_FILE_NAME, body = fnBody)
        val dataAttr = if (residentBytes != null) {
            NtfsBinaryCodec.buildResidentAttribute(type = ATTR_DATA, body = residentBytes)
        } else {
            NtfsBinaryCodec.buildNonResidentAttribute(
                type = ATTR_DATA,
                runs = coalescedRuns,
                clusterSizeBytes = clusterSizeBytes,
                realSize = totalWritten
            )
        }

        val rawMft = NtfsBinaryCodec.buildMftRecord(
            recordNumber = targetRecNum,
            sequenceNumber = targetSeqNum,
            flags = MFT_FLAG_IN_USE,
            attributes = listOf(stdInfoAttr, fnAttr, dataAttr),
            mftRecordSize = mftRecordSize,
            bytesPerSector = bytesPerSector,
            previousUsn = prevUsn
        )
        writeMftRecordRaw(targetRecNum, rawMft)

        val idxEntry = IndexEntryRecord(
            recordNumber = targetRecNum,
            sequenceNumber = targetSeqNum,
            fileNameBody = fnBody,
            fileName = cleanName,
            namespace = 0x03
        )
        if (existingRec != null) {
            replaceIndexEntryInDir(parentRecNum, targetRecNum, idxEntry)
            if (oldRunsToFree.isNotEmpty()) {
                freeClusters(oldRunsToFree)
            }
        } else {
            addIndexEntryToDir(parentRecNum, idxEntry)
        }

        sync()
        return UserspaceFsEntry(
            path = joinPath(normParent, cleanName),
            name = cleanName,
            isDirectory = false,
            sizeBytes = totalWritten,
            lastModifiedMs = nowMs,
            isReadOnly = false
        )
    }

    @Synchronized
    override fun rename(path: String, newName: String): Boolean {
        val norm = normalizePath(path)
        return move(norm, parentPathOf(norm), newName)
    }

    @Synchronized
    override fun move(sourcePath: String, destParentPath: String, newName: String): Boolean {
        ensureWritable("moving/renaming items")
        val normSrc = normalizePath(sourcePath)
        val normDestParent = normalizePath(destParentPath)
        if (normSrc == "/") throw IOException("Cannot rename or move the NTFS root directory.")
        val cleanNewName = validateEntryName(newName)

        val srcRecNum = resolveRecordNumber(normSrc)
            ?: throw IOException("NTFS item not found: $normSrc")
        if (srcRecNum < FIRST_USER_MFT_RECORD) {
            throw IOException("Cannot move or rename reserved NTFS system metadata.")
        }
        val srcRec = readMftRecord(srcRecNum) ?: return false

        // Guard against moving a folder into itself or a descendant
        if (srcRec.isDirectory && (normDestParent == normSrc || normDestParent.startsWith("$normSrc/"))) {
            throw IOException("Cannot move folder into itself.")
        }

        val oldParentPath = parentPathOf(normSrc)
        val oldParentRecNum = resolveRecordNumber(oldParentPath)
            ?: throw IOException("Source parent directory not found: $oldParentPath")
        val dstParentRecNum = resolveRecordNumber(normDestParent)
            ?: throw IOException("Destination directory not found: $normDestParent")
        val dstParentRec = readMftRecord(dstParentRecNum)
            ?: throw IOException("Destination directory record unavailable.")
        if (!dstParentRec.isDirectory) throw IOException("Destination is not a directory: $normDestParent")

        val existingInDest = findChildRecordNumber(dstParentRecNum, cleanNewName)
        if (existingInDest != null && existingInDest != srcRecNum) {
            throw IOException("\"$cleanNewName\" already exists in destination.")
        }

        val nowMs = System.currentTimeMillis()
        val allocSize = if (srcRec.isDirectory) {
            0L
        } else if (srcRec.residentData != null) {
            NtfsBinaryCodec.align8(srcRec.residentData.size).toLong()
        } else {
            srcRec.nonResidentRuns.sumOf { it.clusterCount } * clusterSizeBytes.toLong()
        }
        val newFnBody = NtfsBinaryCodec.buildFileNameBody(
            parentRecordNum = dstParentRecNum,
            parentSequenceNum = dstParentRec.sequenceNumber,
            name = cleanNewName,
            isDirectory = srcRec.isDirectory,
            allocatedSize = allocSize,
            realSize = if (srcRec.isDirectory) 0L else srcRec.fileSize,
            nowEpochMs = nowMs
        )
        val newFnAttr = NtfsBinaryCodec.buildResidentAttribute(type = ATTR_FILE_NAME, body = newFnBody)

        // Preserve all existing attributes except old $FILE_NAME attributes
        val keptAttrs = srcRec.rawAttributes
            .filter { it.type != ATTR_FILE_NAME }
            .map { it.rawBytes } + newFnAttr

        val flags = MFT_FLAG_IN_USE or (if (srcRec.isDirectory) MFT_FLAG_DIRECTORY else 0)
        val updatedRaw = NtfsBinaryCodec.buildMftRecord(
            recordNumber = srcRecNum,
            sequenceNumber = srcRec.sequenceNumber,
            flags = flags,
            attributes = keptAttrs,
            mftRecordSize = mftRecordSize,
            bytesPerSector = bytesPerSector,
            previousUsn = srcRec.previousUsn
        )
        writeMftRecordRaw(srcRecNum, updatedRaw)

        val newIdxEntry = IndexEntryRecord(
            recordNumber = srcRecNum,
            sequenceNumber = srcRec.sequenceNumber,
            fileNameBody = newFnBody,
            fileName = cleanNewName,
            namespace = 0x03
        )
        if (oldParentRecNum == dstParentRecNum) {
            replaceIndexEntryInDir(oldParentRecNum, srcRecNum, newIdxEntry)
        } else {
            removeIndexEntryFromDir(oldParentRecNum, srcRecNum)
            addIndexEntryToDir(dstParentRecNum, newIdxEntry)
        }

        sync()
        return true
    }

    @Synchronized
    override fun delete(path: String): Boolean {
        ensureWritable("deleting items")
        val norm = normalizePath(path)
        if (norm == "/") throw IOException("Cannot delete the NTFS root directory.")
        val recNum = resolveRecordNumber(norm) ?: return false
        if (recNum < FIRST_USER_MFT_RECORD) {
            throw IOException("Cannot delete reserved NTFS system metadata.")
        }
        val parentPath = parentPathOf(norm)
        val parentRecNum = resolveRecordNumber(parentPath) ?: return false
        deleteRecordRecursive(recNum, parentRecNum)
        sync()
        return true
    }

    override fun sync(): Boolean = slice.sync()

    private fun deleteRecordRecursive(recNum: Long, parentRecNum: Long) {
        val rec = readMftRecord(recNum) ?: return
        if (rec.isDirectory) {
            val children = readAllIndexEntries(rec).distinctBy { it.recordNumber }
            for (child in children) {
                if (child.recordNumber >= FIRST_USER_MFT_RECORD && child.recordNumber != recNum) {
                    deleteRecordRecursive(child.recordNumber, recNum)
                }
            }
        }
        removeIndexEntryFromDir(parentRecNum, recNum)
        if (rec.nonResidentRuns.isNotEmpty()) freeClusters(rec.nonResidentRuns)
        if (rec.indexAllocationRuns.isNotEmpty()) freeClusters(rec.indexAllocationRuns)
        if (rec.indexBitmapRuns.isNotEmpty()) freeClusters(rec.indexBitmapRuns)
        freeMftRecord(recNum, rec.sequenceNumber, rec.previousUsn)
    }

    private fun ensureWritable(operationLabel: String) {
        when (mountMode) {
            NtfsMountMode.READ_WRITE -> return
            NtfsMountMode.READ_ONLY_DIRTY_FALLBACK -> throw UnsupportedOperationException(
                "Mounted Read-Only to protect data ($operationLabel blocked). Connect this NTFS drive to a Windows PC and run chkdsk or safely eject to re-enable writing."
            )
            NtfsMountMode.READ_ONLY_USER_LOCKED -> throw UnsupportedOperationException(
                "Force Read-Only is enabled for this NTFS drive ($operationLabel blocked). Disable Force Read-Only in the drive menu to write."
            )
            NtfsMountMode.READ_ONLY_HARDWARE -> throw UnsupportedOperationException(
                "NTFS volume is mounted Read-Only and does not allow $operationLabel (${initialSafetyReport.diagnosticSummary})."
            )
        }
    }

    private fun validateEntryName(rawName: String): String {
        val clean = rawName.trim()
        if (clean.isEmpty() || clean == "." || clean == ".." || clean.contains('/') || clean.contains('\\')) {
            throw IOException("Invalid NTFS file or folder name: \"$rawName\"")
        }
        if (clean.length > 255) {
            throw IOException("NTFS filename exceeds 255 characters.")
        }
        return clean
    }

    // =========================================================================
    // Directory Resolution & Multi-Block `$INDEX_ROOT` + `$INDEX_ALLOCATION`
    // =========================================================================

    private fun resolveRecordNumber(norm: String): Long? {
        var currentRec = ROOT_MFT_RECORD
        if (norm == "/") return currentRec
        for (seg in norm.trim('/').split('/').filter { it.isNotEmpty() }) {
            val childRecNum = findChildRecordNumber(currentRec, seg) ?: return null
            currentRec = childRecNum
        }
        return currentRec
    }

    private fun findChildRecordNumber(parentRecNum: Long, targetName: String): Long? {
        val parentRec = readMftRecord(parentRecNum)
        if (parentRec != null) {
            val hasIndexRoot = parentRec.rawAttributes.any { it.type == ATTR_INDEX_ROOT }
            val indexed = readAllIndexEntries(parentRec)
            indexed.firstOrNull {
                it.recordNumber != parentRecNum &&
                    it.fileName != "." &&
                    it.fileName != ".." &&
                    it.fileName.equals(targetName, ignoreCase = true)
            }?.let {
                return it.recordNumber
            }
            if (hasIndexRoot || indexed.isNotEmpty()) return null
        }
        val maxScan = estimateMftRecordCount().coerceAtMost(4096L)
        for (recIdx in FIRST_USER_MFT_RECORD until maxScan) {
            if (recIdx == parentRecNum) continue
            val rec = readMftRecord(recIdx) ?: continue
            if (rec.parentRecordNumber == parentRecNum &&
                rec.fileName != "." &&
                rec.fileName != ".." &&
                !rec.fileName.startsWith("$") &&
                rec.fileName.equals(targetName, ignoreCase = true)
            ) {
                return rec.recordNumber
            }
        }
        return null
    }

    private fun listChildrenOfRecord(parentRecNum: Long, parentPath: String): List<UserspaceFsEntry> {
        val entriesByRec = LinkedHashMap<Long, UserspaceFsEntry>()
        val parentRec = readMftRecord(parentRecNum)
        val hasIndexRoot = parentRec?.rawAttributes?.any { it.type == ATTR_INDEX_ROOT } == true

        if (parentRec != null) {
            val indexed = deduplicateIndexEntries(readAllIndexEntries(parentRec))
            for (entry in indexed) {
                if (entry.recordNumber == parentRecNum ||
                    entry.fileName.startsWith("$") ||
                    entry.fileName == "." ||
                    entry.fileName == ".."
                ) continue
                val childRec = readMftRecord(entry.recordNumber) ?: continue
                val displayName = childRec.fileName.ifBlank { entry.fileName }
                if (displayName == "." || displayName == ".." || displayName.startsWith("$")) continue
                entriesByRec[entry.recordNumber] = UserspaceFsEntry(
                    path = joinPath(parentPath, displayName),
                    name = displayName,
                    isDirectory = childRec.isDirectory,
                    sizeBytes = if (childRec.isDirectory) 0L else childRec.fileSize,
                    lastModifiedMs = childRec.lastModifiedMs,
                    isReadOnly = readOnlyState
                )
            }
        }

        if (entriesByRec.isEmpty() && !hasIndexRoot) {
            val maxScan = estimateMftRecordCount().coerceAtMost(4096L)
            for (recIdx in FIRST_USER_MFT_RECORD until maxScan) {
                if (recIdx == parentRecNum) continue
                val rec = readMftRecord(recIdx) ?: continue
                if (rec.parentRecordNumber == parentRecNum &&
                    rec.fileName.isNotBlank() &&
                    rec.fileName != "." &&
                    rec.fileName != ".." &&
                    !rec.fileName.startsWith("$")
                ) {
                    entriesByRec[rec.recordNumber] = UserspaceFsEntry(
                        path = joinPath(parentPath, rec.fileName),
                        name = rec.fileName,
                        isDirectory = rec.isDirectory,
                        sizeBytes = if (rec.isDirectory) 0L else rec.fileSize,
                        lastModifiedMs = rec.lastModifiedMs,
                        isReadOnly = readOnlyState
                    )
                }
            }
        }
        return entriesByRec.values.toList()
    }

    private fun readAllIndexEntries(dirRec: ParsedMftRecord): List<IndexEntryRecord> {
        val out = mutableListOf<IndexEntryRecord>()
        out.addAll(dirRec.indexRootEntries)
        if (dirRec.indexAllocationRuns.isNotEmpty()) {
            val bitmapBytes = when {
                dirRec.indexBitmapResident != null -> dirRec.indexBitmapResident
                dirRec.indexBitmapRuns.isNotEmpty() -> readRunsBytes(dirRec.indexBitmapRuns, 65_536)
                else -> null
            }
            val totalAllocBytes = dirRec.indexAllocationRuns.sumOf { it.clusterCount } * clusterSizeBytes.toLong()
            val blockCount = (totalAllocBytes / indexBlockSize).toInt().coerceAtMost(4096)
            for (blockIdx in 0 until blockCount) {
                if (bitmapBytes != null) {
                    val byteIdx = blockIdx / 8
                    val bitMask = 1 shl (blockIdx % 8)
                    if (byteIdx < bitmapBytes.size && (bitmapBytes[byteIdx].toInt() and bitMask) == 0) {
                        continue
                    }
                }
                val block = readRunsSlice(
                    runs = dirRec.indexAllocationRuns,
                    byteOffset = blockIdx.toLong() * indexBlockSize,
                    length = indexBlockSize
                ) ?: continue
                if (block.size < 40 || String(block, 0, 4, Charsets.US_ASCII) != "INDX") continue
                NtfsBinaryCodec.applyUsaFixup(block, bytesPerSector)
                val usedSize = readU32Le(block, 28).toInt().coerceIn(16, indexBlockSize - 24)
                NtfsBinaryCodec.parseIndexNodeEntries(block, 24, 24 + usedSize, out)
            }
        }
        return out
    }

    private fun deduplicateIndexEntries(entries: List<IndexEntryRecord>): List<IndexEntryRecord> {
        val byRec = LinkedHashMap<Long, IndexEntryRecord>()
        for (e in entries) {
            val prev = byRec[e.recordNumber]
            if (prev == null || (prev.namespace == 2 && e.namespace != 2)) {
                byRec[e.recordNumber] = e
            }
        }
        return byRec.values.toList()
    }

    private fun addIndexEntryToDir(dirRecNum: Long, entry: IndexEntryRecord) {
        val dirRec = readMftRecord(dirRecNum) ?: throw IOException("Directory MFT #$dirRecNum unavailable.")
        val current = deduplicateIndexEntries(readAllIndexEntries(dirRec))
            .filterNot { it.recordNumber == entry.recordNumber } + entry
        rewriteDirectoryIndex(dirRec, current)
    }

    private fun replaceIndexEntryInDir(dirRecNum: Long, targetRecNum: Long, updated: IndexEntryRecord) {
        val dirRec = readMftRecord(dirRecNum) ?: throw IOException("Directory MFT #$dirRecNum unavailable.")
        val current = deduplicateIndexEntries(readAllIndexEntries(dirRec))
            .filterNot { it.recordNumber == targetRecNum } + updated
        rewriteDirectoryIndex(dirRec, current)
    }

    private fun removeIndexEntryFromDir(dirRecNum: Long, targetRecNum: Long) {
        val dirRec = readMftRecord(dirRecNum) ?: return
        val current = deduplicateIndexEntries(readAllIndexEntries(dirRec))
            .filterNot { it.recordNumber == targetRecNum }
        rewriteDirectoryIndex(dirRec, current)
    }

    /**
     * Rebuilds a directory's `$I30` index cleanly:
     * - Leaf-only `$INDEX_ROOT` when all entries fit inside the parent MFT record
     * - 2-level (or 3-level for very large folders) `$INDEX_ROOT` + `$INDEX_ALLOCATION` (`INDX`) + `$BITMAP` B-tree
     */
    private fun rewriteDirectoryIndex(dirRec: ParsedMftRecord, entries: List<IndexEntryRecord>) {
        val sorted = entries.sortedWith { a, b -> NtfsBinaryCodec.compareNtfsNames(a.fileName, b.fileName) }
        val baseAttrs = dirRec.rawAttributes
            .filterNot {
                (it.type == ATTR_INDEX_ROOT || it.type == ATTR_INDEX_ALLOCATION || it.type == ATTR_BITMAP) &&
                    (it.name == I30_NAME || it.name.isEmpty() && it.type == ATTR_INDEX_ROOT)
            }
            .map { it.rawBytes }

        val usaCount = 1 + (mftRecordSize / bytesPerSector)
        val headerAndEndOverhead = NtfsBinaryCodec.align8(48 + usaCount * 2) + 8
        val usedByBaseAttrs = baseAttrs.sumOf { it.size }
        val availableForIndexAttrs = (mftRecordSize - headerAndEndOverhead - usedByBaseAttrs).coerceAtLeast(128)

        // Try leaf-only $INDEX_ROOT first
        val leafRootEntries = sorted.map { NtfsBinaryCodec.buildIndexEntryBytes(it) } +
            NtfsBinaryCodec.buildTerminalIndexEntry()
        val smallRootBody = NtfsBinaryCodec.buildIndexRootBody(
            entriesBytes = leafRootEntries,
            isLargeIndex = false,
            indexBlockSize = indexBlockSize,
            clusterSizeBytes = clusterSizeBytes
        )
        val smallRootAttr = NtfsBinaryCodec.buildResidentAttribute(
            type = ATTR_INDEX_ROOT,
            body = smallRootBody,
            name = I30_NAME
        )

        if (smallRootAttr.size <= availableForIndexAttrs) {
            val rawMft = NtfsBinaryCodec.buildMftRecord(
                recordNumber = dirRec.recordNumber,
                sequenceNumber = dirRec.sequenceNumber,
                flags = MFT_FLAG_IN_USE or MFT_FLAG_DIRECTORY,
                attributes = baseAttrs + smallRootAttr,
                mftRecordSize = mftRecordSize,
                bytesPerSector = bytesPerSector,
                previousUsn = dirRec.previousUsn
            )
            writeMftRecordRaw(dirRec.recordNumber, rawMft)
            if (dirRec.indexAllocationRuns.isNotEmpty()) freeClusters(dirRec.indexAllocationRuns)
            if (dirRec.indexBitmapRuns.isNotEmpty()) freeClusters(dirRec.indexBitmapRuns)
            return
        }

        // Large directory: pack sorted entries into 4 KiB INDX leaf blocks
        val indxUsaCount = 1 + (indexBlockSize / bytesPerSector)
        val indxEntriesStart = NtfsBinaryCodec.align8(40 + indxUsaCount * 2)
        val maxPayloadPerLeaf = indexBlockSize - indxEntriesStart - 24 // leave room for terminal entry

        val leafBlocksEntries = mutableListOf<List<IndexEntryRecord>>()
        val separators = mutableListOf<IndexEntryRecord>()
        var currentLeaf = mutableListOf<IndexEntryRecord>()
        var currentLeafBytes = 0

        for (i in sorted.indices) {
            val e = sorted[i]
            val eSize = NtfsBinaryCodec.align8(16 + e.fileNameBody.size)
            if (currentLeaf.isNotEmpty() && currentLeafBytes + eSize > maxPayloadPerLeaf) {
                // Promote current element as B-tree separator between currentLeaf and next leaf
                leafBlocksEntries.add(currentLeaf)
                separators.add(e)
                currentLeaf = mutableListOf()
                currentLeafBytes = 0
            } else {
                currentLeaf.add(e)
                currentLeafBytes += eSize
            }
        }
        leafBlocksEntries.add(currentLeaf)

        val allBlocksRaw = mutableListOf<ByteArray>()
        val leafVcns = mutableListOf<Long>()
        for (leaf in leafBlocksEntries) {
            val blockIdx = allBlocksRaw.size
            val vcn = blockIdx.toLong() * vcnPerIndexBlock
            leafVcns.add(vcn)
            val bytesList = leaf.map { NtfsBinaryCodec.buildIndexEntryBytes(it) } +
                NtfsBinaryCodec.buildTerminalIndexEntry()
            allBlocksRaw.add(
                NtfsBinaryCodec.buildIndxBlock(
                    thisVcn = vcn,
                    entriesBytes = bytesList,
                    hasSubNodes = false,
                    indexBlockSize = indexBlockSize,
                    bytesPerSector = bytesPerSector
                )
            )
        }

        // Build parent level(s) until root separators fit cleanly inside MFT record's $INDEX_ROOT
        var currentSeparators: List<IndexEntryRecord> = separators
        var currentChildVcns: List<Long> = leafVcns

        // Reserve ~140 bytes inside MFT for $INDEX_ALLOCATION + $BITMAP headers/runs
        val maxRootAttrSize = (availableForIndexAttrs - 160).coerceAtLeast(128)
        while (true) {
            val rootEntryBytes = mutableListOf<ByteArray>()
            for (i in currentSeparators.indices) {
                rootEntryBytes.add(NtfsBinaryCodec.buildIndexEntryBytes(currentSeparators[i], currentChildVcns[i]))
            }
            rootEntryBytes.add(NtfsBinaryCodec.buildTerminalIndexEntry(currentChildVcns.last()))
            val rootBody = NtfsBinaryCodec.buildIndexRootBody(
                entriesBytes = rootEntryBytes,
                isLargeIndex = true,
                indexBlockSize = indexBlockSize,
                clusterSizeBytes = clusterSizeBytes
            )
            val rootAttr = NtfsBinaryCodec.buildResidentAttribute(ATTR_INDEX_ROOT, rootBody, I30_NAME)
            if (rootAttr.size <= maxRootAttrSize || currentSeparators.isEmpty()) {
                val totalIndxBytes = allBlocksRaw.size.toLong() * indexBlockSize
                val clustersNeeded = ((totalIndxBytes + clusterSizeBytes - 1L) / clusterSizeBytes).coerceAtLeast(1L)
                val newAllocRuns = allocateClusters(clustersNeeded)
                try {
                    val flat = ByteArray((clustersNeeded * clusterSizeBytes).toInt())
                    allBlocksRaw.forEachIndexed { idx, blk ->
                        System.arraycopy(blk, 0, flat, idx * indexBlockSize, indexBlockSize)
                    }
                    writeRunsBytes(newAllocRuns, flat)

                    val allocAttr = NtfsBinaryCodec.buildNonResidentAttribute(
                        type = ATTR_INDEX_ALLOCATION,
                        runs = newAllocRuns,
                        clusterSizeBytes = clusterSizeBytes,
                        realSize = totalIndxBytes,
                        name = I30_NAME
                    )
                    val bmpLen = ((allBlocksRaw.size + 7) / 8).coerceAtLeast(8)
                    val bmpBytes = ByteArray(NtfsBinaryCodec.align8(bmpLen))
                    for (b in allBlocksRaw.indices) {
                        bmpBytes[b / 8] = (bmpBytes[b / 8].toInt() or (1 shl (b % 8))).toByte()
                    }
                    val bmpAttr = NtfsBinaryCodec.buildResidentAttribute(ATTR_BITMAP, bmpBytes, I30_NAME)

                    val rawMft = NtfsBinaryCodec.buildMftRecord(
                        recordNumber = dirRec.recordNumber,
                        sequenceNumber = dirRec.sequenceNumber,
                        flags = MFT_FLAG_IN_USE or MFT_FLAG_DIRECTORY,
                        attributes = baseAttrs + rootAttr + allocAttr + bmpAttr,
                        mftRecordSize = mftRecordSize,
                        bytesPerSector = bytesPerSector,
                        previousUsn = dirRec.previousUsn
                    )
                    writeMftRecordRaw(dirRec.recordNumber, rawMft)
                    if (dirRec.indexAllocationRuns.isNotEmpty()) freeClusters(dirRec.indexAllocationRuns)
                    if (dirRec.indexBitmapRuns.isNotEmpty()) freeClusters(dirRec.indexBitmapRuns)
                    return
                } catch (t: Throwable) {
                    runCatching { freeClusters(newAllocRuns) }
                    throw t
                }
            }

            // Promote one more B-tree internal INDX level for giant directories
            val nextSeparators = mutableListOf<IndexEntryRecord>()
            val nextChildVcns = mutableListOf<Long>()
            var groupSeps = mutableListOf<IndexEntryRecord>()
            var groupVcns = mutableListOf<Long>()
            var groupBytes = 0
            groupVcns.add(currentChildVcns[0])

            for (i in currentSeparators.indices) {
                val sep = currentSeparators[i]
                val rightVcn = currentChildVcns[i + 1]
                val sepSize = NtfsBinaryCodec.align8(16 + sep.fileNameBody.size) + 8
                if (groupSeps.isNotEmpty() && groupBytes + sepSize > maxPayloadPerLeaf) {
                    val internalVcn = allBlocksRaw.size.toLong() * vcnPerIndexBlock
                    val blkEntries = groupSeps.mapIndexed { idx, s ->
                        NtfsBinaryCodec.buildIndexEntryBytes(s, groupVcns[idx])
                    } + NtfsBinaryCodec.buildTerminalIndexEntry(groupVcns.last())
                    allBlocksRaw.add(
                        NtfsBinaryCodec.buildIndxBlock(internalVcn, blkEntries, true, indexBlockSize, bytesPerSector)
                    )
                    nextChildVcns.add(internalVcn)
                    nextSeparators.add(sep)
                    groupSeps = mutableListOf()
                    groupVcns = mutableListOf(rightVcn)
                    groupBytes = 0
                } else {
                    groupSeps.add(sep)
                    groupVcns.add(rightVcn)
                    groupBytes += sepSize
                }
            }
            val finalInternalVcn = allBlocksRaw.size.toLong() * vcnPerIndexBlock
            val finalBlkEntries = groupSeps.mapIndexed { idx, s ->
                NtfsBinaryCodec.buildIndexEntryBytes(s, groupVcns[idx])
            } + NtfsBinaryCodec.buildTerminalIndexEntry(groupVcns.last())
            allBlocksRaw.add(
                NtfsBinaryCodec.buildIndxBlock(finalInternalVcn, finalBlkEntries, true, indexBlockSize, bytesPerSector)
            )
            nextChildVcns.add(finalInternalVcn)
            currentSeparators = nextSeparators
            currentChildVcns = nextChildVcns
        }
    }

    // =========================================================================
    // `$Bitmap` (MFT #6) Cluster Allocator & Deallocator
    // =========================================================================

    private fun allocateClusters(neededCount: Long): List<NtfsDataRun> {
        if (neededCount <= 0L) return emptyList()
        val bmpRec = readMftRecord(6L) ?: throw IOException("NTFS \$Bitmap record #6 unavailable.")
        val totalBmpBytes = ((totalClusters + 7L) / 8L).coerceAtMost(bmpRec.fileSize.coerceAtLeast(1L))
        val runs = mutableListOf<NtfsDataRun>()
        var remaining = neededCount
        val startCluster = 16L.coerceAtMost(totalClusters - 1L).coerceAtLeast(1L)
        val chunkSize = 65_536
        var byteCursor = (startCluster / 8L).toInt()

        fun scanRange(fromByte: Int, toByteExclusive: Int) {
            var offset = fromByte
            while (offset < toByteExclusive && remaining > 0L) {
                val len = minOf(chunkSize, toByteExclusive - offset)
                val buf = readBitmapSlice(bmpRec, offset.toLong(), len) ?: break
                var modified = false
                var runStart = -1L
                var runLen = 0L
                for (i in 0 until buf.size) {
                    val byteVal = buf[i].toInt() and 0xFF
                    if (byteVal == 0xFF) {
                        if (runLen > 0L) {
                            runs.add(NtfsDataRun(runStart, runLen))
                            runStart = -1L
                            runLen = 0L
                        }
                        continue
                    }
                    var updatedByte = byteVal
                    for (bit in 0 until 8) {
                        val lcn = (offset.toLong() + i.toLong()) * 8L + bit.toLong()
                        if (lcn >= totalClusters || remaining <= 0L) break
                        if (lcn < 2L) continue
                        val mask = 1 shl bit
                        if ((updatedByte and mask) == 0) {
                            updatedByte = updatedByte or mask
                            modified = true
                            if (runLen == 0L) {
                                runStart = lcn
                                runLen = 1L
                            } else if (runStart + runLen == lcn) {
                                runLen++
                            } else {
                                runs.add(NtfsDataRun(runStart, runLen))
                                runStart = lcn
                                runLen = 1L
                            }
                            remaining--
                        } else if (runLen > 0L) {
                            runs.add(NtfsDataRun(runStart, runLen))
                            runStart = -1L
                            runLen = 0L
                        }
                    }
                    buf[i] = updatedByte.toByte()
                    if (remaining <= 0L) break
                }
                if (runLen > 0L) {
                    runs.add(NtfsDataRun(runStart, runLen))
                }
                if (modified) {
                    writeBitmapSlice(bmpRec, offset.toLong(), buf)
                }
                offset += len
            }
        }

        scanRange(byteCursor, totalBmpBytes.toInt())
        if (remaining > 0L && byteCursor > 0) {
            scanRange(0, byteCursor)
        }
        if (remaining > 0L) {
            if (runs.isNotEmpty()) runCatching { freeClusters(runs) }
            throw IOException("Insufficient free space on NTFS volume (needed $neededCount clusters).")
        }
        val allocatedTotal = runs.sumOf { it.clusterCount }
        freeBytesCached = (freeBytesCached - allocatedTotal * clusterSizeBytes).coerceAtLeast(0L)
        return NtfsBinaryCodec.coalesceRuns(runs)
    }

    private fun freeClusters(runs: List<NtfsDataRun>) {
        val bmpRec = readMftRecord(6L) ?: return
        var freedCount = 0L
        val dirtyBytes = HashMap<Long, ByteArray>()

        for (run in runs) {
            if (run.lcn < 0L || run.clusterCount <= 0L) continue
            val firstByte = run.lcn / 8L
            val lastByte = (run.lcn + run.clusterCount - 1L) / 8L
            val chunkKeyStart = firstByte / 4096L
            val chunkKeyEnd = lastByte / 4096L
            for (ck in chunkKeyStart..chunkKeyEnd) {
                val baseByte = ck * 4096L
                val len = minOf(4096L, bmpRec.fileSize - baseByte).toInt()
                if (len <= 0) continue
                val buf = dirtyBytes.getOrPut(baseByte) {
                    readBitmapSlice(bmpRec, baseByte, len) ?: ByteArray(len)
                }
                val startLcn = maxOf(run.lcn, baseByte * 8L)
                val endLcn = minOf(run.lcn + run.clusterCount, (baseByte + len) * 8L)
                var lcn = startLcn
                while (lcn < endLcn) {
                    val idx = (lcn / 8L - baseByte).toInt()
                    val bit = (lcn % 8L).toInt()
                    val mask = 1 shl bit
                    if ((buf[idx].toInt() and mask) != 0) {
                        buf[idx] = (buf[idx].toInt() and mask.inv()).toByte()
                        freedCount++
                    }
                    lcn++
                }
            }
        }
        for ((baseByte, buf) in dirtyBytes) {
            writeBitmapSlice(bmpRec, baseByte, buf)
        }
        freeBytesCached = (freeBytesCached + freedCount * clusterSizeBytes).coerceAtMost(totalBytes)
    }

    private fun readBitmapSlice(bmpRec: ParsedMftRecord, byteOffset: Long, length: Int): ByteArray? {
        if (length <= 0) return ByteArray(0)
        if (bmpRec.residentData != null) {
            val end = (byteOffset + length).toInt().coerceAtMost(bmpRec.residentData.size)
            if (byteOffset >= end) return null
            return bmpRec.residentData.copyOfRange(byteOffset.toInt(), end)
        }
        return readRunsSlice(bmpRec.nonResidentRuns, byteOffset, length)
    }

    private fun writeBitmapSlice(bmpRec: ParsedMftRecord, byteOffset: Long, data: ByteArray) {
        if (bmpRec.residentData != null) {
            val updated = bmpRec.residentData.copyOf()
            val copyLen = minOf(data.size, updated.size - byteOffset.toInt())
            if (copyLen > 0) {
                System.arraycopy(data, 0, updated, byteOffset.toInt(), copyLen)
                val newDataAttr = NtfsBinaryCodec.buildResidentAttribute(ATTR_DATA, updated)
                val kept = bmpRec.rawAttributes.filterNot { it.type == ATTR_DATA && it.name.isEmpty() }.map { it.rawBytes } + newDataAttr
                val rawMft = NtfsBinaryCodec.buildMftRecord(
                    recordNumber = 6L,
                    sequenceNumber = bmpRec.sequenceNumber,
                    flags = MFT_FLAG_IN_USE,
                    attributes = kept,
                    mftRecordSize = mftRecordSize,
                    bytesPerSector = bytesPerSector,
                    previousUsn = bmpRec.previousUsn
                )
                writeMftRecordRaw(6L, rawMft)
            }
        } else {
            writeRunsSlice(bmpRec.nonResidentRuns, byteOffset, data)
        }
    }

    // =========================================================================
    // `$MFT` (MFT #0) Record Allocator, Grower & Deallocator
    // =========================================================================

    private fun allocateMftRecord(): Pair<Long, Int> {
        var mft0 = readMftRecord(0L) ?: throw IOException("NTFS \$MFT record #0 unavailable.")
        var capacityRecords = (mft0.fileSize / mftRecordSize).coerceAtLeast(32L)
        var bitmap = readMftBitmapBytes(mft0, capacityRecords)

        var chosenRec = -1L
        for (recIdx in FIRST_USER_MFT_RECORD until capacityRecords) {
            val byteIdx = (recIdx / 8L).toInt()
            val bitMask = 1 shl (recIdx % 8L).toInt()
            if (byteIdx < bitmap.size && (bitmap[byteIdx].toInt() and bitMask) == 0) {
                chosenRec = recIdx
                break
            }
        }

        if (chosenRec < 0L) {
            // Grow $MFT by allocating additional cluster(s)
            val growRecords = 16L
            val growBytes = growRecords * mftRecordSize
            val growClusters = ((growBytes + clusterSizeBytes - 1L) / clusterSizeBytes).coerceAtLeast(1L)
            val newRuns = allocateClusters(growClusters)
            val zeros = ByteArray((growClusters * clusterSizeBytes).toInt())
            writeRunsBytes(newRuns, zeros)

            val combinedRuns = NtfsBinaryCodec.coalesceRuns(mft0.nonResidentRuns + newRuns)
            val newMftSize = combinedRuns.sumOf { it.clusterCount } * clusterSizeBytes.toLong()
            val newCapacity = newMftSize / mftRecordSize
            val newBmpLen = NtfsBinaryCodec.align8(((newCapacity + 7L) / 8L).toInt().coerceAtLeast(bitmap.size))
            val expandedBmp = bitmap.copyOf(newBmpLen)

            val newDataAttr = NtfsBinaryCodec.buildNonResidentAttribute(
                type = ATTR_DATA,
                runs = combinedRuns,
                clusterSizeBytes = clusterSizeBytes,
                realSize = newMftSize
            )
            val newBmpAttr = NtfsBinaryCodec.buildResidentAttribute(ATTR_BITMAP, expandedBmp)
            val kept = mft0.rawAttributes
                .filterNot { (it.type == ATTR_DATA || it.type == ATTR_BITMAP) && it.name.isEmpty() }
                .map { it.rawBytes } + newDataAttr + newBmpAttr

            val updatedMft0 = NtfsBinaryCodec.buildMftRecord(
                recordNumber = 0L,
                sequenceNumber = mft0.sequenceNumber,
                flags = MFT_FLAG_IN_USE,
                attributes = kept,
                mftRecordSize = mftRecordSize,
                bytesPerSector = bytesPerSector,
                previousUsn = mft0.previousUsn
            )
            mftDataRuns = combinedRuns
            writeMftRecordRaw(0L, updatedMft0)

            chosenRec = capacityRecords
            mft0 = readMftRecord(0L) ?: throw IOException("Failed to re-read grown \$MFT.")
            bitmap = expandedBmp
        }

        val byteIdx = (chosenRec / 8L).toInt()
        val bitMask = 1 shl (chosenRec % 8L).toInt()
        if (byteIdx < bitmap.size) {
            bitmap[byteIdx] = (bitmap[byteIdx].toInt() or bitMask).toByte()
            writeMftBitmapBytes(mft0, bitmap)
        }

        // Preserve & increment previous sequence number if slot was used before
        val prevSeq = runCatching {
            val off = mftRecordByteOffset(chosenRec) ?: return@runCatching 1
            val raw = slice.readBytes(off, 32)
            if (String(raw, 0, 4, Charsets.US_ASCII) == "FILE") {
                val seq = readU16Le(raw, 16)
                if (seq in 1..65534) seq else 1
            } else 1
        }.getOrDefault(1)

        return chosenRec to prevSeq
    }

    private fun freeMftRecord(recNum: Long, currentSeq: Int, prevUsn: Int) {
        val nextSeq = if (currentSeq in 1..65534) currentSeq + 1 else 1
        val clearedRaw = NtfsBinaryCodec.buildMftRecord(
            recordNumber = recNum,
            sequenceNumber = nextSeq,
            flags = 0, // IN_USE cleared
            attributes = emptyList(),
            mftRecordSize = mftRecordSize,
            bytesPerSector = bytesPerSector,
            previousUsn = prevUsn
        )
        writeMftRecordRaw(recNum, clearedRaw)

        val mft0 = readMftRecord(0L) ?: return
        val capacity = (mft0.fileSize / mftRecordSize).coerceAtLeast(recNum + 1L)
        val bitmap = readMftBitmapBytes(mft0, capacity)
        val byteIdx = (recNum / 8L).toInt()
        val bitMask = 1 shl (recNum % 8L).toInt()
        if (byteIdx < bitmap.size) {
            bitmap[byteIdx] = (bitmap[byteIdx].toInt() and bitMask.inv()).toByte()
            writeMftBitmapBytes(mft0, bitmap)
        }
    }

    private fun readMftBitmapBytes(mft0: ParsedMftRecord, capacityRecords: Long): ByteArray {
        val minBytes = ((capacityRecords + 7L) / 8L).toInt().coerceAtLeast(8)
        val existing = when {
            mft0.mftBitmapResident != null -> mft0.mftBitmapResident.copyOf()
            mft0.mftBitmapRuns.isNotEmpty() -> readRunsBytes(mft0.mftBitmapRuns, maxOf(minBytes, 65_536))
            else -> ByteArray(minBytes)
        }
        return if (existing.size >= minBytes) existing else existing.copyOf(NtfsBinaryCodec.align8(minBytes))
    }

    private fun writeMftBitmapBytes(mft0: ParsedMftRecord, bitmap: ByteArray) {
        if (mft0.mftBitmapRuns.isNotEmpty()) {
            writeRunsSlice(mft0.mftBitmapRuns, 0L, bitmap)
        } else {
            val bmpAttr = NtfsBinaryCodec.buildResidentAttribute(ATTR_BITMAP, bitmap)
            val kept = mft0.rawAttributes
                .filterNot { it.type == ATTR_BITMAP && it.name.isEmpty() }
                .map { it.rawBytes } + bmpAttr
            val updatedMft0 = NtfsBinaryCodec.buildMftRecord(
                recordNumber = 0L,
                sequenceNumber = mft0.sequenceNumber,
                flags = MFT_FLAG_IN_USE,
                attributes = kept,
                mftRecordSize = mftRecordSize,
                bytesPerSector = bytesPerSector,
                previousUsn = mft0.previousUsn
            )
            writeMftRecordRaw(0L, updatedMft0)
        }
    }

    // =========================================================================
    // MFT Record & Data-Run Low-Level I/O
    // =========================================================================

    private fun mftRecordByteOffset(recordNum: Long): Long? {
        val logicalByte = recordNum * mftRecordSize.toLong()
        if (mftDataRuns.isEmpty()) {
            val off = mftStartByte + logicalByte
            return if (off >= 0L && off + mftRecordSize <= slice.totalBytes) off else null
        }
        val targetVcn = logicalByte / clusterSizeBytes
        val offsetInCluster = logicalByte % clusterSizeBytes
        var accVcn = 0L
        for (run in mftDataRuns) {
            if (targetVcn < accVcn + run.clusterCount) {
                if (run.lcn < 0L) return null
                val diskOff = (run.lcn + (targetVcn - accVcn)) * clusterSizeBytes + offsetInCluster
                return if (diskOff >= 0L && diskOff + mftRecordSize <= slice.totalBytes) diskOff else null
            }
            accVcn += run.clusterCount
        }
        return null
    }

    private fun writeMftRecordRaw(recordNum: Long, stampedRecord: ByteArray) {
        val off = mftRecordByteOffset(recordNum)
            ?: throw IOException("NTFS MFT record #$recordNum offset out of range.")
        slice.writeBytes(off, stampedRecord)
    }

    private fun estimateMftRecordCount(): Long {
        val mft0 = readMftRecord(0L) ?: return 128L
        val mftSize = mft0.fileSize.coerceAtLeast(mftRecordSize.toLong() * 32L)
        return (mftSize / mftRecordSize).coerceAtLeast(32L)
    }

    private fun readMftRecord(recordNum: Long): ParsedMftRecord? {
        val offset = mftRecordByteOffset(recordNum) ?: return null
        val raw = runCatching { slice.readBytes(offset, mftRecordSize) }.getOrNull() ?: return null
        if (String(raw, 0, 4, Charsets.US_ASCII) != "FILE") return null
        val usaOff = readU16Le(raw, 4)
        val prevUsn = if (usaOff in 36 until (mftRecordSize - 2)) readU16Le(raw, usaOff) else 0
        NtfsBinaryCodec.applyUsaFixup(raw, bytesPerSector)

        val flags = readU16Le(raw, 22)
        if ((flags and MFT_FLAG_IN_USE) == 0) return null
        val isDir = (flags and MFT_FLAG_DIRECTORY) != 0
        val seqNum = readU16Le(raw, 16).coerceAtLeast(1)

        val rawAttrs = NtfsBinaryCodec.parseRawAttributes(raw, mftRecordSize)
        var bestName = ""
        var bestNamespace = -1
        var parentRef = -1L
        var fileSize = 0L
        var modifiedMs = 0L
        var residentData: ByteArray? = null
        var nonResidentRuns: List<NtfsDataRun> = emptyList()
        val indexRootEntries = mutableListOf<IndexEntryRecord>()
        var indexAllocRuns: List<NtfsDataRun> = emptyList()
        var indexBitmapRes: ByteArray? = null
        var indexBitmapRuns: List<NtfsDataRun> = emptyList()
        var mftBitmapRes: ByteArray? = null
        var mftBitmapRuns: List<NtfsDataRun> = emptyList()

        for (attr in rawAttrs) {
            val a = attr.rawBytes
            when (attr.type) {
                ATTR_STANDARD_INFO -> if (!attr.nonResident) {
                    val valOff = readU16Le(a, 20)
                    if (valOff + 16 <= a.size) {
                        modifiedMs = NtfsBinaryCodec.windowsFileTimeToEpochMs(readU64Le(a, valOff + 8))
                    }
                }
                ATTR_FILE_NAME -> if (!attr.nonResident) {
                    val valOff = readU16Le(a, 20)
                    if (valOff + 66 <= a.size) {
                        val pRef = NtfsBinaryCodec.extractRecordNumber(readU64Le(a, valOff))
                        val fnLen = a[valOff + 64].toInt() and 0xFF
                        val ns = a[valOff + 65].toInt() and 0xFF
                        if (valOff + 66 + fnLen * 2 <= a.size) {
                            val name = decodeUtf16Le(a, valOff + 66, fnLen)
                            if (bestName.isEmpty() || (bestNamespace == 2 && ns != 2)) {
                                bestName = name
                                bestNamespace = ns
                                parentRef = pRef
                            }
                            if (fileSize == 0L) {
                                fileSize = readU64Le(a, valOff + 48)
                            }
                        }
                    }
                }
                ATTR_DATA -> if (attr.name.isEmpty()) {
                    if (!attr.nonResident) {
                        val valLen = readU32Le(a, 16).toInt()
                        val valOff = readU16Le(a, 20)
                        if (valLen >= 0 && valOff + valLen <= a.size) {
                            residentData = a.copyOfRange(valOff, valOff + valLen)
                            fileSize = valLen.toLong()
                        }
                    } else {
                        val runsOff = readU16Le(a, 32)
                        fileSize = readU64Le(a, 48)
                        nonResidentRuns = NtfsBinaryCodec.decodeDataRuns(a, runsOff, a.size)
                    }
                }
                ATTR_INDEX_ROOT -> if (!attr.nonResident) {
                    val valOff = readU16Le(a, 20)
                    val valLen = readU32Le(a, 16).toInt()
                    if (valLen >= 32 && valOff + valLen <= a.size) {
                        NtfsBinaryCodec.parseIndexNodeEntries(a, valOff + 16, valOff + valLen, indexRootEntries)
                    }
                }
                ATTR_INDEX_ALLOCATION -> if (attr.nonResident && (attr.name == I30_NAME || attr.name.isEmpty())) {
                    val runsOff = readU16Le(a, 32)
                    indexAllocRuns = NtfsBinaryCodec.decodeDataRuns(a, runsOff, a.size)
                }
                ATTR_BITMAP -> {
                    val isI30 = attr.name == I30_NAME
                    if (!attr.nonResident) {
                        val valLen = readU32Le(a, 16).toInt()
                        val valOff = readU16Le(a, 20)
                        if (valLen >= 0 && valOff + valLen <= a.size) {
                            val bytes = a.copyOfRange(valOff, valOff + valLen)
                            if (isI30) indexBitmapRes = bytes else mftBitmapRes = bytes
                        }
                    } else {
                        val runsOff = readU16Le(a, 32)
                        val runs = NtfsBinaryCodec.decodeDataRuns(a, runsOff, a.size)
                        if (isI30) indexBitmapRuns = runs else mftBitmapRuns = runs
                    }
                }
            }
        }

        return ParsedMftRecord(
            recordNumber = recordNum,
            sequenceNumber = seqNum,
            previousUsn = prevUsn,
            isDirectory = isDir,
            fileName = bestName,
            parentRecordNumber = parentRef,
            fileSize = fileSize,
            lastModifiedMs = modifiedMs,
            residentData = residentData,
            nonResidentRuns = nonResidentRuns,
            indexRootEntries = indexRootEntries,
            indexAllocationRuns = indexAllocRuns,
            indexBitmapResident = indexBitmapRes,
            indexBitmapRuns = indexBitmapRuns,
            mftBitmapResident = mftBitmapRes,
            mftBitmapRuns = mftBitmapRuns,
            rawAttributes = rawAttrs
        )
    }

    private fun readRunsBytes(runs: List<NtfsDataRun>, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var remaining = maxBytes
        for (run in runs) {
            if (remaining <= 0) break
            val runBytes = (run.clusterCount * clusterSizeBytes).coerceAtMost(remaining.toLong()).toInt()
            if (run.lcn < 0L) {
                out.write(ByteArray(runBytes))
            } else {
                out.write(slice.readBytes(run.lcn * clusterSizeBytes, runBytes))
            }
            remaining -= runBytes
        }
        return out.toByteArray()
    }

    private fun readRunsSlice(runs: List<NtfsDataRun>, byteOffset: Long, length: Int): ByteArray? {
        if (length <= 0) return ByteArray(0)
        val out = ByteArray(length)
        var written = 0
        var pos = byteOffset
        while (written < length) {
            val targetVcn = pos / clusterSizeBytes
            val offsetInCluster = (pos % clusterSizeBytes).toInt()
            var accVcn = 0L
            var matched = false
            for (run in runs) {
                if (targetVcn < accVcn + run.clusterCount) {
                    val withinRun = targetVcn - accVcn
                    val runAvailBytes = ((run.clusterCount - withinRun) * clusterSizeBytes - offsetInCluster)
                        .coerceAtMost((length - written).toLong()).toInt()
                    if (run.lcn >= 0L) {
                        val diskOff = (run.lcn + withinRun) * clusterSizeBytes + offsetInCluster
                        val chunk = slice.readBytes(diskOff, runAvailBytes)
                        System.arraycopy(chunk, 0, out, written, runAvailBytes)
                    }
                    written += runAvailBytes
                    pos += runAvailBytes
                    matched = true
                    break
                }
                accVcn += run.clusterCount
            }
            if (!matched) return if (written == 0) null else out.copyOf(written)
        }
        return out
    }

    private fun writeRunsBytes(runs: List<NtfsDataRun>, data: ByteArray) {
        writeRunsSlice(runs, 0L, data)
    }

    private fun writeRunsSlice(runs: List<NtfsDataRun>, byteOffset: Long, data: ByteArray) {
        var written = 0
        var pos = byteOffset
        while (written < data.size) {
            val targetVcn = pos / clusterSizeBytes
            val offsetInCluster = (pos % clusterSizeBytes).toInt()
            var accVcn = 0L
            var matched = false
            for (run in runs) {
                if (targetVcn < accVcn + run.clusterCount) {
                    val withinRun = targetVcn - accVcn
                    val toWrite = ((run.clusterCount - withinRun) * clusterSizeBytes - offsetInCluster)
                        .coerceAtMost((data.size - written).toLong()).toInt()
                    if (run.lcn < 0L) throw IOException("Cannot write into sparse NTFS run.")
                    val diskOff = (run.lcn + withinRun) * clusterSizeBytes + offsetInCluster
                    slice.writeBytes(diskOff, data.copyOfRange(written, written + toWrite))
                    written += toWrite
                    pos += toWrite
                    matched = true
                    break
                }
                accVcn += run.clusterCount
            }
            if (!matched) throw IOException("NTFS write exceeded allocated run length.")
        }
    }

    private fun estimateFreeBytesFromBitmap(): Long {
        if (totalClusters <= 0L) return 0L
        val bmpRec = readMftRecord(6L) ?: return 0L
        val maxBmpRead = minOf(bmpRec.fileSize, 4L * 1024L * 1024L)
        if (maxBmpRead <= 0L) return 0L

        var scannedBytes = 0L
        var usedClusters = 0L
        val ok = runCatching {
            val stream = if (bmpRec.residentData != null) {
                ByteArrayInputStream(bmpRec.residentData)
            } else {
                NtfsRunsInputStream(slice, bmpRec.nonResidentRuns, clusterSizeBytes, maxBmpRead)
            }
            stream.use { input ->
                val buf = ByteArray(65_536)
                while (scannedBytes < maxBmpRead) {
                    val toRead = minOf(buf.size.toLong(), maxBmpRead - scannedBytes).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    for (i in 0 until n) {
                        usedClusters += Integer.bitCount(buf[i].toInt() and 0xFF)
                    }
                    scannedBytes += n
                }
            }
        }.isSuccess
        if (!ok || scannedBytes <= 0L) return 0L

        val scannedClusters = (scannedBytes * 8L).coerceAtMost(totalClusters).coerceAtLeast(1L)
        val estimatedUsedClusters = if (scannedClusters < totalClusters) {
            ((usedClusters.toDouble() / scannedClusters.toDouble()) * totalClusters.toDouble()).toLong()
        } else {
            usedClusters
        }
        val freeClusters = (totalClusters - estimatedUsedClusters).coerceAtLeast(0L)
        return freeClusters * clusterSizeBytes.toLong()
    }

    companion object {
        private const val LOGFILE_MFT_RECORD = 2L
        private const val VOLUME_MFT_RECORD = 3L
        private const val ROOT_MFT_RECORD = 5L
        private const val FIRST_USER_MFT_RECORD = 24L

        internal fun mount(
            slice: PartitionBlockSlice,
            inspectionTimeoutMs: Long = NtfsSafetyInspector.DEFAULT_TIMEOUT_MS
        ): NtfsUserspaceFileSystem {
            val boot = slice.readBytes(0L, 512)
            if (String(boot, 3, 8, Charsets.US_ASCII) != "NTFS    ") {
                throw IOException("Not an NTFS boot sector.")
            }
            val bytesPerSector = readU16Le(boot, 11).coerceAtLeast(512)
            val spc = boot[13].toInt() and 0xFF
            val clusterSize = (bytesPerSector * spc).coerceAtLeast(512)
            val totalSectors = readU64Le(boot, 40)
            val mftCluster = readU64Le(boot, 48)
            val mftRecRaw = boot[64].toInt()
            val mftRecordSize = (if (mftRecRaw < 0) 1 shl (-mftRecRaw) else mftRecRaw * clusterSize).coerceIn(512, 4096)
            val idxBlockRaw = boot[68].toInt()
            val indexBlockSize = when {
                idxBlockRaw < 0 -> 1 shl (-idxBlockRaw)
                idxBlockRaw > 0 -> idxBlockRaw * clusterSize
                else -> 4096
            }.coerceIn(1024, 16384)
            val totalBytes = (totalSectors * bytesPerSector).coerceAtMost(slice.totalBytes)
            val mftStartByte = mftCluster * clusterSize

            // Read $MFT record #0 data runs first so fragmented $MFT volumes resolve accurately
            var mftRuns: List<NtfsDataRun> = emptyList()
            var hasMft0 = false
            if (mftStartByte >= 0L && mftStartByte + mftRecordSize <= slice.totalBytes) {
                val mft0Raw = runCatching { slice.readBytes(mftStartByte, mftRecordSize) }.getOrNull()
                if (mft0Raw != null && String(mft0Raw, 0, 4, Charsets.US_ASCII) == "FILE") {
                    hasMft0 = true
                    NtfsBinaryCodec.applyUsaFixup(mft0Raw, bytesPerSector)
                    val attrs = NtfsBinaryCodec.parseRawAttributes(mft0Raw, mftRecordSize)
                    val dataAttr = attrs.firstOrNull { it.type == ATTR_DATA && it.name.isEmpty() && it.nonResident }
                    if (dataAttr != null) {
                        val runsOff = readU16Le(dataAttr.rawBytes, 32)
                        mftRuns = NtfsBinaryCodec.decodeDataRuns(dataAttr.rawBytes, runsOff, dataAttr.rawBytes.size)
                    }
                }
            }

            var label = "NTFS USB"
            val probeFs = NtfsUserspaceFileSystem(
                slice = slice,
                bytesPerSector = bytesPerSector,
                clusterSizeBytes = clusterSize,
                indexBlockSize = indexBlockSize,
                totalBytes = totalBytes,
                mftStartByte = mftStartByte,
                mftRecordSize = mftRecordSize,
                label = label,
                mftDataRuns = mftRuns,
                initialSafetyReport = NtfsSafetyReport.hardwareReadOnly(
                    flags = setOf(NtfsSafetyFlag.INCOMPLETE_METADATA),
                    summary = "Mount-time probe"
                ),
                userReadOnlyLocked = false,
                freeBytesCached = 0L
            )

            // Parse $Volume (MFT #3) display label & $VOLUME_INFORMATION flags
            var parsedVolumeFlags: Int? = null
            val volOffset = probeFs.mftRecordByteOffset(VOLUME_MFT_RECORD)
            if (volOffset != null) {
                val volRec = runCatching { slice.readBytes(volOffset, mftRecordSize) }.getOrNull()
                if (volRec != null && String(volRec, 0, 4, Charsets.US_ASCII) == "FILE") {
                    NtfsBinaryCodec.applyUsaFixup(volRec, bytesPerSector)
                    for (attr in NtfsBinaryCodec.parseRawAttributes(volRec, mftRecordSize)) {
                        val a = attr.rawBytes
                        if (!attr.nonResident && attr.type == ATTR_VOLUME_NAME) {
                            val valLen = readU32Le(a, 16).toInt()
                            val valOff = readU16Le(a, 20)
                            if (valLen >= 2 && valOff + valLen <= a.size) {
                                label = decodeUtf16Le(a, valOff, valLen / 2).trim().ifBlank { "NTFS USB" }
                            }
                        } else if (!attr.nonResident && attr.type == ATTR_VOLUME_INFO) {
                            val valOff = readU16Le(a, 20)
                            if (valOff + 12 <= a.size) {
                                parsedVolumeFlags = readU16Le(a, valOff + 10)
                            }
                        }
                    }
                }
            }

            val hasRoot5 = probeFs.readMftRecord(ROOT_MFT_RECORD)?.isDirectory == true
            val hasBmp6 = probeFs.readMftRecord(6L) != null
            val hasWritableMeta = hasMft0 && hasRoot5 && hasBmp6

            val safetyReport = NtfsSafetyInspector.inspect(
                isHardwareReadOnly = slice.isReadOnly,
                hasWritableMetadata = hasWritableMeta,
                readVolumeInfoFlags = { parsedVolumeFlags },
                readHiberfilHeader = {
                    val hiberRecNum = probeFs.findChildRecordNumber(ROOT_MFT_RECORD, "hiberfil.sys")
                    if (hiberRecNum != null) {
                        probeFs.readRecordDataPrefix(hiberRecNum, NtfsSafetyInspector.HIBERFIL_PREFIX_LEN)
                            ?: throw IOException("Unable to read hiberfil.sys header.")
                    } else null
                },
                readLogFileHeader = {
                    probeFs.readRecordDataPrefix(LOGFILE_MFT_RECORD, NtfsSafetyInspector.LOGFILE_PREFIX_LEN)
                },
                timeoutMs = inspectionTimeoutMs
            )

            val freeBytes = probeFs.estimateFreeBytesFromBitmap()

            return NtfsUserspaceFileSystem(
                slice = slice,
                bytesPerSector = bytesPerSector,
                clusterSizeBytes = clusterSize,
                indexBlockSize = indexBlockSize,
                totalBytes = totalBytes,
                mftStartByte = mftStartByte,
                mftRecordSize = mftRecordSize,
                label = label,
                mftDataRuns = mftRuns,
                initialSafetyReport = safetyReport,
                userReadOnlyLocked = false,
                freeBytesCached = freeBytes
            )
        }
    }

    private fun readRecordDataPrefix(recNum: Long, maxBytes: Int): ByteArray? {
        val rec = readMftRecord(recNum) ?: return null
        if (rec.isDirectory) return null
        if (rec.residentData != null) {
            return if (rec.residentData.size <= maxBytes) rec.residentData else rec.residentData.copyOf(maxBytes)
        }
        if (rec.nonResidentRuns.isEmpty() || rec.fileSize <= 0L) return null
        val len = minOf(rec.fileSize, maxBytes.toLong()).toInt()
        return NtfsSafetyInspector.readPrefixSafely(
            NtfsRunsInputStream(slice, rec.nonResidentRuns, clusterSizeBytes, len.toLong()),
            len
        )
    }
}

private class NtfsRunsInputStream(
    private val slice: PartitionBlockSlice,
    private val runs: List<NtfsDataRun>,
    private val clusterSizeBytes: Int,
    private val totalSizeBytes: Long
) : InputStream() {
    private var position = 0L

    override fun read(): Int {
        val one = ByteArray(1)
        val r = read(one, 0, 1)
        return if (r <= 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (position >= totalSizeBytes) return -1
        val toRead = minOf(len.toLong(), totalSizeBytes - position, 65_536L).toInt()
        if (toRead <= 0) return 0

        val targetVcn = position / clusterSizeBytes
        val offsetInCluster = (position % clusterSizeBytes).toInt()
        var accVcn = 0L
        for (run in runs) {
            if (targetVcn < accVcn + run.clusterCount) {
                val withinRun = targetVcn - accVcn
                val copy = minOf(toRead, clusterSizeBytes - offsetInCluster)
                if (run.lcn < 0L) {
                    b.fill(0, off, off + copy)
                } else {
                    val byteOff = (run.lcn + withinRun) * clusterSizeBytes + offsetInCluster
                    val chunk = slice.readBytes(byteOff, copy)
                    System.arraycopy(chunk, 0, b, off, copy)
                }
                position += copy
                return copy
            }
            accVcn += run.clusterCount
        }
        return -1
    }
}

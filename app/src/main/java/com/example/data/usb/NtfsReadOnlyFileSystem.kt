package com.example.data.usb

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

/**
 * Pure-Kotlin NTFS Safe Read-Only Userspace Filesystem Driver
 * supporting USA fixup, resident & non-resident data runs, sparse runs, and dirty-volume detection.
 */
class NtfsReadOnlyFileSystem private constructor(
    private val slice: PartitionBlockSlice,
    private val bytesPerSector: Int,
    private val clusterSizeBytes: Int,
    private val totalBytes: Long,
    private val mftStartByte: Long,
    private val mftRecordSize: Int,
    private val label: String,
    private val isDirtyVolume: Boolean,
    private val freeBytesCached: Long
) : UserspaceFileSystem {

    internal data class NtfsDataRun(val lcn: Long, val clusterCount: Long)

    private data class NtfsMftRecord(
        val recordNumber: Long,
        val isDirectory: Boolean,
        val fileName: String,
        val parentRecordNumber: Long,
        val fileSize: Long,
        val lastModifiedMs: Long,
        val residentData: ByteArray?,
        val nonResidentRuns: List<NtfsDataRun>,
        val indexRootChildren: List<Pair<Long, String>>
    )

    override val volumeInfo: UserspaceVolumeInfo = UserspaceVolumeInfo(
        fsType = UserspaceFsType.NTFS,
        volumeLabel = label,
        totalBytes = totalBytes,
        freeBytes = freeBytesCached.coerceIn(0L, totalBytes),
        isReadOnly = true,
        maxSingleFileBytes = null,
        warningNote = if (isDirtyVolume) {
            "NTFS volume is marked dirty (unclean Windows eject). Mounted strictly Read-Only to protect your files."
        } else {
            "NTFS is mounted in Safe Read-Only Userspace mode to protect the Windows NTFS journal."
        }
    )

    override fun listDirectory(path: String): List<UserspaceFsEntry> {
        val norm = normalizePath(path)
        val dirRecordNum = resolveRecordNumber(norm)
            ?: throw IOException("NTFS directory not found: $norm")
        return listChildrenOfRecord(dirRecordNum, norm)
    }

    override fun stat(path: String): UserspaceFsEntry? {
        val norm = normalizePath(path)
        if (norm == "/") return UserspaceFsEntry("/", label, true, 0L, 0L, true)
        val parent = parentPathOf(norm)
        val name = norm.substringAfterLast('/')
        return runCatching { listDirectory(parent).firstOrNull { it.name.equals(name, ignoreCase = true) } }.getOrNull()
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

    override fun createDirectory(parentPath: String, name: String): UserspaceFsEntry = throwReadOnly()
    override fun writeFile(
        parentPath: String,
        name: String,
        inputStream: InputStream,
        expectedSizeBytes: Long,
        onBytesWritten: (Long) -> Unit
    ): UserspaceFsEntry = throwReadOnly()
    override fun rename(path: String, newName: String): Boolean = throwReadOnly()
    override fun delete(path: String): Boolean = throwReadOnly()

    private fun throwReadOnly(): Nothing =
        throw UnsupportedOperationException("NTFS Userspace driver is Safe Read-Only to prevent Windows NTFS journal corruption.")

    private fun resolveRecordNumber(norm: String): Long? {
        var currentRec = 5L // MFT record #5 is always NTFS root directory "/"
        if (norm == "/") return currentRec
        for (seg in norm.trim('/').split('/').filter { it.isNotEmpty() }) {
            val children = listChildrenOfRecord(currentRec, "/")
            val match = children.firstOrNull { it.name.equals(seg, ignoreCase = true) } ?: return null
            val childRecNum = findChildRecordNumber(currentRec, match.name) ?: return null
            currentRec = childRecNum
        }
        return currentRec
    }

    private fun findChildRecordNumber(parentRecNum: Long, targetName: String): Long? {
        val parentRec = readMftRecord(parentRecNum)
        parentRec?.indexRootChildren?.firstOrNull { it.second.equals(targetName, ignoreCase = true) }?.let {
            return it.first
        }
        val maxScan = estimateMftRecordCount().coerceAtMost(4096L)
        for (recIdx in 5L until maxScan) {
            val rec = readMftRecord(recIdx) ?: continue
            if (rec.parentRecordNumber == parentRecNum && rec.fileName.equals(targetName, ignoreCase = true)) {
                return rec.recordNumber
            }
        }
        return null
    }

    private fun listChildrenOfRecord(parentRecNum: Long, parentPath: String): List<UserspaceFsEntry> {
        val entriesByName = LinkedHashMap<String, UserspaceFsEntry>()
        val parentRec = readMftRecord(parentRecNum)

        parentRec?.indexRootChildren?.forEach { (childRecNum, childName) ->
            if (!childName.startsWith("$") && childName != ".") {
                val childRec = readMftRecord(childRecNum)
                if (childRec != null) {
                    entriesByName[childName.lowercase(Locale.ROOT)] = UserspaceFsEntry(
                        path = joinPath(parentPath, childName),
                        name = childName,
                        isDirectory = childRec.isDirectory,
                        sizeBytes = if (childRec.isDirectory) 0L else childRec.fileSize,
                        lastModifiedMs = childRec.lastModifiedMs,
                        isReadOnly = true
                    )
                }
            }
        }

        if (entriesByName.isEmpty()) {
            val maxScan = estimateMftRecordCount().coerceAtMost(4096L)
            for (recIdx in 5L until maxScan) {
                val rec = readMftRecord(recIdx) ?: continue
                if (rec.parentRecordNumber == parentRecNum && rec.fileName.isNotBlank() && !rec.fileName.startsWith("$")) {
                    entriesByName[rec.fileName.lowercase(Locale.ROOT)] = UserspaceFsEntry(
                        path = joinPath(parentPath, rec.fileName),
                        name = rec.fileName,
                        isDirectory = rec.isDirectory,
                        sizeBytes = if (rec.isDirectory) 0L else rec.fileSize,
                        lastModifiedMs = rec.lastModifiedMs,
                        isReadOnly = true
                    )
                }
            }
        }
        return entriesByName.values.toList()
    }

    private fun estimateMftRecordCount(): Long {
        val mft0 = readMftRecord(0L) ?: return 128L
        val mftSize = mft0.fileSize.coerceAtLeast(mftRecordSize.toLong() * 32L)
        return (mftSize / mftRecordSize).coerceAtLeast(32L)
    }

    private fun readMftRecord(recordNum: Long): NtfsMftRecord? {
        val offset = mftStartByte + recordNum * mftRecordSize.toLong()
        if (offset < 0L || offset + mftRecordSize > slice.totalBytes) return null
        val raw = runCatching { slice.readBytes(offset, mftRecordSize) }.getOrNull() ?: return null
        if (String(raw, 0, 4, Charsets.US_ASCII) != "FILE") return null
        applyUsaFixup(raw, bytesPerSector)

        val flags = readU16Le(raw, 22)
        val inUse = (flags and 0x0001) != 0
        if (!inUse) return null
        val isDir = (flags and 0x0002) != 0
        var attrOff = readU16Le(raw, 20)

        var bestName = ""
        var bestNamespace = -1
        var parentRef = -1L
        var fileSize = 0L
        var modifiedMs = 0L
        var residentData: ByteArray? = null
        var nonResidentRuns: List<NtfsDataRun> = emptyList()
        val indexChildren = mutableListOf<Pair<Long, String>>()

        while (attrOff in 24 until (mftRecordSize - 8)) {
            val attrType = readU32Le(raw, attrOff).toInt()
            if (attrType == -1 || attrType == 0) break
            val attrLen = readU32Le(raw, attrOff + 4).toInt()
            if (attrLen < 16 || attrOff + attrLen > mftRecordSize) break
            val nonResident = (raw[attrOff + 8].toInt() and 0xFF) != 0
            val nameLen = raw[attrOff + 9].toInt() and 0xFF

            when (attrType) {
                0x10 -> if (!nonResident) {
                    val valOff = attrOff + readU16Le(raw, attrOff + 20)
                    if (valOff + 16 <= attrOff + attrLen) {
                        modifiedMs = windowsFileTimeToEpochMs(readU64Le(raw, valOff + 8))
                    }
                }
                0x30 -> if (!nonResident) {
                    val valOff = attrOff + readU16Le(raw, attrOff + 20)
                    if (valOff + 66 <= attrOff + attrLen) {
                        val pRef = readU64Le(raw, valOff) and 0x0000FFFFFFFFFFFFL
                        val ns = raw[valOff + 65].toInt() and 0xFF
                        val fnLen = raw[valOff + 64].toInt() and 0xFF
                        if (valOff + 66 + fnLen * 2 <= attrOff + attrLen) {
                            val name = decodeUtf16Le(raw, valOff + 66, fnLen)
                            if (bestName.isEmpty() || (bestNamespace == 2 && ns != 2)) {
                                bestName = name
                                bestNamespace = ns
                                parentRef = pRef
                            }
                            if (fileSize == 0L) {
                                fileSize = readU64Le(raw, valOff + 48)
                            }
                        }
                    }
                }
                0x80 -> if (nameLen == 0) {
                    if (!nonResident) {
                        val valLen = readU32Le(raw, attrOff + 16).toInt()
                        val valOff = attrOff + readU16Le(raw, attrOff + 20)
                        if (valLen >= 0 && valOff + valLen <= attrOff + attrLen) {
                            residentData = raw.copyOfRange(valOff, valOff + valLen)
                            fileSize = valLen.toLong()
                        }
                    } else {
                        val runsOff = attrOff + readU16Le(raw, attrOff + 32)
                        fileSize = readU64Le(raw, attrOff + 48)
                        nonResidentRuns = decodeNtfsDataRuns(raw, runsOff, attrOff + attrLen)
                    }
                }
                0x90 -> if (!nonResident) {
                    val valOff = attrOff + readU16Le(raw, attrOff + 20)
                    val valLen = readU32Le(raw, attrOff + 16).toInt()
                    if (valLen >= 32 && valOff + valLen <= attrOff + attrLen) {
                        val nodeStart = valOff + 16
                        val firstEntryRel = readU32Le(raw, nodeStart).toInt()
                        var entryPos = nodeStart + firstEntryRel
                        val endPos = valOff + valLen
                        while (entryPos + 16 <= endPos) {
                            val entryRef = readU64Le(raw, entryPos) and 0x0000FFFFFFFFFFFFL
                            val entryLen = readU16Le(raw, entryPos + 8)
                            val keyLen = readU16Le(raw, entryPos + 10)
                            val entryFlags = readU32Le(raw, entryPos + 12).toInt()
                            if ((entryFlags and 0x02) != 0) break
                            if (entryLen < 16 || entryPos + entryLen > endPos) break
                            if (keyLen >= 66 && entryPos + 16 + keyLen <= endPos) {
                                val fnOff = entryPos + 16
                                val ns = raw[fnOff + 65].toInt() and 0xFF
                                val fnLen = raw[fnOff + 64].toInt() and 0xFF
                                if (ns != 2 && fnOff + 66 + fnLen * 2 <= endPos) {
                                    indexChildren.add(entryRef to decodeUtf16Le(raw, fnOff + 66, fnLen))
                                }
                            }
                            entryPos += entryLen
                        }
                    }
                }
            }
            attrOff += attrLen
        }

        return NtfsMftRecord(
            recordNumber = recordNum,
            isDirectory = isDir,
            fileName = bestName,
            parentRecordNumber = parentRef,
            fileSize = fileSize,
            lastModifiedMs = modifiedMs,
            residentData = residentData,
            nonResidentRuns = nonResidentRuns,
            indexRootChildren = indexChildren
        )
    }

    private fun estimateFreeBytesFromBitmap(): Long {
        val totalClusters = totalBytes / clusterSizeBytes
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
        internal fun mount(slice: PartitionBlockSlice): NtfsReadOnlyFileSystem {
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
            val mftRecordSize = if (mftRecRaw < 0) 1 shl (-mftRecRaw) else mftRecRaw * clusterSize
            val totalBytes = (totalSectors * bytesPerSector).coerceAtMost(slice.totalBytes)
            val mftStartByte = mftCluster * clusterSize

            var label = "NTFS USB"
            var isDirty = false
            val volOff = mftStartByte + 3L * mftRecordSize.toLong()
            if (volOff + mftRecordSize <= slice.totalBytes) {
                val volRec = runCatching { slice.readBytes(volOff, mftRecordSize) }.getOrNull()
                if (volRec != null && String(volRec, 0, 4, Charsets.US_ASCII) == "FILE") {
                    applyUsaFixup(volRec, bytesPerSector)
                    var attrOff = readU16Le(volRec, 20)
                    while (attrOff in 24 until (mftRecordSize - 8)) {
                        val type = readU32Le(volRec, attrOff).toInt()
                        if (type == -1 || type == 0) break
                        val len = readU32Le(volRec, attrOff + 4).toInt()
                        if (len < 16 || attrOff + len > mftRecordSize) break
                        val nonRes = (volRec[attrOff + 8].toInt() and 0xFF) != 0
                        if (!nonRes && type == 0x60) {
                            val valLen = readU32Le(volRec, attrOff + 16).toInt()
                            val valOff = attrOff + readU16Le(volRec, attrOff + 20)
                            if (valLen >= 2 && valOff + valLen <= attrOff + len) {
                                label = decodeUtf16Le(volRec, valOff, valLen / 2).trim().ifBlank { "NTFS USB" }
                            }
                        } else if (!nonRes && type == 0x70) {
                            val valOff = attrOff + readU16Le(volRec, attrOff + 20)
                            if (valOff + 12 <= attrOff + len) {
                                val volFlags = readU16Le(volRec, valOff + 10)
                                isDirty = (volFlags and 0x0001) != 0
                            }
                        }
                        attrOff += len
                    }
                }
            }

            val tempFs = NtfsReadOnlyFileSystem(
                slice = slice,
                bytesPerSector = bytesPerSector,
                clusterSizeBytes = clusterSize,
                totalBytes = totalBytes,
                mftStartByte = mftStartByte,
                mftRecordSize = mftRecordSize,
                label = label,
                isDirtyVolume = isDirty,
                freeBytesCached = 0L
            )
            val freeBytes = tempFs.estimateFreeBytesFromBitmap()
            return NtfsReadOnlyFileSystem(
                slice = slice,
                bytesPerSector = bytesPerSector,
                clusterSizeBytes = clusterSize,
                totalBytes = totalBytes,
                mftStartByte = mftStartByte,
                mftRecordSize = mftRecordSize,
                label = label,
                isDirtyVolume = isDirty,
                freeBytesCached = freeBytes
            )
        }

        private fun applyUsaFixup(record: ByteArray, sectorSize: Int) {
            val usaOff = readU16Le(record, 4)
            val usaCount = readU16Le(record, 6)
            if (usaOff < 42 || usaCount < 2 || usaOff + usaCount * 2 > record.size) return
            val usnLo = record[usaOff]
            val usnHi = record[usaOff + 1]
            for (i in 1 until usaCount) {
                val secEnd = i * sectorSize - 2
                if (secEnd + 1 >= record.size) break
                if (record[secEnd] == usnLo && record[secEnd + 1] == usnHi) {
                    record[secEnd] = record[usaOff + i * 2]
                    record[secEnd + 1] = record[usaOff + i * 2 + 1]
                }
            }
        }

        private fun decodeNtfsDataRuns(raw: ByteArray, startOff: Int, endOff: Int): List<NtfsDataRun> {
            val runs = mutableListOf<NtfsDataRun>()
            var pos = startOff
            var prevLcn = 0L
            while (pos < endOff) {
                val header = raw[pos].toInt() and 0xFF
                if (header == 0) break
                val lenBytes = header and 0x0F
                val offBytes = (header ushr 4) and 0x0F
                pos++
                if (lenBytes == 0 || pos + lenBytes + offBytes > endOff) break
                var runLen = 0L
                for (i in 0 until lenBytes) {
                    runLen = runLen or ((raw[pos + i].toLong() and 0xFFL) shl (i * 8))
                }
                pos += lenBytes
                if (offBytes == 0) {
                    runs.add(NtfsDataRun(-1L, runLen))
                } else {
                    var delta = 0L
                    for (i in 0 until offBytes) {
                        delta = delta or ((raw[pos + i].toLong() and 0xFFL) shl (i * 8))
                    }
                    val signBit = 1L shl (offBytes * 8 - 1)
                    if ((delta and signBit) != 0L) {
                        delta = delta or (-1L shl (offBytes * 8))
                    }
                    prevLcn += delta
                    runs.add(NtfsDataRun(prevLcn, runLen))
                    pos += offBytes
                }
            }
            return runs
        }

        private fun windowsFileTimeToEpochMs(fileTime: Long): Long {
            if (fileTime <= 116444736000000000L) return 0L
            return (fileTime - 116444736000000000L) / 10_000L
        }
    }
}

private class NtfsRunsInputStream(
    private val slice: PartitionBlockSlice,
    private val runs: List<NtfsReadOnlyFileSystem.NtfsDataRun>,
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

package com.example.data.usb

import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Pure-Kotlin NTFS 3.x binary codec for MFT `FILE` records, `INDX` B-tree blocks,
 * Update Sequence Array (USA) fixups, signed-delta data runs, `$FILE_NAME` keys,
 * and Windows FILETIME timestamps.
 */
internal object NtfsBinaryCodec {

    const val ATTR_STANDARD_INFO = 0x10
    const val ATTR_FILE_NAME = 0x30
    const val ATTR_VOLUME_NAME = 0x60
    const val ATTR_VOLUME_INFO = 0x70
    const val ATTR_DATA = 0x80
    const val ATTR_INDEX_ROOT = 0x90
    const val ATTR_INDEX_ALLOCATION = 0xA0
    const val ATTR_BITMAP = 0xB0

    const val MFT_FLAG_IN_USE = 0x0001
    const val MFT_FLAG_DIRECTORY = 0x0002

    const val INDEX_ENTRY_SUBNODE = 0x01
    const val INDEX_ENTRY_LAST = 0x02

    const val INDEX_NODE_LARGE = 0x01

    const val FILE_ATTR_ARCHIVE = 0x00000020L
    const val FILE_ATTR_DIRECTORY = 0x10000000L

    const val VOLUME_FLAG_DIRTY = 0x0001
    const val VOLUME_FLAG_RESIZE_LOG_FILE = 0x0002

    private const val FILETIME_EPOCH_DIFF = 116444736000000000L
    const val I30_NAME = "\$I30"

    data class NtfsDataRun(val lcn: Long, val clusterCount: Long)

    data class RawAttribute(
        val type: Int,
        val name: String,
        val nonResident: Boolean,
        val rawBytes: ByteArray
    )

    data class IndexEntryRecord(
        val recordNumber: Long,
        val sequenceNumber: Int,
        val fileNameBody: ByteArray,
        val fileName: String,
        val namespace: Int
    )

    fun align8(value: Int): Int = (value + 7) and 7.inv()

    fun makeFileRef(recordNumber: Long, sequenceNumber: Int): Long =
        (recordNumber and 0x0000FFFFFFFFFFFFL) or ((sequenceNumber.toLong() and 0xFFFFL) shl 48)

    fun extractRecordNumber(fileRef: Long): Long = fileRef and 0x0000FFFFFFFFFFFFL

    fun extractSequenceNumber(fileRef: Long): Int = ((fileRef ushr 48) and 0xFFFFL).toInt()

    fun windowsFileTimeToEpochMs(fileTime: Long): Long {
        if (fileTime <= FILETIME_EPOCH_DIFF) return 0L
        return (fileTime - FILETIME_EPOCH_DIFF) / 10_000L
    }

    fun epochMsToWindowsFileTime(epochMs: Long): Long {
        val safeMs = epochMs.coerceAtLeast(0L)
        return safeMs * 10_000L + FILETIME_EPOCH_DIFF
    }

    fun writeU64Le(bytes: ByteArray, offset: Int, value: Long) {
        writeU32Le(bytes, offset, value and 0xFFFFFFFFL)
        writeU32Le(bytes, offset + 4, (value ushr 32) and 0xFFFFFFFFL)
    }

    fun encodeUtf16Le(text: String): ByteArray {
        val out = ByteArray(text.length * 2)
        for (i in text.indices) {
            writeU16Le(out, i * 2, text[i].code)
        }
        return out
    }

    /**
     * NTFS `$UpCase` case-insensitive UTF-16LE filename collation order used in `$I30` B-trees.
     */
    fun compareNtfsNames(a: String, b: String): Int {
        val minLen = minOf(a.length, b.length)
        for (i in 0 until minLen) {
            val ca = a[i].uppercaseChar().code
            val cb = b[i].uppercaseChar().code
            if (ca != cb) return ca - cb
        }
        return a.length - b.length
    }

    fun applyUsaFixup(record: ByteArray, sectorSize: Int) {
        if (record.size < 48 || sectorSize <= 0) return
        val usaOff = readU16Le(record, 4)
        val usaCount = readU16Le(record, 6)
        if (usaOff < 36 || usaCount < 2 || usaOff + usaCount * 2 > record.size) return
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

    fun stampUsaFixup(record: ByteArray, sectorSize: Int, previousUsn: Int = 0) {
        if (record.size < 48 || sectorSize <= 0) return
        val usaOff = readU16Le(record, 4)
        val usaCount = readU16Le(record, 6)
        if (usaOff < 36 || usaCount < 2 || usaOff + usaCount * 2 > record.size) return
        var nextUsn = (previousUsn + 1) and 0xFFFF
        if (nextUsn == 0 || nextUsn == 0xFFFF) nextUsn = 1
        writeU16Le(record, usaOff, nextUsn)
        val usnLo = record[usaOff]
        val usnHi = record[usaOff + 1]
        for (i in 1 until usaCount) {
            val secEnd = i * sectorSize - 2
            if (secEnd + 1 >= record.size) break
            record[usaOff + i * 2] = record[secEnd]
            record[usaOff + i * 2 + 1] = record[secEnd + 1]
            record[secEnd] = usnLo
            record[secEnd + 1] = usnHi
        }
    }

    fun decodeDataRuns(raw: ByteArray, startOff: Int, endOff: Int): List<NtfsDataRun> {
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

    fun encodeDataRuns(runs: List<NtfsDataRun>): ByteArray {
        val out = ByteArrayOutputStream()
        var prevLcn = 0L
        for (run in runs) {
            if (run.clusterCount <= 0L) continue
            val lenBytes = encodeUnsignedMinimal(run.clusterCount)
            if (run.lcn < 0L) {
                out.write(lenBytes.size and 0x0F)
                out.write(lenBytes)
            } else {
                val delta = run.lcn - prevLcn
                prevLcn = run.lcn
                val offBytes = encodeSignedMinimal(delta)
                out.write(((offBytes.size and 0x0F) shl 4) or (lenBytes.size and 0x0F))
                out.write(lenBytes)
                out.write(offBytes)
            }
        }
        out.write(0)
        return out.toByteArray()
    }

    private fun encodeUnsignedMinimal(value: Long): ByteArray {
        var v = value
        val tmp = ByteArray(8)
        var count = 0
        do {
            tmp[count++] = (v and 0xFFL).toByte()
            v = v ushr 8
        } while (v != 0L && count < 8)
        return tmp.copyOf(count)
    }

    private fun encodeSignedMinimal(value: Long): ByteArray {
        if (value == 0L) return byteArrayOf(0)
        val tmp = ByteArray(8)
        var v = value
        var count = 0
        while (count < 8) {
            val byteVal = (v and 0xFFL).toInt()
            tmp[count++] = byteVal.toByte()
            val shifted = v shr 8
            val signBitSet = (byteVal and 0x80) != 0
            if (shifted == 0L && !signBitSet) break
            if (shifted == -1L && signBitSet) break
            v = shifted
        }
        return tmp.copyOf(count)
    }

    fun coalesceRuns(runs: List<NtfsDataRun>): List<NtfsDataRun> {
        if (runs.size <= 1) return runs.filter { it.clusterCount > 0L }
        val result = mutableListOf<NtfsDataRun>()
        for (run in runs) {
            if (run.clusterCount <= 0L) continue
            val last = result.lastOrNull()
            if (last != null && last.lcn >= 0L && run.lcn >= 0L && last.lcn + last.clusterCount == run.lcn) {
                result[result.lastIndex] = last.copy(clusterCount = last.clusterCount + run.clusterCount)
            } else if (last != null && last.lcn < 0L && run.lcn < 0L) {
                result[result.lastIndex] = last.copy(clusterCount = last.clusterCount + run.clusterCount)
            } else {
                result.add(run)
            }
        }
        return result
    }

    fun buildStandardInfoBody(nowEpochMs: Long, isDirectory: Boolean): ByteArray {
        val ft = epochMsToWindowsFileTime(nowEpochMs)
        val body = ByteArray(48)
        writeU64Le(body, 0, ft)
        writeU64Le(body, 8, ft)
        writeU64Le(body, 16, ft)
        writeU64Le(body, 24, ft)
        writeU32Le(body, 32, if (isDirectory) 0L else FILE_ATTR_ARCHIVE)
        return body
    }

    fun buildFileNameBody(
        parentRecordNum: Long,
        parentSequenceNum: Int,
        name: String,
        isDirectory: Boolean,
        allocatedSize: Long,
        realSize: Long,
        nowEpochMs: Long,
        namespace: Int = 0x03
    ): ByteArray {
        val ft = epochMsToWindowsFileTime(nowEpochMs)
        val nameBytes = encodeUtf16Le(name)
        val body = ByteArray(66 + nameBytes.size)
        writeU64Le(body, 0, makeFileRef(parentRecordNum, parentSequenceNum.coerceAtLeast(1)))
        writeU64Le(body, 8, ft)
        writeU64Le(body, 16, ft)
        writeU64Le(body, 24, ft)
        writeU64Le(body, 32, ft)
        writeU64Le(body, 40, if (isDirectory) 0L else allocatedSize)
        writeU64Le(body, 48, if (isDirectory) 0L else realSize)
        writeU32Le(body, 56, if (isDirectory) FILE_ATTR_DIRECTORY else FILE_ATTR_ARCHIVE)
        writeU32Le(body, 60, 0L)
        body[64] = name.length.coerceAtMost(255).toByte()
        body[65] = namespace.toByte()
        System.arraycopy(nameBytes, 0, body, 66, nameBytes.size)
        return body
    }

    fun buildResidentAttribute(
        type: Int,
        body: ByteArray,
        name: String = "",
        attrId: Int = 0,
        indexedFlag: Int = if (type == ATTR_FILE_NAME) 1 else 0
    ): ByteArray {
        val nameBytes = encodeUtf16Le(name)
        val nameOff = 24
        val valOff = align8(nameOff + nameBytes.size)
        val totalLen = align8(valOff + body.size)
        val out = ByteArray(totalLen)
        writeU32Le(out, 0, type.toLong())
        writeU32Le(out, 4, totalLen.toLong())
        out[8] = 0
        out[9] = name.length.toByte()
        writeU16Le(out, 10, if (name.isEmpty()) 0 else nameOff)
        writeU16Le(out, 12, 0)
        writeU16Le(out, 14, attrId)
        writeU32Le(out, 16, body.size.toLong())
        writeU16Le(out, 20, valOff)
        out[22] = indexedFlag.toByte()
        out[23] = 0
        if (nameBytes.isNotEmpty()) {
            System.arraycopy(nameBytes, 0, out, nameOff, nameBytes.size)
        }
        System.arraycopy(body, 0, out, valOff, body.size)
        return out
    }

    fun buildNonResidentAttribute(
        type: Int,
        runs: List<NtfsDataRun>,
        clusterSizeBytes: Int,
        realSize: Long,
        initializedSize: Long = realSize,
        name: String = "",
        attrId: Int = 0
    ): ByteArray {
        val coalesced = coalesceRuns(runs)
        val totalClusters = coalesced.sumOf { it.clusterCount }
        val allocSize = totalClusters * clusterSizeBytes.toLong()
        val encodedRuns = encodeDataRuns(coalesced)
        val nameBytes = encodeUtf16Le(name)
        val nameOff = 64
        val runsOff = align8(nameOff + nameBytes.size)
        val totalLen = align8(runsOff + encodedRuns.size)
        val out = ByteArray(totalLen)
        writeU32Le(out, 0, type.toLong())
        writeU32Le(out, 4, totalLen.toLong())
        out[8] = 1
        out[9] = name.length.toByte()
        writeU16Le(out, 10, if (name.isEmpty()) 0 else nameOff)
        writeU16Le(out, 12, 0)
        writeU16Le(out, 14, attrId)
        writeU64Le(out, 16, 0L) // lowest VCN
        writeU64Le(out, 24, if (totalClusters > 0L) totalClusters - 1L else -1L) // highest VCN
        writeU16Le(out, 32, runsOff)
        writeU16Le(out, 34, 0) // compression unit
        writeU32Le(out, 36, 0L)
        writeU64Le(out, 40, allocSize)
        writeU64Le(out, 48, realSize)
        writeU64Le(out, 56, initializedSize)
        if (nameBytes.isNotEmpty()) {
            System.arraycopy(nameBytes, 0, out, nameOff, nameBytes.size)
        }
        System.arraycopy(encodedRuns, 0, out, runsOff, encodedRuns.size)
        return out
    }

    fun buildIndexEntryBytes(entry: IndexEntryRecord, subNodeVcn: Long? = null): ByteArray {
        val keyLen = entry.fileNameBody.size
        val baseLen = align8(16 + keyLen)
        val totalLen = if (subNodeVcn != null) baseLen + 8 else baseLen
        val out = ByteArray(totalLen)
        writeU64Le(out, 0, makeFileRef(entry.recordNumber, entry.sequenceNumber.coerceAtLeast(1)))
        writeU16Le(out, 8, totalLen)
        writeU16Le(out, 10, keyLen)
        writeU32Le(out, 12, if (subNodeVcn != null) INDEX_ENTRY_SUBNODE.toLong() else 0L)
        System.arraycopy(entry.fileNameBody, 0, out, 16, keyLen)
        if (subNodeVcn != null) {
            writeU64Le(out, totalLen - 8, subNodeVcn)
        }
        return out
    }

    fun buildTerminalIndexEntry(subNodeVcn: Long? = null): ByteArray {
        val totalLen = if (subNodeVcn != null) 24 else 16
        val out = ByteArray(totalLen)
        writeU64Le(out, 0, 0L)
        writeU16Le(out, 8, totalLen)
        writeU16Le(out, 10, 0)
        val flags = INDEX_ENTRY_LAST or (if (subNodeVcn != null) INDEX_ENTRY_SUBNODE else 0)
        writeU32Le(out, 12, flags.toLong())
        if (subNodeVcn != null) {
            writeU64Le(out, totalLen - 8, subNodeVcn)
        }
        return out
    }

    fun buildIndexRootBody(
        entriesBytes: List<ByteArray>,
        isLargeIndex: Boolean,
        indexBlockSize: Int,
        clusterSizeBytes: Int
    ): ByteArray {
        val entriesTotal = entriesBytes.sumOf { it.size }
        val nodeUsed = 16 + entriesTotal
        val body = ByteArray(16 + nodeUsed)
        // INDEX_ROOT header (16 bytes)
        writeU32Le(body, 0, ATTR_FILE_NAME.toLong())
        writeU32Le(body, 4, 1L) // FILE_NAME collation
        writeU32Le(body, 8, indexBlockSize.toLong())
        val clusPerBlock = if (indexBlockSize >= clusterSizeBytes) {
            (indexBlockSize / clusterSizeBytes).coerceAtLeast(1)
        } else {
            var shift = 0
            var s = indexBlockSize
            while (s > 1) { s = s ushr 1; shift++ }
            -shift
        }
        body[12] = clusPerBlock.toByte()
        // INDEX_NODE header (16 bytes at offset 16)
        writeU32Le(body, 16, 16L) // first entry offset from nodeStart
        writeU32Le(body, 20, nodeUsed.toLong())
        writeU32Le(body, 24, nodeUsed.toLong())
        writeU32Le(body, 28, if (isLargeIndex) INDEX_NODE_LARGE.toLong() else 0L)
        var pos = 32
        for (e in entriesBytes) {
            System.arraycopy(e, 0, body, pos, e.size)
            pos += e.size
        }
        return body
    }

    fun buildIndxBlock(
        thisVcn: Long,
        entriesBytes: List<ByteArray>,
        hasSubNodes: Boolean,
        indexBlockSize: Int,
        bytesPerSector: Int
    ): ByteArray {
        val block = ByteArray(indexBlockSize)
        "INDX".toByteArray(Charsets.US_ASCII).copyInto(block, 0)
        val usaOff = 40
        val usaCount = 1 + (indexBlockSize / bytesPerSector)
        writeU16Le(block, 4, usaOff)
        writeU16Le(block, 6, usaCount)
        writeU64Le(block, 8, 0L)
        writeU64Le(block, 16, thisVcn)

        val entriesAbsStart = align8(usaOff + usaCount * 2)
        val firstEntryRel = entriesAbsStart - 24
        val entriesLen = entriesBytes.sumOf { it.size }
        if (entriesAbsStart + entriesLen > indexBlockSize) {
            throw IOException("NTFS INDX block overflow (${entriesAbsStart + entriesLen} > $indexBlockSize).")
        }
        writeU32Le(block, 24, firstEntryRel.toLong())
        writeU32Le(block, 28, (firstEntryRel + entriesLen).toLong())
        writeU32Le(block, 32, (indexBlockSize - 24).toLong())
        writeU32Le(block, 36, if (hasSubNodes) INDEX_NODE_LARGE.toLong() else 0L)

        var pos = entriesAbsStart
        for (e in entriesBytes) {
            System.arraycopy(e, 0, block, pos, e.size)
            pos += e.size
        }
        stampUsaFixup(block, bytesPerSector, previousUsn = 0)
        return block
    }

    fun buildMftRecord(
        recordNumber: Long,
        sequenceNumber: Int,
        flags: Int,
        attributes: List<ByteArray>,
        mftRecordSize: Int,
        bytesPerSector: Int,
        previousUsn: Int = 0
    ): ByteArray {
        val rec = ByteArray(mftRecordSize)
        "FILE".toByteArray(Charsets.US_ASCII).copyInto(rec, 0)
        val usaOff = 48
        val usaCount = 1 + (mftRecordSize / bytesPerSector)
        val firstAttrOff = align8(usaOff + usaCount * 2)

        writeU16Le(rec, 4, usaOff)
        writeU16Le(rec, 6, usaCount)
        writeU64Le(rec, 8, 0L)
        writeU16Le(rec, 16, sequenceNumber.coerceAtLeast(1))
        writeU16Le(rec, 18, 1) // hard link count
        writeU16Le(rec, 20, firstAttrOff)
        writeU16Le(rec, 22, flags)
        writeU32Le(rec, 28, mftRecordSize.toLong())
        writeU64Le(rec, 32, 0L)
        writeU32Le(rec, 44, recordNumber and 0xFFFFFFFFL)

        // Sort attributes by ascending attribute type (required by NTFS specification)
        val sortedAttrs = attributes.sortedBy { readU32Le(it, 0) }
        var pos = firstAttrOff
        var attrId = 0
        for (attr in sortedAttrs) {
            val copy = attr.copyOf()
            writeU16Le(copy, 14, attrId++)
            if (pos + copy.size + 8 > mftRecordSize) {
                throw IOException("NTFS MFT record #$recordNumber attribute overflow (${pos + copy.size + 8} > $mftRecordSize).")
            }
            System.arraycopy(copy, 0, rec, pos, copy.size)
            pos += copy.size
        }
        // End marker 0xFFFFFFFF + 8-byte aligned bytesUsed
        writeU32Le(rec, pos, 0xFFFFFFFFL)
        val usedBytes = align8(pos + 4).coerceAtMost(mftRecordSize)
        writeU32Le(rec, 24, usedBytes.toLong())
        writeU16Le(rec, 40, attrId)

        stampUsaFixup(rec, bytesPerSector, previousUsn)
        return rec
    }

    fun parseRawAttributes(rawRecord: ByteArray, mftRecordSize: Int): List<RawAttribute> {
        val result = mutableListOf<RawAttribute>()
        var off = readU16Le(rawRecord, 20)
        while (off in 24 until (mftRecordSize - 8)) {
            val type = readU32Le(rawRecord, off).toInt()
            if (type == -1 || type == 0) break
            val len = readU32Le(rawRecord, off + 4).toInt()
            if (len < 16 || off + len > mftRecordSize) break
            val nonRes = (rawRecord[off + 8].toInt() and 0xFF) != 0
            val nameLen = rawRecord[off + 9].toInt() and 0xFF
            val nameOff = readU16Le(rawRecord, off + 10)
            val attrName = if (nameLen > 0 && nameOff + nameLen * 2 <= len) {
                decodeUtf16Le(rawRecord, off + nameOff, nameLen)
            } else ""
            result.add(
                RawAttribute(
                    type = type,
                    name = attrName,
                    nonResident = nonRes,
                    rawBytes = rawRecord.copyOfRange(off, off + len)
                )
            )
            off += len
        }
        return result
    }

    fun parseIndexNodeEntries(
        buffer: ByteArray,
        nodeStart: Int,
        nodeLimit: Int,
        outEntries: MutableList<IndexEntryRecord>
    ) {
        if (nodeStart + 16 > nodeLimit) return
        val firstEntryRel = readU32Le(buffer, nodeStart).toInt()
        var pos = nodeStart + firstEntryRel
        while (pos + 16 <= nodeLimit) {
            val fileRef = readU64Le(buffer, pos)
            val entryLen = readU16Le(buffer, pos + 8)
            val keyLen = readU16Le(buffer, pos + 10)
            val flags = readU32Le(buffer, pos + 12).toInt()
            if ((flags and INDEX_ENTRY_LAST) != 0) break
            if (entryLen < 16 || pos + entryLen > nodeLimit) break
            if (keyLen >= 66 && pos + 16 + keyLen <= nodeLimit) {
                val fnOff = pos + 16
                val fnLen = buffer[fnOff + 64].toInt() and 0xFF
                val ns = buffer[fnOff + 65].toInt() and 0xFF
                if (fnOff + 66 + fnLen * 2 <= nodeLimit) {
                    val name = decodeUtf16Le(buffer, fnOff + 66, fnLen)
                    outEntries.add(
                        IndexEntryRecord(
                            recordNumber = extractRecordNumber(fileRef),
                            sequenceNumber = extractSequenceNumber(fileRef),
                            fileNameBody = buffer.copyOfRange(fnOff, fnOff + keyLen),
                            fileName = name,
                            namespace = ns
                        )
                    )
                }
            }
            pos += entryLen
        }
    }
}

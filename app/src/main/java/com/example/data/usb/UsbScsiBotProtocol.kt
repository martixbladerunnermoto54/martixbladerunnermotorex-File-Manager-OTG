package com.example.data.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-Kotlin USB Mass Storage Bulk-Only Transport (BOT 1.0) + SCSI Transparent Command Set
 * protocol layer. Contains pure-JVM framing/CDB builders and an Android `UsbDeviceConnection`
 * block session with a bounded 64 KiB LRU sector cache.
 */
object UsbScsiBotProtocol {

    const val CBW_SIZE = 31
    const val CSW_SIZE = 13
    const val CBW_SIGNATURE = 0x43425355 // "USBC" little-endian
    const val CSW_SIGNATURE = 0x53425355 // "USBS" little-endian

    const val DIR_OUT: Byte = 0x00
    const val DIR_IN: Byte = 0x80.toByte()

    const val CSW_STATUS_PASSED = 0x00
    const val CSW_STATUS_FAILED = 0x01
    const val CSW_STATUS_PHASE_ERROR = 0x02

    const val USB_SUBCLASS_SCSI_TRANSPARENT = 0x06
    const val USB_PROTOCOL_BULK_ONLY = 0x50

    const val DEFAULT_TIMEOUT_MS = 8_000
    const val MAX_BLOCKS_PER_TRANSFER = 128 // 64 KiB for 512-byte sectors

    // USB Mass Storage class-specific control requests
    const val REQ_BULK_ONLY_MASS_STORAGE_RESET = 0xFF
    const val REQ_GET_MAX_LUN = 0xFE

    // Standard USB control requests for BOT 1.0 Section 6.7 stall recovery
    const val USB_REQ_TYPE_ENDPOINT_OUT = 0x02
    const val USB_REQ_TYPE_CLASS_INTERFACE_OUT = 0x21
    const val USB_REQ_CLEAR_FEATURE = 0x01
    const val USB_FEATURE_ENDPOINT_HALT = 0x00

    data class CommandBlockWrapper(
        val tag: Int,
        val dataTransferLength: Int,
        val directionFlags: Byte,
        val lun: Byte = 0,
        val commandBlock: ByteArray
    ) {
        fun toByteArray(): ByteArray {
            require(commandBlock.size in 1..16) { "SCSI CDB length must be 1..16 bytes" }
            val buf = ByteBuffer.allocate(CBW_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(CBW_SIGNATURE)
            buf.putInt(tag)
            buf.putInt(dataTransferLength)
            buf.put(directionFlags)
            buf.put((lun.toInt() and 0x0F).toByte())
            buf.put(commandBlock.size.toByte())
            buf.put(commandBlock)
            while (buf.hasRemaining()) buf.put(0)
            return buf.array()
        }
    }

    data class CommandStatusWrapper(
        val signature: Int,
        val tag: Int,
        val dataResidue: Int,
        val status: Int
    ) {
        val isSuccess: Boolean get() = signature == CSW_SIGNATURE && status == CSW_STATUS_PASSED
        val isPhaseError: Boolean get() = status == CSW_STATUS_PHASE_ERROR
    }

    fun parseCsw(bytes: ByteArray, expectedTag: Int): Result<CommandStatusWrapper> {
        if (bytes.size < CSW_SIZE) {
            return Result.failure(IOException("Truncated USB CSW (${bytes.size} bytes, expected $CSW_SIZE)."))
        }
        val buf = ByteBuffer.wrap(bytes, 0, CSW_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val sig = buf.int
        val tag = buf.int
        val residue = buf.int
        val status = buf.get().toInt() and 0xFF
        if (sig != CSW_SIGNATURE) {
            return Result.failure(IOException("Invalid USB CSW signature: 0x${sig.toUInt().toString(16)}"))
        }
        if (tag != expectedTag) {
            return Result.failure(IOException("USB CSW tag mismatch (expected $expectedTag, got $tag)."))
        }
        return Result.success(CommandStatusWrapper(sig, tag, residue, status))
    }

    /**
     * Validates a parsed USB BOT CSW for command completion.
     * Variable-length queries (`INQUIRY`, `REQUEST SENSE`) may legitimately report nonzero
     * `dataResidue`, so callers pass [requireZeroResidue] = `false` for those and `true`
     * for fixed-length block I/O (`READ 10/16`, `WRITE 10/16`, `READ CAPACITY 10/16`).
     */
    fun validateCswTransfer(csw: CommandStatusWrapper, requireZeroResidue: Boolean): Result<Unit> {
        if (csw.isPhaseError) {
            return Result.failure(
                IOException("USB SCSI phase error (status=${csw.status}, residue=${csw.dataResidue}).")
            )
        }
        if (!csw.isSuccess) {
            return Result.failure(
                IOException("USB SCSI command failed (CSW status=${csw.status}, residue=${csw.dataResidue}).")
            )
        }
        if (requireZeroResidue && csw.dataResidue != 0) {
            return Result.failure(
                IOException("USB SCSI incomplete transfer (CSW dataResidue=${csw.dataResidue}).")
            )
        }
        return Result.success(Unit)
    }

    data class ScsiInquiryInfo(
        val peripheralDeviceType: Int,
        val removableMedia: Boolean,
        val vendor: String,
        val product: String,
        val revision: String
    ) {
        val displayLabel: String
            get() = listOf(vendor, product).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "USB Mass Storage" }
    }

    data class ScsiCapacity(
        val totalSectors: Long,
        val sectorSizeBytes: Int
    ) {
        val totalBytes: Long get() = totalSectors * sectorSizeBytes.toLong()
    }

    data class ScsiSenseInfo(
        val senseKey: Int,
        val asc: Int,
        val ascq: Int
    ) {
        fun describe(): String {
            val keyName = when (senseKey) {
                0x00 -> "NO SENSE"
                0x01 -> "RECOVERED ERROR"
                0x02 -> "NOT READY"
                0x03 -> "MEDIUM ERROR"
                0x04 -> "HARDWARE ERROR"
                0x05 -> "ILLEGAL REQUEST"
                0x06 -> "UNIT ATTENTION"
                0x07 -> "DATA PROTECT (WRITE PROTECTED)"
                0x0B -> "ABORTED COMMAND"
                else -> "SENSE 0x${senseKey.toString(16)}"
            }
            return "$keyName (ASC=0x${asc.toString(16).padStart(2, '0')}, ASCQ=0x${ascq.toString(16).padStart(2, '0')})"
        }
    }

    // SCSI Transparent Command Builders (Big-Endian)

    fun buildTestUnitReady(): ByteArray = ByteArray(6) // opcode 0x00

    fun buildRequestSense(allocationLength: Int = 18): ByteArray = ByteArray(6).apply {
        this[0] = 0x03
        this[4] = (allocationLength and 0xFF).toByte()
    }

    fun buildInquiry(allocationLength: Int = 36): ByteArray = ByteArray(6).apply {
        this[0] = 0x12
        this[4] = (allocationLength and 0xFF).toByte()
    }

    fun buildReadCapacity10(): ByteArray = ByteArray(10).apply {
        this[0] = 0x25
    }

    fun buildReadCapacity16(): ByteArray = ByteArray(16).apply {
        this[0] = 0x9E.toByte()
        this[1] = 0x10 // SERVICE ACTION: READ CAPACITY (16)
        this[13] = 32  // Allocation length = 32 bytes
    }

    fun buildRead10(lba: Long, blockCount: Int): ByteArray {
        require(lba in 0L..0xFFFFFFFFL) { "LBA out of READ(10) range: $lba" }
        require(blockCount in 1..0xFFFF) { "Block count out of READ(10) range: $blockCount" }
        return ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
            put(0x28.toByte())
            put(0)
            putInt(lba.toInt())
            put(0)
            putShort(blockCount.toShort())
            put(0)
        }.array()
    }

    fun buildRead16(lba: Long, blockCount: Int): ByteArray {
        require(lba >= 0L) { "Negative LBA: $lba" }
        require(blockCount > 0) { "Invalid block count: $blockCount" }
        return ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
            put(0x88.toByte())
            put(0)
            putLong(lba)
            putInt(blockCount)
            put(0)
            put(0)
        }.array()
    }

    fun buildWrite10(lba: Long, blockCount: Int): ByteArray {
        require(lba in 0L..0xFFFFFFFFL) { "LBA out of WRITE(10) range: $lba" }
        require(blockCount in 1..0xFFFF) { "Block count out of WRITE(10) range: $blockCount" }
        return ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
            put(0x2A.toByte())
            put(0)
            putInt(lba.toInt())
            put(0)
            putShort(blockCount.toShort())
            put(0)
        }.array()
    }

    fun buildWrite16(lba: Long, blockCount: Int): ByteArray {
        require(lba >= 0L) { "Negative LBA: $lba" }
        require(blockCount > 0) { "Invalid block count: $blockCount" }
        return ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
            put(0x8A.toByte())
            put(0)
            putLong(lba)
            putInt(blockCount)
            put(0)
            put(0)
        }.array()
    }

    fun buildSynchronizeCache10(lba: Long = 0L, blockCount: Int = 0): ByteArray {
        return ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
            put(0x35.toByte())
            put(0)
            putInt(lba.toInt())
            put(0)
            putShort(blockCount.toShort())
            put(0)
        }.array()
    }

    fun parseInquiry(data: ByteArray): ScsiInquiryInfo {
        if (data.size < 36) {
            return ScsiInquiryInfo(0, true, "", "USB Storage", "")
        }
        val pdt = data[0].toInt() and 0x1F
        val removable = (data[1].toInt() and 0x80) != 0
        val vendor = String(data, 8, 8, Charsets.US_ASCII).trim()
        val product = String(data, 16, 16, Charsets.US_ASCII).trim()
        val rev = String(data, 32, 4, Charsets.US_ASCII).trim()
        return ScsiInquiryInfo(pdt, removable, vendor, product, rev)
    }

    fun parseReadCapacity10(data: ByteArray): Result<ScsiCapacity> {
        if (data.size < 8) {
            return Result.failure(IOException("Truncated READ CAPACITY (10) response."))
        }
        val buf = ByteBuffer.wrap(data, 0, 8).order(ByteOrder.BIG_ENDIAN)
        val lastLba = buf.int.toLong() and 0xFFFFFFFFL
        val blockSize = buf.int
        if (blockSize < 512 || blockSize > 65536 || (blockSize and (blockSize - 1)) != 0) {
            return Result.failure(IOException("Unsupported SCSI sector size: $blockSize bytes."))
        }
        val total = if (lastLba == 0xFFFFFFFFL) Long.MAX_VALUE else lastLba + 1L
        return Result.success(ScsiCapacity(totalSectors = total, sectorSizeBytes = blockSize))
    }

    fun parseReadCapacity16(data: ByteArray): Result<ScsiCapacity> {
        if (data.size < 12) {
            return Result.failure(IOException("Truncated READ CAPACITY (16) response."))
        }
        val buf = ByteBuffer.wrap(data, 0, 12).order(ByteOrder.BIG_ENDIAN)
        val lastLba = buf.long
        val blockSize = buf.int
        if (lastLba < 0L || blockSize < 512 || blockSize > 65536 || (blockSize and (blockSize - 1)) != 0) {
            return Result.failure(IOException("Invalid READ CAPACITY (16) geometry ($lastLba, $blockSize)."))
        }
        return Result.success(ScsiCapacity(totalSectors = lastLba + 1L, sectorSizeBytes = blockSize))
    }

    fun parseSense(data: ByteArray): ScsiSenseInfo {
        if (data.size < 14) return ScsiSenseInfo(0, 0, 0)
        val key = data[2].toInt() and 0x0F
        val asc = data[12].toInt() and 0xFF
        val ascq = data[13].toInt() and 0xFF
        return ScsiSenseInfo(key, asc, ascq)
    }
}

/**
 * Bounded sector LRU cache (default 64 KiB) to avoid redundant USB bulk reads for FAT/GPT/MFT
 * metadata sectors without exceeding low-RAM budgets.
 */
class BlockLruCache(
    private val maxBytes: Int = 65_536
) {
    private val map = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean {
            return currentBytes > maxBytes
        }
    }
    private var currentBytes = 0

    @Synchronized
    fun get(lba: Long): ByteArray? = map[lba]?.copyOf()

    @Synchronized
    fun put(lba: Long, sectorData: ByteArray) {
        if (sectorData.size > maxBytes) return
        val existing = map.remove(lba)
        if (existing != null) currentBytes -= existing.size
        map[lba] = sectorData.copyOf()
        currentBytes += sectorData.size
        val iter = map.entries.iterator()
        while (currentBytes > maxBytes && iter.hasNext()) {
            val evicted = iter.next()
            currentBytes -= evicted.value.size
            iter.remove()
        }
    }

    @Synchronized
    fun invalidate(lba: Long) {
        val removed = map.remove(lba)
        if (removed != null) currentBytes -= removed.size
    }

    @Synchronized
    fun clear() {
        map.clear()
        currentBytes = 0
    }

    @Synchronized
    fun cachedByteCount(): Int = currentBytes
}

/**
 * Pure-Kotlin Android USB Host BOT/SCSI block session backed by `UsbDeviceConnection`.
 */
class UsbBulkBlockSession private constructor(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkIn: UsbEndpoint,
    private val bulkOut: UsbEndpoint,
    override val sectorSizeBytes: Int,
    override val totalSectors: Long,
    override val vendorProductLabel: String,
    override val isReadOnly: Boolean,
    private val lun: Byte = 0
) : RawBlockSession {

    private val tagGen = AtomicInteger(1)
    private val closed = AtomicBoolean(false)
    private val cache = BlockLruCache(maxBytes = 65_536)
    private val ioLock = Any()

    override fun readSectors(lba: Long, sectorCount: Int, destination: ByteArray): Int {
        if (closed.get()) throw IOException("USB block session is closed.")
        if (sectorCount <= 0) return 0
        if (lba < 0L || lba + sectorCount > totalSectors) {
            throw IOException("Sector read out of bounds (lba=$lba, count=$sectorCount, total=$totalSectors).")
        }
        val requiredBytes = sectorCount * sectorSizeBytes
        require(destination.size >= requiredBytes) {
            "Destination buffer too small (${destination.size} < $requiredBytes)."
        }

        // Fast path for single cached metadata sector (MBR/GPT/BPB/FAT/MFT)
        if (sectorCount == 1) {
            val cached = cache.get(lba)
            if (cached != null && cached.size == sectorSizeBytes) {
                System.arraycopy(cached, 0, destination, 0, sectorSizeBytes)
                return sectorSizeBytes
            }
        }

        synchronized(ioLock) {
            var remaining = sectorCount
            var currentLba = lba
            var destOffset = 0
            while (remaining > 0) {
                val chunk = remaining.coerceAtMost(UsbScsiBotProtocol.MAX_BLOCKS_PER_TRANSFER)
                val chunkBytes = chunk * sectorSizeBytes
                val chunkBuf = ByteArray(chunkBytes)
                val cdb = if (currentLba + chunk > 0xFFFFFFFFL) {
                    UsbScsiBotProtocol.buildRead16(currentLba, chunk)
                } else {
                    UsbScsiBotProtocol.buildRead10(currentLba, chunk)
                }
                executeScsi(
                    connection = connection,
                    interfaceId = usbInterface.id,
                    bulkIn = bulkIn,
                    bulkOut = bulkOut,
                    cdb = cdb,
                    direction = UsbScsiBotProtocol.DIR_IN,
                    buffer = chunkBuf,
                    length = chunkBytes,
                    lun = lun,
                    tag = tagGen.getAndIncrement(),
                    rejectNonZeroResidue = true
                )
                System.arraycopy(chunkBuf, 0, destination, destOffset, chunkBytes)
                if (chunk == 1) {
                    cache.put(currentLba, chunkBuf)
                }
                currentLba += chunk
                remaining -= chunk
                destOffset += chunkBytes
            }
            return destOffset
        }
    }

    override fun writeSectors(lba: Long, sectorCount: Int, source: ByteArray): Int {
        if (closed.get()) throw IOException("USB block session is closed.")
        if (isReadOnly) throw IOException("USB block device is write-protected (read-only).")
        if (sectorCount <= 0) return 0
        if (lba < 0L || lba + sectorCount > totalSectors) {
            throw IOException("Sector write out of bounds (lba=$lba, count=$sectorCount, total=$totalSectors).")
        }
        val requiredBytes = sectorCount * sectorSizeBytes
        require(source.size >= requiredBytes) {
            "Source buffer too small (${source.size} < $requiredBytes)."
        }

        synchronized(ioLock) {
            var remaining = sectorCount
            var currentLba = lba
            var srcOffset = 0
            while (remaining > 0) {
                val chunk = remaining.coerceAtMost(UsbScsiBotProtocol.MAX_BLOCKS_PER_TRANSFER)
                val chunkBytes = chunk * sectorSizeBytes
                val chunkBuf = source.copyOfRange(srcOffset, srcOffset + chunkBytes)
                val cdb = if (currentLba + chunk > 0xFFFFFFFFL) {
                    UsbScsiBotProtocol.buildWrite16(currentLba, chunk)
                } else {
                    UsbScsiBotProtocol.buildWrite10(currentLba, chunk)
                }
                executeScsi(
                    connection = connection,
                    interfaceId = usbInterface.id,
                    bulkIn = bulkIn,
                    bulkOut = bulkOut,
                    cdb = cdb,
                    direction = UsbScsiBotProtocol.DIR_OUT,
                    buffer = chunkBuf,
                    length = chunkBytes,
                    lun = lun,
                    tag = tagGen.getAndIncrement(),
                    rejectNonZeroResidue = true
                )
                for (i in 0 until chunk) {
                    cache.invalidate(currentLba + i)
                }
                if (chunk == 1) {
                    cache.put(currentLba, chunkBuf)
                }
                currentLba += chunk
                remaining -= chunk
                srcOffset += chunkBytes
            }
            return srcOffset
        }
    }

    override fun syncCache(): Boolean {
        if (closed.get()) return false
        return synchronized(ioLock) {
            runCatching {
                executeScsi(
                    connection = connection,
                    interfaceId = usbInterface.id,
                    bulkIn = bulkIn,
                    bulkOut = bulkOut,
                    cdb = UsbScsiBotProtocol.buildSynchronizeCache10(),
                    direction = UsbScsiBotProtocol.DIR_OUT,
                    buffer = null,
                    length = 0,
                    lun = lun,
                    tag = tagGen.getAndIncrement(),
                    allowRetry = false
                )
                true
            }.getOrDefault(false)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(ioLock) {
            runCatching {
                executeScsi(
                    connection = connection,
                    interfaceId = usbInterface.id,
                    bulkIn = bulkIn,
                    bulkOut = bulkOut,
                    cdb = UsbScsiBotProtocol.buildSynchronizeCache10(),
                    direction = UsbScsiBotProtocol.DIR_OUT,
                    buffer = null,
                    length = 0,
                    lun = lun,
                    tag = tagGen.getAndIncrement(),
                    allowRetry = false
                )
            }
            cache.clear()
            runCatching { connection.releaseInterface(usbInterface) }
            runCatching { connection.close() }
        }
    }

    companion object {
        fun findBotInterface(device: UsbDevice): Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? {
            var fallbackCandidate: Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? = null
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (iface.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE &&
                    iface.interfaceProtocol == UsbScsiBotProtocol.USB_PROTOCOL_BULK_ONLY
                ) {
                    var epIn: UsbEndpoint? = null
                    var epOut: UsbEndpoint? = null
                    for (e in 0 until iface.endpointCount) {
                        val ep = iface.getEndpoint(e)
                        if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                            if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep
                            else epOut = ep
                        }
                    }
                    if (epIn != null && epOut != null) {
                        if (iface.interfaceSubclass == UsbScsiBotProtocol.USB_SUBCLASS_SCSI_TRANSPARENT) {
                            return Triple(iface, epIn, epOut)
                        }
                        if (fallbackCandidate == null &&
                            (iface.interfaceSubclass == 0x05 || iface.interfaceSubclass == 0x01)
                        ) {
                            fallbackCandidate = Triple(iface, epIn, epOut)
                        }
                    }
                }
            }
            return fallbackCandidate
        }

        fun open(device: UsbDevice, connection: UsbDeviceConnection): Result<UsbBulkBlockSession> {
            val found = findBotInterface(device)
                ?: return Result.failure(
                    UnsupportedOperationException(
                        "USB device does not expose a SCSI Bulk-Only Transport (MSC 0x08/0x06/0x50) interface."
                    )
                )
            val (iface, epIn, epOut) = found
            if (!connection.claimInterface(iface, true)) {
                return Result.failure(
                    IOException("Unable to claim USB Mass Storage interface (may be busy with Android OS mount).")
                )
            }
            // Dual UAS/BOT USB-C SSDs (Samsung T5/T7, SanDisk Extreme, NVMe enclosures) on Stock Android
            // may stay on the UAS alternate setting until setInterface explicitly activates BOT.
            runCatching { connection.setInterface(iface) }

            return runCatching {
                var tag = 1
                // Issue INQUIRY
                val inquiryBuf = ByteArray(36)
                val inquiryInfo = runCatching {
                    executeScsi(
                        connection = connection,
                        interfaceId = iface.id,
                        bulkIn = epIn,
                        bulkOut = epOut,
                        cdb = UsbScsiBotProtocol.buildInquiry(36),
                        direction = UsbScsiBotProtocol.DIR_IN,
                        buffer = inquiryBuf,
                        length = inquiryBuf.size,
                        lun = 0,
                        tag = tag++
                    )
                    UsbScsiBotProtocol.parseInquiry(inquiryBuf)
                }.getOrElse {
                    UsbScsiBotProtocol.ScsiInquiryInfo(0, true, "", device.productName ?: "USB Storage", "")
                }

                // Wait for TEST UNIT READY (USB SSDs & card readers often return UNIT ATTENTION / spin-up)
                var ready = false
                var writeProtected = false
                for (attempt in 0 until 8) {
                    val turResult = runCatching {
                        executeScsi(
                            connection = connection,
                            interfaceId = iface.id,
                            bulkIn = epIn,
                            bulkOut = epOut,
                            cdb = UsbScsiBotProtocol.buildTestUnitReady(),
                            direction = UsbScsiBotProtocol.DIR_OUT,
                            buffer = null,
                            length = 0,
                            lun = 0,
                            tag = tag++,
                            allowRetry = false
                        )
                    }
                    if (turResult.isSuccess) {
                        ready = true
                        break
                    }
                    val senseBuf = ByteArray(18)
                    val sense = runCatching {
                        executeScsi(
                            connection = connection,
                            interfaceId = iface.id,
                            bulkIn = epIn,
                            bulkOut = epOut,
                            cdb = UsbScsiBotProtocol.buildRequestSense(18),
                            direction = UsbScsiBotProtocol.DIR_IN,
                            buffer = senseBuf,
                            length = senseBuf.size,
                            lun = 0,
                            tag = tag++,
                            allowRetry = false
                        )
                        UsbScsiBotProtocol.parseSense(senseBuf)
                    }.getOrNull()
                    if (sense?.senseKey == 0x07) {
                        writeProtected = true
                    }
                    Thread.sleep(125L)
                }
                if (!ready) {
                    performBotResetRecovery(connection, iface.id, epIn, epOut)
                }

                // Query READ CAPACITY (10), falling back to READ CAPACITY (16) for >2 TiB drives
                val cap10Buf = ByteArray(8)
                executeScsi(
                    connection = connection,
                    interfaceId = iface.id,
                    bulkIn = epIn,
                    bulkOut = epOut,
                    cdb = UsbScsiBotProtocol.buildReadCapacity10(),
                    direction = UsbScsiBotProtocol.DIR_IN,
                    buffer = cap10Buf,
                    length = cap10Buf.size,
                    lun = 0,
                    tag = tag++,
                    rejectNonZeroResidue = true
                )
                var capacity = UsbScsiBotProtocol.parseReadCapacity10(cap10Buf).getOrThrow()
                if (capacity.totalSectors == Long.MAX_VALUE) {
                    val cap16Buf = ByteArray(32)
                    executeScsi(
                        connection = connection,
                        interfaceId = iface.id,
                        bulkIn = epIn,
                        bulkOut = epOut,
                        cdb = UsbScsiBotProtocol.buildReadCapacity16(),
                        direction = UsbScsiBotProtocol.DIR_IN,
                        buffer = cap16Buf,
                        length = cap16Buf.size,
                        lun = 0,
                        tag = tag++,
                        rejectNonZeroResidue = true
                    )
                    capacity = UsbScsiBotProtocol.parseReadCapacity16(cap16Buf).getOrThrow()
                }

                UsbBulkBlockSession(
                    connection = connection,
                    usbInterface = iface,
                    bulkIn = epIn,
                    bulkOut = epOut,
                    sectorSizeBytes = capacity.sectorSizeBytes,
                    totalSectors = capacity.totalSectors,
                    vendorProductLabel = inquiryInfo.displayLabel,
                    isReadOnly = writeProtected,
                    lun = 0
                )
            }.onFailure {
                runCatching { connection.releaseInterface(iface) }
            }
        }

        private fun clearEndpointHalt(connection: UsbDeviceConnection, endpoint: UsbEndpoint) {
            runCatching {
                connection.controlTransfer(
                    UsbScsiBotProtocol.USB_REQ_TYPE_ENDPOINT_OUT,
                    UsbScsiBotProtocol.USB_REQ_CLEAR_FEATURE,
                    UsbScsiBotProtocol.USB_FEATURE_ENDPOINT_HALT,
                    endpoint.address,
                    null,
                    0,
                    2_000
                )
            }
        }

        private fun performBotResetRecovery(
            connection: UsbDeviceConnection,
            interfaceId: Int,
            bulkIn: UsbEndpoint,
            bulkOut: UsbEndpoint
        ) {
            runCatching {
                connection.controlTransfer(
                    UsbScsiBotProtocol.USB_REQ_TYPE_CLASS_INTERFACE_OUT,
                    UsbScsiBotProtocol.REQ_BULK_ONLY_MASS_STORAGE_RESET,
                    0,
                    interfaceId,
                    null,
                    0,
                    UsbScsiBotProtocol.DEFAULT_TIMEOUT_MS
                )
            }
            clearEndpointHalt(connection, bulkIn)
            clearEndpointHalt(connection, bulkOut)
        }

        private fun executeScsi(
            connection: UsbDeviceConnection,
            interfaceId: Int,
            bulkIn: UsbEndpoint,
            bulkOut: UsbEndpoint,
            cdb: ByteArray,
            direction: Byte,
            buffer: ByteArray?,
            length: Int,
            lun: Byte,
            tag: Int,
            allowRetry: Boolean = true,
            rejectNonZeroResidue: Boolean = false
        ) {
            var lastError: IOException? = null
            val maxAttempts = if (allowRetry) 2 else 1

            for (attempt in 0 until maxAttempts) {
                val attemptTag = if (attempt == 0) tag else (tag xor 0x40000000)
                val cbw = UsbScsiBotProtocol.CommandBlockWrapper(
                    tag = attemptTag,
                    dataTransferLength = length,
                    directionFlags = direction,
                    lun = lun,
                    commandBlock = cdb
                ).toByteArray()

                val cbwSent = connection.bulkTransfer(
                    bulkOut,
                    cbw,
                    cbw.size,
                    UsbScsiBotProtocol.DEFAULT_TIMEOUT_MS
                )
                if (cbwSent != UsbScsiBotProtocol.CBW_SIZE) {
                    performBotResetRecovery(connection, interfaceId, bulkIn, bulkOut)
                    lastError = IOException("USB CBW transfer failed (sent $cbwSent/${UsbScsiBotProtocol.CBW_SIZE}).")
                    if (attempt + 1 < maxAttempts) continue
                    throw lastError
                }

                var dataStalled = false
                var dataError: IOException? = null
                if (length > 0 && buffer != null) {
                    val endpoint = if (direction == UsbScsiBotProtocol.DIR_IN) bulkIn else bulkOut
                    var offset = 0
                    while (offset < length) {
                        val xfer = connection.bulkTransfer(
                            endpoint,
                            buffer,
                            offset,
                            length - offset,
                            UsbScsiBotProtocol.DEFAULT_TIMEOUT_MS
                        )
                        if (xfer <= 0) {
                            // USB BOT 1.0 Section 6.7: clear stalled data pipe then attempt CSW read
                            clearEndpointHalt(connection, endpoint)
                            dataStalled = true
                            dataError = IOException("USB bulk data transfer stalled at offset $offset/$length (code $xfer).")
                            break
                        }
                        offset += xfer
                    }
                }

                val cswBuf = ByteArray(UsbScsiBotProtocol.CSW_SIZE)
                var cswRead = connection.bulkTransfer(
                    bulkIn,
                    cswBuf,
                    cswBuf.size,
                    UsbScsiBotProtocol.DEFAULT_TIMEOUT_MS
                )
                if (cswRead != UsbScsiBotProtocol.CSW_SIZE) {
                    // BOT 1.0 Section 6.7.2/6.7.3: if first CSW stalls, clear bulk-IN halt and retry CSW once
                    clearEndpointHalt(connection, bulkIn)
                    cswRead = connection.bulkTransfer(
                        bulkIn,
                        cswBuf,
                        cswBuf.size,
                        UsbScsiBotProtocol.DEFAULT_TIMEOUT_MS
                    )
                }

                if (cswRead != UsbScsiBotProtocol.CSW_SIZE) {
                    performBotResetRecovery(connection, interfaceId, bulkIn, bulkOut)
                    lastError = dataError ?: IOException("USB CSW read failed (read $cswRead/${UsbScsiBotProtocol.CSW_SIZE}).")
                    if (attempt + 1 < maxAttempts) continue
                    throw lastError
                }

                val cswParsed = UsbScsiBotProtocol.parseCsw(cswBuf, expectedTag = attemptTag)
                if (cswParsed.isFailure) {
                    performBotResetRecovery(connection, interfaceId, bulkIn, bulkOut)
                    lastError = IOException(cswParsed.exceptionOrNull()?.message ?: "Invalid USB CSW response.")
                    if (attempt + 1 < maxAttempts) continue
                    throw lastError
                }

                val csw = cswParsed.getOrThrow()
                if (csw.isPhaseError) {
                    performBotResetRecovery(connection, interfaceId, bulkIn, bulkOut)
                    lastError = IOException("USB SCSI phase error (status=${csw.status}, residue=${csw.dataResidue}).")
                    if (attempt + 1 < maxAttempts) continue
                    throw lastError
                }

                if (dataStalled && dataError != null) {
                    if (csw.status == UsbScsiBotProtocol.CSW_STATUS_FAILED) {
                        throw IOException("USB SCSI command failed after data stall (residue=${csw.dataResidue}).")
                    }
                    performBotResetRecovery(connection, interfaceId, bulkIn, bulkOut)
                    lastError = dataError
                    if (attempt + 1 < maxAttempts) continue
                    throw lastError
                }

                val cswValidation = UsbScsiBotProtocol.validateCswTransfer(csw, requireZeroResidue = rejectNonZeroResidue)
                if (cswValidation.isFailure) {
                    val err = (cswValidation.exceptionOrNull() as? IOException)
                        ?: IOException(cswValidation.exceptionOrNull()?.message ?: "USB SCSI command failed.")
                    if (csw.isPhaseError || (rejectNonZeroResidue && csw.isSuccess && csw.dataResidue != 0)) {
                        performBotResetRecovery(connection, interfaceId, bulkIn, bulkOut)
                        lastError = err
                        if (attempt + 1 < maxAttempts) continue
                    }
                    throw err
                }

                return
            }

            throw lastError ?: IOException("USB SCSI command failed after retry.")
        }
    }
}

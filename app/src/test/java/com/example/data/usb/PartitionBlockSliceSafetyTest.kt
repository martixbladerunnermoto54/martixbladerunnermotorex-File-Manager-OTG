package com.example.data.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class PartitionBlockSliceSafetyTest {
    private class MemorySession(
        override val totalSectors: Long = 8L,
        override val sectorSizeBytes: Int = 512,
        override val isReadOnly: Boolean = false,
        private val shortRead: Boolean = false,
        private val shortWrite: Boolean = false
    ) : RawBlockSession {
        val bytes = ByteArray((totalSectors * sectorSizeBytes).toInt()) { 0x22 }
        override fun readSectors(lba: Long, sectorCount: Int, destination: ByteArray): Int {
            val start = (lba * sectorSizeBytes).toInt()
            val count = sectorCount * sectorSizeBytes
            System.arraycopy(bytes, start, destination, 0, count)
            return if (shortRead) count - 1 else count
        }
        override fun writeSectors(lba: Long, sectorCount: Int, source: ByteArray): Int {
            val start = (lba * sectorSizeBytes).toInt()
            val count = sectorCount * sectorSizeBytes
            System.arraycopy(source, 0, bytes, start, count)
            return if (shortWrite) count - 1 else count
        }
        override fun syncCache(): Boolean = true
        override fun close() {}
    }

    private fun partition(start: Long = 2L, count: Long = 3L) =
        UsbPartitionDescriptor(0, PartitionScheme.MBR, start, count, "test")

    @Test
    fun rejectsPartitionThatExtendsPastPhysicalDevice() {
        val session = MemorySession(totalSectors = 4L)
        assertThrows(IOException::class.java) {
            PartitionBlockSlice(session, partition(start = 3L, count = 2L))
        }
    }

    @Test
    fun rejectsNegativeAndOutOfPartitionByteRanges() {
        val slice = PartitionBlockSlice(MemorySession(), partition())
        assertThrows(IOException::class.java) { slice.readBytes(-1L, 1) }
        assertThrows(IOException::class.java) { slice.readBytes(slice.totalBytes, 1) }
        assertThrows(IOException::class.java) { slice.writeBytes(slice.totalBytes - 1L, byteArrayOf(1, 2)) }
        assertThrows(IOException::class.java) { slice.writeBytes(0L, byteArrayOf(1), length = 2) }
    }

    @Test
    fun rejectsShortSectorReadsAndWrites() {
        val readSlice = PartitionBlockSlice(MemorySession(shortRead = true), partition())
        assertThrows(IOException::class.java) { readSlice.readBytes(0L, 1) }

        val writeSlice = PartitionBlockSlice(MemorySession(shortWrite = true), partition())
        assertThrows(IOException::class.java) { writeSlice.writeBytes(0L, byteArrayOf(1)) }
    }

    @Test
    fun partialWritesPreserveBytesOutsideRequestedRange() {
        val session = MemorySession()
        val slice = PartitionBlockSlice(session, partition())
        slice.writeBytes(10L, byteArrayOf(0x01, 0x02))
        val sector = slice.readBytes(0L, 512)
        assertEquals(0x22, sector[9].toInt() and 0xFF)
        assertArrayEquals(byteArrayOf(0x01, 0x02), sector.copyOfRange(10, 12))
        assertEquals(0x22, sector[12].toInt() and 0xFF)
    }
}

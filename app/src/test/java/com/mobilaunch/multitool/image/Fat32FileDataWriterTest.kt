package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.util.concurrent.CancellationException

class Fat32FileDataWriterTest {
    private fun layout() = Fat32Formatter.Layout(
        partitionStartLba = 2048L, partitionSectors = 131072L,
        bytesPerSector = 512, sectorsPerCluster = 8, fatSectors = 128L,
        dataStartLba = 2048L + 32L + 256L, clusterCount = 130_784L, volumeId = 1L
    )

    private fun chain(size: Long): Fat32FileAllocation.FileChain {
        val l = layout()
        val clusterBytes = l.bytesPerSector.toLong() * l.sectorsPerCluster
        val count = if (size == 0L) 0L else (size + clusterBytes - 1) / clusterBytes
        return Fat32FileAllocation.FileChain(
            "test.bin", size, if (count == 0L) null else 3L, count,
            if (count == 0L) null else Fat32FileAllocation.clusterToLba(l, 3L)
        )
    }

    private fun runWrite(source: ByteArray, fileSize: Long = source.size.toLong(),
                         cancel: () -> Boolean = { false }): Pair<Fat32FileDataWriter.Result, ByteArray> {
        val disk = mutableMapOf<Long, ByteArray>()
        val result = Fat32FileDataWriter.write(
            layout(), chain(fileSize), ByteArrayInputStream(source),
            writeBlocks = { lba, blocks, bytes, length ->
                repeat(blocks) { index ->
                    disk[lba + index] = bytes.copyOfRange(index * 512, (index + 1) * 512)
                }
                assertEquals(blocks * 512, length)
            },
            readBlocks = { lba, blocks, length ->
                ByteArray(length).also { out ->
                    repeat(blocks) { index -> disk.getValue(lba + index).copyInto(out, index * 512) }
                }
            },
            shouldCancel = cancel
        )
        return result to disk.toSortedMap().values.fold(ByteArray(0)) { acc, bytes -> acc + bytes }
    }

    @Test fun writesAndVerifiesExactFileBytesWithZeroPaddedFinalCluster() {
        val source = ByteArray(4097) { (it % 251).toByte() }
        val (result, disk) = runWrite(source)
        assertEquals(4097L, result.sourceBytes)
        assertEquals(8192L, result.deviceBytesVerified)
        assertEquals(result.sourceSha256, result.deviceSha256)
        assertArrayEquals(source, disk.copyOfRange(0, source.size))
        assertTrue(disk.copyOfRange(source.size, disk.size).all { it == 0.toByte() })
    }

    @Test fun exactClusterFileDoesNotAllocateOrWriteExtraCluster() {
        val source = ByteArray(4096) { 7 }
        val (result, disk) = runWrite(source)
        assertEquals(4096L, result.deviceBytesVerified)
        assertEquals(8, disk.size / 512)
    }

    @Test fun zeroLengthFileWritesNoSectorsAndHasEmptyDigest() {
        val (result, disk) = runWrite(ByteArray(0))
        assertEquals(0L, result.sourceBytes)
        assertEquals(0L, result.deviceBytesVerified)
        assertTrue(disk.isEmpty())
        assertEquals(result.sourceSha256, result.deviceSha256)
    }

    @Test fun rejectsShortSourceStream() {
        try {
            runWrite(byteArrayOf(1, 2, 3), fileSize = 4L)
            fail("Expected EOFException")
        } catch (_: EOFException) { }
    }

    @Test fun rejectsExtraSourceBytes() {
        try {
            runWrite(byteArrayOf(1, 2, 3, 4), fileSize = 3L)
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun cancellationStopsBeforeNextChunk() {
        var checks = 0
        try {
            runWrite(ByteArray(40_000), cancel = { ++checks > 1 })
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
    }

    @Test fun rejectsAllocationChainWithWrongClusterCount() {
        val bad = chain(4096).copy(clusterCount = 2L)
        try {
            Fat32FileDataWriter.write(layout(), bad, ByteArrayInputStream(ByteArray(4096)),
                { _, _, _, _ -> }, { _, _, length -> ByteArray(length) })
            fail("Expected invalid allocation rejection")
        } catch (_: IllegalArgumentException) { }
    }
}

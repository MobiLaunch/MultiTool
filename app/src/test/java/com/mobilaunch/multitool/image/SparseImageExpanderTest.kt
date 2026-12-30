package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

class SparseImageExpanderTest {
    @Test fun expandsRawFillDontCareAndChecksums() {
        val expected = byteArrayOf(1, 2, 3, 4, 0x5a, 0x5a, 0x5a, 0x5a, 0, 0, 0, 0)
        val crc = CRC32().apply { update(expected) }.value.toInt()
        val sparse = image(
            totalBlocks = 3,
            chunks = listOf(raw(byteArrayOf(1, 2, 3, 4)), fill(1, byteArrayOf(0x5a, 0x5a, 0x5a, 0x5a)), dontCare(1), crcChunk(crc)),
            checksum = crc
        )
        val output = ByteArrayOutputStream()
        val result = SparseImageExpander.expand(ByteArrayInputStream(sparse), output)
        assertArrayEquals(expected, output.toByteArray())
        assertEquals(12L, result.expandedBytes)
        assertEquals(1, result.rawChunks)
        assertEquals(1, result.fillChunks)
        assertEquals(1, result.dontCareChunks)
        assertEquals(1, result.crcChunks)
    }

    @Test fun cancellationBeforeExpansionWritesNoOutput() {
        val output = ByteArrayOutputStream()
        try {
            SparseImageExpander.expand(ByteArrayInputStream(image(1, listOf(raw(byteArrayOf(1, 2, 3, 4))))), output, shouldCancel = { true })
            fail("Expected cancellation.")
        } catch (expected: java.util.concurrent.CancellationException) {
            assertTrue(expected.message!!.contains("cancelled"))
        }
        assertEquals(0, output.size())
    }

    @Test fun cancellationBetweenChunksStopsFurtherExpansion() {
        val sparse = image(2, listOf(raw(byteArrayOf(1, 2, 3, 4)), raw(byteArrayOf(5, 6, 7, 8))))
        val output = ByteArrayOutputStream()
        var cancel = false
        try {
            SparseImageExpander.expand(ByteArrayInputStream(sparse), output, shouldCancel = { cancel }, onProgress = { _, _ -> cancel = true })
            fail("Expected cancellation after the first chunk.")
        } catch (expected: java.util.concurrent.CancellationException) {
            assertEquals(byteArrayOf(1, 2, 3, 4).toList(), output.toByteArray().toList())
        }
    }

    @Test fun rejectsRawChunkWithWrongPayloadLength() {
        val sparse = image(1, listOf(chunk(0xcac1, 1, byteArrayOf(1, 2, 3))))
        try {
            SparseImageExpander.expand(ByteArrayInputStream(sparse), ByteArrayOutputStream())
            fail("Expected invalid RAW chunk rejection.")
        } catch (expected: IllegalArgumentException) { assertTrue(expected.message!!.contains("RAW chunk byte count")) }
    }

    @Test fun rejectsTruncatedSparseInput() {
        val sparse = image(1, listOf(raw(byteArrayOf(1, 2, 3, 4)))).dropLast(1).toByteArray()
        try {
            SparseImageExpander.expand(ByteArrayInputStream(sparse), ByteArrayOutputStream())
            fail("Expected truncation rejection.")
        } catch (expected: java.io.EOFException) { }
    }

    @Test fun rejectsImageChecksumMismatch() {
        val sparse = image(1, listOf(raw(byteArrayOf(1, 2, 3, 4))), checksum = 123)
        try {
            SparseImageExpander.expand(ByteArrayInputStream(sparse), ByteArrayOutputStream())
            fail("Expected checksum rejection.")
        } catch (expected: IllegalArgumentException) { assertTrue(expected.message!!.contains("checksum")) }
    }

    @Test fun enforcesExpandedSizeLimitBeforeWriting() {
        val sparse = image(2, listOf(raw(ByteArray(8))))
        try {
            SparseImageExpander.expand(ByteArrayInputStream(sparse), ByteArrayOutputStream(), maxOutputBytes = 4)
            fail("Expected size limit rejection.")
        } catch (expected: IllegalArgumentException) { assertTrue(expected.message!!.contains("configured limit")) }
    }

    @Test fun rejectsCrcCheckpointMismatch() {
        val sparse = image(1, listOf(raw(byteArrayOf(1, 2, 3, 4)), crcChunk(0x12345678)))
        try {
            SparseImageExpander.expand(ByteArrayInputStream(sparse), ByteArrayOutputStream())
            fail("Expected CRC checkpoint rejection.")
        } catch (expected: IllegalArgumentException) { assertTrue(expected.message!!.contains("CRC32 chunk")) }
    }

    @Test fun rejectsUnexpectedTrailingBytes() {
        val sparse = image(1, listOf(raw(byteArrayOf(1, 2, 3, 4)))) + byteArrayOf(0x7f)
        try {
            SparseImageExpander.expand(ByteArrayInputStream(sparse), ByteArrayOutputStream())
            fail("Expected trailing-data rejection.")
        } catch (expected: IllegalArgumentException) { assertTrue(expected.message!!.contains("trailing")) }
    }

    @Test fun rejectsUnknownChunkType() {
        val sparse = image(1, listOf(chunk(0xcaff, 1, byteArrayOf(1, 2, 3, 4))))
        try {
            SparseImageExpander.expand(ByteArrayInputStream(sparse), ByteArrayOutputStream())
            fail("Expected unknown chunk rejection.")
        } catch (expected: IllegalArgumentException) { assertTrue(expected.message!!.contains("Unsupported sparse chunk")) }
    }

    @Test fun rejectsChunkThatExceedsDeclaredExpandedBlocks() {
        val sparse = image(1, listOf(raw(ByteArray(8))))
        try {
            SparseImageExpander.expand(ByteArrayInputStream(sparse), ByteArrayOutputStream())
            fail("Expected chunk bounds rejection.")
        } catch (expected: IllegalArgumentException) { assertTrue(expected.message!!.contains("exceeds expanded image bounds")) }
    }

    @Test fun rejectsUnsupportedMinorVersion() {
        val sparse = image(1, listOf(raw(byteArrayOf(1, 2, 3, 4))))
        ByteBuffer.wrap(sparse).order(ByteOrder.LITTLE_ENDIAN).putShort(6, 1)
        try {
            SparseImageExpander.expand(ByteArrayInputStream(sparse), ByteArrayOutputStream())
            fail("Expected unsupported version rejection.")
        } catch (expected: IllegalArgumentException) { assertTrue(expected.message!!.contains("Unsupported Android sparse version")) }
    }

    @Test fun cancellationInterruptsLargeRawChunkBetweenBoundedReads() {
        val payload = ByteArray(256 * 1024) { (it and 0xff).toByte() }
        val sparse = image(payload.size / 4, listOf(raw(payload)))
        val output = ByteArrayOutputStream()
        try {
            SparseImageExpander.expand(
                ByteArrayInputStream(sparse),
                output,
                shouldCancel = { output.size() >= 64 * 1024 }
            )
            fail("Expected cancellation during RAW streaming.")
        } catch (expected: java.util.concurrent.CancellationException) {
            assertEquals(64 * 1024, output.size())
        }
    }

    private fun image(totalBlocks: Int, chunks: List<ByteArray>, checksum: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        val h = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(0xed26ff3a.toInt()).putShort(1).putShort(0).putShort(28).putShort(12)
            .putInt(4).putInt(totalBlocks).putInt(chunks.size).putInt(checksum)
        out.write(h.array())
        chunks.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun raw(bytes: ByteArray): ByteArray = chunk(0xcac1, bytes.size / 4, bytes)
    private fun fill(blocks: Int, pattern: ByteArray): ByteArray = chunk(0xcac2, blocks, pattern)
    private fun dontCare(blocks: Int): ByteArray = chunk(0xcac3, blocks, byteArrayOf())
    private fun crcChunk(crc: Int): ByteArray = chunk(0xcac4, 0, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(crc).array())

    private fun chunk(type: Int, blocks: Int, payload: ByteArray): ByteArray {
        val header = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        header.putShort(type.toShort()).putShort(0).putInt(blocks).putInt(12 + payload.size)
        return header.array() + payload
    }
}

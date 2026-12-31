package com.mobilaunch.multitool.image

import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class CompressedImageExpanderTest {
    private val payload = ByteArray(1024 * 1024) { (it * 31).toByte() }

    @Test fun expandsGzipAndReturnsSha256() {
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        val result = CompressedImageExpander.expand(
            ByteArrayInputStream(gzip(payload)), output, onProgress = { progress.add(it) }
        )
        assertArrayEquals(payload, output.toByteArray())
        assertEquals(CompressedImageExpander.Format.GZIP, result.format)
        assertEquals(payload.size.toLong(), result.expandedBytes)
        assertEquals(sha256(payload), result.sha256)
        assertTrue(progress.isNotEmpty())
        assertEquals(payload.size.toLong(), progress.last())
    }

    @Test fun expandsXzAndReturnsSha256() {
        val output = ByteArrayOutputStream()
        val result = CompressedImageExpander.expand(ByteArrayInputStream(xz(payload)), output)
        assertArrayEquals(payload, output.toByteArray())
        assertEquals(CompressedImageExpander.Format.XZ, result.format)
        assertEquals(sha256(payload), result.sha256)
    }

    @Test fun rejectsExpandedSizeLimitBeforeWritingPastLimit() {
        val output = ByteArrayOutputStream()
        try {
            CompressedImageExpander.expand(ByteArrayInputStream(gzip(payload)), output, maxOutputBytes = 128 * 1024)
            fail("Expected decompression limit rejection.")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("configured"))
            assertTrue(output.size() <= 128 * 1024)
        }
    }

    @Test fun cancellationStopsStreaming() {
        val output = ByteArrayOutputStream()
        try {
            CompressedImageExpander.expand(
                ByteArrayInputStream(gzip(payload)), output,
                shouldCancel = { output.size() >= 256 * 1024 }
            )
            fail("Expected cancellation.")
        } catch (expected: java.util.concurrent.CancellationException) {
            assertTrue(output.size() <= 256 * 1024)
        }
    }

    @Test fun rejectsUnknownAndEmptyInputs() {
        try {
            CompressedImageExpander.expand(ByteArrayInputStream(byteArrayOf(1, 2, 3)), ByteArrayOutputStream())
            fail("Expected unknown format rejection.")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("Unsupported compressed image"))
        }
        try {
            CompressedImageExpander.expand(ByteArrayInputStream(gzip(byteArrayOf())), ByteArrayOutputStream())
            fail("Expected empty image rejection.")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("empty"))
        }
    }

    @Test fun rejectsCorruptGzipChecksum() {
        val corrupt = gzip(payload).also { it[it.lastIndex] = (it.last().toInt() xor 0x7f).toByte() }
        try {
            CompressedImageExpander.expand(ByteArrayInputStream(corrupt), ByteArrayOutputStream())
            fail("Expected gzip checksum rejection.")
        } catch (expected: java.io.IOException) { }
    }

    @Test fun rejectsTruncatedXzStream() {
        val truncated = xz(payload).dropLast(8).toByteArray()
        try {
            CompressedImageExpander.expand(ByteArrayInputStream(truncated), ByteArrayOutputStream())
            fail("Expected truncated XZ rejection.")
        } catch (expected: java.io.IOException) { }
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        GzipCompressorOutputStream(output).use { it.write(bytes) }
        return output.toByteArray()
    }

    private fun xz(bytes: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        XZCompressorOutputStream(output).use { it.write(bytes) }
        return output.toByteArray()
    }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

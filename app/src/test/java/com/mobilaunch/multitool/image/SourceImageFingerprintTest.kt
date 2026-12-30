package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException

class SourceImageFingerprintTest {
    @Test fun computesStableSha256AndExactSize() {
        val bytes = "MultiTool image".toByteArray()
        val first = SourceImageFingerprint.compute(ByteArrayInputStream(bytes), bytes.size.toLong())
        val second = SourceImageFingerprint.compute(ByteArrayInputStream(bytes.copyOf()), bytes.size.toLong())
        assertEquals(bytes.size.toLong(), first.sizeBytes)
        assertTrue(SourceImageFingerprint.matches(first, second))
        assertEquals(64, first.sha256.length)
    }

    @Test fun changedContentProducesDifferentFingerprint() {
        val original = SourceImageFingerprint.compute(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3)
        val changed = SourceImageFingerprint.compute(ByteArrayInputStream(byteArrayOf(1, 2, 4)), 3)
        assertFalse(SourceImageFingerprint.matches(original, changed))
    }

    @Test fun rejectsTruncatedImage() {
        try {
            SourceImageFingerprint.compute(ByteArrayInputStream(byteArrayOf(1, 2)), 3)
            fail("Expected EOFException.")
        } catch (expected: EOFException) {
            assertTrue(expected.message!!.contains("before its inspected size"))
        }
    }

    @Test fun rejectsImageLongerThanInspectedSize() {
        try {
            SourceImageFingerprint.compute(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 2)
            fail("Expected size mismatch.")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("more bytes"))
        }
    }
}

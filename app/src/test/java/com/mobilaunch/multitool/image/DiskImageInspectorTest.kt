package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

class DiskImageInspectorTest {
    @Test fun validatesGptAndRecognizesChromeOsTypes() {
        val image = makeGpt()
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertTrue(report.summary + "; warnings=" + report.warnings, report.valid)
        assertEquals("GPT", report.format)
        assertEquals(2, report.partitions.size)
        assertEquals("EFI System", report.partitions[0].type)
        assertEquals("ChromeOS kernel", report.partitions[1].type)
    }

    @Test fun rejectsCorruptHeaderChecksum() {
        val image = makeGpt()
        image[512 + 20] = (image[512 + 20].toInt() xor 1).toByte()
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertFalse(report.valid)
        assertTrue(report.summary.contains("CRC32"))
    }


    @Test fun detectsAndroidSparseImageAndMarksItUnsafeForRawFlash() {
        val image = ByteArray(4096)
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0, 0xed26ff3a.toInt())
            putShort(4, 1)
            putShort(6, 0)
            putShort(8, 28)
            putShort(10, 12)
            putInt(12, 4096)
            putInt(16, 100)
            putInt(20, 2)
        }
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertEquals("Android sparse", report.format)
        assertFalse(report.valid)
        assertTrue(report.summary.contains("expanded"))
    }

    @Test fun detectsIso9660WithoutClaimingItIsBootable() {
        val image = ByteArray(40 * 2048)
        val offset = 16 * 2048
        image[offset] = 1
        System.arraycopy("CD001".toByteArray(Charsets.US_ASCII), 0, image, offset + 1, 5)
        image[offset + 6] = 1
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertEquals("ISO9660", report.format)
        assertTrue(report.valid)
        assertTrue(report.warnings.any { it.contains("does not prove") })
    }

    @Test fun decodesLegacyMbrPartitionEntries() {
        val image = ByteArray(100 * 512)
        image[510] = 0x55
        image[511] = 0xaa.toByte()
        image[450] = 0x07
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(454, 10)
            putInt(458, 40)
        }
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertTrue(report.valid)
        assertEquals("MBR", report.format)
        assertEquals(1, report.partitions.size)
        assertEquals("NTFS / exFAT", report.partitions[0].type)
        assertEquals(10L, report.partitions[0].firstLba)
        assertEquals(49L, report.partitions[0].lastLba)
    }

    @Test fun rejectsMbrPartitionOutsideImageBounds() {
        val image = ByteArray(100 * 512)
        image[510] = 0x55
        image[511] = 0xaa.toByte()
        image[450] = 0x83.toByte()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(454, 99).putInt(458, 10)
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertFalse(report.valid)
        assertTrue(report.summary.contains("bounds"))
    }

    private fun makeGpt(): ByteArray {
        val image = ByteArray(100 * 512)
        image[510] = 0x55
        image[511] = 0xaa.toByte()
        image[450] = 0xee.toByte()
        val entries = ByteArray(128 * 4)
        putGuid(entries, 0, "c12a7328-f81f-11d2-ba4b-00a0c93ec93b")
        putBounds(entries, 0, 40, 80)
        putGuid(entries, 128, "fe3a2a5d-4f32-41a7-b725-accc3285a309")
        putBounds(entries, 128, 81, 90)
        System.arraycopy(entries, 0, image, 1024, entries.size)
        val h = ByteBuffer.wrap(image, 512, 512).slice().order(ByteOrder.LITTLE_ENDIAN)
        h.put("EFI PART".toByteArray(Charsets.US_ASCII))
        h.putInt(8, 0x00010000)
        h.putInt(12, 92)
        h.putLong(24, 1)
        h.putLong(32, 99)
        h.putLong(40, 34)
        h.putLong(48, 98)
        h.putLong(72, 2)
        h.putInt(80, 4)
        h.putInt(84, 128)
        h.putInt(88, CRC32().apply { update(entries, 0, entries.size) }.value.toInt())
        // Compute the header checksum over exactly HeaderSize bytes with its CRC field zeroed.
        val header = image.copyOfRange(512, 604)
        header[16] = 0
        header[17] = 0
        header[18] = 0
        header[19] = 0
        val headerCrc = CRC32().apply { update(header, 0, header.size) }.value.toInt()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(512 + 16, headerCrc)
        return image
    }

    private fun putGuid(target: ByteArray, offset: Int, guid: String) {
        val parts = guid.split("-")
        val b = ByteBuffer.wrap(target, offset, 16).slice().order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(parts[0].toLong(16).toInt())
        b.putShort(parts[1].toInt(16).toShort())
        b.putShort(parts[2].toInt(16).toShort())
        val tail = parts[3] + parts[4]
        for (i in 0 until 8) target[offset + 8 + i] = tail.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }

    private fun putBounds(target: ByteArray, offset: Int, first: Long, last: Long) {
        ByteBuffer.wrap(target, offset, 128).slice().order(ByteOrder.LITTLE_ENDIAN).apply {
            putLong(32, first)
            putLong(40, last)
        }
    }
}

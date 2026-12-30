package com.mobilaunch.multitool.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UsbMassStorageWriterTest {
    @Test fun transferChunkIsSectorAligned() {
        val sector = 512
        val chunk = 16 * 1024
        assertEquals(0, chunk % sector)
        assertEquals(32, chunk / sector)
    }

    @Test fun byteCapacityUsesLongArithmetic() {
        assertEquals(4_096_000_000L, 8_000_000L * 512)
    }

    @Test fun exactSectorImageDoesNotGrow() {
        assertEquals(1024L, UsbMassStorageWriter.alignedTransferSize(1024, 512))
    }

    @Test fun partialFinalSectorIsPaddedToNextSector() {
        assertEquals(1024L, UsbMassStorageWriter.alignedTransferSize(513, 512))
    }

    @Test fun smallImageUsesOneFullSector() {
        assertEquals(512L, UsbMassStorageWriter.alignedTransferSize(1, 512))
    }

    @Test fun identicalReadBackBytesPassVerificationComparison() {
        assertEquals(true, UsbMassStorageWriter.digestBytesMatch("image".toByteArray(), "image".toByteArray()))
    }

    @Test fun corruptedReadBackBytesFailVerificationComparison() {
        assertEquals(false, UsbMassStorageWriter.digestBytesMatch("image".toByteArray(), "imAge".toByteArray()))
    }


    @Test fun readCapacity10ParsesStandardMedia() {
        val response = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .putInt(999).putInt(512).array()
        val capacity = UsbMassStorageWriter.parseReadCapacity10(response)
        assertEquals(1000L, capacity?.blocks)
        assertEquals(512, capacity?.blockSize)
    }

    @Test fun readCapacity10SignalsExtendedCapacitySentinel() {
        val response = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .putInt(-1).putInt(512).array()
        assertEquals(null, UsbMassStorageWriter.parseReadCapacity10(response))
    }

    @Test fun readCapacity16SupportsLargeMedia() {
        val response = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
            .putLong(5_000_000_000L).putInt(4096).array()
        val capacity = UsbMassStorageWriter.parseReadCapacity16(response)
        assertEquals(5_000_000_001L, capacity.blocks)
        assertEquals(4096, capacity.blockSize)
        assertEquals(20_480_000_004_096L, capacity.bytes)
    }

    @Test fun readCapacity16RejectsUnsignedLbaOutsideLongRange() {
        val response = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
            .putLong(-1L).putInt(512).array()
        assertThrows(IllegalArgumentException::class.java) {
            UsbMassStorageWriter.parseReadCapacity16(response)
        }
    }

    @Test fun readCapacity16RejectsTruncatedResponse() {
        assertThrows(IllegalArgumentException::class.java) {
            UsbMassStorageWriter.parseReadCapacity16(ByteArray(11))
        }
    }

    @Test fun emptyImageIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            UsbMassStorageWriter.alignedTransferSize(0, 512)
        }
    }
}

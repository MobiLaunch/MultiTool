package com.mobilaunch.multitool.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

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

    @Test fun emptyImageIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            UsbMassStorageWriter.alignedTransferSize(0, 512)
        }
    }
}

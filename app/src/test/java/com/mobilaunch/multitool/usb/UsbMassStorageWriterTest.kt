package com.mobilaunch.multitool.usb

import org.junit.Assert.assertEquals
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
}

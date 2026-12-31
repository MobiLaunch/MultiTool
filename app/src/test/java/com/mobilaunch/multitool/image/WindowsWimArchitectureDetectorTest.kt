package com.mobilaunch.multitool.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowsWimArchitectureDetectorTest {
    @Test fun detectsX64Image() {
        val result = WindowsWimArchitectureDetector.parseNativeOutput("2|9|9")!!
        assertEquals(WindowsWimArchitectureDetector.Architecture.X64, result.architecture)
        assertTrue(result.isX64Only)
        assertEquals(listOf(1, 2), result.images.map { it.index })
    }

    @Test fun detectsArm64Image() {
        val result = WindowsWimArchitectureDetector.parseNativeOutput("1|12")!!
        assertEquals(WindowsWimArchitectureDetector.Architecture.ARM64, result.architecture)
        assertFalse(result.isX64Only)
    }

    @Test fun blocksMixedArchitectures() {
        val result = WindowsWimArchitectureDetector.parseNativeOutput("2|9|12")!!
        assertEquals(WindowsWimArchitectureDetector.Architecture.MIXED, result.architecture)
        assertFalse(result.isX64Only)
    }

    @Test fun blocksX86AndUnknownMetadata() {
        assertEquals(
            WindowsWimArchitectureDetector.Architecture.X86,
            WindowsWimArchitectureDetector.parseNativeOutput("1|0")!!.architecture
        )
        assertEquals(
            WindowsWimArchitectureDetector.Architecture.UNKNOWN,
            WindowsWimArchitectureDetector.parseNativeOutput("2|9|?")!!.architecture
        )
    }

    @Test fun rejectsMalformedOrNativeErrorOutput() {
        assertNull(WindowsWimArchitectureDetector.parseNativeOutput("ERROR:bad WIM"))
        assertNull(WindowsWimArchitectureDetector.parseNativeOutput("2|9"))
        assertNull(WindowsWimArchitectureDetector.parseNativeOutput("0"))
        assertNull(WindowsWimArchitectureDetector.parseNativeOutput("not-a-count|9"))
    }
}

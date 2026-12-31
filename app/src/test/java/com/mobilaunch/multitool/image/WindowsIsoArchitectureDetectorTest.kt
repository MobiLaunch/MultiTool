package com.mobilaunch.multitool.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowsIsoArchitectureDetectorTest {
    @Test fun detectsX64FallbackLoaderCaseInsensitively() {
        val result = WindowsIsoArchitectureDetector.detect(
            listOf("EFI/BOOT/BOOTX64.EFI", "sources/boot.wim")
        )
        assertEquals(WindowsIsoArchitectureDetector.Architecture.X64, result.architecture)
        assertTrue(result.hasX64Boot)
        assertFalse(result.hasArm64Boot)
    }

    @Test fun detectsArm64FallbackLoader() {
        val result = WindowsIsoArchitectureDetector.detect(listOf("efi/boot/bootaa64.efi"))
        assertEquals(WindowsIsoArchitectureDetector.Architecture.ARM64, result.architecture)
        assertFalse(result.hasX64Boot)
        assertTrue(result.hasArm64Boot)
    }

    @Test fun reportsBothLoadersAsMultiArchitectureEvidence() {
        val result = WindowsIsoArchitectureDetector.detect(
            listOf("EFI\\BOOT\\BOOTX64.EFI", "EFI/BOOT/BOOTAA64.EFI")
        )
        assertEquals(WindowsIsoArchitectureDetector.Architecture.MULTI_ARCH, result.architecture)
        assertTrue(result.hasX64Boot)
        assertTrue(result.hasArm64Boot)
    }

    @Test fun doesNotInferArchitectureFromUnrelatedEfiFilesOrNames() {
        val result = WindowsIsoArchitectureDetector.detect(
            listOf("EFI/BOOT/BOOTIA32.EFI", "sources/ARM64/install.wim")
        )
        assertEquals(WindowsIsoArchitectureDetector.Architecture.UNKNOWN, result.architecture)
        assertFalse(result.hasX64Boot)
        assertFalse(result.hasArm64Boot)
    }

    @Test fun ignoresPathsOutsideTheStandardFallbackDirectory() {
        val result = WindowsIsoArchitectureDetector.detect(
            listOf("EFI/Microsoft/Boot/BOOTX64.EFI", "BOOTX64.EFI")
        )
        assertEquals(WindowsIsoArchitectureDetector.Architecture.UNKNOWN, result.architecture)
    }
}

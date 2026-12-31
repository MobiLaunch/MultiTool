package com.mobilaunch.multitool.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowsUefiBootChainValidatorTest {
    private fun file(path: String, size: Long = 4096L) =
        WindowsFileCopyPlanner.SourceFile(path, size)

    @Test fun acceptsCompleteX64UefiBootChainCaseInsensitively() {
        val result = WindowsUefiBootChainValidator.validate(listOf(
            file("efi\\\\boot\\\\bootx64.efi;1"),
            file("EFI/Microsoft/Boot/BCD;1")
        ))
        assertTrue(result is WindowsUefiBootChainValidator.Result.Ready)
        val ready = result as WindowsUefiBootChainValidator.Result.Ready
        assertEquals("efi\\\\boot\\\\bootx64.efi;1", ready.loaderPath)
        assertEquals("EFI/Microsoft/Boot/BCD;1", ready.bcdPath)
    }

    @Test fun rejectsMissingX64Loader() {
        val result = WindowsUefiBootChainValidator.validate(listOf(file("EFI/Microsoft/Boot/BCD")))
        assertTrue(result is WindowsUefiBootChainValidator.Result.Rejected)
        assertTrue((result as WindowsUefiBootChainValidator.Result.Rejected).reason.contains("BOOTX64.EFI"))
    }

    @Test fun rejectsMissingBcdStore() {
        val result = WindowsUefiBootChainValidator.validate(listOf(file("EFI/BOOT/BOOTX64.EFI")))
        assertTrue(result is WindowsUefiBootChainValidator.Result.Rejected)
        assertTrue((result as WindowsUefiBootChainValidator.Result.Rejected).reason.contains("BCD"))
    }

    @Test fun rejectsEmptyBootChainFiles() {
        val result = WindowsUefiBootChainValidator.validate(listOf(
            file("EFI/BOOT/BOOTX64.EFI", 0L),
            file("EFI/Microsoft/Boot/BCD")
        ))
        assertTrue(result is WindowsUefiBootChainValidator.Result.Rejected)
    }

    @Test fun rejectsDuplicatePathsAfterIsoVersionNormalization() {
        val result = WindowsUefiBootChainValidator.validate(listOf(
            file("EFI/BOOT/BOOTX64.EFI;1"),
            file("efi/boot/bootx64.efi;2"),
            file("EFI/Microsoft/Boot/BCD")
        ))
        assertTrue(result is WindowsUefiBootChainValidator.Result.Rejected)
    }
}

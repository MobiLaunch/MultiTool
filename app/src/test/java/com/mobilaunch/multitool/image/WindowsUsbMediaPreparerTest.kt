package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test

class WindowsUsbMediaPreparerTest {
    private val targetBytes = 16L * 1024L * 1024L * 1024L
    private val files = listOf(
        WindowsFileCopyPlanner.SourceFile("BOOTMGR", 512L),
        WindowsFileCopyPlanner.SourceFile("EFI/BOOT/BOOTX64.EFI", 1024L),
        WindowsFileCopyPlanner.SourceFile("EFI/MICROSOFT/BOOT/BCD", 512L),
        WindowsFileCopyPlanner.SourceFile("SOURCES/BOOT.WIM", 2048L),
        WindowsFileCopyPlanner.SourceFile("SOURCES/INSTALL.WIM", 4096L)
    )

    @Test fun preparesGptEspFat32AndWindowsDirectoryTree() {
        val result = WindowsUsbMediaPreparer.prepare(files, targetBytes, 512, safetyReserveBytes = 0L)
        assertTrue("Unexpected result: $result", result is WindowsUsbMediaPreparer.Result.Ready)
        val ready = result as WindowsUsbMediaPreparer.Result.Ready
        assertEquals(WindowsMediaPlanner.PartitionTable.GPT, ready.partitionPlan.partitionTable)
        assertEquals(WindowsMediaPlanner.FileSystem.FAT32, ready.partitionPlan.partitions.single().fileSystem)
        assertEquals(ready.partitionPlan.partitions.single().startLba, ready.fat32Layout.partitionStartLba)
        var hasPrimaryHeader = false
        var hasPrimaryEntries = false
        for (write in ready.partitionTable.writes) {
            if (write.lba == 1L) hasPrimaryHeader = true
            if (write.lba == 2L) hasPrimaryEntries = true
        }
        assertTrue(hasPrimaryHeader)
        assertTrue(hasPrimaryEntries)
        var hasEfiBootDirectory = false
        for (directory in ready.windowsFiles.directories.directories) {
            if (directory.path == "EFI/BOOT") hasEfiBootDirectory = true
        }
        assertTrue(hasEfiBootDirectory)
        val entrySector = ready.partitionTable.writes[2].bytes
        assertArrayEquals(
            byteArrayOf(0x28, 0x73, 0x2a, 0xc1.toByte(), 0x1f, 0xf8.toByte(), 0xd2.toByte(), 0x11,
                0xba.toByte(), 0x4b, 0x00, 0xa0.toByte(), 0xc9.toByte(), 0x3e, 0xc9.toByte(), 0x3b),
            entrySector.copyOfRange(0, 16)
        )
    }

    @Test fun oversizedInstallWimRequestsARealWimSplit() {
        val oversized = files.map {
            if (it.path == "SOURCES/INSTALL.WIM") it.copy(sizeBytes = WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L) else it
        }
        val result = WindowsUsbMediaPreparer.prepare(oversized, targetBytes, 512, safetyReserveBytes = 0L)
        assertTrue(result is WindowsUsbMediaPreparer.Result.RequiresWimSplit)
        assertEquals(listOf("SOURCES/INSTALL.WIM"), (result as WindowsUsbMediaPreparer.Result.RequiresWimSplit).paths)
    }

    @Test fun usesUdf64BitSizeToRequestWimSplit() {
        val oversized = WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 4096L
        val result = WindowsUsbMediaPreparer.prepare(
            files, targetBytes, 512, safetyReserveBytes = 0L,
            udfFileSizes = mapOf("SOURCES/INSTALL.WIM" to oversized)
        )
        assertTrue(result is WindowsUsbMediaPreparer.Result.RequiresWimSplit)
    }

    @Test fun refusesDifferentIsoAndUdfPayloadSizes() {
        val result = WindowsUsbMediaPreparer.prepare(
            files, targetBytes, 512, safetyReserveBytes = 0L,
            udfFileSizes = mapOf("SOURCES/INSTALL.WIM" to 8192L)
        )
        assertTrue(result is WindowsUsbMediaPreparer.Result.Rejected)
    }

    @Test fun crossChecksEveryOverlappingIsoAndUdfFileSizeCaseInsensitively() {
        val result = WindowsUsbMediaPreparer.prepare(
            files, targetBytes, 512, safetyReserveBytes = 0L,
            udfFileSizes = mapOf("sources/boot.wim" to 2049L)
        )
        assertTrue(result is WindowsUsbMediaPreparer.Result.Rejected)
        assertTrue((result as WindowsUsbMediaPreparer.Result.Rejected).reason.contains("BOOT.WIM"))
    }

    @Test fun rejectsDuplicateCaseInsensitiveUdfPaths() {
        val result = WindowsUsbMediaPreparer.prepare(
            files, targetBytes, 512, safetyReserveBytes = 0L,
            udfFileSizes = mapOf(
                "SOURCES/BOOT.WIM" to 2048L,
                "sources/boot.wim" to 2048L
            )
        )
        assertTrue(result is WindowsUsbMediaPreparer.Result.Rejected)
    }

    @Test fun acceptsMatchingUdfSizesWithDifferentPathCase() {
        val result = WindowsUsbMediaPreparer.prepare(
            files, targetBytes, 512, safetyReserveBytes = 0L,
            udfFileSizes = mapOf(
                "bootmgr" to 512L,
                "efi/boot/bootx64.efi" to 1024L,
                "efi/microsoft/boot/bcd" to 512L,
                "sources/boot.wim" to 2048L,
                "sources/install.wim" to 4096L
            )
        )
        assertTrue("Unexpected result: $result", result is WindowsUsbMediaPreparer.Result.Ready)
    }

    @Test fun refusesIso9660SizeCeilingWithoutUdf64BitMetadata() {
        val saturated = files.map {
            if (it.path == "SOURCES/INSTALL.WIM") it.copy(sizeBytes = WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES) else it
        }
        val result = WindowsUsbMediaPreparer.prepare(saturated, targetBytes, 512, safetyReserveBytes = 0L)
        assertTrue(result is WindowsUsbMediaPreparer.Result.Rejected)
    }

    @Test fun oversizedEsdIsRejectedRatherThanByteSplit() {
        val esd = files.filterNot { it.path == "SOURCES/INSTALL.WIM" } +
            WindowsFileCopyPlanner.SourceFile("SOURCES/INSTALL.ESD", WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L)
        val result = WindowsUsbMediaPreparer.prepare(esd, targetBytes, 512, safetyReserveBytes = 0L)
        assertTrue(result is WindowsUsbMediaPreparer.Result.Rejected)
    }

    @Test fun rejectsLegacyBiosUntilBootCodeIsImplemented() {
        val result = WindowsUsbMediaPreparer.prepare(
            files, targetBytes, 512, safetyReserveBytes = 0L,
            firmware = WindowsMediaPlanner.Firmware.LEGACY_BIOS
        )
        assertTrue(result is WindowsUsbMediaPreparer.Result.Rejected)
    }

    @Test fun rejectsBiosOnlyBootManagerWithoutUefiFallbackLoader() {
        val biosOnly = files.filterNot { it.path.equals("EFI/BOOT/BOOTX64.EFI", true) }
        val result = WindowsUsbMediaPreparer.prepare(biosOnly, targetBytes, 512, safetyReserveBytes = 0L)
        assertTrue(result is WindowsUsbMediaPreparer.Result.Rejected)
    }

    @Test fun rejectsUefiLoaderWithoutEfiBcdStore() {
        val noBcd = files.filterNot { it.path.equals("EFI/MICROSOFT/BOOT/BCD", true) }
        val result = WindowsUsbMediaPreparer.prepare(noBcd, targetBytes, 512, safetyReserveBytes = 0L)
        assertTrue(result is WindowsUsbMediaPreparer.Result.Rejected)
    }

    @Test fun acceptsArm64UefiFallbackLoaderWithBcd() {
        val arm64 = files.filterNot { it.path.equals("EFI/BOOT/BOOTX64.EFI", true) } +
            WindowsFileCopyPlanner.SourceFile("EFI/BOOT/BOOTAA64.EFI", 1024L)
        val result = WindowsUsbMediaPreparer.prepare(arm64, targetBytes, 512, safetyReserveBytes = 0L)
        assertTrue("Unexpected result: $result", result is WindowsUsbMediaPreparer.Result.Ready)
    }

    @Test fun rejectsIncompleteWindowsSetupFileSet() {
        val result = WindowsUsbMediaPreparer.prepare(
            listOf(WindowsFileCopyPlanner.SourceFile("SOURCES/INSTALL.WIM", 4096L)),
            targetBytes, 512, safetyReserveBytes = 0L
        )
        assertTrue(result is WindowsUsbMediaPreparer.Result.Rejected)
    }
}
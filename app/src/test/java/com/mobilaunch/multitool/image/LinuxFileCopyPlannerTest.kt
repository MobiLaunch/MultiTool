package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test

class LinuxFileCopyPlannerTest {
    @Test fun plansSafeFAT32ManifestWithinReservedCapacity() {
        val result = LinuxFileCopyPlanner.plan(
            listOf(
                LinuxFileCopyPlanner.SourceFile("EFI/BOOT/BOOTX64.EFI", 1024L),
                LinuxFileCopyPlanner.SourceFile("boot/grub/grub.cfg", 2048L),
                LinuxFileCopyPlanner.SourceFile("casper/vmlinuz", 4096L)
            ),
            targetBytes = 16L * 1024L * 1024L,
            metadataReserveBytes = 1024L,
            safetyReserveBytes = 2048L
        )
        assertTrue("Unexpected result: $result", result is LinuxFileCopyPlanner.Result.Ready)
        val plan = (result as LinuxFileCopyPlanner.Result.Ready).plan
        assertEquals(7168L, plan.payloadBytes)
        assertEquals(9216L, plan.requiredBytes)
        assertEquals(16L * 1024L * 1024L - 1024L, plan.usableBytes)
        assertEquals(3, plan.files.size)
    }

    @Test fun rejectsUnsafeAndTraversalPaths() {
        for (path in listOf("../escape", "/absolute", "EFI//BOOT.EFI", "boot/./kernel", "boot/../kernel")) {
            assertTrue(
                path,
                LinuxFileCopyPlanner.plan(
                    listOf(LinuxFileCopyPlanner.SourceFile(path, 1L)),
                    1024L * 1024L,
                    metadataReserveBytes = 0L,
                    safetyReserveBytes = 0L
                ) is LinuxFileCopyPlanner.Result.Rejected
            )
        }
    }

    @Test fun rejectsCaseInsensitivePathCollisions() {
        val result = LinuxFileCopyPlanner.plan(
            listOf(
                LinuxFileCopyPlanner.SourceFile("EFI/BOOT/BOOTX64.EFI", 1L),
                LinuxFileCopyPlanner.SourceFile("efi/boot/bootx64.efi", 1L)
            ),
            1024L * 1024L,
            metadataReserveBytes = 0L,
            safetyReserveBytes = 0L
        )
        assertTrue(result is LinuxFileCopyPlanner.Result.Rejected)
    }

    @Test fun rejectsOversizedFilesRatherThanSplittingArbitraryPayloads() {
        val result = LinuxFileCopyPlanner.plan(
            listOf(LinuxFileCopyPlanner.SourceFile("images/rootfs.squashfs", 0x1_0000_0000L)),
            16L * 1024L * 1024L * 1024L
        )
        assertTrue(result is LinuxFileCopyPlanner.Result.Rejected)
        assertTrue((result as LinuxFileCopyPlanner.Result.Rejected).reason.contains("4 GiB"))
    }

    @Test fun rejectsFileDirectoryConflicts() {
        val result = LinuxFileCopyPlanner.plan(
            listOf(
                LinuxFileCopyPlanner.SourceFile("boot", 10L),
                LinuxFileCopyPlanner.SourceFile("boot/grub.cfg", 10L)
            ),
            1024L * 1024L,
            metadataReserveBytes = 0L,
            safetyReserveBytes = 0L
        )
        assertTrue(result is LinuxFileCopyPlanner.Result.Rejected)
    }

    @Test fun rejectsInsufficientCapacityAndArithmeticOverflow() {
        val tooLarge = LinuxFileCopyPlanner.plan(
            listOf(LinuxFileCopyPlanner.SourceFile("rootfs.squashfs", 900L)),
            1000L,
            metadataReserveBytes = 100L,
            safetyReserveBytes = 1L
        )
        assertTrue(tooLarge is LinuxFileCopyPlanner.Result.Rejected)

        val overflow = LinuxFileCopyPlanner.plan(
            listOf(
                LinuxFileCopyPlanner.SourceFile("a", Long.MAX_VALUE),
                LinuxFileCopyPlanner.SourceFile("b", 1L)
            ),
            Long.MAX_VALUE,
            metadataReserveBytes = 0L,
            safetyReserveBytes = 0L
        )
        assertTrue(overflow is LinuxFileCopyPlanner.Result.Rejected)
    }
}

package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test

class WindowsFileCopyPlannerTest {
    @Test fun plansOrdinaryFilesAndSortsDeterministically() {
        val result = WindowsFileCopyPlanner.plan(
            listOf(
                WindowsFileCopyPlanner.SourceFile("sources/boot.wim", 1200),
                WindowsFileCopyPlanner.SourceFile("boot/bootx64.efi", 800)
            ),
            availableBytes = 10_000,
            safetyReserveBytes = 100
        )
        assertTrue(result is WindowsFileCopyPlanner.Result.Ready)
        val plan = (result as WindowsFileCopyPlanner.Result.Ready).plan
        assertEquals(listOf("boot/bootx64.efi", "sources/boot.wim"), plan.files.map { it.destinationPath })
        assertEquals(2_000L, plan.totalSourceBytes)
        assertEquals(2_100L, plan.requiredFreeBytes)
        assertTrue(plan.splitWimFiles.isEmpty())
    }

    @Test fun oversizedInstallWimRequiresFormatAwareSplitPlan() {
        val result = WindowsFileCopyPlanner.plan(
            listOf(WindowsFileCopyPlanner.SourceFile("sources/install.wim",
                WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L)),
            availableBytes = 5_000_000_000L,
            safetyReserveBytes = 0L
        )
        assertTrue(result is WindowsFileCopyPlanner.Result.Ready)
        val file = (result as WindowsFileCopyPlanner.Result.Ready).plan.files.single()
        assertTrue(file.requiresWimSplit)
        assertEquals(WindowsFileCopyPlanner.DEFAULT_WIM_PART_BYTES, file.wimPartBytes)
    }


    @Test fun onlyTheWindowsSetupInstallWimPathMayBeSplit() {
        val result = WindowsFileCopyPlanner.plan(
            listOf(WindowsFileCopyPlanner.SourceFile(
                "tools/install.wim",
                WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L
            )),
            availableBytes = 10_000_000_000L,
            safetyReserveBytes = 0L
        )
        assertTrue(result is WindowsFileCopyPlanner.Result.Rejected)
    }

    @Test fun acceptsCaseInsensitiveCanonicalWindowsInstallWimPathForSplitPlanning() {
        val result = WindowsFileCopyPlanner.plan(
            listOf(WindowsFileCopyPlanner.SourceFile(
                "Sources/Install.Wim",
                WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L
            )),
            availableBytes = 10_000_000_000L,
            safetyReserveBytes = 0L
        )
        assertTrue(result is WindowsFileCopyPlanner.Result.Ready)
        val file = (result as WindowsFileCopyPlanner.Result.Ready).plan.files.single()
        assertTrue(file.requiresWimSplit)
        assertEquals("Sources/Install.Wim", file.destinationPath)
    }

    @Test fun rejectsOversizedEsdInsteadOfArbitraryByteSplitting() {
        val result = WindowsFileCopyPlanner.plan(
            listOf(WindowsFileCopyPlanner.SourceFile("sources/install.esd",
                WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L)),
            availableBytes = 10_000_000_000L
        )
        assertTrue(result is WindowsFileCopyPlanner.Result.Rejected)
        assertTrue((result as WindowsFileCopyPlanner.Result.Rejected).reason.contains("ESD-to-WIM"))
    }

    @Test fun rejectsOversizedNonWimFiles() {
        val result = WindowsFileCopyPlanner.plan(
            listOf(WindowsFileCopyPlanner.SourceFile("sources/other.bin",
                WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L)),
            availableBytes = 10_000_000_000L
        )
        assertTrue(result is WindowsFileCopyPlanner.Result.Rejected)
    }

    @Test fun rejectsPathTraversalAbsoluteAndWindowsDeviceNames() {
        for (path in listOf("../boot.efi", "sources/../../evil", "/absolute/file",
            "C:/windows/setup.exe", "sources/CON.txt", "sources/trailing. ")) {
            val result = WindowsFileCopyPlanner.plan(
                listOf(WindowsFileCopyPlanner.SourceFile(path, 1)),
                availableBytes = 100
            )
            assertTrue("Expected rejection for $path", result is WindowsFileCopyPlanner.Result.Rejected)
        }
    }

    @Test fun rejectsCaseInsensitiveDestinationCollisions() {
        val result = WindowsFileCopyPlanner.plan(
            listOf(
                WindowsFileCopyPlanner.SourceFile("Boot/Setup.exe", 1),
                WindowsFileCopyPlanner.SourceFile("boot/setup.EXE", 1)
            ),
            availableBytes = 100
        )
        assertTrue(result is WindowsFileCopyPlanner.Result.Rejected)
    }

    @Test fun rejectsFileDirectoryNameCollision() {
        val result = WindowsFileCopyPlanner.plan(
            listOf(
                WindowsFileCopyPlanner.SourceFile("sources", 1),
                WindowsFileCopyPlanner.SourceFile("sources/boot.wim", 1)
            ),
            availableBytes = 100
        )
        assertTrue(result is WindowsFileCopyPlanner.Result.Rejected)
    }

    @Test fun enforcesSpaceIncludingSafetyReserve() {
        val result = WindowsFileCopyPlanner.plan(
            listOf(WindowsFileCopyPlanner.SourceFile("setup.exe", 900)),
            availableBytes = 999,
            safetyReserveBytes = 100
        )
        assertTrue(result is WindowsFileCopyPlanner.Result.Rejected)
    }

    @Test fun rejectsArithmeticOverflow() {
        val result = WindowsFileCopyPlanner.plan(
            listOf(
                WindowsFileCopyPlanner.SourceFile("a.bin", Long.MAX_VALUE),
                WindowsFileCopyPlanner.SourceFile("b.bin", 1)
            ),
            availableBytes = Long.MAX_VALUE,
            safetyReserveBytes = 0
        )
        assertTrue(result is WindowsFileCopyPlanner.Result.Rejected)
    }
}

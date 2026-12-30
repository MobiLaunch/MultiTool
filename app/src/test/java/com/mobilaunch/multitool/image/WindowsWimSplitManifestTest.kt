package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test

class WindowsWimSplitManifestTest {
    private val original = listOf(
        WindowsFileCopyPlanner.SourceFile("boot/bootx64.efi", 512L),
        WindowsFileCopyPlanner.SourceFile("SOURCES/INSTALL.WIM", WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L),
        WindowsFileCopyPlanner.SourceFile("SOURCES/BOOT.WIM", 2048L)
    )

    @Test fun replacesOversizedInstallWimWithOrderedSetupSwmParts() {
        val result = WindowsWimSplitManifest.replaceInstallWim(
            original,
            listOf(
                WindowsWimSplitManifest.Part("sources/install2.swm", 700L),
                WindowsWimSplitManifest.Part("SOURCES/INSTALL.SWM", 900L)
            ),
            maxPartBytes = 1000L
        )
        assertTrue(result is WindowsWimSplitManifest.Result.Ready)
        val ready = result as WindowsWimSplitManifest.Result.Ready
        assertEquals(listOf("SOURCES/INSTALL.SWM", "sources/install2.swm"),
            ready.splitParts.map { it.destinationPath })
        assertEquals(1600L, ready.totalSplitBytes)
        assertFalse(ready.sourceFiles.any { it.path.equals("SOURCES/INSTALL.WIM", true) })
        assertEquals(4, ready.sourceFiles.size)
    }

    @Test fun rejectsMissingSequenceNumber() {
        val result = WindowsWimSplitManifest.replaceInstallWim(
            original,
            listOf(
                WindowsWimSplitManifest.Part("SOURCES/INSTALL.SWM", 900L),
                WindowsWimSplitManifest.Part("SOURCES/INSTALL3.SWM", 700L)
            ),
            maxPartBytes = 1000L
        )
        assertTrue(result is WindowsWimSplitManifest.Result.Rejected)
    }

    @Test fun rejectsSinglePartAndUnsafeOrWrongDirectoryOutputs() {
        val single = WindowsWimSplitManifest.replaceInstallWim(
            original, listOf(WindowsWimSplitManifest.Part("SOURCES/INSTALL.SWM", 900L))
        )
        assertTrue(single is WindowsWimSplitManifest.Result.Rejected)

        val wrongDirectory = WindowsWimSplitManifest.replaceInstallWim(
            original,
            listOf(
                WindowsWimSplitManifest.Part("TOOLS/INSTALL.SWM", 900L),
                WindowsWimSplitManifest.Part("TOOLS/INSTALL2.SWM", 700L)
            )
        )
        assertTrue(wrongDirectory is WindowsWimSplitManifest.Result.Rejected)
    }

    @Test fun rejectsOversizedAndZeroLengthParts() {
        val oversized = WindowsWimSplitManifest.replaceInstallWim(
            original,
            listOf(
                WindowsWimSplitManifest.Part("SOURCES/INSTALL.SWM", 1001L),
                WindowsWimSplitManifest.Part("SOURCES/INSTALL2.SWM", 700L)
            ),
            maxPartBytes = 1000L
        )
        assertTrue(oversized is WindowsWimSplitManifest.Result.Rejected)

        val empty = WindowsWimSplitManifest.replaceInstallWim(
            original,
            listOf(
                WindowsWimSplitManifest.Part("SOURCES/INSTALL.SWM", 0L),
                WindowsWimSplitManifest.Part("SOURCES/INSTALL2.SWM", 700L)
            ),
            maxPartBytes = 1000L
        )
        assertTrue(empty is WindowsWimSplitManifest.Result.Rejected)
    }

    @Test fun rejectsOutputCollisionAndNonOversizedSource() {
        val collisionSource = original + WindowsFileCopyPlanner.SourceFile("SOURCES/INSTALL2.SWM", 50L)
        val collision = WindowsWimSplitManifest.replaceInstallWim(
            collisionSource,
            listOf(
                WindowsWimSplitManifest.Part("SOURCES/INSTALL.SWM", 900L),
                WindowsWimSplitManifest.Part("SOURCES/INSTALL2.SWM", 700L)
            ),
            maxPartBytes = 1000L
        )
        assertTrue(collision is WindowsWimSplitManifest.Result.Rejected)

        val smallSource = original.map {
            if (it.path.equals("SOURCES/INSTALL.WIM", true)) it.copy(sizeBytes = 500L) else it
        }
        val small = WindowsWimSplitManifest.replaceInstallWim(
            smallSource,
            listOf(
                WindowsWimSplitManifest.Part("SOURCES/INSTALL.SWM", 900L),
                WindowsWimSplitManifest.Part("SOURCES/INSTALL2.SWM", 700L)
            ),
            maxPartBytes = 1000L
        )
        assertTrue(small is WindowsWimSplitManifest.Result.Rejected)
    }
}

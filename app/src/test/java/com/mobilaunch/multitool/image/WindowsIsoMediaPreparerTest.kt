package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test

class WindowsIsoMediaPreparerTest {
    private fun layout() = Fat32Formatter.Layout(
        partitionStartLba = 2048L,
        partitionSectors = 1_048_352L,
        bytesPerSector = 512,
        sectorsPerCluster = 8,
        fatSectors = 1024L,
        dataStartLba = 4128L,
        clusterCount = 130_784L,
        volumeId = 7L
    )

    private fun files(installSize: Long = 1024L) = listOf(
        WindowsFileCopyPlanner.SourceFile("BOOTMGR", 512L),
        WindowsFileCopyPlanner.SourceFile("EFI/BOOT/BOOTX64.EFI", 512L),
        WindowsFileCopyPlanner.SourceFile("EFI/MICROSOFT/BOOT/BCD", 512L),
        WindowsFileCopyPlanner.SourceFile("SOURCES/BOOT.WIM", 2048L),
        WindowsFileCopyPlanner.SourceFile("SOURCES/INSTALL.WIM", installSize)
    )

    @Test fun preparesManifestAllocationAndDirectoryTree() {
        val result = WindowsIsoMediaPreparer.prepare(files(), layout(), safetyReserveBytes = 0L)
        assertTrue("Unexpected preparation result: $result", result is WindowsIsoMediaPreparer.Result.Ready)
        val ready = result as WindowsIsoMediaPreparer.Result.Ready
        assertEquals(5, ready.manifest.files.size)
        assertEquals(5, ready.allocation.files.size)
        assertTrue(ready.directories.directories.any { it.path == "SOURCES" })
        assertTrue(ready.directories.directories.any { it.path == "EFI/BOOT" })
        assertTrue(ready.directories.fatSectorWrites.isNotEmpty())
    }

    @Test fun oversizedWimRequestsFormatAwareSplitBeforeAllocation() {
        val result = WindowsIsoMediaPreparer.prepare(
            files(WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L), layout(), safetyReserveBytes = 0L
        )
        assertTrue("Unexpected preparation result: $result", result is WindowsIsoMediaPreparer.Result.RequiresWimSplit)
        assertEquals(listOf("SOURCES/INSTALL.WIM"),
            (result as WindowsIsoMediaPreparer.Result.RequiresWimSplit).paths)
    }

    @Test fun preparesMediaFromValidatedSplitWimParts() {
        val source = files(WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L)
        val result = WindowsIsoMediaPreparer.prepareWithWimSplit(
            source,
            listOf(
                WindowsWimSplitManifest.Part("SOURCES/INSTALL.SWM", 900L),
                WindowsWimSplitManifest.Part("SOURCES/INSTALL2.SWM", 700L)
            ),
            layout(),
            safetyReserveBytes = 0L
        )
        assertTrue("Unexpected preparation result: $result", result is WindowsIsoMediaPreparer.Result.Ready)
        val ready = result as WindowsIsoMediaPreparer.Result.Ready
        assertFalse(ready.manifest.files.any { it.destinationPath.equals("SOURCES/INSTALL.WIM", true) })
        assertEquals(
            listOf("SOURCES/INSTALL.SWM", "SOURCES/INSTALL2.SWM"),
            ready.manifest.files.filter { it.destinationPath.endsWith(".SWM", true) }
                .map { it.destinationPath }.sorted()
        )
        assertEquals(5_184L, ready.manifest.totalSourceBytes)
        assertEquals(ready.manifest.files.size, ready.allocation.files.size)
    }

    @Test fun splitPayloadCapacityIsCheckedAfterReplacement() {
        val source = files(WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L)
        val result = WindowsIsoMediaPreparer.prepareWithWimSplit(
            source,
            listOf(
                WindowsWimSplitManifest.Part("SOURCES/INSTALL.SWM", 300_000_000L),
                WindowsWimSplitManifest.Part("SOURCES/INSTALL2.SWM", 300_000_000L)
            ),
            layout(),
            safetyReserveBytes = 0L
        )
        assertTrue("Unexpected preparation result: $result", result is WindowsIsoMediaPreparer.Result.Rejected)
        assertTrue((result as WindowsIsoMediaPreparer.Result.Rejected).reason.contains("Insufficient destination space"))
    }

    @Test fun rejectsMissingWindowsBootFiles() {
        val result = WindowsIsoMediaPreparer.prepare(
            listOf(WindowsFileCopyPlanner.SourceFile("SOURCES/INSTALL.WIM", 100L)),
            layout(), safetyReserveBytes = 0L
        )
        assertTrue(result is WindowsIsoMediaPreparer.Result.Rejected)
    }

    @Test fun rejectsImpossiblePartitionGeometry() {
        val bad = layout().copy(partitionSectors = 131_072L)
        val result = WindowsIsoMediaPreparer.prepare(files(), bad, safetyReserveBytes = 0L)
        assertTrue(result is WindowsIsoMediaPreparer.Result.Rejected)
    }

    @Test fun rejectsOversizedEsdInsteadOfByteSplitting() {
        val result = WindowsIsoMediaPreparer.prepare(
            files().filterNot { it.path == "SOURCES/INSTALL.WIM" } +
                WindowsFileCopyPlanner.SourceFile("SOURCES/INSTALL.ESD", WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L),
            layout(), safetyReserveBytes = 0L
        )
        assertTrue(result is WindowsIsoMediaPreparer.Result.Rejected)
    }
}

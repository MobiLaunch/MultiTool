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
        WindowsFileCopyPlanner.SourceFile("SOURCES/BOOT.WIM", 2048L),
        WindowsFileCopyPlanner.SourceFile("SOURCES/INSTALL.WIM", installSize)
    )

    @Test fun preparesUefiTargetPartitionAndVolumeMetadata() {
        val result = WindowsIsoMediaPreparer.prepareTarget(
            files(), 16L * 1024L * 1024L * 1024L, 512,
            WindowsMediaPlanner.Firmware.UEFI, safetyReserveBytes = 0L
        )
        assertTrue("Unexpected target result: $result", result is WindowsIsoMediaPreparer.TargetResult.Ready)
        val ready = result as WindowsIsoMediaPreparer.TargetResult.Ready
        assertEquals(WindowsMediaPlanner.PartitionTable.GPT, ready.mediaPlan.partitionTable)
        assertEquals(5, ready.partitionTable.writes.size)
        assertEquals(6, ready.volumeMetadataWrites.size)
        assertEquals(ready.layout.partitionStartLba, ready.mediaPlan.partitions.single().startLba)
        assertEquals(4, ready.payload.manifest.files.size)
    }

    @Test fun preparesLegacyBiosMbrTarget() {
        val result = WindowsIsoMediaPreparer.prepareTarget(
            files(), 16L * 1024L * 1024L * 1024L, 512,
            WindowsMediaPlanner.Firmware.LEGACY_BIOS, safetyReserveBytes = 0L
        )
        assertTrue("Unexpected target result: $result", result is WindowsIsoMediaPreparer.TargetResult.Ready)
        val ready = result as WindowsIsoMediaPreparer.TargetResult.Ready
        assertEquals(WindowsMediaPlanner.PartitionTable.MBR, ready.mediaPlan.partitionTable)
        assertEquals(1, ready.partitionTable.writes.size)
        assertTrue(ready.mediaPlan.partitions.single().active)
    }

    @Test fun targetPreflightStopsOversizedWimBeforeBuildingPayloadAllocation() {
        val result = WindowsIsoMediaPreparer.prepareTarget(
            files(WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L),
            16L * 1024L * 1024L * 1024L, 512,
            WindowsMediaPlanner.Firmware.UEFI, safetyReserveBytes = 0L
        )
        assertTrue("Unexpected target result: $result", result is WindowsIsoMediaPreparer.TargetResult.RequiresWimSplit)
        assertEquals(listOf("SOURCES/INSTALL.WIM"),
            (result as WindowsIsoMediaPreparer.TargetResult.RequiresWimSplit).paths)
    }

    @Test fun rejectsTargetWithUnsupportedSectorSize() {
        val result = WindowsIsoMediaPreparer.prepareTarget(
            files(), 16L * 1024L * 1024L * 1024L, 1024,
            WindowsMediaPlanner.Firmware.UEFI, safetyReserveBytes = 0L
        )
        assertTrue(result is WindowsIsoMediaPreparer.TargetResult.Rejected)
    }

    @Test fun preparesManifestAllocationAndDirectoryTree() {
        val result = WindowsIsoMediaPreparer.prepare(files(), layout(), safetyReserveBytes = 0L)
        assertTrue("Unexpected preparation result: $result", result is WindowsIsoMediaPreparer.Result.Ready)
        val ready = result as WindowsIsoMediaPreparer.Result.Ready
        assertEquals(4, ready.manifest.files.size)
        assertEquals(4, ready.allocation.files.size)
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

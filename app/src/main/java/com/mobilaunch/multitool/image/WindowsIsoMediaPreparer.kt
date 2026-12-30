package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Turns a validated ISO9660 catalog into the exact manifest, FAT32 allocation and
 * directory plan consumed by UsbMassStorageWriter.writeWindowsFat32Media.
 * It does not open a USB device or perform destructive writes.
 */
object WindowsIsoMediaPreparer {
    sealed class Result {
        data class Ready(
            val manifest: WindowsFileCopyPlanner.Plan,
            val allocation: Fat32FileAllocation.Allocation,
            val directories: Fat32DirectoryTreePlanner.Plan
        ) : Result()
        data class RequiresWimSplit(val paths: List<String>) : Result()
        data class Rejected(val reason: String) : Result()
    }

    /**
     * Plans Windows media after a format-aware WIM splitter has produced real .swm files.
     * The original install.wim is removed from the destination manifest before FAT32
     * capacity, allocation, and directory planning are calculated.
     */
    fun prepareWithWimSplit(
        sourceFiles: List<WindowsFileCopyPlanner.SourceFile>,
        splitParts: List<WindowsWimSplitManifest.Part>,
        layout: Fat32Formatter.Layout,
        safetyReserveBytes: Long = WindowsFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES
    ): Result {
        val replacement = when (val result = WindowsWimSplitManifest.replaceInstallWim(sourceFiles, splitParts)) {
            is WindowsWimSplitManifest.Result.Ready -> result
            is WindowsWimSplitManifest.Result.Rejected -> return Result.Rejected(result.reason)
        }
        return prepare(replacement.sourceFiles, layout, safetyReserveBytes)
    }

    fun prepare(
        catalog: Iso9660FileCatalog,
        layout: Fat32Formatter.Layout,
        safetyReserveBytes: Long = WindowsFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES
    ): Result = try {
        prepare(catalog.sourceFiles(), layout, safetyReserveBytes)
    } catch (failure: IllegalArgumentException) {
        Result.Rejected(failure.message ?: "The ISO file catalog is not safe to copy.")
    }

    fun prepare(
        sourceFiles: List<WindowsFileCopyPlanner.SourceFile>,
        layout: Fat32Formatter.Layout,
        safetyReserveBytes: Long = WindowsFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES
    ): Result {
        return try {
            validateLayout(layout)
            val names = sourceFiles.map { it.path.replace('\\', '/').uppercase(Locale.ROOT) }.toSet()
            val hasBootWim = names.contains("SOURCES/BOOT.WIM")
            val hasInstallPayload = names.contains("SOURCES/INSTALL.WIM") ||
                names.contains("SOURCES/INSTALL.ESD") ||
                names.contains("SOURCES/INSTALL.SWM")
            val hasUefiBootloader = names.contains("EFI/BOOT/BOOTX64.EFI") ||
                names.contains("EFI/BOOT/BOOTAA64.EFI")
            val hasUefiBootConfiguration = names.contains("EFI/MICROSOFT/BOOT/BCD")
            require(hasBootWim && hasInstallPayload && hasUefiBootloader && hasUefiBootConfiguration) {
                "ISO catalog does not contain the required Windows setup payload, UEFI fallback loader, and EFI BCD store."
            }

            val oversizedWim = sourceFiles.filter {
                it.path.replace('\\', '/').trim('/').equals("SOURCES/INSTALL.WIM", true) &&
                    it.sizeBytes > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES
            }.map { it.path }
            if (oversizedWim.isNotEmpty()) return Result.RequiresWimSplit(oversizedWim)
            val oversizedEsd = sourceFiles.firstOrNull {
                it.path.replace('\\', '/').trim('/').equals("SOURCES/INSTALL.ESD", true) &&
                    it.sizeBytes > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES
            }
            require(oversizedEsd == null) {
                "Oversized install.esd requires verified ESD-to-WIM conversion; it cannot be byte-split."
            }
            val clusterBytes = Math.multiplyExact(layout.bytesPerSector.toLong(), layout.sectorsPerCluster.toLong())
            val availableBytes = Math.multiplyExact(layout.clusterCount - 1L, clusterBytes)
            val planned = WindowsFileCopyPlanner.plan(
                sourceFiles = sourceFiles,
                availableBytes = availableBytes,
                safetyReserveBytes = safetyReserveBytes
            )
            val manifest = when (planned) {
                is WindowsFileCopyPlanner.Result.Ready -> planned.plan
                is WindowsFileCopyPlanner.Result.Rejected -> return Result.Rejected(planned.reason)
            }
            if (manifest.splitWimFiles.isNotEmpty()) return Result.RequiresWimSplit(manifest.splitWimFiles)

            val allocation = Fat32FileAllocation.allocate(layout, manifest.files)
            val directories = Fat32DirectoryTreePlanner.plan(layout, allocation)
            Result.Ready(manifest, allocation, directories)
        } catch (failure: ArithmeticException) {
            Result.Rejected("Windows FAT32 media plan exceeds supported size arithmetic.")
        } catch (failure: IllegalArgumentException) {
            Result.Rejected(failure.message ?: "Windows FAT32 media could not be planned.")
        }
    }

    private fun validateLayout(layout: Fat32Formatter.Layout) {
        require(layout.bytesPerSector in setOf(512, 1024, 2048, 4096))
        require(layout.sectorsPerCluster > 0 && layout.fatSectors > 0 && layout.clusterCount >= 65_525L)
        val fatEntryBytes = Math.multiplyExact(Math.addExact(layout.clusterCount, 2L), 4L)
        val requiredFatSectors = Math.addExact(fatEntryBytes, layout.bytesPerSector - 1L) / layout.bytesPerSector
        require(layout.fatSectors >= requiredFatSectors) {
            "FAT32 allocation table is too small for the declared cluster count."
        }
        require(layout.partitionStartLba >= 0L && layout.partitionSectors > 0L)
        val partitionEnd = Math.addExact(layout.partitionStartLba, layout.partitionSectors)
        val expectedDataStart = Math.addExact(layout.partitionStartLba,
            Math.addExact(32L, Math.multiplyExact(2L, layout.fatSectors)))
        require(layout.dataStartLba == expectedDataStart)
        val fatEntryCapacity = Math.multiplyExact(layout.fatSectors, (layout.bytesPerSector / 4).toLong())
        require(fatEntryCapacity >= layout.clusterCount + 2L) {
            "FAT32 allocation table is too small for the declared data-cluster count."
        }
        val dataSectors = layout.partitionSectors - 32L - Math.multiplyExact(2L, layout.fatSectors)
        require(dataSectors > 0L && dataSectors / layout.sectorsPerCluster == layout.clusterCount) {
            "FAT32 cluster count does not match the partition geometry."
        }
        val lastClusterLba = Fat32FileAllocation.clusterToLba(layout, layout.clusterCount + 1L)
        require(Math.addExact(lastClusterLba, layout.sectorsPerCluster.toLong()) <= partitionEnd) {
            "FAT32 cluster geometry extends beyond the target partition."
        }
    }
}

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

    sealed class TargetResult {
        data class Ready(
            val mediaPlan: WindowsMediaPlanner.Plan,
            val partitionTable: PartitionTableImage.Image,
            val layout: Fat32Formatter.Layout,
            val volumeMetadataWrites: List<PartitionTableImage.SectorWrite>,
            val payload: Result.Ready
        ) : TargetResult()
        data class RequiresWimSplit(val paths: List<String>) : TargetResult()
        data class Rejected(val reason: String) : TargetResult()
    }

    /** Builds partition-table, FAT32-format and payload plans from a Windows ISO and USB capacity. */
    fun prepareTarget(
        sourceFiles: List<WindowsFileCopyPlanner.SourceFile>,
        targetBytes: Long,
        logicalSectorBytes: Int,
        firmware: WindowsMediaPlanner.Firmware,
        safetyReserveBytes: Long = WindowsFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES
    ): TargetResult {
        val installWim = sourceFiles.singleOrNull {
            it.path.substringAfterLast('/').equals("install.wim", true)
        }?.sizeBytes
        val installEsd = sourceFiles.singleOrNull {
            it.path.substringAfterLast('/').equals("install.esd", true)
        }?.sizeBytes
        val planned = WindowsMediaPlanner.plan(WindowsMediaPlanner.Request(
            targetBytes = targetBytes,
            logicalSectorBytes = logicalSectorBytes,
            firmware = firmware,
            fileSystem = WindowsMediaPlanner.FileSystem.FAT32,
            installWimBytes = installWim,
            installEsdBytes = installEsd
        ))
        val mediaPlan = when (planned) {
            is WindowsMediaPlanner.Result.Ready -> planned.plan
            is WindowsMediaPlanner.Result.Rejected -> return TargetResult.Rejected(planned.reason)
        }
        if (mediaPlan.splitInstallWim) {
            return TargetResult.RequiresWimSplit(sourceFiles.filter {
                it.path.substringAfterLast('/').equals("install.wim", true) &&
                    it.sizeBytes > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES
            }.map { it.path })
        }
        return try {
            val (layout, volumeWrites) = Fat32Formatter.build(mediaPlan)
            val partitionTable = PartitionTableImage.build(mediaPlan)
            when (val payload = prepare(sourceFiles, layout, safetyReserveBytes)) {
                is Result.Ready -> TargetResult.Ready(mediaPlan, partitionTable, layout, volumeWrites, payload)
                is Result.RequiresWimSplit -> TargetResult.RequiresWimSplit(payload.paths)
                is Result.Rejected -> TargetResult.Rejected(payload.reason)
            }
        } catch (failure: ArithmeticException) {
            TargetResult.Rejected("Windows media target geometry exceeds supported size arithmetic.")
        } catch (failure: IllegalArgumentException) {
            TargetResult.Rejected(failure.message ?: "Windows media target could not be prepared.")
        }
    }

    fun prepareTarget(
        catalog: Iso9660FileCatalog,
        targetBytes: Long,
        logicalSectorBytes: Int,
        firmware: WindowsMediaPlanner.Firmware,
        safetyReserveBytes: Long = WindowsFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES
    ): TargetResult = try {
        prepareTarget(catalog.sourceFiles(), targetBytes, logicalSectorBytes, firmware, safetyReserveBytes)
    } catch (failure: IllegalArgumentException) {
        TargetResult.Rejected(failure.message ?: "The ISO catalog is not safe to use as a Windows source.")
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
            val hasInstallPayload = names.contains("SOURCES/INSTALL.WIM") || names.contains("SOURCES/INSTALL.ESD")
            val hasBootManager = names.contains("BOOTMGR") || names.contains("EFI/BOOT/BOOTX64.EFI") ||
                names.contains("EFI/BOOT/BOOTAA64.EFI")
            require(hasBootWim && hasInstallPayload && hasBootManager) {
                "ISO catalog does not contain the required Windows setup payload and boot files."
            }

            val oversizedWim = sourceFiles.filter {
                it.path.substringAfterLast('/').equals("install.wim", true) &&
                    it.sizeBytes > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES
            }.map { it.path }
            if (oversizedWim.isNotEmpty()) return Result.RequiresWimSplit(oversizedWim)
            val oversizedEsd = sourceFiles.firstOrNull {
                it.path.substringAfterLast('/').equals("install.esd", true) &&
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

package com.mobilaunch.multitool.image

import java.io.InputStream

/**
 * Builds a complete, non-destructive UEFI Windows USB plan from an ISO catalog and target geometry.
 * The returned plan includes GPT/ESP metadata, FAT32 geometry and the validated file allocation.
 */
object WindowsUsbMediaPreparer {
    sealed class Result {
        data class Ready(
            val partitionPlan: WindowsMediaPlanner.Plan,
            val partitionTable: PartitionTableImage.Image,
            val fat32Layout: Fat32Formatter.Layout,
            val fat32MetadataWrites: List<PartitionTableImage.SectorWrite>,
            val windowsFiles: WindowsIsoMediaPreparer.Result.Ready,
            val warnings: List<String>,
            private val sourceCatalog: Iso9660FileCatalog? = null
        ) : Result() {
            /** Opens the exact source extent associated with a planned destination file. */
            fun openSource(file: WindowsFileCopyPlanner.PlannedFile): InputStream {
                val catalog = requireNotNull(sourceCatalog) {
                    "This plan was prepared from a file list only; an ISO catalog is required to open source streams."
                }
                val planned = windowsFiles.manifest.files.singleOrNull {
                    it.destinationPath.equals(file.destinationPath, true)
                } ?: throw IllegalArgumentException("File is not part of this prepared Windows media plan.")
                require(planned == file) { "Source file metadata differs from the prepared manifest." }
                return catalog.open(planned.sourcePath)
            }
        }
        data class RequiresWimSplit(val paths: List<String>) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun prepare(
        catalog: Iso9660FileCatalog,
        targetBytes: Long,
        logicalSectorBytes: Int,
        safetyReserveBytes: Long = WindowsFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES
    ): Result {
        return try {
            val udfSizes = catalog.udfFileSizes()
            val udfPathKeys = udfSizes.keys.map { it.replace('\\', '/').trim('/').lowercase(java.util.Locale.ROOT) }
            if (udfPathKeys.size != udfPathKeys.distinct().size) {
                return Result.Rejected("UDF metadata contains duplicate case-insensitive paths.")
            }
            if (udfSizes.values.any { it < 0L }) {
                return Result.Rejected("UDF metadata contains a negative file size.")
            }
            val oversizedWim = udfSizes.entries.firstOrNull {
                it.key.replace('\\', '/').trim('/').equals("SOURCES/INSTALL.WIM", true) &&
                    it.value > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES
            }
            if (oversizedWim != null) return Result.RequiresWimSplit(listOf("SOURCES/INSTALL.WIM"))
            val oversizedEsd = udfSizes.entries.firstOrNull {
                it.key.replace('\\', '/').trim('/').equals("SOURCES/INSTALL.ESD", true) &&
                    it.value > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES
            }
            if (oversizedEsd != null) {
                return Result.Rejected("UDF install.esd exceeds FAT32's per-file limit and requires verified ESD-to-WIM conversion.")
            }
            val sources = catalog.sourceFiles()
            when (val result = prepare(
                sources, targetBytes, logicalSectorBytes, safetyReserveBytes,
                udfFileSizes = udfSizes
            )) {
                is Result.Ready -> result.copy(sourceCatalog = catalog)
                else -> result
            }
        } catch (failure: Exception) {
            Result.Rejected(
                "ISO/UDF metadata could not be safely validated: " +
                    (failure.message ?: failure.javaClass.simpleName)
            )
        }
    }

    fun prepare(
        sourceFiles: List<WindowsFileCopyPlanner.SourceFile>,
        targetBytes: Long,
        logicalSectorBytes: Int,
        safetyReserveBytes: Long = WindowsFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES,
        firmware: WindowsMediaPlanner.Firmware = WindowsMediaPlanner.Firmware.UEFI,
        udfFileSizes: Map<String, Long> = emptyMap()
    ): Result {
        if (firmware != WindowsMediaPlanner.Firmware.UEFI) {
            return Result.Rejected("Legacy BIOS boot-sector installation is not implemented yet; use UEFI media for now.")
        }
        return try {
            val installWimFile = sourceFiles.firstOrNull { it.path.equals("SOURCES/INSTALL.WIM", true) }
            val installEsdFile = sourceFiles.firstOrNull { it.path.equals("SOURCES/INSTALL.ESD", true) }
            val udfWim = udfFileSizes.entries.firstOrNull { it.key.equals("SOURCES/INSTALL.WIM", true) }?.value
            val udfEsd = udfFileSizes.entries.firstOrNull { it.key.equals("SOURCES/INSTALL.ESD", true) }?.value
            if (udfWim != null && udfWim > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES) {
                return Result.RequiresWimSplit(listOf("SOURCES/INSTALL.WIM"))
            }
            if (udfEsd != null && udfEsd > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES) {
                return Result.Rejected("UDF install.esd exceeds FAT32's per-file limit and requires verified ESD-to-WIM conversion.")
            }
            if (installWimFile?.sizeBytes == WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES && udfWim == null) {
                return Result.Rejected("ISO9660 install.wim is at the 32-bit size ceiling and no verified UDF size is available; refusing to copy a potentially truncated payload.")
            }
            // UDF is an independent view of the same ISO filesystem. Compare every
            // overlapping path, not just install.wim/esd, before trusting ISO extents.
            val udfByPath = linkedMapOf<String, Long>()
            for ((path, size) in udfFileSizes) {
                val normalizedPath = path.replace('\\', '/').trim('/')
                if (normalizedPath.isBlank() || size < 0L) {
                    return Result.Rejected("UDF metadata contains an invalid path or negative file size.")
                }
                val key = normalizedPath.lowercase(java.util.Locale.ROOT)
                val previous = udfByPath.putIfAbsent(key, size)
                if (previous != null) {
                    return Result.Rejected("UDF metadata contains a duplicate case-insensitive path: $normalizedPath.")
                }
            }
            for (source in sourceFiles) {
                val key = source.path.replace('\\', '/').trim('/').lowercase(java.util.Locale.ROOT)
                val udfSize = udfByPath[key] ?: continue
                if (udfSize != source.sizeBytes) {
                    return Result.Rejected("ISO9660 and UDF file sizes differ for ${source.path}; refusing to copy an ambiguous source extent.")
                }
            }
            val installWim = installWimFile?.sizeBytes
            val installEsd = installEsdFile?.sizeBytes
            val planned = WindowsMediaPlanner.plan(
                WindowsMediaPlanner.Request(
                    targetBytes = targetBytes,
                    logicalSectorBytes = logicalSectorBytes,
                    firmware = firmware,
                    fileSystem = WindowsMediaPlanner.FileSystem.FAT32,
                    installWimBytes = installWim,
                    installEsdBytes = installEsd
                )
            )
            val mediaPlan = when (planned) {
                is WindowsMediaPlanner.Result.Ready -> planned.plan
                is WindowsMediaPlanner.Result.Rejected -> return Result.Rejected(planned.reason)
            }
            if (mediaPlan.splitInstallWim) {
                return Result.RequiresWimSplit(
                    sourceFiles.filter { it.path.equals("SOURCES/INSTALL.WIM", true) }.map { it.path }
                )
            }
            val partitionTable = PartitionTableImage.build(mediaPlan)
            val (layout, fatMetadata) = Fat32Formatter.build(mediaPlan)
            val prepared = when (val result = WindowsIsoMediaPreparer.prepare(
                sourceFiles, layout, safetyReserveBytes
            )) {
                is WindowsIsoMediaPreparer.Result.Ready -> result
                is WindowsIsoMediaPreparer.Result.RequiresWimSplit -> return Result.RequiresWimSplit(result.paths)
                is WindowsIsoMediaPreparer.Result.Rejected -> return Result.Rejected(result.reason)
            }
            Result.Ready(
                mediaPlan, partitionTable, layout, fatMetadata, prepared,
                mediaPlan.warnings + "UEFI bootability still requires physical firmware and USB validation."
            )
        } catch (failure: ArithmeticException) {
            Result.Rejected("Windows USB plan exceeds supported size arithmetic.")
        } catch (failure: IllegalArgumentException) {
            Result.Rejected(failure.message ?: "Windows USB media could not be prepared.")
        }
    }
}
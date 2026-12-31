package com.mobilaunch.multitool.image

import java.io.InputStream

/**
 * Builds a complete, non-destructive UEFI Windows USB plan from an ISO catalog and target geometry.
 * The returned plan includes GPT/ESP metadata, FAT32 geometry and the validated file allocation.
 */
object WindowsUsbMediaPreparer {
    data class StagedSource(
        val destinationPath: String,
        val sizeBytes: Long,
        val open: () -> InputStream
    )

    sealed class Result {
        data class Ready(
            val partitionPlan: WindowsMediaPlanner.Plan,
            val partitionTable: PartitionTableImage.Image,
            val fat32Layout: Fat32Formatter.Layout,
            val fat32MetadataWrites: List<PartitionTableImage.SectorWrite>,
            val windowsFiles: WindowsIsoMediaPreparer.Result.Ready,
            val warnings: List<String>,
            private val sourceCatalog: Iso9660FileCatalog? = null,
            private val stagedSources: Map<String, StagedSource> = emptyMap()
        ) : Result() {
            /** Opens the exact source extent associated with a planned destination file. */
            fun openSource(file: WindowsFileCopyPlanner.PlannedFile): InputStream {
                val planned = windowsFiles.manifest.files.singleOrNull {
                    it.destinationPath.equals(file.destinationPath, true)
                } ?: throw IllegalArgumentException("File is not part of this prepared Windows media plan.")
                require(planned == file) { "Source file metadata differs from the prepared manifest." }
                val staged = stagedSources[file.destinationPath.lowercase(java.util.Locale.ROOT)]
                if (staged != null) {
                    require(staged.sizeBytes == file.sizeBytes) {
                        "Staged source metadata differs from the prepared manifest."
                    }
                    return staged.open()
                }
                val catalog = requireNotNull(sourceCatalog) {
                    "This plan has no staged source for ${file.destinationPath} and no ISO catalog is available."
                }
                return catalog.open(planned.sourcePath)
            }

            /** Attaches completed SWM streams. Every planned INSTALL*.SWM entry must match exactly. */
            fun withStagedWimParts(parts: List<StagedSource>): Ready {
                val expected = windowsFiles.manifest.files.filter {
                    it.destinationPath.matches(Regex("(?i)^SOURCES/INSTALL([2-9]|[1-9][0-9]*)?\\.SWM$"))
                }
                require(expected.size >= 2) { "The prepared media manifest does not contain a split Windows install payload." }
                val byPath = linkedMapOf<String, StagedSource>()
                for (part in parts) {
                    val normalized = WindowsFileCopyPlanner.normalizeWindowsPath(part.destinationPath)
                        ?: throw IllegalArgumentException("Unsafe staged WIM part path: ${part.destinationPath}")
                    val key = normalized.lowercase(java.util.Locale.ROOT)
                    require(byPath.putIfAbsent(key, part.copy(destinationPath = normalized)) == null) {
                        "Duplicate staged WIM part: $normalized"
                    }
                    require(part.sizeBytes > 0L && part.sizeBytes <= WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES) {
                        "Staged WIM part has an invalid FAT32-compatible size: $normalized"
                    }
                }
                require(byPath.keys == expected.map { it.destinationPath.lowercase(java.util.Locale.ROOT) }.toSet()) {
                    "Staged WIM sources must exactly match every INSTALL*.SWM entry in the prepared manifest."
                }
                for (file in expected) {
                    require(byPath.getValue(file.destinationPath.lowercase(java.util.Locale.ROOT)).sizeBytes == file.sizeBytes) {
                        "Staged WIM source size differs from the prepared manifest for ${file.destinationPath}."
                    }
                }
                return copy(stagedSources = byPath)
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

    /**
     * Replaces the ISO's oversized install.wim with native-generated SWM streams,
     * preserving the original ISO catalog for every other Windows setup file.
     */
    fun prepareWithWimSplit(
        catalog: Iso9660FileCatalog,
        targetBytes: Long,
        logicalSectorBytes: Int,
        stagedParts: List<StagedSource>,
        safetyReserveBytes: Long = WindowsFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES
    ): Result {
        return try {
            val udfSizes = catalog.udfFileSizes()
            prepareWithWimSplit(
                catalog.sourceFiles(), targetBytes, logicalSectorBytes, stagedParts,
                safetyReserveBytes, udfSizes
            ).let { result ->
                if (result is Result.Ready) result.copy(sourceCatalog = catalog) else result
            }
        } catch (failure: Exception) {
            Result.Rejected("Windows ISO WIM split preparation failed safely: " +
                (failure.message ?: failure.javaClass.simpleName))
        }
    }

    /** Runs the native wimlib engine when a UDF-backed install.wim exceeds FAT32's file limit. */
    fun prepareWithNativeWimSplit(
        catalog: Iso9660FileCatalog,
        targetBytes: Long,
        logicalSectorBytes: Int,
        sourceStagingDirectory: java.io.File,
        splitOutputDirectory: java.io.File,
        safetyReserveBytes: Long = WindowsFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES,
        maxPartBytes: Long = WindowsFileCopyPlanner.DEFAULT_WIM_PART_BYTES,
        engine: WimlibNativeEngine = WimlibNativeEngine(),
        shouldCancel: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Result {
        return try {
            val installWim = catalog.sourceFiles().singleOrNull {
                it.path.equals("SOURCES/INSTALL.WIM", true)
            } ?: return prepare(catalog, targetBytes, logicalSectorBytes, safetyReserveBytes)
            if (installWim.sizeBytes <= WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES) {
                return prepare(catalog, targetBytes, logicalSectorBytes, safetyReserveBytes)
            }
            val stagedParts = engine.split(
                catalog.open(installWim.path), installWim.sizeBytes,
                sourceStagingDirectory, splitOutputDirectory, maxPartBytes, shouldCancel, onProgress
            )
            prepareWithWimSplit(catalog, targetBytes, logicalSectorBytes, stagedParts, safetyReserveBytes)
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.Rejected("Native install.wim splitting failed safely: " +
                (failure.message ?: failure.javaClass.simpleName))
        }
    }

    /** Source-manifest overload used by deterministic tests and non-ISO callers. */
    fun prepareWithWimSplit(
        sourceFiles: List<WindowsFileCopyPlanner.SourceFile>,
        targetBytes: Long,
        logicalSectorBytes: Int,
        stagedParts: List<StagedSource>,
        safetyReserveBytes: Long = WindowsFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES,
        udfFileSizes: Map<String, Long> = emptyMap()
    ): Result {
        val udfWim = udfFileSizes.entries.firstOrNull {
            it.key.replace('\\', '/').trim('/').equals("SOURCES/INSTALL.WIM", true)
        }?.value
        val adjustedSources = sourceFiles.map { source ->
            if (source.path.equals("SOURCES/INSTALL.WIM", true) &&
                source.sizeBytes == WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES &&
                udfWim != null && udfWim > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES
            ) source.copy(sizeBytes = udfWim) else source
        }
        val metadata = stagedParts.map { WindowsWimSplitManifest.Part(it.destinationPath, it.sizeBytes) }
        val replacement = when (val result = WindowsWimSplitManifest.replaceInstallWim(adjustedSources, metadata)) {
            is WindowsWimSplitManifest.Result.Ready -> result
            is WindowsWimSplitManifest.Result.Rejected -> return Result.Rejected(result.reason)
        }
        val udfWithoutOriginalWim = udfFileSizes.filterKeys {
            !it.replace('\\', '/').trim('/').equals("SOURCES/INSTALL.WIM", true)
        }
        return when (val prepared = prepare(
            replacement.sourceFiles, targetBytes, logicalSectorBytes, safetyReserveBytes,
            udfFileSizes = udfWithoutOriginalWim
        )) {
            is Result.Ready -> try {
                prepared.withStagedWimParts(stagedParts)
            } catch (failure: IllegalArgumentException) {
                Result.Rejected(failure.message ?: "Staged WIM output does not match the Windows media manifest.")
            }
            else -> prepared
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
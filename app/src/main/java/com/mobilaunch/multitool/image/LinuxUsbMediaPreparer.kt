package com.mobilaunch.multitool.image

import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Builds a non-destructive x64 UEFI Linux FAT32 media plan from an inspected ISO.
 * This prepares a partition and copies the ISO's files; it does not install GRUB
 * or certify that firmware can boot the resulting volume.
 */
object LinuxUsbMediaPreparer {
    data class ResultReady(
        val profile: LinuxIsoCompatibilityCatalog.Profile,
        val readiness: LinuxInstallerWorkflow.Readiness.Ready,
        val partitionPlan: WindowsMediaPlanner.Plan,
        val partitionTable: PartitionTableImage.Image,
        val fat32Layout: Fat32Formatter.Layout,
        val fat32MetadataWrites: List<PartitionTableImage.SectorWrite>,
        val allocation: Fat32FileAllocation.Allocation,
        val directories: Fat32DirectoryTreePlanner.Plan,
        val warnings: List<String>,
        val efiBootInventory: LinuxEfiBootChainAuditor.Inventory,
        private val sourceCatalog: Iso9660FileCatalog
    ) {
        fun openSource(file: LinuxFileCopyPlanner.PlannedFile): InputStream {
            val planned = readiness.plan.files.singleOrNull {
                it.destinationPath.equals(file.destinationPath, ignoreCase = true)
            } ?: throw IllegalArgumentException("File is not part of this prepared Linux media plan.")
            require(planned == file) { "Linux source metadata differs from the prepared manifest." }
            return sourceCatalog.open(planned.sourcePath)
        }
    }

    sealed class Preparation {
        data class Ready(val media: ResultReady) : Preparation()
        data class Rejected(val reason: String) : Preparation()
    }

    fun prepare(
        catalog: Iso9660FileCatalog,
        targetBytes: Long,
        logicalSectorBytes: Int,
        safetyReserveBytes: Long = LinuxFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES
    ): Preparation {
        return try {
            require(logicalSectorBytes > 0 && targetBytes > 0L && targetBytes % logicalSectorBytes == 0L) {
                "USB capacity is not aligned to its logical sector size."
            }
            val isoSources = catalog.sourceFiles()
            val sourceFiles = isoSources.map { LinuxFileCopyPlanner.SourceFile(it.path, it.sizeBytes) }
            val profile = LinuxIsoCompatibilityCatalog.inspect(sourceFiles.map { it.path })
            val grubConfigs = sourceFiles.filter {
                it.path.replace('\\', '/').trim('/').equals("boot/grub/grub.cfg", ignoreCase = true)
            }
            if (grubConfigs.size != 1) {
                return Preparation.Rejected("The ISO must contain exactly one boot/grub/grub.cfg for the initial audited Linux path.")
            }
            val config = readConfiguration(catalog.open(grubConfigs.single().path), 1024 * 1024)
            val grubConfigContents = linkedMapOf(grubConfigs.single().path to config)
            val additionalConfigCandidates = sourceFiles.filter {
                val path = it.path.replace('\\', '/')
                (path.substringAfterLast('/').equals("grub.cfg", true) ||
                    path.substringAfterLast('/').equals("grub.conf", true)) &&
                    !path.equals(grubConfigs.single().path, true)
            }
            val configScanTruncated = additionalConfigCandidates.size > 31
            for (candidate in additionalConfigCandidates.take(31)) {
                grubConfigContents[candidate.path] = readConfiguration(catalog.open(candidate.path), 1024 * 1024)
            }
            val grubDependencyAudit = LinuxGrubDependencyAuditor.inspect(
                sourceFiles, grubConfigContents, configurationScanTruncated = configScanTruncated
            )
            // Keep aggregate EFI header reads bounded, not merely each individual read.
            // Candidates outside either budget remain absent from the map and are surfaced
            // by the auditor as unparsed rather than silently treated as inspected.
            val efiCandidates = sourceFiles.filter {
                it.path.startsWith("EFI/", ignoreCase = true) && it.path.substringAfterLast('/').endsWith(".efi", true)
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.path })
            val efiPeInspections = linkedMapOf<String, LinuxEfiPeCoffInspector.Result>()
            var efiHeaderBudgetRemaining = MAX_EFI_HEADER_SCAN_BYTES
            for ((index, file) in efiCandidates.withIndex()) {
                if (index >= MAX_EFI_EXECUTABLES_TO_PARSE || efiHeaderBudgetRemaining <= 0L) break
                val readLimit = minOf(MAX_EFI_HEADER_BYTES_PER_FILE.toLong(), efiHeaderBudgetRemaining).toInt()
                val header = readHeader(catalog.open(file.path), readLimit)
                efiHeaderBudgetRemaining -= header.size.toLong()
                efiPeInspections[file.path] = LinuxEfiPeCoffInspector.inspect(header, file.sizeBytes)
            }
            val efiInventory = when (val audit = LinuxEfiBootChainAuditor.inspect(sourceFiles, efiPeInspections)) {
                is LinuxEfiBootChainAuditor.Result.Inspected -> audit.inventory
                is LinuxEfiBootChainAuditor.Result.Rejected -> return Preparation.Rejected(audit.reason)
            }
            val partitionPlan = when (val result = WindowsMediaPlanner.plan(
                WindowsMediaPlanner.Request(
                    targetBytes = targetBytes,
                    logicalSectorBytes = logicalSectorBytes,
                    firmware = WindowsMediaPlanner.Firmware.UEFI,
                    fileSystem = WindowsMediaPlanner.FileSystem.FAT32
                )
            )) {
                is WindowsMediaPlanner.Result.Ready -> result.plan
                is WindowsMediaPlanner.Result.Rejected -> return Preparation.Rejected(result.reason)
            }
            val partition = partitionPlan.partitions.single()
            val readiness = when (val result = LinuxInstallerWorkflow.evaluate(
                profile = profile,
                sourceFiles = sourceFiles,
                targetBytes = partition.sizeBytes,
                selection = LinuxInstallerWorkflow.Selection(),
                safetyReserveBytes = safetyReserveBytes,
                bootConfigurationContents = mapOf(grubConfigs.single().path to config)
            )) {
                is LinuxInstallerWorkflow.Readiness.Ready -> result
                is LinuxInstallerWorkflow.Readiness.Blocked -> return Preparation.Rejected(result.reason)
            }
            val partitionTable = PartitionTableImage.build(partitionPlan)
            val (layout, metadataWrites) = Fat32Formatter.build(partitionPlan)
            val allocation = Fat32FileAllocation.allocateLinux(layout, readiness.plan.files)
            val directories = Fat32DirectoryTreePlanner.plan(layout, allocation)
            Preparation.Ready(
                ResultReady(
                    profile, readiness, partitionPlan, partitionTable, layout, metadataWrites,
                    allocation, directories,
                    partitionPlan.warnings + listOf(
                        efiInventory.summary,
                        when (grubDependencyAudit) {
                            is LinuxGrubDependencyAuditor.Result.Inspected -> grubDependencyAudit.inventory.summary
                            is LinuxGrubDependencyAuditor.Result.Rejected -> "GRUB dependency audit incomplete: ${grubDependencyAudit.reason}"
                        },
                        "Linux files are copied to a GPT/FAT32 UEFI partition. EFI inventory is informational; runtime GRUB dependencies and distro-specific boot-chain reproduction are not verified.",
                        "A successful write verifies source and device data, not firmware bootability."
                    ),
                    efiInventory,
                    catalog
                )
            )
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Preparation.Rejected(
                "Linux ISO could not be safely prepared: " +
                    (failure.message ?: failure.javaClass.simpleName)
            )
        }
    }

    private const val MAX_EFI_HEADER_BYTES_PER_FILE = 1024 * 1024
    private const val MAX_EFI_HEADER_SCAN_BYTES = 16L * 1024L * 1024L
    private const val MAX_EFI_EXECUTABLES_TO_PARSE = 32

    private fun readHeader(input: InputStream, maxBytes: Int): ByteArray {
        input.use { source ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (output.size() < maxBytes) {
                val count = source.read(buffer, 0, minOf(buffer.size, maxBytes - output.size()))
                if (count < 0) break
                if (count == 0) continue
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }
    }

    private fun readConfiguration(input: InputStream, maxBytes: Int): String {
        input.use { source ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                require(output.size() <= maxBytes - count) {
                    "GRUB configuration exceeds the 1 MiB audit limit."
                }
                output.write(buffer, 0, count)
            }
            return output.toString(StandardCharsets.UTF_8.name())
        }
    }
}

package com.mobilaunch.multitool.usb

import com.mobilaunch.multitool.image.Fat32DirectoryTreePlanner
import com.mobilaunch.multitool.image.Fat32FileAllocation
import com.mobilaunch.multitool.image.Fat32FileDataWriter
import com.mobilaunch.multitool.image.Fat32Formatter
import com.mobilaunch.multitool.image.WindowsFileCopyPlanner
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * Coordinates a complete FAT32 Windows payload write:
 * format, stream and verify every file, write directory data, then commit mirrored FAT chains.
 */
object Fat32WindowsMediaPipeline {
    data class Result(
        val format: UsbMassStorageWriter.Fat32FormatResult,
        val files: List<Fat32FileDataWriter.Result>,
        val directoryCommit: UsbMassStorageWriter.Fat32DirectoryCommitResult,
        val sourceSha256ByDestinationPath: Map<String, String>
    ) {
        val sourceBytesWritten: Long get() = files.sumOf { it.sourceBytes }
        val fileBytesVerified: Long get() = files.sumOf { it.deviceBytesVerified }
    }

    fun execute(
        layout: Fat32Formatter.Layout,
        metadataWrites: List<com.mobilaunch.multitool.image.PartitionTableImage.SectorWrite>,
        manifest: WindowsFileCopyPlanner.Plan,
        allocation: Fat32FileAllocation.Allocation,
        directories: Fat32DirectoryTreePlanner.Plan,
        openSource: (WindowsFileCopyPlanner.PlannedFile) -> InputStream,
        formatVolume: (Fat32Formatter.Layout, List<com.mobilaunch.multitool.image.PartitionTableImage.SectorWrite>, () -> Boolean, (Long, Long) -> Unit) -> UsbMassStorageWriter.Fat32FormatResult,
        writeFile: (Fat32Formatter.Layout, Fat32FileAllocation.FileChain, InputStream, () -> Boolean, (Long, Long) -> Unit) -> Fat32FileDataWriter.Result,
        commitDirectories: (Fat32Formatter.Layout, Fat32DirectoryTreePlanner.Plan, () -> Boolean, (Long, Long) -> Unit) -> UsbMassStorageWriter.Fat32DirectoryCommitResult,
        shouldCancel: () -> Boolean = { false },
        onProgress: (String, Long, Long) -> Unit = { _, _, _ -> }
    ): Result {
        validatePlans(layout, manifest, allocation, directories)
        fun checkCancelled() {
            if (shouldCancel()) throw CancellationException("Windows FAT32 media creation cancelled.")
        }

        // Validate every source stream before the first destructive operation.
        val preflight = WindowsSourcePreflight.inspect(manifest, openSource, shouldCancel) { stage, done, total ->
            onProgress(stage, done, total)
        }
        checkCancelled()
        val formatResult = formatVolume(layout, metadataWrites, shouldCancel) { done, total ->
            onProgress("format", done, total)
        }

        val chains = allocation.files.associateBy { it.path.lowercase(Locale.ROOT) }
        val fileResults = ArrayList<Fat32FileDataWriter.Result>(manifest.files.size)
        for (file in manifest.files) {
            checkCancelled()
            val chain = chains.getValue(file.destinationPath.lowercase(Locale.ROOT))
            openSource(file).use { input ->
                val result = writeFile(layout, chain, input, shouldCancel) { done, total ->
                    onProgress("file:${file.destinationPath}", done, total)
                }
                require(result.sourceBytes == file.sizeBytes) {
                    "Copied byte count does not match the planned source size for ${file.destinationPath}."
                }
                require(result.sourceSha256 == result.deviceSha256) {
                    "Read-back verification failed for ${file.destinationPath}."
                }
                val expectedHash = preflight.sha256ByDestinationPath.getValue(file.destinationPath.lowercase(Locale.ROOT))
                require(result.sourceSha256 == expectedHash) {
                    "Source content changed after preflight for ${file.destinationPath}; destination will not be committed."
                }
                fileResults += result
            }
        }

        checkCancelled()
        val directoryResult = commitDirectories(layout, directories, shouldCancel) { done, total ->
            onProgress("directories-and-FAT", done, total)
        }
        return Result(formatResult, fileResults, directoryResult, preflight.sha256ByDestinationPath)
    }

    private fun validatePlans(
        layout: Fat32Formatter.Layout,
        manifest: WindowsFileCopyPlanner.Plan,
        allocation: Fat32FileAllocation.Allocation,
        directories: Fat32DirectoryTreePlanner.Plan
    ) {
        require(layout.bytesPerSector in setOf(512, 1024, 2048, 4096) && layout.sectorsPerCluster > 0)
        require(manifest.files.isNotEmpty()) { "Windows file manifest is empty." }
        val manifestBytes = manifest.files.fold(0L) { sum, file -> Math.addExact(sum, file.sizeBytes) }
        require(manifestBytes == manifest.totalSourceBytes) { "Windows manifest byte total is inconsistent." }
        require(manifest.requiredFreeBytes >= manifest.totalSourceBytes && manifest.availableBytes >= manifest.requiredFreeBytes) {
            "Windows manifest capacity preflight is inconsistent."
        }
        require(manifest.files.map { it.destinationPath.lowercase(Locale.ROOT) }.distinct().size == manifest.files.size) {
            "Windows manifest contains duplicate destination paths."
        }
        require(manifest.files.size == allocation.files.size) {
            "Windows file manifest and FAT32 allocation contain different file counts."
        }
        require(manifest.splitWimFiles.isEmpty()) {
            "This Windows source requires WIM-aware splitting before FAT32 copying; byte-streaming the original install.wim is not safe."
        }
        require(manifest.files.all { it.sizeBytes <= WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES }) {
            "A planned file exceeds FAT32's 4 GiB per-file limit."
        }
        val chains = allocation.files.associateBy { it.path.lowercase(Locale.ROOT) }
        require(chains.size == allocation.files.size) { "FAT32 allocation contains duplicate paths." }
        for (file in manifest.files) {
            val chain = chains[file.destinationPath.lowercase(Locale.ROOT)]
                ?: throw IllegalArgumentException("No FAT32 cluster chain for ${file.destinationPath}.")
            require(chain.sizeBytes == file.sizeBytes) {
                "FAT32 cluster-chain size differs from the manifest for ${file.destinationPath}."
            }
        }
        require(directories.directories.isNotEmpty() && directories.directories.first().path.isEmpty())
        require(directories.allocatedDirectoryClusters >= 0L)
        val used = Math.addExact(allocation.allocatedClusters, directories.allocatedDirectoryClusters)
        require(used <= layout.clusterCount - 1L) { "FAT32 file and directory allocations exceed available clusters." }
        require(directories.remainingFreeClusters == layout.clusterCount - 1L - used) {
            "FAT32 directory free-space calculation is inconsistent."
        }
        val fat1Start = Math.addExact(layout.partitionStartLba, 32L)
        val fat2Start = Math.addExact(fat1Start, layout.fatSectors)
        val sectors = directories.fatSectorWrites.associateBy { it.lba }
        require(sectors.size == directories.fatSectorWrites.size && sectors.isNotEmpty()) {
            "FAT32 directory plan contains duplicate or missing FAT sector writes."
        }
        val firstCopy = sectors.keys.filter { it in fat1Start until fat1Start + layout.fatSectors }
        val secondCopy = sectors.keys.filter { it in fat2Start until fat2Start + layout.fatSectors }
        require(firstCopy.isNotEmpty() && firstCopy.size == secondCopy.size) {
            "FAT32 plan must include both mirrored allocation tables."
        }
        for (lba in firstCopy) {
            val mirror = sectors[lba + layout.fatSectors]
                ?: throw IllegalArgumentException("FAT32 plan is missing the mirror for sector $lba.")
            require(sectors.getValue(lba).bytes.contentEquals(mirror.bytes)) {
                "FAT32 mirrored allocation sectors differ at LBA $lba."
            }
        }
    }
}

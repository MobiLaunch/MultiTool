package com.mobilaunch.multitool.usb

import com.mobilaunch.multitool.image.Fat32DirectoryTreePlanner
import com.mobilaunch.multitool.image.Fat32FileAllocation
import com.mobilaunch.multitool.image.Fat32FileDataWriter
import com.mobilaunch.multitool.image.Fat32Formatter
import com.mobilaunch.multitool.image.LinuxFileCopyPlanner
import com.mobilaunch.multitool.image.LinuxInstallerWorkflow
import com.mobilaunch.multitool.image.LinuxSourceFileVerifier
import com.mobilaunch.multitool.image.PartitionTableImage
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * Executes the first gated Linux FAT32 file-copy path.
 * It verifies every ISO source before formatting, checks each copied source against
 * that preflight fingerprint, and commits directories/FAT only after file read-back succeeds.
 */
object Fat32LinuxMediaPipeline {
    data class Result(
        val format: UsbMassStorageWriter.Fat32FormatResult,
        val files: List<Fat32FileDataWriter.Result>,
        val directoryCommit: UsbMassStorageWriter.Fat32DirectoryCommitResult,
        val sourceSha256ByDestinationPath: Map<String, String>,
        val trustedChecksumsCompared: Int
    ) {
        val sourceBytesWritten: Long get() = files.sumOf { it.sourceBytes }
        val fileBytesVerified: Long get() = files.sumOf { it.deviceBytesVerified }
    }

    fun execute(
        layout: Fat32Formatter.Layout,
        metadataWrites: List<PartitionTableImage.SectorWrite>,
        readiness: LinuxInstallerWorkflow.Readiness.Ready,
        allocation: Fat32FileAllocation.Allocation,
        directories: Fat32DirectoryTreePlanner.Plan,
        openSource: (LinuxFileCopyPlanner.PlannedFile) -> InputStream,
        formatVolume: (Fat32Formatter.Layout, List<PartitionTableImage.SectorWrite>, () -> Boolean, (Long, Long) -> Unit) -> UsbMassStorageWriter.Fat32FormatResult,
        writeFile: (Fat32Formatter.Layout, Fat32FileAllocation.FileChain, InputStream, () -> Boolean, (Long, Long) -> Unit) -> Fat32FileDataWriter.Result,
        commitDirectories: (Fat32Formatter.Layout, Fat32DirectoryTreePlanner.Plan, () -> Boolean, (Long, Long) -> Unit) -> UsbMassStorageWriter.Fat32DirectoryCommitResult,
        expectedSha256: Map<String, String> = emptyMap(),
        shouldCancel: () -> Boolean = { false },
        onProgress: (String, Long, Long) -> Unit = { _, _, _ -> }
    ): Result {
        val manifest = readiness.plan
        validatePlans(layout, manifest, allocation, directories)
        fun checkCancelled() {
            if (shouldCancel()) throw CancellationException("Linux FAT32 media creation cancelled.")
        }
        checkCancelled()

        val bySourcePath = manifest.files.associateBy { it.sourcePath.lowercase(Locale.ROOT) }
        val verified = when (val result = LinuxSourceFileVerifier.verify(
            manifest.files.map { LinuxFileCopyPlanner.SourceFile(it.sourcePath, it.sizeBytes) },
            { path ->
                val file = bySourcePath[path.lowercase(Locale.ROOT)]
                    ?: throw IllegalArgumentException("Linux source path is not in the approved manifest: $path")
                openSource(file)
            },
            expectedSha256,
            shouldCancel
        ) { path, done, total -> onProgress("preflight:$path", done, total) }) {
            is LinuxSourceFileVerifier.Result.Rejected -> throw IllegalArgumentException(result.reason)
            is LinuxSourceFileVerifier.Result.Verified -> result.files
        }
        checkCancelled()
        val sourceHashes = verified.associate { it.path.lowercase(Locale.ROOT) to it.sha256 }
        require(sourceHashes.size == manifest.files.size) { "Linux source fingerprint count differs from the approved manifest." }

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
                    "Copied byte count does not match the planned Linux source size for ${file.destinationPath}."
                }
                require(result.sourceSha256 == result.deviceSha256) {
                    "Linux file read-back verification failed for ${file.destinationPath}."
                }
                val expectedHash = sourceHashes.getValue(file.sourcePath.lowercase(Locale.ROOT))
                require(result.sourceSha256 == expectedHash) {
                    "Linux source changed after preflight for ${file.sourcePath}; directory/FAT metadata will not be committed."
                }
                fileResults += result
            }
        }
        checkCancelled()
        val directoryResult = commitDirectories(layout, directories, shouldCancel) { done, total ->
            onProgress("directories-and-FAT", done, total)
        }
        return Result(
            formatResult,
            fileResults,
            directoryResult,
            manifest.files.associate { it.destinationPath.lowercase(Locale.ROOT) to sourceHashes.getValue(it.sourcePath.lowercase(Locale.ROOT)) },
            expectedSha256.size
        )
    }

    private fun validatePlans(
        layout: Fat32Formatter.Layout,
        manifest: LinuxFileCopyPlanner.Plan,
        allocation: Fat32FileAllocation.Allocation,
        directories: Fat32DirectoryTreePlanner.Plan
    ) {
        require(layout.bytesPerSector in setOf(512, 1024, 2048, 4096) && layout.sectorsPerCluster > 0)
        require(manifest.files.isNotEmpty()) { "Linux file manifest is empty." }
        val payload = manifest.files.fold(0L) { sum, file -> Math.addExact(sum, file.sizeBytes) }
        require(payload == manifest.payloadBytes) { "Linux manifest byte total is inconsistent." }
        require(manifest.requiredBytes >= payload && manifest.usableBytes >= manifest.requiredBytes) {
            "Linux manifest capacity preflight is inconsistent."
        }
        require(manifest.files.map { it.destinationPath.lowercase(Locale.ROOT) }.distinct().size == manifest.files.size) {
            "Linux manifest contains duplicate destination paths."
        }
        require(manifest.files.all { it.sizeBytes <= LinuxFileCopyPlanner.FAT32_MAX_FILE_BYTES }) {
            "A Linux source file exceeds FAT32's per-file limit."
        }
        require(manifest.files.size == allocation.files.size) {
            "Linux manifest and FAT32 allocation contain different file counts."
        }
        val chains = allocation.files.associateBy { it.path.lowercase(Locale.ROOT) }
        require(chains.size == allocation.files.size) { "Linux FAT32 allocation contains duplicate paths." }
        for (file in manifest.files) {
            val chain = chains[file.destinationPath.lowercase(Locale.ROOT)]
                ?: throw IllegalArgumentException("No FAT32 cluster chain for ${file.destinationPath}.")
            require(chain.sizeBytes == file.sizeBytes) {
                "Linux FAT32 cluster-chain size differs from the manifest for ${file.destinationPath}."
            }
        }
        require(directories.directories.isNotEmpty() && directories.directories.first().path.isEmpty()) {
            "Linux FAT32 directory plan must begin with the root directory."
        }
        val used = Math.addExact(allocation.allocatedClusters, directories.allocatedDirectoryClusters)
        require(used <= layout.clusterCount - 1L) { "Linux FAT32 allocations exceed available clusters." }
        require(directories.remainingFreeClusters == layout.clusterCount - 1L - used) {
            "Linux FAT32 free-space calculation is inconsistent."
        }
        val fat1Start = Math.addExact(layout.partitionStartLba, 32L)
        val fat2Start = Math.addExact(fat1Start, layout.fatSectors)
        val writes = directories.fatSectorWrites.associateBy { it.lba }
        require(writes.size == directories.fatSectorWrites.size && writes.isNotEmpty()) {
            "Linux FAT32 directory plan contains duplicate or missing FAT sector writes."
        }
        val firstCopy = writes.keys.filter { it in fat1Start until fat1Start + layout.fatSectors }
        val secondCopy = writes.keys.filter { it in fat2Start until fat2Start + layout.fatSectors }
        require(firstCopy.isNotEmpty() && firstCopy.size == secondCopy.size) {
            "Linux FAT32 plan must include both mirrored allocation tables."
        }
        for (lba in firstCopy) {
            val mirror = writes[lba + layout.fatSectors]
                ?: throw IllegalArgumentException("Linux FAT32 plan is missing the mirror for sector $lba.")
            require(writes.getValue(lba).bytes.contentEquals(mirror.bytes)) {
                "Linux FAT32 mirrored allocation sectors differ at LBA $lba."
            }
        }
    }
}

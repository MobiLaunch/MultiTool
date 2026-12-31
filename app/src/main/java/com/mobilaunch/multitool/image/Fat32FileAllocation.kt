package com.mobilaunch.multitool.image

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Assigns contiguous FAT32 data-cluster ranges to a validated file manifest.
 * Directory entries are intentionally a separate layer; these chains are not
 * discoverable by an OS until their directory records are written.
 */
object Fat32FileAllocation {
    data class FileChain(
        val path: String,
        val sizeBytes: Long,
        val firstCluster: Long?,
        val clusterCount: Long,
        val firstDataLba: Long?
    )

    data class Allocation(
        val files: List<FileChain>,
        val allocatedClusters: Long,
        val remainingFreeClusters: Long,
        val fatSectorWrites: List<PartitionTableImage.SectorWrite>
    )

    fun allocate(
        layout: Fat32Formatter.Layout,
        files: List<WindowsFileCopyPlanner.PlannedFile>
    ): Allocation {
        require(layout.bytesPerSector in setOf(512, 1024, 2048, 4096))
        require(layout.sectorsPerCluster > 0 && layout.clusterCount >= 65_525L)
        require(layout.fatSectors > 0L)
        val clusterBytes = Math.multiplyExact(layout.bytesPerSector.toLong(), layout.sectorsPerCluster.toLong())
        var nextCluster = 3L // cluster 2 is the already initialized root directory
        val chains = ArrayList<FileChain>(files.size)

        for (file in files) {
            require(file.sizeBytes >= 0L)
            val count = if (file.sizeBytes == 0L) 0L else Math.addExact(file.sizeBytes, clusterBytes - 1L) / clusterBytes
            val endExclusive = Math.addExact(nextCluster, count)
            require(endExclusive <= Math.addExact(layout.clusterCount, 2L)) {
                "Insufficient free FAT32 clusters for ${file.destinationPath}."
            }
            val first = if (count == 0L) null else nextCluster
            val firstLba = first?.let { clusterToLba(layout, it) }
            chains += FileChain(file.destinationPath, file.sizeBytes, first, count, firstLba)
            nextCluster = endExclusive
        }

        val used = nextCluster - 3L
        val writes = buildFatWrites(layout, chains)
        return Allocation(chains, used, layout.clusterCount - 1L - used, writes)
    }

    /** Allocates FAT32 chains for the Linux manifest without applying Windows-specific path rules. */
    fun allocateLinux(
        layout: Fat32Formatter.Layout,
        files: List<LinuxFileCopyPlanner.PlannedFile>
    ): Allocation = allocate(layout, files.map { file ->
        WindowsFileCopyPlanner.PlannedFile(
            sourcePath = file.sourcePath,
            destinationPath = file.destinationPath,
            sizeBytes = file.sizeBytes,
            requiresWimSplit = false,
            wimPartBytes = null
        )
    })

    fun clusterToLba(layout: Fat32Formatter.Layout, cluster: Long): Long {
        require(cluster >= 2L && cluster < layout.clusterCount + 2L)
        return Math.addExact(layout.dataStartLba,
            Math.multiplyExact(cluster - 2L, layout.sectorsPerCluster.toLong()))
    }

    private fun buildFatWrites(
        layout: Fat32Formatter.Layout,
        chains: List<FileChain>
    ): List<PartitionTableImage.SectorWrite> {
        val entriesPerSector = layout.bytesPerSector / 4
        val values = sortedMapOf<Long, MutableMap<Int, Int>>()
        fun put(cluster: Long, value: Int) {
            val sectorIndex = cluster / entriesPerSector
            val entryIndex = (cluster % entriesPerSector).toInt()
            values.getOrPut(sectorIndex) { mutableMapOf() }[entryIndex] = value
        }

        // Preserve the three reserved entries initialized by Fat32Formatter.
        put(0L, 0x0ffffff8)
        put(1L, 0x0fffffff)
        put(2L, 0x0fffffff)

        for (chain in chains) {
            if (chain.clusterCount == 0L) continue
            val first = requireNotNull(chain.firstCluster)
            for (offset in 0 until chain.clusterCount) {
                val cluster = Math.addExact(first, offset)
                val next = if (offset == chain.clusterCount - 1L) 0x0fffffff
                    else Math.addExact(cluster, 1L).toInt()
                put(cluster, next)
            }
        }

        val fat1Start = Math.addExact(layout.partitionStartLba, 32L)
        val fat2Start = Math.addExact(fat1Start, layout.fatSectors)
        val result = ArrayList<PartitionTableImage.SectorWrite>(values.size * 2)
        for ((sectorIndex, entries) in values) {
            require(sectorIndex < layout.fatSectors) { "FAT allocation exceeds the formatted FAT region." }
            val sector = ByteArray(layout.bytesPerSector)
            val buffer = ByteBuffer.wrap(sector).order(ByteOrder.LITTLE_ENDIAN)
            for ((entryIndex, value) in entries) buffer.putInt(entryIndex * 4, value)
            val offset = sectorIndex
            result += PartitionTableImage.SectorWrite(Math.addExact(fat1Start, offset), sector)
            result += PartitionTableImage.SectorWrite(Math.addExact(fat2Start, offset), sector.copyOf())
        }
        return result.sortedByDescending { it.lba }
    }
}

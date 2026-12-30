package com.mobilaunch.multitool.image

import java.security.MessageDigest
import java.util.concurrent.CancellationException

/**
 * Writes planned FAT32 directory clusters first, commits both mirrored FAT copies last,
 * flushes the device, then verifies directory data and every FAT sector.
 */
object Fat32DirectoryCommitter {
    data class Result(
        val bytesWritten: Long,
        val bytesVerified: Long,
        val directoriesWritten: Int,
        val fatSectorsVerified: Int
    )

    private const val CHUNK_BYTES = 16 * 1024
    private const val EOC = 0x0fffffff

    fun commit(
        layout: Fat32Formatter.Layout,
        plan: Fat32DirectoryTreePlanner.Plan,
        writeBlocks: (lba: Long, blocks: Int, bytes: ByteArray, length: Int) -> Unit,
        readBlocks: (lba: Long, blocks: Int, length: Int) -> ByteArray,
        synchronize: () -> Unit = {},
        shouldCancel: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Result {
        require(layout.bytesPerSector in setOf(512, 1024, 2048, 4096))
        require(layout.sectorsPerCluster > 0)
        require(plan.directories.isNotEmpty() && plan.directories.first().path.isEmpty()) {
            "FAT32 directory plan must begin with the root directory."
        }
        val partitionEnd = Math.addExact(layout.partitionStartLba, layout.partitionSectors)
        val clusterBytes = Math.multiplyExact(layout.bytesPerSector.toLong(), layout.sectorsPerCluster.toLong())
        val seenClusters = mutableSetOf<Long>()
        var directoryBytes = 0L
        for (directory in plan.directories) {
            require(directory.clusterNumbers.isNotEmpty())
            require(directory.clusterNumbers.first() == directory.firstCluster)
            require(directory.clusterNumbers.size == directory.clusterLbas.size)
            val expectedSize = Math.multiplyExact(directory.clusterNumbers.size.toLong(), clusterBytes)
            require(directory.data.size.toLong() == expectedSize) {
                "Directory data length does not match its allocated clusters: ${directory.path}."
            }
            for ((cluster, lba) in directory.clusterNumbers.zip(directory.clusterLbas)) {
                require(cluster in 2L until layout.clusterCount + 2L)
                require(seenClusters.add(cluster)) { "FAT32 directory clusters overlap." }
                require(lba == Fat32FileAllocation.clusterToLba(layout, cluster))
                val endLba = Math.addExact(lba, layout.sectorsPerCluster.toLong())
                require(lba >= layout.dataStartLba && endLba <= partitionEnd) {
                    "FAT32 directory cluster exceeds the partition."
                }
            }
            directoryBytes = Math.addExact(directoryBytes, expectedSize)
        }

        val fat1Start = Math.addExact(layout.partitionStartLba, 32L)
        val fat2Start = Math.addExact(fat1Start, layout.fatSectors)
        val orderedFat = plan.fatSectorWrites.sortedByDescending { it.lba }
        require(orderedFat.isNotEmpty())
        require(orderedFat.all { it.bytes.size == layout.bytesPerSector })
        val fatByLba = orderedFat.associateBy { it.lba }
        require(fatByLba.size == orderedFat.size) { "FAT32 plan contains duplicate FAT-sector writes." }
        val fat1 = fatByLba.keys.filter { it in fat1Start until fat1Start + layout.fatSectors }
        val fat2 = fatByLba.keys.filter { it in fat2Start until fat2Start + layout.fatSectors }
        require(fat1.size == fat2.size && fat1.isNotEmpty()) { "Both FAT32 copies must contain matching sector updates." }
        for (lba in fat1) {
            val primary = fatByLba.getValue(lba)
            val mirror = fatByLba[lba + layout.fatSectors]
                ?: throw IllegalArgumentException("Missing mirrored FAT sector for LBA $lba.")
            require(MessageDigest.isEqual(primary.bytes, mirror.bytes)) {
                "FAT1 and FAT2 contents differ for sector index ${lba - fat1Start}."
            }
        }
        require(orderedFat.all { it.lba in fat1Start until fat1Start + layout.fatSectors ||
            it.lba in fat2Start until fat2Start + layout.fatSectors }) {
            "FAT32 plan contains writes outside the two FAT copies."
        }
        val fatBytes = orderedFat.sumOf { it.bytes.size.toLong() }
        val payloadBytes = Math.addExact(directoryBytes, fatBytes)
        val totalWork = Math.multiplyExact(payloadBytes, 2L)
        var completed = 0L
        var bytesWritten = 0L
        var bytesVerified = 0L

        try {
            // Write all directory data before making its FAT chains visible.
            for (directory in plan.directories) {
                var dataOffset = 0
                for (lba in directory.clusterLbas) {
                    var clusterOffset = 0
                    while (clusterOffset < clusterBytes) {
                        if (shouldCancel()) throw CancellationException("FAT32 directory commit cancelled.")
                        val length = minOf(CHUNK_BYTES, (clusterBytes - clusterOffset).toInt())
                        val bytes = directory.data.copyOfRange(dataOffset, dataOffset + length)
                        val blocks = length / layout.bytesPerSector
                        val targetLba = Math.addExact(lba, (clusterOffset / layout.bytesPerSector).toLong())
                        writeBlocks(targetLba, blocks, bytes, length)
                        dataOffset += length
                        clusterOffset += length
                        bytesWritten = Math.addExact(bytesWritten, length.toLong())
                        completed = Math.addExact(completed, length.toLong())
                        onProgress(completed, totalWork)
                    }
                }
            }

            // Commit the FAT chains only after all directory payloads have been written.
            for (sector in orderedFat) {
                if (shouldCancel()) throw CancellationException("FAT32 allocation commit cancelled.")
                writeBlocks(sector.lba, 1, sector.bytes, sector.bytes.size)
                bytesWritten = Math.addExact(bytesWritten, sector.bytes.size.toLong())
                completed = Math.addExact(completed, sector.bytes.size.toLong())
                onProgress(completed, totalWork)
            }
            if (shouldCancel()) throw CancellationException("FAT32 directory commit cancelled.")
            synchronize()

            // Read back the directory clusters and the mirrored FAT sectors after cache sync.
            for (directory in plan.directories) {
                var dataOffset = 0
                for (lba in directory.clusterLbas) {
                    var clusterOffset = 0
                    while (clusterOffset < clusterBytes) {
                        if (shouldCancel()) throw CancellationException("FAT32 directory verification cancelled.")
                        val length = minOf(CHUNK_BYTES, (clusterBytes - clusterOffset).toInt())
                        val blocks = length / layout.bytesPerSector
                        val targetLba = Math.addExact(lba, (clusterOffset / layout.bytesPerSector).toLong())
                        val actual = readBlocks(targetLba, blocks, length)
                        val expected = directory.data.copyOfRange(dataOffset, dataOffset + length)
                        check(actual.size == length && MessageDigest.isEqual(expected, actual)) {
                            "FAT32 directory read-back verification failed for ${directory.path} at LBA $targetLba."
                        }
                        dataOffset += length
                        clusterOffset += length
                        bytesVerified = Math.addExact(bytesVerified, length.toLong())
                        completed = Math.addExact(completed, length.toLong())
                        onProgress(completed, totalWork)
                    }
                }
            }
            var fatVerified = 0
            for (sector in orderedFat) {
                if (shouldCancel()) throw CancellationException("FAT32 allocation verification cancelled.")
                val actual = readBlocks(sector.lba, 1, sector.bytes.size)
                check(actual.size == sector.bytes.size && MessageDigest.isEqual(sector.bytes, actual)) {
                    "FAT32 allocation read-back verification failed at LBA ${sector.lba}."
                }
                bytesVerified = Math.addExact(bytesVerified, actual.size.toLong())
                completed = Math.addExact(completed, actual.size.toLong())
                fatVerified++
                onProgress(completed, totalWork)
            }
            return Result(bytesWritten, bytesVerified, plan.directories.size, fatVerified)
        } catch (failure: Throwable) {
            if (bytesWritten > 0L) runCatching { synchronize() }
                .exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }
}

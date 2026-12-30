package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test

class Fat32FileAllocationTest {
    private fun layout() = Fat32Formatter.Layout(
        partitionStartLba = 2048L,
        partitionSectors = 131072L,
        bytesPerSector = 512,
        sectorsPerCluster = 8,
        fatSectors = 128L,
        dataStartLba = 2048L + 32L + 256L,
        clusterCount = 130_784L,
        volumeId = 1L
    )

    private fun file(path: String, size: Long) =
        WindowsFileCopyPlanner.PlannedFile(path, path, size, false, null)

    @Test fun allocatesContiguousChainsStartingAfterRootCluster() {
        val result = Fat32FileAllocation.allocate(layout(), listOf(file("a.bin", 4097), file("b.bin", 4096)))
        assertEquals(3L, result.files[0].firstCluster)
        assertEquals(2L, result.files[0].clusterCount)
        assertEquals(5L, result.files[1].firstCluster)
        assertEquals(1L, result.files[1].clusterCount)
        assertEquals(layout().dataStartLba + 8L, result.files[0].firstDataLba)
        assertEquals(3L, result.allocatedClusters)
    }

    @Test fun zeroLengthFilesConsumeNoClusters() {
        val result = Fat32FileAllocation.allocate(layout(), listOf(file("empty.txt", 0)))
        assertNull(result.files.single().firstCluster)
        assertEquals(0L, result.allocatedClusters)
        assertTrue(result.fatSectorWrites.isNotEmpty()) // reserved FAT entries remain represented
    }

    @Test fun buildsBothFatCopiesWithEndOfChainMarkers() {
        val result = Fat32FileAllocation.allocate(layout(), listOf(file("one.bin", 4096), file("two.bin", 4096)))
        val fatWrites = result.fatSectorWrites
        assertEquals(2, fatWrites.size)
        assertEquals(2048L + 32L, fatWrites[0].lba.coerceAtMost(fatWrites[1].lba))
        val firstCopy = fatWrites.first { it.lba == 2048L + 32L }
        val bytes = java.nio.ByteBuffer.wrap(firstCopy.bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x0ffffff8, bytes.getInt(0))
        assertEquals(0x0fffffff, bytes.getInt(4))
        assertEquals(0x0fffffff, bytes.getInt(8))
        assertEquals(4, bytes.getInt(12)) // cluster 3 -> 4
        assertEquals(0x0fffffff, bytes.getInt(16)) // cluster 4 end-of-chain
        assertEquals(0x0fffffff, bytes.getInt(20)) // cluster 5 end-of-chain
    }

    @Test fun rejectsInsufficientClusterCapacity() {
        val small = layout().copy(clusterCount = 65_525L)
        val result = runCatching {
            Fat32FileAllocation.allocate(small, listOf(file("large.bin", 65_526L * 4096L)))
        }
        assertTrue(result.isFailure)
    }

    @Test fun mapsClusterToDataLbaWithLongArithmetic() {
        val l = layout()
        assertEquals(l.dataStartLba, Fat32FileAllocation.clusterToLba(l, 2L))
        assertEquals(l.dataStartLba + 8L * 100_000L, Fat32FileAllocation.clusterToLba(l, 100_002L))
    }
}

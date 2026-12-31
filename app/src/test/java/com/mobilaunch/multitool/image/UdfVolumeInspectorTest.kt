package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

class UdfVolumeInspectorTest {
    @Test fun streamsRecordedAndZeroFilledExtentsInOrder() {
        val file = Files.createTempFile("udf-extents", ".bin").toFile()
        try {
            FileChannel.open(file.toPath(), StandardOpenOption.WRITE).use { channel ->
                channel.write(ByteBuffer.wrap("abc".toByteArray()), 4096L)
                channel.write(ByteBuffer.wrap("xyz".toByteArray()), 8192L)
            }
            FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel ->
                val entry = UdfVolumeInspector.UdfFileEntry("SOURCES/INSTALL.WIM", 8L, listOf(
                    UdfVolumeInspector.AllocationExtent(4096L, 3L),
                    UdfVolumeInspector.AllocationExtent(null, 2L),
                    UdfVolumeInspector.AllocationExtent(8192L, 3L)
                ))
                assertArrayEquals(byteArrayOf(97, 98, 99, 0, 0, 120, 121, 122),
                    UdfVolumeInspector.openFile(channel, entry).use { it.readBytes() })
            }
        } finally { file.delete() }
    }

    @Test fun parsesShortAllocationDescriptorAsAStreamableExtent() {
        val file = Files.createTempFile("udf-short-ad", ".bin").toFile()
        try {
            FileChannel.open(file.toPath(), StandardOpenOption.WRITE).use {
                it.write(ByteBuffer.wrap("hello".toByteArray()), 6144L)
            }
            val allocation = ByteArray(8)
            ByteBuffer.wrap(allocation).order(ByteOrder.LITTLE_ENDIAN).putInt(5).putInt(1)
            val mapping = mapOf(0 to UdfVolumeInspector.PartitionLocation(2L, 8L))
            val extents = FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel ->
                UdfVolumeInspector.readAllocationExtents(
                    channel, file.length(), allocation, 0, allocation.size,
                    allocationType = 0, blockSize = 2048, partitionReference = 0,
                    informationLength = 5L, partitionMappings = mapping
                )
            }
            assertEquals(1, extents?.size)
            assertEquals(6144L, extents?.single()?.imageOffset)
            assertEquals(5L, extents?.single()?.lengthBytes)
        } finally { file.delete() }
    }

    @Test fun parsesLongAllocationDescriptorUsingItsOwnPartitionReference() {
        val file = Files.createTempFile("udf-long-ad", ".bin").toFile()
        try {
            FileChannel.open(file.toPath(), StandardOpenOption.WRITE).use { channel ->
                channel.write(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4)), 10_240L)
            }
            val allocation = ByteArray(16)
            ByteBuffer.wrap(allocation).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(4).putInt(2).putShort(1).put(byteArrayOf(0, 0, 0, 0, 0, 0))
            val mapping = mapOf(1 to UdfVolumeInspector.PartitionLocation(3L, 8L))
            val extents = FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel ->
                UdfVolumeInspector.readAllocationExtents(
                    channel, file.length(), allocation, 0, allocation.size,
                    allocationType = 1, blockSize = 2048, partitionReference = 0,
                    informationLength = 4L, partitionMappings = mapping
                )
            }
            assertEquals(1, extents?.size)
            assertEquals(10_240L, extents?.single()?.imageOffset)
        } finally { file.delete() }
    }

    @Test fun rejectsAllocationExtentOutsideItsPartition() {
        val file = Files.createTempFile("udf-bounds", ".bin").toFile()
        try {
            val allocation = ByteArray(8)
            ByteBuffer.wrap(allocation).order(ByteOrder.LITTLE_ENDIAN).putInt(5).putInt(9)
            val result = FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel ->
                UdfVolumeInspector.readAllocationExtents(
                    channel, file.length(), allocation, 0, allocation.size,
                    allocationType = 0, blockSize = 2048, partitionReference = 0,
                    informationLength = 5L,
                    partitionMappings = mapOf(0 to UdfVolumeInspector.PartitionLocation(2L, 8L))
                )
            }
            assertNull(result)
        } finally { file.delete() }
    }
}

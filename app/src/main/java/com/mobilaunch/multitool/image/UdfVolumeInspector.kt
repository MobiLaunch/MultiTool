package com.mobilaunch.multitool.image

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Bounded UDF volume discovery. Resolves ECMA-167 Type 1 partition maps and
 * validates the File Set Descriptor location; it does not yet walk file entries.
 */
internal object UdfVolumeInspector {
    private const val SECTOR = 2048
    private const val MAX_SEQUENCE_BYTES = 1024 * 1024
    private const val MAX_PARTITION_MAPS = 64

    data class Result(
        val detected: Boolean,
        val logicalBlockSize: Int? = null,
        val fileSetDescriptorOffset: Long? = null,
        val partitionMapCount: Int = 0
    )

    private data class Partition(val start: Long, val length: Long)
    private data class Type1Map(val volumeSequence: Int, val partitionNumber: Int)

    fun inspect(channel: FileChannel, imageSize: Long): Result {
        if (imageSize < 257L * SECTOR || imageSize <= 0L) return Result(false)
        val sectors = imageSize / SECTOR
        val anchors = linkedSetOf(256L)
        if (sectors > 256L) anchors.add(sectors - 256L)

        for (anchorLba in anchors) {
            val anchor = readAt(channel, anchorLba * SECTOR) ?: continue
            if (!validTag(anchor, 2)) continue
            val extentLength = u32(anchor, 16)
            val extentLba = u32(anchor, 20)
            if (extentLength < SECTOR || extentLength > MAX_SEQUENCE_BYTES.toLong()) continue
            if (extentLba > Long.MAX_VALUE / SECTOR) continue
            val start = extentLba * SECTOR
            if (start > imageSize || extentLength > imageSize - start) continue
            val count = (extentLength / SECTOR).toInt().coerceAtMost(MAX_SEQUENCE_BYTES / SECTOR)
            var lvd: ByteArray? = null
            val partitions = mutableMapOf<Int, Partition>()

            for (index in 0 until count) {
                val descriptor = readAt(channel, start + index.toLong() * SECTOR) ?: break
                val id = u16(descriptor, 0)
                if (!validTag(descriptor, id)) break
                when (id) {
                    5 -> {
                        val number = u16(descriptor, 22)
                        val partitionStart = u32(descriptor, 188)
                        val partitionLength = u32(descriptor, 192)
                        if (partitionLength > 0L) partitions[number] = Partition(partitionStart, partitionLength)
                    }
                    6 -> lvd = descriptor
                    8 -> break
                }
            }

            val logicalVolume = lvd ?: continue
            val blockSizeLong = u32(logicalVolume, 212)
            if (blockSizeLong !in 512L..65536L ||
                (blockSizeLong and (blockSizeLong - 1L)) != 0L) continue
            val blockSize = blockSizeLong.toInt()
            val mapLength = u32(logicalVolume, 264)
            val mapCount = u32(logicalVolume, 268)
            if (mapCount == 0L || mapCount > MAX_PARTITION_MAPS ||
                mapLength == 0L || mapLength > 4096L ||
                440L + mapLength > logicalVolume.size.toLong()) {
                return Result(true, blockSize, partitionMapCount = mapCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }

            val maps = mutableListOf<Type1Map>()
            var mapOffset = 440
            val mapEnd = mapOffset + mapLength.toInt()
            var supported = true
            repeat(mapCount.toInt()) {
                if (mapOffset > mapEnd - 2) {
                    supported = false
                    return@repeat
                }
                val type = logicalVolume[mapOffset].toInt() and 255
                val length = logicalVolume[mapOffset + 1].toInt() and 255
                if (length < 2 || mapOffset > mapEnd - length) {
                    supported = false
                    return@repeat
                }
                if (type != 1 || length != 6) {
                    supported = false
                } else {
                    maps += Type1Map(u16(logicalVolume, mapOffset + 2), u16(logicalVolume, mapOffset + 4))
                }
                mapOffset += length
            }
            if (!supported || mapOffset != mapEnd || maps.size != mapCount.toInt()) {
                return Result(true, blockSize, partitionMapCount = mapCount.toInt())
            }

            // Long Allocation Descriptor for the File Set Descriptor is at LVD byte 248.
            val fsdExtentLength = u32(logicalVolume, 248)
            val fsdBlock = u32(logicalVolume, 252)
            val partitionReference = u16(logicalVolume, 262)
            if (partitionReference !in maps.indices || fsdExtentLength < 512L ||
                fsdExtentLength > MAX_SEQUENCE_BYTES.toLong()) {
                return Result(true, blockSize, partitionMapCount = maps.size)
            }
            val map = maps[partitionReference]
            if (map.volumeSequence != 1) return Result(true, blockSize, partitionMapCount = maps.size)
            val partition = partitions[map.partitionNumber]
                ?: return Result(true, blockSize, partitionMapCount = maps.size)
            if (partition.start > Long.MAX_VALUE - partition.length ||
                fsdBlock >= partition.length ||
                fsdExtentLength > (partition.length - fsdBlock) * blockSizeLong) {
                return Result(true, blockSize, partitionMapCount = maps.size)
            }
            val absoluteBlock = partition.start + fsdBlock
            if (absoluteBlock > Long.MAX_VALUE / blockSizeLong) {
                return Result(true, blockSize, partitionMapCount = maps.size)
            }
            val fsdOffset = absoluteBlock * blockSizeLong
            if (fsdOffset > imageSize || fsdExtentLength > imageSize - fsdOffset) {
                return Result(true, blockSize, partitionMapCount = maps.size)
            }
            val fsd = readAt(channel, fsdOffset) ?: return Result(true, blockSize, partitionMapCount = maps.size)
            if (!validTag(fsd, 256) || u32(fsd, 12) != fsdBlock) {
                return Result(true, blockSize, partitionMapCount = maps.size)
            }
            return Result(true, blockSize, fsdOffset, maps.size)
        }
        return Result(false)
    }

    private fun validTag(bytes: ByteArray, expectedId: Int): Boolean {
        if (u16(bytes, 0) != expectedId) return false
        var sum = 0
        for (i in 0 until 16) if (i != 4) sum = (sum + (bytes[i].toInt() and 255)) and 255
        if (sum != (bytes[4].toInt() and 255)) return false
        val length = u16(bytes, 10)
        if (length > bytes.size - 16) return false
        return crc16(bytes, 16, length) == u16(bytes, 8)
    }

    private fun crc16(bytes: ByteArray, offset: Int, length: Int): Int {
        var crc = 0
        for (i in offset until offset + length) {
            crc = crc xor ((bytes[i].toInt() and 255) shl 8)
            repeat(8) { crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x1021) and 0xffff else (crc shl 1) and 0xffff }
        }
        return crc
    }

    private fun readAt(channel: FileChannel, offset: Long): ByteArray? {
        if (offset < 0L || offset > channel.size() - SECTOR) return null
        val buffer = ByteBuffer.allocate(SECTOR)
        var position = offset
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, position)
            if (n <= 0) return null
            position += n
        }
        return buffer.array()
    }

    private fun u16(b: ByteArray, o: Int): Int =
        ByteBuffer.wrap(b, o, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff

    private fun u32(b: ByteArray, o: Int): Long =
        ByteBuffer.wrap(b, o, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
}

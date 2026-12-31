package com.mobilaunch.multitool.image

import java.io.EOFException
import java.io.InputStream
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
    private const val MAX_DIRECTORY_BYTES = 64 * 1024 * 1024
    private const val MAX_FILE_DESCRIPTORS = 16384
    private const val MAX_DIRECTORY_DEPTH = 12

    data class AllocationExtent(val imageOffset: Long?, val lengthBytes: Long, val inlineBytes: ByteArray? = null)
    data class UdfFileEntry(val path: String, val sizeBytes: Long, val extents: List<AllocationExtent>)

    data class Result(
        val detected: Boolean,
        val logicalBlockSize: Int? = null,
        val fileSetDescriptorOffset: Long? = null,
        val partitionMapCount: Int = 0,
        val rootDirectoryOffset: Long? = null,
        val partitionStart: Long? = null,
        val partitionLength: Long? = null,
        val rootPartitionReference: Int? = null,
        val partitionMappings: Map<Int, PartitionLocation> = emptyMap(),
        val unsupportedPartitionMaps: List<String> = emptyList()
    )

    internal data class PartitionLocation(val start: Long, val length: Long)
    private data class Partition(val start: Long, val length: Long)
    private data class Type1Map(val volumeSequence: Int, val partitionNumber: Int)


    internal fun describePartitionMap(type: Int, length: Int, entityIdentifier: String): String {
        if (type == 2) {
            return when (entityIdentifier) {
                "*UDF Virtual Partition" -> "Type-2 virtual partition map"
                "*UDF Sparable Partition" -> "Type-2 sparable partition map"
                "*UDF Metadata Partition" -> "Type-2 metadata partition map"
                else -> "Unknown Type-2 partition map (${entityIdentifier.ifBlank { "unidentified entity" }})"
            }
        }
        if (type == 1 && length != 6) return "Malformed Type-1 partition map"
        return "Unsupported partition map type $type (length $length)"
    }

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
            val unsupportedMaps = mutableListOf<String>()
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
                if (type == 1 && length == 6) {
                    maps += Type1Map(u16(logicalVolume, mapOffset + 2), u16(logicalVolume, mapOffset + 4))
                } else {
                    val identifier = if (type == 2 && length >= 30) {
                        String(logicalVolume, mapOffset + 7, 23, Charsets.US_ASCII).trimEnd('\u0000', ' ')
                    } else ""
                    unsupportedMaps += describePartitionMap(type, length, identifier)
                    supported = false
                }
                mapOffset += length
            }
            if (!supported || mapOffset != mapEnd || maps.size != mapCount.toInt()) {
                return Result(true, blockSize, partitionMapCount = mapCount.toInt(),
                    unsupportedPartitionMaps = unsupportedMaps.distinct())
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
            val partitionMappings = maps.mapIndexedNotNull { index, candidate ->
                if (candidate.volumeSequence != 1) null
                else partitions[candidate.partitionNumber]?.let { index to PartitionLocation(it.start, it.length) }
            }.toMap()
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
            val fsd = readAt(channel, fsdOffset, blockSize) ?: return Result(true, blockSize, partitionMapCount = maps.size)
            if (!validTag(fsd, 256) || u32(fsd, 12) != fsdBlock) {
                return Result(true, blockSize, partitionMapCount = maps.size)
            }
            val rootExtentLength = u32(fsd, 400)
            val rootBlock = u32(fsd, 404)
            val rootPartitionReference = u16(fsd, 408)
            if (rootExtentLength < 512L || rootPartitionReference !in maps.indices) {
                return Result(true, blockSize, fsdOffset, maps.size)
            }
            val rootMap = maps[rootPartitionReference]
            if (rootMap.volumeSequence != 1) return Result(true, blockSize, fsdOffset, maps.size)
            val rootPartition = partitions[rootMap.partitionNumber]
                ?: return Result(true, blockSize, fsdOffset, maps.size)
            if (rootBlock >= rootPartition.length || rootExtentLength > (rootPartition.length - rootBlock) * blockSizeLong) {
                return Result(true, blockSize, fsdOffset, maps.size)
            }
            val rootAbsoluteBlock = rootPartition.start + rootBlock
            if (rootAbsoluteBlock > Long.MAX_VALUE / blockSizeLong) return Result(true, blockSize, fsdOffset, maps.size)
            val rootOffset = rootAbsoluteBlock * blockSizeLong
            if (rootOffset > imageSize || rootExtentLength > imageSize - rootOffset) {
                return Result(true, blockSize, fsdOffset, maps.size)
            }
            return Result(true, blockSize, fsdOffset, maps.size, rootOffset,
                rootPartition.start, rootPartition.length, rootPartitionReference, partitionMappings)
        }
        return Result(false)
    }


    /**
     * Walks a bounded Type-1 UDF file tree. Supports File Entry and Extended
     * File Entry records with short, long, or embedded allocation descriptors.
     * Reads descriptor records using the volume's logical block size. Type-2
     * virtual, sparable, and metadata maps are classified but not traversed.
     */
    fun inspectFiles(channel: FileChannel, imageSize: Long, volume: Result): Map<String, UdfFileEntry> {
        val blockSize = volume.logicalBlockSize ?: return emptyMap()
        val rootOffset = volume.rootDirectoryOffset ?: return emptyMap()
        val rootPartitionStart = volume.partitionStart ?: return emptyMap()
        val rootPartitionLength = volume.partitionLength ?: return emptyMap()
        val rootPartitionReference = volume.rootPartitionReference ?: return emptyMap()
        val files = linkedMapOf<String, UdfFileEntry>()
        val partitionMappings = volume.partitionMappings.ifEmpty {
            mapOf(rootPartitionReference to PartitionLocation(rootPartitionStart, rootPartitionLength))
        }
        val queue = ArrayDeque<Triple<String, Pair<Long, Int>, Int>>()
        queue.add(Triple("", rootOffset to rootPartitionReference, 0))
        val visited = mutableSetOf<Pair<Long, Int>>()
        var descriptorsSeen = 0

        while (queue.isNotEmpty() && descriptorsSeen < MAX_FILE_DESCRIPTORS) {
            val (parent, location, depth) = queue.removeFirst()
            val entryOffset = location.first
            val currentPartitionReference = location.second
            val currentPartition = partitionMappings[currentPartitionReference] ?: continue
            if (depth > MAX_DIRECTORY_DEPTH || !visited.add(entryOffset to currentPartitionReference)) continue
            val entry = resolveFileEntry(
                channel, imageSize, entryOffset, blockSize, currentPartition.start,
                currentPartition.length, currentPartitionReference, partitionMappings
            ) ?: continue
            val tagId = u16(entry, 0)
            if ((tagId != 261 && tagId != 266) || !validTag(entry, tagId)) continue
            val allocationType = u16(entry, 34) and 0x7
            val informationLength = u64(entry, 56) ?: continue
            val extended = tagId == 266
            val eaLength = u32(entry, if (extended) 208 else 168)
            val allocationLength = u32(entry, if (extended) 212 else 172)
            val dataOffset = if (extended) 216 else 176
            if (eaLength > entry.size.toLong() || allocationLength > MAX_DIRECTORY_BYTES.toLong()) continue
            val start = dataOffset.toLong() + eaLength
            if (start > entry.size || allocationLength > entry.size - start) continue
            descriptorsSeen++

            val content = when (allocationType) {
                3 -> {
                    if (informationLength > allocationLength || informationLength > MAX_DIRECTORY_BYTES) null
                    else entry.copyOfRange(start.toInt(), (start + informationLength).toInt())
                }
                0, 1 -> readAllocatedData(
                    channel, imageSize, entry, start.toInt(), allocationLength.toInt(),
                    allocationType, blockSize, currentPartition.start, currentPartition.length,
                    currentPartitionReference, informationLength, partitionMappings
                )
                else -> null
            }

            if ((entry[27].toInt() and 255) != 4) {
                if (parent.isNotEmpty()) files[parent] = UdfFileEntry(parent, informationLength, allocationExtentsForEntry(channel, imageSize, entry, blockSize, currentPartitionReference, partitionMappings).orEmpty())
                continue
            }
            val directoryBytes = content ?: continue
            var cursor = 0
            while (cursor <= directoryBytes.size - 38 && descriptorsSeen < MAX_FILE_DESCRIPTORS) {
                val remaining = directoryBytes.size - cursor
                if (remaining < 38) break
                if (directoryBytes.copyOfRange(cursor, remaining).all { it == 0.toByte() }) break
                val identifierLength = directoryBytes[cursor + 19].toInt() and 255
                val implementationLength = u16(directoryBytes, cursor + 36)
                val rawLength = 38L + implementationLength + identifierLength
                val paddedLength = (rawLength + 3L) and -4L
                if (paddedLength > remaining || paddedLength < 38L) break
                val record = directoryBytes.copyOfRange(cursor, cursor + paddedLength.toInt())
                if (!validTag(record, 257)) break
                val characteristics = record[18].toInt() and 255
                val icbExtent = u32(record, 20) and 0x3fffffffL
                val icbBlock = u32(record, 24)
                val icbPartition = u16(record, 28)
                val nameStart = 38 + implementationLength
                val name = decodeFileIdentifier(record.copyOfRange(nameStart, nameStart + identifierLength))

                if ((characteristics and 0x0c) == 0 && name.isNotEmpty() && icbExtent > 0L) {
                    val childPartition = partitionMappings[icbPartition]
                    if (childPartition != null && icbBlock < childPartition.length) {
                        val absoluteBlock = childPartition.start + icbBlock
                        if (absoluteBlock <= Long.MAX_VALUE / blockSize) {
                            val childOffset = absoluteBlock * blockSize
                            if (childOffset < imageSize && icbExtent <= imageSize - childOffset) {
                                val path = if (parent.isEmpty()) name else "$parent/$name"
                                if ((characteristics and 0x02) != 0) {
                                    if (depth < MAX_DIRECTORY_DEPTH) {
                                        queue.add(Triple(path, childOffset to icbPartition, depth + 1))
                                    }
                                } else {
                                    val child = resolveFileEntry(
                                        channel, imageSize, childOffset, blockSize, childPartition.start,
                                        childPartition.length, icbPartition, partitionMappings
                                    )
                                    if (child != null) {
                                        val childTag = u16(child, 0)
                                        if ((childTag == 261 || childTag == 266) && validTag(child, childTag)) {
                                            u64(child, 56)?.let { size -> files[path] = UdfFileEntry(path, size, allocationExtentsForEntry(channel, imageSize, child, blockSize, icbPartition, partitionMappings).orEmpty()) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                descriptorsSeen++
                cursor += paddedLength.toInt()
            }
        }
        return files
    }

    /**
     * Resolves a bounded chain of ECMA-167 Indirect Entries (tag 259).
     * Each long_ad may select any discovered Type-1 partition-map index.
     * Unsupported or unresolved map references are rejected, never guessed.
     */
    private fun resolveFileEntry(
        channel: FileChannel, imageSize: Long, initialOffset: Long, blockSize: Int,
        partitionStart: Long, partitionLength: Long, partitionReference: Int,
        partitionMappings: Map<Int, PartitionLocation>
    ): ByteArray? {
        if (initialOffset < 0L || initialOffset % blockSize != 0L) return null
        val visited = mutableSetOf<Pair<Int, Long>>()
        var offset = initialOffset
        var currentReference = partitionReference
        var currentPartition = partitionMappings[currentReference]
            ?: PartitionLocation(partitionStart, partitionLength)
        repeat(16) {
            if (!visited.add(currentReference to offset) || offset > imageSize - blockSize.toLong()) return null
            val descriptor = readAt(channel, offset, blockSize) ?: return null
            val tagId = u16(descriptor, 0)
            val absoluteBlock = offset / blockSize
            if (absoluteBlock < currentPartition.start) return null
            val logicalBlock = absoluteBlock - currentPartition.start
            if (logicalBlock >= currentPartition.length || u32(descriptor, 12) != logicalBlock) return null
            when (tagId) {
                261, 266 -> return if (validTag(descriptor, tagId)) descriptor else null
                259 -> {
                    if (!validTag(descriptor, 259) || (descriptor[27].toInt() and 255) != 3) return null
                    val extent = u32(descriptor, 36) and 0x3fffffffL
                    val targetBlock = u32(descriptor, 40)
                    val targetReference = u16(descriptor, 44)
                    val target = partitionMappings[targetReference] ?: return null
                    if (extent < blockSize.toLong() || targetBlock >= target.length ||
                        targetBlock > Long.MAX_VALUE - target.start) return null
                    val targetAbsoluteBlock = target.start + targetBlock
                    if (targetAbsoluteBlock > Long.MAX_VALUE / blockSize) return null
                    offset = targetAbsoluteBlock * blockSize
                    currentReference = targetReference
                    currentPartition = target
                }
                else -> return null
            }
        }
        return null
    }

    private fun allocationExtentsForEntry(
        channel: FileChannel, imageSize: Long, entry: ByteArray, blockSize: Int,
        partitionReference: Int, partitionMappings: Map<Int, PartitionLocation>
    ): List<AllocationExtent>? {
        val tagId = u16(entry, 0)
        if ((tagId != 261 && tagId != 266) || !validTag(entry, tagId)) return null
        val allocationType = u16(entry, 34) and 0x7
        val informationLength = u64(entry, 56) ?: return null
        if (informationLength == 0L) return emptyList()
        val extended = tagId == 266
        val eaLength = u32(entry, if (extended) 208 else 168)
        val allocationLength = u32(entry, if (extended) 212 else 172)
        val dataOffset = if (extended) 216 else 176
        if (eaLength > entry.size.toLong() || allocationLength > MAX_DIRECTORY_BYTES.toLong()) return null
        val start = dataOffset.toLong() + eaLength
        if (start > entry.size || allocationLength > entry.size - start) return null
        return when (allocationType) {
            3 -> if (informationLength > allocationLength || informationLength > Int.MAX_VALUE) null
                else listOf(AllocationExtent(null, informationLength, entry.copyOfRange(start.toInt(), (start + informationLength).toInt())))
            0, 1 -> readAllocationExtents(channel, imageSize, entry, start.toInt(), allocationLength.toInt(),
                allocationType, blockSize, partitionReference, informationLength, partitionMappings)
            else -> null
        }
    }

    internal fun readAllocationExtents(
        channel: FileChannel, imageSize: Long, entry: ByteArray, offset: Int, length: Int,
        allocationType: Int, blockSize: Int, partitionReference: Int, informationLength: Long,
        partitionMappings: Map<Int, PartitionLocation>
    ): List<AllocationExtent>? {
        if (informationLength < 0L || blockSize <= 0 || allocationType !in 0..1) return null
        if (informationLength == 0L) return emptyList()
        val descriptorSize = if (allocationType == 0) 8 else 16
        if (length % descriptorSize != 0) return null
        data class Segment(val bytes: ByteArray, val offset: Int, val length: Int, val partitionReference: Int)
        val segments = mutableListOf(Segment(entry, offset, length, partitionReference))
        val visited = mutableSetOf<Pair<Int, Long>>()
        val output = mutableListOf<AllocationExtent>()
        var covered = 0L
        var segmentIndex = 0
        var continuations = 0
        while (segmentIndex < segments.size && covered < informationLength) {
            val segment = segments[segmentIndex]
            if (segment.offset < 0 || segment.length < 0 || segment.offset > segment.bytes.size - segment.length ||
                segment.length % descriptorSize != 0) return null
            var cursor = segment.offset
            val end = segment.offset + segment.length
            var continued = false
            while (cursor < end && covered < informationLength) {
                val raw = u32(segment.bytes, cursor)
                val extentLength = raw and 0x3fffffffL
                val flags = (raw ushr 30).toInt()
                if (extentLength == 0L) break
                val block = u32(segment.bytes, cursor + 4)
                val reference = if (allocationType == 1) u16(segment.bytes, cursor + 8) else segment.partitionReference
                val partition = partitionMappings[reference] ?: return null
                if (block >= partition.length) return null
                if (flags == 3) {
                    if (++continuations > 64 || !visited.add(reference to block) || extentLength < 24L ||
                        extentLength > blockSize.toLong()) return null
                    val absBlock = try { Math.addExact(partition.start, block) } catch (_: ArithmeticException) { return null }
                    if (absBlock > Long.MAX_VALUE / blockSize) return null
                    val absOffset = absBlock * blockSize
                    if (absOffset > imageSize || blockSize.toLong() > imageSize - absOffset) return null
                    val aed = readAt(channel, absOffset, blockSize) ?: return null
                    if (!validTag(aed, 258) || u32(aed, 12) != block) return null
                    val allocationBytes = u32(aed, 20)
                    if (allocationBytes > (blockSize - 24).toLong() || allocationBytes + 24L > extentLength ||
                        allocationBytes % descriptorSize != 0L) return null
                    segments.add(segmentIndex + 1, Segment(aed, 24, allocationBytes.toInt(), reference))
                    continued = true
                    break
                }
                if (flags !in 0..2) return null
                val partitionBytes = try { Math.multiplyExact(partition.length - block, blockSize.toLong()) }
                    catch (_: ArithmeticException) { return null }
                if (extentLength > partitionBytes) return null
                val count = minOf(extentLength, informationLength - covered)
                val imageOffset = if (flags == 0) {
                    val absBlock = try { Math.addExact(partition.start, block) } catch (_: ArithmeticException) { return null }
                    if (absBlock > Long.MAX_VALUE / blockSize) return null
                    val abs = absBlock * blockSize
                    if (abs > imageSize || count > imageSize - abs) return null
                    abs
                } else null
                output += AllocationExtent(imageOffset, count)
                covered = try { Math.addExact(covered, count) } catch (_: ArithmeticException) { return null }
                cursor += descriptorSize
            }
            segmentIndex++
            if (continued) continue
        }
        return if (covered == informationLength) output else null
    }

    fun openFile(channel: FileChannel, file: UdfFileEntry): InputStream {
        val total = file.extents.fold(0L) { sum, extent -> Math.addExact(sum, extent.lengthBytes) }
        require(total == file.sizeBytes) { "UDF allocation extents do not cover ${file.path}." }
        for (extent in file.extents) {
            require(extent.lengthBytes >= 0L)
            if (extent.inlineBytes != null) require(extent.inlineBytes.size.toLong() >= extent.lengthBytes)
            else if (extent.imageOffset != null) require(extent.imageOffset >= 0L &&
                extent.imageOffset <= channel.size() && extent.lengthBytes <= channel.size() - extent.imageOffset) {
                "UDF extent exceeds the inspected image: ${file.path}."
            }
        }
        return object : InputStream() {
            private var extentIndex = 0
            private var extentPosition = 0L
            private var filePosition = 0L
            override fun read(): Int {
                val one = ByteArray(1)
                val n = read(one, 0, 1)
                return if (n < 0) -1 else one[0].toInt() and 255
            }
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                if (offset < 0 || length < 0 || length > target.size - offset) throw IndexOutOfBoundsException()
                if (length == 0) return 0
                if (filePosition >= file.sizeBytes) return -1
                var written = 0
                while (written < length && filePosition < file.sizeBytes) {
                    val extent = file.extents.getOrNull(extentIndex) ?: throw EOFException("UDF extent chain ended early.")
                    val remaining = extent.lengthBytes - extentPosition
                    if (remaining <= 0L) { extentIndex++; extentPosition = 0L; continue }
                    val count = minOf((length - written).toLong(), remaining).toInt()
                    when {
                        extent.inlineBytes != null -> System.arraycopy(extent.inlineBytes, extentPosition.toInt(), target, offset + written, count)
                        extent.imageOffset != null -> {
                            val buffer = ByteBuffer.wrap(target, offset + written, count)
                            var position = Math.addExact(extent.imageOffset, extentPosition)
                            while (buffer.hasRemaining()) {
                                val n = channel.read(buffer, position)
                                if (n <= 0) throw EOFException("UDF recorded extent ended early.")
                                position = Math.addExact(position, n.toLong())
                            }
                        }
                        else -> java.util.Arrays.fill(target, offset + written, offset + written + count, 0.toByte())
                    }
                    written += count
                    extentPosition += count.toLong()
                    filePosition += count.toLong()
                }
                return written
            }
            override fun available(): Int = minOf(Int.MAX_VALUE.toLong(), file.sizeBytes - filePosition).toInt()
        }
    }

    private fun readAllocatedData(
        channel: FileChannel, imageSize: Long, entry: ByteArray, offset: Int, length: Int,
        allocationType: Int, blockSize: Int, partitionStart: Long, partitionLength: Long,
        partitionReference: Int, informationLength: Long,
        partitionMappings: Map<Int, PartitionLocation>
    ): ByteArray? {
        if (informationLength > MAX_DIRECTORY_BYTES || informationLength > Int.MAX_VALUE) return null
        val output = ByteArray(informationLength.toInt())
        val descriptorSize = if (allocationType == 0) 8 else 16
        if (length % descriptorSize != 0) return null

        data class AllocationSegment(val bytes: ByteArray, val offset: Int, val length: Int, val partitionReference: Int)
        val segments = mutableListOf(AllocationSegment(entry, offset, length, partitionReference))
        val visitedContinuations = mutableSetOf<Pair<Int, Long>>()
        var outputOffset = 0
        var segmentIndex = 0
        var continuationCount = 0

        while (segmentIndex < segments.size && outputOffset < output.size) {
            val segment = segments[segmentIndex]
            if (segment.offset < 0 || segment.length < 0 ||
                segment.offset > segment.bytes.size - segment.length ||
                segment.length % descriptorSize != 0) return null
            var cursor = segment.offset
            val end = segment.offset + segment.length
            var continued = false

            while (cursor < end && outputOffset < output.size) {
                val rawExtent = u32(segment.bytes, cursor)
                val extentLength = rawExtent and 0x3fffffffL
                val extentFlags = (rawExtent ushr 30).toInt()
                if (extentLength == 0L) break
                val block = u32(segment.bytes, cursor + 4)
                val reference = if (allocationType == 1) u16(segment.bytes, cursor + 8) else segment.partitionReference
                val targetPartition = partitionMappings[reference] ?: return null
                if (block >= targetPartition.length) return null

                if (extentFlags == 3) {
                    if (++continuationCount > 64 || !visitedContinuations.add(reference to block) ||
                        extentLength < 24L || extentLength > blockSize.toLong()) return null
                    val absoluteBlock = targetPartition.start + block
                    if (absoluteBlock > Long.MAX_VALUE / blockSize) return null
                    val absoluteOffset = absoluteBlock * blockSize
                    if (absoluteOffset > imageSize || blockSize.toLong() > imageSize - absoluteOffset) return null
                    val aed = readAt(channel, absoluteOffset, blockSize) ?: return null
                    if (!validTag(aed, 258) || u32(aed, 12) != block) return null
                    val allocationLength = u32(aed, 20)
                    if (allocationLength > (blockSize - 24).toLong() ||
                        allocationLength + 24L > extentLength ||
                        allocationLength % descriptorSize != 0L) return null
                    segments.add(segmentIndex + 1, AllocationSegment(aed, 24, allocationLength.toInt(), reference))
                    continued = true
                    break
                }

                if (extentFlags !in 0..2 ||
                    extentLength > (targetPartition.length - block) * blockSize.toLong()) return null
                val copyLength = minOf(extentLength, (output.size - outputOffset).toLong()).toInt()
                if (extentFlags == 0) {
                    val absoluteBlock = targetPartition.start + block
                    if (absoluteBlock > Long.MAX_VALUE / blockSize) return null
                    val absoluteOffset = absoluteBlock * blockSize
                    if (absoluteOffset > imageSize || copyLength.toLong() > imageSize - absoluteOffset) return null
                    val data = readAt(channel, absoluteOffset, copyLength) ?: return null
                    System.arraycopy(data, 0, output, outputOffset, data.size)
                } else {
                    // Allocated-but-unrecorded and unallocated extents read as zeroes.
                    java.util.Arrays.fill(output, outputOffset, outputOffset + copyLength, 0.toByte())
                }
                outputOffset += copyLength
                cursor += descriptorSize
            }
            segmentIndex++
            if (continued) continue
        }
        return if (outputOffset == output.size) output else null
    }

    private fun decodeFileIdentifier(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val compression = bytes[0].toInt() and 255
        return try {
            when (compression) {
                8 -> String(bytes, 1, bytes.size - 1, Charsets.ISO_8859_1)
                16 -> {
                    if ((bytes.size - 1) % 2 != 0) return ""
                    String(bytes, 1, bytes.size - 1, Charsets.UTF_16BE)
                }
                else -> ""
            }.replace("\u0000", "").trim()
        } catch (_: Exception) { "" }
    }

    private fun u64(bytes: ByteArray, offset: Int): Long? {
        if (offset < 0 || offset > bytes.size - 8) return null
        val value = ByteBuffer.wrap(bytes, offset, 8).order(ByteOrder.LITTLE_ENDIAN).long
        return if (value >= 0L) value else null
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

    private fun readAt(channel: FileChannel, offset: Long, length: Int = SECTOR): ByteArray? {
        if (length <= 0 || length > MAX_DIRECTORY_BYTES || offset < 0L ||
            offset > channel.size() - length.toLong()) return null
        val buffer = ByteBuffer.allocate(length)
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

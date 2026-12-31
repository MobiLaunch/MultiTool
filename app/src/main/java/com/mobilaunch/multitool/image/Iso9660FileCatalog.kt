package com.mobilaunch.multitool.image

import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Locale

/**
 * Bounded ISO9660 file catalog with random-access streaming for ordinary, contiguous files.
 * Interleaved and multi-extent files are reported but not exposed as readable sources.
 */
class Iso9660FileCatalog private constructor(
    private val channel: FileChannel,
    private val imageSize: Long,
    val volumeIdentifier: String,
    val files: List<FileEntry>,
    val warnings: List<String>
) {
    data class FileEntry(
        val path: String,
        val extentLba: Long,
        val sizeBytes: Long,
        val interleaved: Boolean,
        val multiExtent: Boolean,
        val extentInBounds: Boolean = true,
        val sizeAmbiguous: Boolean = false
    )

    private val udfEntries: Map<String, UdfVolumeInspector.UdfFileEntry> by lazy {
        val volume = UdfVolumeInspector.inspect(channel, imageSize)
        if (volume.fileSetDescriptorOffset != null && volume.rootDirectoryOffset != null) {
            UdfVolumeInspector.inspectFiles(channel, imageSize, volume)
        } else emptyMap<String, UdfVolumeInspector.UdfFileEntry>()
    }

    private val udfEntriesByPath: Map<String, UdfVolumeInspector.UdfFileEntry> by lazy {
        val result = linkedMapOf<String, UdfVolumeInspector.UdfFileEntry>()
        for (entry in udfEntries.values) {
            require(result.putIfAbsent(normalizePath(entry.path), entry) == null) {
                "UDF metadata contains duplicate case-insensitive paths: ${entry.path}."
            }
        }
        result
    }

    /** Returns independently discovered UDF file sizes for ISO-bridge cross-checks. */
    fun udfFileSizes(): Map<String, Long> = udfEntries.values.associate { entry -> entry.path to entry.sizeBytes }

    fun sourceFiles(): List<WindowsFileCopyPlanner.SourceFile> {
        val unsupported = files.filter { entry ->
            entry.interleaved || entry.multiExtent || !entry.extentInBounds ||
                (entry.sizeAmbiguous && !hasReadableUdfEntry(entry.path))
        }
        require(unsupported.isEmpty()) {
            "ISO contains unsupported interleaved/multi-extent files or ambiguous sizes without readable UDF extents."
        }
        return files.map { entry ->
            val udf = if (entry.sizeAmbiguous) udfEntriesByPath[normalizePath(entry.path)] else null
            WindowsFileCopyPlanner.SourceFile(entry.path, udf?.sizeBytes ?: entry.sizeBytes)
        }
    }

    /** Opens ordinary ISO extents or independently validated UDF allocation extents. */
    fun open(path: String): InputStream {
        val normalized = normalizePath(path)
        val entry = files.singleOrNull { normalizePath(it.path) == normalized }
        if (entry == null || entry.sizeAmbiguous) {
            val udf = udfEntriesByPath[normalized]
                ?: throw IllegalArgumentException("ISO/UDF source file was not found uniquely: $path")
            return UdfVolumeInspector.openFile(channel, udf)
        }
        require(!entry.interleaved && !entry.multiExtent && entry.extentInBounds) {
            "ISO source uses an unsupported interleaved or multi-extent layout: ${entry.path}."
        }
        val start = Math.multiplyExact(entry.extentLba, SECTOR.toLong())
        require(start <= imageSize && entry.sizeBytes <= imageSize - start) {
            "ISO source extent exceeds the inspected image: ${entry.path}."
        }
        return object : InputStream() {
            private var position = 0L
            override fun read(): Int {
                val one = ByteArray(1)
                val count = read(one, 0, 1)
                return if (count < 0) -1 else one[0].toInt() and 0xff
            }
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                if (offset < 0 || length < 0 || length > target.size - offset) throw IndexOutOfBoundsException()
                if (length == 0) return 0
                if (position >= entry.sizeBytes) return -1
                val count = minOf(length.toLong(), entry.sizeBytes - position).toInt()
                val buffer = ByteBuffer.wrap(target, offset, count)
                var fileOffset = Math.addExact(start, position)
                while (buffer.hasRemaining()) {
                    val read = channel.read(buffer, fileOffset)
                    if (read < 0) throw EOFException("ISO source file ended before its directory-record size.")
                    if (read == 0) continue
                    fileOffset = Math.addExact(fileOffset, read.toLong())
                }
                position = Math.addExact(position, count.toLong())
                return count
            }
            override fun available(): Int = minOf(Int.MAX_VALUE.toLong(), entry.sizeBytes - position).toInt()
        }
    }

    private fun hasReadableUdfEntry(path: String): Boolean {
        val entry = udfEntriesByPath[normalizePath(path)] ?: return false
        if (entry.sizeBytes == 0L) return entry.extents.isEmpty()
        val total = runCatching {
            entry.extents.fold(0L) { sum, extent -> Math.addExact(sum, extent.lengthBytes) }
        }.getOrNull()
        return total == entry.sizeBytes
    }

    private fun normalizePath(path: String): String =
        path.replace('\\', '/').trim('/').lowercase(Locale.ROOT)

    companion object {
        private const val SECTOR = 2048
        private const val MAX_DIRECTORY_BYTES = 4 * 1024 * 1024
        private const val MAX_DIRECTORY_RECORDS = 16_384
        private const val MAX_DIRECTORY_DEPTH = 16

        private data class Directory(val path: String, val extentLba: Long, val sizeBytes: Long, val depth: Int)

        fun inspect(channel: FileChannel, imageSize: Long): Iso9660FileCatalog {
            require(imageSize >= 17L * SECTOR) { "ISO image is too small to contain volume descriptors." }
            var pvd: ByteArray? = null
            var terminated = false
            for (sector in 16L..64L) {
                val descriptor = readAt(channel, sector * SECTOR, SECTOR, imageSize) ?: break
                if (String(descriptor, 1, 5, Charsets.US_ASCII) != "CD001" ||
                    (descriptor[6].toInt() and 0xff) != 1) break
                when (descriptor[0].toInt() and 0xff) {
                    1 -> if (pvd == null) pvd = descriptor
                    255 -> { terminated = true; break }
                }
            }
            val primary = pvd ?: throw IllegalArgumentException("ISO9660 primary volume descriptor is missing.")
            val volume = String(primary, 40, 32, Charsets.US_ASCII).trim().trimEnd('\u0000')
            val warnings = mutableListOf<String>()
            if (!terminated) warnings += "ISO9660 volume descriptor terminator was not found."

            val rootRecord = primary.copyOfRange(156, 190)
            require((rootRecord[0].toInt() and 0xff) >= 34 && (rootRecord[25].toInt() and 0x02) != 0) {
                "ISO9660 root directory record is invalid."
            }
            val rootExtent = bothEndian32(rootRecord, 2)
            val rootSize = bothEndian32(rootRecord, 10)
            val queue = ArrayDeque<Directory>()
            queue.add(Directory("", rootExtent, rootSize, 0))
            val visited = mutableSetOf<Long>()
            val files = mutableListOf<FileEntry>()
            var recordsSeen = 0

            while (queue.isNotEmpty() && recordsSeen < MAX_DIRECTORY_RECORDS) {
                val directory = queue.removeFirst()
                if (directory.depth > MAX_DIRECTORY_DEPTH || !visited.add(directory.extentLba)) continue
                require(directory.sizeBytes in 0L..MAX_DIRECTORY_BYTES.toLong()) {
                    "ISO directory exceeds the bounded traversal limit: ${directory.path}."
                }
                val offset = Math.multiplyExact(directory.extentLba, SECTOR.toLong())
                require(offset <= imageSize && directory.sizeBytes <= imageSize - offset) {
                    "ISO directory extent exceeds the image: ${directory.path}."
                }
                val bytes = readAt(channel, offset, directory.sizeBytes.toInt(), imageSize)
                    ?: throw EOFException("ISO directory could not be read: ${directory.path}.")
                var cursor = 0
                while (cursor < bytes.size && recordsSeen < MAX_DIRECTORY_RECORDS) {
                    val length = bytes[cursor].toInt() and 0xff
                    if (length == 0) {
                        cursor = ((cursor / SECTOR) + 1) * SECTOR
                        continue
                    }
                    require(length >= 34 && cursor <= bytes.size - length) {
                        "Malformed ISO directory record in ${directory.path}."
                    }
                    val record = bytes.copyOfRange(cursor, cursor + length)
                    val nameLength = record[32].toInt() and 0xff
                    require(nameLength > 0 && 33 + nameLength <= record.size) {
                        "Malformed ISO file identifier in ${directory.path}."
                    }
                    recordsSeen++
                    val rawNameBytes = record.copyOfRange(33, 33 + nameLength)
                    val isSpecial = nameLength == 1 && (rawNameBytes[0] == 0.toByte() || rawNameBytes[0] == 1.toByte())
                    if (!isSpecial) {
                        val rawName = String(rawNameBytes, Charsets.US_ASCII)
                        val name = rawName.substringBefore(';').trimEnd('.')
                        require(name.isNotBlank() && !name.contains('/') && !name.contains('\\')) {
                            "ISO file identifier cannot be safely represented: $rawName."
                        }
                        val path = if (directory.path.isEmpty()) name else "${directory.path}/$name"
                        val extent = bothEndian32(record, 2)
                        val size = bothEndian32(record, 10)
                        val flags = record[25].toInt() and 0xff
                        val isDirectory = (flags and 0x02) != 0
                        val multiExtent = (flags and 0x80) != 0
                        val fileUnit = record[26].toInt() and 0xff
                        val interleaveGap = record[27].toInt() and 0xff
                        if (isDirectory) {
                            if (directory.depth < MAX_DIRECTORY_DEPTH) {
                                queue.add(Directory(path, extent, size, directory.depth + 1))
                            } else warnings += "ISO directory depth limit reached at $path."
                        } else {
                            val interleaved = fileUnit != 0 || interleaveGap != 0
                            val dataOffset = Math.multiplyExact(extent, SECTOR.toLong())
                            val extentInBounds = dataOffset <= imageSize && size <= imageSize - dataOffset
                            val sizeAmbiguous = size == 0xffff_ffffL
                            if (!extentInBounds) warnings += "ISO file extent exceeds the inspected image and cannot be streamed: $path."
                            if (sizeAmbiguous) warnings += "ISO file size reaches the 32-bit ceiling; its true size requires verified UDF metadata and cannot be streamed from this record alone: $path."
                            if (multiExtent) warnings += "Multi-extent ISO file is not streamable yet: $path."
                            if (interleaved) warnings += "Interleaved ISO file is not streamable yet: $path."
                            files += FileEntry(path, extent, size, interleaved, multiExtent, extentInBounds, sizeAmbiguous)
                        }
                    }
                    cursor += length
                }
            }
            if (recordsSeen >= MAX_DIRECTORY_RECORDS) warnings += "ISO directory-record limit reached; catalog may be incomplete."
            return Iso9660FileCatalog(channel, imageSize, volume, files, warnings.distinct())
        }

        private fun bothEndian32(bytes: ByteArray, offset: Int): Long {
            require(offset >= 0 && offset <= bytes.size - 8)
            val little = ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            val big = ByteBuffer.wrap(bytes, offset + 4, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xffffffffL
            require(little == big) { "ISO9660 both-endian numeric fields do not match." }
            return little
        }

        private fun readAt(channel: FileChannel, offset: Long, length: Int, imageSize: Long): ByteArray? {
            if (offset < 0L || length < 0 || offset > imageSize || length.toLong() > imageSize - offset) return null
            val buffer = ByteBuffer.allocate(length)
            var position = offset
            while (buffer.hasRemaining()) {
                val count = channel.read(buffer, position)
                if (count <= 0) return null
                position = Math.addExact(position, count.toLong())
            }
            return buffer.array()
        }
    }
}

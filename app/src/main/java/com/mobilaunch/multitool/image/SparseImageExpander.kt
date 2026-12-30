package com.mobilaunch.multitool.image

import java.io.InputStream
import java.io.OutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * Expands Android sparse v1 images to a complete raw byte stream.
 * Output is bounded and streamed; expanded images are never buffered in memory.
 */
object SparseImageExpander {
    private const val MAGIC = 0xed26ff3aL
    private const val CHUNK_RAW = 0xcac1
    private const val CHUNK_FILL = 0xcac2
    private const val CHUNK_DONT_CARE = 0xcac3
    private const val CHUNK_CRC32 = 0xcac4
    private const val BASE_HEADER = 28
    private const val BASE_CHUNK_HEADER = 12
    private const val BUFFER_SIZE = 64 * 1024
    const val DEFAULT_MAX_OUTPUT_BYTES = 64L * 1024L * 1024L * 1024L

    data class Result(
        val expandedBytes: Long,
        val chunks: Int,
        val rawChunks: Int,
        val fillChunks: Int,
        val dontCareChunks: Int,
        val crcChunks: Int,
        val sha256NotCalculated: Boolean = true
    )

    fun expand(
        input: InputStream,
        output: OutputStream,
        maxOutputBytes: Long = DEFAULT_MAX_OUTPUT_BYTES,
        shouldCancel: () -> Boolean = { false },
        onProgress: ((Long, Long) -> Unit)? = null
    ): Result {
        require(maxOutputBytes > 0L) { "Expanded-image size limit must be positive." }
        checkCancelled(shouldCancel)
        val fixed = readExact(input, BASE_HEADER, shouldCancel)
        val header = ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN)
        require((header.int.toLong() and 0xffffffffL) == MAGIC) { "Not an Android sparse image." }
        val major = header.short.toInt() and 0xffff
        val minor = header.short.toInt() and 0xffff
        val fileHeaderSize = header.short.toInt() and 0xffff
        val chunkHeaderSize = header.short.toInt() and 0xffff
        val blockSize = header.int.toLong() and 0xffffffffL
        val totalBlocks = header.int.toLong() and 0xffffffffL
        val totalChunks = header.int.toLong() and 0xffffffffL
        val imageChecksum = header.int.toLong() and 0xffffffffL
        require(major == 1 && minor == 0) { "Unsupported Android sparse version $major.$minor." }
        require(fileHeaderSize in BASE_HEADER..4096) { "Invalid sparse file-header size." }
        require(chunkHeaderSize in BASE_CHUNK_HEADER..4096) { "Invalid sparse chunk-header size." }
        require(blockSize in 4..(1024L * 1024L) && blockSize % 4L == 0L) { "Invalid sparse block size." }
        require(totalBlocks > 0L && totalChunks in 1..1_000_000L) { "Invalid sparse image dimensions." }
        require(totalBlocks <= Long.MAX_VALUE / blockSize) { "Expanded image size overflows." }
        val expandedSize = totalBlocks * blockSize
        require(expandedSize <= maxOutputBytes) { "Expanded image is $expandedSize bytes; configured limit is $maxOutputBytes." }
        skipExact(input, (fileHeaderSize - BASE_HEADER).toLong(), shouldCancel)

        val crc = CRC32()
        val zeroes = ByteArray(BUFFER_SIZE)
        val transfer = ByteArray(BUFFER_SIZE)
        var produced = 0L
        var raw = 0
        var fill = 0
        var dontCare = 0
        var crcChunks = 0

        fun writeRepeated(pattern: ByteArray, length: Long) {
            var remaining = length
            var offset = 0
            while (remaining > 0L) {
                checkCancelled(shouldCancel)
                val count = minOf(remaining, transfer.size.toLong()).toInt()
                for (i in 0 until count) transfer[i] = pattern[(offset + i) % pattern.size]
                output.write(transfer, 0, count)
                crc.update(transfer, 0, count)
                offset = (offset + count) % pattern.size
                remaining -= count
            }
        }

        repeat(totalChunks.toInt()) {
            checkCancelled(shouldCancel)
            val chunkBytes = readExact(input, chunkHeaderSize, shouldCancel)
            val ch = ByteBuffer.wrap(chunkBytes).order(ByteOrder.LITTLE_ENDIAN)
            val type = ch.short.toInt() and 0xffff
            ch.short
            val chunkBlocks = ch.int.toLong() and 0xffffffffL
            val totalSize = ch.int.toLong() and 0xffffffffL
            val dataBytes = totalSize - chunkHeaderSize.toLong()
            require(totalSize >= chunkHeaderSize.toLong()) { "Sparse chunk has an invalid total size." }
            when (type) {
                CHUNK_RAW -> {
                    require(chunkBlocks > 0L && chunkBlocks <= (totalBlocks - produced / blockSize)) { "RAW chunk exceeds expanded image bounds." }
                    val expected = chunkBlocks * blockSize
                    require(dataBytes == expected) { "RAW chunk byte count does not match its block count." }
                    var left = expected
                    while (left > 0L) {
                        val count = minOf(left, transfer.size.toLong()).toInt()
                        readExact(input, count, shouldCancel).also { output.write(it); crc.update(it) }
                        left -= count
                    }
                    produced += expected
                    raw++
                }
                CHUNK_FILL -> {
                    require(chunkBlocks > 0L && chunkBlocks <= (totalBlocks - produced / blockSize)) { "FILL chunk exceeds expanded image bounds." }
                    require(dataBytes == 4L) { "FILL chunk must contain exactly one 4-byte pattern." }
                    val pattern = readExact(input, 4, shouldCancel)
                    val length = chunkBlocks * blockSize
                    writeRepeated(pattern, length)
                    produced += length
                    fill++
                }
                CHUNK_DONT_CARE -> {
                    require(chunkBlocks > 0L && chunkBlocks <= (totalBlocks - produced / blockSize)) { "DONT_CARE chunk exceeds expanded image bounds." }
                    require(dataBytes == 0L) { "DONT_CARE chunk must not contain payload data." }
                    val length = chunkBlocks * blockSize
                    var left = length
                    while (left > 0L) {
                        checkCancelled(shouldCancel)
                        val count = minOf(left, zeroes.size.toLong()).toInt()
                        output.write(zeroes, 0, count)
                        crc.update(zeroes, 0, count)
                        left -= count
                    }
                    produced += length
                    dontCare++
                }
                CHUNK_CRC32 -> {
                    require(chunkBlocks == 0L && dataBytes == 4L) { "CRC32 chunk has invalid dimensions." }
                    val expected = ByteBuffer.wrap(readExact(input, 4, shouldCancel)).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
                    require(crc.value == expected) { "Sparse CRC32 chunk does not match expanded data." }
                    crcChunks++
                }
                else -> throw IllegalArgumentException("Unsupported sparse chunk type 0x" + type.toString(16) + ".")
            }
            require(produced <= expandedSize) { "Sparse chunks exceed declared expanded size." }
            onProgress?.invoke(produced, expandedSize)
        }
        checkCancelled(shouldCancel)
        require(produced == expandedSize) { "Sparse chunks produced $produced bytes; expected $expandedSize." }
        if (imageChecksum != 0L) require(crc.value == imageChecksum) { "Sparse image checksum does not match expanded data." }
        require(input.read() == -1) { "Unexpected trailing bytes after sparse image chunks." }
        output.flush()
        return Result(expandedSize, totalChunks.toInt(), raw, fill, dontCare, crcChunks)
    }

    private fun checkCancelled(shouldCancel: () -> Boolean) {
        if (shouldCancel()) throw java.util.concurrent.CancellationException("Sparse image expansion cancelled by user.")
    }

    private fun readExact(input: InputStream, size: Int, shouldCancel: () -> Boolean = { false }): ByteArray {
        val result = ByteArray(size)
        var offset = 0
        while (offset < size) {
            checkCancelled(shouldCancel)
            val count = input.read(result, offset, size - offset)
            if (count < 0) throw EOFException("Sparse image is truncated.")
            if (count == 0) continue
            offset += count
        }
        return result
    }

    private fun skipExact(input: InputStream, size: Long, shouldCancel: () -> Boolean = { false }) {
        var remaining = size
        val scratch = ByteArray(4096)
        while (remaining > 0L) {
            checkCancelled(shouldCancel)
            val skipped = input.skip(remaining)
            if (skipped > 0L) remaining -= skipped
            else {
                val count = input.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                if (count < 0) throw EOFException("Sparse image header is truncated.")
                if (count > 0) remaining -= count
            }
        }
    }
}

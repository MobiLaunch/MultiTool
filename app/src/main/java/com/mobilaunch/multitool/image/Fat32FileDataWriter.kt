package com.mobilaunch.multitool.image

import java.io.EOFException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Arrays
import java.util.concurrent.CancellationException

/**
 * Bounded-memory writer for a single preallocated contiguous FAT32 file chain.
 * Directory entries and FAT metadata must be committed by the caller separately.
 */
object Fat32FileDataWriter {
    data class Result(
        val sourceBytes: Long,
        val deviceBytesVerified: Long,
        val sourceSha256: String,
        val deviceSha256: String
    )

    private const val CHUNK_BYTES = 16 * 1024

    fun write(
        layout: Fat32Formatter.Layout,
        file: Fat32FileAllocation.FileChain,
        input: InputStream,
        writeBlocks: (lba: Long, blocks: Int, bytes: ByteArray, length: Int) -> Unit,
        readBlocks: (lba: Long, blocks: Int, length: Int) -> ByteArray,
        synchronize: () -> Unit = {},
        shouldCancel: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Result {
        require(layout.bytesPerSector in setOf(512, 1024, 2048, 4096))
        require(layout.sectorsPerCluster > 0)
        require(file.sizeBytes >= 0L)
        val sectorBytes = layout.bytesPerSector
        val clusterBytes = Math.multiplyExact(sectorBytes.toLong(), layout.sectorsPerCluster.toLong())
        val expectedClusters = if (file.sizeBytes == 0L) 0L
            else Math.addExact(file.sizeBytes, clusterBytes - 1L) / clusterBytes
        require(file.clusterCount == expectedClusters) { "Allocated FAT32 chain length does not match the file size." }
        require((file.firstCluster == null) == (expectedClusters == 0L)) {
            "Allocated FAT32 first-cluster value is inconsistent."
        }
        require((file.firstDataLba == null) == (expectedClusters == 0L)) {
            "Allocated FAT32 data LBA is inconsistent."
        }
        if (expectedClusters > 0L) {
            val first = requireNotNull(file.firstCluster)
            require(first >= 3L && first + expectedClusters <= layout.clusterCount + 2L) {
                "Allocated FAT32 chain exceeds available data clusters."
            }
            require(file.firstDataLba == Fat32FileAllocation.clusterToLba(layout, first)) {
                "Allocated FAT32 data LBA does not match its first cluster."
            }
        }

        val paddedBytes = Math.multiplyExact(expectedClusters, clusterBytes)
        val totalBlocks = Math.multiplyExact(expectedClusters, layout.sectorsPerCluster.toLong())
        val bufferBytes = maxOf(sectorBytes, (CHUNK_BYTES / sectorBytes).coerceAtLeast(1) * sectorBytes)
        val buffer = ByteArray(bufferBytes)
        val sourceDigest = MessageDigest.getInstance("SHA-256")
        val deviceDigest = MessageDigest.getInstance("SHA-256")
        var sourceRead = 0L
        var physicalWritten = 0L
        var verified = 0L
        var currentLba = file.firstDataLba ?: 0L

        try {
            while (physicalWritten < paddedBytes) {
                if (shouldCancel()) throw CancellationException("FAT32 file write cancelled.")
                val length = minOf(buffer.size.toLong(), paddedBytes - physicalWritten).toInt()
                Arrays.fill(buffer, 0, length, 0.toByte())
                val sourceLength = minOf(length.toLong(), file.sizeBytes - sourceRead).toInt()
                if (sourceLength > 0) {
                    readFully(input, buffer, sourceLength)
                    sourceDigest.update(buffer, 0, sourceLength)
                    sourceRead = Math.addExact(sourceRead, sourceLength.toLong())
                }
                val blocks = length / sectorBytes
                writeBlocks(currentLba, blocks, buffer, length)
                physicalWritten = Math.addExact(physicalWritten, length.toLong())
                val actual = readBlocks(currentLba, blocks, length)
                require(actual.size == length) { "FAT32 file read-back returned an unexpected byte count." }
                check(MessageDigest.isEqual(buffer.copyOf(length), actual)) {
                    "FAT32 file read-back verification failed at LBA $currentLba."
                }
                if (sourceLength > 0) deviceDigest.update(actual, 0, sourceLength)
                verified = Math.addExact(verified, length.toLong())
                currentLba = Math.addExact(currentLba, blocks.toLong())
                onProgress(sourceRead, file.sizeBytes)
            }
            if (input.read() != -1) throw IllegalArgumentException("Source stream contains more bytes than the declared file size.")
            if (sourceRead != file.sizeBytes || verified != paddedBytes || totalBlocks * sectorBytes != paddedBytes) {
                throw EOFException("FAT32 file stream ended before the allocated chain was completely written.")
            }
            if (paddedBytes > 0L) synchronize()
        } catch (failure: Throwable) {
            if (physicalWritten > 0L) runCatching { synchronize() }
                .exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }

        val sourceHash = sourceDigest.digest().toHex()
        val deviceHash = deviceDigest.digest().toHex()
        check(sourceHash == deviceHash) { "FAT32 file source and device SHA-256 digests differ." }
        return Result(sourceRead, verified, sourceHash, deviceHash)
    }

    private fun readFully(input: InputStream, buffer: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val count = input.read(buffer, offset, length - offset)
            if (count < 0) throw EOFException("Source file ended before its declared size.")
            if (count > 0) offset += count
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

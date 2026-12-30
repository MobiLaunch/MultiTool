package com.mobilaunch.multitool.image

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Bounded UDF anchor and volume descriptor sequence discovery. */
internal object UdfVolumeInspector {
    private const val SECTOR = 2048
    private const val MAX_SEQUENCE_BYTES = 1024 * 1024
    data class Result(val detected: Boolean, val logicalBlockSize: Int? = null)

    fun inspect(channel: FileChannel, imageSize: Long): Result {
        if (imageSize < 257L * SECTOR) return Result(false)
        val sectors = imageSize / SECTOR
        val anchors = linkedSetOf(256L)
        if (sectors > 256L) anchors.add(sectors - 256L)
        for (anchorLba in anchors) {
            val anchor = readSector(channel, anchorLba) ?: continue
            if (!validTag(anchor, 2)) continue
            val extentLength = u32(anchor, 16)
            val extentLba = u32(anchor, 20)
            if (extentLength < SECTOR || extentLength > MAX_SEQUENCE_BYTES.toLong()) continue
            if (extentLba > Long.MAX_VALUE / SECTOR) continue
            val start = extentLba * SECTOR
            if (start > imageSize || extentLength > imageSize - start) continue
            val count = (extentLength / SECTOR).toInt().coerceAtMost(MAX_SEQUENCE_BYTES / SECTOR)
            for (index in 0 until count) {
                val descriptor = readAt(channel, start + index.toLong() * SECTOR) ?: break
                val id = u16(descriptor, 0)
                if (!validTag(descriptor, id)) break
                if (id == 6) {
                    val size = u32(descriptor, 212)
                    if (size in 512L..65536L && (size and (size - 1L)) == 0L) return Result(true, size.toInt())
                }
                if (id == 8) break
            }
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

    private fun readSector(channel: FileChannel, lba: Long): ByteArray? =
        if (lba > Long.MAX_VALUE / SECTOR) null else readAt(channel, lba * SECTOR)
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
    private fun u16(b: ByteArray, o: Int): Int = ByteBuffer.wrap(b, o, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff
    private fun u32(b: ByteArray, o: Int): Long = ByteBuffer.wrap(b, o, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
}
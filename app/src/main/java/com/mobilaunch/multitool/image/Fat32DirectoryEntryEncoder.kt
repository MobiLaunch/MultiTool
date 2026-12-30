package com.mobilaunch.multitool.image

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Encodes FAT32 long-file-name (VFAT) entries followed by their short-name directory entry.
 * Directory placement, alias collision resolution, and directory-cluster allocation are handled
 * by the directory planner that consumes these records.
 */
object Fat32DirectoryEntryEncoder {
    const val ATTR_DIRECTORY = 0x10
    const val ATTR_ARCHIVE = 0x20
    private const val ATTR_LONG_NAME = 0x0f
    private const val MAX_UTF16_UNITS = 255

    data class EncodedEntry(
        val shortName: ByteArray,
        val records: List<ByteArray>
    )

    fun encode(
        name: String,
        shortName: ByteArray,
        attributes: Int,
        firstCluster: Long,
        sizeBytes: Long
    ): EncodedEntry {
        require(name.isNotEmpty() && name != "." && name != "..")
        require(name.none { it == '/' || it == '\\' || it.code < 32 || it in "<>:\"|?*" })
        val utf16 = name.toCharArray()
        require(utf16.size <= MAX_UTF16_UNITS) { "FAT32 long filenames are limited to 255 UTF-16 code units." }
        require(shortName.size == 11) { "FAT32 short names must contain exactly 11 bytes." }
        require(attributes == ATTR_DIRECTORY || attributes == ATTR_ARCHIVE) { "Unsupported FAT32 entry attributes." }
        require(firstCluster in 0L..0x0fffffffL)
        require(sizeBytes in 0L..0xffff_ffffL)
        require(attributes != ATTR_DIRECTORY || sizeBytes == 0L) { "Directory entries must have a zero file size." }

        val lfn = buildLongNameRecords(utf16, shortName)
        val short = ByteArray(32)
        shortName.copyInto(short, 0)
        short[11] = attributes.toByte()
        // Deterministic FAT timestamp: 1980-01-01 00:00:00.
        putShort(short, 14, 0)
        putShort(short, 16, 0x0021)
        putShort(short, 18, 0x0021)
        putShort(short, 22, 0)
        putShort(short, 24, 0x0021)
        putShort(short, 20, ((firstCluster ushr 16) and 0xffff).toInt())
        putShort(short, 26, (firstCluster and 0xffff).toInt())
        putInt(short, 28, sizeBytes.toInt())
        return EncodedEntry(shortName.copyOf(), lfn + short)
    }

    /** Generates a deterministic first 8.3 alias; callers must resolve collisions per directory. */
    fun makeShortName(name: String, sequence: Int = 1): ByteArray {
        require(name.isNotEmpty() && name != "." && name != "..")
        require(sequence > 0)
        val base = name.substringBeforeLast('.', name)
        val extension = if (name.lastIndexOf('.') > 0) name.substringAfterLast('.') else ""
        val cleanBase = sanitize(base).ifEmpty { "_" }
        val cleanExt = sanitize(extension).take(3)
        val direct = sequence == 1 && cleanBase.length in 1..8 && cleanExt.length <= 3
        val suffix = "~$sequence"
        require(suffix.length < 8) { "Unable to generate another unique FAT32 short-name alias." }
        val shortBase = if (direct) cleanBase.take(8) else cleanBase.take(8 - suffix.length) + suffix
        return ByteArray(11).also { bytes ->
            shortBase.uppercase(Locale.ROOT).toByteArray(Charsets.US_ASCII).copyInto(bytes, 0)
            cleanExt.uppercase(Locale.ROOT).toByteArray(Charsets.US_ASCII).copyInto(bytes, 8)
            for (i in 0 until 11) if (bytes[i] == 0.toByte()) bytes[i] = 0x20
        }
    }

    /** Creates the fixed 8.3 dot and dot-dot entry used inside a subdirectory. */
    fun encodeDotDirectoryEntry(parent: Boolean, firstCluster: Long): ByteArray {
        require(firstCluster in 2L..0x0fffffffL)
        val entry = ByteArray(32)
        entry[0] = '.'.code.toByte()
        if (parent) entry[1] = '.'.code.toByte()
        for (i in 1..10) if (entry[i] == 0.toByte()) entry[i] = 0x20
        entry[11] = ATTR_DIRECTORY.toByte()
        putShort(entry, 16, 0x0021)
        putShort(entry, 18, 0x0021)
        putShort(entry, 20, ((firstCluster ushr 16) and 0xffff).toInt())
        putShort(entry, 24, 0x0021)
        putShort(entry, 26, (firstCluster and 0xffff).toInt())
        return entry
    }

    private fun buildLongNameRecords(name: CharArray, shortName: ByteArray): List<ByteArray> {
        val checksum = shortNameChecksum(shortName)
        val count = (name.size + 12) / 13
        return (count downTo 1).map { ordinal ->
            val record = ByteArray(32) { 0xff.toByte() }
            record[0] = (ordinal or if (ordinal == count) 0x40 else 0).toByte()
            record[11] = ATTR_LONG_NAME.toByte()
            record[12] = 0
            record[13] = checksum.toByte()
            record[26] = 0
            record[27] = 0
            val start = (ordinal - 1) * 13
            val chars = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
            for (i in 0 until 13) {
                val index = start + i
                val value = when {
                    index < name.size -> name[index].code
                    index == name.size -> 0
                    else -> 0xffff
                }
                putShort(record, chars[i], value)
            }
            record
        }
    }

    private fun shortNameChecksum(name: ByteArray): Int {
        require(name.size == 11)
        var sum = 0
        for (byte in name) {
            sum = (((sum and 1) shl 7) or (sum ushr 1)) + (byte.toInt() and 0xff)
            sum = sum and 0xff
        }
        return sum
    }

    private fun sanitize(value: String): String = buildString {
        for (char in value.uppercase(Locale.ROOT)) {
            append(if (char.code in 0x21..0x7e && char in SHORT_CHARS) char else '_')
        }
    }

    private fun putShort(target: ByteArray, offset: Int, value: Int) {
        ByteBuffer.wrap(target, offset, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort())
    }

    private fun putInt(target: ByteArray, offset: Int, value: Int) {
        ByteBuffer.wrap(target, offset, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(value)
    }

    private val SHORT_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789$%'-_@~\\u0060!(){}^#&"
}

package com.mobilaunch.multitool.image

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.CRC32

/** Read-only inspection of a disk image's primary GPT metadata. */
object DiskImageInspector {
    private const val SECTOR = 512
    private const val MAX_BYTES = 16 * 1024 * 1024
    data class Partition(val index: Int, val typeGuid: String, val name: String, val firstLba: Long, val lastLba: Long, val type: String)
    data class Report(val format: String, val valid: Boolean, val summary: String, val partitions: List<Partition>, val warnings: List<String>)

    fun inspect(input: InputStream, imageSize: Long): Report {
        require(imageSize >= SECTOR) { "Image is too small to contain a partition table." }
        val bytes = readPrefix(input, minOf(imageSize, MAX_BYTES.toLong()).toInt())
        require(bytes.size >= SECTOR) { "Could not read the image's first sector." }
        detectNonRawFormat(bytes, imageSize)?.let { return it }
        val hasMbr = (bytes[510].toInt() and 255) == 0x55 && (bytes[511].toInt() and 255) == 0xaa
        if (!hasMbr) return Report("Unknown", false, "No recognized partition table or disk-image signature was found.", emptyList(), listOf("The image format is unknown. It may still be a raw image, but its bootability could not be verified."))
        val protective = (0 until 4).any { (bytes[446 + it * 16 + 4].toInt() and 255) == 0xee }
        if (bytes.size < SECTOR * 2 || String(bytes, SECTOR, 8, Charsets.US_ASCII) != "EFI PART") {
            if (protective) return Report("MBR", false, "Protective MBR found, but the primary GPT header is missing.", emptyList(),
                listOf("This image appears to be GPT but its primary header could not be read."))
            return inspectMbr(bytes, imageSize)
        }
        val h = ByteBuffer.wrap(bytes, SECTOR, SECTOR).slice().order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = h.getInt(12)
        if (headerSize !in 92..SECTOR) return invalid("GPT header size is invalid.")
        val expectedHeaderCrc = h.getInt(16).toLong() and 0xffffffffL
        val header = bytes.copyOfRange(SECTOR, SECTOR + headerSize)
        for (i in 16..19) header[i] = 0
        if (crc(header) != expectedHeaderCrc) return invalid("GPT header CRC32 does not match.")
        val backupLba = h.getLong(32)
        val firstUsable = h.getLong(40)
        val lastUsable = h.getLong(48)
        val entriesLba = h.getLong(72)
        val count = h.getInt(80)
        val entrySize = h.getInt(84)
        val expectedEntriesCrc = h.getInt(88).toLong() and 0xffffffffL
        if (h.getLong(24) != 1L || backupLba < 1L || firstUsable < 2L || lastUsable < firstUsable) return invalid("GPT LBA bounds are invalid.")
        if (count !in 1..4096 || entrySize !in 128..4096 || entrySize % 8 != 0) return invalid("GPT partition-entry dimensions are invalid.")
        if (entriesLba < 2L) return invalid("GPT entry array overlaps the primary header.")
        val length = count.toLong() * entrySize
        val start = entriesLba * SECTOR
        if (length > MAX_BYTES || start < 0 || start + length > bytes.size) return invalid("GPT partition-entry array exceeds the inspected image prefix.")
        val entries = bytes.copyOfRange(start.toInt(), (start + length).toInt())
        if (crc(entries) != expectedEntriesCrc) return invalid("GPT partition-entry array CRC32 does not match.")
        val partitions = mutableListOf<Partition>()
        for (i in 0 until count) {
            val off = i * entrySize
            val typeGuid = guid(entries, off)
            if (typeGuid == "00000000-0000-0000-0000-000000000000") continue
            val e = ByteBuffer.wrap(entries, off, entrySize).slice().order(ByteOrder.LITTLE_ENDIAN)
            val first = e.getLong(32)
            val last = e.getLong(40)
            if (first < firstUsable || last < first || last > lastUsable) return invalid("Partition " + (i + 1) + " has invalid LBA bounds.")
            val nameEnd = off + minOf(entrySize, 128)
            val name = String(entries, off + 56, nameEnd - off - 56, Charsets.UTF_16LE).trimEnd('\u0000').take(36)
            partitions += Partition(i + 1, typeGuid, name, first, last, describe(typeGuid))
        }
        val warnings = mutableListOf<String>()
        if (!protective) warnings += "Protective MBR entry is missing."
        if (backupLba >= imageSize / SECTOR) warnings += "Backup GPT header LBA is outside the image."
        if (partitions.isEmpty()) warnings += "No allocated GPT partitions were found."
        val recognized = partitions.count { it.type != "Unknown" }
        return Report("GPT", true, "Valid primary GPT · " + partitions.size + " partition(s) · " + recognized + " recognized EFI/ChromeOS partition(s).", partitions, warnings)
    }


    private fun detectNonRawFormat(bytes: ByteArray, imageSize: Long): Report? {
        if (bytes.size >= 28 && ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int == 0xed26ff3a.toInt()) {
            val h = ByteBuffer.wrap(bytes, 0, 28).order(ByteOrder.LITTLE_ENDIAN)
            val major = h.getShort(4).toInt() and 0xffff
            val minor = h.getShort(6).toInt() and 0xffff
            val fileHeaderSize = h.getShort(8).toInt() and 0xffff
            val chunkHeaderSize = h.getShort(10).toInt() and 0xffff
            val blockSize = h.getInt(12).toLong() and 0xffffffffL
            val totalBlocks = h.getInt(16).toLong() and 0xffffffffL
            val totalChunks = h.getInt(20).toLong() and 0xffffffffL
            val plausible = major == 1 && fileHeaderSize in 28..4096 && chunkHeaderSize in 12..4096 &&
                blockSize in 1..(1024L * 1024L) && (blockSize and (blockSize - 1)) == 0L &&
                totalBlocks > 0 && totalChunks > 0 && totalBlocks <= Long.MAX_VALUE / blockSize
            val expandedSize = if (plausible) totalBlocks * blockSize else 0L
            val detail = if (plausible) " · expanded size $expandedSize bytes · version $major.$minor" else " · malformed header fields"
            return Report("Android sparse", false,
                "Android sparse image detected$detail. It must be expanded before raw USB flashing.",
                emptyList(), listOf("Sparse images are not raw disk images; writing this file directly would produce unusable media."))
        }
        val isoOffset = 16L * 2048L + 1L
        if (imageSize >= isoOffset + 5 && bytes.size >= isoOffset.toInt() + 6 &&
            String(bytes, isoOffset.toInt(), 5, Charsets.US_ASCII) == "CD001" &&
            (bytes[isoOffset.toInt() + 5].toInt() and 255) == 1) {
            return Report("ISO9660", true, "ISO 9660 image detected. Boot support depends on the image's boot catalog and target firmware.",
                emptyList(), listOf("ISO detection confirms the filesystem descriptor only; it does not prove that this image is bootable."))
        }
        return null
    }

    private fun inspectMbr(bytes: ByteArray, imageSize: Long): Report {
        val diskSectors = imageSize / SECTOR
        val partitions = mutableListOf<Partition>()
        val warnings = mutableListOf<String>()
        for (index in 0 until 4) {
            val offset = 446 + index * 16
            val bootFlag = bytes[offset].toInt() and 255
            val typeCode = bytes[offset + 4].toInt() and 255
            if (typeCode == 0) continue
            if (bootFlag != 0 && bootFlag != 0x80) warnings += "MBR partition ${index + 1} has an invalid boot flag."
            val entry = ByteBuffer.wrap(bytes, offset, 16).slice().order(ByteOrder.LITTLE_ENDIAN)
            val first = entry.getInt(8).toLong() and 0xffffffffL
            val sectorCount = entry.getInt(12).toLong() and 0xffffffffL
            if (sectorCount == 0L || first >= diskSectors || sectorCount > diskSectors - first) {
                return Report("MBR", false, "MBR validation failed: partition ${index + 1} exceeds the image bounds.", partitions,
                    warnings + "Partition ${index + 1} has invalid start/length values.")
            }
            val last = first + sectorCount - 1
            partitions += Partition(index + 1, "MBR:" + String.format(Locale.ROOT, "%02x", typeCode), "", first, last, describeMbrType(typeCode))
        }
        if (partitions.isEmpty()) warnings += "No allocated primary MBR partitions were found."
        val recognized = partitions.count { it.type != "Unknown MBR partition" }
        return Report("MBR", true, "Valid MBR · ${partitions.size} primary partition(s) · ${recognized} recognized partition type(s).", partitions, warnings)
    }

    private fun describeMbrType(code: Int): String = when (code) {
        0x01 -> "FAT12"
        0x04, 0x06, 0x0e -> "FAT16"
        0x07 -> "NTFS / exFAT"
        0x0b, 0x0c -> "FAT32"
        0x27 -> "Windows Recovery"
        0x82 -> "Linux swap"
        0x83 -> "Linux filesystem"
        0xef -> "EFI System"
        else -> "Unknown MBR partition"
    }

    private fun invalid(message: String) = Report("GPT", false, "GPT validation failed: " + message, emptyList(), listOf(message))
    private fun readPrefix(input: InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(limit, 65536))
        val buffer = ByteArray(65536)
        while (out.size() < limit) {
            val n = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            if (n > 0) out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
    private fun crc(data: ByteArray) = CRC32().apply { update(data) }.value
    private fun guid(data: ByteArray, offset: Int): String {
        val b = ByteBuffer.wrap(data, offset, 16).slice().order(ByteOrder.LITTLE_ENDIAN)
        return String.format(Locale.ROOT, "%08x-%04x-%04x-%02x%02x-%02x%02x%02x%02x%02x%02x",
            b.int, b.short.toInt() and 65535, b.short.toInt() and 65535,
            data[offset + 8].toInt() and 255, data[offset + 9].toInt() and 255,
            data[offset + 10].toInt() and 255, data[offset + 11].toInt() and 255,
            data[offset + 12].toInt() and 255, data[offset + 13].toInt() and 255,
            data[offset + 14].toInt() and 255, data[offset + 15].toInt() and 255)
    }
    private fun describe(guid: String) = when (guid) {
        "c12a7328-f81f-11d2-ba4b-00a0c93ec93b" -> "EFI System"
        "fe3a2a5d-4f32-41a7-b725-accc3285a309" -> "ChromeOS kernel"
        "3cb8e202-3b7e-47dd-8a3c-7ff2a13cfcec" -> "ChromeOS root"
        "2e0a753d-9e48-43b0-8337-b15192cb1b5e" -> "ChromeOS reserved"
        else -> "Unknown"
    }
}

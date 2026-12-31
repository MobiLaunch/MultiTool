package com.mobilaunch.multitool.image

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.zip.CRC32

/** Read-only inspection of a disk image's primary GPT metadata. */
object DiskImageInspector {
    private const val SECTOR = 512
    private const val MAX_BYTES = 16 * 1024 * 1024
    data class Partition(val index: Int, val typeGuid: String, val name: String, val firstLba: Long, val lastLba: Long, val type: String)
    data class Report(val format: String, val valid: Boolean, val summary: String, val partitions: List<Partition>, val warnings: List<String>, val rawUsbCompatible: Boolean? = null, val windowsArchitecture: WindowsIsoArchitectureDetector.Architecture? = null)

    fun inspect(input: InputStream, imageSize: Long): Report {
        require(imageSize >= SECTOR) { "Image is too small to contain a partition table." }
        val bytes = readPrefix(input, minOf(imageSize, MAX_BYTES.toLong()).toInt())
        require(bytes.size >= SECTOR) { "Could not read the image's first sector." }
        detectNonRawFormat(bytes, imageSize)?.let { return it }
        val hasMbr = (bytes[510].toInt() and 255) == 0x55 && (bytes[511].toInt() and 255) == 0xaa
        if (!hasMbr) return Report("Unknown", false, "No recognized partition table or disk-image signature was found.", emptyList(), listOf("The image format is unknown. It may still be a raw image, but its bootability could not be verified."))
        val protectiveEntries = (0 until 4).filter { (bytes[446 + it * 16 + 4].toInt() and 255) == 0xee }
        val protective = protectiveEntries.isNotEmpty()
        if (bytes.size < SECTOR * 2 || String(bytes, SECTOR, 8, Charsets.US_ASCII) != "EFI PART") {
            if (protective) return Report("MBR", false, "Protective MBR found, but the primary GPT header is missing.", emptyList(),
                listOf("This image appears to be GPT but its primary header could not be read."))
            return inspectMbr(bytes, imageSize)
        }
        val h = ByteBuffer.wrap(bytes, SECTOR, SECTOR).slice().order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = h.getInt(12)
        if (headerSize !in 92..SECTOR) return invalid("GPT header size is invalid.")
        if (h.getInt(20) != 0) return invalid("GPT header reserved field is non-zero.")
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
        if (guid(bytes, SECTOR + 56) == "00000000-0000-0000-0000-000000000000") return invalid("GPT disk GUID must not be zero.")
        if (protectiveEntries.size != 1) return invalid("GPT requires exactly one protective MBR entry.")
        val protectiveOffset = 446 + protectiveEntries.single() * 16
        val protectiveStart = leUnsignedInt(bytes, protectiveOffset + 8)
        val protectiveLength = leUnsignedInt(bytes, protectiveOffset + 12)
        val expectedProtectiveLength = minOf(imageSize / SECTOR - 1L, 0xffff_ffffL)
        if (protectiveStart != 1L || protectiveLength != expectedProtectiveLength) {
            return invalid("Protective MBR start or size does not match the GPT disk bounds.")
        }
        if (count !in 1..4096 || entrySize !in 128..4096 || entrySize % 8 != 0) return invalid("GPT partition-entry dimensions are invalid.")
        if (entriesLba < 2L) return invalid("GPT entry array overlaps the primary header.")
        val length = count.toLong() * entrySize.toLong()
        if (length <= 0L || length > MAX_BYTES || entriesLba > Long.MAX_VALUE / SECTOR) {
            return invalid("GPT partition-entry array dimensions or LBA overflow.")
        }
        val start = entriesLba * SECTOR
        if (start > bytes.size.toLong() || length > bytes.size.toLong() - start) {
            return invalid("GPT partition-entry array exceeds the inspected image prefix.")
        }
        val entrySectors = (length + SECTOR - 1L) / SECTOR
        if (entriesLba > firstUsable || entrySectors > firstUsable - entriesLba) {
            return invalid("GPT partition-entry array overlaps the usable partition range.")
        }
        val entries = bytes.copyOfRange(start.toInt(), (start + length).toInt())
        if (crc(entries) != expectedEntriesCrc) return invalid("GPT partition-entry array CRC32 does not match.")
        val partitions = mutableListOf<Partition>()
        val uniquePartitionGuids = mutableSetOf<String>()
        for (i in 0 until count) {
            val off = i * entrySize
            val typeGuid = guid(entries, off)
            if (typeGuid == "00000000-0000-0000-0000-000000000000") continue
            val e = ByteBuffer.wrap(entries, off, entrySize).slice().order(ByteOrder.LITTLE_ENDIAN)
            val uniqueGuid = guid(entries, off + 16)
            if (uniqueGuid == "00000000-0000-0000-0000-000000000000") return invalid("Partition " + (i + 1) + " has a zero unique GUID.")
            if (!uniquePartitionGuids.add(uniqueGuid)) return invalid("GPT partition unique GUIDs must not be duplicated.")
            // GPT partition entries have no reserved field at offset 20; it is part of the unique partition GUID.
            val first = e.getLong(32)
            val last = e.getLong(40)
            if (first < firstUsable || last < first || last > lastUsable) return invalid("Partition " + (i + 1) + " has invalid LBA bounds.")
            val nameEnd = off + minOf(entrySize, 128)
            val name = String(entries, off + 56, nameEnd - off - 56, Charsets.UTF_16LE).trimEnd('\u0000').take(36)
            partitions += Partition(i + 1, typeGuid, name, first, last, describePartitionType(typeGuid))
        }
        val orderedPartitions = partitions.sortedBy { it.firstLba }
        for (index in 1 until orderedPartitions.size) {
            if (orderedPartitions[index].firstLba <= orderedPartitions[index - 1].lastLba) {
                return invalid("GPT partitions overlap or are not independently addressable.")
            }
        }
        val warnings = mutableListOf<String>()
        if (!protective) warnings += "Protective MBR entry is missing."
        if (backupLba >= imageSize / SECTOR) warnings += "Backup GPT header LBA is outside the image."
        if (partitions.isEmpty()) warnings += "No allocated GPT partitions were found."
        val recognized = partitions.count { it.type != "Unknown" }
        return Report("GPT", true, "Valid primary GPT · " + partitions.size + " partition(s) · " + recognized + " recognized partition type(s).", partitions, warnings)
    }



    /**
     * Seekable inspection used for SAF-backed files. Unlike the InputStream overload,
     * this validates the backup GPT at the final LBA without loading the full image.
     */
    fun inspect(channel: FileChannel, imageSize: Long): Report {
        require(imageSize >= SECTOR.toLong()) { "Image is too small to contain a partition table." }
        val prefixLength = minOf(imageSize, MAX_BYTES.toLong()).toInt()
        val prefix = readAt(channel, 0L, prefixLength)
            ?: throw IllegalArgumentException("Could not read the image prefix.")
        val primary = inspect(prefix.inputStream(), imageSize)
        if (primary.format == "ISO9660") return WindowsIsoInspector.inspect(channel, imageSize)
        if (primary.format != "GPT" || !primary.valid) return primary
        val sectors = imageSize / SECTOR
        if (imageSize % SECTOR != 0L || sectors < 3L) return invalid("GPT image size is not sector-aligned.")
        val lastLba = sectors - 1L
        val primaryHeader = readAt(channel, SECTOR.toLong(), SECTOR)
            ?: return invalid("Could not read the primary GPT header.")
        val h = ByteBuffer.wrap(primaryHeader).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = h.getInt(12)
        val primaryBackupLba = h.getLong(32)
        val firstUsable = h.getLong(40)
        val lastUsable = h.getLong(48)
        val primaryEntriesLba = h.getLong(72)
        val entryCount = h.getInt(80)
        val entrySize = h.getInt(84)
        val entryLength = entryCount.toLong() * entrySize.toLong()
        if (primaryBackupLba != lastLba) return invalid("Primary GPT backup-header pointer does not reference the final image sector.")
        if (entryLength <= 0L || entryLength > MAX_BYTES || primaryEntriesLba < 2L) return invalid("Primary GPT entry array dimensions or location are invalid.")
        if (primaryEntriesLba > Long.MAX_VALUE / SECTOR) return invalid("Primary GPT entry-array LBA overflows the image offset.")
        val primaryEntriesOffset = primaryEntriesLba * SECTOR
        if (primaryEntriesOffset > imageSize || entryLength > imageSize - primaryEntriesOffset) return invalid("Primary GPT entry array is outside the image.")
        val entrySectors = (entryLength + SECTOR - 1L) / SECTOR
        if (primaryEntriesLba > firstUsable || entrySectors > firstUsable - primaryEntriesLba) {
            return invalid("Primary GPT entry array overlaps the usable partition range.")
        }
        val primaryEntries = readAt(channel, primaryEntriesOffset, entryLength.toInt())
            ?: return invalid("Could not read the primary GPT entry array.")
        val backupHeaderOffset = lastLba * SECTOR
        val backupHeader = readAt(channel, backupHeaderOffset, SECTOR)
            ?: return invalid("Backup GPT header is missing.")
        if (String(backupHeader, 0, 8, Charsets.US_ASCII) != "EFI PART") return invalid("Backup GPT header signature is missing.")
        val b = ByteBuffer.wrap(backupHeader).order(ByteOrder.LITTLE_ENDIAN)
        val backupHeaderSize = b.getInt(12)
        if (backupHeaderSize !in 92..SECTOR) return invalid("Backup GPT header size is invalid.")
        val expectedHeaderCrc = b.getInt(16).toLong() and 0xffffffffL
        val backupHeaderForCrc = backupHeader.copyOfRange(0, backupHeaderSize)
        for (i in 16..19) backupHeaderForCrc[i] = 0
        if (crc(backupHeaderForCrc) != expectedHeaderCrc) return invalid("Backup GPT header CRC32 does not match.")
        if (b.getLong(24) != lastLba || b.getLong(32) != 1L) return invalid("Backup GPT current/backup LBA pointers are inconsistent.")
        if (b.getLong(40) != firstUsable || b.getLong(48) != lastUsable) return invalid("Primary and backup GPT usable-LBA ranges differ.")
        if (!primaryHeader.copyOfRange(56, 72).contentEquals(backupHeader.copyOfRange(56, 72))) return invalid("Primary and backup GPT disk GUIDs differ.")
        if (b.getInt(80) != entryCount || b.getInt(84) != entrySize) return invalid("Primary and backup GPT entry dimensions differ.")
        val backupEntriesLba = b.getLong(72)
        if (backupEntriesLba <= lastUsable || backupEntriesLba > Long.MAX_VALUE / SECTOR ||
            entrySectors > lastLba - backupEntriesLba) {
            return invalid("Backup GPT entry array is outside its reserved location.")
        }
        val backupEntriesOffset = backupEntriesLba * SECTOR
        if (backupEntriesOffset > backupHeaderOffset || entryLength > backupHeaderOffset - backupEntriesOffset) {
            return invalid("Backup GPT entry array is outside its reserved location.")
        }
        val backupEntries = readAt(channel, backupEntriesOffset, entryLength.toInt())
            ?: return invalid("Backup GPT partition-entry array is missing.")
        val expectedEntriesCrc = b.getInt(88).toLong() and 0xffffffffL
        if (crc(backupEntries) != expectedEntriesCrc) return invalid("Backup GPT partition-entry array CRC32 does not match.")
        if (!primaryEntries.contentEquals(backupEntries)) return invalid("Primary and backup GPT partition-entry arrays differ.")
        return BrunchImageValidator.classify(primary.copy(
            summary = primary.summary.replace("Valid primary GPT", "Valid primary and backup GPT"),
            warnings = primary.warnings.filterNot { it.contains("Backup GPT header LBA is outside") }
        ))
    }

    private fun readAt(channel: FileChannel, position: Long, length: Int): ByteArray? {
        if (position < 0L || length < 0) return null
        val buffer = ByteBuffer.allocate(length)
        var offset = position
        while (buffer.hasRemaining()) {
            val count = channel.read(buffer, offset)
            if (count <= 0) return null
            offset += count
        }
        return buffer.array()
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
        val orderedPartitions = partitions.sortedBy { it.firstLba }
        for (index in 1 until orderedPartitions.size) {
            if (orderedPartitions[index].firstLba <= orderedPartitions[index - 1].lastLba) {
                return Report("MBR", false, "MBR validation failed: primary partitions overlap.", partitions,
                    warnings + "Partition extents overlap.")
            }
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
    private fun leUnsignedInt(data: ByteArray, offset: Int): Long =
        ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL

    private fun guid(data: ByteArray, offset: Int): String {
        val b = ByteBuffer.wrap(data, offset, 16).slice().order(ByteOrder.LITTLE_ENDIAN)
        return String.format(Locale.ROOT, "%08x-%04x-%04x-%02x%02x-%02x%02x%02x%02x%02x%02x",
            b.int, b.short.toInt() and 65535, b.short.toInt() and 65535,
            data[offset + 8].toInt() and 255, data[offset + 9].toInt() and 255,
            data[offset + 10].toInt() and 255, data[offset + 11].toInt() and 255,
            data[offset + 12].toInt() and 255, data[offset + 13].toInt() and 255,
            data[offset + 14].toInt() and 255, data[offset + 15].toInt() and 255)
    }
    internal fun describePartitionType(guid: String) = when (guid.lowercase(Locale.ROOT)) {
        "c12a7328-f81f-11d2-ba4b-00a0c93ec93b" -> "EFI System"
        "e3c9e316-0b5c-4db8-817d-f92df00215ae" -> "Microsoft Reserved"
        "ebd0a0a2-b9e5-4433-87c0-68b6b72699c7" -> "Microsoft Basic Data"
        "de94bba4-06d1-4d40-a16a-bfd50179d6ac" -> "Windows Recovery"
        "0fc63daf-8483-4772-8e79-3d69d8477de4" -> "Linux filesystem"
        "0657fd6d-a4ab-43c4-84e5-0933c84b4f4f" -> "Linux swap"
        "fe3a2a5d-4f32-41a7-b725-accc3285a309" -> "ChromeOS kernel"
        "3cb8e202-3b7e-47dd-8a3c-7ff2a13cfcec" -> "ChromeOS root"
        "2e0a753d-9e48-43b0-8337-b15192cb1b5e" -> "ChromeOS reserved"
        "7c3457ef-0000-11aa-aa11-00306543ecac" -> "Apple APFS"
        "48465300-0000-11aa-aa11-00306543ecac" -> "Apple HFS"
        "426f6f74-0000-11aa-aa11-00306543ecac" -> "Apple Boot"
        else -> "Unknown"
    }
}

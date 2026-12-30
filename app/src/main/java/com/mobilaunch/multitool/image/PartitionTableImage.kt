package com.mobilaunch.multitool.image

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.CRC32

/**
 * Serializes standards-based MBR/GPT metadata for a WindowsMediaPlanner plan.
 * Returned sectors are sparse writes: callers must write them to their exact LBAs.
 */
object PartitionTableImage {
    data class SectorWrite(val lba: Long, val bytes: ByteArray)
    data class Image(val writes: List<SectorWrite>, val primaryHeaderLba: Long?, val backupHeaderLba: Long?, val logicalSectorBytes: Int)

    private const val GPT_ENTRY_BYTES = 128
    private const val GPT_ENTRY_COUNT = 128
    private const val GPT_HEADER_BYTES = 92
    private const val GPT_SIGNATURE = "EFI PART"
    private val BASIC_DATA_TYPE = uuidBytes(UUID.fromString("EBD0A0A2-B9E5-4433-87C0-68B6B72699C7"))
    private val EFI_SYSTEM_TYPE = uuidBytes(UUID.fromString("C12A7328-F81F-11D2-BA4B-00A0C93EC93B"))

    fun build(plan: WindowsMediaPlanner.Plan, diskGuid: UUID = UUID.randomUUID(),
              partitionGuid: UUID = UUID.randomUUID()): Image {
        require(plan.partitions.size == 1) { "Exactly one partition is currently supported." }
        require(plan.logicalSectorBytes == 512 || plan.logicalSectorBytes == 4096)
        val sectorSize = plan.logicalSectorBytes
        val totalBlocks = plan.targetBytes / sectorSize
        require(totalBlocks >= 4)
        val partition = plan.partitions.single()
        require(partition.startLba > 0 && partition.sectorCount > 0)
        require(partition.startLba + partition.sectorCount <= totalBlocks)
        return when (plan.partitionTable) {
            WindowsMediaPlanner.PartitionTable.MBR -> buildMbr(plan, partition)
            WindowsMediaPlanner.PartitionTable.GPT -> buildGpt(plan, diskGuid, partitionGuid)
        }
    }

    private fun buildMbr(plan: WindowsMediaPlanner.Plan, p: WindowsMediaPlanner.Partition): Image {
        require(p.startLba <= 0xffff_ffffL && p.sectorCount <= 0xffff_ffffL)
        val sector = ByteArray(plan.logicalSectorBytes)
        sector[0] = 0xEB.toByte(); sector[1] = 0x58; sector[2] = 0x90.toByte()
        val offset = 446
        sector[offset] = if (p.active) 0x80.toByte() else 0
        writeChs(sector, offset + 1)
        sector[offset + 4] = (p.mbrType ?: 0x07).toByte()
        writeChs(sector, offset + 5)
        putLeInt(sector, offset + 8, p.startLba.toInt())
        putLeInt(sector, offset + 12, p.sectorCount.toInt())
        sector[510] = 0x55; sector[511] = 0xAA.toByte()
        return Image(listOf(SectorWrite(0, sector)), null, null, plan.logicalSectorBytes)
    }

    private fun buildGpt(plan: WindowsMediaPlanner.Plan, diskGuid: UUID, partitionGuid: UUID): Image {
        val sectorSize = plan.logicalSectorBytes
        val total = plan.targetBytes / sectorSize
        val entryBytes = GPT_ENTRY_COUNT * GPT_ENTRY_BYTES
        val entrySectors = (entryBytes + sectorSize - 1) / sectorSize
        val firstUsable = 2L + entrySectors
        val backupHeader = total - 1
        val backupEntries = backupHeader - entrySectors
        val p = plan.partitions.single()
        require(p.startLba >= firstUsable) { "Partition overlaps primary GPT metadata." }
        require(p.startLba + p.sectorCount - 1 <= backupEntries - 1) { "Partition overlaps backup GPT metadata." }
        val entries = ByteArray(entrySectors * sectorSize)
        val entry = ByteBuffer.wrap(entries).order(ByteOrder.LITTLE_ENDIAN)
        entry.position(0)
        entry.put(EFI_SYSTEM_TYPE)
        entry.put(uuidBytes(partitionGuid))
        entry.putLong(p.startLba)
        entry.putLong(p.startLba + p.sectorCount - 1)
        entry.putLong(0L)
        val entriesCrc = crc32(entries, 0, entryBytes)
        val primaryHeader = gptHeader(sectorSize, 1, backupHeader, firstUsable,
            backupEntries - 1, diskGuid, 2, entriesCrc)
        val backupHeaderBytes = gptHeader(sectorSize, backupHeader, 1, firstUsable,
            backupEntries - 1, diskGuid, backupEntries, entriesCrc)
        val protectiveMbr = ByteArray(sectorSize)
        protectiveMbr[0] = 0xEB.toByte(); protectiveMbr[1] = 0x58; protectiveMbr[2] = 0x90.toByte()
        val mbr = 446
        protectiveMbr[mbr] = 0
        writeChs(protectiveMbr, mbr + 1)
        protectiveMbr[mbr + 4] = 0xEE.toByte()
        protectiveMbr[mbr + 5] = 0xFE.toByte(); protectiveMbr[mbr + 6] = 0xFF.toByte(); protectiveMbr[mbr + 7] = 0xFF.toByte()
        putLeInt(protectiveMbr, mbr + 8, 1)
        putLeInt(protectiveMbr, mbr + 12, minOf(total - 1, 0xffff_ffffL).toInt())
        protectiveMbr[510] = 0x55; protectiveMbr[511] = 0xAA.toByte()
        return Image(listOf(
            SectorWrite(0, protectiveMbr),
            SectorWrite(1, primaryHeader),
            SectorWrite(2, entries),
            SectorWrite(backupEntries, entries.copyOf()),
            SectorWrite(backupHeader, backupHeaderBytes)
        ), 1, backupHeader, sectorSize)
    }

    private fun gptHeader(sectorSize: Int, current: Long, backup: Long, firstUsable: Long,
                          lastUsable: Long, diskGuid: UUID, entriesLba: Long, entriesCrc: Long): ByteArray {
        val bytes = ByteArray(sectorSize)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.put(GPT_SIGNATURE.toByteArray(Charsets.US_ASCII))
        b.putInt(0x00010000)
        b.putInt(GPT_HEADER_BYTES)
        b.putInt(0)
        b.putInt(0)
        b.putLong(current)
        b.putLong(backup)
        b.putLong(firstUsable)
        b.putLong(lastUsable)
        b.put(uuidBytes(diskGuid))
        b.putLong(entriesLba)
        b.putInt(GPT_ENTRY_COUNT)
        b.putInt(GPT_ENTRY_BYTES)
        b.putInt(entriesCrc.toInt())
        val headerCrc = crc32(bytes, 0, GPT_HEADER_BYTES)
        putLeInt(bytes, 16, headerCrc.toInt())
        return bytes
    }

    private fun uuidBytes(uuid: UUID): ByteArray {
        val b = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            .putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits).array()
        // GPT GUID fields are mixed-endian: first 4, next 2, next 2 bytes are little-endian.
        for (range in listOf(0..3, 4..5, 6..7)) {
            var left = range.first; var right = range.last
            while (left < right) { val tmp = b[left]; b[left] = b[right]; b[right] = tmp; left++; right-- }
        }
        return b
    }

    private fun writeChs(bytes: ByteArray, offset: Int) {
        bytes[offset] = 0xFE.toByte(); bytes[offset + 1] = 0xFF.toByte(); bytes[offset + 2] = 0xFF.toByte()
    }

    private fun putLeInt(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte(); bytes[offset + 1] = (value ushr 8).toByte()
        bytes[offset + 2] = (value ushr 16).toByte(); bytes[offset + 3] = (value ushr 24).toByte()
    }

    private fun crc32(bytes: ByteArray, offset: Int, length: Int): Long {
        val crc = CRC32(); crc.update(bytes, offset, length); return crc.value
    }
}

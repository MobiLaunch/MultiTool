package com.mobilaunch.multitool.image

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Builds the FAT32 BPB, FSInfo and initial FAT sectors for a planned single-partition volume.
 * This is metadata generation only: the remaining FAT sectors and data area still need
 * initialization before the volume is mountable.
 */
object Fat32Formatter {
    private const val RESERVED_SECTORS = 32
    private const val FAT_COUNT = 2
    private const val ROOT_CLUSTER = 2L
    private const val BACKUP_BOOT_SECTOR = 6
    private const val FSINFO_SECTOR = 1
    private const val BACKUP_FSINFO_SECTOR = 7

    data class Layout(
        val partitionStartLba: Long,
        val partitionSectors: Long,
        val bytesPerSector: Int,
        val sectorsPerCluster: Int,
        val fatSectors: Long,
        val dataStartLba: Long,
        val clusterCount: Long,
        val volumeId: Long
    )

    fun build(
        plan: WindowsMediaPlanner.Plan,
        volumeId: Long = 0x4d544f4fL
    ): Pair<Layout, List<PartitionTableImage.SectorWrite>> {
        require(plan.partitions.size == 1) { "FAT32 formatter currently supports exactly one partition." }
        require(plan.partitions.single().fileSystem == WindowsMediaPlanner.FileSystem.FAT32) {
            "FAT32 formatting requires a FAT32 partition plan."
        }
        val partition = plan.partitions.single()
        val bps = plan.logicalSectorBytes
        require(bps in setOf(512, 1024, 2048, 4096)) { "Unsupported FAT32 logical sector size." }
        require(partition.sectorCount > RESERVED_SECTORS) { "Partition is too small for FAT32 metadata." }
        require(partition.sectorCount <= 0xffff_ffffL) { "FAT32 BPB total-sector field cannot represent this partition size." }
        require(partition.startLba <= 0xffff_ffffL) { "FAT32 BPB hidden-sector field cannot represent this partition start." }

        val bytes = Math.multiplyExact(partition.sectorCount, bps.toLong())
        val spc = chooseSectorsPerCluster(bytes, bps)
        val fatSectors = calculateFatSectors(partition.sectorCount, bps, spc)
        val dataSectors = partition.sectorCount - RESERVED_SECTORS - FAT_COUNT * fatSectors
        val clusters = dataSectors / spc
        require(clusters in 65_525L..0x0fff_fff5L) {
            "Partition size is outside the supported FAT32 cluster-count range."
        }
        val dataStart = Math.addExact(partition.startLba, RESERVED_SECTORS + FAT_COUNT * fatSectors)
        val layout = Layout(partition.startLba, partition.sectorCount, bps, spc, fatSectors,
            dataStart, clusters, volumeId and 0xffff_ffffL)

        val boot = ByteArray(bps)
        val b = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        boot[0] = 0xEB.toByte(); boot[1] = 0x58; boot[2] = 0x90.toByte()
        putAscii(boot, 3, "MSWIN4.1")
        b.putShort(11, bps.toShort())
        boot[13] = spc.toByte()
        b.putShort(14, RESERVED_SECTORS.toShort())
        boot[16] = FAT_COUNT.toByte()
        b.putShort(17, 0)
        b.putShort(19, 0)
        boot[21] = 0xF8.toByte()
        b.putShort(22, 0)
        b.putShort(24, 63)
        b.putShort(26, 255)
        b.putInt(28, (partition.startLba and 0xffff_ffffL).toInt())
        b.putInt(32, partition.sectorCount.toInt())
        b.putInt(36, fatSectors.toInt())
        b.putShort(40, 0)
        b.putShort(42, 0)
        b.putInt(44, ROOT_CLUSTER.toInt())
        b.putShort(48, FSINFO_SECTOR.toShort())
        b.putShort(50, BACKUP_BOOT_SECTOR.toShort())
        boot[64] = 0x80.toByte()
        boot[66] = 0x29
        b.putInt(67, layout.volumeId.toInt())
        putAscii(boot, 71, "MULTITOOL  ")
        putAscii(boot, 82, "FAT32   ")
        boot[510] = 0x55
        boot[511] = 0xAA.toByte()

        val fsInfo = ByteArray(bps)
        val f = ByteBuffer.wrap(fsInfo).order(ByteOrder.LITTLE_ENDIAN)
        f.putInt(0, 0x41615252)
        f.putInt(484, 0x61417272)
        f.putInt(488, (clusters - 1).coerceAtMost(0xffff_ffffL).toInt())
        f.putInt(492, 3)
        f.putInt(508, 0xAA550000.toInt())

        val firstFatSector = ByteArray(bps)
        val fat = ByteBuffer.wrap(firstFatSector).order(ByteOrder.LITTLE_ENDIAN)
        fat.putInt(0, 0x0ffffff8)
        fat.putInt(4, 0x0fffffff.toInt())
        fat.putInt(8, 0x0fffffff.toInt())

        val writes = listOf(
            PartitionTableImage.SectorWrite(partition.startLba, boot),
            PartitionTableImage.SectorWrite(partition.startLba + FSINFO_SECTOR, fsInfo),
            PartitionTableImage.SectorWrite(partition.startLba + BACKUP_BOOT_SECTOR, boot.copyOf()),
            PartitionTableImage.SectorWrite(partition.startLba + BACKUP_FSINFO_SECTOR, fsInfo.copyOf()),
            PartitionTableImage.SectorWrite(partition.startLba + RESERVED_SECTORS, firstFatSector),
            PartitionTableImage.SectorWrite(partition.startLba + RESERVED_SECTORS + fatSectors, firstFatSector.copyOf())
        )
        return layout to writes
    }

    private fun calculateFatSectors(totalSectors: Long, bps: Int, spc: Int): Long {
        var fat = 1L
        repeat(32) {
            val data = totalSectors - RESERVED_SECTORS - FAT_COUNT * fat
            require(data > 0) { "Partition is too small for FAT32 metadata." }
            val clusters = data / spc
            val required = Math.addExact(clusters, 2L) * 4L
            val next = (required + bps - 1) / bps
            if (next == fat) return fat
            fat = next
        }
        throw IllegalArgumentException("FAT32 geometry did not converge.")
    }

    private fun chooseSectorsPerCluster(bytes: Long, bps: Int): Int {
        val clusterBytes = when {
            bytes <= 8L * 1024 * 1024 * 1024 -> 4 * 1024
            bytes <= 16L * 1024 * 1024 * 1024 -> 8 * 1024
            bytes <= 32L * 1024 * 1024 * 1024 -> 16 * 1024
            else -> 32 * 1024
        }
        return (clusterBytes / bps).coerceAtLeast(1)
    }

    private fun putAscii(target: ByteArray, offset: Int, value: String) {
        value.toByteArray(Charsets.US_ASCII).copyInto(target, offset)
    }
}

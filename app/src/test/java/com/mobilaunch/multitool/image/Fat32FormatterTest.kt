package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Fat32FormatterTest {
    private fun plan(sector: Int = 512): WindowsMediaPlanner.Plan =
        (WindowsMediaPlanner.plan(WindowsMediaPlanner.Request(
            16L * 1024 * 1024 * 1024, sector,
            WindowsMediaPlanner.Firmware.UEFI, WindowsMediaPlanner.FileSystem.FAT32
        )) as WindowsMediaPlanner.Result.Ready).plan

    @Test fun emitsPrimaryAndBackupBootAndFsInfoSectorsAndBothFatHeaders() {
        val (layout, writes) = Fat32Formatter.build(plan())
        assertEquals(listOf(
            layout.partitionStartLba, layout.partitionStartLba + 1,
            layout.partitionStartLba + 6, layout.partitionStartLba + 7,
            layout.partitionStartLba + 32,
            layout.partitionStartLba + 32 + layout.fatSectors
        ), writes.map { it.lba })
        assertEquals(6, writes.size)
        assertTrue(writes.all { it.bytes.size == 512 })
    }

    @Test fun bootSectorHasValidFat32BpbAndSignature() {
        val (layout, writes) = Fat32Formatter.build(plan())
        val boot = writes.first().bytes
        val b = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(512, b.getShort(11).toInt() and 0xffff)
        assertEquals(layout.sectorsPerCluster, boot[13].toInt() and 0xff)
        assertEquals(32, b.getShort(14).toInt() and 0xffff)
        assertEquals(2, boot[16].toInt() and 0xff)
        assertEquals(0, b.getShort(22).toInt() and 0xffff)
        assertEquals(layout.fatSectors.toInt(), b.getInt(36))
        assertEquals(2, b.getInt(44))
        assertEquals(0x55, boot[510].toInt() and 0xff)
        assertEquals(0xaa, boot[511].toInt() and 0xff)
        assertArrayEquals(boot, writes[2].bytes)
    }

    @Test fun fsInfoSignaturesAndFreeClusterHintAreValid() {
        val (layout, writes) = Fat32Formatter.build(plan())
        val info = ByteBuffer.wrap(writes[1].bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x41615252, info.getInt(0))
        assertEquals(0x61417272, info.getInt(484))
        assertEquals((layout.clusterCount - 1).toInt(), info.getInt(488))
        assertEquals(3, info.getInt(492))
        assertEquals(0xaa550000.toInt(), info.getInt(508))
        assertArrayEquals(writes[1].bytes, writes[3].bytes)
    }

    @Test fun bothFatCopiesReserveMediaAndRootDirectoryClusters() {
        val (_, writes) = Fat32Formatter.build(plan())
        for (fatWrite in listOf(writes[4], writes[5])) {
            val fat = ByteBuffer.wrap(fatWrite.bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(0x0ffffff8, fat.getInt(0))
            assertEquals(0x0fffffff, fat.getInt(4))
            assertEquals(0x0fffffff, fat.getInt(8))
        }
    }

    @Test fun supportsFourKLogicalSectorsAndKeepsFatClustersAtMost32KiB() {
        val (layout, writes) = Fat32Formatter.build(plan(4096))
        assertTrue(writes.all { it.bytes.size == 4096 })
        assertEquals(4096, ByteBuffer.wrap(writes.first().bytes).order(ByteOrder.LITTLE_ENDIAN).getShort(11).toInt() and 0xffff)
        assertTrue(layout.sectorsPerCluster * layout.bytesPerSector <= 32 * 1024)
    }

    @Test fun rejectsNtfsAndTooSmallFat32Plans() {
        val ntfs = WindowsMediaPlanner.plan(WindowsMediaPlanner.Request(
            16L * 1024 * 1024 * 1024, 512,
            WindowsMediaPlanner.Firmware.LEGACY_BIOS, WindowsMediaPlanner.FileSystem.NTFS
        )) as WindowsMediaPlanner.Result.Ready
        assertThrows(IllegalArgumentException::class.java) { Fat32Formatter.build(ntfs.plan) }
        val small = ntfs.plan.copy(partitions = listOf(ntfs.plan.partitions.single().copy(sectorCount = 20_000)))
        assertThrows(IllegalArgumentException::class.java) { Fat32Formatter.build(small) }
    }
}

package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.CRC32

class PartitionTableImageTest {
    private fun plan(firmware: WindowsMediaPlanner.Firmware, fs: WindowsMediaPlanner.FileSystem,
                     bytes: Long = 16L * 1024 * 1024 * 1024, sector: Int = 512): WindowsMediaPlanner.Plan =
        (WindowsMediaPlanner.plan(WindowsMediaPlanner.Request(bytes, sector, firmware, fs)) as WindowsMediaPlanner.Result.Ready).plan

    @Test fun mbrHasSignatureActivePartitionAndCorrectBounds() {
        val image = PartitionTableImage.build(plan(WindowsMediaPlanner.Firmware.LEGACY_BIOS, WindowsMediaPlanner.FileSystem.FAT32))
        val mbr = image.writes.single().bytes
        assertEquals(0x55, mbr[510].toInt() and 0xff); assertEquals(0xaa, mbr[511].toInt() and 0xff)
        assertEquals(0x80, mbr[446].toInt() and 0xff); assertEquals(0x0c, mbr[450].toInt() and 0xff)
        val start = ByteBuffer.wrap(mbr, 454, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
        assertEquals(2048L, start)
    }

    @Test fun gptContainsProtectiveMbrPrimaryAndBackupHeaders() {
        val image = PartitionTableImage.build(plan(WindowsMediaPlanner.Firmware.UEFI, WindowsMediaPlanner.FileSystem.FAT32),
            UUID.fromString("00112233-4455-6677-8899-aabbccddeeff"),
            UUID.fromString("10213243-5465-7687-98a9-bacbdcedfe0f"))
        assertEquals(listOf(0L,1L,2L,33_554_398L,33_554_431L), image.writes.map { it.lba })
        assertEquals(0xee, image.writes[0].bytes[450].toInt() and 0xff)
        assertEquals("EFI PART", String(image.writes[1].bytes,0,8,Charsets.US_ASCII))
        assertEquals("EFI PART", String(image.writes.last().bytes,0,8,Charsets.US_ASCII))
    }

    @Test fun gptHeaderAndEntryArrayCrcsAreValid() {
        val image=PartitionTableImage.build(plan(WindowsMediaPlanner.Firmware.UEFI,WindowsMediaPlanner.FileSystem.FAT32))
        val header=image.writes[1].bytes
        val expectedHeader=ByteBuffer.wrap(header,16,4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
        val headerCopy=header.copyOf(92); headerCopy.fill(0,16,20)
        val hc=CRC32().apply { update(headerCopy) }.value
        assertEquals(expectedHeader,hc)
        val entries=image.writes[2].bytes
        val expectedEntries=ByteBuffer.wrap(header,88,4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
        val ec=CRC32().apply { update(entries,0,128*128) }.value
        assertEquals(expectedEntries,ec)
    }

    @Test fun gptSupportsFourKLogicalSectors() {
        val image=PartitionTableImage.build(plan(WindowsMediaPlanner.Firmware.UEFI,WindowsMediaPlanner.FileSystem.FAT32,32L*1024*1024*1024,4096))
        assertEquals(4096,image.writes[1].bytes.size)
        assertEquals(4096,image.writes.last().bytes.size)
        assertEquals(1L,image.primaryHeaderLba)
    }

    @Test fun rejectsPartitionOverlappingGptMetadata() {
        val base=plan(WindowsMediaPlanner.Firmware.UEFI,WindowsMediaPlanner.FileSystem.FAT32)
        val invalid=base.copy(partitions=listOf(base.partitions.single().copy(startLba=1)))
        assertThrows(IllegalArgumentException::class.java) { PartitionTableImage.build(invalid) }
    }

    @Test fun diskAndPartitionGuidsAreWrittenInGptEntries() {
        val disk=UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        val part=UUID.fromString("10213243-5465-7687-98a9-bacbdcedfe0f")
        val image=PartitionTableImage.build(plan(WindowsMediaPlanner.Firmware.UEFI,WindowsMediaPlanner.FileSystem.FAT32),disk,part)
        val entry=image.writes[2].bytes
        assertArrayEquals(byteArrayOf(0xA2.toByte(),0xA0.toByte(),0xD0.toByte(),0xEB.toByte(),0xE5.toByte(),0xB9.toByte(),0x33.toByte(),0x44.toByte()),entry.copyOfRange(0,8))
    }
}

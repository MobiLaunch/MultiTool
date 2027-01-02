package com.mobilaunch.multitool.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import com.mobilaunch.multitool.image.PartitionTableImage
import com.mobilaunch.multitool.image.Fat32Formatter
import com.mobilaunch.multitool.image.WindowsMediaPlanner
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UsbMassStorageWriterTest {
    @Test fun transferChunkIsSectorAligned() {
        val sector = 512
        val chunk = 16 * 1024
        assertEquals(0, chunk % sector)
        assertEquals(32, chunk / sector)
    }

    @Test fun byteCapacityUsesLongArithmetic() {
        assertEquals(4_096_000_000L, 8_000_000L * 512)
    }

    @Test fun exactSectorImageDoesNotGrow() {
        assertEquals(1024L, UsbMassStorageWriter.alignedTransferSize(1024, 512))
    }

    @Test fun partialFinalSectorIsPaddedToNextSector() {
        assertEquals(1024L, UsbMassStorageWriter.alignedTransferSize(513, 512))
    }

    @Test fun smallImageUsesOneFullSector() {
        assertEquals(512L, UsbMassStorageWriter.alignedTransferSize(1, 512))
    }

    @Test fun identicalReadBackBytesPassVerificationComparison() {
        assertEquals(true, UsbMassStorageWriter.digestBytesMatch("image".toByteArray(), "image".toByteArray()))
    }

    @Test fun corruptedReadBackBytesFailVerificationComparison() {
        assertEquals(false, UsbMassStorageWriter.digestBytesMatch("image".toByteArray(), "imAge".toByteArray()))
    }


    @Test fun readCapacity10ParsesStandardMedia() {
        val response = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .putInt(999).putInt(512).array()
        val capacity = UsbMassStorageWriter.parseReadCapacity10(response)
        assertEquals(1000L, capacity?.blocks)
        assertEquals(512, capacity?.blockSize)
    }

    @Test fun readCapacity10SignalsExtendedCapacitySentinel() {
        val response = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .putInt(-1).putInt(512).array()
        assertEquals(null, UsbMassStorageWriter.parseReadCapacity10(response))
    }

    @Test fun readCapacity16SupportsLargeMedia() {
        val response = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
            .putLong(5_000_000_000L).putInt(4096).array()
        val capacity = UsbMassStorageWriter.parseReadCapacity16(response)
        assertEquals(5_000_000_001L, capacity.blocks)
        assertEquals(4096, capacity.blockSize)
        assertEquals(20_480_000_004_096L, capacity.bytes)
    }

    @Test fun readCapacity16RejectsUnsignedLbaOutsideLongRange() {
        val response = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
            .putLong(-1L).putInt(512).array()
        assertThrows(IllegalArgumentException::class.java) {
            UsbMassStorageWriter.parseReadCapacity16(response)
        }
    }

    @Test fun readCapacity16RejectsTruncatedResponse() {
        assertThrows(IllegalArgumentException::class.java) {
            UsbMassStorageWriter.parseReadCapacity16(ByteArray(11))
        }
    }

    @Test fun parsesFixedFormatSenseData() {
        val sense = ByteArray(18).also {
            it[0] = 0x70
            it[2] = 0x03
            it[12] = 0x11
            it[13] = 0x00
        }
        val parsed = UsbMassStorageWriter.parseSenseData(sense)
        assertEquals(0x03, parsed?.key)
        assertEquals(0x11, parsed?.asc)
        assertEquals(0x00, parsed?.ascq)
        assertEquals("SCSI command failed: Medium Error (sense key 0x03, ASC/ASCQ 0x11/0x00).",
            UsbMassStorageWriter.formatScsiFailure(sense))
    }

    @Test fun parsesDescriptorFormatSenseData() {
        val parsed = UsbMassStorageWriter.parseSenseData(byteArrayOf(0x72, 0x02, 0x3a, 0x00))
        assertEquals(0x02, parsed?.key)
        assertEquals(0x3a, parsed?.asc)
        assertEquals(0x00, parsed?.ascq)
    }

    @Test fun unsupportedCacheFlushIsRecognizedInFixedAndDescriptorSenseFormats() {
        val fixed = ByteArray(18).also {
            it[0] = 0x70
            it[2] = 0x05
            it[12] = 0x20
            it[13] = 0x00
        }
        val descriptor = byteArrayOf(0x72, 0x05, 0x20, 0x00)

        assertEquals(true, UsbMassStorageWriter.isUnsupportedSynchronizeCache(fixed))
        assertEquals(true, UsbMassStorageWriter.isUnsupportedSynchronizeCache(descriptor))
    }

    @Test fun cacheFlushDoesNotIgnoreOtherIllegalRequestSenseCodes() {
        assertEquals(false, UsbMassStorageWriter.isUnsupportedSynchronizeCache(
            byteArrayOf(0x72, 0x05, 0x24, 0x00)
        ))
        assertEquals(false, UsbMassStorageWriter.isUnsupportedSynchronizeCache(
            byteArrayOf(0x72, 0x05, 0x20, 0x01)
        ))
    }

    @Test fun readinessWaitRetriesOnlyTransientSenseConditions() {
        assertEquals(true, UsbMassStorageWriter.isTransientReadinessSense(
            byteArrayOf(0x72, 0x06, 0x29, 0x00)
        ))
        assertEquals(true, UsbMassStorageWriter.isTransientReadinessSense(
            byteArrayOf(0x72, 0x02, 0x04, 0x01)
        ))
        assertEquals(false, UsbMassStorageWriter.isTransientReadinessSense(
            byteArrayOf(0x72, 0x02, 0x3a, 0x00)
        ))
        assertEquals(false, UsbMassStorageWriter.isTransientReadinessSense(null))
    }

    @Test fun rejectsTruncatedOrUnknownSenseData() {
        assertEquals(null, UsbMassStorageWriter.parseSenseData(byteArrayOf(0x70, 0x00, 0x03)))
        assertEquals(null, UsbMassStorageWriter.parseSenseData(byteArrayOf(0x7f, 0x00, 0x00, 0x00)))
        assertEquals("USB device reported SCSI command failure; REQUEST SENSE data was unavailable.",
            UsbMassStorageWriter.formatScsiFailure(null))
    }


    @Test fun connectionCloseRunsWhenInterfaceReleaseFails() {
        var closeCalled = false
        val releaseFailure = IllegalStateException("release failed")
        val thrown = assertThrows(IllegalStateException::class.java) {
            UsbMassStorageWriter.releaseAndClose(
                { throw releaseFailure },
                { closeCalled = true }
            )
        }
        assertEquals(true, closeCalled)
        assertEquals("release failed", thrown.message)
    }

    @Test fun cleanupFailureIsSuppressedWithoutReplacingReleaseFailure() {
        val releaseFailure = IllegalStateException("release failed")
        val closeFailure = IllegalArgumentException("close failed")
        val thrown = assertThrows(IllegalStateException::class.java) {
            UsbMassStorageWriter.releaseAndClose(
                { throw releaseFailure },
                { throw closeFailure }
            )
        }
        assertEquals(1, thrown.suppressed.size)
        assertEquals(closeFailure, thrown.suppressed[0])
    }



    @Test fun fat32InitializationPlansBothCompleteFatCopiesAndRootCluster() {
        val plan = (WindowsMediaPlanner.plan(WindowsMediaPlanner.Request(
            16L * 1024 * 1024 * 1024, 512,
            WindowsMediaPlanner.Firmware.UEFI, WindowsMediaPlanner.FileSystem.FAT32
        )) as WindowsMediaPlanner.Result.Ready).plan
        val (layout, _) = Fat32Formatter.build(plan)
        val ranges = UsbMassStorageWriter.fat32InitializationZeroRanges(layout)
        assertEquals(3, ranges.size)
        assertEquals(layout.partitionStartLba + 32, ranges[0].startLba)
        assertEquals(layout.fatSectors, ranges[0].blocks)
        assertEquals(layout.partitionStartLba + 32 + layout.fatSectors, ranges[1].startLba)
        assertEquals(layout.fatSectors, ranges[1].blocks)
        assertEquals(layout.dataStartLba, ranges[2].startLba)
        assertEquals(layout.sectorsPerCluster.toLong(), ranges[2].blocks)
    }

    @Test fun fat32InitializationUsesLongLbaArithmeticForLargePartitions() {
        val layout = Fat32Formatter.Layout(
            partitionStartLba = 4_000_000_000L,
            partitionSectors = 1_000_000L,
            bytesPerSector = 512,
            sectorsPerCluster = 8,
            fatSectors = 10_000L,
            dataStartLba = 4_000_000_000L + 32 + 20_000,
            clusterCount = 120_000L,
            volumeId = 1L
        )
        val ranges = UsbMassStorageWriter.fat32InitializationZeroRanges(layout)
        assertEquals(4_000_000_032L, ranges[0].startLba)
        assertEquals(4_000_010_032L, ranges[1].startLba)
    }

    @Test fun partitionMetadataWritesBackupFirstAndProtectiveMbrLast() {
        val writes = listOf(
            PartitionTableImage.SectorWrite(0, ByteArray(512)),
            PartitionTableImage.SectorWrite(1, ByteArray(512)),
            PartitionTableImage.SectorWrite(100, ByteArray(1024))
        )
        val ordered = UsbMassStorageWriter.orderedPartitionMetadataWrites(writes, 200, 512)
        assertEquals(listOf(100L, 1L, 0L), ordered.map { it.lba })
    }

    @Test fun partitionMetadataRejectsOutOfCapacityAndOverlappingRanges() {
        assertThrows(IllegalArgumentException::class.java) {
            UsbMassStorageWriter.orderedPartitionMetadataWrites(
                listOf(PartitionTableImage.SectorWrite(9, ByteArray(1024))), 10, 512)
        }
        assertThrows(IllegalArgumentException::class.java) {
            UsbMassStorageWriter.orderedPartitionMetadataWrites(listOf(
                PartitionTableImage.SectorWrite(1, ByteArray(1024)),
                PartitionTableImage.SectorWrite(2, ByteArray(512))
            ), 10, 512)
        }
    }

    @Test fun partitionMetadataRejectsPartialLogicalSectors() {
        assertThrows(IllegalArgumentException::class.java) {
            UsbMassStorageWriter.orderedPartitionMetadataWrites(
                listOf(PartitionTableImage.SectorWrite(0, ByteArray(513))), 10, 512)
        }
    }

    @Test fun emptyImageIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            UsbMassStorageWriter.alignedTransferSize(0, 512)
        }
    }
}

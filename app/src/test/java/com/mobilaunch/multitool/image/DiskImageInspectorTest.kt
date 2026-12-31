package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.zip.CRC32

class DiskImageInspectorTest {
    @Test fun recognizesCommonWindowsLinuxChromeOsAndApplePartitionTypes() {
        assertEquals("EFI System", DiskImageInspector.describePartitionType("c12a7328-f81f-11d2-ba4b-00a0c93ec93b"))
        assertEquals("Microsoft Basic Data", DiskImageInspector.describePartitionType("ebd0a0a2-b9e5-4433-87c0-68b6b72699c7"))
        assertEquals("Windows Recovery", DiskImageInspector.describePartitionType("de94bba4-06d1-4d40-a16a-bfd50179d6ac"))
        assertEquals("Linux filesystem", DiskImageInspector.describePartitionType("0fc63daf-8483-4772-8e79-3d69d8477de4"))
        assertEquals("ChromeOS kernel", DiskImageInspector.describePartitionType("fe3a2a5d-4f32-41a7-b725-accc3285a309"))
        assertEquals("Apple APFS", DiskImageInspector.describePartitionType("7C3457EF-0000-11AA-AA11-00306543ECAC"))
    }

    @Test fun unknownPartitionTypesRemainUnknown() {
        assertEquals("Unknown", DiskImageInspector.describePartitionType("00000000-0000-0000-0000-000000000001"))
    }

    @Test fun validatesGptAndRecognizesChromeOsTypes() {
        val image = makeGpt()
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertTrue(report.summary + "; warnings=" + report.warnings, report.valid)
        assertEquals("GPT", report.format)
        assertEquals(2, report.partitions.size)
        assertEquals("EFI System", report.partitions[0].type)
        assertEquals("ChromeOS kernel", report.partitions[1].type)
    }

    @Test fun recognizesCompleteBrunchChromeOsDiskLayoutAsRawFlashable() {
        val image = makeBrunchGptWithBackup()
        val file = Files.createTempFile("multitool-brunch-gpt", ".img")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = DiskImageInspector.inspect(channel, image.size.toLong())
                assertTrue(report.summary + "; warnings=" + report.warnings, report.valid)
                assertEquals("Brunch disk image", report.format)
                assertEquals(true, report.rawUsbCompatible)
                assertTrue(report.summary.contains("KERN/ROOT A/B/C"))
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun duplicateRequiredPartitionLabelDoesNotGetMisclassifiedAsBrunch() {
        val image = makeBrunchGptWithBackup()
        val duplicateName = "KERN-A".toByteArray(Charsets.UTF_16LE)
        val nameOffset = 2 * 512 + 3 * 128 + 56 // KERN-B entry
        image.fill(0, nameOffset, nameOffset + 72)
        System.arraycopy(duplicateName, 0, image, nameOffset, duplicateName.size)
        syncBrunchEntryArrayChecksums(image)

        val file = Files.createTempFile("multitool-brunch-duplicate-label", ".img")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = DiskImageInspector.inspect(channel, image.size.toLong())
                assertTrue(report.valid)
                assertEquals("GPT", report.format)
                assertEquals(null, report.rawUsbCompatible)
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun overlappingBrunchPartitionsDoNotGetMisclassifiedAsRawFlashable() {
        val image = makeBrunchGptWithBackup()
        // ROOT-A now starts inside KERN-A's final sector.
        putBounds(image, 2 * 512 + 2 * 128, 42L, 55L)
        syncBrunchEntryArrayChecksums(image)

        val file = Files.createTempFile("multitool-brunch-overlap", ".img")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = DiskImageInspector.inspect(channel, image.size.toLong())
                assertFalse(report.valid)
                assertEquals("GPT", report.format)
                assertTrue(report.summary.contains("overlap"))
                assertEquals(null, report.rawUsbCompatible)
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun genericChromeOsGptDoesNotGetMisclassifiedAsBrunch() {
        val image = makeGptWithBackup()
        val file = Files.createTempFile("multitool-generic-chromeos", ".img")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = DiskImageInspector.inspect(channel, image.size.toLong())
                assertTrue(report.valid)
                assertEquals("GPT", report.format)
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun rejectsDuplicateGptPartitionUniqueGuids() {
        val image = makeGpt()
        System.arraycopy(image, 1024 + 16, image, 1024 + 128 + 16, 16)
        refreshEntryArrayCrc(image)
        refreshHeaderCrc(image, 512)
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertFalse(report.valid)
        assertTrue(report.summary.contains("unique GUIDs"))
    }

    @Test fun rejectsNonZeroGptHeaderReservedField() {
        val image = makeGpt()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(512 + 20, 1)
        refreshHeaderCrc(image, 512)
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertFalse(report.valid)
        assertTrue(report.summary.contains("reserved field"))
    }

    @Test fun rejectsZeroUniqueGptPartitionGuid() {
        val image = makeGpt()
        image.fill(0, 1024 + 16, 1024 + 32)
        refreshEntryArrayCrc(image)
        refreshHeaderCrc(image, 512)
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertFalse(report.valid)
        assertTrue(report.summary.contains("zero unique GUID"))
    }

    @Test fun rejectsProtectiveMbrWithIncorrectBounds() {
        val image = makeGpt()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(454, 2)
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertFalse(report.valid)
        assertTrue(report.summary.contains("Protective MBR"))
    }

    @Test fun rejectsOverflowingGptEntryArrayLba() {
        val image = makeGpt()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putLong(512 + 72, Long.MAX_VALUE)
        refreshHeaderCrc(image, 512)
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertFalse(report.valid)
        assertTrue(report.summary.contains("overflow"))
    }

    @Test fun rejectsCorruptHeaderChecksum() {
        val image = makeGpt()
        // Corrupt the stored header CRC, not the reserved field at offset 20.
        image[512 + 16] = (image[512 + 16].toInt() xor 1).toByte()
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertFalse(report.valid)
        assertTrue(report.summary.contains("CRC32"))
    }



    @Test fun validatesBackupGptHeaderAndPartitionArray() {
        val image = makeGptWithBackup()
        val file = Files.createTempFile("multitool-gpt-valid", ".img")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = DiskImageInspector.inspect(channel, image.size.toLong())
                assertTrue(report.summary + "; warnings=" + report.warnings, report.valid)
                assertTrue(report.summary.contains("backup GPT"))
                assertTrue(report.warnings.none { it.contains("Backup GPT") })
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun rejectsCorruptBackupGptHeader() {
        val image = makeGptWithBackup()
        image[99 * 512 + 20] = (image[99 * 512 + 20].toInt() xor 1).toByte()
        val file = Files.createTempFile("multitool-gpt-bad-header", ".img")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = DiskImageInspector.inspect(channel, image.size.toLong())
                assertFalse(report.valid)
                assertTrue(report.summary.contains("Backup GPT header CRC32"))
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun rejectsBackupPartitionArrayMismatch() {
        val image = makeGptWithBackup()
        image[98 * 512 + 40] = (image[98 * 512 + 40].toInt() xor 1).toByte()
        val backupHeader = ByteBuffer.wrap(image, 99 * 512, 512).slice().order(ByteOrder.LITTLE_ENDIAN)
        val backupEntries = image.copyOfRange(98 * 512, 98 * 512 + 512)
        backupHeader.putInt(88, CRC32().apply { update(backupEntries) }.value.toInt())
        refreshHeaderCrc(image, 99 * 512)
        val file = Files.createTempFile("multitool-gpt-mismatch", ".img")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = DiskImageInspector.inspect(channel, image.size.toLong())
                assertFalse(report.valid)
                assertTrue(report.summary.contains("partition-entry arrays differ"))
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun detectsAndroidSparseImageAndMarksItUnsafeForRawFlash() {
        val image = ByteArray(4096)
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0, 0xed26ff3a.toInt())
            putShort(4, 1)
            putShort(6, 0)
            putShort(8, 28)
            putShort(10, 12)
            putInt(12, 4096)
            putInt(16, 100)
            putInt(20, 2)
        }
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertEquals("Android sparse", report.format)
        assertFalse(report.valid)
        assertTrue(report.summary.contains("expanded"))
    }

    @Test fun detectsIso9660WithoutClaimingItIsBootable() {
        val image = ByteArray(40 * 2048)
        val offset = 16 * 2048
        image[offset] = 1
        System.arraycopy("CD001".toByteArray(Charsets.US_ASCII), 0, image, offset + 1, 5)
        image[offset + 6] = 1
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertEquals("ISO9660", report.format)
        assertTrue(report.valid)
        assertTrue(report.warnings.any { it.contains("does not prove") })
    }

    @Test fun decodesLegacyMbrPartitionEntries() {
        val image = ByteArray(100 * 512)
        image[510] = 0x55
        image[511] = 0xaa.toByte()
        image[450] = 0x07
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(454, 10)
            putInt(458, 40)
        }
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertTrue(report.valid)
        assertEquals("MBR", report.format)
        assertEquals(1, report.partitions.size)
        assertEquals("NTFS / exFAT", report.partitions[0].type)
        assertEquals(10L, report.partitions[0].firstLba)
        assertEquals(49L, report.partitions[0].lastLba)
    }

    @Test fun rejectsMbrPartitionOutsideImageBounds() {
        val image = ByteArray(100 * 512)
        image[510] = 0x55
        image[511] = 0xaa.toByte()
        image[450] = 0x83.toByte()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(454, 99).putInt(458, 10)
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertFalse(report.valid)
        assertTrue(report.summary.contains("bounds"))
    }

    @Test fun rejectsOverlappingGptPartitionsEvenWhenChecksumsAreValid() {
        val image = makeGpt()
        putBounds(image, 1024 + 128, 70L, 85L)
        refreshEntryArrayCrc(image)
        refreshHeaderCrc(image, 512)
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertFalse(report.valid)
        assertTrue(report.summary.contains("overlap"))
    }

    @Test fun rejectsOverlappingMbrPartitions() {
        val image = ByteArray(100 * 512)
        image[510] = 0x55
        image[511] = 0xaa.toByte()
        image[450] = 0x83.toByte()
        image[466] = 0x07
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(454, 10)
            putInt(458, 30)
            putInt(470, 35)
            putInt(474, 20)
        }
        val report = DiskImageInspector.inspect(ByteArrayInputStream(image), image.size.toLong())
        assertFalse(report.valid)
        assertTrue(report.summary.contains("overlap"))
    }

    private fun refreshEntryArrayCrc(image: ByteArray) {
        val entries = image.copyOfRange(1024, 1024 + 128 * 4)
        val header = ByteBuffer.wrap(image, 512, 512).slice().order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(88, CRC32().apply { update(entries) }.value.toInt())
    }

    private fun makeGpt(): ByteArray {
        val image = ByteArray(100 * 512)
        image[510] = 0x55
        image[511] = 0xaa.toByte()
        image[450] = 0xee.toByte()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(454, 1).putInt(458, 99)
        val entries = ByteArray(128 * 4)
        putGuid(entries, 0, "c12a7328-f81f-11d2-ba4b-00a0c93ec93b")
        putGuid(entries, 16, "10000000-0000-4000-8000-000000000001")
        putBounds(entries, 0, 40, 80)
        putGuid(entries, 128, "fe3a2a5d-4f32-41a7-b725-accc3285a309")
        putGuid(entries, 144, "10000000-0000-4000-8000-000000000002")
        putBounds(entries, 128, 81, 90)
        System.arraycopy(entries, 0, image, 1024, entries.size)
        val h = ByteBuffer.wrap(image, 512, 512).slice().order(ByteOrder.LITTLE_ENDIAN)
        h.put("EFI PART".toByteArray(Charsets.US_ASCII))
        h.putInt(8, 0x00010000)
        h.putInt(12, 92)
        h.putLong(24, 1)
        putGuid(image, 512 + 56, "11111111-2222-4333-8444-555555555555")
        h.putLong(32, 99)
        h.putLong(40, 34)
        h.putLong(48, 98)
        h.putLong(72, 2)
        h.putInt(80, 4)
        h.putInt(84, 128)
        h.putInt(88, CRC32().apply { update(entries, 0, entries.size) }.value.toInt())
        // Compute the header checksum over exactly HeaderSize bytes with its CRC field zeroed.
        val header = image.copyOfRange(512, 604)
        header[16] = 0
        header[17] = 0
        header[18] = 0
        header[19] = 0
        val headerCrc = CRC32().apply { update(header, 0, header.size) }.value.toInt()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(512 + 16, headerCrc)
        return image
    }


    private fun makeBrunchGptWithBackup(): ByteArray {
        val sectors = 256
        val entryCount = 128
        val entrySize = 128
        val entryBytes = ByteArray(entryCount * entrySize)
        val specs = listOf(
            Triple("c12a7328-f81f-11d2-ba4b-00a0c93ec93b", "EFI-SYSTEM", 34L to 38L),
            Triple("fe3a2a5d-4f32-41a7-b725-accc3285a309", "KERN-A", 39L to 42L),
            Triple("3cb8e202-3b7e-47dd-8a3c-7ff2a13cfcec", "ROOT-A", 43L to 55L),
            Triple("fe3a2a5d-4f32-41a7-b725-accc3285a309", "KERN-B", 56L to 59L),
            Triple("3cb8e202-3b7e-47dd-8a3c-7ff2a13cfcec", "ROOT-B", 60L to 72L),
            Triple("fe3a2a5d-4f32-41a7-b725-accc3285a309", "KERN-C", 73L to 76L),
            Triple("3cb8e202-3b7e-47dd-8a3c-7ff2a13cfcec", "ROOT-C", 77L to 89L),
            Triple("0fc63daf-8483-4772-8e79-3d69d8477de4", "STATE", 90L to 220L)
        )
        specs.forEachIndexed { index, spec ->
            val offset = index * entrySize
            putGuid(entryBytes, offset, spec.first)
            putGuid(entryBytes, offset + 16, "10000000-0000-4000-8000-" + (index + 1).toString().padStart(12, '0'))
            putBounds(entryBytes, offset, spec.third.first, spec.third.second)
            val name = spec.second.toByteArray(Charsets.UTF_16LE)
            System.arraycopy(name, 0, entryBytes, offset + 56, name.size)
        }

        val image = ByteArray(sectors * 512)
        image[510] = 0x55
        image[511] = 0xaa.toByte()
        image[450] = 0xee.toByte()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(454, 1).putInt(458, sectors - 1)

        val diskGuid = "11111111-2222-4333-8444-555555555555"
        System.arraycopy(entryBytes, 0, image, 2 * 512, entryBytes.size)
        System.arraycopy(entryBytes, 0, image, 223 * 512, entryBytes.size)
        val primary = ByteBuffer.wrap(image, 512, 512).slice().order(ByteOrder.LITTLE_ENDIAN)
        primary.put("EFI PART".toByteArray(Charsets.US_ASCII))
        primary.putInt(8, 0x00010000)
        primary.putInt(12, 92)
        primary.putLong(24, 1L)
        primary.putLong(32, (sectors - 1).toLong())
        primary.putLong(40, 34L)
        primary.putLong(48, 222L)
        primary.putLong(72, 2L)
        primary.putInt(80, entryCount)
        primary.putInt(84, entrySize)
        primary.putInt(88, CRC32().apply { update(entryBytes) }.value.toInt())
        putGuid(image, 512 + 56, diskGuid)
        refreshHeaderCrc(image, 512)

        val backupOffset = (sectors - 1) * 512
        val backup = ByteBuffer.wrap(image, backupOffset, 512).slice().order(ByteOrder.LITTLE_ENDIAN)
        backup.put("EFI PART".toByteArray(Charsets.US_ASCII))
        backup.putInt(8, 0x00010000)
        backup.putInt(12, 92)
        backup.putLong(24, (sectors - 1).toLong())
        backup.putLong(32, 1L)
        backup.putLong(40, 34L)
        backup.putLong(48, 222L)
        backup.putLong(72, 223L)
        backup.putInt(80, entryCount)
        backup.putInt(84, entrySize)
        backup.putInt(88, CRC32().apply { update(entryBytes) }.value.toInt())
        putGuid(image, backupOffset + 56, diskGuid)
        refreshHeaderCrc(image, backupOffset)
        return image
    }

    private fun syncBrunchEntryArrayChecksums(image: ByteArray) {
        val entryBytes = image.copyOfRange(2 * 512, 2 * 512 + 128 * 128)
        val checksum = CRC32().apply { update(entryBytes) }.value.toInt()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(512 + 88, checksum)
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(255 * 512 + 88, checksum)
        System.arraycopy(entryBytes, 0, image, 223 * 512, entryBytes.size)
        refreshHeaderCrc(image, 512)
        refreshHeaderCrc(image, 255 * 512)
    }

    private fun refreshHeaderCrc(image: ByteArray, offset: Int) {
        val size = ByteBuffer.wrap(image, offset, 512).slice().order(ByteOrder.LITTLE_ENDIAN).getInt(12)
        for (i in offset + 16..offset + 19) image[i] = 0
        val value = CRC32().apply { update(image, offset, size) }.value.toInt()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).putInt(offset + 16, value)
    }

    private fun makeGptWithBackup(): ByteArray {
        val image = makeGpt()
        val primaryHeader = ByteBuffer.wrap(image, 512, 512).slice().order(ByteOrder.LITTLE_ENDIAN)
        primaryHeader.putLong(48, 97L)
        refreshHeaderCrc(image, 512)
        System.arraycopy(image, 2 * 512, image, 98 * 512, 512)
        val backup = ByteBuffer.wrap(image, 99 * 512, 512).slice().order(ByteOrder.LITTLE_ENDIAN)
        System.arraycopy(image, 512, image, 99 * 512, 512)
        backup.putLong(24, 99L)
        backup.putLong(32, 1L)
        backup.putLong(72, 98L)
        refreshHeaderCrc(image, 99 * 512)
        return image
    }



    private fun putGuid(target: ByteArray, offset: Int, guid: String) {
        val parts = guid.split("-")
        val b = ByteBuffer.wrap(target, offset, 16).slice().order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(parts[0].toLong(16).toInt())
        b.putShort(parts[1].toInt(16).toShort())
        b.putShort(parts[2].toInt(16).toShort())
        val tail = parts[3] + parts[4]
        for (i in 0 until 8) target[offset + 8 + i] = tail.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }

    private fun putBounds(target: ByteArray, offset: Int, first: Long, last: Long) {
        ByteBuffer.wrap(target, offset, 128).slice().order(ByteOrder.LITTLE_ENDIAN).apply {
            putLong(32, first)
            putLong(40, last)
        }
    }
}

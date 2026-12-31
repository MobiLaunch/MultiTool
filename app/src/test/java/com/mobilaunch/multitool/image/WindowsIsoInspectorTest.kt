package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.zip.CRC32

class WindowsIsoInspectorTest {
    @Test fun identifiesWindowsSetupFilesAndElToritoBootCatalog() {
        val image = makeWindowsIso(1024L * 1024L)
        val file = Files.createTempFile("multitool-windows-iso", ".iso")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = DiskImageInspector.inspect(channel, image.size.toLong())
                assertEquals("Windows ISO", report.format)
                assertTrue(report.valid)
                assertTrue(report.summary.contains("Windows installation media"))
                assertTrue(report.summary.contains("EFI"))
                assertEquals(WindowsIsoArchitectureDetector.Architecture.X64, report.windowsArchitecture)
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun warnsWhenWindowsIsoIsNotHybridUsbMedia() {
        val image = makeWindowsIso(1024L, includeHybridMbr = false)
        val file = Files.createTempFile("multitool-windows-nonhybrid", ".iso")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = WindowsIsoInspector.inspect(channel, image.size.toLong())
                assertEquals("Windows ISO", report.format)
                assertTrue(report.valid)
                assertTrue(report.summary.contains("non-hybrid ISO"))
                assertTrue(report.warnings.any { it.contains("Raw image writing alone") })
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun flagsIso9660FileSizeCeilingAsNeedingUdfInspection() {
        val image = makeWindowsIso(0xffffffffL)
        val file = Files.createTempFile("multitool-large-wim", ".iso")
        try {
            FileChannel.open(file, StandardOpenOption.WRITE).use { channel ->
                channel.write(ByteBuffer.wrap(image), 0L)
                // Extend the sparse test ISO so the declared 0xffffffff-byte extent is in bounds.
                channel.write(ByteBuffer.wrap(byteArrayOf(0)), 25L * 2048L + 0xffff_ffffL - 1L)
            }
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = WindowsIsoInspector.inspect(channel, channel.size())
                assertTrue(report.warnings.any { it.contains("32-bit file-size ceiling") })
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun identifiesLinuxIsoAndChecksHybridMbrForRawUsbUse() {
        val image = makeWindowsIso(1024L, linuxOnly = true)
        val file = Files.createTempFile("multitool-linux-iso", ".iso")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = DiskImageInspector.inspect(channel, image.size.toLong())
                assertEquals("Linux ISO", report.format)
                assertTrue(report.valid)
                assertTrue(report.summary.contains("hybrid MBR present"))
                assertEquals(true, report.rawUsbCompatible)
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun warnsWhenLinuxIsoHasNoHybridMbr() {
        val image = makeWindowsIso(1024L, linuxOnly = true, includeHybridMbr = false)
        val file = Files.createTempFile("multitool-linux-nonhybrid", ".iso")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = DiskImageInspector.inspect(channel, image.size.toLong())
                assertEquals("Linux ISO", report.format)
                assertFalse(report.summary.contains("hybrid MBR present"))
                assertEquals(false, report.rawUsbCompatible)
                assertTrue(report.warnings.any { it.contains("No valid hybrid MBR") })
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun doesNotTreatProtectiveGptMbrAsLinuxHybridMbr() {
        val image = makeWindowsIso(1024L, linuxOnly = true, includeHybridMbr = false)
        image[450] = 0xee.toByte()
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(454, 1).putInt(458, image.size / 512 - 1)
        val file = Files.createTempFile("multitool-linux-protective-mbr", ".iso")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = DiskImageInspector.inspect(channel, image.size.toLong())
                assertFalse(report.summary.contains("hybrid MBR present"))
                assertTrue(report.warnings.any { it.contains("No valid hybrid MBR") })
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun detectsUdfVolumeDescriptorSequenceWithValidTags() {
        val image = makeWindowsIso(1024L).copyOf(300 * 2048)
        fun crc16(bytes: ByteArray, offset: Int, length: Int): Int {
            var crc = 0
            for (i in offset until offset + length) {
                crc = crc xor ((bytes[i].toInt() and 255) shl 8)
                repeat(8) { crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x1021) and 0xffff else (crc shl 1) and 0xffff }
            }
            return crc
        }
        fun tag(id: Int, location: Int): ByteArray {
            val d = ByteArray(2048)
            val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
            b.putShort(0, id.toShort()).putShort(8, 0).putShort(10, 2032.toShort()).putInt(12, location)
            b.putShort(8, crc16(d, 16, 2032).toShort())
            d[4] = (0 until 16).filter { it != 4 }.sumOf { d[it].toInt() and 255 }.toByte()
            return d
        }
        val anchor = tag(2, 256)
        ByteBuffer.wrap(anchor).order(ByteOrder.LITTLE_ENDIAN).putInt(16, 4 * 2048).putInt(20, 257)
        ByteBuffer.wrap(anchor).order(ByteOrder.LITTLE_ENDIAN).putShort(8, crc16(anchor, 16, 2032).toShort())
        anchor[4] = (0 until 16).filter { it != 4 }.sumOf { anchor[it].toInt() and 255 }.toByte()
        val lvd = tag(6, 257)
        ByteBuffer.wrap(lvd).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(212, 2048)
            .putInt(248, 2048).putInt(252, 1).putShort(262, 0)
            .putInt(264, 12).putInt(268, 2)
        lvd[440] = 1
        lvd[441] = 6
        ByteBuffer.wrap(lvd).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(442, 1).putShort(444, 7)
        lvd[446] = 1
        lvd[447] = 6
        ByteBuffer.wrap(lvd).order(ByteOrder.LITTLE_ENDIAN).putShort(448, 1).putShort(450, 8)
        ByteBuffer.wrap(lvd).order(ByteOrder.LITTLE_ENDIAN).putShort(8, crc16(lvd, 16, 2032).toShort())
        lvd[4] = (0 until 16).filter { it != 4 }.sumOf { lvd[it].toInt() and 255 }.toByte()
        val file = Files.createTempFile("multitool-udf", ".iso")
        try {
            System.arraycopy(anchor, 0, image, 256 * 2048, 2048)
            System.arraycopy(lvd, 0, image, 257 * 2048, 2048)
            val partition = tag(5, 258)
        ByteBuffer.wrap(partition).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(22, 7).putInt(188, 270).putInt(192, 20)
        ByteBuffer.wrap(partition).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(8, crc16(partition, 16, 2032).toShort())
        partition[4] = (0 until 16).filter { it != 4 }.sumOf { partition[it].toInt() and 255 }.toByte()
        System.arraycopy(partition, 0, image, 258 * 2048, 2048)
        val secondPartition = tag(5, 259)
        ByteBuffer.wrap(secondPartition).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(22, 8).putInt(188, 280).putInt(192, 10)
        ByteBuffer.wrap(secondPartition).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(8, crc16(secondPartition, 16, 2032).toShort())
        secondPartition[4] = (0 until 16).filter { it != 4 }.sumOf { secondPartition[it].toInt() and 255 }.toByte()
        System.arraycopy(secondPartition, 0, image, 259 * 2048, 2048)
        System.arraycopy(tag(8, 260), 0, image, 260 * 2048, 2048)
        val fsd = tag(256, 1)
        ByteBuffer.wrap(fsd).order(ByteOrder.LITTLE_ENDIAN).putInt(400, 2048).putInt(404, 2).putShort(408, 0)
        ByteBuffer.wrap(fsd).order(ByteOrder.LITTLE_ENDIAN).putShort(8, crc16(fsd, 16, 2032).toShort())
        fsd[4] = (0 until 16).filter { it != 4 }.sumOf { fsd[it].toInt() and 255 }.toByte()
        System.arraycopy(fsd, 0, image, 271 * 2048, 2048)
        fun fileEntry(
            physicalBlock: Int, logicalBlock: Int, fileType: Int, infoLength: Long,
            data: ByteArray, useContinuation: Boolean = false
        ) {
            val fe = tag(261, logicalBlock)
            fe[27] = fileType.toByte()
            val b = ByteBuffer.wrap(fe).order(ByteOrder.LITTLE_ENDIAN)
            if (useContinuation) {
                b.putShort(34, 0).putLong(56, infoLength).putInt(168, 0).putInt(172, 8)
                b.putInt(176, (3L shl 30 or 32L).toInt()).putInt(180, 5)
                val aed = tag(258, 5)
                ByteBuffer.wrap(aed).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(20, 8).putInt(24, data.size).putInt(28, 6)
                ByteBuffer.wrap(aed).order(ByteOrder.LITTLE_ENDIAN).putShort(10, 16.toShort())
                ByteBuffer.wrap(aed).order(ByteOrder.LITTLE_ENDIAN).putShort(8, crc16(aed, 16, 16).toShort())
                aed[4] = (0 until 16).filter { it != 4 }.sumOf { aed[it].toInt() and 255 }.toByte()
                System.arraycopy(aed, 0, image, 275 * 2048, 2048)
                System.arraycopy(data, 0, image, 276 * 2048, data.size)
            } else {
                b.putShort(34, 3).putLong(56, infoLength).putInt(168, 0).putInt(172, data.size)
                System.arraycopy(data, 0, fe, 176, data.size)
            }
            ByteBuffer.wrap(fe).order(ByteOrder.LITTLE_ENDIAN).putShort(8, crc16(fe, 16, 2032).toShort())
            fe[4] = (0 until 16).filter { it != 4 }.sumOf { fe[it].toInt() and 255 }.toByte()
            System.arraycopy(fe, 0, image, physicalBlock * 2048, 2048)
        }
        fun fid(name: String, block: Int, directory: Boolean, partitionReference: Int = 0): ByteArray {
            val encoded = byteArrayOf(8) + name.toByteArray(Charsets.ISO_8859_1)
            val rawLength = 38 + encoded.size
            val length = (rawLength + 3) and -4
            val d = ByteArray(length)
            ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(0, 257).putInt(12, 2).putShort(16, 1) .put(18, (if (directory) 2 else 0).toByte()).put(19, encoded.size.toByte())
                .putInt(20, 2048).putInt(24, block).putShort(28, partitionReference.toShort()).putShort(36, 0)
            System.arraycopy(encoded, 0, d, 38, encoded.size)
            ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN).putShort(10, (length - 16).toShort())
            ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN).putShort(8, crc16(d, 16, length - 16).toShort())
            d[4] = (0 until 16).filter { it != 4 }.sumOf { d[it].toInt() and 255 }.toByte()
            return d
        }
        val rootData = fid("SOURCES", 3, true) + fid("INDIRECT.BIN", 4, false)
        fileEntry(272, 2, 4, rootData.size.toLong(), rootData, useContinuation = true)
        val sourceData = fid("INSTALL.WIM", 4, false, partitionReference = 1)
        fileEntry(273, 3, 4, sourceData.size.toLong(), sourceData)
        fileEntry(287, 7, 5, 1234L, byteArrayOf())
        fileEntry(284, 4, 5, 5L * 1024L * 1024L * 1024L, byteArrayOf())
        val indirect = tag(259, 4)
        indirect[27] = 3
        ByteBuffer.wrap(indirect).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(36, 2048).putInt(40, 7).putShort(44, 1)
        ByteBuffer.wrap(indirect).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(8, crc16(indirect, 16, 2032).toShort())
        indirect[4] = (0 until 16).filter { it != 4 }.sumOf { indirect[it].toInt() and 255 }.toByte()
        System.arraycopy(indirect, 0, image, 274 * 2048, 2048)
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val result = UdfVolumeInspector.inspect(channel, image.size.toLong())
                assertTrue(result.detected)
                assertEquals(2048, result.logicalBlockSize)
                 assertEquals(2, result.partitionMapCount)
                 assertEquals(280L, result.partitionMappings[1]?.start)
                 assertEquals(10L, result.partitionMappings[1]?.length)
                 assertEquals(271L * 2048L, result.fileSetDescriptorOffset)
                 assertEquals(272L * 2048L, result.rootDirectoryOffset)
                 val files = UdfVolumeInspector.inspectFiles(channel, image.size.toLong(), result)
                 assertEquals(5L * 1024L * 1024L * 1024L, files["SOURCES/INSTALL.WIM"]?.sizeBytes)
                 assertEquals(1234L, files["INDIRECT.BIN"]?.sizeBytes)
                 val windowsReport = WindowsIsoInspector.inspect(channel, image.size.toLong())
                  assertTrue(windowsReport.warnings.any { it.contains("valid .swm parts") })
                  val catalog = Iso9660FileCatalog.inspect(channel, image.size.toLong())
                  val mediaPlan = WindowsUsbMediaPreparer.prepare(catalog, 16L * 1024L * 1024L * 1024L, 512)
                  assertTrue("Unexpected UDF-aware media plan: $mediaPlan",
                      mediaPlan is WindowsUsbMediaPreparer.Result.RequiresWimSplit)
            }

            // Rebuild the LVD with a real Type-2 virtual partition map and
            // verify discovery reports the unsupported translation explicitly.
            val type2Image = image.copyOf()
            val type2LvdOffset = 257 * 2048
            val type2Lvd = type2Image.copyOfRange(type2LvdOffset, type2LvdOffset + 2048)
            type2Lvd[440] = 2
            type2Lvd[441] = 64
            ByteBuffer.wrap(type2Lvd).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(442, 1).putShort(444, 7)
            type2Lvd[446] = 0
            "*UDF Virtual Partition".toByteArray(Charsets.US_ASCII).copyInto(type2Lvd, destinationOffset = 447)
            ByteBuffer.wrap(type2Lvd).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(264, 64).putInt(268, 1)
                .putShort(8, crc16(type2Lvd, 16, 2032).toShort())
            type2Lvd[4] = (0 until 16).filter { it != 4 }.sumOf { type2Lvd[it].toInt() and 255 }.toByte()
            System.arraycopy(type2Lvd, 0, type2Image, type2LvdOffset, 2048)
            Files.write(file, type2Image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val result = UdfVolumeInspector.inspect(channel, type2Image.size.toLong())
                assertEquals(listOf("Type-2 virtual partition map"), result.unsupportedPartitionMaps)
                assertNull(result.rootDirectoryOffset)
                val report = WindowsIsoInspector.inspect(channel, type2Image.size.toLong())
                assertTrue(report.warnings.any { it.contains("Type-2 virtual partition map") })
            }
        } finally { Files.deleteIfExists(file) }
    }


    @Test fun classifiesUnsupportedUdfTypeTwoPartitionMaps() {
        assertEquals(
            "Type-2 virtual partition map",
            UdfVolumeInspector.describePartitionMap(2, 64, "*UDF Virtual Partition")
        )
        assertEquals(
            "Type-2 sparable partition map",
            UdfVolumeInspector.describePartitionMap(2, 64, "*UDF Sparable Partition")
        )
        assertEquals(
            "Type-2 metadata partition map",
            UdfVolumeInspector.describePartitionMap(2, 64, "*UDF Metadata Partition")
        )
        assertTrue(UdfVolumeInspector.describePartitionMap(2, 64, "unknown").startsWith("Unknown Type-2"))
        assertTrue(UdfVolumeInspector.describePartitionMap(1, 5, "").contains("Malformed"))
    }

    @Test fun rejectsCorruptElToritoCatalogChecksum() {
        val image = makeWindowsIso(1024L)
        image[20 * 2048 + 10] = (image[20 * 2048 + 10].toInt() xor 1).toByte()
        val file = Files.createTempFile("multitool-bad-catalog", ".iso")
        try {
            Files.write(file, image)
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                val report = WindowsIsoInspector.inspect(channel, image.size.toLong())
                assertFalse(report.valid)
                assertTrue(report.summary.contains("catalog validation entry is invalid"))
            }
        } finally { Files.deleteIfExists(file) }
    }

    private fun putBothEndian32(bytes: ByteArray, offset: Int, value: Long) {
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(offset, value.toInt())
        ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).putInt(offset + 4, value.toInt())
    }

    private fun makeWindowsIso(installWimSize: Long, linuxOnly: Boolean = false, includeHybridMbr: Boolean = true): ByteArray {
        // The logical ISO is deliberately sparse on disk; the test payload is metadata-only.
        val bytes = ByteArray(2 * 1024 * 1024)
        fun descriptor(sector: Int, type: Int): ByteArray {
            val d = ByteArray(2048)
            d[0] = type.toByte()
            System.arraycopy("CD001".toByteArray(), 0, d, 1, 5)
            d[6] = 1
            return d
        }
        val pvd = descriptor(16, 1)
        System.arraycopy("MULTITOOL_WIN".toByteArray(), 0, pvd, 40, 13)
        // Root directory record uses ISO9660 both-endian extent and length fields.
        pvd[156] = 34
        pvd[156 + 25] = 2
        pvd[156 + 32] = 1
        pvd[156 + 33] = 0
        putBothEndian32(pvd, 158, 21L)
        putBothEndian32(pvd, 166, 2048L)
        System.arraycopy(pvd, 0, bytes, 16 * 2048, 2048)
        val boot = descriptor(17, 0)
        System.arraycopy("EL TORITO SPECIFICATION".toByteArray(), 0, boot, 7, 23)
        ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN).putInt(71, 20)
        System.arraycopy(boot, 0, bytes, 17 * 2048, 2048)
        System.arraycopy(descriptor(18, 255), 0, bytes, 18 * 2048, 2048)
        val catalog = ByteArray(2048)
        catalog[0] = 1
        catalog[1] = 0xef.toByte()
        catalog[30] = 0x55
        catalog[31] = 0xaa.toByte()
        val sum = (0 until 16).filter { it != 14 }.sumOf { i -> (catalog[i * 2].toInt() and 255) + ((catalog[i * 2 + 1].toInt() and 255) shl 8) }
        ByteBuffer.wrap(catalog).order(ByteOrder.LITTLE_ENDIAN).putShort(28, (-sum).toShort())
        catalog[32] = 0x88.toByte()
        System.arraycopy(catalog, 0, bytes, 20 * 2048, 2048)

        // Root directory with SOURCES and BOOTMGR entries.
        val root = ByteArray(2048)
        var pos = 0
        fun record(name: ByteArray, extent: Int, size: Long, directory: Boolean) {
            val length = 33 + name.size + if (name.size % 2 == 0) 1 else 0
            val r = ByteArray(length)
            r[0] = length.toByte()
            putBothEndian32(r, 2, extent.toLong())
            putBothEndian32(r, 10, size)
            r[25] = if (directory) 2 else 0
            r[32] = name.size.toByte()
            System.arraycopy(name, 0, r, 33, name.size)
            System.arraycopy(r, 0, root, pos, r.size)
            pos += r.size
        }
        record(byteArrayOf(0), 21, 2048, true)
        record(byteArrayOf(1), 21, 2048, true)
        if (linuxOnly) {
            record("CASPER".toByteArray(), 22, 2048, true)
        } else {
            record("SOURCES".toByteArray(), 22, 2048, true)
            record("BOOTMGR;1".toByteArray(), 23, 1024, false)
            record("EFI".toByteArray(), 23, 2048, true)
        }
        System.arraycopy(root, 0, bytes, 21 * 2048, 2048)
        val sources = ByteArray(2048)
        pos = 0
        fun sourceRecord(name: String, extent: Int, size: Long) {
            val n = name.toByteArray()
            val length = 33 + n.size + if (n.size % 2 == 0) 1 else 0
            val r = ByteArray(length)
            r[0] = length.toByte()
            putBothEndian32(r, 2, extent.toLong())
            putBothEndian32(r, 10, size)
            r[32] = n.size.toByte()
            System.arraycopy(n, 0, r, 33, n.size)
            System.arraycopy(r, 0, sources, pos, r.size)
            pos += r.size
        }
        // Add dot entries and setup payload records.
        sourceRecord("\u0000", 22, 2048)
        sourceRecord("\u0001", 22, 2048)
        if (linuxOnly) {
            sourceRecord("VMLINUZ;1", 24, 1024L * 1024L)
        } else {
            sourceRecord("BOOT.WIM;1", 24, 512L * 1024L)
            sourceRecord("INSTALL.WIM;1", 25, installWimSize)
        }
        System.arraycopy(sources, 0, bytes, 22 * 2048, 2048)
        // EFI boot directory hierarchy.
        val efi = ByteArray(2048)
        val efiName = "BOOT".toByteArray()
        val bootName = "BOOTX64.EFI;1".toByteArray()
        // Put EFI/BOOT/BOOTX64.EFI in flat path records to exercise directory walk.
        val efiRoot = ByteArray(2048)
        val efiRec = ByteArray(33 + efiName.size + 1)
        efiRec[0] = efiRec.size.toByte()
        putBothEndian32(efiRec, 2, 26L)
        putBothEndian32(efiRec, 10, 2048L)
        efiRec[25] = 2; efiRec[32] = efiName.size.toByte()
        System.arraycopy(efiName, 0, efiRec, 33, efiName.size)
        System.arraycopy(efiRec, 0, efiRoot, 0, efiRec.size)
        System.arraycopy(efiRoot, 0, bytes, 23 * 2048, 2048)
        val efiBootDir = ByteArray(2048)
        val bootRec = ByteArray(33 + bootName.size + 1)
        bootRec[0] = bootRec.size.toByte()
        putBothEndian32(bootRec, 2, 27L)
        putBothEndian32(bootRec, 10, 2048L)
        bootRec[25] = 0; bootRec[32] = bootName.size.toByte()
        System.arraycopy(bootName, 0, bootRec, 33, bootName.size)
        System.arraycopy(bootRec, 0, efiBootDir, 0, bootRec.size)
        System.arraycopy(efiBootDir, 0, bytes, 26 * 2048, 2048)
        val bootFile = ByteArray(2048)
        val efiFileName = "BOOTX64.EFI;1".toByteArray()
        val efiFileRec = ByteArray(33 + efiFileName.size)
        efiFileRec[0] = efiFileRec.size.toByte()
        putBothEndian32(efiFileRec, 2, 28L)
        putBothEndian32(efiFileRec, 10, 512L)
        efiFileRec[32] = efiFileName.size.toByte()
        System.arraycopy(efiFileName, 0, efiFileRec, 33, efiFileName.size)
        System.arraycopy(efiFileRec, 0, bootFile, 0, efiFileRec.size)
        System.arraycopy(bootFile, 0, bytes, 27 * 2048, 2048)
        if (includeHybridMbr) {
            bytes[450] = 0x83.toByte()
            bytes[510] = 0x55
            bytes[511] = 0xaa.toByte()
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(454, 1).putInt(458, bytes.size / 512 - 1)
        }
        return bytes
    }
}

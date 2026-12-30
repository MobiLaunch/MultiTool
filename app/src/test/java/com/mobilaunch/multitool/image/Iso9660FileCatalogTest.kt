package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

class Iso9660FileCatalogTest {
    private fun writeBoth(bytes: ByteArray, offset: Int, value: Long) {
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(value.toInt())
        ByteBuffer.wrap(bytes, offset + 4, 4).order(ByteOrder.BIG_ENDIAN).putInt(value.toInt())
    }

    private fun directoryRecord(name: ByteArray, extent: Long, size: Long, directory: Boolean): ByteArray {
        val length = 33 + name.size + if (name.size % 2 == 0) 1 else 0
        return ByteArray(length).also { record ->
            record[0] = length.toByte()
            writeBoth(record, 2, extent)
            writeBoth(record, 10, size)
            record[25] = if (directory) 0x02 else 0
            record[28] = 1
            record[30] = 0
            record[31] = 1
            record[32] = name.size.toByte()
            name.copyInto(record, 33)
        }
    }

    private fun buildIso(path: java.nio.file.Path): FileChannel {
        val channel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)
        channel.truncate(64L * 2048)
        val pvd = ByteArray(2048)
        pvd[0] = 1
        "CD001".toByteArray().copyInto(pvd, 1)
        pvd[6] = 1
        "MULTITOOL".toByteArray().copyInto(pvd, 40)
        directoryRecord(byteArrayOf(0), 20, 2048, true).copyInto(pvd, 156)
        channel.write(ByteBuffer.wrap(pvd), 16L * 2048)
        val terminator = ByteArray(2048)
        terminator[0] = 0xff.toByte()
        "CD001".toByteArray().copyInto(terminator, 1)
        terminator[6] = 1
        channel.write(ByteBuffer.wrap(terminator), 17L * 2048)

        val root = ByteArray(2048)
        var offset = 0
        for (record in listOf(
            directoryRecord(byteArrayOf(0), 20, 2048, true),
            directoryRecord(byteArrayOf(1), 20, 2048, true),
            directoryRecord("SOURCES".toByteArray(), 22, 2048, true),
            directoryRecord("BOOT.WIM;1".toByteArray(), 21, 4, false)
        )) { record.copyInto(root, offset); offset += record.size }
        channel.write(ByteBuffer.wrap(root), 20L * 2048)

        val sources = ByteArray(2048)
        offset = 0
        for (record in listOf(
            directoryRecord(byteArrayOf(0), 22, 2048, true),
            directoryRecord(byteArrayOf(1), 20, 2048, true),
            directoryRecord("INSTALL.WIM;1".toByteArray(), 23, 5, false)
        )) { record.copyInto(sources, offset); offset += record.size }
        channel.write(ByteBuffer.wrap(sources), 22L * 2048)
        channel.write(ByteBuffer.wrap("BOOT".toByteArray()), 21L * 2048)
        channel.write(ByteBuffer.wrap("WIM!!".toByteArray()), 23L * 2048)
        return channel
    }

    @Test fun catalogsNestedFilesAndStreamsTheirExactExtents() {
        val path = Files.createTempFile("multitool-iso", ".iso")
        try {
            buildIso(path).use { channel ->
                val catalog = Iso9660FileCatalog.inspect(channel, channel.size())
                assertEquals("MULTITOOL", catalog.volumeIdentifier)
                assertTrue(catalog.files.any { it.path == "SOURCES/INSTALL.WIM" && it.sizeBytes == 5L })
                assertEquals("WIM!!", catalog.open("sources/install.wim").use { it.readBytes().decodeToString() })
                assertEquals("BOOT", catalog.open("BOOT.WIM").use { it.readBytes().decodeToString() })
            }
        } finally { Files.deleteIfExists(path) }
    }

    @Test fun reportsUnsupportedMultiExtentFilesAndRefusesToOpenThem() {
        val path = Files.createTempFile("multitool-iso-multi", ".iso")
        try {
            buildIso(path).use { channel ->
                val root = ByteArray(2048)
                val record = directoryRecord("SPLIT.BIN;1".toByteArray(), 21, 4, false)
                record[25] = 0x80.toByte()
                record.copyInto(root)
                channel.write(ByteBuffer.wrap(root), 20L * 2048)
                val catalog = Iso9660FileCatalog.inspect(channel, channel.size())
                assertTrue(catalog.warnings.any { it.contains("Multi-extent") })
                assertThrows(IllegalArgumentException::class.java) { catalog.open("SPLIT.BIN") }
                assertThrows(IllegalArgumentException::class.java) { catalog.sourceFiles() }
            }
        } finally { Files.deleteIfExists(path) }
    }

    @Test fun rejectsMismatchedBothEndianExtentFields() {
        val path = Files.createTempFile("multitool-iso-invalid", ".iso")
        try {
            buildIso(path).use { channel ->
                val pvd = ByteArray(2048)
                channel.read(ByteBuffer.wrap(pvd), 16L * 2048)
                pvd[160] = (pvd[160].toInt() + 1).toByte()
                channel.write(ByteBuffer.wrap(pvd), 16L * 2048)
                assertThrows(IllegalArgumentException::class.java) {
                    Iso9660FileCatalog.inspect(channel, channel.size())
                }
            }
        } finally { Files.deleteIfExists(path) }
    }
    @Test fun preservesOutOfBoundsFileMetadataButRefusesToStreamIt() {
        val path = Files.createTempFile("multitool-iso-out-of-bounds", ".iso")
        try {
            buildIso(path).use { channel ->
                val root = ByteArray(2048)
                channel.read(ByteBuffer.wrap(root), 20L * 2048)
                val bootRecordOffset = 34 + 34 + 33 + "SOURCES".length
                writeBoth(root, bootRecordOffset + 10, 1_000_000L)
                channel.write(ByteBuffer.wrap(root), 20L * 2048)
                val catalog = Iso9660FileCatalog.inspect(channel, channel.size())
                assertTrue(catalog.files.any { it.path == "BOOT.WIM" && !it.extentInBounds })
                assertTrue(catalog.warnings.any { it.contains("cannot be streamed") })
                assertThrows(IllegalArgumentException::class.java) { catalog.sourceFiles() }
                assertThrows(IllegalArgumentException::class.java) { catalog.open("BOOT.WIM") }
            }
        } finally { Files.deleteIfExists(path) }
    }

    @Test fun refusesIso9660MaximumFileSizeBecauseTrueLengthMayBeInUdf() {
        val path = Files.createTempFile("multitool-iso-size-ceiling", ".iso")
        try {
            buildIso(path).use { channel ->
                val root = ByteArray(2048)
                var offset = 0
                for (record in listOf(
                    directoryRecord(byteArrayOf(0), 20, 2048, true),
                    directoryRecord(byteArrayOf(1), 20, 2048, true),
                    directoryRecord("INSTALL.WIM;1".toByteArray(), 21, 0xffff_ffffL, false)
                )) { record.copyInto(root, offset); offset += record.size }
                channel.write(ByteBuffer.wrap(root), 20L * 2048)
                val finalByte = 21L * 2048 + 0xffff_ffffL - 1L
                channel.write(ByteBuffer.wrap(byteArrayOf(1)), finalByte)
                val catalog = Iso9660FileCatalog.inspect(channel, channel.size())
                val entry = catalog.files.single { it.path == "INSTALL.WIM" }
                assertTrue(entry.sizeAmbiguous)
                assertTrue(catalog.warnings.any { it.contains("true size requires verified UDF metadata") })
                assertThrows(IllegalArgumentException::class.java) { catalog.open("INSTALL.WIM") }
                assertThrows(IllegalArgumentException::class.java) { catalog.sourceFiles() }
            }
        } finally { Files.deleteIfExists(path) }
    }

}

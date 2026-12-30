package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Fat32DirectoryEntryEncoderTest {
    private fun word(record: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(record, offset, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff

    @Test fun emitsLongNameEntriesBeforeShortEntryInDescendingOrdinalOrder() {
        val name = "Windows Installer Payload.bin"
        val short = Fat32DirectoryEntryEncoder.makeShortName(name)
        val encoded = Fat32DirectoryEntryEncoder.encode(
            name, short, Fat32DirectoryEntryEncoder.ATTR_ARCHIVE, 0x123456L, 1234L)
        assertEquals(4, encoded.records.size) // three LFN records + one short entry
        assertEquals(0x43, encoded.records[0][0].toInt() and 0xff)
        assertEquals(2, encoded.records[1][0].toInt() and 0xff)
        assertEquals(1, encoded.records[2][0].toInt() and 0xff)
        assertEquals(0x0f, encoded.records[0][11].toInt() and 0xff)
        assertEquals(0x20, encoded.records.last()[11].toInt() and 0xff)
        assertEquals(0x3456, word(encoded.records.last(), 26))
        assertEquals(0x0012, word(encoded.records.last(), 20))
        assertEquals(1234, ByteBuffer.wrap(encoded.records.last(), 28, 4)
            .order(ByteOrder.LITTLE_ENDIAN).int)
    }

    @Test fun encodesUtf16LongNameAndNullTerminator() {
        val name = "Résumé-📦.iso"
        val encoded = Fat32DirectoryEntryEncoder.encode(
            name, Fat32DirectoryEntryEncoder.makeShortName(name),
            Fat32DirectoryEntryEncoder.ATTR_ARCHIVE, 3L, 10L)
        val lfn = encoded.records.first()
        assertEquals('R'.code, word(lfn, 1))
        assertEquals(0x0f, lfn[11].toInt() and 0xff)
    }

    @Test fun usesOneLfnRecordForShortNamesAndPadsUnusedSlots() {
        val name = "bootx64.efi"
        val encoded = Fat32DirectoryEntryEncoder.encode(
            name, Fat32DirectoryEntryEncoder.makeShortName(name),
            Fat32DirectoryEntryEncoder.ATTR_ARCHIVE, 5L, 100L)
        assertEquals(2, encoded.records.size)
        assertEquals(0x41, encoded.records.first()[0].toInt() and 0xff)
        assertEquals(0, word(encoded.records.first(), 1 + name.length * 2))
    }

    @Test fun rejectsInvalidNamesAndOutOfRangeMetadata() {
        val short = Fat32DirectoryEntryEncoder.makeShortName("bad.txt")
        assertThrows(IllegalArgumentException::class.java) {
            Fat32DirectoryEntryEncoder.encode("../bad.txt", short, 0x20, 3L, 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Fat32DirectoryEntryEncoder.encode("x".repeat(256), short, 0x20, 3L, 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Fat32DirectoryEntryEncoder.encode("bad.txt", short, 0x20, 3L, 0x1_0000_0000L)
        }
    }

    @Test fun createsStableElevenByteShortNameAliases() {
        val alias = Fat32DirectoryEntryEncoder.makeShortName("install.wim")
        assertEquals(11, alias.size)
        assertEquals("INSTALL WIM", String(alias, Charsets.US_ASCII))
    }
}

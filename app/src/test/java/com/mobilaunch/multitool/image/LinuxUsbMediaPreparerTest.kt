package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

class LinuxUsbMediaPreparerTest {
    private fun both(bytes: ByteArray, offset: Int, value: Long) {
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(value.toInt())
        ByteBuffer.wrap(bytes, offset + 4, 4).order(ByteOrder.BIG_ENDIAN).putInt(value.toInt())
    }

    private fun record(name: ByteArray, extent: Long, size: Long, directory: Boolean): ByteArray {
        val length = 33 + name.size + if (name.size % 2 == 0) 1 else 0
        return ByteArray(length).also {
            it[0] = length.toByte()
            both(it, 2, extent)
            both(it, 10, size)
            it[25] = if (directory) 2 else 0
            it[28] = 1
            it[30] = 0
            it[31] = 1
            it[32] = name.size.toByte()
            name.copyInto(it, 33)
        }
    }

    private fun writeDirectory(channel: FileChannel, lba: Long, parent: Long, entries: List<ByteArray>) {
        val data = ByteArray(2048)
        var offset = 0
        val records = listOf(
            record(byteArrayOf(0), lba, 2048, true),
            record(byteArrayOf(1), parent, 2048, true)
        ) + entries
        records.forEach {
            it.copyInto(data, offset)
            offset += it.size
        }
        channel.write(ByteBuffer.wrap(data), lba * 2048L)
    }

    private fun iso(): Pair<java.nio.file.Path, FileChannel> {
        val path = Files.createTempFile("multitool-linux-iso", ".iso")
        val channel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)
        channel.truncate(128L * 2048L)
        val pvd = ByteArray(2048)
        pvd[0] = 1
        "CD001".toByteArray().copyInto(pvd, 1)
        pvd[6] = 1
        "LINUXTEST".toByteArray().copyInto(pvd, 40)
        record(byteArrayOf(0), 20, 2048, true).copyInto(pvd, 156)
        channel.write(ByteBuffer.wrap(pvd), 16L * 2048L)
        val terminator = ByteArray(2048)
        terminator[0] = 0xff.toByte()
        "CD001".toByteArray().copyInto(terminator, 1)
        terminator[6] = 1
        channel.write(ByteBuffer.wrap(terminator), 17L * 2048L)

        writeDirectory(channel, 20, 20, listOf(record("EFI".toByteArray(), 21, 2048, true),
            record("BOOT".toByteArray(), 23, 2048, true), record("CASPER".toByteArray(), 25, 2048, true)))
        writeDirectory(channel, 21, 20, listOf(record("BOOT".toByteArray(), 22, 2048, true)))
        writeDirectory(channel, 22, 21, listOf(record("BOOTX64.EFI;1".toByteArray(), 30, 4, false)))
        writeDirectory(channel, 23, 20, listOf(record("GRUB".toByteArray(), 24, 2048, true)))
        writeDirectory(channel, 24, 23, listOf(record("GRUB.CFG;1".toByteArray(), 31, 56, false)))
        writeDirectory(channel, 25, 20, listOf(
            record("VMLINUZ;1".toByteArray(), 32, 8, false),
            record("INITRD;1".toByteArray(), 33, 8, false),
            record("FILESYSTEM.SQUASHFS;1".toByteArray(), 34, 8, false)
        ))
        val payloads = mapOf(
            30L to "EFI!".toByteArray(),
            31L to "linux /casper/vmlinuz boot=casper\ninitrd /casper/initrd\n".toByteArray(),
            32L to "KERNEL!!".toByteArray(),
            33L to "INITRD!!".toByteArray(),
            34L to "SQUASHFS".toByteArray()
        )
        payloads.forEach { (lba, bytes) -> channel.write(ByteBuffer.wrap(bytes), lba * 2048L) }
        return path to channel
    }

    @Test fun preparesSupportedLinuxIsoIntoGptFat32ManifestAndAllocation() {
        val (path, channel) = iso()
        try {
            channel.use {
                val catalog = Iso9660FileCatalog.inspect(it, it.size())
                val result = LinuxUsbMediaPreparer.prepare(
                    catalog, 512L * 1024L * 1024L, 512, safetyReserveBytes = 0L
                )
                assertTrue("Unexpected preparation result: $result", result is LinuxUsbMediaPreparer.Preparation.Ready)
                val ready = (result as LinuxUsbMediaPreparer.Preparation.Ready).media
                assertEquals(LinuxIsoCompatibilityCatalog.Family.UBUNTU, ready.profile.family)
                assertEquals(WindowsMediaPlanner.PartitionTable.GPT, ready.partitionPlan.partitionTable)
                assertEquals(WindowsMediaPlanner.FileSystem.FAT32, ready.partitionPlan.partitions.single().fileSystem)
                assertEquals(5, ready.partitionTable.writes.size)
                assertEquals(5, ready.readiness.plan.files.size)
                val kernel = ready.readiness.plan.files.single { it.destinationPath.equals("casper/vmlinuz", true) }
                assertEquals("KERNEL!!", ready.openSource(kernel).use { it.readBytes().decodeToString() })
                assertTrue(ready.directories.directories.any { it.path.equals("boot/grub", true) })
            }
        } finally {
            channel.close()
            Files.deleteIfExists(path)
        }
    }

    @Test fun rejectsUnsupportedIndirectGrubDependenciesBeforePreparingMedia() {
        val (path, channel) = iso()
        try {
            channel.use {
                val replacement = "search --no-floppy --set=root LABEL=LINUX\nlinux /casper/vmlinuz\ninitrd /casper/initrd\n".toByteArray()
                val dir = ByteArray(2048)
                it.read(ByteBuffer.wrap(dir), 24L * 2048L)
                val cfgRecordOffset = 34 + 34
                both(dir, cfgRecordOffset + 10, replacement.size.toLong())
                it.write(ByteBuffer.wrap(dir), 24L * 2048L)
                it.write(ByteBuffer.wrap(replacement), 31L * 2048L)
                val result = LinuxUsbMediaPreparer.prepare(
                    Iso9660FileCatalog.inspect(it, it.size()), 512L * 1024L * 1024L, 512, safetyReserveBytes = 0L
                )
                assertTrue(result is LinuxUsbMediaPreparer.Preparation.Rejected)
            }
        } finally {
            channel.close()
            Files.deleteIfExists(path)
        }
    }
}

package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Fat32DirectoryTreePlannerTest {
    private fun layout() = Fat32Formatter.Layout(2048L, 270_000L, 512, 8, 520L, 3120L, 65_525L, 42L)
    private fun allocate(paths: List<Pair<String, Long>>): Pair<Fat32Formatter.Layout, Fat32FileAllocation.Allocation> {
        val l = layout()
        val files = paths.map { (path, size) -> WindowsFileCopyPlanner.PlannedFile(path, path, size, false, null) }
        return l to Fat32FileAllocation.allocate(l, files)
    }
    private fun intAt(bytes: ByteArray, offset: Int) = ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int

    @Test fun createsNestedDirectoriesAndMirroredFatCopies() {
        val (l, allocation) = allocate(listOf("sources/install.wim" to 9000L, "boot/bootx64.efi" to 2048L))
        val plan = Fat32DirectoryTreePlanner.plan(l, allocation)
        assertEquals(listOf("", "boot", "sources"), plan.directories.map { it.path })
        assertEquals(2L, plan.directories.first().firstCluster)
        assertTrue(plan.directories[1].data.any { it == 'b'.code.toByte() })
        val fat1 = plan.fatSectorWrites.filter { it.lba < l.partitionStartLba + 32L + l.fatSectors }
        val fat2 = plan.fatSectorWrites.filter { it.lba >= l.partitionStartLba + 32L + l.fatSectors }
        assertEquals(fat1.size, fat2.size)
        assertEquals(fat1.map { it.bytes.toList() }, fat2.map { it.bytes.toList() })
    }

    @Test fun writesDotAndDotDotRecordsForSubdirectories() {
        val (l, allocation) = allocate(listOf("folder/file.txt" to 1L))
        val dir = Fat32DirectoryTreePlanner.plan(l, allocation).directories.single { it.path == "folder" }
        assertEquals('.', dir.data[0].toInt().toChar())
        assertEquals('.', dir.data[32].toInt().toChar())
        assertEquals('.', dir.data[33].toInt().toChar())
    }

    @Test fun resolvesShortNameAliasCollisionsWithinDirectory() {
        val (l, allocation) = allocate(listOf("longfilename-one.txt" to 1L, "longfilename-two.txt" to 1L))
        val root = Fat32DirectoryTreePlanner.plan(l, allocation).directories.first().data
        val aliases = mutableSetOf<String>()
        var offset = 0
        while (offset + 32 <= root.size && root[offset] != 0.toByte()) {
            if ((root[offset + 11].toInt() and 0xff) != 0x0f) {
                assertTrue(aliases.add(String(root.copyOfRange(offset, offset + 11), Charsets.US_ASCII)))
            }
            offset += 32
        }
    }

    @Test fun expandsRootDirectoryAndLinksItsAdditionalCluster() {
        val (l, allocation) = allocate((1..140).map { "payload/file-$it.bin" to 0L })
        val plan = Fat32DirectoryTreePlanner.plan(l, allocation)
        val root = plan.directories.first()
        assertTrue(root.clusterNumbers.size >= 2)
        assertEquals(2L, root.clusterNumbers.first())
        val fatSector = plan.fatSectorWrites.first { it.lba == l.partitionStartLba + 32L }
        assertEquals(root.clusterNumbers[1].toInt(), intAt(fatSector.bytes, 2 * 4))
    }

    @Test fun rejectsDirectoryAllocationWhenNoFreeClustersRemain() {
        val (l, allocation) = allocate(listOf("folder/file.txt" to 1L))
        try {
            Fat32DirectoryTreePlanner.plan(l, allocation.copy(allocatedClusters = l.clusterCount - 1L))
            fail("Expected insufficient cluster rejection")
        } catch (_: IllegalArgumentException) { }
    }
}

package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Fat32DirectoryTreePlannerTest {
    private fun layout() = Fat32Formatter.Layout(
        partitionStartLba = 2048L, partitionSectors = 131072L,
        bytesPerSector = 512, sectorsPerCluster = 8, fatSectors = 128L,
        dataStartLba = 2048L + 32L + 256L, clusterCount = 130_784L, volumeId = 1L
    )

    private fun manifest(vararg paths: String): WindowsFileCopyPlanner.Plan {
        val files = paths.map { WindowsFileCopyPlanner.SourceFile(it, 100L) }
        return (WindowsFileCopyPlanner.plan(files, 10_000_000L, safetyReserveBytes = 0L) as WindowsFileCopyPlanner.Result.Ready).plan
    }

    private fun allocation(plan: WindowsFileCopyPlanner.Plan) = Fat32FileAllocation.allocate(layout(), plan.files)

    private fun word(entry: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(entry, offset, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff

    @Test fun createsRootAndNestedDirectoriesWithCorrectDotPointers() {
        val manifest = manifest("EFI/BOOT/BOOTX64.EFI", "sources/boot.wim")
        val allocation = allocation(manifest)
        val result = Fat32DirectoryTreePlanner.plan(layout(), manifest, allocation)
        assertEquals(setOf("", "EFI", "EFI/BOOT", "sources"), result.directories.map { it.path }.toSet())
        val efi = result.directories.single { it.path == "EFI" }
        assertTrue(efi.firstCluster > 2L)
        assertEquals(efi.firstCluster.toInt() and 0xffff, word(efi.entries[0], 26))
        assertEquals(0x10, efi.entries[0][11].toInt() and 0xff)
        assertEquals('.'.code, efi.entries[1][0].toInt() and 0xff)
        assertEquals('.'.code, efi.entries[1][1].toInt() and 0xff)
        assertEquals(2, word(efi.entries[1], 26))
        assertTrue(result.fatLinks.containsKey(efi.firstCluster))
        assertEquals(0x0fffffffL, result.fatLinks[efi.firstCluster])
    }

    @Test fun allocatesDirectoryClustersAfterAllFileClusters() {
        val manifest = manifest("one.bin", "nested/two.bin")
        val allocation = allocation(manifest)
        val result = Fat32DirectoryTreePlanner.plan(layout(), manifest, allocation)
        val nextAfterFiles = 3L + allocation.allocatedClusters
        val nested = result.directories.single { it.path == "nested" }
        assertTrue(nested.firstCluster >= nextAfterFiles)
        assertEquals(nested.firstCluster, result.fatLinks.keys.minOrNull())
    }

    @Test fun resolvesShortAliasCollisionsWithinEachDirectory() {
        val manifest = manifest("longfilename-one.txt", "longfilename-two.txt")
        val result = Fat32DirectoryTreePlanner.plan(layout(), manifest, allocation(manifest))
        val root = result.directories.single { it.path.isEmpty() }
        val shortEntries = root.entries.filter { (it[11].toInt() and 0xff) != 0x0f && it[0] != 0.toByte() }
        val aliases = shortEntries.map { it.copyOfRange(0, 11).toHex() }
        assertEquals(aliases.size, aliases.toSet().size)
    }

    @Test fun expandsRootDirectoryAndLinksAdditionalClustersAfterFileData() {
        val paths = (1..90).map { "file-$it-with-a-long-name.txt" }.toTypedArray()
        val manifest = manifest(*paths)
        val allocation = allocation(manifest)
        val result = Fat32DirectoryTreePlanner.plan(layout(), manifest, allocation)
        val root = result.directories.single { it.path.isEmpty() }
        assertTrue(root.clusterCount > 1L)
        assertEquals(root.clusterCount - 1L, result.fatLinks.size.toLong())
        assertEquals(2L, root.firstCluster)
        assertEquals(3L + allocation.allocatedClusters, result.fatLinks[2L])
    }

    @Test fun rejectsDirectoryTreeWhenThereAreNotEnoughFreeClusters() {
        val manifest = manifest("folder/file.bin")
        val small = layout().copy(clusterCount = 65_525L)
        val allocation = Fat32FileAllocation.allocate(small, manifest.files)
        val tooSmall = small.copy(dataStartLba = Long.MAX_VALUE - 2L)
        assertThrows(IllegalArgumentException::class.java) {
            Fat32DirectoryTreePlanner.plan(tooSmall, manifest, allocation)
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class Fat32DirectoryCommitterTest {
    private fun layout() = Fat32Formatter.Layout(
        partitionStartLba = 2048L, partitionSectors = 131072L,
        bytesPerSector = 512, sectorsPerCluster = 8, fatSectors = 128L,
        dataStartLba = 2336L, clusterCount = 130_784L, volumeId = 1L
    )

    private fun plan(): Fat32DirectoryTreePlanner.Plan {
        val l = layout()
        val files = listOf(WindowsFileCopyPlanner.PlannedFile("folder/file.txt", "folder/file.txt", 3L, false, null))
        val allocation = Fat32FileAllocation.allocate(l, files)
        return Fat32DirectoryTreePlanner.plan(l, allocation)
    }

    @Test fun writesDirectoryDataBeforeFatAndVerifiesBothFatCopies() {
        val l = layout()
        val p = plan()
        val disk = mutableMapOf<Long, ByteArray>()
        val writes = mutableListOf<Long>()
        var synced = false
        val result = Fat32DirectoryCommitter.commit(
            l, p,
            writeBlocks = { lba, blocks, bytes, length ->
                writes += lba
                repeat(blocks) { i -> disk[lba + i] = bytes.copyOfRange(i * l.bytesPerSector, (i + 1) * l.bytesPerSector) }
                assertEquals(blocks * l.bytesPerSector, length)
            },
            readBlocks = { lba, blocks, length ->
                ByteArray(length).also { out ->
                    repeat(blocks) { i -> disk.getValue(lba + i).copyInto(out, i * l.bytesPerSector) }
                }
            },
            synchronize = { synced = true }
        )
        assertTrue(synced)
        val firstFatLba = p.fatSectorWrites.minOf { it.lba }
        assertTrue(writes.indexOfFirst { it >= l.dataStartLba } < writes.indexOf(firstFatLba))
        assertEquals(p.directories.size, result.directoriesWritten)
        assertEquals(p.fatSectorWrites.size, result.fatSectorsVerified)
        assertEquals(result.bytesWritten, result.bytesVerified)
    }

    @Test fun rejectsMissingOrMismatchedFatMirror() {
        val l = layout()
        val p = plan()
        val broken = p.copy(fatSectorWrites = p.fatSectorWrites.drop(1))
        assertThrows(IllegalArgumentException::class.java) {
            Fat32DirectoryCommitter.commit(l, broken, { _, _, _, _ -> }, { _, _, n -> ByteArray(n) })
        }
    }

    @Test fun cancellationBeforeWritingLeavesDiskUntouched() {
        val l = layout()
        val p = plan()
        var writes = 0
        assertThrows(CancellationException::class.java) {
            Fat32DirectoryCommitter.commit(l, p,
                { _, _, _, _ -> writes++ }, { _, _, n -> ByteArray(n) },
                shouldCancel = { true })
        }
        assertEquals(0, writes)
    }

    @Test fun detectsDirectoryReadBackCorruption() {
        val l = layout()
        val p = plan()
        var wrote = false
        assertThrows(IllegalStateException::class.java) {
            Fat32DirectoryCommitter.commit(l, p,
                writeBlocks = { _, _, _, _ -> wrote = true },
                readBlocks = { _, _, n -> ByteArray(n) { 1 } },
                synchronize = {},
            )
        }
        assertTrue(wrote)
    }
}

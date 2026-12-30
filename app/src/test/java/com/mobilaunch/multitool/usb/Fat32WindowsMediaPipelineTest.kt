package com.mobilaunch.multitool.usb

import com.mobilaunch.multitool.image.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.CancellationException
import java.security.MessageDigest

class Fat32WindowsMediaPipelineTest {
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun layout() = Fat32Formatter.Layout(
        partitionStartLba = 2048L, partitionSectors = 131072L,
        bytesPerSector = 512, sectorsPerCluster = 8, fatSectors = 128L,
        dataStartLba = 2336L, clusterCount = 130_784L, volumeId = 1L
    )

    private fun fixture(): Triple<WindowsFileCopyPlanner.Plan, Fat32FileAllocation.Allocation, Fat32DirectoryTreePlanner.Plan> {
        val manifest = (WindowsFileCopyPlanner.plan(
            listOf(WindowsFileCopyPlanner.SourceFile("boot/bootx64.efi", 4L),
                WindowsFileCopyPlanner.SourceFile("sources/boot.wim", 8L)),
            1_000_000L, safetyReserveBytes = 0L
        ) as WindowsFileCopyPlanner.Result.Ready).plan
        val allocation = Fat32FileAllocation.allocate(layout(), manifest.files)
        return Triple(manifest, allocation, Fat32DirectoryTreePlanner.plan(layout(), allocation))
    }

    @Test fun executesFormatFilesThenDirectoryAndFatCommit() {
        val (manifest, allocation, directories) = fixture()
        val events = mutableListOf<String>()
        val result = Fat32WindowsMediaPipeline.execute(
            layout(), emptyList(), manifest, allocation, directories,
            openSource = { file ->
                events += "open:${file.destinationPath}"
                ByteArrayInputStream(ByteArray(file.sizeBytes.toInt()))
            },
            formatVolume = { _, _, _, _ -> events += "format"; UsbMassStorageWriter.Fat32FormatResult(0, 0, 6) },
            writeFile = { _, file, _, _, _ ->
                events += "file:${file.path}"
                run { val bytes = ByteArray(file.sizeBytes.toInt()); Fat32FileDataWriter.Result(file.sizeBytes, file.sizeBytes, hash(bytes), hash(bytes)) }
            },
            commitDirectories = { _, _, _, _ ->
                events += "commit"
                UsbMassStorageWriter.Fat32DirectoryCommitResult(10, 10, directories.directories.size, directories.fatSectorWrites.size)
            }
        )
        assertTrue(events.indexOfFirst { it == "format" } > events.indexOfFirst { it.startsWith("open:") })
        assertEquals("commit", events.last())
        assertEquals(2, result.files.size)
        assertEquals(12L, result.sourceBytesWritten)
        assertEquals(directories.directories.size, result.directoryCommit.directoriesWritten)
    }

    @Test fun rejectsTruncatedSourceBeforeFormatting() {
        val (manifest, allocation, directories) = fixture()
        var formatted = false
        assertThrows(java.io.EOFException::class.java) {
            Fat32WindowsMediaPipeline.execute(layout(), emptyList(), manifest, allocation, directories,
                { ByteArrayInputStream(ByteArray(1)) },
                { _, _, _, _ -> formatted = true; UsbMassStorageWriter.Fat32FormatResult(0, 0, 6) },
                { _, _, _, _, _ -> error("Must not write files.") },
                { _, _, _, _ -> error("Must not commit.") })
        }
        assertFalse(formatted)
    }

    @Test fun rejectsManifestAllocationMismatchBeforeFormatting() {
        val (manifest, allocation, directories) = fixture()
        var formatted = false
        val mismatched = allocation.copy(files = allocation.files.drop(1))
        assertThrows(IllegalArgumentException::class.java) {
            Fat32WindowsMediaPipeline.execute(
                layout(), emptyList(), manifest, mismatched, directories,
                { ByteArrayInputStream(ByteArray(1)) },
                { _, _, _, _ -> formatted = true; UsbMassStorageWriter.Fat32FormatResult(0, 0, 6) },
                { _, _, _, _, _ -> error("Must not write files.") },
                { _, _, _, _ -> error("Must not commit.") }
            )
        }
        assertFalse(formatted)
    }

    @Test fun cancellationBeforeFormattingPerformsNoWrites() {
        val (manifest, allocation, directories) = fixture()
        var formatted = false
        assertThrows(CancellationException::class.java) {
            Fat32WindowsMediaPipeline.execute(
                layout(), emptyList(), manifest, allocation, directories,
                { ByteArrayInputStream(ByteArray(1)) },
                { _, _, _, _ -> formatted = true; UsbMassStorageWriter.Fat32FormatResult(0, 0, 6) },
                { _, _, _, _, _ -> error("Must not write files.") },
                { _, _, _, _ -> error("Must not commit.") },
                shouldCancel = { true }
            )
        }
        assertFalse(formatted)
    }

    @Test fun stopsBeforeDirectoryCommitWhenFileVerificationFails() {
        val (manifest, allocation, directories) = fixture()
        var committed = false
        assertThrows(IllegalArgumentException::class.java) {
            Fat32WindowsMediaPipeline.execute(
                layout(), emptyList(), manifest, allocation, directories,
                { ByteArrayInputStream(ByteArray(it.sizeBytes.toInt())) },
                { _, _, _, _ -> UsbMassStorageWriter.Fat32FormatResult(0, 0, 6) },
                { _, file, _, _, _ -> Fat32FileDataWriter.Result(file.sizeBytes, file.sizeBytes, "source", "bad") },
                { _, _, _, _ -> committed = true; UsbMassStorageWriter.Fat32DirectoryCommitResult(0, 0, 1, 2) }
            )
        }
        assertFalse(committed)
    }
    @Test fun rejectsOversizedWimBeforeFormatting() {
        val base = WindowsFileCopyPlanner.plan(
            listOf(WindowsFileCopyPlanner.SourceFile("sources/install.wim", 10L)),
            1_000_000L, safetyReserveBytes = 0L
        ) as WindowsFileCopyPlanner.Result.Ready
        val oversizedPlan = base.plan.copy(splitWimFiles = listOf("sources/install.wim"))
        val allocation = Fat32FileAllocation.allocate(layout(), oversizedPlan.files)
        val directories = Fat32DirectoryTreePlanner.plan(layout(), allocation)
        var formatted = false
        assertThrows(IllegalArgumentException::class.java) {
            Fat32WindowsMediaPipeline.execute(
                layout(), emptyList(), oversizedPlan, allocation, directories,
                { ByteArrayInputStream(ByteArray(0)) },
                { _, _, _, _ -> formatted = true; UsbMassStorageWriter.Fat32FormatResult(0, 0, 6) },
                { _, _, _, _, _ -> error("Must not copy oversized WIM.") },
                { _, _, _, _ -> error("Must not commit invalid WIM media.") }
            )
        }
        assertFalse(formatted)
    }

}

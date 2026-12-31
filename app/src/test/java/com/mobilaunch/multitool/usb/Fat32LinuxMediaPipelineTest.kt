package com.mobilaunch.multitool.usb

import com.mobilaunch.multitool.image.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class Fat32LinuxMediaPipelineTest {
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun layout() = Fat32Formatter.Layout(
        partitionStartLba = 2048L, partitionSectors = 131072L,
        bytesPerSector = 512, sectorsPerCluster = 8, fatSectors = 128L,
        dataStartLba = 2336L, clusterCount = 130_784L, volumeId = 1L
    )

    private fun fixture(): Triple<LinuxInstallerWorkflow.Readiness.Ready, Fat32FileAllocation.Allocation, Fat32DirectoryTreePlanner.Plan> {
        val source = listOf(
            LinuxFileCopyPlanner.SourceFile("EFI/BOOT/BOOTX64.EFI", 4L),
            LinuxFileCopyPlanner.SourceFile("boot/vmlinuz", 8L)
        )
        val plan = (LinuxFileCopyPlanner.plan(source, 16L * 1024L * 1024L, safetyReserveBytes = 0L)
            as LinuxFileCopyPlanner.Result.Ready).plan
        val ready = LinuxInstallerWorkflow.Readiness.Ready(plan, "test-only preflight fixture")
        val allocation = Fat32FileAllocation.allocateLinux(layout(), plan.files)
        return Triple(ready, allocation, Fat32DirectoryTreePlanner.plan(layout(), allocation))
    }

    @Test fun verifiesAllSourcesBeforeFormattingThenWritesAndCommits() {
        val (ready, allocation, directories) = fixture()
        val contents = mapOf("EFI/BOOT/BOOTX64.EFI" to byteArrayOf(1,2,3,4), "boot/vmlinuz" to ByteArray(8) { 7 })
        val events = mutableListOf<String>()
        val result = Fat32LinuxMediaPipeline.execute(
            layout(), emptyList(), ready, allocation, directories,
            openSource = { file -> events += "open:${file.sourcePath}"; ByteArrayInputStream(contents.getValue(file.sourcePath)) },
            formatVolume = { _, _, _, _ -> events += "format"; UsbMassStorageWriter.Fat32FormatResult(0,0,6) },
            writeFile = { _, chain, input, _, _ ->
                events += "file:${chain.path}"
                val bytes = input.readBytes()
                Fat32FileDataWriter.Result(bytes.size.toLong(), bytes.size.toLong(), hash(bytes), hash(bytes))
            },
            commitDirectories = { _, _, _, _ ->
                events += "commit"
                UsbMassStorageWriter.Fat32DirectoryCommitResult(10,10,directories.directories.size,directories.fatSectorWrites.size)
            }
        )
        assertTrue(events.indexOf("format") > events.indexOfFirst { it.startsWith("open:") })
        assertEquals("commit", events.last())
        assertEquals(12L, result.sourceBytesWritten)
        assertEquals(2, result.sourceSha256ByDestinationPath.size)
    }

    @Test fun rejectsTruncatedSourceBeforeFormatting() {
        val (ready, allocation, directories) = fixture()
        var formatted = false
        assertThrows(IllegalArgumentException::class.java) {
            Fat32LinuxMediaPipeline.execute(
                layout(), emptyList(), ready, allocation, directories,
                { ByteArrayInputStream(byteArrayOf(1)) },
                { _, _, _, _ -> formatted = true; UsbMassStorageWriter.Fat32FormatResult(0,0,6) },
                { _, _, _, _, _ -> error("Must not write.") },
                { _, _, _, _ -> error("Must not commit.") }
            )
        }
        assertFalse(formatted)
    }

    @Test fun rejectsSourceMutationBetweenPreflightAndCopy() {
        val (ready, allocation, directories) = fixture()
        var opens = 0
        var committed = false
        assertThrows(IllegalArgumentException::class.java) {
            Fat32LinuxMediaPipeline.execute(
                layout(), emptyList(), ready, allocation, directories,
                { file ->
                    opens++
                    val size = file.sizeBytes.toInt()
                    ByteArrayInputStream(ByteArray(size) { if (opens <= 2) 1 else 2 })
                },
                { _, _, _, _ -> UsbMassStorageWriter.Fat32FormatResult(0,0,6) },
                { _, chain, input, _, _ ->
                    val bytes = input.readBytes()
                    Fat32FileDataWriter.Result(bytes.size.toLong(),bytes.size.toLong(),hash(bytes),hash(bytes))
                },
                { _, _, _, _ -> committed = true; UsbMassStorageWriter.Fat32DirectoryCommitResult(0,0,1,2) }
            )
        }
        assertFalse(committed)
    }

    @Test fun cancellationBeforePreflightDoesNotFormat() {
        val (ready, allocation, directories) = fixture()
        var formatted = false
        assertThrows(CancellationException::class.java) {
            Fat32LinuxMediaPipeline.execute(
                layout(), emptyList(), ready, allocation, directories,
                { ByteArrayInputStream(ByteArray(it.sizeBytes.toInt())) },
                { _, _, _, _ -> formatted = true; UsbMassStorageWriter.Fat32FormatResult(0,0,6) },
                { _, _, _, _, _ -> error("Must not write.") },
                { _, _, _, _ -> error("Must not commit.") },
                shouldCancel = { true }
            )
        }
        assertFalse(formatted)
    }
}

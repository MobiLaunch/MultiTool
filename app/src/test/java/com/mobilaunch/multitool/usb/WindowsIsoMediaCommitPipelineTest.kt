package com.mobilaunch.multitool.usb

import com.mobilaunch.multitool.image.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class WindowsIsoMediaCommitPipelineTest {
    private fun prepared(): WindowsUsbMediaPreparer.Result.Ready {
        val files = listOf(
            WindowsFileCopyPlanner.SourceFile("BOOTMGR", 512L),
            WindowsFileCopyPlanner.SourceFile("EFI/BOOT/BOOTX64.EFI", 512L),
            WindowsFileCopyPlanner.SourceFile("EFI/MICROSOFT/BOOT/BCD", 512L),
            WindowsFileCopyPlanner.SourceFile("SOURCES/BOOT.WIM", 2048L),
            WindowsFileCopyPlanner.SourceFile("SOURCES/INSTALL.WIM", 1024L)
        )
        return WindowsUsbMediaPreparer.prepare(
            files, 16L * 1024L * 1024L * 1024L, 512, safetyReserveBytes = 0L
        ) as WindowsUsbMediaPreparer.Result.Ready
    }

    private fun media() = Fat32WindowsMediaPipeline.Result(
        UsbMassStorageWriter.Fat32FormatResult(100, 100, 6),
        emptyList(),
        UsbMassStorageWriter.Fat32DirectoryCommitResult(20, 20, 1, 2),
        emptyMap()
    )

    @Test fun commitsPayloadBeforePartitionTable() {
        val events = mutableListOf<String>()
        val result = WindowsIsoMediaCommitPipeline.execute(
            prepared(),
            { _, _, _ -> events += "media"; media() },
            { _, _, _ -> events += "partition-table"; UsbMassStorageWriter.PartitionTableWriteResult(512, 512) }
        )
        assertEquals(listOf("media", "partition-table"), events)
        assertEquals(512L, result.partitionTable.bytesVerified)
    }

    @Test fun cancellationBeforePayloadPerformsNoWrites() {
        val events = mutableListOf<String>()
        assertThrows(CancellationException::class.java) {
            WindowsIsoMediaCommitPipeline.execute(
                prepared(),
                { _, _, _ -> events += "media"; media() },
                { _, _, _ -> events += "partition-table"; UsbMassStorageWriter.PartitionTableWriteResult(0, 0) },
                shouldCancel = { true }
            )
        }
        assertTrue(events.isEmpty())
    }

    @Test fun cancellationAfterPayloadKeepsPartitionTableUncommitted() {
        val events = mutableListOf<String>()
        var checks = 0
        assertThrows(CancellationException::class.java) {
            WindowsIsoMediaCommitPipeline.execute(
                prepared(),
                { _, _, _ -> events += "media"; media() },
                { _, _, _ -> events += "partition-table"; UsbMassStorageWriter.PartitionTableWriteResult(0, 0) },
                shouldCancel = { ++checks > 1 }
            )
        }
        assertEquals(listOf("media"), events)
    }

    @Test fun payloadFailureNeverCommitsPartitionTable() {
        val events = mutableListOf<String>()
        assertThrows(IllegalStateException::class.java) {
            WindowsIsoMediaCommitPipeline.execute(
                prepared(),
                { _, _, _ -> events += "media"; error("payload failed") },
                { _, _, _ -> events += "partition-table"; UsbMassStorageWriter.PartitionTableWriteResult(0, 0) }
            )
        }
        assertEquals(listOf("media"), events)
    }
}

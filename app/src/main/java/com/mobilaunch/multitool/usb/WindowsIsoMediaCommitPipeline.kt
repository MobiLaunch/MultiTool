package com.mobilaunch.multitool.usb

import com.mobilaunch.multitool.image.WindowsIsoMediaPreparer
import com.mobilaunch.multitool.image.PartitionTableImage
import java.util.concurrent.CancellationException

/**
 * Commits the completed filesystem payload before making the partition table visible.
 * The caller must obtain explicit destructive-operation confirmation before invoking this.
 */
object WindowsIsoMediaCommitPipeline {
    data class Result(
        val media: Fat32WindowsMediaPipeline.Result,
        val partitionTable: UsbMassStorageWriter.PartitionTableWriteResult
    )

    fun execute(
        prepared: WindowsIsoMediaPreparer.TargetResult.Ready,
        writeMedia: (WindowsIsoMediaPreparer.TargetResult.Ready, () -> Boolean, (String, Long, Long) -> Unit) -> Fat32WindowsMediaPipeline.Result,
        writePartitionTable: (PartitionTableImage.Image, () -> Boolean, (Long, Long) -> Unit) -> UsbMassStorageWriter.PartitionTableWriteResult,
        shouldCancel: () -> Boolean = { false },
        onProgress: (String, Long, Long) -> Unit = { _, _, _ -> }
    ): Result {
        fun checkCancelled() {
            if (shouldCancel()) throw CancellationException("Windows ISO USB creation cancelled.")
        }
        checkCancelled()
        val media = writeMedia(prepared, shouldCancel) { stage, done, total ->
            onProgress(stage, done, total)
        }
        checkCancelled()
        val table = writePartitionTable(prepared.partitionTable, shouldCancel) { done, total ->
            onProgress("partition-table", done, total)
        }
        return Result(media, table)
    }
}

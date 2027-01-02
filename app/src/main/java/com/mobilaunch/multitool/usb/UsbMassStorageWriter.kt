package com.mobilaunch.multitool.usb

import com.mobilaunch.multitool.image.PartitionTableImage
import com.mobilaunch.multitool.image.Fat32Formatter
import com.mobilaunch.multitool.image.Fat32FileAllocation
import com.mobilaunch.multitool.image.Fat32FileDataWriter
import com.mobilaunch.multitool.image.Fat32DirectoryTreePlanner
import com.mobilaunch.multitool.image.Fat32DirectoryDataWriter
import com.mobilaunch.multitool.image.Fat32FatTableWriter
import com.mobilaunch.multitool.image.Fat32DirectoryCommitter
import com.mobilaunch.multitool.image.WindowsUsbMediaPreparer
import com.mobilaunch.multitool.image.LinuxUsbMediaPreparer

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.Closeable
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CancellationException

/** USB Mass Storage Bulk-Only Transport writer. Streams bounded chunks, not whole images. */
class UsbMassStorageWriter(
    private val connection: UsbDeviceConnection,
    device: UsbDevice,
    private val timeoutMs: Int = 15_000
) : Closeable {
    private val intf: UsbInterface
    private val bulkIn: UsbEndpoint
    private val bulkOut: UsbEndpoint
    private val tags = AtomicInteger(1)
    private var closed = false
    val capacity: Capacity

    data class Capacity(val blocks: Long, val blockSize: Int) {
        val bytes: Long get() = Math.multiplyExact(blocks, blockSize.toLong())
    }
    data class WriteResult(val bytesWritten: Long, val deviceCapacityBytes: Long)
    data class VerificationResult(val sourceSha256: String, val deviceSha256: String, val matches: Boolean)

    init {
        val endpoints = findMassStorageInterface(device)
        if (endpoints == null) {
            connection.close()
            error("No USB Mass Storage BOT interface found.")
        }
        intf = endpoints.first
        bulkIn = endpoints.second
        bulkOut = endpoints.third
        if (!connection.claimInterface(intf, true)) {
            connection.close()
            error("Unable to claim USB storage interface.")
        }
        try {
            waitUntilReady()
            capacity = readCapacity()
        } catch (t: Throwable) {
            runCatching { releaseAndClose({ connection.releaseInterface(intf) }, { connection.close() }) }
                .exceptionOrNull()?.let(t::addSuppressed)
            throw t
        }
    }

    /** Writes a raw image and zero-pads only its final logical sector when necessary. */
    fun writeImage(input: InputStream, imageSize: Long, shouldCancel: () -> Boolean = { false }, onProgress: (Long, Long) -> Unit = { _, _ -> }): WriteResult {
        check(!closed) { "Writer is closed." }
        require(imageSize > 0) { "Image is empty." }
        require(imageSize <= capacity.bytes) { "Image exceeds USB device capacity." }
        val blockSize = capacity.blockSize
        val transferSize = alignedTransferSize(imageSize, blockSize)
        require(transferSize <= capacity.bytes) { "Image plus final-sector padding exceeds USB device capacity." }

        val buffer = ByteArray((CHUNK_BYTES / blockSize).coerceAtLeast(1) * blockSize)
        var sourceRead = 0L
        var transferred = 0L
        var lba = 0L
        try {
        while (transferred < transferSize) {
            checkCancelled(shouldCancel)
            val length = minOf(buffer.size.toLong(), transferSize - transferred).toInt()
            java.util.Arrays.fill(buffer, 0, length, 0.toByte())
            val sourceLength = minOf(length.toLong(), imageSize - sourceRead).toInt()
            if (sourceLength > 0) {
                readFully(input, buffer, sourceLength)
                sourceRead += sourceLength
            }
            val blocks = length / blockSize
            writeBlocks(lba, blocks, buffer, length)
            transferred += length
            lba += blocks
            onProgress(sourceRead, imageSize)
        }
        checkCancelled(shouldCancel)
        } catch (failure: Throwable) {
            // Best-effort flush on every interrupted/failed write; preserve the original failure.
            // A successful flush does not make a partial image bootable.
            if (transferred > 0L) {
                runCatching { synchronizeCache() }
                    .exceptionOrNull()?.let(failure::addSuppressed)
            }
            throw failure
        }
        synchronizeCache()
        return WriteResult(sourceRead, capacity.bytes)
    }

    data class PartitionTableWriteResult(val bytesWritten: Long, val bytesVerified: Long)

    data class Fat32FormatResult(
        val bytesInitialized: Long,
        val bytesVerified: Long,
        val metadataSectorsVerified: Int
    )

    /** Streams one allocated file into its contiguous FAT32 clusters and verifies every byte. */
    fun writeFat32File(
        layout: Fat32Formatter.Layout,
        file: Fat32FileAllocation.FileChain,
        input: InputStream,
        shouldCancel: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Fat32FileDataWriter.Result {
        check(!closed) { "Writer is closed." }
        require(layout.bytesPerSector == capacity.blockSize) {
            "FAT32 sector size does not match the USB logical sector size."
        }
        val partitionEnd = Math.addExact(layout.partitionStartLba, layout.partitionSectors)
        require(layout.partitionStartLba >= 0L && layout.partitionSectors > 0L &&
            partitionEnd <= capacity.blocks) { "FAT32 partition exceeds USB capacity." }
        return Fat32FileDataWriter.write(
            layout = layout,
            file = file,
            input = input,
            writeBlocks = ::writeBlocks,
            readBlocks = ::readBlocks,
            synchronize = ::synchronizeCache,
            shouldCancel = shouldCancel,
            onProgress = onProgress
        )
    }

    data class Fat32DirectoryCommitResult(
        val bytesWritten: Long,
        val bytesVerified: Long,
        val directoriesWritten: Int,
        val fatSectorsVerified: Int
    )

    /** Writes directory clusters, then commits and verifies the merged FAT1/FAT2 allocation tables. */
    fun commitFat32DirectoryTree(
        layout: Fat32Formatter.Layout,
        plan: Fat32DirectoryTreePlanner.Plan,
        shouldCancel: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Fat32DirectoryCommitResult {
        check(!closed) { "Writer is closed." }
        require(layout.bytesPerSector == capacity.blockSize) {
            "FAT32 sector size does not match the USB logical sector size."
        }
        val end = Math.addExact(layout.partitionStartLba, layout.partitionSectors)
        require(layout.partitionStartLba >= 0L && layout.partitionSectors > 0L && end <= capacity.blocks) {
            "FAT32 partition exceeds USB capacity."
        }
        val result = Fat32DirectoryCommitter.commit(
            layout, plan, ::writeBlocks, ::readBlocks, ::synchronizeCache, shouldCancel, onProgress
        )
        return Fat32DirectoryCommitResult(
            result.bytesWritten, result.bytesVerified, result.directoriesWritten, result.fatSectorsVerified
        )
    }

    /** Writes and verifies directory clusters; child directories are written before root entries. */
    fun writeFat32DirectoryData(layout: Fat32Formatter.Layout, plan: Fat32DirectoryTreePlanner.Plan,
        shouldCancel: () -> Boolean = { false }, onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Fat32DirectoryDataWriter.Result {
        check(!closed) { "Writer is closed." }
        require(layout.bytesPerSector == capacity.blockSize)
        require(Math.addExact(layout.partitionStartLba, layout.partitionSectors) <= capacity.blocks)
        return Fat32DirectoryDataWriter.write(layout, plan, ::writeBlocks, ::readBlocks, ::synchronizeCache, shouldCancel, onProgress)
    }

    /** Commits matching FAT1/FAT2 sectors and verifies every sector from the device. */
    fun writeFat32FatMetadata(layout: Fat32Formatter.Layout, writes: List<PartitionTableImage.SectorWrite>,
        shouldCancel: () -> Boolean = { false }, onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Fat32FatTableWriter.Result {
        check(!closed) { "Writer is closed." }
        require(layout.bytesPerSector == capacity.blockSize)
        require(Math.addExact(layout.partitionStartLba, layout.partitionSectors) <= capacity.blocks)
        return Fat32FatTableWriter.write(layout, writes, ::writeBlocks, ::readBlocks, ::synchronizeCache, shouldCancel, onProgress)
    }

    /**
     * Writes and verifies the Windows FAT32 payload first, then commits the partition table.
     * Call only after the UI has shown the target identity and obtained destructive confirmation.
     */
    data class LinuxIsoMediaCommitResult(
        val media: Fat32LinuxMediaPipeline.Result,
        val partitionTable: PartitionTableWriteResult
    )

    /**
     * Writes the Linux FAT32 payload first and commits GPT last.
     * The caller must obtain explicit destructive confirmation and revalidate target identity.
     */
    fun writeLinuxIsoMedia(
        prepared: LinuxUsbMediaPreparer.ResultReady,
        shouldCancel: () -> Boolean = { false },
        onProgress: (String, Long, Long) -> Unit = { _, _, _ -> }
    ): LinuxIsoMediaCommitResult {
        check(!closed) { "Writer is closed." }
        require(prepared.partitionPlan.targetBytes == capacity.bytes) {
            "Prepared Linux target capacity no longer matches the connected USB device."
        }
        require(prepared.partitionPlan.logicalSectorBytes == capacity.blockSize &&
            prepared.partitionTable.logicalSectorBytes == capacity.blockSize &&
            prepared.fat32Layout.bytesPerSector == capacity.blockSize) {
            "Prepared Linux sector geometry no longer matches the connected USB device."
        }
        val partitionEnd = Math.addExact(
            prepared.fat32Layout.partitionStartLba,
            prepared.fat32Layout.partitionSectors
        )
        require(prepared.fat32Layout.partitionStartLba > 0L && partitionEnd <= capacity.blocks) {
            "Prepared Linux FAT32 partition exceeds the connected USB device."
        }
        require(prepared.partitionTable.writes.none {
            it.lba >= prepared.fat32Layout.partitionStartLba && it.lba < partitionEnd
        }) {
            "Linux GPT metadata unexpectedly overlaps the FAT32 partition."
        }
        val media = Fat32LinuxMediaPipeline.execute(
            layout = prepared.fat32Layout,
            metadataWrites = prepared.fat32MetadataWrites,
            readiness = prepared.readiness,
            allocation = prepared.allocation,
            directories = prepared.directories,
            openSource = prepared::openSource,
            formatVolume = { layout, writes, cancel, progress ->
                formatFat32(layout, writes, cancel, progress)
            },
            writeFile = { layout, chain, input, cancel, progress ->
                writeFat32File(layout, chain, input, cancel, progress)
            },
            commitDirectories = { layout, plan, cancel, progress ->
                commitFat32DirectoryTree(layout, plan, cancel, progress)
            },
            shouldCancel = shouldCancel,
            onProgress = onProgress
        )
        val table = writePartitionTable(
            prepared.partitionTable,
            shouldCancel
        ) { done, total -> onProgress("partition-table", done, total) }
        return LinuxIsoMediaCommitResult(media, table)
    }

    fun writeWindowsIsoMedia(
        prepared: WindowsUsbMediaPreparer.Result.Ready,
        shouldCancel: () -> Boolean = { false },
        onProgress: (String, Long, Long) -> Unit = { _, _, _ -> }
    ): WindowsIsoMediaCommitPipeline.Result {
        check(!closed) { "Writer is closed." }
        require(prepared.partitionPlan.targetBytes == capacity.bytes) {
            "Prepared Windows target capacity no longer matches the connected USB device."
        }
        require(prepared.partitionPlan.logicalSectorBytes == capacity.blockSize &&
            prepared.partitionTable.logicalSectorBytes == capacity.blockSize &&
            prepared.fat32Layout.bytesPerSector == capacity.blockSize) {
            "Prepared Windows sector geometry no longer matches the connected USB device."
        }
        val partitionEnd = Math.addExact(prepared.fat32Layout.partitionStartLba, prepared.fat32Layout.partitionSectors)
        require(prepared.fat32Layout.partitionStartLba >= 0L && partitionEnd <= capacity.blocks) {
            "Prepared Windows FAT32 partition exceeds the connected USB device."
        }
        return WindowsIsoMediaCommitPipeline.execute(
            prepared = prepared,
            writeMedia = { target, cancel, progress ->
                writeWindowsFat32Media(
                    target.fat32Layout, target.fat32MetadataWrites,
                    target.windowsFiles.manifest, target.windowsFiles.allocation, target.windowsFiles.directories,
                    target::openSource, cancel, progress
                )
            },
            writePartitionTable = { image, cancel, progress ->
                writePartitionTable(image, cancel, progress)
            },
            shouldCancel = shouldCancel,
            onProgress = onProgress
        )
    }

    /** Executes the validated Windows FAT32 write sequence on this USB target. */
    fun writeWindowsFat32Media(
        layout: Fat32Formatter.Layout,
        metadataWrites: List<PartitionTableImage.SectorWrite>,
        manifest: com.mobilaunch.multitool.image.WindowsFileCopyPlanner.Plan,
        allocation: Fat32FileAllocation.Allocation,
        directories: Fat32DirectoryTreePlanner.Plan,
        openSource: (com.mobilaunch.multitool.image.WindowsFileCopyPlanner.PlannedFile) -> InputStream,
        shouldCancel: () -> Boolean = { false },
        onProgress: (String, Long, Long) -> Unit = { _, _, _ -> }
    ): Fat32WindowsMediaPipeline.Result {
        check(!closed) { "Writer is closed." }
        require(layout.bytesPerSector == capacity.blockSize) {
            "FAT32 sector size does not match the USB logical sector size."
        }
        return Fat32WindowsMediaPipeline.execute(
            layout, metadataWrites, manifest, allocation, directories, openSource,
            formatVolume = { l, writes, cancel, progress -> formatFat32(l, writes, cancel, progress) },
            writeFile = { l, file, input, cancel, progress -> writeFat32File(l, file, input, cancel, progress) },
            commitDirectories = { l, plan, cancel, progress -> commitFat32DirectoryTree(l, plan, cancel, progress) },
            shouldCancel = shouldCancel,
            onProgress = onProgress
        )
    }

    /**
     * Initializes a planned FAT32 volume using bounded USB transfers. Both FAT copies and
     * the root-directory cluster are zeroed and read back before boot metadata is committed.
     * The primary boot sector is written last; this does not copy installer files.
     */
    fun formatFat32(
        layout: Fat32Formatter.Layout,
        metadataWrites: List<PartitionTableImage.SectorWrite>,
        shouldCancel: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Fat32FormatResult {
        check(!closed) { "Writer is closed." }
        require(layout.bytesPerSector == capacity.blockSize) {
            "FAT32 sector size does not match the USB logical sector size."
        }
        require(layout.partitionStartLba >= 0L && layout.partitionSectors > 0L) {
            "Invalid FAT32 partition bounds."
        }
        require(layout.fatSectors > 0L && layout.sectorsPerCluster > 0) {
            "Invalid FAT32 allocation geometry."
        }
        val partitionEnd = Math.addExact(layout.partitionStartLba, layout.partitionSectors)
        require(partitionEnd <= capacity.blocks) { "FAT32 partition exceeds USB capacity." }
        val expectedDataStart = Math.addExact(layout.partitionStartLba,
            Math.addExact(32L, Math.multiplyExact(2L, layout.fatSectors)))
        require(layout.dataStartLba == expectedDataStart) { "FAT32 data-area LBA is inconsistent." }
        val rootEnd = Math.addExact(layout.dataStartLba, layout.sectorsPerCluster.toLong())
        require(rootEnd <= partitionEnd) { "FAT32 root-directory cluster exceeds the partition." }

        val ordered = orderedPartitionMetadataWrites(metadataWrites, capacity.blocks, capacity.blockSize)
        val fat1Start = Math.addExact(layout.partitionStartLba, 32L)
        val fat2Start = Math.addExact(fat1Start, layout.fatSectors)
        val requiredLbas = setOf(
            layout.partitionStartLba, layout.partitionStartLba + 1,
            layout.partitionStartLba + 6, layout.partitionStartLba + 7,
            fat1Start, fat2Start
        )
        require(metadataWrites.size == requiredLbas.size && metadataWrites.map { it.lba }.toSet() == requiredLbas) {
            "FAT32 metadata must include primary/backup boot and FSInfo sectors plus both FAT headers."
        }
        require(metadataWrites.all { it.bytes.size == capacity.blockSize }) {
            "FAT32 metadata writes must each contain exactly one logical sector."
        }

        val zeroRanges = fat32InitializationZeroRanges(layout)
        val zeroBytes = zeroRanges.sumOf { Math.multiplyExact(it.blocks, capacity.blockSize.toLong()) }
        val metadataBytes = ordered.sumOf { it.bytes.size.toLong() }
        val totalBytes = Math.addExact(zeroBytes, metadataBytes)
        var completed = 0L
        var bytesWritten = 0L
        var bytesVerified = 0L
        try {
            val zeroBuffer = ByteArray(minOf(CHUNK_BYTES, capacity.blockSize * (CHUNK_BYTES / capacity.blockSize).coerceAtLeast(1)))
            for (range in zeroRanges) {
                var lba = range.startLba
                var remaining = range.blocks
                while (remaining > 0L) {
                    checkCancelled(shouldCancel)
                    val blocks = minOf(remaining, (zeroBuffer.size / capacity.blockSize).toLong()).toInt()
                    val length = Math.multiplyExact(blocks, capacity.blockSize)
                    writeBlocks(lba, blocks, zeroBuffer, length)
                    bytesWritten += length
                    val actual = readBlocks(lba, blocks, length)
                    check(digestBytesMatch(zeroBuffer.copyOf(length), actual)) {
                        "FAT32 zero-initialization read-back failed at LBA $lba."
                    }
                    bytesVerified += length
                    completed += length
                    onProgress(completed, totalBytes)
                    lba += blocks
                    remaining -= blocks
                }
            }

            // Commit metadata in descending LBA order: backup structures precede primary boot.
            for (sectorWrite in ordered) {
                checkCancelled(shouldCancel)
                writeBlocks(sectorWrite.lba, 1, sectorWrite.bytes, sectorWrite.bytes.size)
                bytesWritten += sectorWrite.bytes.size
                completed += sectorWrite.bytes.size
                onProgress(completed, totalBytes)
            }
            checkCancelled(shouldCancel)
            synchronizeCache()

            var metadataVerified = 0
            for (sectorWrite in ordered) {
                checkCancelled(shouldCancel)
                val actual = readBlocks(sectorWrite.lba, 1, sectorWrite.bytes.size)
                check(digestBytesMatch(sectorWrite.bytes, actual)) {
                    "FAT32 metadata read-back verification failed at LBA ${sectorWrite.lba}."
                }
                bytesVerified += actual.size
                metadataVerified++
            }
            return Fat32FormatResult(bytesWritten, bytesVerified, metadataVerified)
        } catch (failure: Throwable) {
            if (bytesWritten > 0L) runCatching { synchronizeCache() }
                .exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    /**
     * Writes only the sparse partition-table sectors, then reads every sector back.
     * GPT backup metadata is written first and the protective MBR last so an interrupted
     * operation is less likely to expose a half-written new table as valid.
     */
    fun writePartitionTable(
        image: PartitionTableImage.Image,
        shouldCancel: () -> Boolean = { false },
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): PartitionTableWriteResult {
        check(!closed) { "Writer is closed." }
        require(image.logicalSectorBytes == capacity.blockSize) {
            "Partition-table sector size (${image.logicalSectorBytes}) does not match USB logical sector size (${capacity.blockSize})."
        }
        val ordered = orderedPartitionMetadataWrites(image.writes, capacity.blocks, capacity.blockSize)
        val totalBytes = ordered.sumOf { it.bytes.size.toLong() }
        var written = 0L
        try {
            for (sectorWrite in ordered) {
                checkCancelled(shouldCancel)
                val blocks = sectorWrite.bytes.size / capacity.blockSize
                writeBlocks(sectorWrite.lba, blocks, sectorWrite.bytes, sectorWrite.bytes.size)
                written += sectorWrite.bytes.size
                onProgress(written, totalBytes)
            }
            checkCancelled(shouldCancel)
            synchronizeCache()
            var verified = 0L
            for (sectorWrite in ordered) {
                checkCancelled(shouldCancel)
                val blocks = sectorWrite.bytes.size / capacity.blockSize
                val actual = readBlocks(sectorWrite.lba, blocks, sectorWrite.bytes.size)
                check(digestBytesMatch(sectorWrite.bytes, actual)) {
                    "Partition-table read-back verification failed at LBA ${sectorWrite.lba}."
                }
                verified += actual.size
                onProgress(verified, totalBytes)
            }
            return PartitionTableWriteResult(written, verified)
        } catch (failure: Throwable) {
            if (written > 0L) runCatching { synchronizeCache() }
                .exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    /** Reads the image back from USB and compares source/device SHA-256 digests. */
    fun verifyImage(input: InputStream, imageSize: Long, shouldCancel: () -> Boolean = { false }, onProgress: (Long, Long) -> Unit = { _, _ -> }): VerificationResult {
        check(!closed) { "Writer is closed." }
        require(imageSize > 0) { "Image is empty." }
        require(imageSize <= capacity.bytes) { "Image exceeds USB device capacity." }
        val sourceDigest = MessageDigest.getInstance("SHA-256")
        val deviceDigest = MessageDigest.getInstance("SHA-256")
        val blockSize = capacity.blockSize
        val bufferSize = (CHUNK_BYTES / blockSize).coerceAtLeast(1) * blockSize
        var compared = 0L
        var lba = 0L
        while (compared < imageSize) {
            checkCancelled(shouldCancel)
            val byteCount = minOf(bufferSize.toLong(), alignedTransferSize(imageSize - compared, blockSize)).toInt()
            val blocks = byteCount / blockSize
            val deviceBytes = readBlocks(lba, blocks, byteCount)
            val sourceBytes = ByteArray(byteCount)
            val sourceLength = minOf(byteCount.toLong(), imageSize - compared).toInt()
            readFully(input, sourceBytes, sourceLength)
            sourceDigest.update(sourceBytes, 0, sourceLength)
            deviceDigest.update(deviceBytes, 0, sourceLength)
            check(digestBytesMatch(sourceBytes.copyOf(sourceLength), deviceBytes.copyOf(sourceLength))) {
                "Read-back verification failed near byte $compared. The USB media may be faulty or the write was incomplete."
            }
            compared += sourceLength
            lba += blocks
            onProgress(compared, imageSize)
        }
        checkCancelled(shouldCancel)
        val sourceHash = sourceDigest.digest().joinToString("") { "%02x".format(it) }
        val deviceHash = deviceDigest.digest().joinToString("") { "%02x".format(it) }
        return VerificationResult(sourceHash, deviceHash, sourceHash == deviceHash)
    }

    private fun checkCancelled(shouldCancel: () -> Boolean) {
        if (shouldCancel()) throw CancellationException("USB operation cancelled by user.")
    }

    private class ScsiCommandFailure(val senseData: ByteArray?) :
        IllegalStateException(UsbMassStorageWriter.formatScsiFailure(senseData))

    private fun readBlocks(lba: Long, blocks: Int, length: Int): ByteArray {
        val cdb = if (lba <= 0xffff_ffffL && blocks <= 0xffff) {
            ByteArray(10).also {
                it[0] = 0x28
                putInt(it, 2, lba.toInt())
                putShort(it, 7, blocks)
            }
        } else {
            ByteArray(16).also {
                it[0] = 0x88.toByte()
                putLong(it, 2, lba)
                putInt(it, 10, blocks)
            }
        }
        return command(cdb, length, true)
    }

    private fun readCapacity(): Capacity {
        val data = command(byteArrayOf(0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0), 8, true)
        parseReadCapacity10(data)?.let { return it }

        // READ CAPACITY(10) reports 0xffffffff when the medium exceeds its LBA range.
        // Fall back to READ CAPACITY(16), service action 0x10, for large media.
        val cdb = ByteArray(16).also {
            it[0] = 0x9e.toByte()
            it[1] = 0x10
            putInt(it, 10, 32)
        }
        val extended = command(cdb, 32, true)
        return parseReadCapacity16(extended)
    }

    private fun writeBlocks(lba: Long, blocks: Int, data: ByteArray, length: Int) {
        val cdb = if (lba <= 0xffff_ffffL && blocks <= 0xffff) {
            ByteArray(10).also {
                it[0] = 0x2A
                putInt(it, 2, lba.toInt())
                putShort(it, 7, blocks)
            }
        } else {
            ByteArray(16).also {
                it[0] = 0x8A.toByte()
                putLong(it, 2, lba)
                putInt(it, 10, blocks)
            }
        }
        val currentTag = nextTag()
        bulkOutExact(buildCbw(currentTag, length, cdb, false))
        bulkOutExact(data.copyOf(length))
        readAndCheckCsw(currentTag)
    }

    /** A newly attached drive often fails its first command (unit attention), so retry until ready. */
    private fun waitUntilReady() {
        var lastFailure: ScsiCommandFailure? = null
        repeat(8) { attempt ->
            try {
                command(ByteArray(6), 0, false)
                return
            } catch (failure: ScsiCommandFailure) {
                if (!isTransientReadinessSense(failure.senseData)) throw failure
                lastFailure = failure
            }
            if (attempt < 7) Thread.sleep(500)
        }
        throw lastFailure ?: IllegalStateException("USB device did not become ready.")
    }

    /** Many flash drives lack SYNCHRONIZE CACHE and answer ILLEGAL REQUEST; that is not a failed write. */
    private fun synchronizeCache() {
        val tag = nextTag()
        bulkOutExact(buildCbw(tag, 0, byteArrayOf(0x35, 0, 0, 0, 0, 0, 0, 0, 0, 0), false))
        val csw = ByteBuffer.wrap(bulkInExact(13)).order(ByteOrder.LITTLE_ENDIAN)
        check(csw.int == 0x53425355 && csw.int == tag) { "Invalid USB status after cache flush." }
        val residue = csw.int
        check(residue == 0) { "USB cache flush reported unexpected data residue: $residue." }
        val result = csw.get().toInt() and 0xff
        if (result == 0) return
        check(result == 1) { "USB cache flush failed with transport status $result." }
        val sense = command(byteArrayOf(0x03, 0, 0, 0, 18, 0), 18, true, requestSenseOnFailure = false)
        check(isUnsupportedSynchronizeCache(sense)) { formatScsiFailure(sense) }
    }

    private fun command(cdb: ByteArray, dataLength: Int, input: Boolean, requestSenseOnFailure: Boolean = true): ByteArray {
        val currentTag = nextTag()
        bulkOutExact(buildCbw(currentTag, dataLength, cdb, input))
        val data = if (input && dataLength > 0) bulkInExact(dataLength) else ByteArray(0)
        readAndCheckCsw(currentTag, requestSenseOnFailure)
        return data
    }

    private fun buildCbw(currentTag: Int, length: Int, cdb: ByteArray, input: Boolean): ByteArray {
        require(cdb.size in 1..16)
        return ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x43425355)
            putInt(currentTag)
            putInt(length)
            put(if (input) 0x80.toByte() else 0)
            put(0)
            put(cdb.size.toByte())
            put(cdb.copyOf(16))
        }.array()
    }

    private fun readAndCheckCsw(expectedTag: Int, requestSenseOnFailure: Boolean = true) {
        val bb = ByteBuffer.wrap(bulkInExact(13)).order(ByteOrder.LITTLE_ENDIAN)
        val signature = bb.int
        val returnedTag = bb.int
        val residue = bb.int
        val status = bb.get().toInt() and 0xff
        check(signature == 0x53425355) { "Invalid BOT status signature." }
        check(returnedTag == expectedTag) { "BOT command tag mismatch." }
        when (status) {
            0 -> check(residue == 0) { "USB device reported an incomplete SCSI transfer (residue: $residue)." }
            1 -> {
                val sense = if (requestSenseOnFailure) {
                    runCatching {
                        command(byteArrayOf(0x03, 0, 0, 0, 18, 0), 18, true, requestSenseOnFailure = false)
                    }.getOrNull()
                } else null
                throw ScsiCommandFailure(sense)
            }
            2 -> error("USB Mass Storage BOT phase error; the device transport may need to be reset.")
            else -> error("USB device returned an invalid BOT command status: $status.")
        }
    }

    private fun bulkOutExact(bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val count = connection.bulkTransfer(bulkOut, bytes, offset, bytes.size - offset, timeoutMs)
            check(count > 0) { "USB bulk OUT failed or timed out." }
            offset += count
        }
    }

    private fun bulkInExact(length: Int): ByteArray {
        val result = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = connection.bulkTransfer(bulkIn, result, offset, length - offset, timeoutMs)
            check(count > 0) { "USB bulk IN failed or timed out." }
            offset += count
        }
        return result
    }

    private fun nextTag() = tags.getAndIncrement()

    override fun close() {
        if (!closed) {
            closed = true
            releaseAndClose({ connection.releaseInterface(intf) }, { connection.close() })
        }
    }

    companion object {
        /** Always close the connection even if releasing the claimed interface fails. */
        internal fun releaseAndClose(release: () -> Unit, close: () -> Unit) {
            var failure: Throwable? = null
            try {
                release()
            } catch (t: Throwable) {
                failure = t
            }
            try {
                close()
            } catch (t: Throwable) {
                if (failure == null) failure = t else failure.addSuppressed(t)
            }
            failure?.let { throw it }
        }

        /** Validates sparse metadata ranges and orders writes so LBA 0 is committed last. */
        internal fun orderedPartitionMetadataWrites(
            writes: List<PartitionTableImage.SectorWrite>, capacityBlocks: Long, blockSize: Int
        ): List<PartitionTableImage.SectorWrite> {
            require(writes.isNotEmpty()) { "Partition metadata is empty." }
            require(capacityBlocks > 0 && blockSize > 0) { "Invalid USB capacity." }
            val sorted = writes.sortedBy { it.lba }
            var previousEnd = 0L
            for ((index, write) in sorted.withIndex()) {
                require(write.lba >= 0L) { "Partition metadata contains a negative LBA." }
                require(write.bytes.isNotEmpty() && write.bytes.size % blockSize == 0) {
                    "Partition metadata must contain complete logical sectors."
                }
                val blocks = write.bytes.size / blockSize
                val end = Math.addExact(write.lba, blocks.toLong())
                require(end <= capacityBlocks) { "Partition metadata exceeds USB capacity." }
                if (index > 0) require(write.lba >= previousEnd) { "Partition metadata ranges overlap." }
                previousEnd = end
            }
            return sorted.asReversed()
        }


        internal data class LbaRange(val startLba: Long, val blocks: Long)

        /** Full FAT copies and the root-directory cluster are initialized without large buffers. */
        internal fun fat32InitializationZeroRanges(layout: Fat32Formatter.Layout): List<LbaRange> {
            require(layout.partitionStartLba >= 0L && layout.fatSectors > 0L && layout.sectorsPerCluster > 0)
            val fat1 = Math.addExact(layout.partitionStartLba, 32L)
            val fat2 = Math.addExact(fat1, layout.fatSectors)
            return listOf(
                LbaRange(fat1, layout.fatSectors),
                LbaRange(fat2, layout.fatSectors),
                LbaRange(layout.dataStartLba, layout.sectorsPerCluster.toLong())
            )
        }

        private const val CHUNK_BYTES = 16 * 1024

        internal data class SenseInfo(val key: Int, val asc: Int, val ascq: Int)

        internal fun parseSenseData(data: ByteArray): SenseInfo? {
            if (data.size < 4) return null
            return when (data[0].toInt() and 0x7f) {
                0x70, 0x71 -> if (data.size >= 14) SenseInfo(
                    data[2].toInt() and 0x0f, data[12].toInt() and 0xff, data[13].toInt() and 0xff
                ) else null
                0x72, 0x73 -> SenseInfo(
                    data[1].toInt() and 0x0f, data[2].toInt() and 0xff, data[3].toInt() and 0xff
                )
                else -> null
            }
        }

        internal fun formatScsiFailure(senseData: ByteArray?): String {
            val sense = senseData?.let(::parseSenseData)
                ?: return "USB device reported SCSI command failure; REQUEST SENSE data was unavailable."
            val name = when (sense.key) {
                0x0 -> "No Sense"; 0x1 -> "Recovered Error"; 0x2 -> "Not Ready"
                0x3 -> "Medium Error"; 0x4 -> "Hardware Error"; 0x5 -> "Illegal Request"
                0x6 -> "Unit Attention"; 0x7 -> "Data Protect"; 0x8 -> "Blank Check"
                0x9 -> "Vendor Specific"; 0xa -> "Copy Aborted"; 0xb -> "Aborted Command"
                0xd -> "Volume Overflow"; 0xe -> "Miscompare"; else -> "Unknown Sense"
            }
            return "SCSI command failed: $name (sense key 0x%02x, ASC/ASCQ 0x%02x/0x%02x)."
                .format(sense.key, sense.asc, sense.ascq)
        }

        internal fun isUnsupportedSynchronizeCache(senseData: ByteArray?): Boolean =
            senseData?.let(::parseSenseData)?.let {
                it.key == 0x05 && it.asc == 0x20 && it.ascq == 0x00
            } == true

        internal fun isTransientReadinessSense(senseData: ByteArray?): Boolean =
            senseData?.let(::parseSenseData)?.let {
                it.key == 0x06 || (it.key == 0x02 && it.asc == 0x04 && it.ascq in 0x00..0x01)
            } == true

        internal fun digestBytesMatch(source: ByteArray, device: ByteArray): Boolean = MessageDigest.isEqual(source, device)

        internal fun parseReadCapacity10(data: ByteArray): Capacity? {
            require(data.size >= 8) { "READ CAPACITY(10) response is truncated." }
            val bb = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            val lastLba = bb.int.toLong() and 0xffff_ffffL
            if (lastLba == 0xffff_ffffL) return null
            val blockSize = bb.int
            require(blockSize in 256..65536) { "Unsupported logical sector size: " + blockSize }
            return Capacity(Math.addExact(lastLba, 1L), blockSize)
        }

        internal fun parseReadCapacity16(data: ByteArray): Capacity {
            require(data.size >= 12) { "READ CAPACITY(16) response is truncated." }
            val bb = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            val lastLba = bb.long
            require(lastLba >= 0L) { "USB capacity exceeds the supported address range." }
            val blockSize = bb.getInt(8)
            require(blockSize in 256..65536) { "Unsupported logical sector size: " + blockSize }
            return Capacity(Math.addExact(lastLba, 1L), blockSize)
        }

        internal fun alignedTransferSize(imageSize: Long, blockSize: Int): Long {
            require(imageSize > 0) { "Image is empty." }
            require(blockSize > 0) { "Invalid logical sector size." }
            return Math.multiplyExact((imageSize - 1) / blockSize + 1, blockSize.toLong())
        }

        private fun findMassStorageInterface(device: UsbDevice): Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? {
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass != 8 || intf.interfaceSubclass != 6 || intf.interfaceProtocol != 0x50) continue
                var input: UsbEndpoint? = null
                var output: UsbEndpoint? = null
                for (e in 0 until intf.endpointCount) {
                    val endpoint = intf.getEndpoint(e)
                    if (endpoint.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                    if (endpoint.direction == UsbConstants.USB_DIR_IN) input = endpoint else output = endpoint
                }
                if (input != null && output != null) return Triple(intf, input, output)
            }
            return null
        }

        private fun readFully(input: InputStream, buffer: ByteArray, length: Int) {
            var offset = 0
            while (offset < length) {
                val count = input.read(buffer, offset, length - offset)
                if (count < 0) throw java.io.EOFException("Image ended before its declared size.")
                if (count > 0) offset += count
            }
        }

        private fun putInt(target: ByteArray, offset: Int, value: Int) {
            for (i in 0..3) target[offset + i] = (value ushr (24 - i * 8)).toByte()
        }
        private fun putShort(target: ByteArray, offset: Int, value: Int) {
            target[offset] = (value ushr 8).toByte()
            target[offset + 1] = value.toByte()
        }
        private fun putLong(target: ByteArray, offset: Int, value: Long) {
            for (i in 0..7) target[offset + i] = (value ushr (56 - i * 8)).toByte()
        }
    }
}

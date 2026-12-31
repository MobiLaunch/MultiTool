package com.mobilaunch.multitool.image

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Read-only Windows installation ISO probe. It validates the ISO9660 primary
 * volume descriptor and El Torito boot catalog, then walks bounded directory
 * metadata to identify Windows setup payloads without extracting them.
 */
object WindowsIsoInspector {
    private const val SECTOR = 2048
    private const val MAX_DIRECTORY_BYTES = 4 * 1024 * 1024
    private const val MAX_DIRECTORY_RECORDS = 8192
    private const val MAX_DIRECTORY_DEPTH = 8

    fun inspect(channel: FileChannel, imageSize: Long): DiskImageInspector.Report {
        if (imageSize < 17L * SECTOR) return generic("ISO image is too small to contain volume descriptors.")
        var primary: ByteArray? = null
        var bootRecord: ByteArray? = null
        var terminated = false
        for (sector in 16L..64L) {
            val descriptor = readAt(channel, sector * SECTOR, SECTOR) ?: break
            if (String(descriptor, 1, 5, Charsets.US_ASCII) != "CD001" ||
                (descriptor[6].toInt() and 255) != 1) break
            when (descriptor[0].toInt() and 255) {
                1 -> if (primary == null) primary = descriptor
                0 -> if (String(descriptor, 7, 23, Charsets.US_ASCII).trim() == "EL TORITO SPECIFICATION") bootRecord = descriptor
                255 -> { terminated = true; break }
            }
        }
        val pvd = primary ?: return generic("ISO9660 primary volume descriptor is missing.")
        val volume = String(pvd, 40, 32, Charsets.US_ASCII).trim().trimEnd('\u0000')
        val warnings = mutableListOf<String>()
        val udf = UdfVolumeInspector.inspect(channel, imageSize)
        val udfFiles = if (udf.fileSetDescriptorOffset != null) UdfVolumeInspector.inspectFiles(channel, imageSize, udf) else emptyMap()
        if (udf.unsupportedPartitionMaps.isNotEmpty()) {
            warnings += "UDF partition maps not traversed: ${udf.unsupportedPartitionMaps.joinToString()}. These layouts require dedicated translation before file discovery."
        }
        if (udf.detected) warnings += if (udf.rootDirectoryOffset != null) {
            "UDF volume descriptors, File Set Descriptor, root directory, and bounded file allocation extents were inspected (logical block size ${udf.logicalBlockSize} bytes). Unsupported allocation forms or partition maps may leave files undiscovered."
        } else if (udf.fileSetDescriptorOffset != null) {
            "UDF volume descriptors and File Set Descriptor were validated, but the root directory ICB could not be resolved."
        } else {
            "UDF volume descriptors detected (logical block size ${udf.logicalBlockSize} bytes), but a supported Type 1 partition map and valid File Set Descriptor location were not established."
        }
        if (!terminated) warnings += "ISO volume descriptor terminator was not found in the inspected descriptor range."
        val catalogLba = bootRecord?.let { u32le(it, 71) }
        if (catalogLba == null) {
            return DiskImageInspector.Report(
                "ISO9660", true, "ISO9660 image detected · volume '$volume' · no El Torito boot catalog.",
                emptyList(), warnings + "No El Torito boot catalog was found; this probe cannot confirm optical/legacy boot support."
            )
        }
        if (catalogLba > Long.MAX_VALUE / SECTOR || catalogLba * SECTOR > imageSize - SECTOR) {
            return generic("El Torito boot catalog points outside the ISO image.")
        }
        val catalog = readAt(channel, catalogLba * SECTOR, SECTOR)
            ?: return generic("El Torito boot catalog could not be read.")
        val validation = catalog.copyOfRange(0, 32)
        val headerId = validation[0].toInt() and 255
        val platform = validation[1].toInt() and 255
        val keyValid = (validation[30].toInt() and 255) == 0x55 && (validation[31].toInt() and 255) == 0xaa
        var checksum = 0
        for (i in 0 until 16) checksum = (checksum + (u16le(validation, i * 2))) and 0xffff
        if (headerId != 1 || !keyValid || checksum != 0) {
            return generic("El Torito boot catalog validation entry is invalid.")
        }
        val bootIndicator = catalog[32].toInt() and 255
        val bootable = bootIndicator == 0x88
        val platformName = when (platform) {
            0 -> "x86 BIOS"
            1 -> "PowerPC"
            2 -> "Mac"
            0xef -> "EFI"
            else -> "platform 0x" + platform.toString(16)
        }
        if (!bootable) warnings += "El Torito default entry is not marked bootable."
        val fileCatalog = if (bootable) runCatching { Iso9660FileCatalog.inspect(channel, imageSize) }
            .onFailure { warnings += "ISO file catalog could not be fully inspected: ${it.message ?: "unknown error"}." }
            .getOrNull() else null
        if (fileCatalog != null) warnings += fileCatalog.warnings
        val files = fileCatalog?.files?.associate { it.path.uppercase(java.util.Locale.ROOT) to it.sizeBytes } ?: emptyMap()
        val isoInstallWim = files.entries.firstOrNull { it.key.equals("SOURCES/INSTALL.WIM", true) }?.value
        val isoInstallEsd = files.entries.firstOrNull { it.key.equals("SOURCES/INSTALL.ESD", true) }?.value
        val udfInstallWim = udfFiles.entries.firstOrNull { it.key.equals("SOURCES/INSTALL.WIM", true) }?.value?.sizeBytes
        val udfInstallEsd = udfFiles.entries.firstOrNull { it.key.equals("SOURCES/INSTALL.ESD", true) }?.value?.sizeBytes
        val installWim = udfInstallWim ?: isoInstallWim
        val installEsd = udfInstallEsd ?: isoInstallEsd
        val bootWim = files.keys.any { it.equals("SOURCES/BOOT.WIM", true) }
        val bootMgr = files.keys.any { it.equals("BOOTMGR", true) }
        val bootArchitecture = WindowsIsoArchitectureDetector.detect(files.keys)
        val efiBoot = bootArchitecture.hasX64Boot || bootArchitecture.hasArm64Boot
        val windowsSetup = bootWim && (installWim != null || installEsd != null) && (bootMgr || efiBoot)
        val payload = installWim ?: installEsd
        val hybridMbr = hasHybridMbr(channel, imageSize)
        if (windowsSetup) {
            if (installWim != null && installWim > 0xffffffffL) {
                warnings += "install.wim is larger than FAT32's 4 GiB per-file limit; a Windows media-preparation step must split it into valid .swm parts before FAT32 output."
            } else if (isoInstallWim == 0xffffffffL && udfInstallWim == null) {
                warnings += "install.wim reaches ISO9660's 32-bit file-size ceiling. UDF file metadata did not provide a verified 64-bit size; FAT32 splitting requirements remain unverified."
            }
            if (installEsd != null && installEsd > 0xffffffffL) {
                warnings += "install.esd is larger than FAT32's 4 GiB per-file limit; it must be converted or prepared using a FAT32-compatible Windows media workflow."
            }
            if (!hybridMbr) {
                warnings += "This Windows ISO does not contain a validated hybrid USB MBR. Raw image writing alone may not create bootable Windows installation media; a partitioned FAT32/NTFS preparation workflow is required."
            }
            if (!efiBoot) warnings += "A standard x64/ARM64 EFI boot file was not found in the inspected ISO directory tree."
            if (!bootMgr) warnings += "BOOTMGR was not found in the inspected ISO directory tree."
            if (!bootArchitecture.hasX64Boot && !bootArchitecture.hasArm64Boot) {
                warnings += "Neither standard EFI/BOOT/BOOTX64.EFI nor EFI/BOOT/BOOTAA64.EFI was found; architecture-specific UEFI boot support is unconfirmed."
            }
            if (bootArchitecture.hasX64Boot && bootArchitecture.hasArm64Boot) {
                warnings += "Both x64 and ARM64 EFI fallback loaders were found. Treat this as multi-architecture media and verify setup payload compatibility before writing."
            }
            val architectureText = when {
                bootArchitecture.hasX64Boot && bootArchitecture.hasArm64Boot -> "x64 + ARM64 EFI loaders"
                bootArchitecture.hasX64Boot -> "x64 EFI loader"
                bootArchitecture.hasArm64Boot -> "ARM64 EFI loader"
                else -> "EFI architecture unknown"
            }
            val sizeText = payload?.let { " · install payload " + formatBytes(it) } ?: ""
            return DiskImageInspector.Report(
                "Windows ISO", true,
                "Windows installation media detected · $architectureText · El Torito $platformName · " +
                    (if (hybridMbr) "hybrid MBR present" else "non-hybrid ISO") +
                    " · volume '$volume'$sizeText.",
                emptyList(), warnings, windowsArchitecture = bootArchitecture.architecture
            )
        }
        val linuxKernel = files.keys.any {
            it.equals("CASPER/VMLINUZ", true) || it.equals("LIVE/VMLINUZ", true) ||
                it.equals("ARCH/BOOT/X86_64/VMLINUZ", true)
        }
        val linuxBootConfig = files.keys.any {
            it.equals("ISOLINUX/ISOLINUX.BIN", true) || it.equals("BOOT/GRUB/GRUB.CFG", true)
        }
        if (linuxKernel || linuxBootConfig) {
            val hybridText = if (hybridMbr) "hybrid MBR present" else "no hybrid MBR detected"
            if (!hybridMbr) warnings += "No valid hybrid MBR partition entry was found. El Torito bootability does not guarantee that raw USB writing will boot on the target."
            if (!efiBoot) warnings += "No standard EFI boot file was found in the inspected ISO directory tree."
            return DiskImageInspector.Report(
                "Linux ISO", true,
                "Linux boot files detected · El Torito $platformName · $hybridText · volume '$volume'.",
                emptyList(), warnings, rawUsbCompatible = hybridMbr
            )
        }
        return DiskImageInspector.Report(
            "ISO9660", bootable,
            if (bootable) "Boot catalog validated · El Torito $platformName · volume '$volume'." else "ISO9660 image detected, but its default El Torito entry is not bootable.",
            emptyList(), warnings + if (!windowsSetup) listOf("Windows setup files were not conclusively identified; this may be a non-Windows or customized ISO.") else emptyList()
        )
    }

    private fun walkFiles(channel: FileChannel, pvd: ByteArray, imageSize: Long): Map<String, Long> {
        val rootRecord = pvd.copyOfRange(156, 190)
        if ((rootRecord[0].toInt() and 255) < 34) return emptyMap()
        val rootExtent = u32le(rootRecord, 2)
        val rootSize = u32le(rootRecord, 10)
        val queue = ArrayDeque<Triple<String, Long, Int>>()
        queue.add(Triple("", rootExtent, rootSize.coerceAtMost(MAX_DIRECTORY_BYTES.toLong()).toInt()))
        val files = linkedMapOf<String, Long>()
        var recordsSeen = 0
        while (queue.isNotEmpty() && recordsSeen < MAX_DIRECTORY_RECORDS) {
            val (parent, extent, size) = queue.removeFirst()
            if (extent > Long.MAX_VALUE / SECTOR) continue
            val offset = extent * SECTOR
            if (offset > imageSize || size.toLong() > imageSize - offset) continue
            val bytes = readAt(channel, offset, size) ?: continue
            var pos = 0
            while (pos < bytes.size && recordsSeen < MAX_DIRECTORY_RECORDS) {
                val length = bytes[pos].toInt() and 255
                if (length == 0) {
                    pos = ((pos / SECTOR) + 1) * SECTOR
                    continue
                }
                if (length < 34 || pos > bytes.size - length) break
                recordsSeen++
                val record = bytes.copyOfRange(pos, pos + length)
                val nameLength = record[32].toInt() and 255
                if (33 + nameLength <= record.size && nameLength > 0) {
                    val rawName = String(record, 33, nameLength, Charsets.US_ASCII)
                    if (rawName != "\u0000" && rawName != "\u0001") {
                        val name = rawName.substringBefore(';').trimEnd('.').uppercase()
                        val path = if (parent.isEmpty()) name else "$parent/$name"
                        val childExtent = u32le(record, 2)
                        val childSize = u32le(record, 10)
                        val flags = record[25].toInt() and 255
                        val isDirectory = (flags and 0x02) != 0
                        if (isDirectory && path.count { it == '/' } < MAX_DIRECTORY_DEPTH) {
                            queue.add(Triple(path, childExtent, childSize.coerceAtMost(MAX_DIRECTORY_BYTES.toLong()).toInt()))
                        } else if (!isDirectory) {
                            files[path] = childSize
                        }
                    }
                }
                pos += length
            }
        }
        return files
    }

    private fun hasHybridMbr(channel: FileChannel, imageSize: Long): Boolean {
        if (imageSize < 512L) return false
        val mbr = readAt(channel, 0L, 512) ?: return false
        if ((mbr[510].toInt() and 255) != 0x55 || (mbr[511].toInt() and 255) != 0xaa) return false
        val diskSectors = imageSize / 512L
        for (index in 0 until 4) {
            val offset = 446 + index * 16
            val bootFlag = mbr[offset].toInt() and 255
            val type = mbr[offset + 4].toInt() and 255
            // A protective GPT entry alone is not evidence of an isohybrid layout.
            if (type == 0 || type == 0xee || (bootFlag != 0 && bootFlag != 0x80)) continue
            val first = u32le(mbr, offset + 8)
            val count = u32le(mbr, offset + 12)
            if (count > 0L && first > 0L && first < diskSectors && count <= diskSectors - first) return true
        }
        return false
    }

    private fun readAt(channel: FileChannel, offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length < 0) return null
        val buffer = ByteBuffer.allocate(length)
        var position = offset
        while (buffer.hasRemaining()) {
            val count = channel.read(buffer, position)
            if (count <= 0) return null
            position += count
        }
        return buffer.array()
    }

    private fun u16le(bytes: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(bytes, offset, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff

    private fun u32le(bytes: ByteArray, offset: Int): Long =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL

    private fun generic(message: String) = DiskImageInspector.Report(
        "ISO9660", false, message, emptyList(), listOf(message)
    )

    private fun formatBytes(value: Long): String {
        if (value < 1024L) return "$value B"
        var amount = value.toDouble()
        val units = arrayOf("KB", "MB", "GB", "TB")
        var unit = -1
        do { amount /= 1024.0; unit++ } while (amount >= 1024.0 && unit < units.lastIndex)
        return String.format(java.util.Locale.US, "%.1f %s", amount, units[unit])
    }
}

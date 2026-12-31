package com.mobilaunch.multitool.image

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Bounded structural inspection of EFI PE/COFF headers and Authenticode directory
 * metadata. Architecture and certificate-table presence are inventory only.
 */
object LinuxEfiPeCoffInspector {
    enum class Architecture { X64, ARM64, X86, OTHER }

    sealed class Result {
        data class Inspected(
            val architecture: Architecture,
            val hasCertificateTable: Boolean,
            val certificateOffset: Long?,
            val certificateSize: Long?
        ) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun inspect(header: ByteArray, fileSize: Long): Result {
        if (fileSize < 64L || header.size < 64) return Result.Rejected("EFI file is too small for a DOS header.")
        if (header[0] != 'M'.code.toByte() || header[1] != 'Z'.code.toByte()) {
            return Result.Rejected("EFI executable has no DOS MZ signature.")
        }
        val peOffset = u32(header, 0x3c) ?: return Result.Rejected("EFI PE header offset is unavailable.")
        if (peOffset > Int.MAX_VALUE || peOffset + 24L > header.size || peOffset + 24L > fileSize) {
            return Result.Rejected("EFI PE header is outside the bounded header data.")
        }
        val pe = peOffset.toInt()
        if (u32(header, pe) != PE_SIGNATURE) return Result.Rejected("EFI executable has no PE signature.")
        val machine = u16(header, pe + 4) ?: return Result.Rejected("EFI COFF machine field is truncated.")
        val architecture = when (machine) {
            IMAGE_FILE_MACHINE_AMD64 -> Architecture.X64
            IMAGE_FILE_MACHINE_ARM64 -> Architecture.ARM64
            IMAGE_FILE_MACHINE_I386 -> Architecture.X86
            else -> Architecture.OTHER
        }
        val optionalSize = u16(header, pe + 20) ?: return Result.Rejected("EFI COFF header is truncated.")
        val optional = pe + 24
        if (optionalSize < 2 || optional.toLong() + optionalSize > header.size || optional.toLong() + optionalSize > fileSize) {
            return Result.Rejected("EFI optional header is truncated or outside the bounded header data.")
        }
        val magic = u16(header, optional) ?: return Result.Rejected("EFI optional-header magic is unavailable.")
        val directoryCountOffset: Int
        val directoryOffset: Int
        when (magic) {
            PE32 -> { directoryCountOffset = optional + 92; directoryOffset = optional + 96 }
            PE32_PLUS -> { directoryCountOffset = optional + 108; directoryOffset = optional + 112 }
            else -> return Result.Rejected("EFI executable uses an unsupported PE optional-header format.")
        }
        if (directoryCountOffset.toLong() + 4L > optional.toLong() + optionalSize) {
            return Result.Rejected("EFI optional header omits the data-directory count.")
        }
        val directoryCount = u32(header, directoryCountOffset)
            ?: return Result.Rejected("EFI data-directory count is truncated.")
        if (directoryCount <= SECURITY_DIRECTORY_INDEX) {
            return Result.Inspected(architecture, false, null, null)
        }
        val securityEntry = directoryOffset + SECURITY_DIRECTORY_INDEX * 8
        if (securityEntry.toLong() + 8L > optional.toLong() + optionalSize) {
            return Result.Rejected("EFI security directory entry is truncated.")
        }
        val certificateOffset = u32(header, securityEntry)
            ?: return Result.Rejected("EFI certificate-table offset is truncated.")
        val certificateSize = u32(header, securityEntry + 4)
            ?: return Result.Rejected("EFI certificate-table size is truncated.")
        if (certificateOffset == 0L && certificateSize == 0L) return Result.Inspected(architecture, false, null, null)
        if (certificateOffset == 0L || certificateSize == 0L) {
            return Result.Rejected("EFI certificate-table offset and size are inconsistent.")
        }
        if (certificateOffset % 8L != 0L || certificateOffset > fileSize ||
            certificateSize > fileSize - certificateOffset) {
            return Result.Rejected("EFI certificate table is misaligned or extends beyond the file.")
        }
        return Result.Inspected(architecture, true, certificateOffset, certificateSize)
    }

    private fun u16(bytes: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset > bytes.size - 2) return null
        return ByteBuffer.wrap(bytes, offset, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff
    }

    private fun u32(bytes: ByteArray, offset: Int): Long? {
        if (offset < 0 || offset > bytes.size - 4) return null
        return ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
    }

    private const val PE_SIGNATURE = 0x00004550L
    private const val PE32 = 0x10b
    private const val PE32_PLUS = 0x20b
    private const val SECURITY_DIRECTORY_INDEX = 4
    private const val IMAGE_FILE_MACHINE_I386 = 0x014c
    private const val IMAGE_FILE_MACHINE_AMD64 = 0x8664
    private const val IMAGE_FILE_MACHINE_ARM64 = 0xaa64
}

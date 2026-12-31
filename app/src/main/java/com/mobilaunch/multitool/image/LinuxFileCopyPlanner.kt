package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Conservative FAT32 file-copy preflight for non-hybrid Linux installer media.
 * This plans a safe file manifest only; it does not create a bootable USB by itself.
 */
object LinuxFileCopyPlanner {
    const val FAT32_MAX_FILE_BYTES = 0xffff_ffffL
    const val DEFAULT_METADATA_RESERVE_BYTES = 4L * 1024L * 1024L
    const val DEFAULT_SAFETY_RESERVE_BYTES = 64L * 1024L * 1024L

    data class SourceFile(val path: String, val sizeBytes: Long)
    data class PlannedFile(val sourcePath: String, val destinationPath: String, val sizeBytes: Long)
    data class Plan(
        val files: List<PlannedFile>,
        val payloadBytes: Long,
        val requiredBytes: Long,
        val usableBytes: Long,
        val metadataReserveBytes: Long,
        val safetyReserveBytes: Long
    )

    sealed class Result {
        data class Ready(val plan: Plan) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun plan(
        sourceFiles: List<SourceFile>,
        targetBytes: Long,
        metadataReserveBytes: Long = DEFAULT_METADATA_RESERVE_BYTES,
        safetyReserveBytes: Long = DEFAULT_SAFETY_RESERVE_BYTES
    ): Result {
        if (targetBytes <= 0L) return Result.Rejected("USB target capacity must be positive.")
        if (metadataReserveBytes < 0L || safetyReserveBytes < 0L) {
            return Result.Rejected("Metadata and safety reserves cannot be negative.")
        }
        if (metadataReserveBytes >= targetBytes) {
            return Result.Rejected("USB target is too small after reserving partition and filesystem metadata.")
        }
        if (sourceFiles.isEmpty()) return Result.Rejected("Linux ISO contains no copyable files.")

        val usable = targetBytes - metadataReserveBytes
        val planned = mutableListOf<PlannedFile>()
        val seen = mutableSetOf<String>()
        var payload = 0L

        for (source in sourceFiles) {
            if (source.sizeBytes < 0L) {
                return Result.Rejected("File size cannot be negative: " + source.path)
            }
            val path = normalizePath(source.path)
                ?: return Result.Rejected("Unsafe or unsupported Linux ISO path: " + source.path)
            val key = path.lowercase(Locale.ROOT)
            if (!seen.add(key)) {
                return Result.Rejected("FAT32 cannot represent case-insensitive duplicate paths safely: $path")
            }
            if (source.sizeBytes > FAT32_MAX_FILE_BYTES) {
                return Result.Rejected("File exceeds FAT32's 4 GiB per-file limit and has no approved transformation: $path")
            }
            payload = try {
                Math.addExact(payload, source.sizeBytes)
            } catch (_: ArithmeticException) {
                return Result.Rejected("Combined Linux payload size exceeds the supported arithmetic range.")
            }
            planned += PlannedFile(source.path, path, source.sizeBytes)
        }

        for (file in planned) {
            var parent = file.destinationPath.substringBeforeLast('/', "")
            while (parent.isNotEmpty()) {
                if (parent.lowercase(Locale.ROOT) in seen) {
                    return Result.Rejected("A Linux ISO file conflicts with a required directory: $parent")
                }
                parent = parent.substringBeforeLast('/', "")
            }
        }

        val required = try {
            Math.addExact(payload, safetyReserveBytes)
        } catch (_: ArithmeticException) {
            return Result.Rejected("Required Linux media capacity exceeds the supported arithmetic range.")
        }
        if (required > usable) {
            return Result.Rejected("Insufficient USB capacity: need $required bytes after metadata reserve, have $usable.")
        }

        return Result.Ready(Plan(
            files = planned.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.destinationPath }),
            payloadBytes = payload,
            requiredBytes = required,
            usableBytes = usable,
            metadataReserveBytes = metadataReserveBytes,
            safetyReserveBytes = safetyReserveBytes
        ))
    }

    internal fun normalizePath(raw: String): String? {
        if (raw.isBlank() || raw.startsWith('/') || raw.startsWith('\\')) return null
        val normalized = raw.replace('\\', '/')
        if (normalized.startsWith("//") || Regex("^[A-Za-z]:").containsMatchIn(normalized)) return null
        val segments = normalized.split('/')
        if (segments.any { segment ->
                segment.isEmpty() || segment == "." || segment == ".." ||
                    segment.any { it.code < 32 || it in "<>:\"|?*" }
            }) return null
        return segments.joinToString("/")
    }
}

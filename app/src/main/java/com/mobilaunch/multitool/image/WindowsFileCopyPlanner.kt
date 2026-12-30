package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Validates a Windows ISO file manifest before any destination is modified.
 *
 * This is deliberately a planning/validation layer: it does not extract an ISO,
 * allocate FAT clusters, write directory entries, or claim that media is bootable.
 */
object WindowsFileCopyPlanner {
    const val FAT32_MAX_FILE_BYTES = 0xffff_ffffL
    const val DEFAULT_WIM_PART_BYTES = 3_800_000_000L
    const val DEFAULT_SAFETY_RESERVE_BYTES = 64L * 1024L * 1024L

    data class SourceFile(val path: String, val sizeBytes: Long)

    data class PlannedFile(
        val sourcePath: String,
        val destinationPath: String,
        val sizeBytes: Long,
        val requiresWimSplit: Boolean,
        val wimPartBytes: Long?
    )

    data class Plan(
        val files: List<PlannedFile>,
        val totalSourceBytes: Long,
        val requiredFreeBytes: Long,
        val availableBytes: Long,
        val splitWimFiles: List<String>
    )

    sealed class Result {
        data class Ready(val plan: Plan) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun plan(
        sourceFiles: List<SourceFile>,
        availableBytes: Long,
        safetyReserveBytes: Long = DEFAULT_SAFETY_RESERVE_BYTES,
        wimPartBytes: Long = DEFAULT_WIM_PART_BYTES
    ): Result {
        if (availableBytes < 0L) return Result.Rejected("Available destination space cannot be negative.")
        if (safetyReserveBytes < 0L) return Result.Rejected("Safety reserve cannot be negative.")
        if (wimPartBytes <= 0L || wimPartBytes > FAT32_MAX_FILE_BYTES) {
            return Result.Rejected("WIM segment size must fit within the FAT32 per-file limit.")
        }
        if (sourceFiles.isEmpty()) return Result.Rejected("The Windows source contains no files.")

        val normalized = mutableListOf<PlannedFile>()
        val seen = mutableSetOf<String>()
        var total = 0L

        for (source in sourceFiles) {
            if (source.sizeBytes < 0L) return Result.Rejected("File size cannot be negative: ${source.path}")
            val path = normalizeWindowsPath(source.path)
                ?: return Result.Rejected("Unsafe or unsupported Windows source path: ${source.path}")
            val key = path.lowercase(Locale.ROOT)
            if (!seen.add(key)) return Result.Rejected("Duplicate destination path (case-insensitive): $path")

            val lower = path.lowercase(Locale.ROOT)
            val isInstallWim = lower.substringAfterLast('/') == "install.wim"
            val isInstallEsd = lower.substringAfterLast('/') == "install.esd"
            val split = source.sizeBytes > FAT32_MAX_FILE_BYTES && isInstallWim
            if (source.sizeBytes > FAT32_MAX_FILE_BYTES && !split) {
                val detail = if (isInstallEsd) {
                    "Oversized install.esd requires a verified ESD-to-WIM conversion; it cannot be byte-split."
                } else {
                    "File exceeds FAT32's per-file limit and has no supported format-aware transformation: $path"
                }
                return Result.Rejected(detail)
            }

            total = try {
                Math.addExact(total, source.sizeBytes)
            } catch (_: ArithmeticException) {
                return Result.Rejected("Combined Windows payload size exceeds the supported arithmetic range.")
            }
            normalized += PlannedFile(source.path, path, source.sizeBytes, split, if (split) wimPartBytes else null)
        }

        // A file cannot also be the parent directory of another file.
        val paths = seen
        for (path in normalized.map { it.destinationPath }) {
            var parent = path.substringBeforeLast('/', "")
            while (parent.isNotEmpty()) {
                if (parent.lowercase(Locale.ROOT) in paths) {
                    return Result.Rejected("A Windows source file conflicts with a required directory: $parent")
                }
                parent = parent.substringBeforeLast('/', "")
            }
        }

        val required = try {
            Math.addExact(total, safetyReserveBytes)
        } catch (_: ArithmeticException) {
            return Result.Rejected("Required destination capacity exceeds the supported arithmetic range.")
        }
        if (required > availableBytes) {
            return Result.Rejected("Insufficient destination space: need $required bytes including reserve, have $availableBytes.")
        }

        val files = normalized.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.destinationPath })
        return Result.Ready(Plan(
            files = files,
            totalSourceBytes = total,
            requiredFreeBytes = required,
            availableBytes = availableBytes,
            splitWimFiles = files.filter { it.requiresWimSplit }.map { it.destinationPath }
        ))
    }

    internal fun normalizeWindowsPath(raw: String): String? {
        if (raw.isBlank() || raw.startsWith('/') || raw.startsWith('\\')) return null
        val slashPath = raw.replace('\\', '/')
        if (slashPath.startsWith("//") || Regex("^[A-Za-z]:").containsMatchIn(slashPath)) return null
        val segments = slashPath.split('/')
        if (segments.any { segment ->
                segment.isEmpty() || segment == "." || segment == ".." ||
                    segment.endsWith('.') || segment.endsWith(' ') ||
                    segment.any { it.code < 32 || it in "<>:\"|?*" }
            }) return null
        if (segments.any { segment ->
                val stem = segment.substringBefore('.').uppercase(Locale.ROOT)
                stem in setOf("CON", "PRN", "AUX", "NUL") ||
                    Regex("^(COM|LPT)[1-9]$").matches(stem)
            }) return null
        return segments.joinToString("/")
    }
}

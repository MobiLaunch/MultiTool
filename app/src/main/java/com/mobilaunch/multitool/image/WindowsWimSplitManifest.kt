package com.mobilaunch.multitool.image

/**
 * Validates the output manifest produced by a format-aware WIM splitter.
 *
 * This class deliberately does not split WIM bytes. It accepts only completed,
 * independently staged .swm parts and replaces the original install.wim entry
 * with the exact Windows Setup naming sequence before FAT32 planning.
 */
object WindowsWimSplitManifest {
    data class Part(val path: String, val sizeBytes: Long)

    sealed class Result {
        data class Ready(
            val sourceFiles: List<WindowsFileCopyPlanner.SourceFile>,
            val splitParts: List<WindowsFileCopyPlanner.SourceFile>,
            val totalSplitBytes: Long
        ) : Result()

        data class Rejected(val reason: String) : Result()
    }

    fun replaceInstallWim(
        sourceFiles: List<WindowsFileCopyPlanner.SourceFile>,
        outputParts: List<Part>,
        maxPartBytes: Long = WindowsFileCopyPlanner.DEFAULT_WIM_PART_BYTES
    ): Result {
        if (maxPartBytes <= 0L || maxPartBytes > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES) {
            return Result.Rejected("WIM split part size must fit within FAT32's per-file limit.")
        }
        if (outputParts.size < 2) {
            return Result.Rejected("A split install.wim must produce at least two .swm parts.")
        }

        val originalMatches = sourceFiles.filter {
            it.path.replace('\\', '/').trim('/').equals("SOURCES/INSTALL.WIM", true)
        }
        if (originalMatches.size != 1) {
            return Result.Rejected("The source manifest must contain exactly one SOURCES/INSTALL.WIM entry.")
        }
        if (originalMatches.single().sizeBytes <= WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES) {
            return Result.Rejected("WIM splitting is only valid for an install.wim that exceeds FAT32's per-file limit.")
        }

        val normalizedParts = mutableListOf<WindowsFileCopyPlanner.SourceFile>()
        val seen = mutableSetOf<String>()
        var total = 0L
        for (part in outputParts) {
            val path = WindowsFileCopyPlanner.normalizeWindowsPath(part.path)
                ?: return Result.Rejected("Unsafe WIM split output path: ${part.path}")
            val key = path.lowercase(java.util.Locale.ROOT)
            if (!seen.add(key)) return Result.Rejected("Duplicate WIM split output path: $path")
            if (part.sizeBytes <= 0L || part.sizeBytes > maxPartBytes ||
                part.sizeBytes > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES) {
                return Result.Rejected("WIM split part has an invalid or oversized length: $path")
            }
            total = try {
                Math.addExact(total, part.sizeBytes)
            } catch (_: ArithmeticException) {
                return Result.Rejected("Combined WIM split output size exceeds the supported arithmetic range.")
            }
            normalizedParts += WindowsFileCopyPlanner.SourceFile(path, part.sizeBytes)
        }

        val ordered = normalizedParts.sortedBy { partNumber(it.destinationPath) ?: Int.MAX_VALUE }
        if (ordered.any { partNumber(it.destinationPath) == null }) {
            return Result.Rejected("WIM split outputs must use install.swm, install2.swm, install3.swm, and so on.")
        }
        for ((index, part) in ordered.withIndex()) {
            val expected = if (index == 0) "SOURCES/INSTALL.SWM" else "SOURCES/INSTALL${index + 1}.SWM"
            if (!part.destinationPath.equals(expected, true)) {
                return Result.Rejected("WIM split output sequence is incomplete or incorrectly named; expected $expected.")
            }
        }

        val remaining = sourceFiles.filterNot { it === originalMatches.single() || it == originalMatches.single() }
        val existing = remaining.mapNotNull {
            WindowsFileCopyPlanner.normalizeWindowsPath(it.path)?.lowercase(java.util.Locale.ROOT)
        }.toSet()
        val collision = ordered.firstOrNull { it.destinationPath.lowercase(java.util.Locale.ROOT) in existing }
        if (collision != null) {
            return Result.Rejected("WIM split output collides with an existing Windows source path: ${collision.destinationPath}.")
        }

        val replaced = (remaining + ordered.map {
            WindowsFileCopyPlanner.SourceFile(it.destinationPath, it.sizeBytes)
        }).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.path })
        return Result.Ready(replaced, ordered, total)
    }

    private fun partNumber(path: String): Int? {
        val normalized = path.replace('\\', '/').trim('/')
        if (!normalized.startsWith("SOURCES/", true)) return null
        val name = normalized.substringAfterLast('/')
        if (name.equals("INSTALL.SWM", true)) return 1
        val match = Regex("(?i)^INSTALL([2-9]|[1-9][0-9]+)\\.SWM$").matchEntire(name) ?: return null
        return match.groupValues[1].toIntOrNull()
    }
}

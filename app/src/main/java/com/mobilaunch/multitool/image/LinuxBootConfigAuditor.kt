package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Conservative audit of literal kernel/initrd paths in a GRUB configuration.
 * This is not a GRUB interpreter: variable-expanded paths and unsupported commands fail closed.
 */
object LinuxBootConfigAuditor {
    data class Audit(val kernelPaths: List<String>, val initrdPaths: List<String>)

    sealed class Result {
        data class Valid(val audit: Audit) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun audit(
        configurationText: String,
        sourceFiles: Collection<LinuxFileCopyPlanner.SourceFile>
    ): Result {
        val available = sourceFiles.mapNotNull { file ->
            LinuxFileCopyPlanner.normalizePath(file.path)?.lowercase(Locale.ROOT)
        }.toSet()
        val kernels = mutableListOf<String>()
        val initrds = mutableListOf<String>()

        for ((index, rawLine) in configurationText.lines().withIndex()) {
            val line = stripComment(rawLine).trim()
            if (line.isEmpty()) continue
            val tokens = tokenize(line)
                ?: return Result.Rejected("Unsupported quoting in GRUB configuration at line ${index + 1}.")
            if (tokens.isEmpty()) continue
            val command = tokens.first().lowercase(Locale.ROOT)
            val arguments = tokens.drop(1)
            when (command) {
                "search", "source", "configfile", "loopback", "insmod",
                "cryptomount", "chainloader", "probe", "regexp" ->
                    return Result.Rejected("GRUB command '$command' changes boot-device, module, or external-configuration dependencies that this static auditor cannot resolve (line ${index + 1}).")
                "set" -> if (arguments.any { argument ->
                    argument.substringBefore('=').lowercase(Locale.ROOT) in setOf("root", "prefix", "isofile", "iso_path")
                }) {
                    return Result.Rejected("GRUB root/prefix selection is dynamic or unsupported by this static auditor (line ${index + 1}).")
                }
            }
            val destination = when (command) {
                "linux", "linuxefi", "linux16" -> kernels
                "initrd", "initrdefi", "initrd16" -> initrds
                else -> continue
            }
            val pathTokens = tokens.drop(1).takeWhile { it.startsWith("/") }
            if (pathTokens.isEmpty()) {
                return Result.Rejected("GRUB ${command} command at line ${index + 1} has no literal root-relative file path.")
            }
            for (pathToken in pathTokens) {
                if ('$' in pathToken || '(' in pathToken || ')' in pathToken) {
                    return Result.Rejected("GRUB path uses an unresolved variable or device expression at line ${index + 1}: ${pathToken}")
                }
                val safe = LinuxFileCopyPlanner.normalizePath(pathToken.removePrefix("/"))
                    ?: return Result.Rejected("GRUB references an unsafe path at line ${index + 1}: ${pathToken}")
                if (safe.lowercase(Locale.ROOT) !in available) {
                    return Result.Rejected("GRUB references a file missing from the copy manifest: ${safe}")
                }
                destination += safe
            }
        }

        if (kernels.isEmpty()) return Result.Rejected("GRUB configuration contains no supported literal Linux kernel command.")
        if (initrds.isEmpty()) return Result.Rejected("GRUB configuration contains no supported literal initrd command.")
        return Result.Valid(Audit(kernels.distinct(), initrds.distinct()))
    }

    private fun stripComment(line: String): String {
        var quote: Char? = null
        var escaped = false
        for (index in line.indices) {
            val char = line[index]
            if (escaped) {
                escaped = false
                continue
            }
            if (char == '\\' && quote != '\'') {
                escaped = true
                continue
            }
            if ((char == '"' || char == '\'') && (quote == null || quote == char)) {
                quote = if (quote == null) char else null
                continue
            }
            if (char == '#' && quote == null) return line.substring(0, index)
        }
        return line
    }

    private fun tokenize(line: String): List<String>? {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var escaped = false
        for (char in line) {
            if (escaped) {
                current.append(char)
                escaped = false
                continue
            }
            if (char == '\\' && quote != '\'') {
                escaped = true
                continue
            }
            if (char == '"' || char == '\'') {
                if (quote == null) quote = char else if (quote == char) quote = null else current.append(char)
                continue
            }
            if (char.isWhitespace() && quote == null) {
                if (current.isNotEmpty()) {
                    tokens += current.toString()
                    current.setLength(0)
                }
            } else current.append(char)
        }
        if (escaped || quote != null) return null
        if (current.isNotEmpty()) tokens += current.toString()
        return tokens
    }
}

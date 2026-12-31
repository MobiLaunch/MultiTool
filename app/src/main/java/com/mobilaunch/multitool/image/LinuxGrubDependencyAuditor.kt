package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Resolves only explicit, literal GRUB file/module references from the ISO manifest.
 * This is intentionally not a GRUB interpreter and cannot prove embedded-module closure.
 */
object LinuxGrubDependencyAuditor {
    data class Inventory(
        val configurationFiles: List<String>,
        val moduleFiles: List<String>,
        val referencedAssets: List<String>
    ) {
        val summary: String
            get() = "GRUB static dependencies: ${configurationFiles.size} config(s), ${moduleFiles.size} module file(s), ${referencedAssets.size} referenced asset(s); embedded/runtime dependencies remain unverified."
    }

    sealed class Result {
        data class Inspected(val inventory: Inventory) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun inspect(
        sourceFiles: Collection<LinuxFileCopyPlanner.SourceFile>,
        configurationContents: Map<String, String>,
        configurationScanTruncated: Boolean = false
    ): Result {
        if (configurationScanTruncated) return Result.Rejected("The ISO contains more GRUB configuration candidates than the bounded audit can inspect.")
        val available = sourceFiles.mapNotNull { file ->
            LinuxFileCopyPlanner.normalizePath(file.path)?.replace('\\', '/')
        }.distinctBy { it.lowercase(Locale.ROOT) }
        val byLower = available.associateBy { it.lowercase(Locale.ROOT) }
        val configs = configurationContents.mapNotNull { (path, contents) ->
            val safe = LinuxFileCopyPlanner.normalizePath(path)?.replace('\\', '/') ?: return@mapNotNull null
            safe.lowercase(Locale.ROOT) to contents
        }.toMap()
        if (configs.isEmpty()) return Result.Rejected("No readable GRUB configuration was supplied to the dependency audit.")

        val visited = linkedSetOf<String>()
        val modules = linkedSetOf<String>()
        val assets = linkedSetOf<String>()
        val pending = ArrayDeque(configs.keys.sorted())
        while (pending.isNotEmpty()) {
            val configPath = pending.removeFirst()
            if (!visited.add(configPath)) continue
            if (visited.size > MAX_CONFIGS) return Result.Rejected("GRUB configuration dependency count exceeds the audit limit.")
            val content = configs[configPath]
                ?: return Result.Rejected("GRUB references a configuration that was not read: $configPath")
            for ((lineIndex, raw) in content.lines().withIndex()) {
                val tokens = tokenize(stripComment(raw)) ?: return Result.Rejected(
                    "Unsupported quoting in GRUB dependency audit at $configPath:${lineIndex + 1}."
                )
                if (tokens.isEmpty()) continue
                val command = tokens.first().lowercase(Locale.ROOT)
                val args = tokens.drop(1)
                when (command) {
                    "search", "loopback", "cryptomount", "chainloader", "probe", "regexp" ->
                        return Result.Rejected("GRUB '$command' at $configPath:${lineIndex + 1} needs runtime device or expression resolution.")
                    "set" -> if (args.any {
                        it.substringBefore('=').lowercase(Locale.ROOT) in setOf("root", "prefix", "isofile", "iso_path")
                    }) return Result.Rejected("Dynamic GRUB root/prefix at $configPath:${lineIndex + 1} prevents safe dependency resolution.")
                    "source", ".", "configfile" -> {
                        val path = args.firstOrNull() ?: return Result.Rejected(
                            "GRUB $command at $configPath:${lineIndex + 1} has no literal path."
                        )
                        val resolved = resolveLiteralPath(path)
                            ?: return Result.Rejected("GRUB $command at $configPath:${lineIndex + 1} uses a dynamic or unsafe path.")
                        val key = resolved.lowercase(Locale.ROOT)
                        if (key !in byLower) return Result.Rejected("GRUB references a missing config file: $resolved")
                        if (key !in configs) return Result.Rejected("GRUB config exists in the ISO but was not read: $resolved")
                        pending.add(key)
                    }
                    "insmod" -> {
                        val module = args.firstOrNull()?.substringAfterLast('/')?.removeSuffix(".mod")
                            ?: return Result.Rejected("GRUB insmod at $configPath:${lineIndex + 1} has no module name.")
                        if (!module.matches(Regex("[A-Za-z0-9_+-]{1,96}"))) return Result.Rejected(
                            "GRUB insmod at $configPath:${lineIndex + 1} has an unsafe module name."
                        )
                        val candidates = available.filter {
                            it.startsWith("boot/grub/x86_64-efi/", true) &&
                                it.substringAfterLast('/').equals("$module.mod", true)
                        }
                        if (candidates.size != 1) return Result.Rejected(
                            "GRUB module '$module' resolves to ${candidates.size} x64 EFI module files; exactly one is required."
                        )
                        modules += candidates.single()
                    }
                    "loadfont", "background_image" -> {
                        val path = args.firstOrNull() ?: return Result.Rejected(
                            "GRUB $command at $configPath:${lineIndex + 1} has no literal asset path."
                        )
                        val resolved = resolveLiteralPath(path)
                            ?: return Result.Rejected("GRUB $command at $configPath:${lineIndex + 1} uses a dynamic or unsafe path.")
                        if (resolved.lowercase(Locale.ROOT) !in byLower) return Result.Rejected(
                            "GRUB references a missing asset: $resolved"
                        )
                        assets += byLower.getValue(resolved.lowercase(Locale.ROOT))
                    }
                }
            }
        }
        return Result.Inspected(
            Inventory(
                visited.mapNotNull { byLower[it] }.sortedWith(String.CASE_INSENSITIVE_ORDER),
                modules.sortedWith(String.CASE_INSENSITIVE_ORDER),
                assets.sortedWith(String.CASE_INSENSITIVE_ORDER)
            )
        )
    }

    private fun resolveLiteralPath(value: String): String? {
        if (!value.startsWith('/') || '$' in value || '(' in value || ')' in value || '\\' in value) return null
        return LinuxFileCopyPlanner.normalizePath(value.removePrefix("/"))
    }

    private fun stripComment(line: String): String {
        var quote: Char? = null
        var escaped = false
        for (index in line.indices) {
            val c = line[index]
            if (escaped) { escaped = false; continue }
            if (c == '\\' && quote != '\'') { escaped = true; continue }
            if ((c == '"' || c == '\'') && (quote == null || quote == c)) {
                quote = if (quote == null) c else null
                continue
            }
            if (c == '#' && quote == null) return line.substring(0, index)
        }
        return line
    }

    private fun tokenize(line: String): List<String>? {
        val result = mutableListOf<String>()
        val token = StringBuilder()
        var quote: Char? = null
        var escaped = false
        for (c in line) {
            if (escaped) { token.append(c); escaped = false; continue }
            if (c == '\\' && quote != '\'') { escaped = true; continue }
            if (c == '"' || c == '\'') {
                if (quote == null) quote = c else if (quote == c) quote = null else token.append(c)
                continue
            }
            if (c.isWhitespace() && quote == null) {
                if (token.isNotEmpty()) { result += token.toString(); token.setLength(0) }
            } else token.append(c)
        }
        if (escaped || quote != null) return null
        if (token.isNotEmpty()) result += token.toString()
        return result
    }

    private const val MAX_CONFIGS = 32
}

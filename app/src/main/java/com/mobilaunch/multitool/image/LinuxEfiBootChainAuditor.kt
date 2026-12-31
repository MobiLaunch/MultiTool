package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Inventory-only audit of the EFI/GRUB assets carried by a Linux ISO.
 * This does not infer runtime dependencies or certify that copying the EFI tree
 * recreates the optical-media boot chain.
 */
object LinuxEfiBootChainAuditor {
    data class Inventory(
        val fallbackLoader: String?,
        val efiExecutables: List<String>,
        val shimLoaders: List<String>,
        val grubConfigurations: List<String>,
        val grubModules: List<String>,
        val grubEnvironmentFiles: List<String>,
        val fonts: List<String>,
        val localeAssets: List<String>,
        val authenticodeCertificateTables: List<String> = emptyList(),
        val unsignedEfiExecutables: List<String> = emptyList(),
        val unparsedEfiExecutables: List<String> = emptyList(),
        val nonX64EfiExecutables: List<String> = emptyList(),
        val unresolvedRuntimeDependencies: Boolean
    ) {
        val summary: String
            get() = buildString {
                append("EFI inventory: ").append(efiExecutables.size).append(" EFI executable(s), ")
                append(grubConfigurations.size).append(" GRUB config(s), ")
                append(grubModules.size).append(" GRUB module(s), ")
                append(grubEnvironmentFiles.size).append(" grubenv file(s), ")
                append(fonts.size).append(" font(s), ").append(localeAssets.size).append(" locale asset(s)")
                if (shimLoaders.isNotEmpty()) append("; shim chain present")
                append("; ").append(authenticodeCertificateTables.size).append(" PE certificate table(s) present")
                append(", ").append(unsignedEfiExecutables.size).append(" EFI executable(s) without a certificate table")
                if (unparsedEfiExecutables.isNotEmpty()) append(", ").append(unparsedEfiExecutables.size).append(" EFI executable(s) not structurally parsed")
                if (nonX64EfiExecutables.isNotEmpty()) append("; non-x64 EFI architecture evidence: ").append(nonX64EfiExecutables.joinToString())
                if (unresolvedRuntimeDependencies) append("; signature trust and runtime dependencies remain unverified")
            }
    }

    sealed class Result {
        data class Inspected(val inventory: Inventory) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun inspect(
        sourceFiles: Collection<LinuxFileCopyPlanner.SourceFile>,
        peCoffInspections: Map<String, LinuxEfiPeCoffInspector.Result> = emptyMap()
    ): Result {
        val paths = sourceFiles.mapNotNull { file ->
            LinuxFileCopyPlanner.normalizePath(file.path)?.replace('\\', '/')
        }.distinctBy { it.lowercase(Locale.ROOT) }
        val byLower = paths.associateBy { it.lowercase(Locale.ROOT) }
        val fallback = byLower["efi/boot/bootx64.efi"]
            ?: return Result.Rejected("The ISO has no EFI/BOOT/BOOTX64.EFI fallback loader.")
        val efi = paths.filter { it.startsWith("EFI/", true) && it.substringAfterLast('/').endsWith(".efi", true) }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
        val configs = paths.filter { it.substringAfterLast('/').equals("grub.cfg", true) ||
            it.substringAfterLast('/').equals("grub.conf", true) }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        val modules = paths.filter {
            (it.startsWith("boot/grub/", true) && it.endsWith(".mod", true)) ||
                (it.startsWith("efi/", true) && it.contains("/grub/") && it.endsWith(".mod", true))
        }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        val env = paths.filter { it.substringAfterLast('/').equals("grubenv", true) }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        val fonts = paths.filter { it.startsWith("boot/grub/", true) && it.endsWith(".pf2", true) }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        val locales = paths.filter {
            (it.startsWith("boot/grub/locale/", true) || it.startsWith("efi/boot/locale/", true)) &&
                (it.endsWith(".mo", true) || it.endsWith(".gmo", true))
        }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        val shims = efi.filter {
            val name = it.substringAfterLast('/').lowercase(Locale.ROOT)
            name.startsWith("shim") || name == "mmx64.efi" || name == "mmaa64.efi"
        }
        val peByLower = peCoffInspections.mapKeys { it.key.lowercase(Locale.ROOT) }
        val certificateTables = mutableListOf<String>()
        val unsigned = mutableListOf<String>()
        val unparsed = mutableListOf<String>()
        val nonX64 = mutableListOf<String>()
        for (path in efi) {
            when (val inspection = peByLower[path.lowercase(Locale.ROOT)]) {
                is LinuxEfiPeCoffInspector.Result.Inspected -> {
                    if (inspection.hasCertificateTable) certificateTables += path else unsigned += path
                    if (inspection.architecture != LinuxEfiPeCoffInspector.Architecture.X64) {
                        nonX64 += "$path (${inspection.architecture})"
                    }
                }
                is LinuxEfiPeCoffInspector.Result.Rejected, null -> unparsed += path
            }
        }
        return Result.Inspected(Inventory(
            fallback, efi, shims, configs, modules, env, fonts, locales,
            certificateTables, unsigned, unparsed, nonX64, unresolvedRuntimeDependencies = true
        ))
    }
}

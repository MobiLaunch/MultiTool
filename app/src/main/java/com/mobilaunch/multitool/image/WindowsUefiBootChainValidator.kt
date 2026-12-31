package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Confirms that the ISO contains the minimum x64 UEFI Windows boot-chain files.
 * Presence and non-zero extents are checked here; BCD semantics are not claimed
 * until a dedicated BCD parser is available.
 */
object WindowsUefiBootChainValidator {
    sealed class Result {
        data class Ready(val loaderPath: String, val bcdPath: String) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun validate(files: List<WindowsFileCopyPlanner.SourceFile>): Result {
        val byPath = linkedMapOf<String, WindowsFileCopyPlanner.SourceFile>()
        for (file in files) {
            val normalized = file.path.replace('\\\\', '/').trim('/')
                .replace(Regex("(?i);[0-9]+$"), "")
                .lowercase(Locale.ROOT)
            if (normalized.isBlank() || normalized.split('/').any { it == "." || it == ".." }) {
                return Result.Rejected("The Windows ISO contains an unsafe boot-chain path.")
            }
            if (byPath.putIfAbsent(normalized, file) != null) {
                return Result.Rejected("The Windows ISO contains duplicate boot-chain paths after case/version normalization: ${file.path}.")
            }
        }

        val loader = byPath["efi/boot/bootx64.efi"]
            ?: return Result.Rejected("The Windows ISO is missing EFI/BOOT/BOOTX64.EFI; x64 UEFI boot cannot be confirmed.")
        if (loader.sizeBytes <= 0L) {
            return Result.Rejected("EFI/BOOT/BOOTX64.EFI has an empty or invalid extent.")
        }
        val bcd = byPath["efi/microsoft/boot/bcd"]
            ?: return Result.Rejected("The Windows ISO is missing EFI/Microsoft/Boot/BCD; Windows Setup's UEFI boot configuration cannot be confirmed.")
        if (bcd.sizeBytes <= 0L) {
            return Result.Rejected("EFI/Microsoft/Boot/BCD has an empty or invalid extent.")
        }
        return Result.Ready(loader.path, bcd.path)
    }
}

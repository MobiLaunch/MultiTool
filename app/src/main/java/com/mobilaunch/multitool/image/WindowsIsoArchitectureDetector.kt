package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Identifies standard Windows UEFI fallback-loader architectures from an inspected ISO file tree.
 * This is evidence about bootloader presence, not proof that every setup payload matches that CPU.
 */
object WindowsIsoArchitectureDetector {
    enum class Architecture { X64, ARM64, MULTI_ARCH, UNKNOWN }

    data class Detection(
        val architecture: Architecture,
        val hasX64Boot: Boolean,
        val hasArm64Boot: Boolean
    )

    fun detect(paths: Iterable<String>): Detection {
        var x64 = false
        var arm64 = false
        for (path in paths) {
            val normalized = path.replace('\\', '/').trim('/')
                .lowercase(Locale.ROOT)
            when (normalized) {
                "efi/boot/bootx64.efi" -> x64 = true
                "efi/boot/bootaa64.efi" -> arm64 = true
            }
        }
        val architecture = when {
            x64 && arm64 -> Architecture.MULTI_ARCH
            x64 -> Architecture.X64
            arm64 -> Architecture.ARM64
            else -> Architecture.UNKNOWN
        }
        return Detection(architecture, x64, arm64)
    }
}

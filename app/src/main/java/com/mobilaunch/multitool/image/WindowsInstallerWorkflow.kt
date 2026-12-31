package com.mobilaunch.multitool.image

/** User-facing Windows installer choices. Only the proven x64 UEFI/FAT32 writer path is enabled. */
object WindowsInstallerWorkflow {
    enum class Release { WINDOWS_11, WINDOWS_10 }
    enum class Architecture { X64, ARM64 }
    enum class Firmware { UEFI, LEGACY_BIOS }
    enum class FileSystem { FAT32, NTFS }

    data class Selection(
        val release: Release = Release.WINDOWS_11,
        val architecture: Architecture = Architecture.X64,
        val firmware: Firmware = Firmware.UEFI,
        val fileSystem: FileSystem = FileSystem.FAT32
    )

    sealed class Readiness {
        data class Ready(val summary: String) : Readiness()
        data class Blocked(val reason: String) : Readiness()
    }

    fun evaluate(
        selection: Selection,
        detectedIsoArchitecture: WindowsIsoArchitectureDetector.Architecture? = null
    ): Readiness {
        if (selection.firmware == Firmware.LEGACY_BIOS) {
            return Readiness.Blocked(
                "Legacy BIOS media creation is not available yet. MultiTool currently creates and verifies GPT/UEFI Windows installers."
            )
        }
        if (selection.fileSystem == FileSystem.NTFS) {
            return Readiness.Blocked(
                "NTFS formatting and a validated UEFI NTFS bootloader are not implemented yet. Choose FAT32; oversized install.wim files are split into valid .swm parts."
            )
        }
        if (selection.architecture == Architecture.ARM64) {
            return Readiness.Blocked(
                "Windows ARM64 media is not yet validated end-to-end. The current supported workflow is Windows x64 UEFI/FAT32."
            )
        }
        when (detectedIsoArchitecture) {
            WindowsIsoArchitectureDetector.Architecture.X64 -> {
                if (selection.architecture != Architecture.X64) {
                    return Readiness.Blocked("The selected Windows profile is ARM64, but the ISO contains an x64 UEFI fallback loader.")
                }
            }
            WindowsIsoArchitectureDetector.Architecture.ARM64 -> {
                return Readiness.Blocked("The ISO contains an ARM64 UEFI fallback loader, not the x64 loader required by the currently supported writer.")
            }
            WindowsIsoArchitectureDetector.Architecture.MULTI_ARCH -> {
                return Readiness.Blocked("The ISO contains both x64 and ARM64 EFI loaders. Setup image architecture must be inspected before this multi-architecture media can be written.")
            }
            WindowsIsoArchitectureDetector.Architecture.UNKNOWN -> {
                return Readiness.Blocked("The ISO's UEFI architecture could not be verified. Select media containing a recognized EFI/BOOT/BOOTX64.EFI loader.")
            }
            null -> Unit
        }
        val releaseLabel = if (selection.release == Release.WINDOWS_11) "Windows 11" else "Windows 10"
        val verificationText = if (detectedIsoArchitecture == null) {
            "Select and inspect the ISO to verify its x64 UEFI loader; the filename is never used to infer architecture."
        } else {
            "The inspected ISO confirms an x64 UEFI loader; the filename is never used to infer architecture."
        }
        return Readiness.Ready("$releaseLabel x64 · UEFI · GPT/FAT32. $verificationText")
    }
}

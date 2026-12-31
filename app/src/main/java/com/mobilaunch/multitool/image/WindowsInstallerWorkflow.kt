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

    fun evaluate(selection: Selection): Readiness {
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
        val releaseLabel = if (selection.release == Release.WINDOWS_11) "Windows 11" else "Windows 10"
        return Readiness.Ready(
            "$releaseLabel x64 · UEFI · GPT/FAT32. The selected ISO is still inspected independently; this profile does not infer its version or architecture from its filename."
        )
    }
}

package com.mobilaunch.multitool.image

/**
 * Readiness gate for the first non-hybrid Linux file-copy target.
 * Ready means the manifest fits the proposed FAT32 volume; it is not a bootability claim.
 */
object LinuxInstallerWorkflow {
    data class Selection(
        val architecture: Architecture = Architecture.X64,
        val firmware: Firmware = Firmware.UEFI
    )

    enum class Architecture { X64, ARM64 }
    enum class Firmware { UEFI, LEGACY_BIOS }

    sealed class Readiness {
        data class Ready(val plan: LinuxFileCopyPlanner.Plan, val summary: String) : Readiness()
        data class Blocked(val reason: String) : Readiness()
    }

    fun evaluate(
        profile: LinuxIsoCompatibilityCatalog.Profile,
        sourceFiles: List<LinuxFileCopyPlanner.SourceFile>,
        targetBytes: Long,
        selection: Selection = Selection(),
        safetyReserveBytes: Long = LinuxFileCopyPlanner.DEFAULT_SAFETY_RESERVE_BYTES,
        bootConfigurationContents: Map<String, String> = emptyMap()
    ): Readiness {
        if (selection.firmware != Firmware.UEFI) {
            return Readiness.Blocked("Legacy BIOS file-copy media is not enabled until its bootloader installation and configuration can be reproduced and tested.")
        }
        if (selection.architecture != Architecture.X64) {
            return Readiness.Blocked("The initial extracted-media workflow is limited to x64 UEFI; ARM64 bootloader dependencies are not yet validated.")
        }
        if (profile.family == LinuxIsoCompatibilityCatalog.Family.GENERIC) {
            return Readiness.Blocked("The ISO does not match a supported Linux installer or rescue layout.")
        }
        if (!profile.payloadComplete || !profile.bootConfigurationFound) {
            return Readiness.Blocked("The ISO is missing required kernel, initrd/root-filesystem, or boot-configuration evidence.")
        }
        if (!profile.x64EfiLoaderFound) {
            return Readiness.Blocked("The ISO does not contain the x64 UEFI fallback loader required by this workflow.")
        }
        val normalized = sourceFiles.map {
            it.path.replace('\\', '/').trim('/').lowercase(java.util.Locale.ROOT)
        }.toSet()
        if ("efi/boot/bootx64.efi" !in normalized) {
            return Readiness.Blocked("The file manifest does not contain EFI/BOOT/BOOTX64.EFI.")
        }


        val grubConfig = sourceFiles.firstOrNull {
            it.path.replace('\\', '/').equals("boot/grub/grub.cfg", ignoreCase = true)
        } ?: return Readiness.Blocked("The initial file-copy workflow currently requires boot/grub/grub.cfg; other boot configuration formats are not yet audited.")
        val configText = bootConfigurationContents.entries.firstOrNull {
            it.key.replace('\\', '/').equals(grubConfig.path.replace('\\', '/'), ignoreCase = true)
        }?.value ?: return Readiness.Blocked("GRUB configuration contents were not supplied for a dependency audit.")
        when (val audit = LinuxBootConfigAuditor.audit(configText, sourceFiles)) {
            is LinuxBootConfigAuditor.Result.Rejected -> return Readiness.Blocked(audit.reason)
            is LinuxBootConfigAuditor.Result.Valid -> Unit
        }

        return when (val result = LinuxFileCopyPlanner.plan(
            sourceFiles = sourceFiles,
            targetBytes = targetBytes,
            safetyReserveBytes = safetyReserveBytes
        )) {
            is LinuxFileCopyPlanner.Result.Rejected -> Readiness.Blocked(result.reason)
            is LinuxFileCopyPlanner.Result.Ready -> Readiness.Ready(
                result.plan,
                profile.family.displayName + " · x64 UEFI · GRUB kernel/initrd references resolve in the FAT32 manifest. Bootloader/configuration reproduction and real-media boot testing are still required."
            )
        }
    }
}

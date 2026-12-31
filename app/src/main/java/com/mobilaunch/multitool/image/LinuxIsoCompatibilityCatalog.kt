package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Conservative path-signature catalogue for common Linux installer/live ISO layouts.
 * Recognized files are evidence only; this does not certify that an ISO is bootable.
 */
object LinuxIsoCompatibilityCatalog {
    enum class Family(val displayName: String) {
        UBUNTU("Ubuntu-family"),
        DEBIAN_LIVE("Debian Live"),
        FEDORA("Fedora-family"),
        ARCH("Arch Linux"),
        OPENSUSE("openSUSE"),
        SYSTEM_RESCUE("SystemRescue"),
        GENERIC("Generic Linux")
    }

    data class Profile(
        val family: Family,
        val kernelFound: Boolean,
        val initrdFound: Boolean,
        val rootFilesystemFound: Boolean,
        val bootConfigurationFound: Boolean,
        val x64EfiLoaderFound: Boolean,
        val arm64EfiLoaderFound: Boolean,
        val legacyBiosLoaderFound: Boolean
    ) {
        val payloadComplete: Boolean
            get() = kernelFound && (initrdFound || rootFilesystemFound)

        val supportedBootEvidence: List<String>
            get() = buildList {
                if (x64EfiLoaderFound) add("UEFI x64 loader")
                if (arm64EfiLoaderFound) add("UEFI ARM64 loader")
                if (legacyBiosLoaderFound) add("legacy BIOS loader")
            }

        val summary: String
            get() = buildString {
                append(family.displayName)
                append(" layout")
                append(if (payloadComplete) " · kernel/payload signatures found" else " · partial boot-payload signatures")
                if (supportedBootEvidence.isNotEmpty()) append(" · " + supportedBootEvidence.joinToString())
                else append(" · boot mode not confirmed")
                if (!bootConfigurationFound) append(" · boot configuration not confirmed")
            }
    }

    fun inspect(paths: Collection<String>): Profile {
        val normalized = paths.mapNotNull { raw ->
            raw.replace('\\', '/')
                .trim()
                .uppercase(Locale.ROOT)
                .takeIf {
                    it.isNotEmpty() && !it.startsWith('/') &&
                        !it.split('/').any { part -> part.isEmpty() || part == "." || part == ".." }
                }
        }.toSet()

        fun has(vararg candidates: String) = candidates.any { it in normalized }
        val ubuntuKernel = has("CASPER/VMLINUZ", "CASPER/VMLINUZ.EFI")
        val debianKernel = has("LIVE/VMLINUZ")
        val fedoraKernel = has("IMAGES/PXEBOOT/VMLINUZ")
        val archKernel = has("ARCH/BOOT/X86_64/VMLINUZ", "ARCH/BOOT/X86_64/VMLINUZ-LINUX")
        val openSuseKernel = has("BOOT/X86_64/LOADER/LINUX")
        val systemRescueKernel = has("SYSRESCCD/BOOT/X86_64/VMLINUZ")

        val family = when {
            systemRescueKernel -> Family.SYSTEM_RESCUE
            archKernel -> Family.ARCH
            fedoraKernel -> Family.FEDORA
            openSuseKernel -> Family.OPENSUSE
            debianKernel -> Family.DEBIAN_LIVE
            ubuntuKernel -> Family.UBUNTU
            else -> Family.GENERIC
        }
        val kernel = ubuntuKernel || debianKernel || fedoraKernel || archKernel ||
            openSuseKernel || systemRescueKernel
        val initrd = has(
            "CASPER/INITRD", "CASPER/INITRD.LZ", "LIVE/INITRD", "LIVE/INITRD.IMG",
            "IMAGES/PXEBOOT/INITRD", "ARCH/BOOT/X86_64/INITRAMFS-LINUX.IMG",
            "BOOT/X86_64/LOADER/INITRD", "SYSRESCCD/BOOT/X86_64/SYSRESCCD.IMG"
        )
        val rootFs = has(
            "CASPER/FILESYSTEM.SQUASHFS", "LIVE/FILESYSTEM.SQUASHFS",
            "LIVEOS/SQUASHFS.IMG", "IMAGES/INSTALL.IMG", "ARCH/X86_64/AIROOTFS.SFS",
            "SYSRESCCD/X86_64/AIROOTFS.SFS"
        )
        val bootConfig = has(
            "ISOLINUX/ISOLINUX.BIN", "BOOT/GRUB/GRUB.CFG", "EFI/BOOT/GRUB.CFG",
            "SYSLINUX/SYSLINUX.CFG", "BOOT/X86_64/LOADER/ENTRIES"
        )
        return Profile(
            family = family,
            kernelFound = kernel,
            initrdFound = initrd,
            rootFilesystemFound = rootFs,
            bootConfigurationFound = bootConfig,
            x64EfiLoaderFound = has("EFI/BOOT/BOOTX64.EFI"),
            arm64EfiLoaderFound = has("EFI/BOOT/BOOTAA64.EFI"),
            legacyBiosLoaderFound = has(
                "ISOLINUX/ISOLINUX.BIN", "SYSLINUX/SYSLINUX.BIN",
                "BOOT/GRUB/I386-PC/ELTORITO.IMG"
            )
        )
    }
}

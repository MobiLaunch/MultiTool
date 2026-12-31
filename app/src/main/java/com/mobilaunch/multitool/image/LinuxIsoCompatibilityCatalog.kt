package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Conservative path-signature catalogue for common Linux installer/live ISO layouts.
 * This identifies recognizable payload families; it does not certify bootability.
 */
object LinuxIsoCompatibilityCatalog {
    enum class Family(val displayName: String) {
        UBUNTU("Ubuntu-family"),
        DEBIAN_LIVE("Debian Live"),
        FEDORA("Fedora-family"),
        ARCH("Arch Linux"),
        GENERIC("Generic Linux")
    }

    data class Profile(
        val family: Family,
        val kernelFound: Boolean,
        val initrdFound: Boolean,
        val rootFilesystemFound: Boolean,
        val bootConfigurationFound: Boolean,
        val x64EfiLoaderFound: Boolean
    ) {
        val payloadComplete: Boolean
            get() = kernelFound && (initrdFound || rootFilesystemFound)

        val summary: String
            get() = buildString {
                append(family.displayName)
                append(" layout")
                append(if (payloadComplete) " · kernel/payload signatures found" else " · partial boot-payload signatures")
                append(if (x64EfiLoaderFound) " · x64 EFI loader found" else " · x64 EFI loader not confirmed")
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

        val family = when {
            archKernel -> Family.ARCH
            fedoraKernel -> Family.FEDORA
            debianKernel -> Family.DEBIAN_LIVE
            ubuntuKernel -> Family.UBUNTU
            else -> Family.GENERIC
        }
        val kernel = ubuntuKernel || debianKernel || fedoraKernel || archKernel
        val initrd = has(
            "CASPER/INITRD", "CASPER/INITRD.LZ", "LIVE/INITRD", "LIVE/INITRD.IMG",
            "IMAGES/PXEBOOT/INITRD", "ARCH/BOOT/X86_64/INITRAMFS-LINUX.IMG"
        )
        val rootFs = has(
            "CASPER/FILESYSTEM.SQUASHFS", "LIVE/FILESYSTEM.SQUASHFS",
            "LIVEOS/SQUASHFS.IMG", "IMAGES/INSTALL.IMG", "ARCH/X86_64/AIROOTFS.SFS"
        )
        val bootConfig = has(
            "ISOLINUX/ISOLINUX.BIN", "BOOT/GRUB/GRUB.CFG", "EFI/BOOT/GRUB.CFG",
            "SYSLINUX/SYSLINUX.CFG"
        )
        return Profile(
            family = family,
            kernelFound = kernel,
            initrdFound = initrd,
            rootFilesystemFound = rootFs,
            bootConfigurationFound = bootConfig,
            x64EfiLoaderFound = has("EFI/BOOT/BOOTX64.EFI")
        )
    }
}

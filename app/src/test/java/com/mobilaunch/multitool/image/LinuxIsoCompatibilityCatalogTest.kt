package com.mobilaunch.multitool.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxIsoCompatibilityCatalogTest {
    @Test fun identifiesUbuntuLivePayload() {
        val profile = LinuxIsoCompatibilityCatalog.inspect(listOf(
            "casper/vmlinuz", "casper/initrd", "casper/filesystem.squashfs",
            "EFI/BOOT/BOOTX64.EFI", "boot/grub/grub.cfg", "isolinux/isolinux.bin"
        ))
        assertEquals(LinuxIsoCompatibilityCatalog.Family.UBUNTU, profile.family)
        assertTrue(profile.payloadComplete)
        assertTrue(profile.x64EfiLoaderFound)
        assertTrue(profile.legacyBiosLoaderFound)
        assertTrue(profile.bootConfigurationFound)
    }

    @Test fun identifiesDebianLivePayload() {
        val profile = LinuxIsoCompatibilityCatalog.inspect(listOf(
            "live/vmlinuz", "live/initrd.img", "live/filesystem.squashfs"
        ))
        assertEquals(LinuxIsoCompatibilityCatalog.Family.DEBIAN_LIVE, profile.family)
        assertTrue(profile.payloadComplete)
    }

    @Test fun identifiesFedoraAndArchLayouts() {
        val fedora = LinuxIsoCompatibilityCatalog.inspect(listOf(
            "images/pxeboot/vmlinuz", "images/pxeboot/initrd", "images/install.img"
        ))
        val arch = LinuxIsoCompatibilityCatalog.inspect(listOf(
            "arch/boot/x86_64/vmlinuz-linux", "arch/boot/x86_64/initramfs-linux.img",
            "arch/x86_64/airootfs.sfs"
        ))
        assertEquals(LinuxIsoCompatibilityCatalog.Family.FEDORA, fedora.family)
        assertTrue(fedora.payloadComplete)
        assertEquals(LinuxIsoCompatibilityCatalog.Family.ARCH, arch.family)
        assertTrue(arch.payloadComplete)
    }

    @Test fun identifiesOpenSuseInstallerSignatures() {
        val profile = LinuxIsoCompatibilityCatalog.inspect(listOf(
            "boot/x86_64/loader/linux", "boot/x86_64/loader/initrd",
            "boot/x86_64/loader/entries", "EFI/BOOT/BOOTX64.EFI"
        ))
        assertEquals(LinuxIsoCompatibilityCatalog.Family.OPENSUSE, profile.family)
        assertTrue(profile.payloadComplete)
        assertTrue(profile.x64EfiLoaderFound)
        assertTrue(profile.bootConfigurationFound)
    }

    @Test fun identifiesSystemRescuePayload() {
        val profile = LinuxIsoCompatibilityCatalog.inspect(listOf(
            "sysresccd/boot/x86_64/vmlinuz",
            "sysresccd/boot/x86_64/sysresccd.img",
            "sysresccd/x86_64/airootfs.sfs",
            "EFI/BOOT/BOOTX64.EFI"
        ))
        assertEquals(LinuxIsoCompatibilityCatalog.Family.SYSTEM_RESCUE, profile.family)
        assertTrue(profile.payloadComplete)
    }

    @Test fun distinguishesArm64UefiAndLegacyBiosEvidence() {
        val arm64 = LinuxIsoCompatibilityCatalog.inspect(listOf("EFI/BOOT/BOOTAA64.EFI"))
        val bios = LinuxIsoCompatibilityCatalog.inspect(listOf("isolinux/isolinux.bin"))
        assertTrue(arm64.arm64EfiLoaderFound)
        assertFalse(arm64.x64EfiLoaderFound)
        assertTrue(arm64.supportedBootEvidence.contains("UEFI ARM64 loader"))
        assertTrue(bios.legacyBiosLoaderFound)
        assertFalse(bios.payloadComplete)
    }

    @Test fun unknownAndPartialLayoutsAreNotPromotedToComplete() {
        val unknown = LinuxIsoCompatibilityCatalog.inspect(listOf("isolinux/isolinux.bin"))
        val partial = LinuxIsoCompatibilityCatalog.inspect(listOf("casper/vmlinuz"))
        assertEquals(LinuxIsoCompatibilityCatalog.Family.GENERIC, unknown.family)
        assertFalse(unknown.payloadComplete)
        assertEquals(LinuxIsoCompatibilityCatalog.Family.UBUNTU, partial.family)
        assertFalse(partial.payloadComplete)
    }

    @Test fun normalizesSlashesAndRejectsTraversalPaths() {
        val profile = LinuxIsoCompatibilityCatalog.inspect(listOf(
            "\\EFI\\BOOT\\BOOTX64.EFI", "../casper/vmlinuz",
            "casper/initrd", "casper/filesystem.squashfs"
        ))
        assertFalse(profile.x64EfiLoaderFound)
        assertFalse(profile.kernelFound)
        assertFalse(profile.payloadComplete)
    }
}

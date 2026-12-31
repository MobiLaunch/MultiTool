package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test

class LinuxEfiBootChainAuditorTest {
    @Test fun inventoriesEfiGrubAndShimAssetsWithoutClaimingRuntimeClosure() {
        val files = listOf(
            "EFI/BOOT/BOOTX64.EFI",
            "EFI/BOOT/grubx64.efi",
            "EFI/ubuntu/shimx64.efi",
            "EFI/ubuntu/mmx64.efi",
            "boot/grub/grub.cfg",
            "boot/grub/grubenv",
            "boot/grub/x86_64-efi/normal.mod",
            "boot/grub/x86_64-efi/linux.mod",
            "boot/grub/fonts/unicode.pf2",
            "boot/grub/locale/en.mo"
        ).map { LinuxFileCopyPlanner.SourceFile(it, 128L) }

        val result = LinuxEfiBootChainAuditor.inspect(files)
        assertTrue(result is LinuxEfiBootChainAuditor.Result.Inspected)
        val inventory = (result as LinuxEfiBootChainAuditor.Result.Inspected).inventory
        assertEquals("EFI/BOOT/BOOTX64.EFI", inventory.fallbackLoader)
        assertEquals(4, inventory.efiExecutables.size)
        assertEquals(2, inventory.shimLoaders.size)
        assertEquals(listOf("boot/grub/grub.cfg"), inventory.grubConfigurations)
        assertEquals(2, inventory.grubModules.size)
        assertEquals(1, inventory.grubEnvironmentFiles.size)
        assertEquals(1, inventory.fonts.size)
        assertEquals(1, inventory.localeAssets.size)
        assertTrue(inventory.unresolvedRuntimeDependencies)
    }

    @Test fun rejectsMissingX64FallbackLoader() {
        val result = LinuxEfiBootChainAuditor.inspect(
            listOf(LinuxFileCopyPlanner.SourceFile("EFI/ubuntu/grubx64.efi", 128L))
        )
        assertTrue(result is LinuxEfiBootChainAuditor.Result.Rejected)
    }
}

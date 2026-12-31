package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test

class LinuxGrubDependencyAuditorTest {
    private fun file(path: String) = LinuxFileCopyPlanner.SourceFile(path, 64L)

    @Test fun resolvesLiteralConfigIncludesModulesAndAssetsRecursively() {
        val files = listOf(
            file("boot/grub/grub.cfg"),
            file("boot/grub/extra.cfg"),
            file("boot/grub/x86_64-efi/normal.mod"),
            file("boot/grub/x86_64-efi/part_gpt.mod"),
            file("boot/grub/fonts/unicode.pf2"),
            file("EFI/BOOT/BOOTX64.EFI")
        )
        val result = LinuxGrubDependencyAuditor.inspect(
            files,
            mapOf(
                "boot/grub/grub.cfg" to "insmod part_gpt\nsource /boot/grub/extra.cfg",
                "boot/grub/extra.cfg" to "insmod normal\nloadfont /boot/grub/fonts/unicode.pf2"
            )
        )
        assertTrue(result.toString(), result is LinuxGrubDependencyAuditor.Result.Inspected)
        val inventory = (result as LinuxGrubDependencyAuditor.Result.Inspected).inventory
        assertEquals(2, inventory.configurationFiles.size)
        assertEquals(2, inventory.moduleFiles.size)
        assertEquals(listOf("boot/grub/fonts/unicode.pf2"), inventory.referencedAssets)
    }

    @Test fun rejectsMissingModuleAndDynamicConfigPath() {
        val files = listOf(file("boot/grub/grub.cfg"))
        val missing = LinuxGrubDependencyAuditor.inspect(files, mapOf("boot/grub/grub.cfg" to "insmod part_gpt"))
        assertTrue(missing is LinuxGrubDependencyAuditor.Result.Rejected)
        val dynamic = LinuxGrubDependencyAuditor.inspect(files, mapOf("boot/grub/grub.cfg" to "source /boot/grub/\$variant.cfg"))
        assertTrue(dynamic is LinuxGrubDependencyAuditor.Result.Rejected)
    }

    @Test fun rejectsWhenConfigurationCandidateScanWasTruncated() {
        val result = LinuxGrubDependencyAuditor.inspect(
            listOf(file("boot/grub/grub.cfg")),
            mapOf("boot/grub/grub.cfg" to "set timeout=5"),
            configurationScanTruncated = true
        )
        assertTrue(result is LinuxGrubDependencyAuditor.Result.Rejected)
        assertTrue((result as LinuxGrubDependencyAuditor.Result.Rejected).reason.contains("bounded audit"))
    }

    @Test fun rejectsMissingReferencedAsset() {
        val result = LinuxGrubDependencyAuditor.inspect(
            listOf(file("boot/grub/grub.cfg")),
            mapOf("boot/grub/grub.cfg" to "loadfont /boot/grub/fonts/missing.pf2")
        )
        assertTrue(result is LinuxGrubDependencyAuditor.Result.Rejected)
    }
}

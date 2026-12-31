package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test

class LinuxEfiBootChainAuditorTest {
    private fun pe32Plus(machine: Int = 0x8664, withCertificate: Boolean = true): ByteArray {
        val bytes = ByteArray(512)
        fun put16(offset: Int, value: Int) {
            bytes[offset] = value.toByte()
            bytes[offset + 1] = (value ushr 8).toByte()
        }
        fun put32(offset: Int, value: Long) {
            repeat(4) { bytes[offset + it] = (value ushr (8 * it)).toByte() }
        }
        bytes[0] = 'M'.code.toByte()
        bytes[1] = 'Z'.code.toByte()
        put32(0x3c, 0x80)
        put32(0x80, 0x00004550L)
        put16(0x84, machine)
        put16(0x80 + 20, 240)
        put16(0x80 + 24, 0x20b)
        put32(0x80 + 24 + 108, 16)
        if (withCertificate) {
            put32(0x80 + 24 + 112 + 4 * 8, 0x180)
            put32(0x80 + 24 + 112 + 4 * 8 + 4, 0x40)
        }
        return bytes
    }

    @Test fun inventoriesEfiGrubAndShimAssetsWithoutClaimingRuntimeClosure() {
        val files = listOf(
            "EFI/BOOT/BOOTX64.EFI", "EFI/BOOT/grubx64.efi",
            "EFI/ubuntu/shimx64.efi", "EFI/ubuntu/mmx64.efi",
            "boot/grub/grub.cfg", "boot/grub/grubenv",
            "boot/grub/x86_64-efi/normal.mod", "boot/grub/x86_64-efi/linux.mod",
            "boot/grub/fonts/unicode.pf2", "boot/grub/locale/en.mo"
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

    @Test fun inventoriesCertificateTableAndArchitectureSeparatelyFromTrust() {
        val files = listOf(
            LinuxFileCopyPlanner.SourceFile("EFI/BOOT/BOOTX64.EFI", 512L),
            LinuxFileCopyPlanner.SourceFile("EFI/ubuntu/shimx64.efi", 512L)
        )
        val result = LinuxEfiBootChainAuditor.inspect(files, mapOf(
            "EFI/BOOT/BOOTX64.EFI" to LinuxEfiPeCoffInspector.inspect(pe32Plus(), 512L),
            "EFI/ubuntu/shimx64.efi" to LinuxEfiPeCoffInspector.inspect(pe32Plus(0xaa64, false), 512L)
        ))
        assertTrue(result is LinuxEfiBootChainAuditor.Result.Inspected)
        val inventory = (result as LinuxEfiBootChainAuditor.Result.Inspected).inventory
        assertEquals(listOf("EFI/BOOT/BOOTX64.EFI"), inventory.authenticodeCertificateTables)
        assertEquals(listOf("EFI/ubuntu/shimx64.efi"), inventory.unsignedEfiExecutables)
        assertEquals(listOf("EFI/ubuntu/shimx64.efi (ARM64)"), inventory.nonX64EfiExecutables)
        assertTrue(inventory.unresolvedRuntimeDependencies)
    }

    @Test fun rejectsMissingX64FallbackLoader() {
        val result = LinuxEfiBootChainAuditor.inspect(
            listOf(LinuxFileCopyPlanner.SourceFile("EFI/ubuntu/grubx64.efi", 128L))
        )
        assertTrue(result is LinuxEfiBootChainAuditor.Result.Rejected)
    }
}

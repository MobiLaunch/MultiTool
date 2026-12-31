package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test

class LinuxInstallerWorkflowTest {
    private val files = listOf(
        LinuxFileCopyPlanner.SourceFile("EFI/BOOT/BOOTX64.EFI", 1024L),
        LinuxFileCopyPlanner.SourceFile("boot/grub/grub.cfg", 512L),
        LinuxFileCopyPlanner.SourceFile("casper/vmlinuz", 2048L),
        LinuxFileCopyPlanner.SourceFile("casper/initrd", 2048L),
        LinuxFileCopyPlanner.SourceFile("casper/filesystem.squashfs", 4096L)
    )

    private val ubuntu = LinuxIsoCompatibilityCatalog.inspect(listOf(
        "EFI/BOOT/BOOTX64.EFI", "boot/grub/grub.cfg",
        "casper/vmlinuz", "casper/initrd", "casper/filesystem.squashfs"
    ))

    @Test fun permitsOnlyCompleteX64UefiEvidenceAndFittingManifest() {
        val result = LinuxInstallerWorkflow.evaluate(
            ubuntu, files, 16L * 1024L * 1024L,
            safetyReserveBytes = 0L
        )
        assertTrue("Unexpected result: $result", result is LinuxInstallerWorkflow.Readiness.Ready)
        val ready = result as LinuxInstallerWorkflow.Readiness.Ready
        assertTrue(ready.summary.contains("Ubuntu-family"))
        assertTrue(ready.summary.contains("bootloader/configuration reproduction"))
    }

    @Test fun blocksLegacyBiosAndArm64UntilDedicatedBootPathsExist() {
        val bios = LinuxInstallerWorkflow.evaluate(
            ubuntu, files, 16L * 1024L * 1024L,
            LinuxInstallerWorkflow.Selection(firmware = LinuxInstallerWorkflow.Firmware.LEGACY_BIOS)
        )
        val arm = LinuxInstallerWorkflow.evaluate(
            ubuntu, files, 16L * 1024L * 1024L,
            LinuxInstallerWorkflow.Selection(architecture = LinuxInstallerWorkflow.Architecture.ARM64)
        )
        assertTrue(bios is LinuxInstallerWorkflow.Readiness.Blocked)
        assertTrue(arm is LinuxInstallerWorkflow.Readiness.Blocked)
    }

    @Test fun blocksMissingLoaderConfigAndPartialPayload() {
        val noLoader = LinuxIsoCompatibilityCatalog.inspect(listOf(
            "boot/grub/grub.cfg", "casper/vmlinuz", "casper/initrd"
        ))
        val noConfig = LinuxIsoCompatibilityCatalog.inspect(listOf(
            "EFI/BOOT/BOOTX64.EFI", "casper/vmlinuz", "casper/initrd"
        ))
        val partial = LinuxIsoCompatibilityCatalog.inspect(listOf(
            "EFI/BOOT/BOOTX64.EFI", "boot/grub/grub.cfg", "casper/vmlinuz"
        ))
        for (profile in listOf(noLoader, noConfig, partial)) {
            assertTrue(
                LinuxInstallerWorkflow.evaluate(profile, files, 16L * 1024L * 1024L)
                    is LinuxInstallerWorkflow.Readiness.Blocked
            )
        }
    }

    @Test fun blocksGenericLayoutAndMissingManifestLoader() {
        val generic = LinuxIsoCompatibilityCatalog.inspect(listOf(
            "EFI/BOOT/BOOTX64.EFI", "boot/grub/grub.cfg", "vmlinuz", "initrd"
        ))
        val missingFromManifest = files.filterNot { it.path.equals("EFI/BOOT/BOOTX64.EFI", true) }
        assertTrue(
            LinuxInstallerWorkflow.evaluate(generic, files, 16L * 1024L * 1024L)
                is LinuxInstallerWorkflow.Readiness.Blocked
        )
        assertTrue(
            LinuxInstallerWorkflow.evaluate(ubuntu, missingFromManifest, 16L * 1024L * 1024L)
                is LinuxInstallerWorkflow.Readiness.Blocked
        )
    }
}

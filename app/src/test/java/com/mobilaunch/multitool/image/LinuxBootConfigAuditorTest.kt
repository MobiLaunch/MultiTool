package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test

class LinuxBootConfigAuditorTest {
    private val files = listOf(
        LinuxFileCopyPlanner.SourceFile("casper/vmlinuz", 2048L),
        LinuxFileCopyPlanner.SourceFile("casper/initrd", 1024L),
        LinuxFileCopyPlanner.SourceFile("casper/filesystem.squashfs", 4096L)
    )

    @Test fun acceptsLiteralKernelAndInitrdReferencesWithCommentsAndArguments() {
        val result = LinuxBootConfigAuditor.audit(
            """
            # installer entry
            menuentry "Install" {
                linux /casper/vmlinuz boot=casper quiet # kernel arguments
                initrd "/casper/initrd"
            }
            """.trimIndent(),
            files
        )
        assertTrue(result is LinuxBootConfigAuditor.Result.Valid)
        val audit = (result as LinuxBootConfigAuditor.Result.Valid).audit
        assertEquals(listOf("casper/vmlinuz"), audit.kernelPaths)
        assertEquals(listOf("casper/initrd"), audit.initrdPaths)
    }

    @Test fun rejectsMissingFilesDynamicPathsAndMissingCommands() {
        assertTrue(LinuxBootConfigAuditor.audit(
            "linux /casper/not-present\ninitrd /casper/initrd", files
        ) is LinuxBootConfigAuditor.Result.Rejected)
        assertTrue(LinuxBootConfigAuditor.audit(
            "linux (\$root)/casper/vmlinuz\ninitrd /casper/initrd", files
        ) is LinuxBootConfigAuditor.Result.Rejected)
        assertTrue(LinuxBootConfigAuditor.audit(
            "search --file /casper/vmlinuz", files
        ) is LinuxBootConfigAuditor.Result.Rejected)
    }
    @Test fun rejectsIndirectBootDependenciesThatCannotBeResolvedStatically() {
        val configs = listOf(
            "search --no-floppy --set=root --file /casper/vmlinuz",
            "set root=(hd0,gpt1)",
            "set prefix=(\$root)/boot/grub",
            "insmod part_gpt",
            "source /boot/grub/custom.cfg",
            "configfile /boot/grub/other.cfg",
            "loopback loop /images/rootfs.img"
        )
        for (config in configs) {
            val result = LinuxBootConfigAuditor.audit(
                config + "\\nlinux /casper/vmlinuz boot=casper\\ninitrd /casper/initrd",
                files
            )
            assertTrue("Expected conservative rejection for: $config; got $result",
                result is LinuxBootConfigAuditor.Result.Rejected)
        }
    }

}

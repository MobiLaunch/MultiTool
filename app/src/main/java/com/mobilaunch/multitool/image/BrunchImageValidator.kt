package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Recognizes the partition layout emitted by the Brunch image builder.
 *
 * Classification is deliberately stricter than generic GPT validation: it requires
 * the EFI system partition, ChromeOS KERN/ROOT A/B/C slot pairs, and STATE partition.
 */
object BrunchImageValidator {
    private const val EFI_SYSTEM = "c12a7328-f81f-11d2-ba4b-00a0c93ec93b"
    private const val CHROMEOS_KERNEL = "fe3a2a5d-4f32-41a7-b725-accc3285a309"
    private const val CHROMEOS_ROOT = "3cb8e202-3b7e-47dd-8a3c-7ff2a13cfcec"
    private const val LINUX_FILESYSTEM = "0fc63daf-8483-4772-8e79-3d69d8477de4"

    fun classify(report: DiskImageInspector.Report): DiskImageInspector.Report {
        if (!report.valid || report.format != "GPT" ||
            !report.summary.contains("backup GPT", ignoreCase = true) ||
            report.warnings.any { it.contains("Protective MBR", ignoreCase = true) }) {
            return report
        }
        val byName = report.partitions.associateBy { it.name.trim().uppercase(Locale.ROOT) }
        val efi = byName["EFI-SYSTEM"]
        val state = byName["STATE"]
        val hasEfi = efi?.typeGuid.equals(EFI_SYSTEM, ignoreCase = true)
        val hasState = state?.typeGuid.equals(LINUX_FILESYSTEM, ignoreCase = true)
        val completeSlots = listOf("A", "B", "C").all { slot ->
            val kernel = byName["KERN-$slot"]
            val root = byName["ROOT-$slot"]
            kernel?.typeGuid.equals(CHROMEOS_KERNEL, ignoreCase = true) &&
                root?.typeGuid.equals(CHROMEOS_ROOT, ignoreCase = true)
        }
        if (!hasEfi || !hasState || !completeSlots) return report

        return report.copy(
            format = "Brunch disk image",
            summary = "Validated Brunch GPT layout · EFI-SYSTEM, ChromeOS KERN/ROOT A/B/C, and STATE · raw USB flash compatible.",
            rawUsbCompatible = true
        )
    }
}

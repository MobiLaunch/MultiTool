package com.mobilaunch.multitool.image

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Test

class WindowsInstallerWorkflowTest {
    @Test fun defaultProfileUsesSupportedWindowsUefiFat32Path() {
        val result = WindowsInstallerWorkflow.evaluate(WindowsInstallerWorkflow.Selection())
        assertTrue(result is WindowsInstallerWorkflow.Readiness.Ready)
        assertTrue((result as WindowsInstallerWorkflow.Readiness.Ready).summary.contains("Windows 11 x64"))
    }

    @Test fun windows10CanUseSameValidatedMediaPipeline() {
        val result = WindowsInstallerWorkflow.evaluate(
            WindowsInstallerWorkflow.Selection(release = WindowsInstallerWorkflow.Release.WINDOWS_10)
        )
        assertTrue(result is WindowsInstallerWorkflow.Readiness.Ready)
        assertTrue((result as WindowsInstallerWorkflow.Readiness.Ready).summary.contains("Windows 10 x64"))
    }

    @Test fun arm64IsBlockedUntilItsMediaPathIsValidated() {
        val result = WindowsInstallerWorkflow.evaluate(
            WindowsInstallerWorkflow.Selection(architecture = WindowsInstallerWorkflow.Architecture.ARM64)
        )
        assertTrue(result is WindowsInstallerWorkflow.Readiness.Blocked)
        assertTrue((result as WindowsInstallerWorkflow.Readiness.Blocked).reason.contains("ARM64"))
    }

    @Test fun legacyBiosIsBlockedInsteadOfSilentlyCreatingUefiMedia() {
        val result = WindowsInstallerWorkflow.evaluate(
            WindowsInstallerWorkflow.Selection(firmware = WindowsInstallerWorkflow.Firmware.LEGACY_BIOS)
        )
        assertTrue(result is WindowsInstallerWorkflow.Readiness.Blocked)
        assertTrue((result as WindowsInstallerWorkflow.Readiness.Blocked).reason.contains("Legacy BIOS"))
    }

    @Test fun ntfsIsBlockedUntilUefiBootStrategyExists() {
        val result = WindowsInstallerWorkflow.evaluate(
            WindowsInstallerWorkflow.Selection(fileSystem = WindowsInstallerWorkflow.FileSystem.NTFS)
        )
        assertTrue(result is WindowsInstallerWorkflow.Readiness.Blocked)
        assertTrue((result as WindowsInstallerWorkflow.Readiness.Blocked).reason.contains("NTFS"))
    }
}

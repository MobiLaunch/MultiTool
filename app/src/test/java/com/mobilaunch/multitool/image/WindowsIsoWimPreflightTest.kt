package com.mobilaunch.multitool.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowsIsoWimPreflightTest {
    private fun detection(vararg architectures: String) =
        WindowsWimArchitectureDetector.parseNativeOutput(
            architectures.size.toString() + "|" + architectures.joinToString("|")
        )

    @Test fun acceptsOnlyX64BootAndInstallImages() {
        val result = WindowsIsoWimPreflight.validate(detection("9"), detection("9", "9"), "SOURCES/INSTALL.WIM")
        assertTrue(result is WindowsIsoWimPreflight.Result.Ready)
    }

    @Test fun blocksArm64BootImage() {
        val result = WindowsIsoWimPreflight.validate(detection("12"), detection("9"), "SOURCES/INSTALL.WIM")
        assertTrue(result is WindowsIsoWimPreflight.Result.Rejected)
        assertTrue((result as WindowsIsoWimPreflight.Result.Rejected).reason.contains("boot.wim"))
    }

    @Test fun blocksArm64OrMixedInstallImages() {
        val arm = WindowsIsoWimPreflight.validate(detection("9"), detection("12"), "SOURCES/INSTALL.WIM")
        val mixed = WindowsIsoWimPreflight.validate(detection("9"), detection("9", "12"), "SOURCES/INSTALL.ESD")
        assertTrue(arm is WindowsIsoWimPreflight.Result.Rejected)
        assertTrue(mixed is WindowsIsoWimPreflight.Result.Rejected)
    }

    @Test fun blocksMissingMetadataAndUnknownPayloadPath() {
        assertTrue(WindowsIsoWimPreflight.validate(null, detection("9"), "SOURCES/INSTALL.WIM")
            is WindowsIsoWimPreflight.Result.Rejected)
        assertTrue(WindowsIsoWimPreflight.validate(detection("9"), detection("9"), "SOURCES/OTHER.WIM")
            is WindowsIsoWimPreflight.Result.Rejected)
    }

    @Test fun acceptsX64EsdPayload() {
        val result = WindowsIsoWimPreflight.validate(detection("9"), detection("9"), "SOURCES/INSTALL.ESD")
        assertTrue(result is WindowsIsoWimPreflight.Result.Ready)
        assertEquals("SOURCES/INSTALL.ESD", (result as WindowsIsoWimPreflight.Result.Ready).verified.installPayloadPath)
    }
}

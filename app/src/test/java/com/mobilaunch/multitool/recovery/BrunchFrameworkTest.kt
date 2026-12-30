package com.mobilaunch.multitool.recovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrunchFrameworkTest {
    @Test fun mapsPublishedProcessorFamiliesToRecoveryBoards() {
        assertEquals("jinlon", BrunchHardwareProfile.all[0].recoveryBoard)
        assertEquals("voxel", BrunchHardwareProfile.all[1].recoveryBoard)
        assertEquals("kanix", BrunchHardwareProfile.all[2].recoveryBoard)
        assertEquals("gumboz", BrunchHardwareProfile.all[3].recoveryBoard)
    }

    @Test fun onlyAcceptsOfficialBrunchReleaseUrls() {
        assertTrue(BrunchFramework.isTrustedReleaseUrl("https://github.com/sebanc/brunch/releases/download/r1/brunch_r1.tar.gz"))
        assertFalse(BrunchFramework.isTrustedReleaseUrl("http://github.com/sebanc/brunch/releases/download/r1/brunch_r1.tar.gz"))
        assertFalse(BrunchFramework.isTrustedReleaseUrl("https://github.com.evil.example/sebanc/brunch/releases/download/r1/a.tar.gz"))
        assertFalse(BrunchFramework.isTrustedReleaseUrl("https://evil.example/sebanc/brunch/releases/download/r1/a.tar.gz"))
        assertFalse(BrunchFramework.isTrustedReleaseUrl("https://github.com/other/repo/releases/download/r1/a.tar.gz"))
    }
}

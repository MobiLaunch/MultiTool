package com.mobilaunch.multitool.recovery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChromeOsRecoveryCatalogTest {
    @Test fun acceptsOnlyExactGoogleHttpsHost() {
        assertTrue(ChromeOsRecoveryCatalog.isAllowedDownloadUrl("https://dl.google.com/path/image.zip"))
    }

    @Test fun rejectsHttpAndLookalikeHosts() {
        assertFalse(ChromeOsRecoveryCatalog.isAllowedDownloadUrl("http://dl.google.com/image.zip"))
        assertFalse(ChromeOsRecoveryCatalog.isAllowedDownloadUrl("https://dl.google.com.evil.example/image.zip"))
        assertFalse(ChromeOsRecoveryCatalog.isAllowedDownloadUrl("https://evil.example/dl.google.com/image.zip"))
    }

    @Test fun rejectsCredentialsInUrl() {
        assertFalse(ChromeOsRecoveryCatalog.isAllowedDownloadUrl("https://user:pass@dl.google.com/image.zip"))
    }
}

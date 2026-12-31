package com.mobilaunch.multitool.recovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

class ChromeOsRecoveryCatalogTest {
    private fun catalogBytes(name: String = "Test Chromebook"): ByteArray = """
        [{
          "name":"$name",
          "model":"Test Model",
          "manufacturer":"Test Maker",
          "version":"123.0.0",
          "channel":"stable-channel",
          "boardname":"test-board",
          "file":"test-recovery.bin",
          "url":"https://dl.google.com/dl/edgedl/chromeos/recovery/test.zip",
          "zipfilesize":123,
          "filesize":100,
          "sha1":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        }]
    """.trimIndent().toByteArray(Charsets.UTF_8)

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

    @Test fun freshCatalogCacheAvoidsNetworkRequest() {
        val directory = Files.createTempDirectory("chromeos-catalog-cache").toFile()
        try {
            val first = ChromeOsRecoveryCatalog.fetchCached(directory, flex = false, nowEpochMs = 100_000L) {
                catalogBytes()
            }
            var networkRequested = false
            val second = ChromeOsRecoveryCatalog.fetchCached(directory, flex = false, nowEpochMs = 110_000L) {
                networkRequested = true
                throw IOException("network should not be used")
            }
            assertFalse(first.fromCache)
            assertTrue(second.fromCache)
            assertFalse(second.stale)
            assertFalse(networkRequested)
            assertEquals("Test Chromebook", second.images.single().name)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun failedRefreshFallsBackToValidatedStaleCatalog() {
        val directory = Files.createTempDirectory("chromeos-catalog-offline").toFile()
        try {
            ChromeOsRecoveryCatalog.fetchCached(directory, flex = false, nowEpochMs = 100_000L) {
                catalogBytes()
            }
            val stale = ChromeOsRecoveryCatalog.fetchCached(
                directory, flex = false, forceRefresh = true, nowEpochMs = 200_000L
            ) { throw IOException("offline") }

            assertTrue(stale.fromCache)
            assertTrue(stale.stale)
            assertEquals("offline", stale.refreshError)
            assertEquals("Test Chromebook", stale.images.single().name)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun successfulRefreshReplacesCachedCatalog() {
        val directory = Files.createTempDirectory("chromeos-catalog-refresh").toFile()
        try {
            ChromeOsRecoveryCatalog.fetchCached(directory, flex = true, nowEpochMs = 100_000L) {
                catalogBytes("Old Flex Image")
            }
            val refreshed = ChromeOsRecoveryCatalog.fetchCached(
                directory, flex = true, forceRefresh = true, nowEpochMs = 200_000L
            ) { catalogBytes("New Flex Image") }

            assertFalse(refreshed.fromCache)
            assertFalse(refreshed.stale)
            assertEquals("New Flex Image", refreshed.images.single().name)
            val cached = ChromeOsRecoveryCatalog.fetchCached(directory, flex = true, nowEpochMs = 210_000L) {
                throw IOException("fresh cache should be used")
            }
            assertEquals("New Flex Image", cached.images.single().name)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun boardMatchRequiresExactKnownCodename() {
        assertEquals(ChromeOsBoardMatch.MATCH, assessChromeOsBoardMatch("  coral ", "CORAL"))
        assertEquals(ChromeOsBoardMatch.MISMATCH, assessChromeOsBoardMatch("coral", "octopus"))
        assertEquals(ChromeOsBoardMatch.UNKNOWN, assessChromeOsBoardMatch("", "coral"))
        assertEquals(ChromeOsBoardMatch.UNKNOWN, assessChromeOsBoardMatch("coral", " "))
    }
}

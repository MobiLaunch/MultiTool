package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest

class LinuxSourceFileVerifierTest {
    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    @Test fun fingerprintsEveryFileAndAcceptsMatchingExpectedDigest() {
        val bytes = "linux kernel payload".toByteArray()
        val manifest = listOf(LinuxFileCopyPlanner.SourceFile("casper/vmlinuz", bytes.size.toLong()))
        val result = LinuxSourceFileVerifier.verify(
            manifest,
            { ByteArrayInputStream(bytes) },
            mapOf("CASPER/VMLINUZ" to sha(bytes))
        )
        assertTrue("Unexpected result: $result", result is LinuxSourceFileVerifier.Result.Verified)
        val fingerprint = (result as LinuxSourceFileVerifier.Result.Verified).files.single()
        assertEquals(bytes.size.toLong(), fingerprint.sizeBytes)
        assertEquals(sha(bytes), fingerprint.sha256)
    }

    @Test fun rejectsChangedExpectedDigestAndWrongStreamSize() {
        val bytes = byteArrayOf(1, 2, 3)
        val manifest = listOf(LinuxFileCopyPlanner.SourceFile("boot/initrd", 3L))
        assertTrue(LinuxSourceFileVerifier.verify(
            manifest, { ByteArrayInputStream(bytes) }, mapOf("boot/initrd" to "0".repeat(64))
        ) is LinuxSourceFileVerifier.Result.Rejected)
        assertTrue(LinuxSourceFileVerifier.verify(
            manifest, { ByteArrayInputStream(byteArrayOf(1, 2)) }
        ) is LinuxSourceFileVerifier.Result.Rejected)
        assertTrue(LinuxSourceFileVerifier.verify(
            manifest, { ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) }
        ) is LinuxSourceFileVerifier.Result.Rejected)
    }

    @Test fun rejectsUnsafeDuplicateAndUnlistedChecksumPaths() {
        val manifest = listOf(
            LinuxFileCopyPlanner.SourceFile("boot/initrd", 1L),
            LinuxFileCopyPlanner.SourceFile("BOOT/INITRD", 1L)
        )
        assertTrue(LinuxSourceFileVerifier.verify(manifest, { ByteArrayInputStream(byteArrayOf(1)) })
            is LinuxSourceFileVerifier.Result.Rejected)
        assertTrue(LinuxSourceFileVerifier.verify(
            listOf(LinuxFileCopyPlanner.SourceFile("boot/initrd", 1L)),
            { ByteArrayInputStream(byteArrayOf(1)) },
            mapOf("../outside" to "0".repeat(64))
        ) is LinuxSourceFileVerifier.Result.Rejected)
        assertTrue(LinuxSourceFileVerifier.verify(
            listOf(LinuxFileCopyPlanner.SourceFile("boot/initrd", 1L)),
            { ByteArrayInputStream(byteArrayOf(1)) },
            mapOf("other/file" to "0".repeat(64))
        ) is LinuxSourceFileVerifier.Result.Rejected)
    }

    @Test fun rejectsMalformedExpectedDigest() {
        val result = LinuxSourceFileVerifier.verify(
            listOf(LinuxFileCopyPlanner.SourceFile("boot/initrd", 1L)),
            { ByteArrayInputStream(byteArrayOf(1)) },
            mapOf("boot/initrd" to "not-a-sha256")
        )
        assertTrue(result is LinuxSourceFileVerifier.Result.Rejected)
    }
}

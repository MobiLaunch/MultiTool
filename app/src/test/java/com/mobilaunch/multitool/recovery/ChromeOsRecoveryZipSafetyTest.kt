package com.mobilaunch.multitool.recovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ChromeOsRecoveryZipSafetyTest {
    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun image(bytes: ByteArray, name: String = "recovery.bin", sha1: String = digest(bytes)) =
        ChromeOsRecoveryImage(
            name = "Test", model = "Test", manufacturer = "Test", version = "1",
            channel = "stable", board = "test", fileName = name,
            downloadUrl = "https://dl.google.com/recovery.zip",
            zipSize = 1L, imageSize = bytes.size.toLong(), sha1 = sha1
        )

    private fun zip(directory: File, entries: List<Pair<String, ByteArray>>): File {
        val archive = File.createTempFile("recovery-test-", ".zip", directory)
        ZipOutputStream(FileOutputStream(archive)).use { output ->
            entries.forEach { (name, bytes) ->
                output.putNextEntry(ZipEntry(name))
                output.write(bytes)
                output.closeEntry()
            }
        }
        return archive
    }

    @Test fun extractsExactRootCatalogEntryAndReturnsUniqueFile() {
        val directory = Files.createTempDirectory("recovery-zip-safe").toFile()
        val payload = "verified recovery image".toByteArray()
        val archive = zip(directory, listOf("recovery.bin" to payload))
        try {
            val first = ChromeOsRecoveryCatalog.extractAndVerifyArchive(archive, image(payload), directory)
            val second = ChromeOsRecoveryCatalog.extractAndVerifyArchive(archive, image(payload), directory)
            assertTrue(first.isFile)
            assertEquals(payload.toList(), first.readBytes().toList())
            assertNotEquals(first.absolutePath, second.absolutePath)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun rejectsNestedEntryThatOnlySharesCatalogBasename() {
        val directory = kotlin.io.path.createTempDirectory("recovery-zip-nested").toFile()
        val payload = byteArrayOf(1, 2, 3)
        val archive = zip(directory, listOf("folder/recovery.bin" to payload))
        try {
            val failure = runCatching {
                ChromeOsRecoveryCatalog.extractAndVerifyArchive(archive, image(payload), directory)
            }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun rejectsWrongCatalogSizeAndDigest() {
        val directory = kotlin.io.path.createTempDirectory("recovery-zip-integrity").toFile()
        val payload = byteArrayOf(1, 2, 3, 4)
        val archive = zip(directory, listOf("recovery.bin" to payload))
        try {
            assertTrue(runCatching {
                ChromeOsRecoveryCatalog.extractAndVerifyArchive(
                    archive, image(payload).copy(imageSize = 3L), directory
                )
            }.isFailure)
            assertTrue(runCatching {
                ChromeOsRecoveryCatalog.extractAndVerifyArchive(
                    archive, image(payload, sha1 = "0".repeat(40)), directory
                )
            }.isFailure)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun rejectsPathTraversalInCatalogFilename() {
        val directory = kotlin.io.path.createTempDirectory("recovery-zip-traversal").toFile()
        val payload = byteArrayOf(1)
        val archive = zip(directory, listOf("recovery.bin" to payload))
        try {
            assertTrue(runCatching {
                ChromeOsRecoveryCatalog.extractAndVerifyArchive(
                    archive, image(payload, name = "../recovery.bin"), directory
                )
            }.isFailure)
        } finally {
            directory.deleteRecursively()
        }
    }
}

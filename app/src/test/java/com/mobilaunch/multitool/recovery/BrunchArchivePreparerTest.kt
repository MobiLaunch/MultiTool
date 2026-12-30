package com.mobilaunch.multitool.recovery
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPOutputStream

class BrunchArchivePreparerTest {
    @Test fun extractsOnlyTheFourRequiredFrameworkFiles() {
        val root = createTempDir(prefix = "brunch-test-")
        try {
            val script = "echo test".toByteArray()
            val archive = createArchive(root, listOf("chromeos-install.sh" to script, "efi_legacy.img" to ByteArray(128) { 1 }, "efi_secure.img" to ByteArray(128) { 2 }, "rootc.img" to ByteArray(1024) { 3 }, "unneeded.txt" to "ignored".toByteArray()))
            val prepared = BrunchArchivePreparer.prepare(archive, root, "r-test/stable")
            assertEquals(4, prepared.files.size)
            assertEquals(4, prepared.directory.listFiles()!!.size)
            assertTrue(prepared.files.getValue("chromeos-install.sh").canExecute())
            assertEquals(128L + 128L + 1024L + script.size, prepared.totalBytes)
            assertTrue(prepared.files.getValue("rootc.img").isFile)
        } finally { root.deleteRecursively() }
    }

    @Test fun rejectsPathTraversalAndIncompleteArchives() {
        val root = createTempDir(prefix = "brunch-invalid-")
        try {
            val traversal = createArchive(root, listOf("../escape.txt" to byteArrayOf(1)))
            assertThrows(IllegalStateException::class.java) { BrunchArchivePreparer.prepare(traversal, root, "r-test") }
            val incomplete = createArchive(root, listOf("chromeos-install.sh" to byteArrayOf(1)))
            assertThrows(IllegalStateException::class.java) { BrunchArchivePreparer.prepare(incomplete, root, "r-test") }
            assertFalse(File(root.parentFile, "escape.txt").exists())
        } finally { root.deleteRecursively() }
    }

    private fun createArchive(root: File, entries: List<Pair<String, ByteArray>>): File {
        val file = File(root, "framework.tar.gz")
        GZIPOutputStream(FileOutputStream(file)).use { gzip ->
            TarArchiveOutputStream(gzip).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                entries.forEach { (name, bytes) ->
                    val entry = TarArchiveEntry(name)
                    entry.size = bytes.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(bytes)
                    tar.closeArchiveEntry()
                }
                tar.finish()
            }
        }
        return file
    }
}

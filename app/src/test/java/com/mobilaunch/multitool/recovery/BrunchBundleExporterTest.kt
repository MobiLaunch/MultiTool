package com.mobilaunch.multitool.recovery

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

class BrunchBundleExporterTest {
    @Test fun exportsAllFrameworkFilesAndSha256Manifest() {
        val root = createTempDir(prefix = "brunch-export-")
        try {
            val names = listOf("chromeos-install.sh", "efi_legacy.img", "efi_secure.img", "rootc.img")
            names.forEachIndexed { index, name -> File(root, name).writeBytes(ByteArray(index + 3) { (index + 1).toByte() }) }
            val output = ByteArrayOutputStream(); val result = BrunchBundleExporter.writeZip(root, output)
            assertEquals(4, result.fileCount); assertEquals(names.sumOf { File(root, it).length() }, result.totalBytes)
            val entries = linkedMapOf<String, ByteArray>()
            ZipInputStream(output.toByteArray().inputStream()).use { zip -> while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes(); zip.closeEntry() } }
            assertEquals((names + "MANIFEST.txt").toSet(), entries.keys)
            names.forEach { name -> assertArrayEquals(File(root, name).readBytes(), entries.getValue(name)) }
            val manifest = entries.getValue("MANIFEST.txt").toString(Charsets.UTF_8)
            assertTrue(manifest.contains("Checksums: SHA-256")); names.forEach { name -> assertTrue(manifest.contains(name)) }
        } finally { root.deleteRecursively() }
    }
    @Test fun refusesMissingFrameworkFiles() {
        val root = createTempDir(prefix = "brunch-export-invalid-")
        try { File(root, "chromeos-install.sh").writeText("echo test"); assertThrows(IllegalArgumentException::class.java) { BrunchBundleExporter.writeZip(root, ByteArrayOutputStream()) } }
        finally { root.deleteRecursively() }
    }
}

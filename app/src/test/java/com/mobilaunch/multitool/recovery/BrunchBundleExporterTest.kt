package com.mobilaunch.multitool.recovery

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

class BrunchBundleExporterTest {
    @Test fun exportsFrameworkZipWithSha256Manifest() {
        val root = createTempDir(prefix = "brunch-export-")
        try { val names = listOf("chromeos-install.sh", "efi_legacy.img", "efi_secure.img", "rootc.img"); names.forEachIndexed { index, name -> File(root, name).writeBytes(ByteArray(index + 3) { (index + 1).toByte() }) }; val output = ByteArrayOutputStream(); val result = BrunchBundleExporter.writeZip(root, output); assertEquals(4, result.fileCount); val entries = readZip(output.toByteArray()); assertEquals((names + "SHA256SUMS").toSet(), entries.keys); names.forEach { name -> assertArrayEquals(File(root, name).readBytes(), entries.getValue(name)) }; assertTrue(entries.getValue("SHA256SUMS").toString(Charsets.UTF_8).contains("rootc.img")) } finally { root.deleteRecursively() }
    }
    @Test fun exportsLinuxBuildKitWithRecoveryAndSafeImageBuilder() {
        val root = createTempDir(prefix = "brunch-build-kit-")
        try { listOf("chromeos-install.sh", "efi_legacy.img", "efi_secure.img", "rootc.img").forEach { File(root, it).writeBytes(byteArrayOf(1, 2, 3, 4)) }; val recovery = "chromeos recovery fixture".toByteArray(); val output = ByteArrayOutputStream(); val result = BrunchBundleExporter.writeLinuxBuildKit(root, ByteArrayInputStream(recovery), output, "recovery.bin"); val entries = readZip(output.toByteArray()); assertEquals(8, result.fileCount); assertArrayEquals(recovery, entries.getValue("chromeos-recovery.bin")); val script = entries.getValue("build-brunch-image.sh").toString(Charsets.UTF_8); assertTrue(script.contains("This helper only creates an image file")); assertTrue(script.contains("sha256sum --check --strict")); assertTrue(entries.getValue("README-BUILD.txt").toString(Charsets.UTF_8).contains("20 GiB")); val sums = entries.getValue("SHA256SUMS").toString(Charsets.UTF_8); assertTrue(sums.contains("chromeos-recovery.bin")); assertTrue(sums.contains("rootc.img")) } finally { root.deleteRecursively() }
    }
    @Test fun rejectsEmptyRecovery() {
        val root = createTempDir(prefix = "brunch-empty-recovery-")
        try { listOf("chromeos-install.sh", "efi_legacy.img", "efi_secure.img", "rootc.img").forEach { File(root, it).writeBytes(byteArrayOf(1)) }; assertThrows(IllegalArgumentException::class.java) { BrunchBundleExporter.writeLinuxBuildKit(root, ByteArrayInputStream(byteArrayOf()), ByteArrayOutputStream(), "empty.bin") } } finally { root.deleteRecursively() }
    }
    private fun readZip(bytes: ByteArray): Map<String, ByteArray> { val entries = linkedMapOf<String, ByteArray>(); ZipInputStream(bytes.inputStream()).use { zip -> while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes(); zip.closeEntry() } }; return entries }
}

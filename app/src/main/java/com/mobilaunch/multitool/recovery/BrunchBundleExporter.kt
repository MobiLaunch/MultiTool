package com.mobilaunch.multitool.recovery

import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class BrunchBundleExportResult(val fileCount: Int, val totalBytes: Long)

object BrunchBundleExporter {
    private val requiredFiles = listOf("chromeos-install.sh", "efi_legacy.img", "efi_secure.img", "rootc.img")
    private val maximumSizes = mapOf("chromeos-install.sh" to 4L * 1024 * 1024, "efi_legacy.img" to 128L * 1024 * 1024, "efi_secure.img" to 128L * 1024 * 1024, "rootc.img" to 1536L * 1024 * 1024)
    fun writeZip(directory: File, output: OutputStream): BrunchBundleExportResult {
        require(directory.isDirectory) { "Prepared Brunch folder is missing." }
        val root = directory.canonicalFile
        val files = requiredFiles.map { name ->
            val file = File(directory, name)
            require(file.isFile && !java.nio.file.Files.isSymbolicLink(file.toPath())) { "Prepared framework is missing a regular $name file." }
            require(file.canonicalFile.parentFile == root) { "Invalid prepared file path for $name." }
            require(file.length() in 1..maximumSizes.getValue(name)) { "Invalid size for prepared file $name." }
            name to file
        }
        val total = files.sumOf { it.second.length() }
        val manifest = StringBuilder().append("MultiTool Brunch framework export\n").append("Files: ").append(files.size).append("\n").append("Total bytes: ").append(total).append("\n").append("Checksums: SHA-256\n\n")
        files.forEach { (name, file) -> manifest.append(sha256(file)).append("  ").append(name).append("  ").append(file.length()).append(" bytes\n") }
        ZipOutputStream(output).use { zip ->
            files.forEach { (name, file) ->
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().buffered().use { input -> val buffer = ByteArray(256 * 1024); while (true) { val count = input.read(buffer); if (count < 0) break; zip.write(buffer, 0, count) } }
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("MANIFEST.txt")); zip.write(manifest.toString().toByteArray(Charsets.UTF_8)); zip.closeEntry(); zip.finish()
        }
        return BrunchBundleExportResult(files.size, total)
    }
    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input -> val buffer = ByteArray(128 * 1024); while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) } }
        return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}

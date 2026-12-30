package com.mobilaunch.multitool.recovery
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream

data class PreparedBrunchFramework(val directory: File, val files: Map<String, File>, val totalBytes: Long)

object BrunchArchivePreparer {
    private val requiredFiles = linkedMapOf("chromeos-install.sh" to 4L * 1024 * 1024, "efi_legacy.img" to 128L * 1024 * 1024, "efi_secure.img" to 128L * 1024 * 1024, "rootc.img" to 1536L * 1024 * 1024)
    private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
    private const val MAX_ENTRIES = 20_000

    fun prepare(archive: File, outputDirectory: File, releaseTag: String): PreparedBrunchFramework {
        require(archive.isFile && archive.length() > 0) { "Verified Brunch archive is missing or empty." }
        val safeTag = releaseTag.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "release" }
        val destination = File(outputDirectory, "brunch_prepared_$safeTag")
        val staging = File(outputDirectory, ".brunch_preparing_$safeTag")
        check(!destination.exists()) { "This Brunch release has already been prepared in this storage location." }
        check(outputDirectory.usableSpace >= 128L * 1024 * 1024) { "Not enough free space to safely extract the Brunch framework." }
        deleteRecursively(staging)
        check(staging.mkdirs()) { "Could not create Brunch preparation folder." }
        val extracted = linkedMapOf<String, File>()
        var totalBytes = 0L
        var entries = 0
        try {
            TarArchiveInputStream(GZIPInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
                while (true) {
                    val entry = tar.nextTarEntry ?: break
                    entries++
                    check(entries <= MAX_ENTRIES) { "Brunch archive contains too many entries." }
                    val name = entry.name
                    if (name !in requiredFiles) { tar.closeEntry(); continue }
                    check(!extracted.containsKey(name)) { "Brunch archive contains a duplicate $name entry." }
                    check(entry.isFile && !entry.isSymbolicLink && !entry.isLink) { "Brunch archive contains a non-regular $name entry." }
                    check(entry.size > 0 && entry.size <= (requiredFiles[name] ?: 0L)) { "Brunch archive contains an invalid size for $name." }
                    check(totalBytes + entry.size <= MAX_TOTAL_BYTES) { "Brunch framework exceeds the extraction size limit." }
                    val target = File(staging, name)
                    FileOutputStream(target).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        var copied = 0L
                        while (true) {
                            val count = tar.read(buffer)
                            if (count < 0) break
                            copied += count
                            check(copied <= entry.size) { "Archive entry $name exceeded its declared size." }
                            output.write(buffer, 0, count)
                        }
                        check(copied == entry.size) { "Archive entry $name was truncated." }
                    }
                    totalBytes += entry.size
                    extracted[name] = target
                    tar.closeEntry()
                }
            }
            val missing = requiredFiles.keys - extracted.keys
            check(missing.isEmpty()) { "Brunch archive is incomplete. Missing: " + missing.joinToString() }
            check(extracted.getValue("chromeos-install.sh").setExecutable(true, false)) { "Could not mark the Brunch installer executable." }
            check(staging.renameTo(destination)) { "Could not finalize the prepared Brunch folder." }
            return PreparedBrunchFramework(destination, requiredFiles.keys.associateWith { File(destination, it) }, totalBytes)
        } catch (t: Throwable) {
            deleteRecursively(staging)
            throw t
        }
    }

    private fun deleteRecursively(file: File) {
        if (file.isDirectory) file.listFiles()?.forEach(::deleteRecursively)
        if (file.exists()) file.delete()
    }
}

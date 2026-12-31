package com.mobilaunch.multitool.recovery

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.Deflater
import java.util.zip.ZipOutputStream

data class BrunchBundleExportResult(val fileCount: Int, val totalBytes: Long)

object BrunchBundleExporter {
    private val requiredFiles = listOf("chromeos-install.sh", "efi_legacy.img", "efi_secure.img", "rootc.img")
    private val maximumSizes = mapOf("chromeos-install.sh" to 4L * 1024 * 1024, "efi_legacy.img" to 128L * 1024 * 1024, "efi_secure.img" to 128L * 1024 * 1024, "rootc.img" to 1536L * 1024 * 1024)
    private const val MAX_RECOVERY_BYTES = 12L * 1024 * 1024 * 1024
    fun writeZip(directory: File, output: OutputStream): BrunchBundleExportResult = writeArchive(directory, null, output, null)
    fun writeLinuxBuildKit(directory: File, recovery: InputStream, output: OutputStream, recoveryLabel: String): BrunchBundleExportResult { require(recoveryLabel.isNotBlank()) { "Recovery image name is missing." }; require(recoveryLabel.substringBefore("?").endsWith(".bin", ignoreCase = true)) { "Select an extracted ChromeOS recovery .bin image, not a ZIP or another disk image." }; return writeArchive(directory, recovery, output, recoveryLabel) }
    private fun writeArchive(directory: File, recovery: InputStream?, output: OutputStream, recoveryLabel: String?): BrunchBundleExportResult {
        require(directory.isDirectory) { "Prepared Brunch folder is missing." }
        val root = directory.canonicalFile
        val files = requiredFiles.map { name ->
            val file = File(directory, name)
            require(file.isFile && !java.nio.file.Files.isSymbolicLink(file.toPath())) { "Prepared framework is missing a regular $name file." }
            require(file.canonicalFile.parentFile == root) { "Invalid prepared file path for $name." }
            require(file.length() in 1..maximumSizes.getValue(name)) { "Invalid size for prepared file $name." }
            name to file
        }
        val frameworkBytes = files.sumOf { it.second.length() }
        val checksums = files.map { (name, file) -> sha256(file) + "  " + name }.toMutableList()
        var recoveryBytes = 0L
        ZipOutputStream(output).use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)
            files.forEach { (name, file) -> zip.putNextEntry(ZipEntry(name)); file.inputStream().buffered().use { input -> copyBounded(input, zip, maximumSizes.getValue(name)) }; zip.closeEntry() }
            if (recovery != null) {
                zip.putNextEntry(ZipEntry("chromeos-recovery.bin"))
                val digest = MessageDigest.getInstance("SHA-256"); val buffer = ByteArray(1024 * 1024)
                while (true) { val count = recovery.read(buffer); if (count < 0) break; recoveryBytes += count; require(recoveryBytes <= MAX_RECOVERY_BYTES) { "Recovery image exceeds the 12 GiB build-kit limit." }; digest.update(buffer, 0, count); zip.write(buffer, 0, count) }
                require(recoveryBytes > 0) { "Selected recovery image is empty." }
                checksums += digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) } + "  chromeos-recovery.bin"
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("build-brunch-image.sh")); zip.write(BUILD_SCRIPT.toByteArray(Charsets.UTF_8)); zip.closeEntry()
                zip.putNextEntry(ZipEntry("README-BUILD.txt")); zip.write(buildReadme(recoveryLabel ?: "selected recovery").toByteArray(Charsets.UTF_8)); zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("SHA256SUMS")); zip.write((checksums.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8)); zip.closeEntry(); zip.finish()
        }
        return BrunchBundleExportResult(files.size + if (recovery != null) 4 else 1, frameworkBytes + recoveryBytes)
    }
    private fun copyBounded(input: InputStream, output: OutputStream, maxBytes: Long) { val buffer = ByteArray(256 * 1024); var total = 0L; while (true) { val count = input.read(buffer); if (count < 0) break; total += count; require(total <= maxBytes) { "Framework file exceeds its allowed size." }; output.write(buffer, 0, count) } }
    private fun sha256(file: File): String { val digest = MessageDigest.getInstance("SHA-256"); file.inputStream().buffered().use { input -> val buffer = ByteArray(128 * 1024); while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) } }; return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) } }
    private fun buildReadme(label: String) = """
MultiTool Brunch Linux image build kit

Contents: Brunch framework files, selected ChromeOS recovery image,
upstream installer, a safe image-file builder, and SHA256SUMS.

The recovery file was selected in MultiTool as: $label
Its SHA-256 is recorded in SHA256SUMS. This records integrity; it does not
independently prove that the recovery image is an official Google image.

Requirements: compatible x86_64 Linux PC, root access, cgpt, pv, sha256sum,
and at least 20 GiB free in the output directory filesystem.

Extract this ZIP completely. From the extracted folder run:
  sudo bash build-brunch-image.sh [output-image.img]

The helper creates an image file only (16 GiB target image) and a matching
SHA-256 sidecar manifest. It refuses to overwrite an existing output or write
to a /dev device. To flash the finished image to USB later, select the .img in
MultiTool and choose the USB target; MultiTool validates the ChromeOS GPT
partition layout before allowing the raw write.

Brunch targets compatible x86_64 UEFI PCs. Confirm hardware support upstream.
Keep backups: installation can cause data loss if used on the wrong target.
""".trimIndent()
    private val BUILD_SCRIPT = """
        #!/usr/bin/env bash
        set -Eeuo pipefail
        
        fail() { echo "ERROR: @DOLLAR@*" >&2; exit 1; }
        [[ "$(@DOLLAR@)uname -m)" == "x86_64" ]] || fail "Brunch image assembly requires an x86_64 Linux host."
        [[ "@DOLLAR@{EUID}" -eq 0 ]] || fail "Run this helper with sudo: sudo bash build-brunch-image.sh [output.img]"
        for tool in cgpt pv sha256sum df realpath; do command -v "@DOLLAR@tool" >/dev/null 2>&1 || fail "Missing required tool: @DOLLAR@tool"; done
        SCRIPT_DIR="@DOLLAR@(cd -- "@DOLLAR@(dirname -- "@DOLLAR@{BASH_SOURCE[0]}")" && pwd -P)"
        cd "@DOLLAR@SCRIPT_DIR"
        for file in chromeos-install.sh efi_legacy.img efi_secure.img rootc.img chromeos-recovery.bin SHA256SUMS; do [[ -f "@DOLLAR@file" && ! -L "@DOLLAR@file" ]] || fail "Missing required regular file: @DOLLAR@file"; done
        sha256sum --check --strict SHA256SUMS || fail "One or more build-kit files failed SHA-256 verification."
        OUTPUT_INPUT="@DOLLAR@{1:-@DOLLAR@SCRIPT_DIR/brunch-chromeos.img}"
        [[ "@DOLLAR@OUTPUT_INPUT" != /dev/* ]] || fail "This helper only creates an image file; direct device targets are not allowed."
        OUT_DIR="@DOLLAR@(dirname -- "@DOLLAR@OUTPUT_INPUT")"
        [[ -d "@DOLLAR@OUT_DIR" ]] || fail "Output directory does not exist: @DOLLAR@OUT_DIR"
        OUTPUT="@DOLLAR@(realpath -m -- "@DOLLAR@OUTPUT_INPUT")"
        [[ "@DOLLAR@OUTPUT" != /dev/* ]] || fail "Device paths are not allowed."
        [[ ! -e "@DOLLAR@OUTPUT" && ! -L "@DOLLAR@OUTPUT" ]] || fail "Output already exists; choose a new filename. Nothing was overwritten."
        [[ ! -e "@DOLLAR@{OUTPUT}.sha256" && ! -L "@DOLLAR@{OUTPUT}.sha256" ]] || fail "Output checksum manifest already exists; choose a new filename."
        read -r _ _ _ AVAILABLE_KB _ < <(df -Pk "@DOLLAR@OUT_DIR" | tail -n 1)
        [[ "@DOLLAR@AVAILABLE_KB" =~ ^[0-9]+@DOLLAR@ ]] || fail "Could not determine free disk space."
        (( AVAILABLE_KB >= 20 * 1024 * 1024 )) || fail "At least 20 GiB free space is required in the output filesystem."
        echo "This will create a 16 GiB Brunch disk image at: @DOLLAR@OUTPUT"
        echo "No physical disk will be written by this helper."
        read -r -p "Continue? Type BUILD to proceed: " answer
        [[ "@DOLLAR@answer" == "BUILD" ]] || fail "Cancelled by user."
        bash "@DOLLAR@SCRIPT_DIR/chromeos-install.sh" -src "@DOLLAR@SCRIPT_DIR/chromeos-recovery.bin" -dst "@DOLLAR@OUTPUT" -s 16
        [[ -s "@DOLLAR@OUTPUT" ]] || fail "The upstream installer did not produce a non-empty image."
        sha256sum -- "@DOLLAR@OUTPUT" > "@DOLLAR@{OUTPUT}.sha256"
        echo "Brunch image created: @DOLLAR@OUTPUT"
        echo "SHA-256 manifest created: @DOLLAR@{OUTPUT}.sha256"
        echo "Next: transfer the .img to MultiTool, select it, then flash it to a USB target after checking the target carefully."
    """.trimIndent().replace("@DOLLAR@", "$")
}

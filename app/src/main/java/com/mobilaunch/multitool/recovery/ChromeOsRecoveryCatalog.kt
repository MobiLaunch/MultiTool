package com.mobilaunch.multitool.recovery

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

data class ChromeOsRecoveryImage(
    val name: String,
    val model: String,
    val manufacturer: String,
    val version: String,
    val channel: String,
    val board: String,
    val fileName: String,
    val downloadUrl: String,
    val zipSize: Long,
    val imageSize: Long,
    val sha1: String
)

object ChromeOsRecoveryCatalog {
    private const val CATALOG_URL = "https://dl.google.com/dl/edgedl/chromeos/recovery/recovery2.json"

    fun fetch(): List<ChromeOsRecoveryImage> {
        val connection = (URL(CATALOG_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "MultiTool-Android")
        }
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "Google recovery catalog returned HTTP ${connection.responseCode}."
            }
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= 32 * 1024 * 1024) { "Recovery catalog is unexpectedly large." }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            val root = JSONArray(String(bytes, Charsets.UTF_8))
            return (0 until root.length()).mapNotNull { index ->
                val item = root.optJSONObject(index) ?: return@mapNotNull null
                val url = item.optString("url")
                if (!url.startsWith("https://dl.google.com/")) return@mapNotNull null
                ChromeOsRecoveryImage(
                    name = item.optString("name", "Unknown Chromebook"),
                    model = item.optString("model", item.optString("name", "Unknown model")),
                    manufacturer = item.optString("manufacturer", ""),
                    version = item.optString("version", ""),
                    channel = item.optString("channel", ""),
                    board = item.optString("boardname", ""),
                    fileName = item.optString("file", ""),
                    downloadUrl = url,
                    zipSize = item.optLong("zipfilesize", -1L),
                    imageSize = item.optLong("filesize", -1L),
                    sha1 = item.optString("sha1", "").lowercase(Locale.US)
                )
            }.sortedWith(compareBy<ChromeOsRecoveryImage> { it.name.lowercase(Locale.US) }.thenByDescending { it.version })
        } finally {
            connection.disconnect()
        }
    }

    fun downloadAndVerify(
        image: ChromeOsRecoveryImage,
        cacheDir: File,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): File {
        val parsed = URL(image.downloadUrl)
        require(parsed.protocol == "https" && parsed.host == "dl.google.com") {
            "Recovery image URL is not an approved Google download host."
        }
        val archive = File.createTempFile("chromeos-recovery-", ".zip", cacheDir)
        val safeName = File(image.fileName).name.takeIf { it.isNotBlank() } ?: "chromeos-recovery.bin"
        val extracted = File(cacheDir, safeName)
        try {
            val connection = (parsed.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "MultiTool-Android")
            }
            try {
                check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                    "Google image server returned HTTP ${connection.responseCode}."
                }
                val expected = if (image.zipSize > 0) image.zipSize else connection.contentLengthLong
                FileOutputStream(archive).use { output ->
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(1024 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            output.write(buffer, 0, count)
                            onProgress(total, expected)
                        }
                        if (image.zipSize > 0) check(total == image.zipSize) {
                            "Downloaded archive size does not match Google's catalog."
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }

            var foundImage = false
            ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && (entry.name.endsWith(".bin", true) || entry.name == image.fileName)) {
                        FileOutputStream(extracted).use { output ->
                            val buffer = ByteArray(1024 * 1024)
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                        foundImage = true
                        break
                    }
                    zip.closeEntry()
                }
            }
            check(foundImage && extracted.isFile && extracted.length() > 0) {
                "The downloaded ZIP did not contain a recovery .bin image."
            }
            if (image.imageSize > 0) check(extracted.length() == image.imageSize) {
                "Extracted image size does not match Google's catalog."
            }
            if (image.sha1.isNotBlank()) {
                val digest = MessageDigest.getInstance("SHA-1")
                FileInputStream(extracted).use { input ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                check(actual.equals(image.sha1, ignoreCase = true)) {
                    "Recovery image SHA-1 verification failed. The file will not be selected."
                }
            }
            return extracted
        } catch (t: Throwable) {
            extracted.delete()
            throw t
        } finally {
            archive.delete()
        }
    }
}

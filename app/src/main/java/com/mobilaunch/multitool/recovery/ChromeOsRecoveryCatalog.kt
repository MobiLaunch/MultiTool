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

data class ChromeOsCatalogSnapshot(
    val images: List<ChromeOsRecoveryImage>,
    val fetchedAtEpochMs: Long,
    val fromCache: Boolean,
    val stale: Boolean,
    val refreshError: String? = null
)

/** A Chromebook recovery image is safe to offer only when its board codename is known to match. */
enum class ChromeOsBoardMatch { MATCH, MISMATCH, UNKNOWN }

fun assessChromeOsBoardMatch(targetBoard: String, recoveryBoard: String): ChromeOsBoardMatch {
    val target = targetBoard.trim().lowercase(Locale.US)
    val recovery = recoveryBoard.trim().lowercase(Locale.US)
    if (target.isBlank() || recovery.isBlank()) return ChromeOsBoardMatch.UNKNOWN
    return if (target == recovery) ChromeOsBoardMatch.MATCH else ChromeOsBoardMatch.MISMATCH
}

internal const val RECOVERY_DOWNLOAD_SPACE_RESERVE_BYTES = 64L * 1024 * 1024

/** Account for the ZIP and extracted image coexisting, plus breathing room for the OS. */
internal fun hasSufficientRecoveryDownloadSpace(
    availableBytes: Long,
    zipBytes: Long,
    imageBytes: Long,
    reserveBytes: Long = RECOVERY_DOWNLOAD_SPACE_RESERVE_BYTES
): Boolean {
    if (availableBytes < 0L || zipBytes < 0L || imageBytes <= 0L || reserveBytes < 0L) return false
    return try {
        val required = Math.addExact(Math.addExact(if (zipBytes > 0L) zipBytes else imageBytes, imageBytes), reserveBytes)
        availableBytes >= required
    } catch (_: ArithmeticException) {
        false
    }
}

object ChromeOsRecoveryCatalog {
    private const val CHROMEOS_CATALOG_URL = "https://dl.google.com/dl/edgedl/chromeos/recovery/recovery2.json"
    private const val FLEX_CATALOG_URL = "https://dl.google.com/dl/edgedl/chromeos/recovery/cloudready_recovery2.json"
    private const val CACHE_SCHEMA_VERSION = 1
    private const val MAX_CATALOG_BYTES = 32 * 1024 * 1024
    private const val FRESH_CACHE_MS = 24L * 60L * 60L * 1000L

    fun fetch(): List<ChromeOsRecoveryImage> = parseCatalog(downloadCatalogBytes(CHROMEOS_CATALOG_URL))
    fun fetchFlex(): List<ChromeOsRecoveryImage> = parseCatalog(downloadCatalogBytes(FLEX_CATALOG_URL))

    /**
     * Returns a fresh cache immediately when possible. If refresh fails, a previously
     * validated catalog remains usable offline and is clearly marked stale to the caller.
     * The injected fetcher keeps cache behavior deterministic in JVM tests.
     */
    internal fun fetchCached(
        cacheDir: File,
        flex: Boolean,
        forceRefresh: Boolean = false,
        nowEpochMs: Long = System.currentTimeMillis(),
        fetchBytes: (String) -> ByteArray = ::downloadCatalogBytes
    ): ChromeOsCatalogSnapshot {
        val url = if (flex) FLEX_CATALOG_URL else CHROMEOS_CATALOG_URL
        val cacheFile = File(cacheDir, if (flex) "chromeos-flex-catalog-v1.json" else "chromeos-recovery-catalog-v1.json")
        val cached = readCache(cacheFile)
        if (!forceRefresh && cached != null && isFresh(cached.fetchedAtEpochMs, nowEpochMs)) {
            return cached.copy(fromCache = true, stale = false)
        }

        return try {
            val bytes = fetchBytes(url)
            require(bytes.isNotEmpty() && bytes.size <= MAX_CATALOG_BYTES) {
                "Google recovery catalog is empty or unexpectedly large."
            }
            val images = parseCatalog(bytes)
            require(images.isNotEmpty()) { "Google recovery catalog did not contain any valid recovery entries." }
            val snapshot = ChromeOsCatalogSnapshot(images, nowEpochMs, fromCache = false, stale = false)
            runCatching { writeCache(cacheFile, bytes, nowEpochMs) }
            snapshot
        } catch (failure: Exception) {
            if (cached != null) {
                cached.copy(
                    fromCache = true,
                    stale = true,
                    refreshError = failure.message ?: failure.javaClass.simpleName
                )
            } else {
                throw failure
            }
        }
    }

    private fun isFresh(fetchedAtEpochMs: Long, nowEpochMs: Long): Boolean {
        val age = nowEpochMs - fetchedAtEpochMs
        return fetchedAtEpochMs > 0L && age in 0L..FRESH_CACHE_MS
    }

    private fun readCache(file: File): ChromeOsCatalogSnapshot? {
        return try {
            if (!file.isFile || file.length() !in 1..MAX_CATALOG_BYTES.toLong()) return null
            val envelope = JSONObject(file.readText(Charsets.UTF_8))
            if (envelope.optInt("schemaVersion", -1) != CACHE_SCHEMA_VERSION) return null
            val fetchedAt = envelope.optLong("fetchedAtEpochMs", 0L)
            if (fetchedAt <= 0L) return null
            val entries = envelope.optJSONArray("entries") ?: return null
            val images = parseCatalog(entries)
            if (images.isEmpty()) return null
            ChromeOsCatalogSnapshot(images, fetchedAt, fromCache = true, stale = true)
        } catch (_: Exception) {
            null
        }
    }

    private fun writeCache(file: File, bytes: ByteArray, fetchedAtEpochMs: Long) {
        check(file.parentFile?.let { it.exists() || it.mkdirs() } == true) {
            "Could not create recovery catalog cache directory."
        }
        val envelope = JSONObject()
            .put("schemaVersion", CACHE_SCHEMA_VERSION)
            .put("fetchedAtEpochMs", fetchedAtEpochMs)
            .put("entries", JSONArray(String(bytes, Charsets.UTF_8)))
        val temporary = File(file.parentFile, file.name + ".tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(envelope.toString().toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            if (!temporary.renameTo(file)) {
                file.delete()
                check(temporary.renameTo(file)) { "Could not commit recovery catalog cache." }
            }
        } finally {
            temporary.delete()
        }
    }

    private fun downloadCatalogBytes(catalogUrl: String): ByteArray {
        val connection = (URL(catalogUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "MultiTool-Android")
        }
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "Google recovery catalog returned HTTP ${connection.responseCode}."
            }
            return connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_CATALOG_BYTES) { "Recovery catalog is unexpectedly large." }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun parseCatalog(bytes: ByteArray): List<ChromeOsRecoveryImage> =
        parseCatalog(JSONArray(String(bytes, Charsets.UTF_8)))

    private fun parseCatalog(root: JSONArray): List<ChromeOsRecoveryImage> {
        return (0 until root.length()).mapNotNull { index ->
            val item = root.optJSONObject(index) ?: return@mapNotNull null
            val url = item.optString("url")
            if (!isAllowedDownloadUrl(url)) return@mapNotNull null
            val fileName = item.optString("file", "")
            val zipSize = item.optLong("zipfilesize", -1L)
            val imageSize = item.optLong("filesize", -1L)
            val sha1 = item.optString("sha1", "").lowercase(Locale.US)
            if (fileName.isBlank() || zipSize < 0L || imageSize <= 0L || !sha1.matches(Regex("[a-f0-9]{40}"))) {
                return@mapNotNull null
            }
            ChromeOsRecoveryImage(
                name = item.optString("name", "Unknown Chromebook"),
                model = item.optString("model", item.optString("name", "Unknown model")),
                manufacturer = item.optString("manufacturer", ""),
                version = item.optString("version", ""),
                channel = item.optString("channel", ""),
                board = item.optString("boardname", ""),
                fileName = fileName,
                downloadUrl = url,
                zipSize = zipSize,
                imageSize = imageSize,
                sha1 = sha1
            )
        }.sortedWith(compareBy<ChromeOsRecoveryImage> { it.name.lowercase(Locale.US) }.thenByDescending { it.version })
    }

    fun downloadAndVerify(
        image: ChromeOsRecoveryImage,
        cacheDir: File,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): File {
        val parsed = URL(image.downloadUrl)
        require(isAllowedDownloadUrl(image.downloadUrl)) {
            "Recovery image URL is not an approved Google download host."
        }
        check(cacheDir.exists() || cacheDir.mkdirs()) { "Could not prepare recovery download storage." }
        check(hasSufficientRecoveryDownloadSpace(cacheDir.usableSpace, image.zipSize, image.imageSize)) {
            "Not enough free storage. MultiTool needs room for the recovery ZIP and extracted image at the same time, plus 64 MiB of safety space."
        }
        val archive = File.createTempFile("chromeos-recovery-", ".zip", cacheDir)
        try {
            val connection = (parsed.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = false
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
                            if (expected > 0L) check(total <= expected) { "Downloaded archive exceeds Google's catalog size." }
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

            return extractAndVerifyArchive(archive, image, cacheDir)
        } finally {
            archive.delete()
        }
    }

    /**
     * Extracts only one exact catalog-named ZIP entry to a unique cache file.
     * Nested paths and duplicate names are rejected; the returned file has passed
     * catalog size and SHA-1 verification.
     */
    internal fun extractAndVerifyArchive(
        archive: File,
        image: ChromeOsRecoveryImage,
        cacheDir: File
    ): File {
        val expectedName = image.fileName
        require(expectedName.isNotBlank() && expectedName == File(expectedName).name &&
            !expectedName.contains('/') && !expectedName.contains('\\') &&
            expectedName != "." && expectedName != "..") {
            "Recovery catalog contains an unsafe image filename."
        }
        require(image.imageSize > 0L && image.sha1.matches(Regex("(?i)[a-f0-9]{40}"))) {
            "Recovery catalog contains an invalid image size or SHA-1 digest."
        }
        val extracted = File.createTempFile("chromeos-recovery-image-", ".bin", cacheDir)
        try {
            var matches = 0
            ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && entry.name == expectedName) {
                        matches++
                        check(matches == 1) {
                            "The recovery ZIP contains duplicate entries matching the catalog image filename."
                        }
                        FileOutputStream(extracted).use { output ->
                            val buffer = ByteArray(1024 * 1024)
                            var extractedBytes = 0L
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                extractedBytes = Math.addExact(extractedBytes, count.toLong())
                                check(extractedBytes <= image.imageSize) {
                                    "Archive image exceeds the expected catalog size."
                                }
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }
            check(matches == 1 && extracted.isFile && extracted.length() == image.imageSize) {
                "The downloaded ZIP did not contain exactly one catalog-named recovery image with the expected size."
            }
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
            return extracted
        } catch (failure: Throwable) {
            extracted.delete()
            throw failure
        }
    }

    internal fun isAllowedDownloadUrl(value: String): Boolean = try {
        val url = URL(value)
        url.protocol.equals("https", ignoreCase = true) &&
            url.host.equals("dl.google.com", ignoreCase = true) &&
            url.userInfo == null
    } catch (_: Exception) {
        false
    }
}

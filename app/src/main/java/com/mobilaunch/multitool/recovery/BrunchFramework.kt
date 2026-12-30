package com.mobilaunch.multitool.recovery

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

data class BrunchHardwareProfile(val label: String, val recoveryBoard: String, val description: String) {
    companion object {
        val all = listOf(
            BrunchHardwareProfile("Intel 10th generation", "jinlon", "Brunch guidance maps 10th-gen Intel systems to jinlon."),
            BrunchHardwareProfile("Intel 11th–13th generation", "voxel", "Brunch guidance maps 11th–13th-gen Intel systems to voxel."),
            BrunchHardwareProfile("Intel 14th generation / Core Ultra", "kanix", "Brunch guidance maps 14th-gen and Core Ultra systems to kanix."),
            BrunchHardwareProfile("AMD Ryzen", "gumboz", "Brunch guidance maps Ryzen systems to gumboz.")
        )
    }
}

data class BrunchRelease(val tag: String, val assetName: String, val downloadUrl: String, val size: Long, val sha256: String)

object BrunchFramework {
    private const val RELEASE_API = "https://api.github.com/repos/sebanc/brunch/releases/latest"

    fun fetchLatest(): BrunchRelease {
        val connection = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "MultiTool-Android")
        }
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) { "GitHub release API returned HTTP ${connection.responseCode}." }
            val body = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= 2 * 1024 * 1024) { "Brunch release metadata is unexpectedly large." }
                    output.write(buffer, 0, count)
                }
                String(output.toByteArray(), Charsets.UTF_8)
            }
            val release = JSONObject(body)
            val assets = release.optJSONArray("assets") ?: error("GitHub release has no assets.")
            val asset = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }.firstOrNull {
                val name = it.optString("name")
                name.startsWith("brunch_") && name.endsWith(".tar.gz")
            } ?: error("Latest Brunch release does not contain the expected framework archive.")
            val url = asset.optString("browser_download_url")
            val digest = asset.optString("digest").removePrefix("sha256:").lowercase(Locale.US)
            require(isTrustedReleaseUrl(url)) { "Brunch release URL is not an official GitHub release URL." }
            require(digest.matches(Regex("[a-f0-9]{64}"))) {
                "GitHub did not publish a SHA-256 digest for this Brunch archive; refusing an unverifiable download."
            }
            val size = asset.optLong("size", -1L)
            require(size > 0) { "GitHub release archive has an invalid size." }
            return BrunchRelease(release.optString("tag_name", "Brunch release"), asset.optString("name"), url, size, digest)
        } finally {
            connection.disconnect()
        }
    }

    fun downloadAndVerify(release: BrunchRelease, cacheDir: File, onProgress: (Long, Long) -> Unit = { _, _ -> }): File {
        require(isTrustedReleaseUrl(release.downloadUrl)) { "Untrusted Brunch download URL." }
        require(release.sha256.matches(Regex("[a-f0-9]{64}"))) { "A valid SHA-256 digest is required." }
        require(release.size > 0) { "Invalid Brunch archive size." }
        check(cacheDir.usableSpace >= release.size + 64L * 1024 * 1024) {
            "Not enough free app storage for the Brunch archive. Free at least " +
                String.format(Locale.US, "%.1f GB", (release.size + 64L * 1024 * 1024) / (1024.0 * 1024.0 * 1024.0)) + "."
        }
        val partial = File(cacheDir, release.assetName + ".part")
        val destination = File(cacheDir, release.assetName)
        partial.delete()
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val connection = (URL(release.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 120_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "MultiTool-Android")
            }
            try {
                check(connection.responseCode == HttpURLConnection.HTTP_OK) { "GitHub release download returned HTTP ${connection.responseCode}." }
                val finalHost = connection.url.host.lowercase(Locale.US)
                check(finalHost == "release-assets.githubusercontent.com" || finalHost == "github.com") {
                    "Brunch download redirected to an unapproved host."
                }
                FileOutputStream(partial).use { output ->
                    BufferedInputStream(connection.inputStream).use { input ->
                        val buffer = ByteArray(1024 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            check(total <= release.size) { "Downloaded Brunch archive exceeds the published size." }
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            onProgress(total, release.size)
                        }
                        check(total == release.size) { "Downloaded Brunch archive size does not match GitHub's release metadata." }
                    }
                }
            } finally {
                connection.disconnect()
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(actual.equals(release.sha256, ignoreCase = true)) { "Brunch archive SHA-256 verification failed. The archive will not be kept." }
            if (destination.exists()) destination.delete()
            check(partial.renameTo(destination)) { "Could not finalize the verified Brunch archive." }
            return destination
        } catch (t: Throwable) {
            partial.delete()
            throw t
        }
    }

    internal fun isTrustedReleaseUrl(value: String): Boolean = try {
        val url = URL(value)
        url.protocol.equals("https", true) && url.host.equals("github.com", true) &&
            url.path.startsWith("/sebanc/brunch/releases/download/") && url.userInfo == null
    } catch (_: Exception) { false }
}

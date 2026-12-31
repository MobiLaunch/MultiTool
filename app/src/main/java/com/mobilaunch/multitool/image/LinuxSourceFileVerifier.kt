package com.mobilaunch.multitool.image

import java.io.EOFException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * Streams every planned Linux source file to capture a SHA-256 fingerprint and,
 * when supplied, compare it with an independently obtained expected digest.
 *
 * Without an expected digest this detects later source changes only if the caller
 * persists and rechecks the returned fingerprint; it does not authenticate an ISO.
 */
object LinuxSourceFileVerifier {
    data class Fingerprint(val path: String, val sizeBytes: Long, val sha256: String)

    sealed class Result {
        data class Verified(val files: List<Fingerprint>) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun verify(
        sourceFiles: List<LinuxFileCopyPlanner.SourceFile>,
        openSource: (String) -> InputStream,
        expectedSha256: Map<String, String> = emptyMap(),
        shouldCancel: () -> Boolean = { false },
        onProgress: (String, Long, Long) -> Unit = { _, _, _ -> }
    ): Result {
        if (sourceFiles.isEmpty()) return Result.Rejected("Linux source manifest is empty.")
        val byPath = linkedMapOf<String, LinuxFileCopyPlanner.SourceFile>()
        for (file in sourceFiles) {
            val normalized = LinuxFileCopyPlanner.normalizePath(file.path)
                ?: return Result.Rejected("Unsafe Linux source path: ${file.path}")
            if (file.sizeBytes < 0L) return Result.Rejected("Negative source-file size: ${file.path}")
            val key = normalized.lowercase(Locale.ROOT)
            if (byPath.putIfAbsent(key, file) != null) {
                return Result.Rejected("Duplicate case-insensitive source path: $normalized")
            }
        }

        val expected = linkedMapOf<String, String>()
        for ((path, digest) in expectedSha256) {
            val normalized = LinuxFileCopyPlanner.normalizePath(path)
                ?: return Result.Rejected("Unsafe checksum path: $path")
            val key = normalized.lowercase(Locale.ROOT)
            if (key !in byPath) return Result.Rejected("Checksum supplied for a file outside the source manifest: $normalized")
            if (!digest.matches(Regex("^[0-9a-fA-F]{64}$"))) {
                return Result.Rejected("Expected SHA-256 must contain exactly 64 hexadecimal characters: $normalized")
            }
            if (expected.putIfAbsent(key, digest.lowercase(Locale.ROOT)) != null) {
                return Result.Rejected("Duplicate case-insensitive checksum path: $normalized")
            }
        }

        val verified = mutableListOf<Fingerprint>()
        for ((key, file) in byPath) {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            try {
                if (shouldCancel()) throw CancellationException("Linux source verification cancelled.")
                openSource(file.path).use { input ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        if (shouldCancel()) throw CancellationException("Linux source verification cancelled.")
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        total = try {
                            Math.addExact(total, count.toLong())
                        } catch (_: ArithmeticException) {
                            return Result.Rejected("Source-file byte count overflowed: ${file.path}")
                        }
                        if (total > file.sizeBytes) {
                            return Result.Rejected("Source file is larger than its inspected manifest size: ${file.path}")
                        }
                        digest.update(buffer, 0, count)
                        onProgress(file.path, total, file.sizeBytes)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return Result.Rejected("Could not read Linux source file ${file.path}: ${error.message ?: "unknown read error"}.")
            }
            if (total != file.sizeBytes) {
                return Result.Rejected("Source file size changed or was truncated: ${file.path}; expected ${file.sizeBytes}, read $total.")
            }
            val hex = digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
            val expectedDigest = expected[key]
            if (expectedDigest != null && expectedDigest != hex) {
                return Result.Rejected("SHA-256 mismatch for Linux source file: ${file.path}.")
            }
            verified += Fingerprint(file.path, total, hex)
        }
        return Result.Verified(verified)
    }
}

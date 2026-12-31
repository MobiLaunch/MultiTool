package com.mobilaunch.multitool.image

import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * Bounded streaming expansion for compressed raw disk images (.img.gz and .img.xz).
 *
 * The caller owns the destination staging file and must discard it if this method
 * throws. The compressed input stream is consumed and closed by this method.
 */
object CompressedImageExpander {
    enum class Format { GZIP, XZ }

    data class Result(
        val format: Format,
        val expandedBytes: Long,
        val sha256: String
    )

    const val DEFAULT_MAX_OUTPUT_BYTES = 64L * 1024L * 1024L * 1024L
    private const val BUFFER_SIZE = 256 * 1024

    fun expand(
        input: InputStream,
        output: OutputStream,
        maxOutputBytes: Long = DEFAULT_MAX_OUTPUT_BYTES,
        shouldCancel: () -> Boolean = { false },
        onProgress: ((Long) -> Unit)? = null
    ): Result {
        require(maxOutputBytes > 0L) { "Expanded-image size limit must be positive." }
        checkCancelled(shouldCancel)
        val buffered = if (input.markSupported()) input else BufferedInputStream(input)
        buffered.mark(6)
        val signature = ByteArray(6)
        var signatureLength = 0
        while (signatureLength < signature.size) {
            val count = buffered.read(signature, signatureLength, signature.size - signatureLength)
            if (count < 0) break
            if (count > 0) signatureLength += count
        }
        buffered.reset()

        val format = when {
            signatureLength >= 2 && signature[0] == 0x1f.toByte() && signature[1] == 0x8b.toByte() -> Format.GZIP
            signatureLength == 6 && signature.contentEquals(byteArrayOf(0xfd.toByte(), 0x37, 0x7a, 0x58, 0x5a, 0x00)) -> Format.XZ
            else -> throw IllegalArgumentException("Unsupported compressed image. Select a GZIP (.gz) or XZ (.xz) image.")
        }
        val decoded = when (format) {
            Format.GZIP -> GzipCompressorInputStream(buffered, true)
            Format.XZ -> XZCompressorInputStream(buffered, true)
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var expanded = 0L
        try {
            while (true) {
                checkCancelled(shouldCancel)
                val count = decoded.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                require(expanded <= maxOutputBytes - count) {
                    "Expanded image exceeds the configured $maxOutputBytes-byte limit."
                }
                output.write(buffer, 0, count)
                digest.update(buffer, 0, count)
                expanded += count
                onProgress?.invoke(expanded)
            }
            checkCancelled(shouldCancel)
            require(expanded > 0L) { "Compressed image expanded to an empty file." }
            output.flush()
            return Result(format, expanded, digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) })
        } finally {
            decoded.close()
        }
    }

    private fun checkCancelled(shouldCancel: () -> Boolean) {
        if (shouldCancel()) throw CancellationException("Compressed image expansion cancelled by user.")
    }
}

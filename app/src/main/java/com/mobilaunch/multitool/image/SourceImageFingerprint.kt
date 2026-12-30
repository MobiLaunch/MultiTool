package com.mobilaunch.multitool.image

import java.io.InputStream
import java.security.MessageDigest

/**
 * Full-content fingerprint captured after image inspection and rechecked immediately
 * before a destructive USB write. Size is checked independently of the digest.
 */
object SourceImageFingerprint {
    data class Value(val sizeBytes: Long, val sha256: String)

    fun compute(input: InputStream, expectedSize: Long): Value {
        require(expectedSize > 0L) { "Image size must be positive." }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1024 * 1024)
        var total = 0L
        while (total < expectedSize) {
            val requested = minOf(buffer.size.toLong(), expectedSize - total).toInt()
            val count = input.read(buffer, 0, requested)
            if (count < 0) throw java.io.EOFException("Image ended before its inspected size.")
            if (count == 0) continue
            digest.update(buffer, 0, count)
            total = Math.addExact(total, count.toLong())
        }
        require(input.read() == -1) { "Image contains more bytes than its inspected size." }
        val hex = digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        return Value(total, hex)
    }

    fun matches(expected: Value, actual: Value): Boolean = expected == actual
}

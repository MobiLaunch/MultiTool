package com.mobilaunch.multitool.image

/** Interprets the per-image WINDOWS/ARCH values read from a WIM/ESD XML catalog. */
object WindowsWimArchitectureDetector {
    enum class Architecture { X86, X64, ARM64, MIXED, UNKNOWN }

    data class Image(val index: Int, val architecture: Architecture)
    data class Detection(val images: List<Image>, val architecture: Architecture) {
        val isX64Only: Boolean get() = images.isNotEmpty() &&
            architecture == Architecture.X64 && images.all { it.architecture == Architecture.X64 }
    }

    /**
     * Native output is: imageCount|arch1|arch2|...
     * Windows processor architecture values are 0=x86, 9=AMD64, and 12=ARM64.
     * Missing or unrecognized values remain UNKNOWN; malformed output is rejected.
     */
    fun parseNativeOutput(output: String): Detection? {
        if (output.startsWith("ERROR:")) return null
        val fields = output.trim().split('|')
        val count = fields.firstOrNull()?.toIntOrNull() ?: return null
        if (count !in 1..1024 || fields.size != count + 1) return null
        val images = fields.drop(1).mapIndexed { index, raw ->
            val architecture = when (raw.trim()) {
                "0" -> Architecture.X86
                "9" -> Architecture.X64
                "12" -> Architecture.ARM64
                else -> Architecture.UNKNOWN
            }
            Image(index + 1, architecture)
        }
        val distinct = images.map { it.architecture }.distinct()
        val overall = when {
            distinct.any { it == Architecture.UNKNOWN } -> Architecture.UNKNOWN
            distinct.size != 1 -> Architecture.MIXED
            else -> distinct.single()
        }
        return Detection(images, overall)
    }
}

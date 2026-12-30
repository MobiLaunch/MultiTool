package com.mobilaunch.multitool.image

/** JNI entry point for the pinned, LGPL-built wimlib library. */
internal object NativeWimlib {
    private val loadFailure: String? = try {
        System.loadLibrary("multitool_wim")
        null
    } catch (failure: LinkageError) {
        failure.message ?: failure.javaClass.simpleName
    }
    fun split(inputPath: String, firstPartPath: String, partSizeBytes: Long): String? {
        loadFailure?.let { return "Native wimlib is unavailable: $it" }
        return try { nativeSplit(inputPath, firstPartPath, partSizeBytes) }
        catch (failure: LinkageError) {
            "Native wimlib entry point is unavailable: ${failure.message ?: failure.javaClass.simpleName}"
        }
    }
    private external fun nativeSplit(inputPath: String, firstPartPath: String, partSizeBytes: Long): String?
}

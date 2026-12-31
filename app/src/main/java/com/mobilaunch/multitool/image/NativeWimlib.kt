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

    /** Returns image count followed by each image's raw WINDOWS/ARCH XML value. */
    fun inspectArchitectures(inputPath: String): String {
        loadFailure?.let { return "ERROR:Native wimlib is unavailable: $it" }
        return try { nativeInspectArchitectures(inputPath) }
        catch (failure: LinkageError) {
            "ERROR:Native wimlib entry point is unavailable: ${failure.message ?: failure.javaClass.simpleName}"
        }
    }

    private external fun nativeSplit(inputPath: String, firstPartPath: String, partSizeBytes: Long): String?
    private external fun nativeInspectArchitectures(inputPath: String): String
}

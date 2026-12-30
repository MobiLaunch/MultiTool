package com.mobilaunch.multitool.image

import java.io.File
import java.io.FileInputStream
import java.util.Locale

fun interface NativeWimSplitInvoker {
    fun split(inputPath: String, firstPartPath: String, partSizeBytes: Long): String?
}

/** Runs wimlib into a fresh staging directory and validates every output before exposing streams. */
class WimlibNativeEngine(
    private val invokeNative: NativeWimSplitInvoker = NativeWimSplitInvoker { input, output, bytes ->
        NativeWimlib.split(input, output, bytes)
    }
) {
    fun split(sourceWim: File, outputDirectory: File,
              maxPartBytes: Long = WindowsFileCopyPlanner.DEFAULT_WIM_PART_BYTES):
            List<WindowsUsbMediaPreparer.StagedSource> {
        require(maxPartBytes in 1L..WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES) {
            "WIM split part size must fit within FAT32's per-file limit."
        }
        val input = sourceWim.canonicalFile
        require(input.isFile && input.canRead()) { "The source install.wim is not a readable regular file." }
        require(input.length() > WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES) {
            "WIM splitting is only needed for an install.wim larger than FAT32's per-file limit."
        }
        require(outputDirectory.exists() || outputDirectory.mkdirs()) {
            "Could not create the temporary WIM split directory."
        }
        val outputRoot = outputDirectory.canonicalFile
        require(outputRoot.isDirectory && outputRoot.canWrite()) {
            "The temporary WIM split destination is not a writable directory."
        }
        require(!input.toPath().startsWith(outputRoot.toPath())) {
            "The source WIM must remain outside the temporary split directory."
        }
        require(outputRoot.listFiles()?.isEmpty() == true) {
            "The temporary WIM split directory must be empty before splitting."
        }
        try {
            val firstPart = File(outputRoot, "INSTALL.SWM")
            val nativeError = synchronized(NATIVE_LOCK) {
                invokeNative.split(input.absolutePath, firstPart.absolutePath, maxPartBytes)
            }
            require(nativeError == null) { "WIM split failed: ${nativeError ?: "unknown native error"}" }
            val outputFiles = outputRoot.listFiles()?.toList()
                ?: throw IllegalStateException("Could not enumerate generated WIM split parts.")
            require(outputFiles.size >= 2) { "wimlib did not produce at least two split WIM parts." }
            require(outputFiles.all { file ->
                file.isFile && splitPartNumber(file.name) != null && file.canonicalFile.parentFile == outputRoot
            }) { "wimlib produced an unexpected or unsafe file in the split staging directory." }
            val ordered = outputFiles.sortedBy { splitPartNumber(it.name) }
            val parts = ordered.map { WindowsWimSplitManifest.Part("SOURCES/${it.name}", it.length()) }
            val validated = when (val result = WindowsWimSplitManifest.replaceInstallWim(
                listOf(WindowsFileCopyPlanner.SourceFile("SOURCES/INSTALL.WIM", input.length())),
                parts, maxPartBytes
            )) {
                is WindowsWimSplitManifest.Result.Ready -> result
                is WindowsWimSplitManifest.Result.Rejected -> throw IllegalArgumentException(result.reason)
            }
            val byName = ordered.associateBy { it.name.lowercase(Locale.ROOT) }
            return validated.splitParts.map { part ->
                val file = byName.getValue(part.path.substringAfterLast('/').lowercase(Locale.ROOT))
                WindowsUsbMediaPreparer.StagedSource(part.path, part.sizeBytes) { FileInputStream(file) }
            }
        } catch (failure: Throwable) {
            outputRoot.listFiles()?.forEach { it.deleteRecursively() }
            throw failure
        }
    }
    private fun splitPartNumber(name: String): Int? {
        if (name.equals("INSTALL.SWM", true)) return 1
        val match = Regex("(?i)^INSTALL([2-9]|[1-9][0-9]+)\\.SWM$").matchEntire(name) ?: return null
        return match.groupValues[1].toIntOrNull()
    }
    private companion object { val NATIVE_LOCK = Any() }
}

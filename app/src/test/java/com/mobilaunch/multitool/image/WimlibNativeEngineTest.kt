package com.mobilaunch.multitool.image

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

class WimlibNativeEngineTest {\n    private fun wimMagic() = byteArrayOf(0x4d, 0x53, 0x57, 0x49, 0x4d, 0, 0, 0)
    @Test fun createsValidatedStagedStreamsFromNativeSplitOutputs() {
        val root = Files.createTempDirectory("multitool-wim-test").toFile()
        try {
            val source = File(root, "install.wim")
            RandomAccessFile(source, "rw").use { it.setLength(WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L) }
            val output = File(root, "split")
            val engine = WimlibNativeEngine(NativeWimSplitInvoker { input, first, partSize ->
                assertEquals(source.canonicalPath, input)
                assertEquals(16L, partSize)
                File(first).writeBytes(wimMagic())
                File(File(first).parentFile, "INSTALL2.SWM").writeBytes(wimMagic())
                null
            })
            val staged = engine.split(source, output, 16L)
            assertEquals(listOf("SOURCES/INSTALL.SWM", "SOURCES/INSTALL2.SWM"), staged.map { it.destinationPath })
            assertArrayEquals(wimMagic(), staged[0].open().use { it.readBytes() })
            assertArrayEquals(wimMagic(), staged[1].open().use { it.readBytes() })
        } finally { root.deleteRecursively() }
    }

    @Test fun rejectsOversizedNativePartsAndCleansStagingDirectory() {
        val root = Files.createTempDirectory("multitool-wim-test").toFile()
        try {
            val source = File(root, "install.wim")
            RandomAccessFile(source, "rw").use { it.setLength(WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L) }
            val output = File(root, "split")
            val engine = WimlibNativeEngine(NativeWimSplitInvoker { _, first, _ ->
                File(first).writeBytes(ByteArray(3))
                File(File(first).parentFile, "INSTALL2.SWM").writeBytes(byteArrayOf(1))
                null
            })
            assertThrows(IllegalArgumentException::class.java) { engine.split(source, output, 2L) }
            assertTrue(output.listFiles().orEmpty().isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun streamedSourceMustMatchItsUdfDeclaredLengthAndIsCleanedAfterFailure() {
        val root = Files.createTempDirectory("multitool-wim-stream-test").toFile()
        try {
            val sourceStaging = File(root, "source").apply { mkdirs() }
            val output = File(root, "split")
            val engine = WimlibNativeEngine(NativeWimSplitInvoker { _, _, _ ->
                fail("Native splitter must not run for a truncated source stream")
                null
            })
            val failure = assertThrows(IllegalArgumentException::class.java) {
                engine.split(
                    java.io.ByteArrayInputStream(byteArrayOf(1, 2, 3)),
                    WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L,
                    sourceStaging,
                    output,
                    16L
                )
            }
            assertTrue(failure.message.orEmpty().contains("declared UDF file size"))
            assertTrue(sourceStaging.listFiles().orEmpty().isEmpty())
            assertTrue(output.listFiles().orEmpty().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun rejectsSplitOutputsWithoutWimMagicAndCleansStagingDirectory() {
        val root = Files.createTempDirectory("multitool-wim-test").toFile()
        try {
            val source = File(root, "install.wim")
            RandomAccessFile(source, "rw").use { it.setLength(WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L) }
            val output = File(root, "split")
            val engine = WimlibNativeEngine(NativeWimSplitInvoker { _, first, _ ->
                File(first).writeBytes(wimMagic())
                File(File(first).parentFile, "INSTALL2.SWM").writeBytes("not-a-wim".toByteArray())
                null
            })
            val failure = assertThrows(IllegalArgumentException::class.java) { engine.split(source, output, 16L) }
            assertTrue(failure.message.orEmpty().contains("MSWIM header"))
            assertTrue(output.listFiles().orEmpty().isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun cancelsStreamStagingBeforeReadingAndCleansTemporarySource() {
        val root = Files.createTempDirectory("multitool-wim-cancel-test").toFile()
        try {
            val sourceDirectory = File(root, "source").apply { mkdirs() }
            val outputDirectory = File(root, "split")
            val engine = WimlibNativeEngine(NativeWimSplitInvoker { _, _, _ ->
                fail("Native split must not run after cancellation.")
                null
            })
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                engine.split(
                    java.io.ByteArrayInputStream(byteArrayOf()),
                    WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L,
                    sourceDirectory, outputDirectory, 16L,
                    shouldCancel = { true }
                )
            }
            assertTrue(sourceDirectory.listFiles().orEmpty().isEmpty())
            assertTrue(outputDirectory.listFiles().orEmpty().isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun rejectsNativeFailureAndRemovesPartialOutputs() {
        val root = Files.createTempDirectory("multitool-wim-test").toFile()
        try {
            val source = File(root, "install.wim")
            RandomAccessFile(source, "rw").use { it.setLength(WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES + 1L) }
            val output = File(root, "split")
            val engine = WimlibNativeEngine(NativeWimSplitInvoker { _, first, _ ->
                File(first).writeBytes(byteArrayOf(1))
                "Input WIM is corrupt."
            })
            val failure = assertThrows(IllegalArgumentException::class.java) { engine.split(source, output, 16L) }
            assertTrue(failure.message.orEmpty().contains("Input WIM is corrupt"))
            assertTrue(output.listFiles().orEmpty().isEmpty())
        } finally { root.deleteRecursively() }
    }
}

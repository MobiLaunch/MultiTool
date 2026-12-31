package com.mobilaunch.multitool.image

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream

@RunWith(AndroidJUnit4::class)
class NativeWimlibInstrumentedTest {
    @Test fun splitsRealWimThroughAndroidJniLibrary() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = File(context.cacheDir, "install.wim")
        context.assets.open("install.wim").use { source -> input.outputStream().use(source::copyTo) }
        assertTrue("Packaged real WIM fixture must be present.", input.isFile && input.length() > 0L)

        val metadata = WindowsWimArchitectureDetector.parseNativeOutput(
            NativeWimlib.inspectArchitectures(input.absolutePath)
        )
        assertTrue("Native wimlib must read one or more image metadata records.", metadata != null)
        assertTrue("The fixture must expose its explicitly assigned x64 architecture.", metadata!!.isX64Only)

        val output = File(context.cacheDir, "native-wim-jni-${System.nanoTime()}")
        assertTrue("Could not create native split output directory.", output.mkdirs())
        try {
            val firstPart = File(output, "INSTALL.SWM")
            val error = NativeWimlib.split(input.absolutePath, firstPart.absolutePath, 1024L * 1024L)
            assertNull("Android JNI wimlib split failed: $error", error)

            val parts = output.listFiles()?.sortedBy { it.name }.orEmpty()
            assertTrue("Expected multiple SWM parts from the Android native splitter.", parts.size >= 2)
            val expectedMagic = byteArrayOf(0x4d, 0x53, 0x57, 0x49, 0x4d, 0, 0, 0)
            for (part in parts) {
                assertTrue("Invalid or oversized SWM part: ${part.name}", part.isFile && part.length() in 1L..WindowsFileCopyPlanner.FAT32_MAX_FILE_BYTES)
                val header = ByteArray(8)
                FileInputStream(part).use { stream ->
                    var offset = 0
                    while (offset < header.size) {
                        val count = stream.read(header, offset, header.size - offset)
                        assertTrue("Truncated SWM header: ${part.name}", count > 0)
                        offset += count
                    }
                }
                assertEquals("Unexpected SWM signature: ${part.name}", expectedMagic.toList(), header.toList())
            }
        } finally {
            output.deleteRecursively()
        }
    }
}

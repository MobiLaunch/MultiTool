package com.mobilaunch.multitool.usb
import com.mobilaunch.multitool.image.WindowsFileCopyPlanner
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.util.concurrent.CancellationException
class WindowsSourcePreflightTest {
 private fun plan(size:Long=7L)=(WindowsFileCopyPlanner.plan(listOf(WindowsFileCopyPlanner.SourceFile("boot/file.bin",size)),100000L,safetyReserveBytes=0L) as WindowsFileCopyPlanner.Result.Ready).plan
 @Test fun fingerprintsExactSourceBytes(){val p=plan();val r=WindowsSourcePreflight.inspect(p, openSource = { ByteArrayInputStream("1234567".toByteArray()) });assertEquals(7L,r.bytesInspected);assertEquals(64,r.sha256ByDestinationPath.getValue("boot/file.bin").length)}
 @Test fun rejectsTruncatedSource(){assertThrows(EOFException::class.java){WindowsSourcePreflight.inspect(plan(), openSource = { ByteArrayInputStream("123".toByteArray()) })}}
 @Test fun rejectsLongSource(){assertThrows(IllegalArgumentException::class.java){WindowsSourcePreflight.inspect(plan(), openSource = { ByteArrayInputStream("12345678".toByteArray()) })}}
 @Test fun cancellationStopsBeforeOpen(){var opened=false;assertThrows(CancellationException::class.java){WindowsSourcePreflight.inspect(plan(), openSource = { opened=true; ByteArrayInputStream(ByteArray(7)) }, shouldCancel = { true })};assertFalse(opened)}
 @Test fun supportsZeroLengthFiles(){val r=WindowsSourcePreflight.inspect(plan(0L), openSource = { ByteArrayInputStream(ByteArray(0)) });assertEquals(0L,r.bytesInspected);assertEquals(64,r.sha256ByDestinationPath.getValue("boot/file.bin").length)}
}
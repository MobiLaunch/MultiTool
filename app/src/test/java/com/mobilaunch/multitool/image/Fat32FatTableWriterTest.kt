package com.mobilaunch.multitool.image
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException
class Fat32FatTableWriterTest {
 private fun fixture():Pair<Fat32Formatter.Layout,List<PartitionTableImage.SectorWrite>>{
  val l=Fat32Formatter.Layout(2048L,270000L,512,8,520L,3120L,65525L,1L)
  val b=ByteArray(512);return l to listOf(PartitionTableImage.SectorWrite(2080L,b),PartitionTableImage.SectorWrite(2600L,b.copyOf()))
 }
 @Test fun writesMirroredSectorsAndVerifiesReadback(){
  val(l,w)=fixture();val disk=mutableMapOf<Long,ByteArray>()
  val r=Fat32FatTableWriter.write(l,w,{a,_,b,_->disk[a]=b.copyOf()},{a,_,_->disk.getValue(a).copyOf()})
  assertEquals(1024L,r.bytesWritten);assertEquals(1024L,r.bytesVerified);assertEquals(2,r.sectorsVerified)
 }
 @Test fun rejectsMissingMirrorAndMismatchedCopies(){
  val(l,w)=fixture()
  assertThrows(IllegalArgumentException::class.java){Fat32FatTableWriter.write(l,w.take(1),{_,_,_,_->},{_,_,n->ByteArray(n)})}
  val diff=w.last().copy(bytes=ByteArray(512){1})
  assertThrows(IllegalArgumentException::class.java){Fat32FatTableWriter.write(l,listOf(w.first(),diff),{_,_,_,_->},{_,_,n->ByteArray(n)})}
 }
 @Test fun cancellationStopsFatWrites(){
  val(l,w)=fixture();var calls=0
  assertThrows(CancellationException::class.java){Fat32FatTableWriter.write(l,w,{_,_,_,_->},{_,_,n->ByteArray(n)},shouldCancel={++calls>1})}
 }
}
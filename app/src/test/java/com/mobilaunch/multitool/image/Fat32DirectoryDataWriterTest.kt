package com.mobilaunch.multitool.image
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException
class Fat32DirectoryDataWriterTest {
 private fun fixture():Pair<Fat32Formatter.Layout,Fat32DirectoryTreePlanner.Plan>{
  val l=Fat32Formatter.Layout(2048L,600000L,512,8,520L,3120L,65525L,7L)
  val f=listOf(WindowsFileCopyPlanner.PlannedFile("folder/file.txt","folder/file.txt",1L,false,null))
  return l to Fat32DirectoryTreePlanner.plan(l,Fat32FileAllocation.allocate(l,f))
 }
 @Test fun writesChildDirectoriesBeforeRootAndVerifiesBytes(){
  val(l,p)=fixture();val disk=mutableMapOf<Long,ByteArray>();val order=mutableListOf<Long>()
  val r=Fat32DirectoryDataWriter.write(l,p,{a,n,b,len->order+=a;repeat(n){disk[a+it]=b.copyOfRange(it*512,(it+1)*512)};assertEquals(n*512,len)},
   {a,n,len->ByteArray(len).also{o->repeat(n){disk.getValue(a+it).copyInto(o,it*512)}}})
  assertEquals(r.bytesWritten,r.bytesVerified);assertEquals(r.sourceSha256,r.deviceSha256)
  assertTrue(order.last()<3128L)
 }
 @Test fun cancellationStopsDirectoryWrites(){
  val(l,p)=fixture();var calls=0;var writes=0
  val disk=mutableMapOf<Long,ByteArray>()
  assertThrows(CancellationException::class.java){Fat32DirectoryDataWriter.write(l,p,
   {a,n,b,_->writes++;repeat(n){disk[a+it]=b.copyOfRange(it*512,(it+1)*512)}},
   {a,n,len->ByteArray(len).also{o->repeat(n){disk.getValue(a+it).copyInto(o,it*512)}}},
   shouldCancel={++calls>1})}
  assertEquals(1,writes)
 }
 @Test fun rejectsDirectoryClusterOutsidePartition(){
  val(l,p)=fixture();val bad=p.copy(directories=listOf(p.directories.first().copy(clusterLbas=listOf(l.partitionStartLba))))
  assertThrows(IllegalArgumentException::class.java){Fat32DirectoryDataWriter.write(l,bad,{_,_,_,_->},{_,_,n->ByteArray(n)})}
 }
}
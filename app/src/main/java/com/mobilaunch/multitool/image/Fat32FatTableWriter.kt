package com.mobilaunch.multitool.image
import java.security.MessageDigest
import java.util.concurrent.CancellationException
object Fat32FatTableWriter {
 data class Result(val bytesWritten:Long,val bytesVerified:Long,val sectorsVerified:Int)
 fun write(layout:Fat32Formatter.Layout,writes:List<PartitionTableImage.SectorWrite>,
  writeBlocks:(Long,Int,ByteArray,Int)->Unit,readBlocks:(Long,Int,Int)->ByteArray,
  synchronize:()->Unit={},shouldCancel:()->Boolean={false},onProgress:(Long,Long)->Unit={_,_->}):Result {
  require(writes.isNotEmpty())
  val fat1=Math.addExact(layout.partitionStartLba,32L);val fat2=Math.addExact(fat1,layout.fatSectors)
  val end1=Math.addExact(fat1,layout.fatSectors);val end2=Math.addExact(fat2,layout.fatSectors)
  val indices=mutableMapOf<Long,ByteArray>();val seen=mutableSetOf<Long>()
  for(w in writes){
   require(w.bytes.size==layout.bytesPerSector);require(seen.add(w.lba)){"Duplicate FAT sector write."}
   val index=when(w.lba){in fat1 until end1->w.lba-fat1;in fat2 until end2->w.lba-fat2;else->throw IllegalArgumentException("FAT write outside FAT1/FAT2.")}
   val prior=indices.putIfAbsent(index,w.bytes)
   if(prior!=null)require(MessageDigest.isEqual(prior,w.bytes)){"FAT1 and FAT2 differ at sector index $index."}
  }
  require(writes.size==indices.size*2){"Every FAT update requires matching FAT1 and FAT2 sectors."}
  val ordered=writes.sortedByDescending{it.lba}
  val total=Math.multiplyExact(writes.size.toLong(),layout.bytesPerSector.toLong())
  var written=0L;var verified=0L
  try{
   for(w in ordered){if(shouldCancel())throw CancellationException("FAT32 FAT write cancelled.");writeBlocks(w.lba,1,w.bytes,w.bytes.size);written+=w.bytes.size;onProgress(written,total)}
   if(written>0L)synchronize()
   var sectors=0
   for(w in ordered){
    if(shouldCancel())throw CancellationException("FAT32 FAT verification cancelled.")
    val actual=readBlocks(w.lba,1,w.bytes.size)
    require(actual.size==w.bytes.size&&MessageDigest.isEqual(w.bytes,actual)){"FAT32 FAT read-back verification failed."}
    verified+=actual.size;sectors++;onProgress(verified,total)
   }
   return Result(written,verified,sectors)
  }catch(t:Throwable){if(written>0L)runCatching{synchronize()}.exceptionOrNull()?.let(t::addSuppressed);throw t}
 }
}
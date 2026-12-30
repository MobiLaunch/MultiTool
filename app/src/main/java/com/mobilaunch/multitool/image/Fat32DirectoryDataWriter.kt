package com.mobilaunch.multitool.image
import java.security.MessageDigest
import java.util.concurrent.CancellationException
object Fat32DirectoryDataWriter {
 data class Result(val bytesWritten:Long,val bytesVerified:Long,val sourceSha256:String,val deviceSha256:String)
 private const val CHUNK_BYTES=16*1024
 fun write(layout:Fat32Formatter.Layout,plan:Fat32DirectoryTreePlanner.Plan,
  writeBlocks:(Long,Int,ByteArray,Int)->Unit,readBlocks:(Long,Int,Int)->ByteArray,
  synchronize:()->Unit={},shouldCancel:()->Boolean={false},onProgress:(Long,Long)->Unit={_,_->}):Result {
  val sector=layout.bytesPerSector
  require(sector in setOf(512,1024,2048,4096))
  val partitionEnd=Math.addExact(layout.partitionStartLba,layout.partitionSectors)
  val clusterBytes=Math.multiplyExact(sector.toLong(),layout.sectorsPerCluster.toLong())
  val seen=mutableSetOf<Long>(); var total=0L
  for(d in plan.directories){
   require(d.clusterNumbers.isNotEmpty()&&d.clusterNumbers.size==d.clusterLbas.size)
   require(d.firstCluster==d.clusterNumbers.first())
   require(d.data.size.toLong()==Math.multiplyExact(d.clusterNumbers.size.toLong(),clusterBytes))
   for(lba in d.clusterLbas){require(lba>=layout.dataStartLba&&Math.addExact(lba,layout.sectorsPerCluster.toLong())<=partitionEnd);require(seen.add(lba))}
   total=Math.addExact(total,d.data.size.toLong())
  }
  val source=MessageDigest.getInstance("SHA-256");val device=MessageDigest.getInstance("SHA-256")
  val chunk=maxOf(sector,(CHUNK_BYTES/sector).coerceAtLeast(1)*sector)
  var written=0L;var verified=0L
  try{
   val ordered=plan.directories.sortedWith(compareBy<Fat32DirectoryTreePlanner.DirectoryChain>({it.path.isEmpty()},{-it.path.count{c->c=='/'}},{it.path.lowercase()}))
   for(d in ordered){
    val cb=clusterBytes.toInt()
    val indices=if(d.path.isEmpty()) d.clusterNumbers.indices.reversed() else d.clusterNumbers.indices
    for(ci in indices){
     val base=Math.multiplyExact(ci,cb);var offset=0
     while(offset<cb){
      if(shouldCancel())throw CancellationException("FAT32 directory write cancelled.")
      val length=minOf(chunk,cb-offset)
      val bytes=d.data.copyOfRange(base+offset,base+offset+length)
      val lba=Math.addExact(d.clusterLbas[ci],(offset/sector).toLong());val blocks=length/sector
      writeBlocks(lba,blocks,bytes,length);written=Math.addExact(written,length.toLong())
      val actual=readBlocks(lba,blocks,length)
      require(actual.size==length&&MessageDigest.isEqual(bytes,actual)){"FAT32 directory read-back verification failed at LBA $lba."}
      source.update(bytes);device.update(actual);verified=Math.addExact(verified,length.toLong())
      onProgress(written,total);offset+=length
     }
    }
   }
   if(written>0L)synchronize()
  }catch(t:Throwable){if(written>0L)runCatching{synchronize()}.exceptionOrNull()?.let(t::addSuppressed);throw t}
  val sh=source.digest().toHex();val dh=device.digest().toHex();check(sh==dh)
  return Result(written,verified,sh,dh)
 }
 private fun ByteArray.toHex()=joinToString(""){"%02x".format(it)}
}
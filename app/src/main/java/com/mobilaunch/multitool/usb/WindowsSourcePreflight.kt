package com.mobilaunch.multitool.usb
import com.mobilaunch.multitool.image.WindowsFileCopyPlanner
import java.io.EOFException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException
/** Reads each source before target formatting and records exact-size SHA-256 fingerprints. */
object WindowsSourcePreflight {
 data class Result(val bytesInspected:Long,val sha256ByDestinationPath:Map<String,String>)
 private const val BUFFER_BYTES=64*1024
 fun inspect(manifest:WindowsFileCopyPlanner.Plan,openSource:(WindowsFileCopyPlanner.PlannedFile)->InputStream,
  shouldCancel:()->Boolean={false},onProgress:(String,Long,Long)->Unit={_,_,_->}):Result {
  val hashes=linkedMapOf<String,String>();var inspected=0L
  for(file in manifest.files){
   if(shouldCancel())throw CancellationException("Windows source preflight cancelled.")
   val key=file.destinationPath.lowercase(Locale.ROOT)
   require(key !in hashes){"Duplicate source destination path: ${file.destinationPath}."}
   val digest=MessageDigest.getInstance("SHA-256");var countBytes=0L
   openSource(file).use{input->
    val buffer=ByteArray(BUFFER_BYTES)
    while(countBytes<file.sizeBytes){
     if(shouldCancel())throw CancellationException("Windows source preflight cancelled.")
     val n=input.read(buffer,0,minOf(buffer.size.toLong(),file.sizeBytes-countBytes).toInt())
     if(n<0)throw EOFException("Source file ended before its declared size: ${file.destinationPath}.")
     if(n==0){val one=input.read();if(one<0)throw EOFException("Source file ended before its declared size: ${file.destinationPath}.");buffer[0]=one.toByte();digest.update(buffer,0,1);countBytes=Math.addExact(countBytes,1L);inspected=Math.addExact(inspected,1L)}
     else{digest.update(buffer,0,n);countBytes=Math.addExact(countBytes,n.toLong());inspected=Math.addExact(inspected,n.toLong())}
     onProgress("preflight:${file.destinationPath}",inspected,manifest.totalSourceBytes)
    }
    if(input.read()!=-1)throw IllegalArgumentException("Source file contains more bytes than declared: ${file.destinationPath}.")
   }
   hashes[key]=digest.digest().joinToString(""){"%02x".format(it)}
   onProgress("preflight:${file.destinationPath}",inspected,manifest.totalSourceBytes)
  }
  require(inspected==manifest.totalSourceBytes){"Windows source preflight byte total differs from manifest."}
  return Result(inspected,hashes)
 }
}
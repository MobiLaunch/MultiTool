package com.mobilaunch.multitool.image

/** Pure preflight planner; it does not format or write a USB device. */
object WindowsMediaPlanner {
 const val FAT32_MAX_FILE_BYTES:Long=0xffff_ffffL
 private const val MIB=1024L*1024L
 private const val GPT_ENTRY_SECTORS=33L
 enum class Firmware{UEFI,LEGACY_BIOS}
 enum class FileSystem{FAT32,NTFS}
 enum class PartitionTable{GPT,MBR}
 data class Request(val targetBytes:Long,val logicalSectorBytes:Int,val firmware:Firmware,val fileSystem:FileSystem,val installWimBytes:Long?=null,val installEsdBytes:Long?=null)
 data class Partition(val number:Int,val startLba:Long,val sectorCount:Long,val sizeBytes:Long,val fileSystem:FileSystem,val mbrType:Int?,val active:Boolean)
 data class Plan(val partitionTable:PartitionTable,val logicalSectorBytes:Int,val targetBytes:Long,val partitions:List<Partition>,val splitInstallWim:Boolean,val warnings:List<String>)
 sealed class Result{data class Ready(val plan:Plan):Result();data class Rejected(val reason:String):Result()}
 fun plan(r:Request):Result{
  if(r.logicalSectorBytes!=512&&r.logicalSectorBytes!=4096)return Result.Rejected("Only 512-byte and 4096-byte logical sectors are supported.")
  if(r.targetBytes<=0L||r.targetBytes%r.logicalSectorBytes!=0L)return Result.Rejected("Target capacity must be positive and aligned to its logical sector size.")
  if((r.installWimBytes!=null&&r.installWimBytes<0L)||(r.installEsdBytes!=null&&r.installEsdBytes<0L))return Result.Rejected("Windows setup payload sizes cannot be negative.")
  if(r.installWimBytes!=null&&r.installEsdBytes!=null)return Result.Rejected("The source cannot contain both selected install.wim and install.esd payloads.")
  val table=when(r.firmware){Firmware.UEFI->{if(r.fileSystem!=FileSystem.FAT32)return Result.Rejected("UEFI media currently requires FAT32. NTFS UEFI boot needs a separately validated EFI-NTFS loader path.");PartitionTable.GPT};Firmware.LEGACY_BIOS->PartitionTable.MBR}
  val sector=r.logicalSectorBytes.toLong();val total=r.targetBytes/sector;val align=MIB/sector
  val first=if(table==PartitionTable.GPT)alignUp(GPT_ENTRY_SECTORS+2L,align)else align
  val reserved=if(table==PartitionTable.GPT)GPT_ENTRY_SECTORS else 0L
  if(total<=first+reserved)return Result.Rejected("The selected USB target is too small for partition metadata and alignment.")
  val count=total-first-reserved
  if(table==PartitionTable.MBR&&count>0xffff_ffffL)return Result.Rejected("This target exceeds the supported 32-bit MBR partition-size limit; use a GPT-capable UEFI target.")
  val bytes=try{Math.multiplyExact(count,sector)}catch(_:ArithmeticException){return Result.Rejected("The calculated partition size overflows the supported capacity range.")}
  val split=r.fileSystem==FileSystem.FAT32&&(r.installWimBytes?:0L)>FAT32_MAX_FILE_BYTES
  if(r.fileSystem==FileSystem.FAT32&&(r.installEsdBytes?:0L)>FAT32_MAX_FILE_BYTES)return Result.Rejected("install.esd exceeds FAT32's per-file limit. A verified ESD-to-WIM conversion or supported NTFS workflow is required; arbitrary byte splitting is invalid.")
  val warnings=mutableListOf<String>()
  if(split)warnings+="install.wim exceeds FAT32's per-file limit and must be split into valid Windows .swm segments using a WIM-aware implementation before copying."
  if(r.fileSystem==FileSystem.NTFS)warnings+="Legacy BIOS NTFS is only a layout proposal; NTFS formatting, boot-sector installation and Windows boot-file copy are not implemented."
  if(r.firmware==Firmware.UEFI)warnings+="GPT/FAT32 partition-table and payload-writing components are available, but Windows UEFI bootability still needs end-to-end media and hardware validation."
  if(r.firmware==Firmware.LEGACY_BIOS&&r.fileSystem==FileSystem.FAT32)warnings+="MBR/FAT32 legacy-BIOS layout is prepared, but bootability still needs end-to-end media and hardware validation."
  val p=Partition(1,first,count,bytes,r.fileSystem,if(table==PartitionTable.MBR)if(r.fileSystem==FileSystem.NTFS)0x07 else 0x0c else null,table==PartitionTable.MBR)
  return Result.Ready(Plan(table,r.logicalSectorBytes,r.targetBytes,listOf(p),split,warnings))
 }
 private fun alignUp(v:Long,a:Long):Long{val rem=v%a;return if(rem==0L)v else Math.addExact(v,a-rem)}
}

package com.mobilaunch.multitool.image

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Plans directory contents and cluster chains for an existing FAT32 file allocation. */
object Fat32DirectoryTreePlanner {
    data class DirectoryChain(val path: String, val firstCluster: Long, val clusterNumbers: List<Long>, val clusterLbas: List<Long>, val data: ByteArray)
    data class Plan(val directories: List<DirectoryChain>, val fatSectorWrites: List<PartitionTableImage.SectorWrite>, val allocatedDirectoryClusters: Long, val remainingFreeClusters: Long)
    private data class Node(val path: String, val parent: String, val name: String)
    private data class Child(val name: String, val directory: Node?, val file: Fat32FileAllocation.FileChain?)

    fun plan(layout: Fat32Formatter.Layout, fileAllocation: Fat32FileAllocation.Allocation): Plan {
        require(layout.bytesPerSector in setOf(512, 1024, 2048, 4096))
        require(layout.sectorsPerCluster > 0 && layout.clusterCount >= 65_525L)
        val clusterBytes = Math.multiplyExact(layout.bytesPerSector.toLong(), layout.sectorsPerCluster.toLong())
        require(fileAllocation.files.map { it.path.lowercase(Locale.ROOT) }.distinct().size == fileAllocation.files.size)
        val nodes = linkedMapOf<String, Node>("" to Node("", "", ""))
        for (file in fileAllocation.files) {
            val segments = file.path.split('/')
            require(segments.isNotEmpty() && segments.none { it.isBlank() || it == "." || it == ".." })
            var parent = ""
            for (segment in segments.dropLast(1)) {
                val full = if (parent.isEmpty()) segment else "$parent/$segment"
                val key = full.lowercase(Locale.ROOT)
                if (key !in nodes) nodes[key] = Node(full, parent, segment)
                parent = nodes.getValue(key).path
            }
        }
        val children = nodes.keys.associateWith { mutableListOf<Child>() }.toMutableMap()
        for ((key, node) in nodes) if (key.isNotEmpty()) children.getValue(node.parent.lowercase(Locale.ROOT)).add(Child(node.name, node, null))
        for (file in fileAllocation.files) {
            val parent = file.path.substringBeforeLast('/', "")
            children.getValue(parent.lowercase(Locale.ROOT)).add(Child(file.path.substringAfterLast('/'), null, file))
        }
        fun requiredRecords(path: String): Long {
            val dots = if (path.isEmpty()) 0L else 2L
            return Math.addExact(dots, children.getValue(path.lowercase(Locale.ROOT)).sumOf { (it.name.length.toLong() + 12L) / 13L + 1L })
        }
        val orderedNodes = nodes.values.filter { it.path.isNotEmpty() }.sortedWith(
            compareBy<Node>({ it.path.count { ch -> ch == '/' } }, { it.path.lowercase(Locale.ROOT) })
        )
        var nextCluster = Math.addExact(3L, fileAllocation.allocatedClusters)
        val clusterMap = mutableMapOf<String, List<Long>>()
        val rootCount = maxOf(1L, ceilDiv(Math.multiplyExact(requiredRecords(""), 32L), clusterBytes))
        require(rootCount <= Int.MAX_VALUE.toLong())
        val rootClusters = mutableListOf(2L)
        repeat((rootCount - 1L).toInt()) {
            require(nextCluster < layout.clusterCount + 2L) { "Insufficient clusters for root directory expansion." }
            rootClusters += nextCluster++
        }
        clusterMap[""] = rootClusters
        for (node in orderedNodes) {
            val count = maxOf(1L, ceilDiv(Math.multiplyExact(requiredRecords(node.path), 32L), clusterBytes))
            require(count <= Int.MAX_VALUE.toLong())
            val end = Math.addExact(nextCluster, count)
            require(end <= Math.addExact(layout.clusterCount, 2L)) { "Insufficient clusters for directory \${node.path}." }
            clusterMap[node.path.lowercase(Locale.ROOT)] = (nextCluster until end).toList()
            nextCluster = end
        }
        val directories = ArrayList<DirectoryChain>(nodes.size)
        for (node in listOf(nodes.getValue("")) + orderedNodes) {
            val key = node.path.lowercase(Locale.ROOT)
            val clusters = clusterMap.getValue(key)
            val records = ArrayList<ByteArray>()
            if (node.path.isNotEmpty()) {
                records += dotEntry(".", clusters.first())
                records += dotEntry("..", clusterMap.getValue(node.parent.lowercase(Locale.ROOT)).first())
            }
            val aliases = mutableSetOf<String>()
            for (child in children.getValue(key).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })) {
                val alias = uniqueAlias(child.name, aliases)
                val encoded = if (child.directory != null) {
                    val first = clusterMap.getValue(child.directory.path.lowercase(Locale.ROOT)).first()
                    Fat32DirectoryEntryEncoder.encode(child.name, alias, Fat32DirectoryEntryEncoder.ATTR_DIRECTORY, first, 0L)
                } else {
                    val file = child.file!!
                    Fat32DirectoryEntryEncoder.encode(child.name, alias, Fat32DirectoryEntryEncoder.ATTR_ARCHIVE, file.firstCluster ?: 0L, file.sizeBytes)
                }
                records += encoded.records
            }
            val usedBytes = Math.multiplyExact(records.size.toLong(), 32L)
            val capacityBytes = Math.multiplyExact(clusters.size.toLong(), clusterBytes)
            require(usedBytes <= capacityBytes) { "Directory records exceed allocated clusters for \${node.path}." }
            require(capacityBytes <= Int.MAX_VALUE.toLong()) { "Directory data exceeds in-memory planning limit." }
            val data = ByteArray(capacityBytes.toInt())
            var offset = 0
            for (record in records) { record.copyInto(data, offset); offset += record.size }
            directories += DirectoryChain(node.path, clusters.first(), clusters, clusters.map { Fat32FileAllocation.clusterToLba(layout, it) }, data)
        }
        val fatValues = sortedMapOf<Long, Int>()
        fun addChain(clusters: List<Long>) {
            for (i in clusters.indices) fatValues[clusters[i]] = if (i == clusters.lastIndex) 0x0fffffff else clusters[i + 1].toInt()
        }
        fatValues[0L] = 0x0ffffff8
        fatValues[1L] = 0x0fffffff
        for (file in fileAllocation.files) if (file.clusterCount > 0L) {
            val first = requireNotNull(file.firstCluster)
            require(file.clusterCount <= Int.MAX_VALUE.toLong())
            addChain((first until Math.addExact(first, file.clusterCount)).toList())
        }
        directories.forEach { addChain(it.clusterNumbers) }
        val entriesPerSector = layout.bytesPerSector / 4
        val bySector = sortedMapOf<Long, MutableMap<Int, Int>>()
        for ((cluster, value) in fatValues) {
            val sector = cluster / entriesPerSector
            bySector.getOrPut(sector) { mutableMapOf() }[(cluster % entriesPerSector).toInt()] = value
        }
        val fat1 = Math.addExact(layout.partitionStartLba, 32L)
        val fat2 = Math.addExact(fat1, layout.fatSectors)
        val writes = ArrayList<PartitionTableImage.SectorWrite>(bySector.size * 2)
        for ((sectorIndex, values) in bySector) {
            require(sectorIndex < layout.fatSectors) { "Directory FAT allocation exceeds formatted FAT region." }
            val bytes = ByteArray(layout.bytesPerSector)
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for ((index, value) in values) buffer.putInt(index * 4, value)
            writes += PartitionTableImage.SectorWrite(Math.addExact(fat1, sectorIndex), bytes)
            writes += PartitionTableImage.SectorWrite(Math.addExact(fat2, sectorIndex), bytes.copyOf())
        }
        val allocated = nextCluster - (3L + fileAllocation.allocatedClusters)
        val free = layout.clusterCount - 1L - fileAllocation.allocatedClusters - allocated
        require(free >= 0L)
        return Plan(directories, writes.sortedByDescending { it.lba }, allocated, free)
    }
    private fun uniqueAlias(name: String, used: MutableSet<String>): ByteArray {
        val first = Fat32DirectoryEntryEncoder.makeShortName(name)
        fun key(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
        if (used.add(key(first))) return first
        val ext = first.copyOfRange(8, 11)
        val stem = String(first.copyOfRange(0, 8), Charsets.US_ASCII).trim().substringBefore('~').ifEmpty { "_" }.take(6)
        for (n in 2..999_999) {
            val candidate = ByteArray(11) { 0x20 }
            "$stem~$n".take(8).toByteArray(Charsets.US_ASCII).copyInto(candidate)
            ext.copyInto(candidate, 8)
            if (used.add(key(candidate))) return candidate
        }
        error("Unable to generate unique FAT32 alias for $name.")
    }
    private fun dotEntry(name: String, cluster: Long): ByteArray {
        val record = ByteArray(32)
        val short = ByteArray(11) { 0x20 }
        name.toByteArray(Charsets.US_ASCII).copyInto(short)
        short.copyInto(record)
        record[11] = Fat32DirectoryEntryEncoder.ATTR_DIRECTORY.toByte()
        ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(16, 0x0021); putShort(24, 0x0021)
            putShort(20, ((cluster ushr 16) and 0xffff).toShort())
            putShort(26, (cluster and 0xffff).toShort())
        }
        return record
    }
    private fun ceilDiv(value: Long, divisor: Long): Long = if (value == 0L) 0L else Math.addExact(value, divisor - 1L) / divisor
}
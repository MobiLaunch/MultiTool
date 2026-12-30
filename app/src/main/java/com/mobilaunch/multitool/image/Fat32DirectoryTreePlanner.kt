package com.mobilaunch.multitool.image

import java.util.Locale

/**
 * Plans a complete FAT32 directory tree from a validated Windows manifest and preallocated files.
 * Directory records and FAT link updates are returned separately for ordered USB commit.
 */
object Fat32DirectoryTreePlanner {
    private const val EOC = 0x0fffffffL

    data class DirectoryRecord(
        val path: String,
        val parentPath: String,
        val firstCluster: Long,
        val clusterCount: Long,
        val firstDataLba: Long,
        val entries: List<ByteArray>
    ) {
        val byteCount: Long get() = Math.multiplyExact(entries.size.toLong(), 32L)
    }

    data class Plan(
        val directories: List<DirectoryRecord>,
        val directoryClustersAllocated: Long,
        val remainingFreeClusters: Long,
        val fatLinks: Map<Long, Long>
    )

    private data class Child(val name: String, val path: String, val directory: Boolean, val file: Fat32FileAllocation.FileChain?)
    private data class Node(val path: String, val parentPath: String, val children: MutableList<Child> = mutableListOf())

    fun plan(
        layout: Fat32Formatter.Layout,
        manifest: WindowsFileCopyPlanner.Plan,
        fileAllocation: Fat32FileAllocation.Allocation
    ): Plan {
        require(layout.clusterCount >= 65_525L && layout.sectorsPerCluster > 0)
        require(manifest.files.size == fileAllocation.files.size) { "Windows manifest and FAT32 file allocation do not match." }
        val fileByPath = fileAllocation.files.associateBy { it.path.lowercase(Locale.ROOT) }
        require(fileByPath.size == manifest.files.size) { "FAT32 allocation contains duplicate file paths." }
        for (file in manifest.files) {
            val chain = fileByPath[file.destinationPath.lowercase(Locale.ROOT)]
                ?: throw IllegalArgumentException("Missing FAT32 allocation for ${file.destinationPath}.")
            require(chain.sizeBytes == file.sizeBytes) { "FAT32 file allocation size does not match ${file.destinationPath}." }
        }

        val nodes = linkedMapOf("" to Node("", ""))
        for (file in manifest.files) {
            val segments = file.destinationPath.split('/')
            var parent = ""
            for (segment in segments.dropLast(1)) {
                val path = if (parent.isEmpty()) segment else "$parent/$segment"
                val key = path.lowercase(Locale.ROOT)
                val node = nodes.getOrPut(key) { Node(path, parent) }
                val parentNode = nodes.getValue(parent.lowercase(Locale.ROOT))
                if (parentNode.children.none { it.directory && it.path.equals(path, true) }) {
                    parentNode.children += Child(segment, node.path, true, null)
                }
                parent = node.path
            }
            val fileName = segments.last()
            nodes.getValue(parent.lowercase(Locale.ROOT)).children += Child(
                fileName, file.destinationPath, false, fileByPath.getValue(file.destinationPath.lowercase(Locale.ROOT))
            )
        }

        val clusterBytes = Math.multiplyExact(layout.bytesPerSector.toLong(), layout.sectorsPerCluster.toLong())
        val orderedNodes = nodes.values.sortedWith(
            compareBy<Node> { if (it.path.isEmpty()) 0 else it.path.count { c -> c == '/' } + 1 }
                .thenBy { it.path.lowercase(Locale.ROOT) }
        )
        val requiredClusters = orderedNodes.associate { node ->
            val childRecords = node.children.sumOf { lfnRecordCount(it.name).toLong() + 1L }
            val dotRecords = if (node.path.isEmpty()) 0L else 2L
            val entries = Math.addExact(Math.addExact(childRecords, dotRecords), 1L)
            val bytes = Math.multiplyExact(entries, 32L)
            node.path.lowercase(Locale.ROOT) to maxOf(1L, Math.addExact(bytes, clusterBytes - 1L) / clusterBytes)
        }

        val fileUsed = fileAllocation.allocatedClusters
        var nextCluster = Math.addExact(3L, fileUsed)
        val firstClusters = mutableMapOf("" to 2L)
        val rootExtraCount = requiredClusters.getValue("") - 1L
        val rootExtraFirst = if (rootExtraCount > 0L) nextCluster else null
        nextCluster = Math.addExact(nextCluster, rootExtraCount)
        for (node in orderedNodes.filter { it.path.isNotEmpty() }) {
            firstClusters[node.path.lowercase(Locale.ROOT)] = nextCluster
            nextCluster = Math.addExact(nextCluster, requiredClusters.getValue(node.path.lowercase(Locale.ROOT)))
        }
        require(nextCluster <= Math.addExact(layout.clusterCount, 2L)) {
            "Insufficient free FAT32 clusters for the Windows directory tree."
        }

        val links = linkedMapOf<Long, Long>()
        if (rootExtraCount > 0L) {
            val extraFirst = requireNotNull(rootExtraFirst)
            links[2L] = extraFirst
            addChain(links, extraFirst, rootExtraCount)
        }
        for (node in orderedNodes.filter { it.path.isNotEmpty() }) {
            addChain(links, firstClusters.getValue(node.path.lowercase(Locale.ROOT)),
                requiredClusters.getValue(node.path.lowercase(Locale.ROOT)))
        }

        val records = orderedNodes.map { node ->
            val pathKey = node.path.lowercase(Locale.ROOT)
            val first = firstClusters.getValue(pathKey)
            val entries = mutableListOf<ByteArray>()
            if (node.path.isNotEmpty()) {
                entries += Fat32DirectoryEntryEncoder.encodeDotDirectoryEntry(false, first)
                val parentCluster = firstClusters.getValue(node.parentPath.lowercase(Locale.ROOT))
                entries += Fat32DirectoryEntryEncoder.encodeDotDirectoryEntry(true, parentCluster)
            }

            val aliases = mutableSetOf<String>()
            for (child in node.children.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })) {
                var sequence = 1
                var alias = Fat32DirectoryEntryEncoder.makeShortName(child.name, sequence)
                while (!aliases.add(alias.toHexKey())) {
                    sequence++
                    alias = Fat32DirectoryEntryEncoder.makeShortName(child.name, sequence)
                }
                val encoded = if (child.directory) {
                    val childCluster = firstClusters.getValue(child.path.lowercase(Locale.ROOT))
                    Fat32DirectoryEntryEncoder.encode(child.name, alias,
                        Fat32DirectoryEntryEncoder.ATTR_DIRECTORY, childCluster, 0L)
                } else {
                    val file = requireNotNull(child.file)
                    Fat32DirectoryEntryEncoder.encode(child.name, alias,
                        Fat32DirectoryEntryEncoder.ATTR_ARCHIVE, file.firstCluster ?: 0L, file.sizeBytes)
                }
                entries += encoded.records
            }
            entries += ByteArray(32)
            DirectoryRecord(node.path, node.parentPath, first,
                requiredClusters.getValue(pathKey), Fat32FileAllocation.clusterToLba(layout, first), entries)
        }

        val directoryClusters = rootExtraCount + orderedNodes.filter { it.path.isNotEmpty() }
            .sumOf { requiredClusters.getValue(it.path.lowercase(Locale.ROOT)) }
        val remaining = layout.clusterCount - 1L - fileUsed - directoryClusters
        require(remaining >= 0L)
        return Plan(records, directoryClusters, remaining, links)
    }

    private fun addChain(links: MutableMap<Long, Long>, first: Long, count: Long) {
        require(count > 0L)
        for (offset in 0 until count) {
            val cluster = Math.addExact(first, offset)
            links[cluster] = if (offset == count - 1L) EOC else cluster + 1L
        }
    }

    private fun lfnRecordCount(name: String): Int {
        val units = name.toCharArray().size
        require(units in 1..255) { "FAT32 long filenames are limited to 255 UTF-16 code units." }
        return (units + 12) / 13
    }

    private fun ByteArray.toHexKey(): String = joinToString("") { "%02x".format(it) }
}

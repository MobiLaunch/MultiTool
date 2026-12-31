package com.mobilaunch.multitool

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

internal data class FlashSessionRecord(
    val startedAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val sourceName: String,
    val targetName: String,
    val stage: String,
    val state: String,
    val bytesProcessed: Long,
    val bytesPerSecond: Long,
    val message: String
)

/**
 * Keeps an atomic active-operation snapshot and a bounded history of terminal
 * operations. Interrupted active snapshots are converted to terminal records
 * on the next launch; no partial USB image is ever described as resumable.
 */
internal class FlashSessionStore(private val file: File, private val maxHistory: Int = 20) {
    private val historyDirectory: File
        get() = File(file.parentFile, "flash-history")

    @Synchronized
    fun save(record: FlashSessionRecord): Boolean {
        return try {
            if (!writeRecord(file, record)) return false
            if (record.state in TERMINAL_STATES) {
                val historyFile = File(historyDirectory, "${record.startedAtEpochMs}-${record.state}.properties")
                if (!writeRecord(historyFile, record)) return false
                trimHistory()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun load(): FlashSessionRecord? {
        if (!file.isFile) return null
        return try {
            val record = readRecord(file) ?: return null
            if (record.state == "running") {
                record.copy(
                    state = "interrupted",
                    stage = "Interrupted",
                    updatedAtEpochMs = System.currentTimeMillis(),
                    message = "The app stopped before this operation completed. The USB drive may contain incomplete data; restart the flash from the beginning."
                ).also(::save)
            } else {
                record
            }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun loadHistory(): List<FlashSessionRecord> {
        if (!historyDirectory.isDirectory) return emptyList()
        return historyDirectory.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.extension == "properties" }
            ?.mapNotNull(::readRecord)
            ?.sortedByDescending { it.updatedAtEpochMs }
            ?.take(maxHistory.coerceAtLeast(1))
            ?.toList()
            ?: emptyList()
    }

    @Synchronized
    fun clear(): Boolean = try {
        val activeCleared = !file.exists() || file.delete()
        val historyCleared = !historyDirectory.exists() || historyDirectory.deleteRecursively()
        activeCleared && historyCleared
    } catch (_: Exception) {
        false
    }

    private fun writeRecord(destination: File, record: FlashSessionRecord): Boolean {
        val parent = destination.absoluteFile.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs()) return false
        val properties = Properties().apply {
            setProperty("version", "1")
            setProperty("startedAtEpochMs", record.startedAtEpochMs.toString())
            setProperty("updatedAtEpochMs", record.updatedAtEpochMs.toString())
            setProperty("sourceName", record.sourceName)
            setProperty("targetName", record.targetName)
            setProperty("stage", record.stage)
            setProperty("state", record.state)
            setProperty("bytesProcessed", record.bytesProcessed.coerceAtLeast(0L).toString())
            setProperty("bytesPerSecond", record.bytesPerSecond.coerceAtLeast(0L).toString())
            setProperty("message", record.message)
        }
        val temporary = File(parent, destination.name + ".tmp")
        temporary.outputStream().use { properties.store(it, "MultiTool flash session") }
        try {
            Files.move(temporary.toPath(), destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        return true
    }

    private fun readRecord(source: File): FlashSessionRecord? {
        return try {
            val properties = Properties().apply { source.inputStream().use { load(it) } }
            if (properties.getProperty("version") != "1") return null
            FlashSessionRecord(
                startedAtEpochMs = properties.getProperty("startedAtEpochMs")?.toLongOrNull() ?: return null,
                updatedAtEpochMs = properties.getProperty("updatedAtEpochMs")?.toLongOrNull() ?: return null,
                sourceName = properties.getProperty("sourceName") ?: return null,
                targetName = properties.getProperty("targetName") ?: return null,
                stage = properties.getProperty("stage") ?: return null,
                state = properties.getProperty("state") ?: return null,
                bytesProcessed = properties.getProperty("bytesProcessed")?.toLongOrNull()?.coerceAtLeast(0L) ?: return null,
                bytesPerSecond = properties.getProperty("bytesPerSecond")?.toLongOrNull()?.coerceAtLeast(0L) ?: return null,
                message = properties.getProperty("message") ?: return null
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun trimHistory() {
        val records = historyDirectory.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.extension == "properties" }
            ?.mapNotNull { candidate ->
                readRecord(candidate)?.let { candidate to it.updatedAtEpochMs }
            }
            ?.sortedByDescending { it.second }
            ?.toList()
            ?: return
        records.drop(maxHistory.coerceAtLeast(1)).forEach { (file, _) -> file.delete() }
    }

    companion object {
        private val TERMINAL_STATES = setOf("completed", "failed", "cancelled", "interrupted")
    }
}

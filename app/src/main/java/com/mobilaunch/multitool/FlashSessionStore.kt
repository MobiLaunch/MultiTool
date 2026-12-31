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
 * Stores the latest destructive USB operation as an atomic snapshot.
 * A process that disappears during a flash is reported as interrupted on
 * the next launch, never as a successful or resumable write.
 */
internal class FlashSessionStore(private val file: File) {
    @Synchronized
    fun save(record: FlashSessionRecord): Boolean {
        val parent = file.absoluteFile.parentFile ?: return false
        return try {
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
            val temporary = File(parent, file.name + ".tmp")
            temporary.outputStream().use { properties.store(it, "MultiTool flash session") }
            try {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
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
            val properties = Properties().apply { file.inputStream().use { load(it) } }
            if (properties.getProperty("version") != "1") return null
            val record = FlashSessionRecord(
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
    fun clear(): Boolean = try {
        !file.exists() || file.delete()
    } catch (_: Exception) {
        false
    }
}

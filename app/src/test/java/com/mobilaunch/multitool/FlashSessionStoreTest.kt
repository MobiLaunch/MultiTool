package com.mobilaunch.multitool

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlashSessionStoreTest {
    private fun withStore(test: (FlashSessionStore, File) -> Unit) {
        val directory = Files.createTempDirectory("multitool-session-test").toFile()
        try {
            test(FlashSessionStore(File(directory, "session.properties")), directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun record(state: String = "completed") = FlashSessionRecord(
        startedAtEpochMs = 1_700_000_000_000L,
        updatedAtEpochMs = 1_700_000_001_000L,
        sourceName = "Windows installer #1.iso",
        targetName = "USB drive (32 GB)",
        stage = "Verifying USB",
        state = state,
        bytesProcessed = 4_294_967_296L,
        bytesPerSecond = 12_345_678L,
        message = "Verified · 4 GB written; SHA-256 matches"
    )

    @Test
    fun roundTripsOperationMetadataAndLargeByteCounts() = withStore { store, _ ->
        val expected = record()
        assertTrue(store.save(expected))
        assertEquals(expected, store.load())
    }

    @Test
    fun runningOperationIsRecoveredAsInterrupted() = withStore { store, _ ->
        assertTrue(store.save(record(state = "running")))
        val recovered = store.load()
        assertEquals("interrupted", recovered?.state)
        assertEquals("Interrupted", recovered?.stage)
        assertTrue(recovered?.message?.contains("restart the flash") == true)
        assertEquals("interrupted", store.load()?.state)
    }

    @Test
    fun malformedOrUnsupportedSessionIsIgnored() = withStore { store, directory ->
        val file = File(directory, "session.properties")
        file.writeText("version=99\nstate=running\n")
        assertNull(store.load())
        file.writeText("version=1\nstate=running\nbytesProcessed=not-a-number\n")
        assertNull(store.load())
    }

    @Test
    fun clearRemovesSavedSession() = withStore { store, _ ->
        assertTrue(store.save(record()))
        assertTrue(store.clear())
        assertNull(store.load())
    }
}

package com.example

import com.example.data.TransferMode
import com.example.data.transfer.ConflictAction
import com.example.data.transfer.ConflictNameGenerator
import com.example.data.transfer.ConflictPolicy
import com.example.data.transfer.ConflictPrompt
import com.example.data.transfer.ConflictResolution
import com.example.data.transfer.ConflictSession
import com.example.data.transfer.TransferHistoryEntry
import com.example.data.transfer.TransferJobSnapshot
import com.example.data.transfer.TransferJobStatus
import com.example.data.transfer.TransferQueueStateMachine
import com.example.data.transfer.TransferRecoveryStore
import com.example.data.transfer.TransferVerifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class Phase4TransferEngineTest {

    @Test
    fun conflictSession_respectsPoliciesAndApplyToAll() = runBlocking {
        val samplePrompt = ConflictPrompt(
            jobId = "job-1",
            sourceName = "video.mp4",
            sourceSizeBytes = 1024L,
            sourceModifiedMs = 1_700_000_000_000L,
            existingSizeBytes = 512L,
            existingModifiedMs = 1_600_000_000_000L,
            destinationLabel = "USB OTG"
        )

        // Non-interactive policies bypass askUser completely
        var prompts = 0
        val skipSession = ConflictSession(ConflictPolicy.SKIP)
        assertEquals(
            ConflictAction.SKIP,
            skipSession.resolve(samplePrompt) {
                prompts++
                ConflictResolution(ConflictAction.REPLACE)
            }
        )
        assertEquals(0, prompts)

        // ASK_EVERY_TIME prompts until applyToAll is ticked, then stops prompting
        val askSession = ConflictSession(ConflictPolicy.ASK_EVERY_TIME)
        val first = askSession.resolve(samplePrompt) {
            prompts++
            ConflictResolution(ConflictAction.KEEP_BOTH, applyToAll = false)
        }
        assertEquals(ConflictAction.KEEP_BOTH, first)
        assertEquals(1, prompts)
        assertEquals(ConflictPolicy.ASK_EVERY_TIME, askSession.currentPolicy())

        val second = askSession.resolve(samplePrompt) {
            prompts++
            ConflictResolution(ConflictAction.REPLACE, applyToAll = true)
        }
        assertEquals(ConflictAction.REPLACE, second)
        assertEquals(2, prompts)
        assertEquals(ConflictPolicy.REPLACE, askSession.currentPolicy())

        val third = askSession.resolve(samplePrompt) {
            prompts++
            ConflictResolution(ConflictAction.SKIP, applyToAll = false)
        }
        assertEquals(ConflictAction.REPLACE, third)
        assertEquals(2, prompts)
    }

    @Test
    fun conflictNameGenerator_handlesDotfilesCompoundExtensionsAndCaseInsensitivity() {
        val existing = setOf("report.pdf", "report (1).pdf", ".env", "backup.tar.gz", "Photo.JPG")

        assertEquals("report (2).pdf", ConflictNameGenerator.generateUniqueName("report.pdf", existing))
        assertEquals(".env (1)", ConflictNameGenerator.generateUniqueName(".env", existing))
        assertEquals("backup (1).tar.gz", ConflictNameGenerator.generateUniqueName("backup.tar.gz", existing))
        assertEquals(
            "photo (1).jpg",
            ConflictNameGenerator.generateUniqueName("photo.jpg", existing, caseInsensitive = true)
        )
        assertEquals(
            "fresh.txt",
            ConflictNameGenerator.generateUniqueName("fresh.txt", existing)
        )
    }

    @Test
    fun transferVerifier_detectsExactMatchAndSingleByteCorruption() = runBlocking {
        val payload = ByteArray(150_000) { idx -> ((idx * 31) and 0xFF).toByte() }
        val sameCopy = payload.copyOf()
        val corrupted = payload.copyOf().also { it[75_000] = (it[75_000].toInt() xor 0x01).toByte() }

        val ok = TransferVerifier.verifyStreams(
            ByteArrayInputStream(payload),
            ByteArrayInputStream(sameCopy)
        )
        assertTrue(ok.verified)
        assertEquals(payload.size.toLong(), ok.bytesVerified)
        assertEquals(ok.sourceSha256, ok.destinationSha256)
        assertNull(ok.errorMessage)

        val bad = TransferVerifier.verifyStreams(
            ByteArrayInputStream(payload),
            ByteArrayInputStream(corrupted)
        )
        assertFalse(bad.verified)
        assertTrue(bad.sourceSha256 != bad.destinationSha256)
        assertTrue(bad.errorMessage?.contains("SHA-256 mismatch") == true)
    }

    @Test
    fun transferQueueStateMachine_enforcesFifoPauseVerifyAndRetryEligibility() {
        val q = TransferQueueStateMachine()
        val j1 = TransferJobSnapshot(id = "j1", mode = TransferMode.COPY, label = "Copy A", destinationLabel = "OTG", itemCount = 2)
        val j2 = TransferJobSnapshot(id = "j2", mode = TransferMode.MOVE, label = "Move B", destinationLabel = "Local", itemCount = 1)

        q.enqueue(j1)
        q.enqueue(j2)
        assertEquals("j1", q.nextQueuedJobId())
        assertEquals(2, q.queuedCount())

        q.markRunning("j1")
        assertNull(q.nextQueuedJobId())
        assertEquals("j1", q.activeJob()?.id)

        q.markPaused("j1")
        assertEquals(TransferJobStatus.PAUSED, q.activeJob()?.status)

        q.markResumed("j1")
        assertEquals(TransferJobStatus.RUNNING, q.activeJob()?.status)

        q.markVerifying("j1", "file1.bin")
        assertEquals(TransferJobStatus.VERIFYING, q.activeJob()?.status)

        q.markCompleted("j1", completedFiles = 2, skippedFiles = 0, verifiedFiles = 2, bytesTransferred = 4096L, elapsedMs = 200L)
        assertFalse(q.snapshot().first { it.id == "j1" }.canRetry)
        assertEquals("j2", q.nextQueuedJobId())

        q.markRunning("j2")
        q.markFailed("j2", "USB OTG disconnected")
        assertTrue(q.snapshot().first { it.id == "j2" }.canRetry)

        q.clearFinished()
        assertTrue(q.snapshot().isEmpty())
    }

    @Test
    fun transferRecoveryStore_roundTripsHistoryAndCapsRingBuffer() {
        var entries = emptyList<TransferHistoryEntry>()
        for (i in 1..60) {
            entries = TransferRecoveryStore.appendEntry(
                entries,
                TransferHistoryEntry(
                    id = "job-$i",
                    mode = if (i % 2 == 0) TransferMode.COPY else TransferMode.MOVE,
                    label = "Transfer\tItem $i",
                    destinationLabel = "USB Drive",
                    status = if (i % 5 == 0) TransferJobStatus.FAILED else TransferJobStatus.COMPLETED,
                    filesTransferred = i,
                    filesSkipped = 1,
                    filesVerified = i,
                    bytesTransferred = i * 1024L,
                    timestampMs = 1_700_000_000_000L + i,
                    durationMs = 500L,
                    errorMessage = if (i % 5 == 0) "I/O error on #$i" else null
                )
            )
        }

        assertEquals(TransferRecoveryStore.MAX_HISTORY_ENTRIES, entries.size)
        assertEquals("job-60", entries.first().id)

        val serialized = TransferRecoveryStore.serialize(entries)
        val restored = TransferRecoveryStore.deserialize(serialized)
        assertEquals(entries.size, restored.size)
        assertEquals("job-60", restored.first().id)
        assertEquals("Transfer Item 60", restored.first().label)
        assertEquals("I/O error on #60", restored.first().errorMessage)
        assertEquals(60, restored.first().filesVerified)

        // Retry safety rules
        assertTrue(TransferRecoveryStore.canSafelyRetry(TransferMode.COPY, TransferJobStatus.FAILED))
        assertTrue(TransferRecoveryStore.canSafelyRetry(TransferMode.MOVE, TransferJobStatus.CANCELLED))
        assertFalse(TransferRecoveryStore.canSafelyRetry(TransferMode.COPY, TransferJobStatus.COMPLETED))
        assertFalse(TransferRecoveryStore.canSafelyRetry(TransferMode.ZIP_COMPRESS, TransferJobStatus.FAILED))
    }
}

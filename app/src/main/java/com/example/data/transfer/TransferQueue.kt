package com.example.data.transfer

import com.example.data.TransferMode

/**
 * Lifecycle state of an individual transfer job in the multi-job FIFO queue.
 */
enum class TransferJobStatus(val label: String, val isTerminal: Boolean) {
    QUEUED("Queued", isTerminal = false),
    RUNNING("Running", isTerminal = false),
    PAUSED("Paused", isTerminal = false),
    WAITING_CONFLICT("Waiting for Choice", isTerminal = false),
    VERIFYING("Verifying SHA-256", isTerminal = false),
    COMPLETED("Completed", isTerminal = true),
    FAILED("Failed", isTerminal = true),
    CANCELLED("Cancelled", isTerminal = true)
}

/**
 * UI-safe immutable snapshot of a queued, active, or finished transfer job.
 */
data class TransferJobSnapshot(
    val id: String,
    val mode: TransferMode,
    val label: String,
    val destinationLabel: String,
    val itemCount: Int,
    val status: TransferJobStatus = TransferJobStatus.QUEUED,
    val verifySha256: Boolean = false,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.ASK_EVERY_TIME,
    val completedFiles: Int = 0,
    val skippedFiles: Int = 0,
    val verifiedFiles: Int = 0,
    val totalFiles: Int = 0,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val speedMBps: Double = 0.0,
    val elapsedMs: Long = 0L,
    val estimatedRemainingMs: Long? = null,
    val currentFileName: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val completedAtMs: Long? = null,
    val errorMessage: String? = null
) {
    val progressFraction: Float
        get() = when {
            status == TransferJobStatus.COMPLETED -> 1f
            totalBytes > 0L -> (bytesTransferred.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            totalFiles > 0 -> ((completedFiles + skippedFiles).toFloat() / totalFiles.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }

    val isActive: Boolean
        get() = status == TransferJobStatus.RUNNING ||
            status == TransferJobStatus.PAUSED ||
            status == TransferJobStatus.WAITING_CONFLICT ||
            status == TransferJobStatus.VERIFYING

    val canRetry: Boolean
        get() = TransferRecoveryStore.canSafelyRetry(mode, status)
}

/**
 * Pure-Kotlin deterministic FIFO queue state machine for multi-job transfer orchestration.
 */
class TransferQueueStateMachine {

    private val orderedJobs = ArrayList<TransferJobSnapshot>()

    fun snapshot(): List<TransferJobSnapshot> = orderedJobs.toList()

    fun activeJob(): TransferJobSnapshot? = orderedJobs.firstOrNull { it.isActive }

    fun queuedCount(): Int = orderedJobs.count { it.status == TransferJobStatus.QUEUED }

    fun hasActiveOrQueued(): Boolean = orderedJobs.any { !it.status.isTerminal }

    fun nextQueuedJobId(): String? =
        if (activeJob() != null) null
        else orderedJobs.firstOrNull { it.status == TransferJobStatus.QUEUED }?.id

    fun enqueue(job: TransferJobSnapshot): List<TransferJobSnapshot> {
        orderedJobs.add(job)
        return snapshot()
    }

    fun markRunning(jobId: String): List<TransferJobSnapshot> =
        updateJob(jobId) { it.copy(status = TransferJobStatus.RUNNING, errorMessage = null) }

    fun markPaused(jobId: String): List<TransferJobSnapshot> =
        updateJob(jobId) {
            if (it.status == TransferJobStatus.RUNNING || it.status == TransferJobStatus.VERIFYING) {
                it.copy(status = TransferJobStatus.PAUSED, speedMBps = 0.0)
            } else it
        }

    fun markResumed(jobId: String): List<TransferJobSnapshot> =
        updateJob(jobId) {
            if (it.status == TransferJobStatus.PAUSED) it.copy(status = TransferJobStatus.RUNNING) else it
        }

    fun markWaitingConflict(jobId: String, fileName: String): List<TransferJobSnapshot> =
        updateJob(jobId) {
            it.copy(status = TransferJobStatus.WAITING_CONFLICT, currentFileName = fileName, speedMBps = 0.0)
        }

    fun markVerifying(jobId: String, fileName: String): List<TransferJobSnapshot> =
        updateJob(jobId) {
            it.copy(status = TransferJobStatus.VERIFYING, currentFileName = fileName)
        }

    fun updateProgress(
        jobId: String,
        currentFileName: String,
        completedFiles: Int,
        skippedFiles: Int,
        verifiedFiles: Int,
        totalFiles: Int,
        bytesTransferred: Long,
        totalBytes: Long,
        speedMBps: Double,
        elapsedMs: Long,
        estimatedRemainingMs: Long?
    ): List<TransferJobSnapshot> = updateJob(jobId) {
        it.copy(
            currentFileName = currentFileName,
            completedFiles = completedFiles,
            skippedFiles = skippedFiles,
            verifiedFiles = verifiedFiles,
            totalFiles = totalFiles,
            bytesTransferred = bytesTransferred,
            totalBytes = totalBytes,
            speedMBps = speedMBps,
            elapsedMs = elapsedMs,
            estimatedRemainingMs = estimatedRemainingMs
        )
    }

    fun markCompleted(
        jobId: String,
        completedFiles: Int,
        skippedFiles: Int,
        verifiedFiles: Int,
        bytesTransferred: Long,
        elapsedMs: Long,
        completedAtMs: Long = System.currentTimeMillis()
    ): List<TransferJobSnapshot> = updateJob(jobId) {
        it.copy(
            status = TransferJobStatus.COMPLETED,
            completedFiles = completedFiles,
            skippedFiles = skippedFiles,
            verifiedFiles = verifiedFiles,
            bytesTransferred = bytesTransferred,
            elapsedMs = elapsedMs,
            estimatedRemainingMs = 0L,
            speedMBps = 0.0,
            completedAtMs = completedAtMs,
            errorMessage = null
        )
    }

    fun markFailed(
        jobId: String,
        errorMessage: String,
        completedAtMs: Long = System.currentTimeMillis()
    ): List<TransferJobSnapshot> = updateJob(jobId) {
        it.copy(
            status = TransferJobStatus.FAILED,
            speedMBps = 0.0,
            estimatedRemainingMs = null,
            completedAtMs = completedAtMs,
            errorMessage = errorMessage
        )
    }

    fun markCancelled(
        jobId: String,
        reason: String = "Cancelled by user",
        completedAtMs: Long = System.currentTimeMillis()
    ): List<TransferJobSnapshot> = updateJob(jobId) {
        it.copy(
            status = TransferJobStatus.CANCELLED,
            speedMBps = 0.0,
            estimatedRemainingMs = null,
            completedAtMs = completedAtMs,
            errorMessage = reason
        )
    }

    fun removeJob(jobId: String): List<TransferJobSnapshot> {
        orderedJobs.removeAll { it.id == jobId && !it.isActive }
        return snapshot()
    }

    fun clearFinished(): List<TransferJobSnapshot> {
        orderedJobs.removeAll { it.status.isTerminal }
        return snapshot()
    }

    private fun updateJob(
        jobId: String,
        transform: (TransferJobSnapshot) -> TransferJobSnapshot
    ): List<TransferJobSnapshot> {
        val idx = orderedJobs.indexOfFirst { it.id == jobId }
        if (idx >= 0) {
            orderedJobs[idx] = transform(orderedJobs[idx])
        }
        return snapshot()
    }
}

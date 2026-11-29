package com.example.data.transfer

import com.example.data.TransferMode

/**
 * Immutable audit record for a completed, failed, or cancelled transfer job.
 */
data class TransferHistoryEntry(
    val id: String,
    val mode: TransferMode,
    val label: String,
    val destinationLabel: String,
    val status: TransferJobStatus,
    val filesTransferred: Int,
    val filesSkipped: Int,
    val filesVerified: Int,
    val bytesTransferred: Long,
    val timestampMs: Long,
    val durationMs: Long,
    val errorMessage: String? = null
)

/**
 * Pure-Kotlin transfer history persistence serializer and retry safety policy.
 *
 * Enforces Section 22 accountability:
 * - Never silently auto-retries failed/cancelled operations.
 * - Allows explicit user-initiated retry of failed/cancelled COPY/MOVE jobs cleanly.
 */
object TransferRecoveryStore {

    const val MAX_HISTORY_ENTRIES = 50
    private const val RECORD_SEP = "\n"
    private const val FIELD_SEP = "\t"

    fun canSafelyRetry(mode: TransferMode, status: TransferJobStatus): Boolean {
        if (status != TransferJobStatus.FAILED && status != TransferJobStatus.CANCELLED) {
            return false
        }
        return mode == TransferMode.COPY || mode == TransferMode.MOVE
    }

    fun fromJobSnapshot(
        job: TransferJobSnapshot,
        timestampMs: Long = job.completedAtMs ?: System.currentTimeMillis()
    ): TransferHistoryEntry {
        return TransferHistoryEntry(
            id = job.id,
            mode = job.mode,
            label = job.label,
            destinationLabel = job.destinationLabel,
            status = job.status,
            filesTransferred = job.completedFiles,
            filesSkipped = job.skippedFiles,
            filesVerified = job.verifiedFiles,
            bytesTransferred = job.bytesTransferred,
            timestampMs = timestampMs,
            durationMs = job.elapsedMs,
            errorMessage = job.errorMessage
        )
    }

    fun appendEntry(
        current: List<TransferHistoryEntry>,
        entry: TransferHistoryEntry,
        maxEntries: Int = MAX_HISTORY_ENTRIES
    ): List<TransferHistoryEntry> {
        val deduplicated = current.filterNot { it.id == entry.id }
        return (listOf(entry) + deduplicated).take(maxEntries.coerceAtLeast(1))
    }

    fun serialize(entries: List<TransferHistoryEntry>): String {
        return entries.take(MAX_HISTORY_ENTRIES).joinToString(RECORD_SEP) { e ->
            listOf(
                sanitize(e.id),
                e.mode.name,
                sanitize(e.label),
                sanitize(e.destinationLabel),
                e.status.name,
                e.filesTransferred.toString(),
                e.filesSkipped.toString(),
                e.filesVerified.toString(),
                e.bytesTransferred.toString(),
                e.timestampMs.toString(),
                e.durationMs.toString(),
                sanitize(e.errorMessage.orEmpty())
            ).joinToString(FIELD_SEP)
        }
    }

    fun deserialize(raw: String): List<TransferHistoryEntry> {
        if (raw.isBlank()) return emptyList()
        return raw.split(RECORD_SEP)
            .mapNotNull { line ->
                val parts = line.split(FIELD_SEP)
                if (parts.size < 11) return@mapNotNull null
                val mode = TransferMode.entries.firstOrNull { it.name == parts[1] } ?: return@mapNotNull null
                val status = TransferJobStatus.entries.firstOrNull { it.name == parts[4] } ?: return@mapNotNull null
                TransferHistoryEntry(
                    id = parts[0],
                    mode = mode,
                    label = parts[2],
                    destinationLabel = parts[3],
                    status = status,
                    filesTransferred = parts[5].toIntOrNull() ?: 0,
                    filesSkipped = parts[6].toIntOrNull() ?: 0,
                    filesVerified = parts[7].toIntOrNull() ?: 0,
                    bytesTransferred = parts[8].toLongOrNull() ?: 0L,
                    timestampMs = parts[9].toLongOrNull() ?: 0L,
                    durationMs = parts[10].toLongOrNull() ?: 0L,
                    errorMessage = parts.getOrNull(11)?.takeIf { it.isNotBlank() }
                )
            }
            .take(MAX_HISTORY_ENTRIES)
    }

    private fun sanitize(input: String): String =
        input.replace(FIELD_SEP, " ").replace(RECORD_SEP, " ").replace("\r", " ").trim()

    fun serializeCheckpoint(checkpoint: InterruptedTransferCheckpoint?): String {
        if (checkpoint == null) return ""
        return listOf(
            sanitize(checkpoint.jobId),
            checkpoint.mode.name,
            sanitize(checkpoint.label),
            sanitize(checkpoint.destinationUriString),
            sanitize(checkpoint.destinationLabel),
            checkpoint.completedFiles.toString(),
            checkpoint.totalFiles.toString(),
            checkpoint.bytesTransferred.toString(),
            checkpoint.totalBytes.toString(),
            checkpoint.startedAtMs.toString(),
            checkpoint.verifySha256.toString(),
            checkpoint.conflictPolicy.name
        ).joinToString(FIELD_SEP)
    }

    fun deserializeCheckpoint(raw: String): InterruptedTransferCheckpoint? {
        if (raw.isBlank()) return null
        val parts = raw.split(FIELD_SEP)
        if (parts.size < 10) return null
        val mode = TransferMode.entries.firstOrNull { it.name == parts[1] } ?: return null
        val policy = parts.getOrNull(11)
            ?.let { name -> ConflictPolicy.entries.firstOrNull { it.name == name } }
            ?: ConflictPolicy.ASK_EVERY_TIME
        return InterruptedTransferCheckpoint(
            jobId = parts[0],
            mode = mode,
            label = parts[2],
            destinationUriString = parts[3],
            destinationLabel = parts[4],
            completedFiles = parts[5].toIntOrNull() ?: 0,
            totalFiles = parts[6].toIntOrNull() ?: 0,
            bytesTransferred = parts[7].toLongOrNull() ?: 0L,
            totalBytes = parts[8].toLongOrNull() ?: 0L,
            startedAtMs = parts[9].toLongOrNull() ?: 0L,
            verifySha256 = parts.getOrNull(10)?.toBooleanStrictOrNull() ?: false,
            conflictPolicy = policy
        )
    }
}

/**
 * Lightweight persisted checkpoint written while a transfer job is active and cleared
 * immediately on normal completion, cancellation, or error. If present at next launch,
 * the OS terminated the process mid-transfer; UI offers explicit user review/dismissal
 * without silently re-running destructive operations.
 */
data class InterruptedTransferCheckpoint(
    val jobId: String,
    val mode: TransferMode,
    val label: String,
    val destinationUriString: String,
    val destinationLabel: String,
    val completedFiles: Int,
    val totalFiles: Int,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val startedAtMs: Long,
    val verifySha256: Boolean = false,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.ASK_EVERY_TIME
)

/**
 * Pure-Kotlin path/document-ID hierarchy guard preventing infinite recursive transfers
 * when a directory is copied or moved into itself or any descendant on SAF volumes.
 */
object TransferPathSafety {
    fun isSameOrDescendantSafDocId(sourceDocId: String, destDocId: String): Boolean {
        val src = sourceDocId.trimEnd('/')
        val dst = destDocId.trimEnd('/')
        if (src.isEmpty() || dst.isEmpty()) return false
        if (src == dst) return true
        // Handle root volume docIds like "primary:" where children are "primary:Folder/Sub"
        if (src.endsWith(":")) {
            return dst.startsWith(src)
        }
        return dst.startsWith("$src/")
    }
}


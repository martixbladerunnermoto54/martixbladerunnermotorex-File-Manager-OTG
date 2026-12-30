package com.example.data.automation

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class QueueJobKind(val label: String) {
    COPY("Copy"),
    MOVE("Move"),
    COMPRESS("Compress"),
    EXTRACT("Extract"),
    VERIFY("Verify"),
    DOWNLOAD("Download"),
    BACKUP("Backup"),
    BATCH_RENAME("Batch Rename"),
    DELETE("Delete")
}

enum class QueueJobStatus(val label: String) {
    QUEUED("Queued"),
    RUNNING("Running"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled"),
    RECOVERABLE("Interrupted — Recoverable")
}

@Immutable
data class TransferJobRecord(
    val id: String = UUID.randomUUID().toString().take(8),
    val kind: QueueJobKind,
    val title: String,
    val sourceLabel: String = "",
    val targetLabel: String = "",
    val status: QueueJobStatus = QueueJobStatus.QUEUED,
    val bytesDone: Long = 0L,
    val bytesTotal: Long = 0L,
    val summary: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val progressFraction: Float
        get() = if (bytesTotal > 0L) (bytesDone.toFloat() / bytesTotal.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Thread-safe, crash-safe Transfer Queue & Operation History engine.
 * Uses ConcurrentHashMap + synchronized atomic journal writes so parallel jobs
 * never corrupt persisted history or race on cancellation.
 */
class TransferQueueEngine(context: Context) {
    private val journalFile = File(context.applicationContext.filesDir, "transfer_journal.json")
    private val journalLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val _jobs = MutableStateFlow(loadPersistedJobs())
    val jobs: StateFlow<List<TransferJobRecord>> = _jobs.asStateFlow()

    fun enqueueAndRun(
        kind: QueueJobKind,
        title: String,
        sourceLabel: String = "",
        targetLabel: String = "",
        bytesTotal: Long = 0L,
        work: suspend (updateProgress: (done: Long, total: Long, statusNote: String) -> Unit) -> String
    ): String {
        val record = TransferJobRecord(
            kind = kind,
            title = title,
            sourceLabel = sourceLabel,
            targetLabel = targetLabel,
            status = QueueJobStatus.RUNNING,
            bytesTotal = bytesTotal
        )
        upsert(record)
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var lastPersistMs = 0L
            try {
                val summary = work { done, total, note ->
                    val now = System.currentTimeMillis()
                    updateJob(record.id, persistNow = (now - lastPersistMs >= 400L)) { cur ->
                        cur.copy(
                            status = QueueJobStatus.RUNNING,
                            bytesDone = done,
                            bytesTotal = if (total > 0L) total else cur.bytesTotal,
                            summary = note,
                            updatedAtMs = now
                        )
                    }
                    if (now - lastPersistMs >= 400L) lastPersistMs = now
                }
                updateJob(record.id, persistNow = true) { cur ->
                    cur.copy(
                        status = QueueJobStatus.COMPLETED,
                        bytesDone = if (cur.bytesTotal > 0L) cur.bytesTotal else cur.bytesDone,
                        summary = summary,
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
            } catch (_: CancellationException) {
                updateJob(record.id, persistNow = true) { cur ->
                    cur.copy(
                        status = QueueJobStatus.CANCELLED,
                        summary = "Cancelled by user.",
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
            } catch (e: Throwable) {
                updateJob(record.id, persistNow = true) { cur ->
                    cur.copy(
                        status = QueueJobStatus.FAILED,
                        summary = e.message ?: "Operation failed.",
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
            } finally {
                activeJobs.remove(record.id)
            }
        }
        activeJobs[record.id] = job
        job.start()
        return record.id
    }

    fun recordCompleted(kind: QueueJobKind, title: String, summary: String, bytesTotal: Long = 0L) {
        upsert(
            TransferJobRecord(
                kind = kind,
                title = title,
                status = QueueJobStatus.COMPLETED,
                bytesDone = bytesTotal,
                bytesTotal = bytesTotal,
                summary = summary
            )
        )
    }

    fun cancel(jobId: String) {
        activeJobs[jobId]?.cancel()
    }

    fun dismiss(jobId: String) {
        if (activeJobs.containsKey(jobId)) return
        var snapshot: List<TransferJobRecord> = emptyList()
        _jobs.update { list ->
            list.filterNot { it.id == jobId }.also { snapshot = it }
        }
        persist(snapshot)
    }

    fun clearFinished() {
        var snapshot: List<TransferJobRecord> = emptyList()
        _jobs.update { list ->
            list.filter { it.status == QueueJobStatus.RUNNING || it.status == QueueJobStatus.QUEUED }.also { snapshot = it }
        }
        persist(snapshot)
    }

    private fun upsert(record: TransferJobRecord) {
        var snapshot: List<TransferJobRecord> = emptyList()
        _jobs.update { list ->
            (listOf(record) + list.filterNot { it.id == record.id }).take(MAX_HISTORY).also { snapshot = it }
        }
        persist(snapshot)
    }

    private fun updateJob(id: String, persistNow: Boolean, transform: (TransferJobRecord) -> TransferJobRecord) {
        var snapshot: List<TransferJobRecord> = emptyList()
        _jobs.update { list ->
            list.map { if (it.id == id) transform(it) else it }.also { snapshot = it }
        }
        if (persistNow) persist(snapshot)
    }

    private fun loadPersistedJobs(): List<TransferJobRecord> = synchronized(journalLock) {
        runCatching {
            if (!journalFile.exists()) return@synchronized emptyList()
            val arr = JSONArray(journalFile.readText(Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val rawStatus = o.optString("status", QueueJobStatus.COMPLETED.name)
                    val parsedStatus = runCatching { QueueJobStatus.valueOf(rawStatus) }.getOrDefault(QueueJobStatus.FAILED)
                    val recoveredStatus = if (parsedStatus == QueueJobStatus.RUNNING || parsedStatus == QueueJobStatus.QUEUED) {
                        QueueJobStatus.RECOVERABLE
                    } else parsedStatus
                    add(
                        TransferJobRecord(
                            id = o.optString("id"),
                            kind = runCatching { QueueJobKind.valueOf(o.optString("kind")) }.getOrDefault(QueueJobKind.COPY),
                            title = o.optString("title"),
                            sourceLabel = o.optString("source"),
                            targetLabel = o.optString("target"),
                            status = recoveredStatus,
                            bytesDone = o.optLong("bytesDone"),
                            bytesTotal = o.optLong("bytesTotal"),
                            summary = if (recoveredStatus == QueueJobStatus.RECOVERABLE) "Interrupted before completion. Safe to retry or clear." else o.optString("summary"),
                            createdAtMs = o.optLong("createdAtMs"),
                            updatedAtMs = o.optLong("updatedAtMs")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<TransferJobRecord>) = synchronized(journalLock) {
        runCatching {
            val arr = JSONArray()
            list.take(MAX_HISTORY).forEach { j ->
                arr.put(
                    JSONObject()
                        .put("id", j.id)
                        .put("kind", j.kind.name)
                        .put("title", j.title)
                        .put("source", j.sourceLabel)
                        .put("target", j.targetLabel)
                        .put("status", j.status.name)
                        .put("bytesDone", j.bytesDone)
                        .put("bytesTotal", j.bytesTotal)
                        .put("summary", j.summary)
                        .put("createdAtMs", j.createdAtMs)
                        .put("updatedAtMs", j.updatedAtMs)
                )
            }
            val tmp = File(journalFile.parentFile, ".transfer_journal_${System.nanoTime()}.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(journalFile)) {
                journalFile.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    companion object {
        private const val MAX_HISTORY = 80
    }
}

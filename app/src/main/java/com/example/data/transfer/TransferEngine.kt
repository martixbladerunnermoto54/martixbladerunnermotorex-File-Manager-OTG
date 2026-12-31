package com.example.data.transfer

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import com.example.data.storage.OtgVolumeEngine
import com.example.data.storage.PreflightCheckResult
import com.example.data.storage.StorageAccessCoordinator
import com.example.data.storage.StorageSafetyHelpers
import com.example.data.storage.TransferPreflightValidator
import com.example.data.storage.UniversalStorageRouter
import com.example.data.storage.UsbBlockStorageEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Parameterized transfer request enqueued into [TransferEngine].
 */
data class TransferRequest(
    val id: String = UUID.randomUUID().toString(),
    val items: List<FileItem>,
    val destinationDirUri: Uri,
    val destinationLabel: String,
    val mode: TransferMode,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.ASK_EVERY_TIME,
    val verifySha256: Boolean = false
)

/**
 * Enterprise-grade offline File Transfer Engine supporting:
 * - Multi-job FIFO queue with live progress, speed, elapsed time, and ETA
 * - Cooperative pause / resume & safe cancellation between 64 KB buffered chunks
 * - Interactive & policy-based conflict resolution (Replace / Skip / Keep Both / Ask + Apply to all)
 * - Optional single-pass source SHA-256 + destination read-back integrity verification
 * - Atomic temporary-file writes & automatic partial-file cleanup on failure/cancel/unplug
 * - Strict move safety (source files & folders are never deleted unless write + verification succeed
 *   and no child items were skipped)
 * - Explicit user-triggered retry of failed or cancelled jobs (never silent auto-retry)
 */
class TransferEngine(
    context: Context,
    private val volumeEngine: OtgVolumeEngine,
    private val storageCoordinator: StorageAccessCoordinator,
    private val scope: CoroutineScope,
    private val onJobTerminal: (TransferJobSnapshot, TransferHistoryEntry) -> Unit,
    private val onNotice: (String) -> Unit,
    private val onCheckpointUpdate: (InterruptedTransferCheckpoint?) -> Unit = {}
) {
    private val appContext: Context = context.applicationContext
    private val resolver = appContext.contentResolver
    private val queueLock = Any()
    private val queueMachine = TransferQueueStateMachine()
    private val requestStore = ConcurrentHashMap<String, TransferRequest>()

    private val _queueJobs = MutableStateFlow<List<TransferJobSnapshot>>(emptyList())
    val queueJobs: StateFlow<List<TransferJobSnapshot>> = _queueJobs.asStateFlow()

    private val _activeProgress = MutableStateFlow(TransferProgressState())
    val activeProgress: StateFlow<TransferProgressState> = _activeProgress.asStateFlow()

    private val _pendingConflict = MutableStateFlow<ConflictPrompt?>(null)
    val pendingConflict: StateFlow<ConflictPrompt?> = _pendingConflict.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    @Volatile
    private var conflictDeferred: CompletableDeferred<ConflictResolution>? = null

    @Volatile
    private var activeRunnerJob: Job? = null

    @Volatile
    private var activeJobId: String? = null

    init {
        TransferServiceCoordinator.attachCallbacks(
            onTogglePause = ::togglePauseActive,
            onCancel = { cancelActive("Cancelled from notification") }
        )
    }

    fun hasActiveTransfer(): Boolean = synchronized(queueLock) { activeRunnerJob?.isActive == true }

    fun enqueue(request: TransferRequest): String {
        if (request.items.isEmpty()) return request.id
        requestStore[request.id] = request

        val itemSummary = if (request.items.size == 1) {
            request.items.first().name
        } else {
            "${request.items.size} items"
        }
        val verb = if (request.mode == TransferMode.MOVE) "Move" else "Copy"
        val snapshot = TransferJobSnapshot(
            id = request.id,
            mode = request.mode,
            label = "$verb $itemSummary",
            destinationLabel = request.destinationLabel.ifBlank { "Destination" },
            itemCount = request.items.size,
            status = TransferJobStatus.QUEUED,
            verifySha256 = request.verifySha256,
            conflictPolicy = request.conflictPolicy,
            totalFiles = request.items.size
        )

        val wasBusy: Boolean
        synchronized(queueLock) {
            wasBusy = queueMachine.activeJob() != null
            _queueJobs.value = queueMachine.enqueue(snapshot)
        }
        if (wasBusy) {
            onNotice("Queued: ${snapshot.label} → ${snapshot.destinationLabel}")
        }
        pumpNextJobIfIdle()
        return request.id
    }

    fun pauseActive() {
        val jobId = activeJobId ?: return
        _isPaused.value = true
        synchronized(queueLock) {
            _queueJobs.value = queueMachine.markPaused(jobId)
        }
        TransferServiceCoordinator.publishProgress(
            context = appContext,
            state = _activeProgress.value,
            isPaused = true,
            forceUpdate = true
        )
    }

    fun resumeActive() {
        val jobId = activeJobId ?: return
        _isPaused.value = false
        synchronized(queueLock) {
            _queueJobs.value = queueMachine.markResumed(jobId)
        }
        TransferServiceCoordinator.publishProgress(
            context = appContext,
            state = _activeProgress.value,
            isPaused = false,
            forceUpdate = true
        )
    }

    fun togglePauseActive() {
        if (_isPaused.value) resumeActive() else pauseActive()
    }

    fun resolveConflict(resolution: ConflictResolution) {
        val deferred = conflictDeferred
        conflictDeferred = null
        _pendingConflict.value = null
        deferred?.complete(resolution)
    }

    fun cancelActive(reason: String = "Cancelled by user") {
        conflictDeferred?.complete(ConflictResolution(ConflictAction.CANCEL_TRANSFER, applyToAll = false))
        conflictDeferred = null
        _pendingConflict.value = null
        _isPaused.value = false
        activeRunnerJob?.cancel(CancellationException(reason))
    }

    fun cancelOrRemoveJob(jobId: String) {
        if (activeJobId == jobId && activeRunnerJob?.isActive == true) {
            cancelActive("Cancelled by user")
            return
        }
        val cancelledSnapshot: TransferJobSnapshot?
        synchronized(queueLock) {
            val current = queueMachine.snapshot().firstOrNull { it.id == jobId }
            if (current != null && current.status == TransferJobStatus.QUEUED) {
                _queueJobs.value = queueMachine.markCancelled(jobId, "Removed from queue")
                cancelledSnapshot = _queueJobs.value.firstOrNull { it.id == jobId }
            } else {
                _queueJobs.value = queueMachine.removeJob(jobId)
                requestStore.remove(jobId)
                cancelledSnapshot = null
            }
        }
        if (cancelledSnapshot != null) {
            onJobTerminal(cancelledSnapshot, TransferRecoveryStore.fromJobSnapshot(cancelledSnapshot))
        }
    }

    /**
     * Explicitly retries a failed or cancelled job on user action.
     * Never called automatically.
     */
    fun retryJob(jobId: String): Boolean {
        val original = requestStore[jobId] ?: return false
        val existingSnap = synchronized(queueLock) {
            queueMachine.snapshot().firstOrNull { it.id == jobId }
        } ?: return false
        if (!TransferRecoveryStore.canSafelyRetry(existingSnap.mode, existingSnap.status)) {
            return false
        }
        val freshRequest = original.copy(id = UUID.randomUUID().toString())
        enqueue(freshRequest)
        onNotice("Retrying ${existingSnap.label} → ${existingSnap.destinationLabel}")
        return true
    }

    fun clearFinishedJobs() {
        synchronized(queueLock) {
            val remaining = queueMachine.clearFinished()
            _queueJobs.value = remaining
            val activeIds = remaining.map { it.id }.toSet()
            requestStore.keys.removeAll { it !in activeIds }
        }
    }

    fun shutdown() {
        cancelActive("Engine shut down")
        TransferServiceCoordinator.stopIfRunning(appContext)
        TransferServiceCoordinator.detachCallbacks()
    }

    private fun pumpNextJobIfIdle() {
        val nextId = synchronized(queueLock) {
            if (activeRunnerJob?.isActive == true) return
            queueMachine.nextQueuedJobId()
        } ?: run {
            TransferServiceCoordinator.stopIfRunning(appContext)
            return
        }

        val request = requestStore[nextId] ?: run {
            synchronized(queueLock) {
                _queueJobs.value = queueMachine.markFailed(nextId, "Transfer request payload unavailable.")
            }
            pumpNextJobIfIdle()
            return
        }

        val startedAtWallMs = System.currentTimeMillis()
        val initialSnap = synchronized(queueLock) {
            activeJobId = nextId
            _isPaused.value = false
            _queueJobs.value = queueMachine.markRunning(nextId)
            _queueJobs.value.firstOrNull { it.id == nextId }
        }
        if (initialSnap != null) {
            onCheckpointUpdate(
                InterruptedTransferCheckpoint(
                    jobId = request.id,
                    mode = request.mode,
                    label = initialSnap.label,
                    destinationUriString = request.destinationDirUri.toString(),
                    destinationLabel = request.destinationLabel.ifBlank { "Destination" },
                    completedFiles = 0,
                    totalFiles = request.items.size,
                    bytesTransferred = 0L,
                    totalBytes = 0L,
                    startedAtMs = startedAtWallMs,
                    verifySha256 = request.verifySha256,
                    conflictPolicy = request.conflictPolicy
                )
            )
        }

        val runner = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val outcome = executeRequest(request)
                val finalSnap = synchronized(queueLock) {
                    _queueJobs.value = queueMachine.markCompleted(
                        jobId = nextId,
                        completedFiles = outcome.completedFiles,
                        skippedFiles = outcome.skippedFiles,
                        verifiedFiles = outcome.verifiedFiles,
                        bytesTransferred = outcome.bytesTransferred,
                        elapsedMs = outcome.elapsedMs
                    )
                    _queueJobs.value.firstOrNull { it.id == nextId }
                }
                _activeProgress.value = TransferProgressState(isActive = false)
                TransferServiceCoordinator.publishTerminalResult(
                    context = appContext,
                    mode = request.mode,
                    status = TransferTerminalStatus.COMPLETED,
                    completedFiles = outcome.completedFiles,
                    skippedFiles = outcome.skippedFiles
                )
                if (finalSnap != null) {
                    val verb = if (request.mode == TransferMode.MOVE) "Moved" else "Copied"
                    val verifiedSuffix = if (request.verifySha256 && outcome.verifiedFiles > 0) {
                        " • ${outcome.verifiedFiles} SHA-256 verified"
                    } else ""
                    val skippedSuffix = if (outcome.skippedFiles > 0) {
                        " • ${outcome.skippedFiles} skipped"
                    } else ""
                    onNotice("$verb ${outcome.completedFiles} file(s)$verifiedSuffix$skippedSuffix")
                    onJobTerminal(finalSnap, TransferRecoveryStore.fromJobSnapshot(finalSnap))
                }
            } catch (ce: CancellationException) {
                val reason = ce.message?.takeIf { it.isNotBlank() } ?: "Cancelled by user"
                val finalSnap = synchronized(queueLock) {
                    _queueJobs.value = queueMachine.markCancelled(nextId, reason)
                    _queueJobs.value.firstOrNull { it.id == nextId }
                }
                _activeProgress.value = TransferProgressState(isActive = false)
                _pendingConflict.value = null
                conflictDeferred = null
                TransferServiceCoordinator.publishTerminalResult(
                    context = appContext,
                    mode = request.mode,
                    status = TransferTerminalStatus.CANCELLED,
                    completedFiles = finalSnap?.completedFiles ?: 0,
                    skippedFiles = finalSnap?.skippedFiles ?: 0
                )
                onNotice("Transfer cancelled — partial files removed safely")
                if (finalSnap != null) {
                    onJobTerminal(finalSnap, TransferRecoveryStore.fromJobSnapshot(finalSnap))
                }
            } catch (t: Throwable) {
                val explained = storageCoordinator.explainStorageError(t, request.destinationDirUri.toString())
                val finalSnap = synchronized(queueLock) {
                    _queueJobs.value = queueMachine.markFailed(nextId, explained)
                    _queueJobs.value.firstOrNull { it.id == nextId }
                }
                _activeProgress.value = TransferProgressState(isActive = false)
                _pendingConflict.value = null
                conflictDeferred = null
                TransferServiceCoordinator.publishTerminalResult(
                    context = appContext,
                    mode = request.mode,
                    status = TransferTerminalStatus.FAILED,
                    completedFiles = finalSnap?.completedFiles ?: 0,
                    skippedFiles = finalSnap?.skippedFiles ?: 0,
                    errorMessage = explained
                )
                onNotice("Transfer failed: $explained")
                if (finalSnap != null) {
                    onJobTerminal(finalSnap, TransferRecoveryStore.fromJobSnapshot(finalSnap))
                }
            } finally {
                onCheckpointUpdate(null)
                synchronized(queueLock) {
                    _isPaused.value = false
                    activeJobId = null
                    activeRunnerJob = null
                }
                pumpNextJobIfIdle()
            }
        }
        synchronized(queueLock) {
            activeRunnerJob = runner
        }
        runner.start()
    }

    private data class ExecutionOutcome(
        val completedFiles: Int,
        val skippedFiles: Int,
        val verifiedFiles: Int,
        val bytesTransferred: Long,
        val elapsedMs: Long
    )

    private suspend fun executeRequest(request: TransferRequest): ExecutionOutcome = withContext(Dispatchers.IO) {
        val destCaps = volumeEngine.detectCapabilities(request.destinationDirUri)
        if (!destCaps.canWrite) {
            throw IOException("Destination is read-only (${destCaps.providerName}).")
        }

        // 1. Recursive scan to compute exact totals and enforce FAT32 single-file ceiling on every file
        val individualFilesForPreflight = mutableListOf<Pair<String, Long>>()
        var totalFilesCount = 0
        var totalBytesCount = 0L
        val scannedDirs = HashSet<String>()

        suspend fun scanRecursive(entry: FileItem) {
            coroutineContext.ensureActive()
            if (entry.isDirectory) {
                if (!scannedDirs.add(entry.uri.toString())) return
                val children = volumeEngine.listFiles(entry.uri).getOrDefault(emptyList())
                for (child in children) scanRecursive(child)
            } else {
                totalFilesCount++
                val sz = entry.sizeBytes.coerceAtLeast(0L)
                totalBytesCount = TransferPreflightValidator.saturatedAdd(totalBytesCount, sz)
                individualFilesForPreflight.add(entry.name to sz)
            }
        }
        for (item in request.items) scanRecursive(item)

        val destAvail = volumeEngine.queryStorageUsage(request.destinationDirUri, "")?.availableBytes
        if (individualFilesForPreflight.isNotEmpty()) {
            when (
                val check = TransferPreflightValidator.validate(
                    files = individualFilesForPreflight,
                    destinationCapabilities = destCaps,
                    destinationAvailableBytes = destAvail,
                    safetyMarginBytes = TransferPreflightValidator.FREE_SPACE_SAFETY_MARGIN_BYTES
                )
            ) {
                is PreflightCheckResult.Failed -> throw IOException("${check.title}: ${check.message}")
                is PreflightCheckResult.Passed -> check.warningMessage?.let { onNotice(it) }
            }
        }

        val totalFiles = totalFilesCount.coerceAtLeast(1)
        val totalBytes = totalBytesCount
        val conflictSession = ConflictSession(request.conflictPolicy)
        val safDirHandleCache = HashMap<String, DocumentFile>()
        val safChildrenCache = HashMap<String, MutableMap<String, DocumentFile>>()
        val startMs = SystemClock.elapsedRealtime()
        var lastProgressEmitMs = 0L

        var completedFiles = 0
        var skippedFiles = 0
        var verifiedFiles = 0
        var bytesTransferred = 0L

        fun emitProgress(currentName: String, forceStatusRunning: Boolean = false) {
            val nowMs = SystemClock.elapsedRealtime()
            val isTerminalTick = (completedFiles + skippedFiles) >= totalFiles
            if (!forceStatusRunning && !isTerminalTick && lastProgressEmitMs > 0L && (nowMs - lastProgressEmitMs) < PROGRESS_THROTTLE_MS) {
                return
            }
            lastProgressEmitMs = nowMs
            val elapsedMs = (nowMs - startMs).coerceAtLeast(1L)
            val bytesPerSec = bytesTransferred / (elapsedMs / 1000.0)
            val mbps = if (_isPaused.value) 0.0 else bytesPerSec / (1024.0 * 1024.0)
            val etaMs = if (!_isPaused.value && totalBytes > bytesTransferred && bytesPerSec > 1024.0) {
                (((totalBytes - bytesTransferred) / bytesPerSec) * 1000.0).toLong()
            } else null

            val progressState = TransferProgressState(
                isActive = true,
                mode = request.mode,
                currentFileName = currentName,
                completedFiles = completedFiles,
                totalFiles = totalFiles,
                bytesTransferred = bytesTransferred,
                totalBytes = totalBytes,
                speedMBps = mbps,
                elapsedMs = elapsedMs,
                estimatedRemainingMs = etaMs
            )
            _activeProgress.value = progressState
            TransferServiceCoordinator.publishProgress(
                context = appContext,
                state = progressState,
                isPaused = _isPaused.value,
                forceUpdate = forceStatusRunning || isTerminalTick
            )

            synchronized(queueLock) {
                if (forceStatusRunning && !_isPaused.value) {
                    queueMachine.markRunning(request.id)
                }
                _queueJobs.value = queueMachine.updateProgress(
                    jobId = request.id,
                    currentFileName = currentName,
                    completedFiles = completedFiles,
                    skippedFiles = skippedFiles,
                    verifiedFiles = verifiedFiles,
                    totalFiles = totalFiles,
                    bytesTransferred = bytesTransferred,
                    totalBytes = totalBytes,
                    speedMBps = mbps,
                    elapsedMs = elapsedMs,
                    estimatedRemainingMs = etaMs
                )
            }
        }

        suspend fun awaitIfPaused() {
            coroutineContext.ensureActive()
            if (_isPaused.value) {
                _isPaused.first { !it }
                coroutineContext.ensureActive()
            }
        }

        suspend fun askConflict(prompt: ConflictPrompt): ConflictResolution {
            val deferred = CompletableDeferred<ConflictResolution>()
            conflictDeferred = deferred
            _pendingConflict.value = prompt
            synchronized(queueLock) {
                _queueJobs.value = queueMachine.markWaitingConflict(request.id, prompt.sourceName)
            }
            val decision = try {
                deferred.await()
            } finally {
                conflictDeferred = null
                _pendingConflict.value = null
            }
            synchronized(queueLock) {
                if (!_isPaused.value) {
                    _queueJobs.value = queueMachine.markRunning(request.id)
                }
            }
            return decision
        }

        /**
         * Returns true if the entire subtree was transferred without skips (safe to delete source on MOVE).
         */
        suspend fun transferEntry(item: FileItem, targetDirUri: Uri): Boolean {
            awaitIfPaused()
            val safeName = FileFormatting.sanitizeName(item.name)

            // Guard against copying/moving a directory into itself or its own descendant
            if (item.isDirectory && isSameOrDescendantDirectory(item.uri, targetDirUri)) {
                throw IOException("Cannot transfer folder \"$safeName\" into itself.")
            }

            // Fast-path: Atomic O(1) rename/move when moving within the same local filesystem or same USB partition
            if (request.mode == TransferMode.MOVE) {
                val atomicHandled = tryAtomicSameFsMove(
                    item = item,
                    safeName = safeName,
                    targetDirUri = targetDirUri,
                    request = request,
                    conflictSession = conflictSession,
                    askConflict = ::askConflict,
                    onMoved = { movedBytes ->
                        bytesTransferred = TransferPreflightValidator.saturatedAdd(bytesTransferred, movedBytes)
                        completedFiles++
                        emitProgress(safeName, forceStatusRunning = true)
                    },
                    onSkipped = {
                        skippedFiles++
                        emitProgress(safeName, forceStatusRunning = true)
                    }
                )
                if (atomicHandled != null) return atomicHandled
            }

            if (item.isDirectory) {
                val childDestUri = ensureChildDirectory(targetDirUri, safeName, safDirHandleCache, safChildrenCache)
                val children = volumeEngine.listFiles(item.uri).getOrThrow()
                var allChildrenTransferred = true
                for (child in children) {
                    val movedOk = transferEntry(child, childDestUri)
                    if (!movedOk) allChildrenTransferred = false
                }
                if (request.mode == TransferMode.MOVE && allChildrenTransferred) {
                    val remaining = volumeEngine.listFiles(item.uri).getOrDefault(emptyList())
                    if (remaining.isEmpty()) {
                        val deleted = volumeEngine.delete(listOf(item)).getOrDefault(0)
                        if (deleted <= 0) {
                            onNotice("Moved contents of \"$safeName\", but source folder could not be removed.")
                            return false
                        }
                    } else {
                        return false
                    }
                }
                return allChildrenTransferred
            }

            emitProgress(safeName)

            when (targetDirUri.scheme) {
                "file" -> return transferSingleToLocalFile(
                    item = item,
                    safeName = safeName,
                    targetDirUri = targetDirUri,
                    request = request,
                    conflictSession = conflictSession,
                    askConflict = ::askConflict,
                    awaitIfPaused = ::awaitIfPaused,
                    onBytesRead = { delta ->
                        bytesTransferred = TransferPreflightValidator.saturatedAdd(bytesTransferred, delta.toLong())
                    },
                    onProgressTick = { name -> emitProgress(name) },
                    onVerifying = { name ->
                        synchronized(queueLock) {
                            _queueJobs.value = queueMachine.markVerifying(request.id, name)
                        }
                    },
                    onFileCompleted = { verified ->
                        completedFiles++
                        if (verified) verifiedFiles++
                        emitProgress(safeName)
                    },
                    onFileSkipped = {
                        skippedFiles++
                        emitProgress(safeName)
                    }
                )
                UsbBlockStorageEngine.USB_SCHEME -> return transferSingleToUsb(
                    item = item,
                    safeName = safeName,
                    targetDirUri = targetDirUri,
                    request = request,
                    conflictSession = conflictSession,
                    askConflict = ::askConflict,
                    awaitIfPaused = ::awaitIfPaused,
                    onBytesRead = { delta ->
                        bytesTransferred = TransferPreflightValidator.saturatedAdd(bytesTransferred, delta.toLong())
                    },
                    onProgressTick = { name -> emitProgress(name) },
                    onVerifying = { name ->
                        synchronized(queueLock) {
                            _queueJobs.value = queueMachine.markVerifying(request.id, name)
                        }
                    },
                    onFileCompleted = { verified ->
                        completedFiles++
                        if (verified) verifiedFiles++
                        emitProgress(safeName)
                    },
                    onFileSkipped = {
                        skippedFiles++
                        emitProgress(safeName)
                    }
                )
                else -> return transferSingleToSaf(
                    item = item,
                    safeName = safeName,
                    targetDirUri = targetDirUri,
                    request = request,
                    conflictSession = conflictSession,
                    safDirHandleCache = safDirHandleCache,
                    safChildrenCache = safChildrenCache,
                    askConflict = ::askConflict,
                    awaitIfPaused = ::awaitIfPaused,
                    onBytesRead = { delta ->
                        bytesTransferred = TransferPreflightValidator.saturatedAdd(bytesTransferred, delta.toLong())
                    },
                    onProgressTick = { name -> emitProgress(name) },
                    onVerifying = { name ->
                        synchronized(queueLock) {
                            _queueJobs.value = queueMachine.markVerifying(request.id, name)
                        }
                    },
                    onFileCompleted = { verified ->
                        completedFiles++
                        if (verified) verifiedFiles++
                        emitProgress(safeName)
                    },
                    onFileSkipped = {
                        skippedFiles++
                        emitProgress(safeName)
                    }
                )
            }
        }

        emitProgress(request.items.first().name, forceStatusRunning = true)
        for (item in request.items) {
            transferEntry(item, request.destinationDirUri)
        }
        emitProgress(request.items.last().name, forceStatusRunning = true)

        ExecutionOutcome(
            completedFiles = completedFiles,
            skippedFiles = skippedFiles,
            verifiedFiles = verifiedFiles,
            bytesTransferred = bytesTransferred,
            elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
        )
    }

    private suspend fun transferSingleToLocalFile(
        item: FileItem,
        safeName: String,
        targetDirUri: Uri,
        request: TransferRequest,
        conflictSession: ConflictSession,
        askConflict: suspend (ConflictPrompt) -> ConflictResolution,
        awaitIfPaused: suspend () -> Unit,
        onBytesRead: (Int) -> Unit,
        onProgressTick: (String) -> Unit,
        onVerifying: (String) -> Unit,
        onFileCompleted: (verified: Boolean) -> Unit,
        onFileSkipped: () -> Unit
    ): Boolean {
        val parentDir = uriToFile(targetDirUri)
            ?: throw IOException("Local destination folder unavailable.")
        if (!parentDir.exists() || !parentDir.isDirectory) {
            throw IOException("Local destination folder does not exist.")
        }

        var targetFile = File(parentDir, safeName)
        var replaceExisting = false

        if (targetFile.exists()) {
            // Prevent replacing a file with itself on same-folder copy/move
            val srcFile = uriToFile(item.uri)
            val isSameFile = srcFile != null && runCatching {
                srcFile.canonicalPath == targetFile.canonicalPath
            }.getOrDefault(false)

            val action = if (isSameFile && request.mode == TransferMode.COPY) {
                ConflictAction.KEEP_BOTH
            } else if (isSameFile && request.mode == TransferMode.MOVE) {
                onFileSkipped()
                return false
            } else {
                conflictSession.resolve(
                    prompt = ConflictPrompt(
                        jobId = request.id,
                        sourceName = safeName,
                        sourceSizeBytes = item.sizeBytes,
                        sourceModifiedMs = item.lastModifiedMs,
                        existingSizeBytes = targetFile.length(),
                        existingModifiedMs = targetFile.lastModified(),
                        destinationLabel = request.destinationLabel
                    ),
                    askUser = askConflict
                )
            }

            when (action) {
                ConflictAction.SKIP -> {
                    onFileSkipped()
                    return false
                }
                ConflictAction.CANCEL_TRANSFER -> {
                    throw CancellationException("Cancelled at conflict prompt")
                }
                ConflictAction.KEEP_BOTH -> {
                    val existingNames = parentDir.list()?.toSet().orEmpty()
                    val unique = ConflictNameGenerator.generateUniqueName(safeName, existingNames)
                    targetFile = File(parentDir, unique)
                }
                ConflictAction.REPLACE -> {
                    replaceExisting = true
                }
            }
        }

        val tempFile = File(parentDir, ".${targetFile.name}.${System.nanoTime()}.bladerunner_tmp")
        val sourceDigest = if (request.verifySha256) TransferVerifier.newSha256Digest() else null
        val buffer = ByteArray(TransferVerifier.STREAM_BUFFER_BYTES)
        var lastEmitMs = 0L

        try {
            openSourceStream(item).use { sourceStream ->
                BufferedInputStream(sourceStream, buffer.size).use { bis ->
                    FileOutputStream(tempFile).use { fos ->
                        BufferedOutputStream(fos, buffer.size).use { bos ->
                            while (true) {
                                awaitIfPaused()
                                val read = bis.read(buffer)
                                if (read <= 0) break
                                bos.write(buffer, 0, read)
                                sourceDigest?.update(buffer, 0, read)
                                onBytesRead(read)
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastEmitMs >= PROGRESS_THROTTLE_MS) {
                                    lastEmitMs = now
                                    onProgressTick(targetFile.name)
                                }
                            }
                            bos.flush()
                            StorageSafetyHelpers.syncFileDescriptorSafe(fos.fd)
                        }
                    }
                }
            }

            var verified = false
            if (sourceDigest != null) {
                awaitIfPaused()
                onVerifying(targetFile.name)
                val expectedSha = TransferVerifier.digestToHex(sourceDigest)
                val check = TransferVerifier.verifyDestinationStream(expectedSha, FileInputStream(tempFile))
                if (!check.verified) {
                    throw IOException("SHA-256 verification failed for \"${targetFile.name}\": ${check.errorMessage}")
                }
                verified = true
            }

            try {
                replaceLocalFileSafely(
                    tempFile = tempFile,
                    targetFile = targetFile,
                    replaceExisting = replaceExisting
                )
            } catch (swapErr: Throwable) {
                if (tempFile.exists() && targetFile.exists()) {
                    runCatching { tempFile.delete() }
                }
                throw swapErr
            }

            onFileCompleted(verified)
            if (request.mode == TransferMode.MOVE) {
                val deleted = volumeEngine.delete(listOf(item)).getOrDefault(0)
                if (deleted <= 0) {
                    onNotice("Copied \"${targetFile.name}\", but source could not be deleted (read-only?).")
                    return false
                }
            }
            return true
        } catch (ce: CancellationException) {
            if (tempFile.exists() && (!replaceExisting || targetFile.exists())) {
                runCatching { tempFile.delete() }
            }
            throw ce
        } catch (t: Throwable) {
            // Only delete tempFile if the original target is still intact (never discard the only copy)
            if (tempFile.exists() && (!replaceExisting || targetFile.exists())) {
                runCatching { tempFile.delete() }
            }
            throw t
        }
    }

    private suspend fun transferSingleToSaf(
        item: FileItem,
        safeName: String,
        targetDirUri: Uri,
        request: TransferRequest,
        conflictSession: ConflictSession,
        safDirHandleCache: MutableMap<String, DocumentFile>,
        safChildrenCache: MutableMap<String, MutableMap<String, DocumentFile>>,
        askConflict: suspend (ConflictPrompt) -> ConflictResolution,
        awaitIfPaused: suspend () -> Unit,
        onBytesRead: (Int) -> Unit,
        onProgressTick: (String) -> Unit,
        onVerifying: (String) -> Unit,
        onFileCompleted: (verified: Boolean) -> Unit,
        onFileSkipped: () -> Unit
    ): Boolean {
        val dirKey = targetDirUri.toString()
        val parentDoc = safDirHandleCache.getOrPut(dirKey) {
            val resolved = StorageSafetyHelpers.resolveSafDocument(appContext, targetDirUri)
                ?: throw IOException("SAF destination folder unavailable.")
            if (!resolved.exists() || !resolved.isDirectory || !resolved.canWrite()) {
                throw IOException("SAF destination folder is read-only or unavailable.")
            }
            resolved
        }
        val cachedChildren = safChildrenCache.getOrPut(dirKey) {
            val map = HashMap<String, DocumentFile>()
            parentDoc.listFiles().forEach { child ->
                val childName = child.name
                if (!childName.isNullOrBlank()) {
                    map[childName] = child
                }
            }
            map
        }

        val existingDoc = cachedChildren[safeName]
        var targetName = safeName
        var replaceExistingDoc: DocumentFile? = null

        if (existingDoc != null) {
            val isSameUri = existingDoc.uri == item.uri
            val action = if (isSameUri && request.mode == TransferMode.COPY) {
                ConflictAction.KEEP_BOTH
            } else if (isSameUri && request.mode == TransferMode.MOVE) {
                onFileSkipped()
                return false
            } else {
                conflictSession.resolve(
                    prompt = ConflictPrompt(
                        jobId = request.id,
                        sourceName = safeName,
                        sourceSizeBytes = item.sizeBytes,
                        sourceModifiedMs = item.lastModifiedMs,
                        existingSizeBytes = existingDoc.length().coerceAtLeast(0L),
                        existingModifiedMs = existingDoc.lastModified(),
                        destinationLabel = request.destinationLabel
                    ),
                    askUser = askConflict
                )
            }

            when (action) {
                ConflictAction.SKIP -> {
                    onFileSkipped()
                    return false
                }
                ConflictAction.CANCEL_TRANSFER -> {
                    throw CancellationException("Cancelled at conflict prompt")
                }
                ConflictAction.KEEP_BOTH -> {
                    val existingNames = cachedChildren.keys
                    targetName = ConflictNameGenerator.generateUniqueName(safeName, existingNames)
                }
                ConflictAction.REPLACE -> {
                    replaceExistingDoc = existingDoc
                }
            }
        }

        val mime = if (replaceExistingDoc != null) {
            // Use generic octet-stream for staged replacement so OEM SAF providers do not auto-append duplicate extensions
            "application/octet-stream"
        } else {
            item.mimeType.takeIf { it.isNotBlank() && it != "*/*" }
                ?: StorageSafetyHelpers.guessMimeType(targetName)
        }
        // If replacing on SAF, stage into a clean non-dot sibling file so existing data is preserved on failure/cancel
        val stagedName = if (replaceExistingDoc != null) {
            StorageSafetyHelpers.buildSafTempName(targetName)
        } else {
            targetName
        }

        val writtenDoc = parentDoc.createFile(mime, stagedName)
            ?: throw IOException("Unable to create \"$targetName\" on SAF volume.")
        if (replaceExistingDoc == null) {
            cachedChildren[targetName] = writtenDoc
        }

        val sourceDigest = if (request.verifySha256) TransferVerifier.newSha256Digest() else null
        val buffer = ByteArray(TransferVerifier.STREAM_BUFFER_BYTES)
        var lastEmitMs = 0L

        var replacedOldDeleted = false
        try {
            openSourceStream(item).use { sourceStream ->
                StorageSafetyHelpers.openSafOutputStreamSafe(resolver, writtenDoc.uri).use { outHandle ->
                    BufferedInputStream(sourceStream, buffer.size).use { bis ->
                        BufferedOutputStream(outHandle.outputStream, buffer.size).use { bos ->
                            while (true) {
                                awaitIfPaused()
                                val read = bis.read(buffer)
                                if (read <= 0) break
                                bos.write(buffer, 0, read)
                                sourceDigest?.update(buffer, 0, read)
                                onBytesRead(read)
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastEmitMs >= PROGRESS_THROTTLE_MS) {
                                    lastEmitMs = now
                                    onProgressTick(targetName)
                                }
                            }
                            bos.flush()
                            outHandle.syncAndFlush()
                        }
                    }
                }
            }

            var verified = false
            if (sourceDigest != null) {
                awaitIfPaused()
                onVerifying(targetName)
                val expectedSha = TransferVerifier.digestToHex(sourceDigest)
                val verifyStream = resolver.openInputStream(writtenDoc.uri)
                    ?: throw IOException("Cannot open \"$targetName\" on SAF volume for SHA-256 verification.")
                val check = TransferVerifier.verifyDestinationStream(expectedSha, verifyStream)
                if (!check.verified) {
                    throw IOException("SHA-256 verification failed for \"$targetName\": ${check.errorMessage}")
                }
                verified = true
            }

            if (replaceExistingDoc != null) {
                // Swap staged file into targetName now that write + optional SHA-256 verification succeeded
                val deletedOld = replaceExistingDoc.delete()
                if (!deletedOld) {
                    throw IOException("Unable to replace existing \"$targetName\" on SAF volume.")
                }
                replacedOldDeleted = true
                if (!writtenDoc.renameTo(targetName)) {
                    throw IOException(
                        "Copied replacement data, but SAF provider failed to rename temporary file; data preserved safely as \"$stagedName\"."
                    )
                }
                cachedChildren[targetName] = writtenDoc
            }

            onFileCompleted(verified)
            if (request.mode == TransferMode.MOVE) {
                val deleted = volumeEngine.delete(listOf(item)).getOrDefault(0)
                if (deleted <= 0) {
                    onNotice("Copied \"$targetName\", but source could not be deleted (read-only?).")
                    return false
                }
            }
            return true
        } catch (ce: CancellationException) {
            if (!replacedOldDeleted) {
                runCatching { writtenDoc.delete() }
                if (replaceExistingDoc == null) cachedChildren.remove(targetName)
            }
            throw ce
        } catch (t: Throwable) {
            // Preserve staged replacement if original file was already deleted so zero bytes are lost
            if (!replacedOldDeleted) {
                runCatching { writtenDoc.delete() }
                if (replaceExistingDoc == null) cachedChildren.remove(targetName)
            }
            throw t
        }
    }

    private suspend fun transferSingleToUsb(
        item: FileItem,
        safeName: String,
        targetDirUri: Uri,
        request: TransferRequest,
        conflictSession: ConflictSession,
        askConflict: suspend (ConflictPrompt) -> ConflictResolution,
        awaitIfPaused: suspend () -> Unit,
        onBytesRead: (Int) -> Unit,
        onProgressTick: (String) -> Unit,
        onVerifying: (String) -> Unit,
        onFileCompleted: (verified: Boolean) -> Unit,
        onFileSkipped: () -> Unit
    ): Boolean {
        val usbEngine = (volumeEngine as? UniversalStorageRouter)?.usbEngine
            ?: throw IOException("Direct USB OTG storage router is unavailable.")

        val existingItems = usbEngine.listFiles(targetDirUri).getOrDefault(emptyList())
        val existingMatch = existingItems.firstOrNull { !it.isDirectory && it.name.equals(safeName, ignoreCase = true) }
        var targetName = safeName
        var replaceExisting = false

        if (existingMatch != null) {
            val isSameUri = existingMatch.uri == item.uri
            val action = if (isSameUri && request.mode == TransferMode.COPY) {
                ConflictAction.KEEP_BOTH
            } else if (isSameUri && request.mode == TransferMode.MOVE) {
                onFileSkipped()
                return false
            } else {
                conflictSession.resolve(
                    prompt = ConflictPrompt(
                        jobId = request.id,
                        sourceName = safeName,
                        sourceSizeBytes = item.sizeBytes,
                        sourceModifiedMs = item.lastModifiedMs,
                        existingSizeBytes = existingMatch.sizeBytes,
                        existingModifiedMs = existingMatch.lastModifiedMs,
                        destinationLabel = request.destinationLabel
                    ),
                    askUser = askConflict
                )
            }

            when (action) {
                ConflictAction.SKIP -> {
                    onFileSkipped()
                    return false
                }
                ConflictAction.CANCEL_TRANSFER -> {
                    throw CancellationException("Cancelled at conflict prompt")
                }
                ConflictAction.KEEP_BOTH -> {
                    val existingNames = existingItems.map { it.name }.toSet()
                    targetName = ConflictNameGenerator.generateUniqueName(safeName, existingNames)
                }
                ConflictAction.REPLACE -> {
                    replaceExisting = true
                }
            }
        }

        val dstParsed = UsbBlockStorageEngine.parseUsbUri(targetDirUri)
            ?: throw IOException("Invalid USB destination URI.")
        val srcParsed = if (item.uri.scheme == UsbBlockStorageEngine.USB_SCHEME) {
            UsbBlockStorageEngine.parseUsbUri(item.uri)
        } else null
        val isSameUsbDevice = srcParsed != null && srcParsed.deviceId == dstParsed.deviceId

        val sourceDigest = if (request.verifySha256) TransferVerifier.newSha256Digest() else null
        val buffer = ByteArray(TransferVerifier.STREAM_BUFFER_BYTES)
        var lastEmitMs = 0L
        val expectedBytesWritten = AtomicLong(0L)
        val writeStarted = AtomicBoolean(false)

        try {
            val writtenEntry = if (!isSameUsbDevice) {
                // Direct 64 KiB streaming from Internal/SAF/other-USB -> Target USB (zero internal cache duplication!)
                // Open source BEFORE deleting existing USB destination so a missing/unreadable source never wipes target.
                val activeContext = coroutineContext
                val reportedBytes = AtomicLong(0L)
                openSourceStream(item).use { rawSource ->
                    if (replaceExisting && existingMatch != null) {
                        if (!usbEngine.deleteEntryAt(targetDirUri, existingMatch.name)) {
                            throw IOException("Unable to replace existing \"${existingMatch.name}\" on USB drive.")
                        }
                    }
                    writeStarted.set(true)
                    val bufferedSource = BufferedInputStream(rawSource, buffer.size)
                    val cooperativeInput = object : InputStream() {
                        private fun checkPauseOrCancel() {
                            if (!activeContext.isActive) {
                                throw CancellationException("Transfer cancelled during USB write.")
                            }
                            while (_isPaused.value) {
                                if (!activeContext.isActive) {
                                    throw CancellationException("Transfer cancelled while paused.")
                                }
                                try {
                                    Thread.sleep(50L)
                                } catch (_: InterruptedException) {
                                    Thread.currentThread().interrupt()
                                    throw CancellationException("Transfer interrupted.")
                                }
                            }
                        }

                        override fun read(): Int {
                            checkPauseOrCancel()
                            val v = bufferedSource.read()
                            if (v >= 0) {
                                sourceDigest?.update(v.toByte())
                                expectedBytesWritten.incrementAndGet()
                            }
                            return v
                        }

                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            checkPauseOrCancel()
                            val n = bufferedSource.read(b, off, len)
                            if (n > 0) {
                                sourceDigest?.update(b, off, n)
                                expectedBytesWritten.addAndGet(n.toLong())
                            }
                            return n
                        }

                        override fun close() {
                            bufferedSource.close()
                        }
                    }

                    usbEngine.writeStreamToUsb(
                        parentDirUri = targetDirUri,
                        fileName = targetName,
                        inputStream = cooperativeInput,
                        expectedSizeBytes = item.sizeBytes.coerceAtLeast(0L)
                    ) { writtenSoFar ->
                        val prev = reportedBytes.getAndSet(writtenSoFar)
                        val delta = (writtenSoFar - prev).coerceAtLeast(0L).toInt()
                        if (delta > 0) onBytesRead(delta)
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastEmitMs >= PROGRESS_THROTTLE_MS) {
                            lastEmitMs = now
                            onProgressTick(targetName)
                        }
                    }
                }
            } else {
                // Same physical USB device only: stage through cacheDir so reads and writes do not interleave on one BOT pipe
                val requiredCacheBytes = item.sizeBytes.coerceAtLeast(0L) + (32L * 1024L * 1024L)
                if (item.sizeBytes > 0L && appContext.cacheDir.usableSpace < requiredCacheBytes) {
                    throw IOException(
                        "Not enough internal cache space to stage \"${item.name}\" during same-USB transfer. Free some phone storage or copy to Internal Storage first."
                    )
                }
                val stageFile = File(appContext.cacheDir, "transfer_usb_${System.nanoTime()}.br_tmp")
                try {
                    var stagedSize = 0L
                    openSourceStream(item).use { sourceStream ->
                        BufferedInputStream(sourceStream, buffer.size).use { bis ->
                            BufferedOutputStream(FileOutputStream(stageFile), buffer.size).use { bos ->
                                while (true) {
                                    awaitIfPaused()
                                    val read = bis.read(buffer)
                                    if (read <= 0) break
                                    bos.write(buffer, 0, read)
                                    sourceDigest?.update(buffer, 0, read)
                                    stagedSize += read
                                    val now = SystemClock.elapsedRealtime()
                                    if (now - lastEmitMs >= PROGRESS_THROTTLE_MS) {
                                        lastEmitMs = now
                                        onProgressTick(targetName)
                                    }
                                }
                                bos.flush()
                            }
                        }
                    }
                    expectedBytesWritten.set(stagedSize)
                    if (replaceExisting && existingMatch != null) {
                        if (!usbEngine.deleteEntryAt(targetDirUri, existingMatch.name)) {
                            throw IOException("Unable to replace existing \"${existingMatch.name}\" on USB drive.")
                        }
                    }
                    val reportedBytes = AtomicLong(0L)
                    writeStarted.set(true)
                    BufferedInputStream(FileInputStream(stageFile), buffer.size).use { stagedIn ->
                        usbEngine.writeStreamToUsb(
                            parentDirUri = targetDirUri,
                            fileName = targetName,
                            inputStream = stagedIn,
                            expectedSizeBytes = stagedSize
                        ) { writtenSoFar ->
                            val prev = reportedBytes.getAndSet(writtenSoFar)
                            val delta = (writtenSoFar - prev).coerceAtLeast(0L).toInt()
                            if (delta > 0) onBytesRead(delta)
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastEmitMs >= PROGRESS_THROTTLE_MS) {
                                lastEmitMs = now
                                onProgressTick(targetName)
                            }
                        }
                    }
                } finally {
                    runCatching { stageFile.delete() }
                }
            }

            val totalTransferred = expectedBytesWritten.get()
            if (writtenEntry.sizeBytes != totalTransferred) {
                runCatching { usbEngine.deleteEntryAt(targetDirUri, targetName) }
                throw IOException("USB write verification failed for \"$targetName\" (expected $totalTransferred B, wrote ${writtenEntry.sizeBytes} B).")
            }

            var verified = false
            if (sourceDigest != null) {
                awaitIfPaused()
                onVerifying(targetName)
                val expectedSha = TransferVerifier.digestToHex(sourceDigest)
                val writtenPath = if (dstParsed.path == "/") "/$targetName" else "${dstParsed.path}/$targetName"
                val writtenUri = UsbBlockStorageEngine.buildUsbUri(dstParsed.deviceId, dstParsed.partitionIndex, writtenPath)
                val verifyStream = usbEngine.openInputStream(writtenUri)
                    ?: throw IOException("Cannot open \"$targetName\" on USB drive for SHA-256 verification.")
                val check = TransferVerifier.verifyDestinationStream(expectedSha, verifyStream)
                if (!check.verified) {
                    runCatching { usbEngine.deleteEntryAt(targetDirUri, targetName) }
                    throw IOException("SHA-256 verification failed for \"$targetName\": ${check.errorMessage}")
                }
                verified = true
            }

            onFileCompleted(verified)
            if (request.mode == TransferMode.MOVE) {
                val deleted = volumeEngine.delete(listOf(item)).getOrDefault(0)
                if (deleted <= 0) {
                    onNotice("Copied \"$targetName\", but source could not be deleted (read-only?).")
                    return false
                }
            }
            return true
        } catch (ce: CancellationException) {
            if (writeStarted.get()) {
                runCatching { usbEngine.deleteEntryAt(targetDirUri, targetName) }
            }
            throw ce
        } catch (t: Throwable) {
            if (writeStarted.get()) {
                runCatching { usbEngine.deleteEntryAt(targetDirUri, targetName) }
            }
            throw t
        }
    }

    /**
     * Attempts an instant O(1) atomic move when source and destination reside on the same
     * local filesystem (`file://` -> `file://`) or the same writable USB OTG partition (`usb://`).
     * Returns `true` if moved, `false` if skipped, or `null` to fall back to streaming copy+delete.
     */
    private suspend fun tryAtomicSameFsMove(
        item: FileItem,
        safeName: String,
        targetDirUri: Uri,
        request: TransferRequest,
        conflictSession: ConflictSession,
        askConflict: suspend (ConflictPrompt) -> ConflictResolution,
        onMoved: (Long) -> Unit,
        onSkipped: () -> Unit
    ): Boolean? {
        // 1. Local file:// -> file:// atomic renameTo
        if (item.uri.scheme == "file" && targetDirUri.scheme == "file") {
            val srcFile = uriToFile(item.uri) ?: return null
            val destDir = uriToFile(targetDirUri) ?: return null
            if (!srcFile.exists() || !destDir.exists() || !destDir.isDirectory) return null

            var targetFile = File(destDir, safeName)
            val isSamePath = runCatching { srcFile.canonicalPath == targetFile.canonicalPath }.getOrDefault(false)
            if (isSamePath) {
                onSkipped()
                return false
            }

            if (targetFile.exists()) {
                if (item.isDirectory || targetFile.isDirectory) {
                    // Let recursive directory merge handle folder-on-folder conflicts safely
                    return null
                }
                val action = conflictSession.resolve(
                    prompt = ConflictPrompt(
                        jobId = request.id,
                        sourceName = safeName,
                        sourceSizeBytes = item.sizeBytes,
                        sourceModifiedMs = item.lastModifiedMs,
                        existingSizeBytes = targetFile.length(),
                        existingModifiedMs = targetFile.lastModified(),
                        destinationLabel = request.destinationLabel
                    ),
                    askUser = askConflict
                )
                when (action) {
                    ConflictAction.SKIP -> {
                        onSkipped()
                        return false
                    }
                    ConflictAction.CANCEL_TRANSFER -> throw CancellationException("Cancelled at conflict prompt")
                    ConflictAction.KEEP_BOTH -> {
                        val existingNames = destDir.list()?.toSet().orEmpty()
                        targetFile = File(destDir, ConflictNameGenerator.generateUniqueName(safeName, existingNames))
                    }
                    ConflictAction.REPLACE -> {
                        // Fall back to safe temp-file swap if replacing across potentially different mounts
                        if (!targetFile.delete()) return null
                    }
                }
            }

            if (srcFile.renameTo(targetFile)) {
                onMoved(if (item.isDirectory) 0L else item.sizeBytes.coerceAtLeast(0L))
                return true
            }
            return null
        }

        // 2. USB OTG usb:// -> same deviceId & partitionIndex atomic move (e.g. NTFS MFT/index move)
        if (item.uri.scheme == UsbBlockStorageEngine.USB_SCHEME &&
            targetDirUri.scheme == UsbBlockStorageEngine.USB_SCHEME
        ) {
            val srcParsed = UsbBlockStorageEngine.parseUsbUri(item.uri) ?: return null
            val dstParsed = UsbBlockStorageEngine.parseUsbUri(targetDirUri) ?: return null
            if (srcParsed.deviceId != dstParsed.deviceId || srcParsed.partitionIndex != dstParsed.partitionIndex) {
                return null
            }
            val usbEngine = (volumeEngine as? UniversalStorageRouter)?.usbEngine ?: return null
            val existingItems = usbEngine.listFiles(targetDirUri).getOrDefault(emptyList())
            val existingMatch = existingItems.firstOrNull { it.name.equals(safeName, ignoreCase = true) }
            var targetName = safeName

            if (existingMatch != null) {
                if (existingMatch.uri == item.uri) {
                    onSkipped()
                    return false
                }
                if (item.isDirectory || existingMatch.isDirectory) {
                    return null
                }
                val action = conflictSession.resolve(
                    prompt = ConflictPrompt(
                        jobId = request.id,
                        sourceName = safeName,
                        sourceSizeBytes = item.sizeBytes,
                        sourceModifiedMs = item.lastModifiedMs,
                        existingSizeBytes = existingMatch.sizeBytes,
                        existingModifiedMs = existingMatch.lastModifiedMs,
                        destinationLabel = request.destinationLabel
                    ),
                    askUser = askConflict
                )
                when (action) {
                    ConflictAction.SKIP -> {
                        onSkipped()
                        return false
                    }
                    ConflictAction.CANCEL_TRANSFER -> throw CancellationException("Cancelled at conflict prompt")
                    ConflictAction.KEEP_BOTH -> {
                        val existingNames = existingItems.map { it.name }.toSet()
                        targetName = ConflictNameGenerator.generateUniqueName(safeName, existingNames)
                    }
                    ConflictAction.REPLACE -> {
                        if (!usbEngine.deleteEntryAt(targetDirUri, existingMatch.name)) return null
                    }
                }
            }

            val moved = usbEngine.moveSamePartition(item.uri, targetDirUri, targetName).getOrDefault(false)
            if (moved) {
                onMoved(if (item.isDirectory) 0L else item.sizeBytes.coerceAtLeast(0L))
                return true
            }
            return null
        }

        return null
    }

    private fun openSourceStream(item: FileItem): InputStream {
        val router = volumeEngine as? UniversalStorageRouter
        if (router != null) {
            return router.openInputStream(item.uri)
                ?: throw IOException("Source stream unavailable for \"${item.name}\" (drive unplugged?).")
        }
        return if (item.uri.scheme == "file") {
            val f = uriToFile(item.uri) ?: throw IOException("Source file missing: \"${item.name}\".")
            FileInputStream(f)
        } else {
            resolver.openInputStream(item.uri)
                ?: throw IOException("Source stream unavailable for \"${item.name}\" (drive unplugged?).")
        }
    }

    private suspend fun ensureChildDirectory(
        parentUri: Uri,
        folderName: String,
        safDirHandleCache: MutableMap<String, DocumentFile>,
        safChildrenCache: MutableMap<String, MutableMap<String, DocumentFile>>
    ): Uri {
        return when (parentUri.scheme) {
            "file" -> {
                val parent = uriToFile(parentUri) ?: throw IOException("Local destination folder unavailable.")
                val child = File(parent, folderName)
                if (!child.exists() && !child.mkdirs()) {
                    throw IOException("Unable to create subfolder \"$folderName\".")
                }
                Uri.fromFile(child)
            }
            UsbBlockStorageEngine.USB_SCHEME -> {
                val usbEngine = (volumeEngine as? UniversalStorageRouter)?.usbEngine
                    ?: throw IOException("Direct USB OTG storage router is unavailable.")
                usbEngine.ensureDirectoryPath(parentUri, listOf(folderName))
            }
            else -> {
                val dirKey = parentUri.toString()
                val parentDoc = safDirHandleCache.getOrPut(dirKey) {
                    StorageSafetyHelpers.resolveSafDocument(appContext, parentUri)
                        ?: throw IOException("SAF destination folder unavailable.")
                }
                val cachedChildren = safChildrenCache.getOrPut(dirKey) {
                    val map = HashMap<String, DocumentFile>()
                    parentDoc.listFiles().forEach { child ->
                        val childName = child.name
                        if (!childName.isNullOrBlank()) {
                            map[childName] = child
                        }
                    }
                    map
                }
                val existingDir = cachedChildren[folderName]?.takeIf { it.isDirectory }
                val childDoc = if (existingDir != null) {
                    safDirHandleCache[existingDir.uri.toString()] = existingDir
                    existingDir
                } else {
                    parentDoc.createDirectory(folderName)?.also { created ->
                        cachedChildren[folderName] = created
                        val childKey = created.uri.toString()
                        safDirHandleCache[childKey] = created
                        safChildrenCache.putIfAbsent(childKey, HashMap())
                    } ?: throw IOException("Unable to create subfolder \"$folderName\" on SAF volume.")
                }
                childDoc.uri
            }
        }
    }

    private fun isSameOrDescendantDirectory(sourceDirUri: Uri, destDirUri: Uri): Boolean {
        if (sourceDirUri == destDirUri) return true
        if (sourceDirUri.scheme == "file" && destDirUri.scheme == "file") {
            val src = uriToFile(sourceDirUri) ?: return false
            val dst = uriToFile(destDirUri) ?: return false
            return StorageSafetyHelpers.isSameOrDescendantLocalDir(src, dst)
        }
        if (sourceDirUri.scheme == UsbBlockStorageEngine.USB_SCHEME &&
            destDirUri.scheme == UsbBlockStorageEngine.USB_SCHEME
        ) {
            val src = UsbBlockStorageEngine.parseUsbUri(sourceDirUri) ?: return false
            val dst = UsbBlockStorageEngine.parseUsbUri(destDirUri) ?: return false
            return StorageSafetyHelpers.isSameOrDescendantUsbPath(
                src.deviceId, src.partitionIndex, src.path,
                dst.deviceId, dst.partitionIndex, dst.path
            )
        }
        if (sourceDirUri.scheme == "content" && destDirUri.scheme == "content" &&
            sourceDirUri.authority == destDirUri.authority
        ) {
            val srcId = extractSafDocumentId(sourceDirUri) ?: return false
            val dstId = extractSafDocumentId(destDirUri) ?: return false
            return TransferPathSafety.isSameOrDescendantSafDocId(srcId, dstId)
        }
        return false
    }

    private fun extractSafDocumentId(uri: Uri): String? = runCatching {
        if (DocumentsContract.isDocumentUri(appContext, uri)) {
            DocumentsContract.getDocumentId(uri)
        } else {
            DocumentsContract.getTreeDocumentId(uri)
        }
    }.getOrNull()

    private fun uriToFile(uri: Uri): File? {
        if (uri.scheme != "file") return null
        val path = uri.path ?: return null
        return File(path)
    }

    companion object {
        private const val PROGRESS_THROTTLE_MS = 150L

        /**
         * Replaces [targetFile] with [tempFile] without destroying the original on failure.
         *
         * 1. When not replacing an existing file, renames [tempFile] directly to [targetFile].
         * 2. When replacing an existing file, attempts direct atomic POSIX rename first.
         * 3. If direct rename returns false (non-POSIX/OEM filesystem), moves [targetFile] to a
         *    sibling backup, renames [tempFile] into place, restores the backup if finalizing
         *    fails, and deletes the backup only after [tempFile] is safely in place.
         */
        internal fun replaceLocalFileSafely(
            tempFile: File,
            targetFile: File,
            replaceExisting: Boolean,
            renameOp: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) }
        ) {
            if (!replaceExisting || !targetFile.exists()) {
                if (!renameOp(tempFile, targetFile)) {
                    throw IOException("Failed to finalize \"${targetFile.name}\".")
                }
                return
            }

            // Fast path: POSIX atomic replace preserves original automatically on failure
            if (renameOp(tempFile, targetFile)) {
                return
            }

            val parent = targetFile.parentFile
                ?: throw IOException("Unable to determine parent directory for \"${targetFile.name}\".")
            var backupFile = File(parent, ".${targetFile.name}.${System.nanoTime()}.bladerunner_bak")
            while (backupFile.exists()) {
                backupFile = File(parent, ".${targetFile.name}.${System.nanoTime()}_b.bladerunner_bak")
            }

            if (!renameOp(targetFile, backupFile)) {
                throw IOException("Unable to replace existing \"${targetFile.name}\". Original file is intact.")
            }

            if (renameOp(tempFile, targetFile)) {
                runCatching { backupFile.delete() }
                return
            }

            val restored = runCatching { renameOp(backupFile, targetFile) }.getOrDefault(false)
            if (restored) {
                throw IOException("Failed to finalize replacement for \"${targetFile.name}\". Original file was restored.")
            }
            throw IOException(
                "Failed to finalize \"${targetFile.name}\" and restore backup; original kept at \"${backupFile.name}\" and new data at \"${tempFile.name}\"."
            )
        }
    }
}

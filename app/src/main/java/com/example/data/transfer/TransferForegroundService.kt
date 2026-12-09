package com.example.data.transfer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.FileFormatting
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Pure-Kotlin formatted notification snapshot for 100% JVM unit testing.
 */
data class TransferNotificationPayload(
    val title: String,
    val contentText: String,
    val progressPercent: Int,
    val isIndeterminate: Boolean,
    val isPaused: Boolean
)

enum class TransferTerminalStatus {
    COMPLETED,
    CANCELLED,
    FAILED
}

data class TransferTerminalNotification(
    val title: String,
    val contentText: String
)

/**
 * Pure-Kotlin formatter for transfer foreground notifications (no Android SDK dependencies).
 */
object TransferNotificationFormatter {

    fun format(state: TransferProgressState, isPaused: Boolean): TransferNotificationPayload {
        val percent = (state.progressFraction * 100f).roundToInt().coerceIn(0, 100)
        val indeterminate = state.totalBytes <= 0L && state.totalFiles <= 1
        val verb = state.mode.label

        val title = when {
            isPaused -> "Paused • $verb ($percent%)"
            indeterminate -> "$verb…"
            else -> "$verb • $percent%"
        }

        val namePart = state.currentFileName.ifBlank { "Preparing files…" }
        val countPart = if (state.totalFiles > 0) "${state.completedFiles}/${state.totalFiles} files" else ""
        val speedPart = if (!isPaused && state.speedMBps > 0.05) {
            String.format(Locale.US, "%.1f MB/s", state.speedMBps)
        } else ""
        val etaPart = if (!isPaused && state.estimatedRemainingMs != null && state.estimatedRemainingMs > 0L) {
            "ETA ${FileFormatting.formatDuration(state.estimatedRemainingMs)}"
        } else ""

        val details = buildList {
            add(namePart)
            if (countPart.isNotEmpty()) add(countPart)
            if (speedPart.isNotEmpty()) add(speedPart)
            if (etaPart.isNotEmpty()) add(etaPart)
            if (isPaused) add("Tap Resume to continue")
        }.joinToString(" • ")

        return TransferNotificationPayload(
            title = title,
            contentText = details,
            progressPercent = percent,
            isIndeterminate = indeterminate,
            isPaused = isPaused
        )
    }

    fun formatTerminal(
        mode: TransferMode,
        status: TransferTerminalStatus,
        completedFiles: Int,
        skippedFiles: Int = 0,
        errorMessage: String? = null
    ): TransferTerminalNotification {
        val pastVerb = when (mode) {
            TransferMode.COPY -> "Copied"
            TransferMode.MOVE -> "Moved"
            TransferMode.ZIP_COMPRESS -> "Archived"
            TransferMode.ZIP_EXTRACT -> "Extracted"
        }
        return when (status) {
            TransferTerminalStatus.COMPLETED -> {
                val skippedSuffix = if (skippedFiles > 0) " • $skippedFiles skipped" else ""
                TransferTerminalNotification(
                    title = "${mode.label} complete",
                    contentText = "$pastVerb $completedFiles file(s)$skippedSuffix"
                )
            }
            TransferTerminalStatus.CANCELLED -> {
                val partialSuffix = if (completedFiles > 0) {
                    "$completedFiles file(s) finished before cancel • partial target removed safely"
                } else {
                    "Stopped safely • partial target removed"
                }
                TransferTerminalNotification(
                    title = "Transfer cancelled",
                    contentText = partialSuffix
                )
            }
            TransferTerminalStatus.FAILED -> {
                TransferTerminalNotification(
                    title = "${mode.label} failed",
                    contentText = errorMessage?.takeIf { it.isNotBlank() }
                        ?: "Storage error occurred ($completedFiles completed)"
                )
            }
        }
    }
}

/**
 * Lightweight, process-local bridge between [TransferEngine] and [TransferForegroundService].
 * Throttles notification IPC updates to avoid slowing down 64 KB buffered transfer I/O and
 * fails gracefully if Android restricts background foreground-service launch.
 */
object TransferServiceCoordinator {

    @Volatile
    private var latestPayload: TransferNotificationPayload? = null

    @Volatile
    private var onTogglePauseCallback: (() -> Unit)? = null

    @Volatile
    private var onCancelCallback: (() -> Unit)? = null

    private val isServiceStarted = AtomicBoolean(false)
    private val lastDispatchElapsedMs = AtomicLong(0L)
    private const val NOTIFICATION_THROTTLE_MS = 350L

    fun attachCallbacks(onTogglePause: () -> Unit, onCancel: () -> Unit) {
        onTogglePauseCallback = onTogglePause
        onCancelCallback = onCancel
    }

    fun detachCallbacks() {
        onTogglePauseCallback = null
        onCancelCallback = null
    }

    internal fun currentPayload(): TransferNotificationPayload? = latestPayload

    internal fun dispatchTogglePause() {
        onTogglePauseCallback?.invoke()
    }

    internal fun dispatchCancel() {
        onCancelCallback?.invoke()
    }

    internal fun markServiceStopped() {
        isServiceStarted.set(false)
    }

    fun publishProgress(
        context: Context,
        state: TransferProgressState,
        isPaused: Boolean,
        forceUpdate: Boolean = false
    ) {
        if (!state.isActive) {
            stopIfRunning(context)
            return
        }

        val now = SystemClock.elapsedRealtime()
        val prev = lastDispatchElapsedMs.get()
        if (!forceUpdate && isServiceStarted.get() && (now - prev) < NOTIFICATION_THROTTLE_MS) {
            return
        }
        lastDispatchElapsedMs.set(now)
        latestPayload = TransferNotificationFormatter.format(state, isPaused)

        val intent = Intent(context, TransferForegroundService::class.java).apply {
            action = TransferForegroundService.ACTION_START_OR_UPDATE
        }
        try {
            if (!isServiceStarted.get()) {
                ContextCompat.startForegroundService(context, intent)
                isServiceStarted.set(true)
            } else {
                context.startService(intent)
            }
        } catch (_: IllegalStateException) {
            // Android 12+ background FGS restriction or stale service state — reset flag & keep in-app progress active
            isServiceStarted.set(false)
        } catch (_: SecurityException) {
            // Missing permission fallback — reset flag & never crash active file transfer
            isServiceStarted.set(false)
        }
    }

    fun stopIfRunning(context: Context) {
        latestPayload = null
        if (!isServiceStarted.getAndSet(false)) return
        val stopIntent = Intent(context, TransferForegroundService::class.java).apply {
            action = TransferForegroundService.ACTION_STOP
        }
        runCatching { context.startService(stopIntent) }
            .onFailure { runCatching { context.stopService(Intent(context, TransferForegroundService::class.java)) } }
    }

    /**
     * Stops the ongoing progress notification and posts a clean, dismissible completion/cancel/error
     * summary notification when notification permission is available (never throws if denied).
     */
    fun publishTerminalResult(
        context: Context,
        mode: TransferMode,
        status: TransferTerminalStatus,
        completedFiles: Int,
        skippedFiles: Int = 0,
        errorMessage: String? = null
    ) {
        stopIfRunning(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        runCatching {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            TransferForegroundService.ensureChannelExists(context, manager)
            val summary = TransferNotificationFormatter.formatTerminal(
                mode = mode,
                status = status,
                completedFiles = completedFiles,
                skippedFiles = skippedFiles,
                errorMessage = errorMessage
            )
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val contentPendingIntent = PendingIntent.getActivity(
                context,
                TransferForegroundService.REQ_OPEN_TERMINAL,
                openAppIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = NotificationCompat.Builder(context, TransferForegroundService.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_transfer)
                .setContentTitle(summary.title)
                .setContentText(summary.contentText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(summary.contentText))
                .setOngoing(false)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(contentPendingIntent)
                .build()
            manager.notify(TransferForegroundService.TERMINAL_NOTIFICATION_ID, notification)
        }
    }
}

/**
 * Play-policy-compliant `dataSync` Foreground Service keeping active copy/move/sync jobs visible
 * in the Android notification shade with one-tap Pause/Resume and Cancel actions.
 */
class TransferForegroundService : Service() {

    private var hasEnteredForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_PAUSE -> {
                TransferServiceCoordinator.dispatchTogglePause()
                refreshForegroundNotification()
            }

            ACTION_CANCEL -> {
                ensureForegroundContractBeforeStop()
                TransferServiceCoordinator.dispatchCancel()
                stopForegroundCleanly()
            }

            ACTION_STOP -> {
                ensureForegroundContractBeforeStop()
                stopForegroundCleanly()
            }

            else -> {
                refreshForegroundNotification()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ dataSync FGS time-limit callback: gracefully relinquish foreground without crashing
        stopForegroundCleanly()
    }

    override fun onDestroy() {
        hasEnteredForeground = false
        TransferServiceCoordinator.markServiceStopped()
        super.onDestroy()
    }

    private fun refreshForegroundNotification() {
        val payload = TransferServiceCoordinator.currentPayload()
        if (payload == null) {
            ensureForegroundContractBeforeStop()
            stopForegroundCleanly()
            return
        }
        val notification = buildNotification(payload)
        if (!enterForegroundSafely(notification)) {
            stopForegroundCleanly()
        }
    }

    /**
     * On Stock Android 8–16+, if [ContextCompat.startForegroundService] was called and the transfer
     * completed before [onStartCommand] executed, we MUST still call `startForeground` once before
     * `stopForeground`/`stopSelf` to avoid `ForegroundServiceDidNotStartInTimeException`.
     */
    private fun ensureForegroundContractBeforeStop() {
        if (hasEnteredForeground) return
        val placeholder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_transfer)
            .setContentTitle(getString(R.string.transfer_channel_name))
            .setContentText("Finalizing transfer…")
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        enterForegroundSafely(placeholder)
    }

    private fun enterForegroundSafely(notification: Notification): Boolean {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            hasEnteredForeground = true
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun stopForegroundCleanly() {
        TransferServiceCoordinator.markServiceStopped()
        hasEnteredForeground = false
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun buildNotification(payload: TransferNotificationPayload): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val togglePauseIntent = Intent(this, TransferForegroundService::class.java).apply {
            action = ACTION_TOGGLE_PAUSE
        }
        val togglePausePendingIntent = PendingIntent.getService(
            this,
            REQ_TOGGLE_PAUSE,
            togglePauseIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val cancelIntent = Intent(this, TransferForegroundService::class.java).apply {
            action = ACTION_CANCEL
        }
        val cancelPendingIntent = PendingIntent.getService(
            this,
            REQ_CANCEL,
            cancelIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val pauseLabel = getString(
            if (payload.isPaused) R.string.transfer_action_resume else R.string.transfer_action_pause
        )
        val cancelLabel = getString(R.string.transfer_action_cancel)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_transfer)
            .setContentTitle(payload.title)
            .setContentText(payload.contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(payload.contentText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setProgress(100, payload.progressPercent, payload.isIndeterminate)
            .setContentIntent(contentPendingIntent)
            .addAction(0, pauseLabel, togglePausePendingIntent)
            .addAction(0, cancelLabel, cancelPendingIntent)
            .build()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ensureChannelExists(this, manager)
    }

    companion object {
        const val CHANNEL_ID = "bladerunner_otg_transfers"
        const val NOTIFICATION_ID = 4207
        const val TERMINAL_NOTIFICATION_ID = 4208
        const val ACTION_START_OR_UPDATE = "com.example.action.TRANSFER_START_OR_UPDATE"
        const val ACTION_TOGGLE_PAUSE = "com.example.action.TRANSFER_TOGGLE_PAUSE"
        const val ACTION_CANCEL = "com.example.action.TRANSFER_CANCEL"
        const val ACTION_STOP = "com.example.action.TRANSFER_STOP"

        private const val REQ_OPEN_APP = 1001
        private const val REQ_TOGGLE_PAUSE = 1002
        private const val REQ_CANCEL = 1003
        internal const val REQ_OPEN_TERMINAL = 1004

        internal fun ensureChannelExists(context: Context, manager: NotificationManager) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (manager.getNotificationChannel(CHANNEL_ID) != null) return
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.transfer_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.transfer_channel_description)
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }
}

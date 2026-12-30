package com.example.data.transfer

import com.example.data.FileFormatting
import com.example.data.TransferMode
import com.example.data.TransferProgressState
import java.util.Locale

enum class TransferTerminalStatus {
    COMPLETED,
    CANCELLED,
    FAILED
}

data class TransferNotificationContent(
    val title: String,
    val contentText: String
)

object TransferNotificationFormatter {
    fun format(state: TransferProgressState, isPaused: Boolean): TransferNotificationContent {
        val pct = (state.progressFraction * 100f).toInt().coerceIn(0, 100)
        val verb = if (isPaused) "Paused" else state.mode.label
        val title = "$verb • $pct%"
        val speed = String.format(Locale.US, "%.1f MB/s", state.speedMBps)
        val eta = if (state.estimatedRemainingMs > 0L) {
            " • ETA ${FileFormatting.formatDuration(state.estimatedRemainingMs)}"
        } else {
            ""
        }
        val content = "${state.completedFiles}/${state.totalFiles} files • $speed$eta"
        return TransferNotificationContent(title = title, contentText = content)
    }

    fun formatTerminal(
        mode: TransferMode,
        status: TransferTerminalStatus,
        completedFiles: Int,
        skippedFiles: Int = 0,
        errorMessage: String? = null
    ): TransferNotificationContent = when (status) {
        TransferTerminalStatus.COMPLETED -> {
            val past = when (mode) {
                TransferMode.COPY -> "Copied"
                TransferMode.MOVE -> "Moved"
                TransferMode.DELETE -> "Deleted"
                TransferMode.ZIP_COMPRESS -> "Compressed"
                TransferMode.ZIP_EXTRACT -> "Extracted"
            }
            val skipPart = if (skippedFiles > 0) " • $skippedFiles skipped" else ""
            TransferNotificationContent(
                title = "${mode.label} complete",
                contentText = "$past $completedFiles file(s)$skipPart"
            )
        }
        TransferTerminalStatus.CANCELLED -> TransferNotificationContent(
            title = "Transfer cancelled",
            contentText = "$completedFiles file(s) completed • partial target removed"
        )
        TransferTerminalStatus.FAILED -> TransferNotificationContent(
            title = "${mode.label} failed",
            contentText = errorMessage?.ifBlank { "Storage error occurred." } ?: "Storage error occurred."
        )
    }
}

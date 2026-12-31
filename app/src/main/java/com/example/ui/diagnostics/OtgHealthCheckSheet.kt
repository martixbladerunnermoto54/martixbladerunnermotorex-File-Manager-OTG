package com.example.ui.diagnostics

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.diagnostics.HealthCheckItem
import com.example.data.diagnostics.HealthCheckStatus
import com.example.data.diagnostics.OtgHealthCheckReport
import com.example.ui.components.TvFocusPolicy
import com.example.ui.components.tvFocusOutline
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.GlassCard
import com.example.ui.theme.LocalCyberGlass
import com.example.ui.theme.TelemetryMonoSmall

data class OtgHealthCheckUiState(
    val isRunning: Boolean = false,
    val report: OtgHealthCheckReport? = null,
    val errorMessage: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OtgHealthCheckSheet(
    state: OtgHealthCheckUiState,
    onRerunCheck: () -> Unit,
    onRequestUsbPermission: (Int) -> Unit,
    onExportReport: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val glass = LocalCyberGlass.current

    BackHandler(onBack = onDismiss)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("otg_health_check_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = CyberIcons.HashShield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Column {
                        Text(
                            text = "OTG & Storage Health Check",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "USB Host • Bus Descriptors • Permissions • SHA-256 Probe",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("health_check_close_icon")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close OTG Health Check")
                }
            }

            // Live running progress banner
            AnimatedVisibility(visible = state.isRunning) {
                GlassCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp
                        )
                        Text(
                            text = "Probing USB Host API, attached drives, partitions, and SHA-256 integrity…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            state.errorMessage?.let { err ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = glass.statusErrorBg,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = glass.statusError,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Overall summary + scrollable check cards
            state.report?.let { report ->
                val (overallFg, overallBg) = statusPalette(report.overallStatus)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = overallBg,
                    border = BorderStroke(1.dp, overallFg.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("health_check_overall_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StatusBadgePill(status = report.overallStatus)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = report.summaryHeadline,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = overallFg
                            )
                            Text(
                                text = "${report.checks.size} checks completed in ${report.totalDurationMs} ms",
                                style = TelemetryMonoSmall,
                                color = overallFg.copy(alpha = 0.85f)
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    report.checks.forEach { item ->
                        HealthCheckCard(
                            item = item,
                            onRequestUsbPermission = onRequestUsbPermission
                        )
                    }
                }
            }

            HorizontalDivider(color = glass.hairlineBorder)

            // Bottom Actions (full 48dp touch targets + Android TV D-Pad focus outlines)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onRerunCheck,
                    enabled = !state.isRunning,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("health_check_rerun_button")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Re-Run", maxLines = 1)
                }

                FilledTonalButton(
                    onClick = onExportReport,
                    enabled = state.report != null && !state.isRunning,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("health_check_export_button")
                ) {
                    Text("Export .txt", maxLines = 1)
                }

                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .height(48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("health_check_close_button")
                ) {
                    Text("Close", maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun HealthCheckCard(
    item: HealthCheckItem,
    onRequestUsbPermission: (Int) -> Unit
) {
    val glass = LocalCyberGlass.current

    val focusableInfoCard = TvFocusPolicy.shouldAttachFocusable(
        isAlreadyClickable = false,
        hasInteractiveChild = item.pendingUsbDeviceId != null
    )

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusOutline(
                shape = MaterialTheme.shapes.medium,
                addFocusable = focusableInfoCard
            )
            .testTag("health_check_card_${item.id}"),
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item.latencyMs?.let { ms ->
                        Text(
                            text = "${ms}ms",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    StatusBadgePill(status = item.status)
                }
            }

            Text(
                text = item.summary,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (item.detail.isNotBlank()) {
                Text(
                    text = item.detail,
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            item.actionHint?.let { hint ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = glass.statusWarnBg,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = glass.statusWarn,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }

            item.pendingUsbDeviceId?.let { devId ->
                Button(
                    onClick = { onRequestUsbPermission(devId) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .tvFocusOutline(RoundedCornerShape(24.dp))
                        .testTag("health_check_grant_usb_perm_$devId")
                ) {
                    Icon(CyberIcons.Usb, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Grant USB Permission")
                }
            }
        }
    }
}

@Composable
private fun StatusBadgePill(status: HealthCheckStatus) {
    val (fg, bg) = statusPalette(status)
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bg
    ) {
        Text(
            text = status.badgeLabel,
            style = TelemetryMonoSmall,
            fontWeight = FontWeight.Bold,
            color = fg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun statusPalette(status: HealthCheckStatus): Pair<Color, Color> {
    val glass = LocalCyberGlass.current
    return when (status) {
        HealthCheckStatus.PASS -> glass.statusOnline to glass.statusOnlineBg
        HealthCheckStatus.WARN -> glass.statusWarn to glass.statusWarnBg
        HealthCheckStatus.FAIL -> glass.statusError to glass.statusErrorBg
        HealthCheckStatus.INFO -> MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.primaryContainer
    }
}

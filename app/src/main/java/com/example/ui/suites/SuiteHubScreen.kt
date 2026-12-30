package com.example.ui.suites

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall

enum class ActiveSubSuite(val title: String, val subtitle: String) {
    PERMISSIONS("Permission Center", "Categories A–H, API-aware status & Privacy lock"),
    AUTOMATION("Automation Queue", "Live transfers, cancel & crash-safe recovery"),
    USB_INSPECTOR("USB OTG Inspector", "VID/PID, endpoints, benchmark & FS matrix"),
    APK_MANAGER("APK & App Manager", "Cert SHA-256, PackageInstaller & app export"),
    NETWORK_DOWNLOADS("WebDAV & Downloads", "HTTPS WebDAV + resumable HTTP Range DL"),
    RECYCLE_BIN("Recycle Bin", "Restore or purge locally deleted files"),
    PRODUCTIVITY("PDF, Image & Scan", "Image→PDF, scanner, converter & device info"),
    DISK_TOOLS("Disk Studio", "RAM/CPU/Storage telemetry, duplicates & cleaner")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SuiteHubScreen(
    activeJobsCount: Int,
    trashCount: Int,
    offlineOnlyMode: Boolean,
    onOpenSuite: (ActiveSubSuite) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("suite_hub_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "sh_header") {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("BladeRunner Suite Hub", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "8 Integrated Power Suites • ${if (offlineOnlyMode) "Offline-Only ON" else "Network Allowed"}",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        item(key = "sh_grid") {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ActiveSubSuite.entries.forEach { suite ->
                    val dynamicBadge = when (suite) {
                        ActiveSubSuite.AUTOMATION -> if (activeJobsCount > 0) "$activeJobsCount active" else suite.subtitle
                        ActiveSubSuite.RECYCLE_BIN -> if (trashCount > 0) "$trashCount recoverable item(s)" else suite.subtitle
                        ActiveSubSuite.NETWORK_DOWNLOADS -> if (offlineOnlyMode) "Offline Lock ON • Tap to manage" else suite.subtitle
                        else -> suite.subtitle
                    }
                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth(0.47f)
                            .heightIn(min = 96.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onOpenSuite(suite) }
                            .testTag("suite_card_${suite.name.lowercase()}"),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(suite.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(dynamicBadge, style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

package com.example.ui.usb

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.usb.StorageBenchmarkResult
import com.example.data.usb.UsbHardwareInspector
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun UsbInspectorScreen(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableStateOf(0) }
    var benchRunning by remember { mutableStateOf(false) }
    var benchResult by remember { mutableStateOf<StorageBenchmarkResult?>(null) }

    val hostSupported = remember(context) { UsbHardwareInspector.hasUsbHostSupport(context) }
    val devices = remember(context, refreshTick) { UsbHardwareInspector.inspectConnectedDevices(context) }
    val matrix = remember { UsbHardwareInspector.filesystemCompatibilityMatrix() }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("usb_inspector_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "usb_header") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("USB OTG & Hardware Inspector", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        if (hostSupported) "USB Host: Supported • ${devices.size} device(s) attached" else "USB Host: Not reported on this device",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = { refreshTick++ },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("usb_refresh_btn")
                ) {
                    Text("Refresh")
                }
            }
        }

        if (devices.isEmpty()) {
            item(key = "usb_empty") {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("No USB OTG devices detected", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "Plug in a USB flash drive, SSD, or hub via an OTG adapter and tap Refresh. Uses Android USB Host APIs — zero root or native drivers required.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(devices, key = { it.deviceId }) { d ->
                GlassCard(modifier = Modifier.fillMaxWidth(), highlighted = d.isMassStorage) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(d.product, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (d.hasPermission) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
                            ) {
                                Text(
                                    if (d.hasPermission) "Permitted" else "Needs Consent",
                                    style = TelemetryMonoSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        Text("${d.manufacturer} • VID ${d.vendorIdHex} • PID ${d.productIdHex}", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                        Text("Node: ${d.deviceName} • Mass Storage: ${if (d.isMassStorage) "YES" else "NO"}", style = MaterialTheme.typography.bodySmall)
                        d.interfaces.forEach { iface ->
                            val epSummary = iface.endpoints.joinToString { "${it.addressHex} ${it.direction}/${it.transferType} (${it.maxPacketSize}B)" }
                            Text("IF#${iface.id} ${iface.className}: $epSummary", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        item(key = "usb_bench") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("SEQUENTIAL STORAGE BENCHMARK", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "Writes and reads a temporary 8 MiB file (fsync + auto-deleted) inside app storage to measure real sequential throughput.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        enabled = !benchRunning,
                        onClick = {
                            benchRunning = true
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    UsbHardwareInspector.runSequentialBenchmark(context.cacheDir, sizeMb = 8)
                                }
                                benchResult = res
                                benchRunning = false
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("usb_run_benchmark_btn")
                    ) {
                        if (benchRunning) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(end = 8.dp))
                        Text(if (benchRunning) "Benchmarking…" else "Run 8 MiB Speed Test")
                    }
                    benchResult?.let { r ->
                        Text(
                            String.format(Locale.US, "Write: %.1f MB/s  •  Read: %.1f MB/s  (%d MiB)", r.writeMbPerSec, r.readMbPerSec, r.sizeMb),
                            style = TelemetryMonoSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        item(key = "usb_fs_matrix_title") {
            Text("FILESYSTEM COMPATIBILITY MATRIX", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
        items(matrix, key = { it.name }) { row ->
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(row.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text("Read: ${row.readSupport}  •  Write: ${row.writeSupport}", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    Text(row.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        item(key = "usb_eject_guide") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("SAFE EJECT CHECKLIST", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("1. Confirm zero active copy/archive jobs in Automation Center.\n2. Close open media or document previews from the USB drive.\n3. Use Android Settings → Storage → Eject before unplugging.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

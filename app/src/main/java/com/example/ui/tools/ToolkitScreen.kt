package com.example.ui.tools

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.analysis.DuplicateGroup
import com.example.data.analysis.FileAnalysisTools
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun ToolkitScreen(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    var duplicateGroups by remember { mutableStateOf<List<DuplicateGroup>>(emptyList()) }
    var emptyFolders by remember { mutableStateOf<List<File>>(emptyList()) }
    var statusText by remember { mutableStateOf("Ready • 100% Offline Diagnostics") }

    val telemetry = remember { readDeviceTelemetry(context) }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("toolkit_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "tk_header") {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Toolkit & System Analyzer", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(statusText, style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // Hardware telemetry card (RAM, Storage, CPU, Battery)
        item(key = "tk_telemetry") {
            GlassCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("LIVE DEVICE TELEMETRY", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("Storage: ${FileFormatting.formatFileSize(telemetry.storageUsed)} / ${FileFormatting.formatFileSize(telemetry.storageTotal)}", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(
                        progress = { telemetry.storageFraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("RAM: ${FileFormatting.formatFileSize(telemetry.ramUsed)} / ${FileFormatting.formatFileSize(telemetry.ramTotal)}", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(
                        progress = { telemetry.ramFraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "CPU: ${telemetry.cpuCores} cores • ABI: ${telemetry.primaryAbi} • Battery: ${telemetry.batteryPct}% • Android ${Build.VERSION.RELEASE}",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Action cards
        item(key = "tk_actions") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("OFFLINE CLEANUP & DIAGNOSTICS", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            enabled = !scanning,
                            onClick = {
                                scanning = true
                                statusText = "Hashing files with SHA-256…"
                                scope.launch {
                                    val found = withContext(Dispatchers.IO) {
                                        FileAnalysisTools.findDuplicates(Environment.getExternalStorageDirectory())
                                    }
                                    duplicateGroups = found
                                    val wasted = found.sumOf { it.wastedBytes }
                                    statusText = "Found ${found.size} duplicate group(s) (${FileFormatting.formatFileSize(wasted)} reclaimable)"
                                    scanning = false
                                }
                            },
                            modifier = Modifier.weight(1f).testTag("scan_duplicates_btn")
                        ) {
                            Text("Find Duplicates")
                        }
                        OutlinedButton(
                            enabled = !scanning,
                            onClick = {
                                scanning = true
                                statusText = "Scanning empty folders…"
                                scope.launch {
                                    val empties = withContext(Dispatchers.IO) {
                                        FileAnalysisTools.findEmptyFolders(Environment.getExternalStorageDirectory())
                                    }
                                    emptyFolders = empties
                                    statusText = "Found ${empties.size} empty folder(s)"
                                    scanning = false
                                }
                            },
                            modifier = Modifier.weight(1f).testTag("scan_empty_folders_btn")
                        ) {
                            Text("Empty Folders")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            val cleared = runCatching {
                                var bytes = 0L
                                context.cacheDir.listFiles()?.forEach {
                                    bytes += if (it.isFile) it.length() else 0L
                                    it.deleteRecursively()
                                }
                                bytes
                            }.getOrDefault(0L)
                            Toast.makeText(context, "Cleared ${FileFormatting.formatFileSize(cleared)} app cache", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth().testTag("clear_cache_btn")
                    ) {
                        Text("Clear BladeRunner App Cache")
                    }
                }
            }
        }

        if (scanning) {
            item(key = "tk_loading") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator()
                }
            }
        }

        if (emptyFolders.isNotEmpty()) {
            item(key = "tk_empty_hdr") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("EMPTY FOLDERS (${emptyFolders.size})", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Button(onClick = {
                        var deleted = 0
                        emptyFolders.forEach { if (it.delete()) deleted++ }
                        emptyFolders = emptyFolders.filter { it.exists() }
                        statusText = "Removed $deleted empty folder(s)"
                    }) {
                        Text("Delete All")
                    }
                }
            }
            items(emptyFolders.take(25), key = { "empty_${it.absolutePath}" }) { dir ->
                GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                    Text(
                        dir.absolutePath,
                        modifier = Modifier.padding(12.dp),
                        style = TelemetryMonoSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (duplicateGroups.isNotEmpty()) {
            item(key = "tk_dup_hdr") {
                Text(
                    "DUPLICATE GROUPS (${duplicateGroups.size})",
                    style = TelemetryMonoSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            items(duplicateGroups.take(25), key = { "dup_${it.sha256}" }) { group ->
                GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "${group.files.first().name} (${group.files.size} copies • ${FileFormatting.formatFileSize(group.wastedBytes)} wasted)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text("SHA-256: ${group.sha256.take(16)}…", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(
                            onClick = {
                                val extras = group.files.drop(1)
                                var removed = 0
                                extras.forEach { if (it.delete()) removed++ }
                                duplicateGroups = duplicateGroups.filterNot { it.sha256 == group.sha256 }
                                statusText = "Kept 1 copy, removed $removed duplicate(s)"
                            }
                        ) {
                            Text("Keep 1, Delete Extras")
                        }
                    }
                }
            }
        }

        item(key = "tk_spacer") { Spacer(Modifier.height(16.dp)) }
    }
}

private data class DeviceTelemetrySnapshot(
    val storageUsed: Long,
    val storageTotal: Long,
    val ramUsed: Long,
    val ramTotal: Long,
    val cpuCores: Int,
    val primaryAbi: String,
    val batteryPct: Int
) {
    val storageFraction: Float get() = if (storageTotal > 0L) (storageUsed.toFloat() / storageTotal.toFloat()).coerceIn(0f, 1f) else 0f
    val ramFraction: Float get() = if (ramTotal > 0L) (ramUsed.toFloat() / ramTotal.toFloat()).coerceIn(0f, 1f) else 0f
}

private fun readDeviceTelemetry(context: Context): DeviceTelemetrySnapshot {
    val stat = runCatching { StatFs(Environment.getExternalStorageDirectory().absolutePath) }.getOrNull()
    val sTotal = stat?.totalBytes ?: 0L
    val sFree = stat?.availableBytes ?: 0L
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memInfo = ActivityManager.MemoryInfo()
    am?.getMemoryInfo(memInfo)
    val batteryIntent = runCatching {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }.getOrNull()
    val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 0
    return DeviceTelemetrySnapshot(
        storageUsed = (sTotal - sFree).coerceAtLeast(0L),
        storageTotal = sTotal,
        ramUsed = (memInfo.totalMem - memInfo.availMem).coerceAtLeast(0L),
        ramTotal = memInfo.totalMem,
        cpuCores = Runtime.getRuntime().availableProcessors(),
        primaryAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
        batteryPct = pct
    )
}

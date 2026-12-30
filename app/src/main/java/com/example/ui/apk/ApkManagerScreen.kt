package com.example.ui.apk

import android.widget.Toast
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.FileFormatting
import com.example.data.apk.ApkInspectionReport
import com.example.data.apk.ApkManagerEngine
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun ApkManagerScreen(
    inspectedApkPath: String? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var tabIndex by remember { mutableIntStateOf(0) } // 0 = Installed, 1 = History
    var showSystem by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var inspection by remember { mutableStateOf<ApkInspectionReport?>(null) }

    val canInstall = remember(context, refreshTick) { ApkManagerEngine.canRequestInstalls(context) }
    val installedApps = remember(context, showSystem, refreshTick) { ApkManagerEngine.listInstalledApps(context, showSystem) }
    val history = remember(context, refreshTick) { ApkManagerEngine.readHistory(context) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(inspectedApkPath) {
        if (!inspectedApkPath.isNullOrBlank()) {
            scope.launch {
                val rep = withContext(Dispatchers.IO) {
                    ApkManagerEngine.inspectApkFile(context, File(inspectedApkPath))
                }
                inspection = rep
            }
        }
        onDispose { }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("apk_manager_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "apk_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("APK & App Manager", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    if (canInstall) "PackageInstaller: Ready (official system confirmation)" else "PackageInstaller: Enable 'Install unknown apps' first",
                    style = TelemetryMonoSmall,
                    color = if (canInstall) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
                if (!canInstall) {
                    Button(
                        onClick = {
                            ApkManagerEngine.unknownSourcesSettingsIntent(context)?.let { intent ->
                                runCatching { context.startActivity(intent) }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("apk_enable_install_btn")
                    ) { Text("Allow Install Unknown Apps") }
                }
            }
        }

        inspection?.let { rep ->
            item(key = "apk_inspect_card") {
                GlassCard(modifier = Modifier.fillMaxWidth(), highlighted = true) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(rep.appName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                                Text(rep.relation.label, style = TelemetryMonoSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                            }
                        }
                        if (!rep.isValid) {
                            Text(rep.errorNote ?: "Invalid APK", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        } else {
                            Text("${rep.packageName} • v${rep.versionName} (${rep.versionCode})", style = TelemetryMonoSmall)
                            Text("SDK: min ${rep.minSdk} / target ${rep.targetSdk} • Size: ${FileFormatting.formatFileSize(rep.fileSizeBytes)}", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("ABIs: ${rep.supportedAbis.joinToString()}", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Cert SHA-256: ${rep.certSha256}", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            rep.installedVersionName?.let {
                                Text("Installed version: v$it", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        ApkManagerEngine.installApkSession(context, listOf(File(rep.filePath)), rep.fileName)
                                            .onSuccess {
                                                Toast.makeText(context, "Opening Android installer confirmation…", Toast.LENGTH_SHORT).show()
                                                refreshTick++
                                            }
                                            .onFailure {
                                                Toast.makeText(context, it.message ?: "Install error", Toast.LENGTH_LONG).show()
                                            }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("apk_install_now_btn")
                                ) { Text("Install APK") }
                                TextButton(onClick = { inspection = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Close") }
                            }
                        }
                    }
                }
            }
        }

        item(key = "apk_tabs") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = tabIndex == 0, onClick = { tabIndex = 0 }, label = { Text("Installed (${installedApps.size})") })
                FilterChip(selected = tabIndex == 1, onClick = { tabIndex = 1 }, label = { Text("History (${history.size})") })
                if (tabIndex == 0) {
                    FilterChip(selected = showSystem, onClick = { showSystem = !showSystem }, label = { Text("System") })
                }
            }
        }

        if (tabIndex == 0) {
            items(installedApps.take(120), key = { it.packageName }) { app ->
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(app.appName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${app.packageName} • v${app.versionName} • ${FileFormatting.formatFileSize(app.apkSizeBytes)}", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        val exportDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "APK_Backups")
                                        val res = withContext(Dispatchers.IO) { ApkManagerEngine.exportInstalledApk(app, exportDir) }
                                        res.onSuccess { Toast.makeText(context, "Exported ${it.name}", Toast.LENGTH_SHORT).show() }
                                            .onFailure { Toast.makeText(context, it.message ?: "Export failed", Toast.LENGTH_LONG).show() }
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) { Text("Export APK") }
                            if (!app.isSystemApp) {
                                TextButton(
                                    onClick = {
                                        runCatching { context.startActivity(ApkManagerEngine.buildUninstallIntent(app.packageName)) }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) { Text("Uninstall", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
        } else {
            if (history.isEmpty()) {
                item(key = "apk_hist_empty") {
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Text("No APK installation attempts logged yet.", modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                items(history.indices.toList(), key = { "h_$it" }) { idx ->
                    val rec = history[idx]
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("${rec.fileName} — ${rec.status}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(rec.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

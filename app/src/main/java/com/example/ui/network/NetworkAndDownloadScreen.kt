package com.example.ui.network

import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.network.DownloadManagerEngine
import com.example.data.network.DownloadTaskState
import com.example.data.network.RemoteWebDavEntry
import com.example.data.network.WebDavClient
import com.example.data.network.WebDavProfile
import com.example.data.security.SecurityVaultEngine
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NetworkAndDownloadScreen(
    offlineOnlyMode: Boolean,
    onToggleOfflineOnlyMode: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profilesFile = remember { File(context.applicationContext.filesDir, "webdav_profiles.json") }

    var savedProfiles by remember { mutableStateOf(loadProfiles(profilesFile)) }
    var davLabel by remember { mutableStateOf("") }
    var davUrl by remember { mutableStateOf("https://") }
    var davUser by remember { mutableStateOf("") }
    var davPass by remember { mutableStateOf("") }
    var davStatus by remember { mutableStateOf("Ready (HTTPS recommended • Android Keystore encrypted)") }
    var remoteEntries by remember { mutableStateOf<List<RemoteWebDavEntry>>(emptyList()) }

    var downloadUrl by remember { mutableStateOf("") }
    var downloads by remember { mutableStateOf<List<DownloadTaskState>>(emptyList()) }
    val cancelFlags = remember { ConcurrentHashMap<String, AtomicBoolean>() }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("network_download_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "net_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("WebDAV & Download Manager", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    if (offlineOnlyMode) "Offline-Only Mode: ON — all network actions blocked" else "Offline-Only Mode: OFF — user-initiated HTTPS enabled",
                    style = TelemetryMonoSmall,
                    color = if (offlineOnlyMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
                FilledTonalButton(
                    onClick = { onToggleOfflineOnlyMode(!offlineOnlyMode) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("net_offline_toggle_btn")
                ) {
                    Text(if (offlineOnlyMode) "Allow User-Initiated Network" else "Lock Back to Offline-Only")
                }
            }
        }

        // Saved Encrypted Profiles
        if (savedProfiles.isNotEmpty()) {
            item(key = "net_saved_profiles") {
                val activeProfile = savedProfiles.firstOrNull { it.baseUrl == davUrl && it.username == davUser }
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            Text(
                                "SAVED ENCRYPTED PROFILES (${savedProfiles.size})",
                                style = TelemetryMonoSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (activeProfile != null) {
                                TextButton(
                                    onClick = {
                                        val updated = savedProfiles.filterNot { it.id == activeProfile.id }
                                        saveProfiles(profilesFile, updated)
                                        savedProfiles = updated
                                        davStatus = "Deleted saved profile: ${activeProfile.label}"
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("net_delete_profile_btn")
                                ) {
                                    Text("Delete", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            savedProfiles.forEach { profile ->
                                FilterChip(
                                    selected = davUrl == profile.baseUrl && davUser == profile.username,
                                    onClick = {
                                        davLabel = profile.label
                                        davUrl = profile.baseUrl
                                        davUser = profile.username
                                        davPass = SecurityVaultEngine.decryptSecret(profile.encryptedPassword).getOrDefault("")
                                        davStatus = "Loaded encrypted profile: ${profile.label}"
                                    },
                                    label = { Text(profile.label) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // WebDAV Client Card
        item(key = "net_webdav") {
            GlassCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("HTTPS WEBDAV CONNECTOR", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    OutlinedTextField(value = davLabel, onValueChange = { davLabel = it }, label = { Text("Profile Name (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = davUrl, onValueChange = { davUrl = it }, label = { Text("WebDAV Server URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = davUser, onValueChange = { davUser = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        value = davPass,
                        onValueChange = { davPass = it },
                        label = { Text("Password (encrypted in Keystore)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(davStatus, style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                scope.launch {
                                    davStatus = "Testing connection…"
                                    val res = withContext(Dispatchers.IO) {
                                        WebDavClient.testConnection(davUrl, davUser, davPass, offlineOnlyMode)
                                    }
                                    davStatus = res.getOrElse { it.message ?: "Failed" }
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("Test") }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    davStatus = "Listing remote folder…"
                                    val res = withContext(Dispatchers.IO) {
                                        WebDavClient.listFolder(davUrl, davUser, davPass, offlineOnlyMode)
                                    }
                                    res.onSuccess {
                                        remoteEntries = it
                                        davStatus = "Loaded ${it.size} remote item(s)."
                                    }.onFailure { davStatus = it.message ?: "PROPFIND failed." }
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("Browse") }
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    val clean = WebDavClient.validateEndpointUrl(davUrl)
                                    val enc = SecurityVaultEngine.encryptSecret(davPass).getOrThrow()
                                    val label = davLabel.trim().ifBlank { clean.substringAfter("://").substringBefore('/') }
                                    val profile = WebDavProfile(UUID.randomUUID().toString().take(8), label, clean, davUser.trim(), enc)
                                    val updated = (listOf(profile) + savedProfiles.filterNot { it.baseUrl == clean && it.username == profile.username }).take(12)
                                    saveProfiles(profilesFile, updated)
                                    savedProfiles = updated
                                    davStatus = "Saved encrypted profile '$label' (Keystore AES-256-GCM)."
                                }.onFailure { davStatus = it.message ?: "Could not save profile." }
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("Save Profile") }
                    }
                }
            }
        }

        if (remoteEntries.isNotEmpty()) {
            items(remoteEntries, key = { it.href }) { entry ->
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                if (entry.isDirectory) "Remote folder" else FileFormatting.formatFileSize(entry.sizeBytes),
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Resumable Download Manager
        item(key = "net_dl_box") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("RESUMABLE DOWNLOAD MANAGER", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    OutlinedTextField(
                        value = downloadUrl,
                        onValueChange = { downloadUrl = it },
                        label = { Text("Direct HTTPS File URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            val rawUrl = downloadUrl.trim()
                            if (rawUrl.isBlank()) {
                                Toast.makeText(context, "Enter a file URL first.", Toast.LENGTH_SHORT).show()
                                return@Button
                            }
                            val dlDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, "Downloads")
                            val target = DownloadManagerEngine.resolveUniqueTarget(dlDir, DownloadManagerEngine.inferFileNameFromUrl(rawUrl))
                            val taskId = UUID.randomUUID().toString().take(8)
                            val cancelFlag = AtomicBoolean(false)
                            cancelFlags[taskId] = cancelFlag
                            downloads = listOf(DownloadTaskState(taskId, rawUrl, target.name, target.absolutePath, 0L, -1L, 0L, status = "Downloading")) + downloads
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    DownloadManagerEngine.downloadWithResume(
                                        url = rawUrl,
                                        targetFile = target,
                                        offlineOnlyMode = offlineOnlyMode,
                                        isCancelled = { cancelFlag.get() },
                                        onProgress = { done, total, speed ->
                                            scope.launch(Dispatchers.Main) {
                                                downloads = downloads.map {
                                                    if (it.id == taskId) it.copy(bytesDone = done, bytesTotal = total, speedBytesPerSec = speed) else it
                                                }
                                            }
                                        }
                                    )
                                }
                                cancelFlags.remove(taskId)
                                downloads = downloads.map {
                                    if (it.id == taskId) {
                                        res.fold(
                                            onSuccess = { sha -> it.copy(status = "Verified", sha256 = sha.take(16) + "…", bytesTotal = if (it.bytesTotal > 0L) it.bytesTotal else it.bytesDone) },
                                            onFailure = { err -> it.copy(status = if (cancelFlag.get()) "Paused (.part kept)" else "Failed", error = err.message) }
                                        )
                                    } else it
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("Start Download") }
                }
            }
        }

        items(downloads, key = { it.id }) { task ->
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${task.fileName} — ${task.status}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (task.status == "Downloading") {
                        if (task.bytesTotal > 0L) {
                            LinearProgressIndicator(progress = { task.progressFraction }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        val etaText = if (task.etaSeconds >= 0L) " • ETA ${task.etaSeconds}s" else ""
                        Text(
                            "${FileFormatting.formatFileSize(task.bytesDone)} • ${FileFormatting.formatFileSize(task.speedBytesPerSec)}/s$etaText",
                            style = TelemetryMonoSmall
                        )
                        TextButton(
                            onClick = { cancelFlags[task.id]?.set(true) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("Pause / Cancel") }
                    }
                    if (task.sha256.isNotBlank()) Text("SHA-256: ${task.sha256}", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                    task.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
            }
        }

        item(key = "net_honest_note") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("PROTOCOL TRANSPARENCY", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "Implemented natively: HTTPS WebDAV (with Keystore AES-256-GCM saved profiles), Resumable HTTP(S) Downloads with Pause/Cancel, and zero-permission Android SAF Document Provider pinning. SFTP, SMB, and FTPS require separate audited protocol libraries not bundled in this build.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun loadProfiles(file: File): List<WebDavProfile> = runCatching {
    if (!file.exists()) return emptyList()
    val arr = JSONArray(file.readText(Charsets.UTF_8))
    buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            add(WebDavProfile(o.optString("id"), o.optString("label"), o.optString("url"), o.optString("user"), o.optString("encPass")))
        }
    }
}.getOrDefault(emptyList())

private fun saveProfiles(file: File, list: List<WebDavProfile>) {
    runCatching {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(JSONObject().put("id", p.id).put("label", p.label).put("url", p.baseUrl).put("user", p.username).put("encPass", p.encryptedPassword))
        }
        val tmp = File(file.parentFile, ".webdav_profiles.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(arr.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }
}

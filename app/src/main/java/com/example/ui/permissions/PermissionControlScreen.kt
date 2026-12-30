package com.example.ui.permissions

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.permissions.PermissionActionKind
import com.example.data.permissions.PermissionCategory
import com.example.data.permissions.PermissionControlCenter
import com.example.data.permissions.PermissionEntry
import com.example.data.permissions.PermissionStatus
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall

@Composable
fun PermissionControlScreen(
    offlineOnlyMode: Boolean,
    onToggleOfflineOnlyMode: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var requestedIds by remember { mutableStateOf(setOf<String>()) }
    var refreshTick by remember { mutableStateOf(0) }
    var activeRuntimeId by remember { mutableStateOf<String?>(null) }

    val entries = remember(context, offlineOnlyMode, requestedIds, refreshTick) {
        PermissionControlCenter.auditAll(context, offlineOnlyMode, requestedIds)
    }

    // Automatically re-check permission state whenever returning from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val runtimeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        activeRuntimeId?.let { id ->
            if (!granted) requestedIds = requestedIds + id
        }
        refreshTick++
    }

    val grouped = remember(entries) {
        PermissionCategory.entries.mapNotNull { cat ->
            val items = entries.filter { it.category == cat }
            if (items.isEmpty()) null else cat to items
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("permission_control_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "perm_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Permission Control Center", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) • Auto-refreshes on resume",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item(key = "perm_notice") {
            GlassCard(modifier = Modifier.fillMaxWidth(), highlighted = true) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("TRANSPARENT PRIVACY & MANIFEST NOTICE", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "Permissions are requested only when you use each feature. Turning Offline-Only Mode ON blocks all runtime network calls, though INTERNET remains declared in the APK manifest for optional WebDAV/Downloads.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FilledTonalButton(
                        onClick = { onToggleOfflineOnlyMode(!offlineOnlyMode) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("perm_offline_toggle_btn")
                    ) {
                        Text(if (offlineOnlyMode) "Offline-Only Mode: ON (Tap to allow WebDAV/DL)" else "Offline-Only Mode: OFF (Tap to lock offline)")
                    }
                }
            }
        }

        grouped.forEach { (category, list) ->
            item(key = "cat_${category.name}") {
                Text(
                    text = "${category.code}. ${category.title.uppercase()}",
                    style = TelemetryMonoSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            items(list, key = { it.id }) { entry ->
                PermissionRowCard(
                    entry = entry,
                    onAction = {
                        when (entry.actionKind) {
                            PermissionActionKind.REQUEST_RUNTIME -> {
                                val perm = entry.runtimePermission
                                if (perm != null) {
                                    activeRuntimeId = entry.id
                                    runtimeLauncher.launch(perm)
                                }
                            }
                            PermissionActionKind.TOGGLE_OFFLINE_MODE -> {
                                onToggleOfflineOnlyMode(!offlineOnlyMode)
                            }
                            PermissionActionKind.NONE -> Unit
                            else -> {
                                val intent = PermissionControlCenter.buildSettingsIntent(context, entry.actionKind)
                                if (intent != null) {
                                    runCatching { context.startActivity(intent) }
                                        .onFailure {
                                            Toast.makeText(context, "Unable to open Settings screen.", Toast.LENGTH_SHORT).show()
                                        }
                                }
                            }
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun PermissionRowCard(
    entry: PermissionEntry,
    onAction: () -> Unit
) {
    val badgeColor = when (entry.status) {
        PermissionStatus.GRANTED, PermissionStatus.NOT_REQUIRED_API -> MaterialTheme.colorScheme.primaryContainer
        PermissionStatus.OFFLINE_GUARDED -> MaterialTheme.colorScheme.secondaryContainer
        PermissionStatus.DENIED, PermissionStatus.PERMANENTLY_DENIED -> MaterialTheme.colorScheme.errorContainer
        PermissionStatus.HARDWARE_MISSING -> MaterialTheme.colorScheme.surfaceVariant
    }
    val badgeTextColor = when (entry.status) {
        PermissionStatus.GRANTED, PermissionStatus.NOT_REQUIRED_API -> MaterialTheme.colorScheme.onPrimaryContainer
        PermissionStatus.OFFLINE_GUARDED -> MaterialTheme.colorScheme.onSecondaryContainer
        PermissionStatus.DENIED, PermissionStatus.PERMANENTLY_DENIED -> MaterialTheme.colorScheme.onErrorContainer
        PermissionStatus.HARDWARE_MISSING -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(entry.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(entry.manifestKey, style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Surface(shape = RoundedCornerShape(10.dp), color = badgeColor) {
                    Text(
                        text = entry.status.label,
                        style = TelemetryMonoSmall,
                        color = badgeTextColor,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            Text(entry.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (entry.actionKind != PermissionActionKind.NONE && entry.status != PermissionStatus.GRANTED && entry.status != PermissionStatus.NOT_REQUIRED_API) {
                val label = when (entry.actionKind) {
                    PermissionActionKind.REQUEST_RUNTIME -> "Request Permission"
                    PermissionActionKind.OPEN_ALL_FILES_SETTINGS -> "Open All Files Settings"
                    PermissionActionKind.OPEN_INSTALL_UNKNOWN_SETTINGS -> "Open Install Unknown Apps"
                    PermissionActionKind.OPEN_NOTIFICATION_SETTINGS -> "Open Notification Settings"
                    PermissionActionKind.OPEN_BATTERY_SETTINGS -> "Open Battery Settings"
                    PermissionActionKind.OPEN_APP_DETAILS_SETTINGS -> "Open App Settings"
                    PermissionActionKind.TOGGLE_OFFLINE_MODE -> "Toggle Offline-Only Mode"
                    PermissionActionKind.NONE -> ""
                }
                Button(
                    onClick = onAction,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("perm_action_${entry.id}")
                ) {
                    Text(label)
                }
            }
        }
    }
}

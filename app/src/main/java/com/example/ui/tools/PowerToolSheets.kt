package com.example.ui.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.security.VaultEntry
import com.example.data.tools.InstalledAppSummary
import com.example.data.tools.TrashItem
import com.example.ui.components.tvFocusOutline
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SafeVaultSheet(
    isConfigured: Boolean,
    isUnlocked: Boolean,
    entries: List<VaultEntry>,
    isBusy: Boolean,
    errorMessage: String?,
    onSetNewPin: (String) -> Unit,
    onUnlockWithPin: (String) -> Unit,
    onLockVault: () -> Unit,
    onImportFileIntoVault: () -> Unit,
    onRestoreEntry: (VaultEntry) -> Unit,
    onDeleteEntry: (VaultEntry) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pinInput by remember { mutableStateOf("") }
    var confirmPinInput by remember { mutableStateOf("") }
    var localValidationError by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 28.dp)
                .testTag("safe_vault_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Encrypted Safe Folder", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        text = "AES-256-GCM • AndroidKeyStore • 100% Offline",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.tvFocusOutline()) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close safe vault")
                }
            }

            if (!isConfigured) {
                Text(
                    text = "Create a 4–6 digit PIN to encrypt private files in your offline Safe Folder.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) pinInput = it },
                    label = { Text("New PIN (4–6 digits)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("vault_setup_pin_input")
                )
                OutlinedTextField(
                    value = confirmPinInput,
                    onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) confirmPinInput = it },
                    label = { Text("Confirm PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("vault_confirm_pin_input")
                )
                (localValidationError ?: errorMessage)?.let { err ->
                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = {
                        when {
                            pinInput.length < 4 -> localValidationError = "PIN must be at least 4 digits."
                            pinInput != confirmPinInput -> localValidationError = "PIN entries do not match."
                            else -> {
                                localValidationError = null
                                onSetNewPin(pinInput)
                                pinInput = ""
                                confirmPinInput = ""
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp).tvFocusOutline().testTag("vault_create_pin_btn")
                ) {
                    Text("Create Vault PIN & Unlock")
                }
            } else if (!isUnlocked) {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) pinInput = it },
                    label = { Text("Enter Vault PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("vault_unlock_pin_input")
                )
                errorMessage?.let { err ->
                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = {
                        onUnlockWithPin(pinInput)
                        pinInput = ""
                    },
                    enabled = pinInput.length >= 4 && !isBusy,
                    modifier = Modifier.fillMaxWidth().height(48.dp).tvFocusOutline().testTag("vault_unlock_btn")
                ) {
                    Text("Unlock Safe Folder")
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onImportFileIntoVault,
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("vault_import_btn")
                    ) {
                        Text("Lock File Into Vault")
                    }
                    OutlinedButton(
                        onClick = onLockVault,
                        modifier = Modifier.height(48.dp).tvFocusOutline().testTag("vault_lock_now_btn")
                    ) {
                        Text("Lock Now")
                    }
                }
                if (isBusy) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Processing AES-256-GCM operation…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider()
                if (entries.isEmpty()) {
                    Text(
                        text = "Your Safe Folder is empty. Tap 'Lock File Into Vault' to encrypt documents, photos, or keys offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    entries.forEach { entry ->
                        GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(entry.originalName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = "${FileFormatting.formatFileSize(entry.originalSizeBytes)} • ${entry.mimeType}",
                                    style = TelemetryMonoSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(
                                        onClick = { onRestoreEntry(entry) },
                                        modifier = Modifier.weight(1f).tvFocusOutline()
                                    ) {
                                        Text("Decrypt & Restore")
                                    }
                                    OutlinedButton(
                                        onClick = { onDeleteEntry(entry) },
                                        modifier = Modifier.tvFocusOutline()
                                    ) {
                                        Text("Delete")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppManagerSheet(
    apps: List<InstalledAppSummary>,
    isLoading: Boolean,
    includeSystemApps: Boolean,
    exportingPackage: String?,
    hasUsbOtgMounted: Boolean,
    onToggleIncludeSystem: (Boolean) -> Unit,
    onExportAppLocal: (InstalledAppSummary) -> Unit,
    onExportAppToUsb: (InstalledAppSummary) -> Unit,
    onOpenSystemAppInfo: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var searchQuery by remember { mutableStateOf("") }
    var sortBySize by remember { mutableStateOf(false) }

    val filteredApps = remember(apps, searchQuery, sortBySize) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        val matched = if (q.isEmpty()) apps else apps.filter {
            it.appName.lowercase(Locale.ROOT).contains(q) ||
                it.packageName.lowercase(Locale.ROOT).contains(q)
        }
        if (sortBySize) matched.sortedByDescending { it.totalApkSizeBytes } else matched
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 28.dp)
                .testTag("app_manager_sheet"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("App Manager & APK Backup", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        text = "${filteredApps.size} apps • Export .apk & split .apks bundles offline",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.tvFocusOutline()) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close app manager")
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search app name or package…") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !includeSystemApps,
                    onClick = { onToggleIncludeSystem(false) },
                    label = { Text("User Apps") }
                )
                FilterChip(
                    selected = includeSystemApps,
                    onClick = { onToggleIncludeSystem(true) },
                    label = { Text("Include System") }
                )
                FilterChip(
                    selected = sortBySize,
                    onClick = { sortBySize = !sortBySize },
                    label = { Text(if (sortBySize) "Largest First" else "A–Z") }
                )
            }

            if (isLoading) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("Loading installed apps…", style = MaterialTheme.typography.bodySmall)
                }
            } else {
                filteredApps.take(80).forEach { app ->
                    val isExportingThis = exportingPackage == app.packageName
                    GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(app.appName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        text = "${app.packageName} • v${app.versionName}",
                                        style = TelemetryMonoSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = if (app.hasSplitApks) "SPLIT (${app.splitApkPaths.size + 1})" else "APK",
                                        style = TelemetryMonoSmall,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = "Total APK size: ${FileFormatting.formatFileSize(app.totalApkSizeBytes)}",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilledTonalButton(
                                    onClick = { onExportAppLocal(app) },
                                    enabled = !isExportingThis,
                                    modifier = Modifier.weight(1f).tvFocusOutline()
                                ) {
                                    Text(if (isExportingThis) "Exporting…" else "Backup .${app.exportExtension}")
                                }
                                if (hasUsbOtgMounted) {
                                    OutlinedButton(
                                        onClick = { onExportAppToUsb(app) },
                                        enabled = !isExportingThis,
                                        modifier = Modifier.tvFocusOutline()
                                    ) {
                                        Text("To USB")
                                    }
                                }
                                OutlinedButton(
                                    onClick = { onOpenSystemAppInfo(app.packageName) },
                                    modifier = Modifier.tvFocusOutline()
                                ) {
                                    Text("Info")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecycleBinSheet(
    items: List<TrashItem>,
    onRestore: (TrashItem) -> Unit,
    onDeletePermanently: (TrashItem) -> Unit,
    onEmptyTrash: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 28.dp)
                .testTag("recycle_bin_sheet"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Safe Recycle Bin", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        text = "${items.size} recoverable item(s)",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (items.isNotEmpty()) {
                    OutlinedButton(onClick = onEmptyTrash, modifier = Modifier.tvFocusOutline()) {
                        Text("Empty Trash")
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.tvFocusOutline()) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close recycle bin")
                }
            }

            if (items.isEmpty()) {
                Text(
                    text = "Trash is empty. When Safe Recycle Bin is enabled in Settings, deleted internal files can be restored here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                items.forEach { item ->
                    GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(item.originalName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = "${FileFormatting.formatFileSize(item.sizeBytes)} • ${item.originalPath}",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(
                                    onClick = { onRestore(item) },
                                    modifier = Modifier.weight(1f).tvFocusOutline()
                                ) {
                                    Text("Restore")
                                }
                                OutlinedButton(
                                    onClick = { onDeletePermanently(item) },
                                    modifier = Modifier.tvFocusOutline()
                                ) {
                                    Text("Erase")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

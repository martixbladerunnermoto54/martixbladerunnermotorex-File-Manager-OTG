package com.example.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.core.net.toUri
import com.example.BuildConfig
import com.example.data.AppMode
import com.example.data.UserPreferences
import com.example.ui.theme.AnimationStyle
import com.example.ui.theme.AppearanceMode
import com.example.ui.theme.CornerStyle
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall
import com.example.ui.theme.ThemeMode
import java.security.MessageDigest

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SuperSettingsScreen(
    preferences: UserPreferences,
    onUpdatePreferences: ((UserPreferences) -> UserPreferences) -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var repoInput by remember(preferences.githubRepoUrl) { mutableStateOf(preferences.githubRepoUrl) }
    val sigSha256 = remember(context) { readAppSigningSha256(context) }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("settings_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "set_header") {
            Column {
                Text("Settings & Control Center", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("100% Offline • Persistent Preferences", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // 1. Experience Mode (Simple vs Advanced)
        item(key = "set_mode") {
            GlassCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("WORKSPACE MODE", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppMode.entries.forEach { mode ->
                            FilterChip(
                                selected = preferences.appMode == mode,
                                onClick = { onUpdatePreferences { it.copy(appMode = mode) } },
                                label = { Text(mode.label) },
                                modifier = Modifier.testTag("mode_chip_${mode.name.lowercase()}")
                            )
                        }
                    }
                    Text(
                        if (preferences.appMode == AppMode.SIMPLE)
                            "Clean Google Files-style browsing with zero clutter."
                        else
                            "Unlocks hidden files toggle, hex tools, diagnostics, and full power controls.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 2. Smart Archive Replacement (4 Independent Switches) & Offline Guard
        item(key = "set_archive_policy") {
            GlassCard(modifier = Modifier.fillMaxWidth(), highlighted = true) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("SMART ARCHIVE REPLACEMENT (4 SWITCHES)", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    SettingSwitchRow(
                        title = "1. Smart Archive Replacement",
                        subtitle = "Master switch enabling verified temp-file replacement workflows",
                        checked = preferences.smartArchiveReplacement,
                        onCheckedChange = { onUpdatePreferences { p -> p.copy(smartArchiveReplacement = it) } },
                        testTag = "pref_smart_archive_switch"
                    )
                    SettingSwitchRow(
                        title = "2. Replace existing archive on compress",
                        subtitle = "Safely swaps a newly verified archive over an existing archive with the same name",
                        checked = preferences.replaceExistingArchiveAfterCompress,
                        onCheckedChange = { onUpdatePreferences { p -> p.copy(replaceExistingArchiveAfterCompress = it) } },
                        testTag = "pref_replace_existing_archive_switch"
                    )
                    SettingSwitchRow(
                        title = "3. Delete original archive after extract",
                        subtitle = "Removes the old ZIP/TAR/GZ/BZ2 only after extracted files are saved & verified",
                        checked = preferences.deleteSourceAfterExtract,
                        onCheckedChange = { onUpdatePreferences { p -> p.copy(deleteSourceAfterExtract = it) } },
                        testTag = "pref_delete_after_extract_switch"
                    )
                    SettingSwitchRow(
                        title = "4. Preserve original source files",
                        subtitle = "Safety lock: keeps source files intact unless explicitly switched OFF",
                        checked = preferences.preserveOriginalFiles,
                        onCheckedChange = { onUpdatePreferences { p -> p.copy(preserveOriginalFiles = it, deleteSourceAfterCompress = !it) } },
                        testTag = "pref_preserve_originals_switch"
                    )
                    SettingSwitchRow(
                        title = "Offline-Only Mode (Privacy Lock)",
                        subtitle = "Blocks WebDAV and Download Manager runtime network calls when ON",
                        checked = preferences.offlineOnlyMode,
                        onCheckedChange = { onUpdatePreferences { p -> p.copy(offlineOnlyMode = it) } },
                        testTag = "pref_offline_only_switch"
                    )
                    SettingSwitchRow(
                        title = "Verify integrity before delete (CRC32)",
                        subtitle = "Never removes originals if archive verification fails",
                        checked = preferences.verifyAfterArchiveOp,
                        onCheckedChange = { onUpdatePreferences { p -> p.copy(verifyAfterArchiveOp = it) } },
                        testTag = "pref_verify_archive_switch"
                    )
                    SettingSwitchRow(
                        title = "Show hidden dotfiles (.*)",
                        subtitle = "Display dot-prefixed config files in Browser",
                        checked = preferences.showHiddenFiles,
                        onCheckedChange = { onUpdatePreferences { p -> p.copy(showHiddenFiles = it) } },
                        testTag = "pref_show_hidden_switch"
                    )
                }
            }
        }

        // 3. Appearance & Custom Theme Studio
        item(key = "set_theme") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("APPEARANCE & THEME ENGINE", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppearanceMode.entries.forEach { a ->
                            FilterChip(
                                selected = preferences.appearanceMode == a,
                                onClick = { onUpdatePreferences { it.copy(appearanceMode = a) } },
                                label = { Text(a.label) }
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { t ->
                            FilterChip(
                                selected = preferences.themeMode == t,
                                onClick = { onUpdatePreferences { it.copy(themeMode = t) } },
                                label = { Text(t.label) }
                            )
                        }
                    }
                    CustomThemeStudioSection(
                        preferences = preferences,
                        onSelectCustomColors = { p, s ->
                            onUpdatePreferences { it.copy(customPrimaryArgb = p, customSecondaryArgb = s) }
                        },
                        onChangeGlassBlurIntensity = { b ->
                            onUpdatePreferences { it.copy(glassBlurIntensity = b) }
                        },
                        onSelectCornerStyle = { c ->
                            onUpdatePreferences { it.copy(cornerStyle = c) }
                        },
                        onSelectAnimationStyle = { a ->
                            onUpdatePreferences { it.copy(animationStyle = a) }
                        },
                        onResetCustomTheme = {
                            onUpdatePreferences {
                                it.copy(
                                    customPrimaryArgb = 0L,
                                    customSecondaryArgb = 0L,
                                    glassBlurIntensity = 0.72f,
                                    cornerStyle = CornerStyle.BALANCED,
                                    animationStyle = AnimationStyle.SMOOTH
                                )
                            }
                        }
                    )
                }
            }
        }

        // 4. Permissions & GitHub Releases Update Hub (offline-safe browser handoff)
        item(key = "set_about_updates") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("PERMISSIONS & GITHUB RELEASES", style = TelemetryMonoSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "BladeRunner OTG v${BuildConfig.VERSION_NAME} (Code ${BuildConfig.VERSION_CODE})\nPrimary ABI: ${Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"} • Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = onRequestAllFilesAccess, modifier = Modifier.fillMaxWidth()) {
                        Text("Open All Files Access Settings")
                    }
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Signing SHA-256", sigSha256))
                            Toast.makeText(context, "Copied Signing Certificate SHA-256", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Copy Signing SHA-256: ${sigSha256.take(14)}…")
                    }
                    OutlinedTextField(
                        value = repoInput,
                        onValueChange = {
                            repoInput = it
                            onUpdatePreferences { p -> p.copy(githubRepoUrl = it) }
                        },
                        label = { Text("GitHub Repository URL or owner/repo") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            val url = GithubReleaseLinkHelper.normalizeReleasesUrl(repoInput)
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }.onFailure {
                                Toast.makeText(context, "No browser available to open Releases", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("open_github_releases_btn")
                    ) {
                        Text("Check GitHub Releases in Browser")
                    }
                }
            }
        }

        item(key = "set_spacer") { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = Modifier.testTag(testTag))
    }
}

private fun readAppSigningSha256(context: Context): String = runCatching {
    val pm = context.packageManager
    val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            .signatures?.firstOrNull()?.toByteArray()
    }
    if (sigBytes == null) "Unavailable"
    else MessageDigest.getInstance("SHA-256").digest(sigBytes).joinToString("") { "%02X".format(it) }
}.getOrDefault("Unavailable")

package com.example.ui.cloud

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.SavedFolderRoot
import com.example.ui.components.tvFocusOutline
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall

/**
 * Dedicated "Cloud / Other" bottom navigation tab — 100% offline!
 * Connects to Google Drive, OneDrive, Dropbox, Nextcloud, SMB/LAN providers,
 * and other installed Android Document Providers via persistent SAF tree URIs,
 * so pinned cloud folders open directly inside the unified browser without re-picking.
 */
@Composable
fun CloudStorageScreen(
    savedCloudRoots: List<SavedFolderRoot>,
    onConnectCloudProvider: () -> Unit,
    onOpenCloudRoot: (SavedFolderRoot) -> Unit,
    onRemoveCloudRoot: (SavedFolderRoot) -> Unit,
    onOpenExternalSingleFile: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("cloud_storage_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "cloud_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Other & Cloud Storage",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "100% Offline • Android Storage Document Providers",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item(key = "cloud_hero_card") {
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                elevated = true
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = CyberIcons.CloudDrive,
                                contentDescription = "Cloud storage providers",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Connect Google Drive & Cloud Apps",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Pin folders from installed Drive, OneDrive, Dropbox, Nextcloud, or SMB apps once — zero internet permission needed inside BladeRunner OTG.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onConnectCloudProvider,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .tvFocusOutline()
                                .testTag("cloud_connect_folder_btn")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Pin Cloud Folder")
                        }
                        FilledTonalButton(
                            onClick = onOpenExternalSingleFile,
                            modifier = Modifier
                                .height(48.dp)
                                .tvFocusOutline()
                                .testTag("cloud_open_drive_file_btn")
                        ) {
                            Text("Open Drive File")
                        }
                    }
                }
            }
        }

        item(key = "cloud_pinned_title") {
            Text(
                text = "PINNED PROVIDERS (${savedCloudRoots.size})",
                style = TelemetryMonoSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (savedCloudRoots.isEmpty()) {
            item(key = "cloud_empty") {
                GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "No cloud folders pinned yet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Tap \"Pin Cloud Folder\" above and choose Google Drive, OneDrive, Dropbox, Nextcloud, or another storage provider from Android's sidebar menu (☰). Or tap \"Open Drive File\" to stream a video, song, or document straight from Google Drive.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(savedCloudRoots, key = { it.uriString }) { root ->
                val providerBadge = rememberProviderLabel(root.uriString)
                GlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .tvFocusOutline(RoundedCornerShape(16.dp))
                        .clickable { onOpenCloudRoot(root) }
                        .testTag("cloud_mount_${root.displayName}"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = CyberIcons.CloudDrive,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = root.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "$providerBadge • Persistent Access",
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = { onRemoveCloudRoot(root) },
                            modifier = Modifier.tvFocusOutline()
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Unpin ${root.displayName}")
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "Browse ${root.displayName}",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        item(key = "cloud_supported_info") {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "COMPATIBLE STORAGE PROVIDERS",
                        style = TelemetryMonoSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Google Drive • OneDrive • Dropbox • Nextcloud • Box • LAN / SMB Document Providers • Termux & External SD Trees",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item(key = "cloud_spacer") { Spacer(Modifier.height(12.dp)) }
    }
}

private fun rememberProviderLabel(uriString: String): String {
    val lower = uriString.lowercase(java.util.Locale.US)
    return when {
        "google" in lower && "drive" in lower -> "Google Drive"
        "onedrive" in lower || "skydrive" in lower -> "OneDrive"
        "dropbox" in lower -> "Dropbox"
        "nextcloud" in lower || "owncloud" in lower -> "Nextcloud"
        "smb" in lower || "lan" in lower -> "Network / SMB"
        "externalstorage" in lower -> "External Storage Tree"
        else -> "Storage Provider"
    }
}

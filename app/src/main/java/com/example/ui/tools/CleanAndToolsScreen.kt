package com.example.ui.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.security.VaultEntry
import com.example.data.tools.TrashItem
import com.example.ui.components.tvFocusOutline
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall
import java.io.File

/**
 * Dedicated Clean & Tools Hub (Tab 2):
 * - Duplicate File Finder (Size -> Quick Hash -> SHA-256)
 * - Storage Analyzer & Large Files
 * - Empty Folders Scanner & Cleaner
 * - Safe Recycle Bin (Restore / Empty Trash)
 * - AES-256-GCM Encrypted Safe Folder Vault
 * - Play-Compliant App Manager & Split-APK (.apk/.apks) Exporter
 * - Dual-Pane Explorer, Recursive Search & OTG Health Check
 */
@Composable
fun CleanAndToolsScreen(
    trashItems: List<TrashItem>,
    vaultEntries: List<VaultEntry>,
    isVaultConfigured: Boolean,
    isVaultUnlocked: Boolean,
    emptyFolders: List<File>,
    isScanningEmptyFolders: Boolean,
    onOpenDuplicateFinder: () -> Unit,
    onOpenStorageAnalyzer: () -> Unit,
    onScanEmptyFolders: () -> Unit,
    onDeleteEmptyFolders: () -> Unit,
    onOpenRecycleBin: () -> Unit,
    onOpenSafeVault: () -> Unit,
    onOpenAppManager: () -> Unit,
    onOpenDualPane: () -> Unit,
    onOpenRecursiveSearch: () -> Unit,
    onOpenOtgHealthCheck: () -> Unit,
    onPickOfficeOrPdfFile: () -> Unit = {},
    onBrowseDocuments: () -> Unit = {},
    onPickArchiveFile: () -> Unit = {},
    onBrowseArchives: () -> Unit = {},
    onPickApksToPackXapk: () -> Unit = {},
    onPickXapkToExtractApks: () -> Unit = {},
    onBrowseApks: () -> Unit = {},
    onPickFileToVerifyHash: () -> Unit = {},
    onOpenPermissionsCenter: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val trashTotalBytes = trashItems.sumOf { it.sizeBytes }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("clean_and_tools_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "clean_tools_header") {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Super Tools & Office Suite",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Offline Office & PDF • ZArchiver • APK ↔ XAPK • Vault & Clean",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 0A. Offline Office & PDF Suite
        item(key = "tool_office_suite") {
            ToolFeatureCard(
                badge = "OFFLINE OFFICE & PDF SUITE",
                title = "Word, Excel, PowerPoint, PDF & Code Reader",
                description = "Open Microsoft Office (.docx, .xlsx, .pptx), OpenDocument (.odt, .ods, .odp), PDF, CSV/TSV spreadsheets, Markdown, and source code 100% offline."
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onPickOfficeOrPdfFile,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_open_office_btn")
                    ) {
                        Text("Open File…")
                    }
                    OutlinedButton(
                        onClick = onBrowseDocuments,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_browse_docs_btn")
                    ) {
                        Text("Browse Docs")
                    }
                }
            }
        }

        // 0B. ZArchiver / WinRAR Archive Manager
        item(key = "tool_archive_manager") {
            ToolFeatureCard(
                badge = "ZARCHIVER / WINRAR ENGINE",
                title = "Universal Archive Manager",
                description = "Browse, test integrity, selectively extract, and create ZIP, TAR, GZ, TGZ, 7Z, and password-protected archives with 256 KB buffered streaming."
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onPickArchiveFile,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_open_archive_btn")
                    ) {
                        Text("Open Archive…")
                    }
                    OutlinedButton(
                        onClick = onBrowseArchives,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_browse_archives_btn")
                    ) {
                        Text("All Archives")
                    }
                }
            }
        }

        // 0C. Bidirectional APK <-> XAPK Converter
        item(key = "tool_apk_xapk_converter") {
            ToolFeatureCard(
                badge = "APK ↔ XAPK / APKS / APKM",
                title = "APK ↔ XAPK Bundle Converter",
                description = "Package one or more .apk / .obb files into a standards-compliant .xapk bundle, or extract any .xapk, .apks, or .apkm bundle into standalone .apk files."
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onPickApksToPackXapk,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_apk_to_xapk_btn")
                    ) {
                        Text("APK → XAPK")
                    }
                    FilledTonalButton(
                        onClick = onPickXapkToExtractApks,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_xapk_to_apk_btn")
                    ) {
                        Text("XAPK → APK")
                    }
                }
                OutlinedButton(
                    onClick = onBrowseApks,
                    modifier = Modifier.fillMaxWidth().height(48.dp).tvFocusOutline().testTag("tools_browse_apks_btn")
                ) {
                    Text("Browse APK & XAPK Files")
                }
            }
        }

        // 1. Storage Hygiene Card (Files-by-Google style)
        item(key = "tool_storage_hygiene") {
            ToolFeatureCard(
                badge = "STORAGE HYGIENE",
                title = "Duplicate Finder & Storage Analyzer",
                description = "3-stage SHA-256 duplicate scanner (size → quick hash → full SHA-256) and category breakdown across phone & USB OTG."
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onOpenDuplicateFinder,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_duplicate_btn")
                    ) {
                        Text("Find Duplicates")
                    }
                    OutlinedButton(
                        onClick = onOpenStorageAnalyzer,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_analyzer_btn")
                    ) {
                        Text("Analyze Space")
                    }
                }
            }
        }

        // 2. Encrypted Safe Folder Vault
        item(key = "tool_safe_vault") {
            ToolFeatureCard(
                badge = "AES-256-GCM PRIVACY",
                title = "Encrypted Safe Folder Vault",
                description = when {
                    !isVaultConfigured -> "Set a 4–6 digit PIN to lock private documents and photos with hardware-backed AndroidKeyStore AES-256-GCM encryption."
                    isVaultUnlocked -> "Unlocked • ${vaultEntries.size} encrypted file(s) secured inside private vault storage."
                    else -> "Locked • ${vaultEntries.size} encrypted file(s) protected by your PIN & AES-256-GCM."
                }
            ) {
                FilledTonalButton(
                    onClick = onOpenSafeVault,
                    modifier = Modifier.fillMaxWidth().height(48.dp).tvFocusOutline().testTag("tools_safe_vault_btn")
                ) {
                    Text(
                        when {
                            !isVaultConfigured -> "Set Up Safe Folder Vault"
                            isVaultUnlocked -> "Open Unlocked Vault (${vaultEntries.size})"
                            else -> "Unlock Safe Folder Vault"
                        }
                    )
                }
            }
        }

        // 3. App Manager & Split-APK Backup
        item(key = "tool_app_manager") {
            ToolFeatureCard(
                badge = "APK & SPLIT-APK BACKUP",
                title = "App Manager & Offline Exporter",
                description = "Inspect installed user & system apps, view split APK bundles, and back up .apk or .apks archives directly to internal storage or USB OTG."
            ) {
                FilledTonalButton(
                    onClick = onOpenAppManager,
                    modifier = Modifier.fillMaxWidth().height(48.dp).tvFocusOutline().testTag("tools_app_manager_btn")
                ) {
                    Text("Open App Manager")
                }
            }
        }

        // 4. Recycle Bin & Empty Folders
        item(key = "tool_trash_and_empty") {
            ToolFeatureCard(
                badge = "SAFE CLEANUP",
                title = "Recycle Bin & Empty Folders",
                description = "Trash holds ${trashItems.size} item(s) (${FileFormatting.formatFileSize(trashTotalBytes)}). Scan internal folders to clear leftover empty directories safely."
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onOpenRecycleBin,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_recycle_bin_btn")
                    ) {
                        Text("Trash (${trashItems.size})")
                    }
                    OutlinedButton(
                        onClick = onScanEmptyFolders,
                        enabled = !isScanningEmptyFolders,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_scan_empty_btn")
                    ) {
                        if (isScanningEmptyFolders) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Scan Empty")
                        }
                    }
                }
                if (emptyFolders.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Found ${emptyFolders.size} empty folder(s)",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        FilledTonalButton(
                            onClick = onDeleteEmptyFolders,
                            modifier = Modifier.tvFocusOutline().testTag("tools_clean_empty_btn")
                        ) {
                            Text("Clean All")
                        }
                    }
                }
            }
        }

        // 5. Pro Explorer & USB Diagnostics Shortcuts
        item(key = "tool_pro_shortcuts") {
            ToolFeatureCard(
                badge = "POWER WORKFLOWS",
                title = "Dual-Pane Sync, Deep Search & USB OTG",
                description = "Compare folders side-by-side, run recursive filters, inspect MD5/SHA-1/SHA-256/CRC32 checksums, or run USB OTG diagnostics."
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onOpenDualPane,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_dual_pane_btn")
                    ) {
                        Text("Dual-Pane")
                    }
                    OutlinedButton(
                        onClick = onOpenRecursiveSearch,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_recursive_search_btn")
                    ) {
                        Text("Deep Search")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onPickFileToVerifyHash,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_verify_hash_btn")
                    ) {
                        Text("Verify Hash")
                    }
                    OutlinedButton(
                        onClick = onOpenPermissionsCenter,
                        modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("tools_permissions_btn")
                    ) {
                        Text("Permissions")
                    }
                }
                OutlinedButton(
                    onClick = onOpenOtgHealthCheck,
                    modifier = Modifier.fillMaxWidth().height(48.dp).tvFocusOutline().testTag("tools_otg_health_btn")
                ) {
                    Text("USB OTG Hardware & Health Check")
                }
            }
        }

        item(key = "tools_bottom_spacer") {
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun ToolFeatureCard(
    badge: String,
    title: String,
    description: String,
    actions: @Composable () -> Unit
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = badge,
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            actions()
        }
    }
}

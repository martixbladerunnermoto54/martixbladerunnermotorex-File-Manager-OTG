package com.example.ui.media

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FileFormatting
import com.example.data.UnifiedNode
import com.example.data.media.MediaPlaybackUiState
import com.example.ui.components.tvFocusOutline
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.CategoryAudioTint
import com.example.ui.theme.CategoryVideoTint
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall

enum class MediaHubFilter(val label: String) {
    VIDEOS("Videos"),
    AUDIO("Audio & Folders"),
    RECENT("Recent"),
    QUEUE("Active Queue")
}

data class MediaFolderGroup(
    val folderName: String,
    val sourceLabel: String,
    val items: List<UnifiedNode>
)

/**
 * Dedicated Media Hub destination:
 * - Local & USB OTG video library
 * - Audio folders & tracks with one-tap "Play Folder as Queue"
 * - Recently played media & Active Queue management
 * - Quick shortcut to Equalizer & Bass Boost
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaHubScreen(
    mediaState: MediaPlaybackUiState,
    videoItems: List<UnifiedNode>,
    audioFolders: List<MediaFolderGroup>,
    isScanning: Boolean,
    onRefreshScan: () -> Unit,
    onPlayVideo: (UnifiedNode) -> Unit,
    onPlayAudioFolder: (List<UnifiedNode>, Int) -> Unit,
    onOpenFullAudioPlayer: () -> Unit,
    onOpenEqualizer: () -> Unit,
    onBrowseVideosInExplorer: () -> Unit,
    onBrowseAudioInExplorer: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedFilter by remember { mutableStateOf(MediaHubFilter.VIDEOS) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("media_hub_screen"),
        contentPadding = PaddingValues(top = 6.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "media_hub_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Media Hub",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Offline Video & Audio • Direct Local & USB OTG Streaming",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onRefreshScan,
                    modifier = Modifier.tvFocusOutline().testTag("media_hub_refresh_btn")
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Rescan media libraries")
                }
            }
        }

        item(key = "media_hub_filters") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MediaHubFilter.entries.forEach { filter ->
                    val countBadge = when (filter) {
                        MediaHubFilter.VIDEOS -> videoItems.size
                        MediaHubFilter.AUDIO -> audioFolders.sumOf { it.items.size }
                        MediaHubFilter.RECENT -> mediaState.recentMedia.size
                        MediaHubFilter.QUEUE -> mediaState.audioQueue.size
                    }
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { selectedFilter = filter },
                        label = { Text("${filter.label} ($countBadge)") },
                        modifier = Modifier.tvFocusOutline().testTag("media_filter_${filter.name.lowercase()}")
                    )
                }
            }
        }

        item(key = "media_hub_quick_tools") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onOpenEqualizer,
                    modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("media_hub_eq_btn")
                ) {
                    Text("EQ (${mediaState.equalizerPreset.label})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = {
                        if (mediaState.hasActiveAudioSession) onOpenFullAudioPlayer()
                        else onBrowseVideosInExplorer()
                    },
                    modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline().testTag("media_hub_browse_btn")
                ) {
                    Text(
                        if (mediaState.hasActiveAudioSession) "Now Playing" else "Browse Media",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (isScanning) {
            item(key = "media_hub_loading") {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Scanning internal storage & mounted USB OTG media…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        when (selectedFilter) {
            MediaHubFilter.VIDEOS -> {
                if (videoItems.isEmpty() && !isScanning) {
                    item(key = "empty_videos") {
                        MediaEmptyStateCard(
                            title = "No local or USB videos indexed yet",
                            subtitle = "Grant storage access or browse any folder / USB pen drive to stream MP4, MKV, WebM, and HEVC videos offline.",
                            actionLabel = "Browse Video Folders",
                            onAction = onBrowseVideosInExplorer
                        )
                    }
                } else {
                    items(videoItems, key = { "vid_${it.uriString}" }) { node ->
                        MediaNodeRowCard(
                            node = node,
                            tint = CategoryVideoTint,
                            actionHint = "PLAY",
                            onClick = { onPlayVideo(node) }
                        )
                    }
                }
            }

            MediaHubFilter.AUDIO -> {
                if (audioFolders.isEmpty() && !isScanning) {
                    item(key = "empty_audio") {
                        MediaEmptyStateCard(
                            title = "No audio folders discovered yet",
                            subtitle = "Browse music folders on internal storage or USB OTG drives and tap any track to play the folder as a queue.",
                            actionLabel = "Browse Audio Folders",
                            onAction = onBrowseAudioInExplorer
                        )
                    }
                } else {
                    items(audioFolders, key = { "afolder_${it.folderName}_${it.sourceLabel}" }) { group ->
                        GlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = group.folderName,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${group.items.size} tracks • ${group.sourceLabel}",
                                            style = TelemetryMonoSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    FilledTonalButton(
                                        onClick = { onPlayAudioFolder(group.items, 0) },
                                        modifier = Modifier.tvFocusOutline()
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Text("Play All")
                                    }
                                }
                                group.items.take(4).forEachIndexed { idx, track ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .tvFocusOutline(RoundedCornerShape(10.dp))
                                            .clickable { onPlayAudioFolder(group.items, idx) }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = track.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = FileFormatting.formatFileSize(track.sizeBytes),
                                            style = TelemetryMonoSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            MediaHubFilter.RECENT -> {
                if (mediaState.recentMedia.isEmpty()) {
                    item(key = "empty_recent") {
                        MediaEmptyStateCard(
                            title = "No recently played media",
                            subtitle = "Videos and audio tracks you open from internal storage or USB OTG will appear here for instant resume.",
                            actionLabel = "Browse Storage",
                            onAction = onBrowseVideosInExplorer
                        )
                    }
                } else {
                    items(mediaState.recentMedia, key = { "rec_${it.uriString}" }) { node ->
                        MediaNodeRowCard(
                            node = node,
                            tint = if (node.isVideoPlayable) CategoryVideoTint else CategoryAudioTint,
                            actionHint = "RESUME",
                            onClick = {
                                if (node.isVideoPlayable) onPlayVideo(node)
                                else onPlayAudioFolder(listOf(node), 0)
                            }
                        )
                    }
                }
            }

            MediaHubFilter.QUEUE -> {
                if (mediaState.audioQueue.isEmpty()) {
                    item(key = "empty_queue") {
                        MediaEmptyStateCard(
                            title = "Playback queue is empty",
                            subtitle = "Start playing any music track or tap 'Play All' on an audio folder to build a live playback queue.",
                            actionLabel = "View Audio Folders",
                            onAction = { selectedFilter = MediaHubFilter.AUDIO }
                        )
                    }
                } else {
                    itemsIndexed(mediaState.audioQueue, key = { idx, item -> "q_${idx}_${item.uriString}" }) { idx, node ->
                        val isCurrent = idx == mediaState.audioQueueIndex
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .tvFocusOutline(RoundedCornerShape(14.dp))
                                .clickable { onPlayAudioFolder(mediaState.audioQueue, idx) },
                            highlighted = isCurrent
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${idx + 1}.",
                                    style = TelemetryMonoSmall,
                                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Bold
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = node.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${node.nodeSource.label} • ${FileFormatting.formatFileSize(node.sizeBytes)}",
                                        style = TelemetryMonoSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isCurrent) {
                                    Text(
                                        text = if (mediaState.isAudioPlaying) "PLAYING" else "PAUSED",
                                        style = TelemetryMonoSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "media_hub_spacer") {
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun MediaNodeRowCard(
    node: UnifiedNode,
    tint: androidx.compose.ui.graphics.Color,
    actionHint: String,
    onClick: () -> Unit
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .tvFocusOutline(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = tint.copy(alpha = 0.14f),
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (node.isVideoPlayable) CyberIcons.VideoFile else CyberIcons.AudioFile,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = node.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${node.nodeSource.label} • ${node.extension.uppercase()} • ${FileFormatting.formatFileSize(node.sizeBytes)}",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = actionHint,
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun MediaEmptyStateCard(
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FilledTonalButton(
                onClick = onAction,
                modifier = Modifier.height(48.dp).tvFocusOutline()
            ) {
                Text(actionLabel)
            }
        }
    }
}

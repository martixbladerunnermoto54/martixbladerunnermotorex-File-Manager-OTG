@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.example.ui.media

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.media.AbLoopMath
import com.example.data.media.LrcLyricsParser
import com.example.data.media.Media3SessionHost
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall
import kotlinx.coroutines.delay
import java.io.File

/**
 * Musicolet-style offline audio player backed by shared Media3SessionHost:
 * - 3 independent queue slots (Q1 / Q2 / Q3)
 * - Synced .lrc lyrics viewer with tap-to-seek
 * - Playback speed control & A-B loop repeat
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioPlayerOverlay(
    initialTrack: FileItem,
    queueCandidates: List<FileItem>,
    onClose: () -> Unit
) {
    BackHandler { onClose() }
    val context = LocalContext.current
    val player = remember { Media3SessionHost.getOrCreateAudioPlayer(context) }

    var activeQueueSlot by remember { mutableIntStateOf(0) }
    val queues = remember {
        mutableStateOf(
            listOf(
                if (queueCandidates.isEmpty()) listOf(initialTrack) else queueCandidates,
                listOf(initialTrack),
                emptyList()
            )
        )
    }
    var currentTrack by remember { mutableStateOf(initialTrack) }
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var speed by remember { mutableFloatStateOf(1.0f) }
    var loopA by remember { mutableStateOf<Long?>(null) }
    var loopB by remember { mutableStateOf<Long?>(null) }
    var showLyrics by remember { mutableStateOf(false) }

    // Auto-load sidecar .lrc lyrics if local file exists
    val lyricLines = remember(currentTrack.uriString) {
        if (currentTrack.uri.scheme == "file") {
            val f = File(currentTrack.uri.path.orEmpty())
            val lrcFile = File(f.parentFile, "${f.nameWithoutExtension}.lrc")
            if (lrcFile.exists() && lrcFile.canRead()) {
                LrcLyricsParser.parse(runCatching { lrcFile.readText() }.getOrDefault(""))
            } else emptyList()
        } else emptyList()
    }

    LaunchedEffect(currentTrack.uriString) {
        player.setMediaItem(MediaItem.fromUri(currentTrack.uriString.toUri()))
        player.prepare()
        player.playWhenReady = true
        Media3SessionHost.startServiceIfNeeded(context)
    }

    LaunchedEffect(speed) {
        player.setPlaybackSpeed(speed)
    }

    LaunchedEffect(player, loopA, loopB) {
        while (true) {
            isPlaying = player.isPlaying
            positionMs = player.currentPosition.coerceAtLeast(0L)
            durationMs = player.duration.coerceAtLeast(0L)
            if (AbLoopMath.shouldLoopBack(positionMs, loopA, loopB)) {
                loopA?.let { player.seekTo(it) }
            }
            delay(250L)
        }
    }

    val activeLyricsIdx = remember(lyricLines, positionMs) {
        LrcLyricsParser.activeLineIndex(lyricLines, positionMs)
    }
    val activeQueue = queues.value[activeQueueSlot]

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .testTag("audio_player_overlay"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose, modifier = Modifier.testTag("audio_close_btn")) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close audio player")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Musicolet-Style Audio Deck", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "Queue Slot Q${activeQueueSlot + 1} • ${activeQueue.size} track(s) • Offline Media3",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Queue slot switcher
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (0..2).forEach { slot ->
                    FilterChip(
                        selected = activeQueueSlot == slot,
                        onClick = { activeQueueSlot = slot },
                        label = { Text("Q${slot + 1} (${queues.value[slot].size})") },
                        modifier = Modifier.testTag("audio_queue_slot_$slot")
                    )
                }
                Spacer(Modifier.weight(1f))
                FilterChip(
                    selected = showLyrics,
                    onClick = { showLyrics = !showLyrics },
                    label = { Text("Lyrics") }
                )
            }

            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                elevated = true
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = currentTrack.name.substringBeforeLast('.'),
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${FileFormatting.formatFileSize(currentTrack.sizeBytes)} • Speed ${speed}x",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(FileFormatting.formatDuration(positionMs), style = TelemetryMonoSmall)
                        Slider(
                            value = positionMs.toFloat(),
                            onValueChange = {
                                positionMs = it.toLong()
                                player.seekTo(it.toLong())
                            },
                            valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(),
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                        )
                        Text(FileFormatting.formatDuration(durationMs), style = TelemetryMonoSmall)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        OutlinedButton(onClick = { player.seekTo((positionMs - 10_000L).coerceAtLeast(0L)) }) {
                            Text("-10s")
                        }
                        Spacer(Modifier.width(10.dp))
                        Button(
                            onClick = { if (player.isPlaying) player.pause() else player.play() },
                            modifier = Modifier.testTag("audio_play_pause_btn")
                        ) {
                            Text(if (isPlaying) "Pause" else "Play")
                        }
                        Spacer(Modifier.width(10.dp))
                        OutlinedButton(onClick = { player.seekTo((positionMs + 10_000L).coerceAtMost(durationMs.coerceAtLeast(positionMs + 10_000L))) }) {
                            Text("+10s")
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { sp ->
                            FilterChip(
                                selected = speed == sp,
                                onClick = { speed = sp },
                                label = { Text("${sp}x") }
                            )
                        }
                        FilterChip(
                            selected = loopA != null,
                            onClick = {
                                val (a, b) = AbLoopMath.nextState(positionMs, loopA, loopB)
                                loopA = a
                                loopB = b
                            },
                            label = { Text(if (loopA == null) "A-B" else if (loopB == null) "A Set" else "Looping") }
                        )
                    }
                }
            }

            if (showLyrics) {
                GlassCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (lyricLines.isEmpty()) {
                        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("No sidecar .lrc lyrics found", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Place a matching .lrc file next to this song for tap-to-seek synchronized lyrics.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                            itemsIndexed(lyricLines) { idx, line ->
                                val isActive = idx == activeLyricsIdx
                                Text(
                                    text = "${FileFormatting.formatDuration(line.timestampMs)}  ${line.text}",
                                    color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { player.seekTo(line.timestampMs) }
                                        .padding(vertical = 8.dp, horizontal = 6.dp)
                                )
                            }
                        }
                    }
                }
            } else {
                Text(
                    "ACTIVE QUEUE (${activeQueue.size})",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(activeQueue) { _, track ->
                        val active = track.uriString == currentTrack.uriString
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { currentTrack = track }
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = track.name,
                                    modifier = Modifier.weight(1f),
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(FileFormatting.formatFileSize(track.sizeBytes), style = TelemetryMonoSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

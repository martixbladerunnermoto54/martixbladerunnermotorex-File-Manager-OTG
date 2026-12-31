package com.example.ui.media

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.EqualizerPreset
import com.example.data.media.LrcLyricsParser
import com.example.data.media.MediaPlaybackUiState
import com.example.data.media.formatMediaDuration
import com.example.ui.components.tvFocusOutline
import com.example.ui.icons.CyberIcons
import com.example.ui.theme.CategoryAudioTint
import com.example.ui.theme.GlassCard
import com.example.ui.theme.TelemetryMonoSmall
import kotlin.math.abs

/**
 * Persistent Mini-Player bar docked above bottom navigation whenever an audio
 * track or folder queue is loaded.
 */
@Composable
fun AudioMiniPlayerBar(
    state: MediaPlaybackUiState,
    onExpandFullPlayer: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onStopAndClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!state.hasActiveAudioSession) return
    val progress = if (state.audioDurationMs > 0L) {
        (state.audioPositionMs.toFloat() / state.audioDurationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .tvFocusOutline(RoundedCornerShape(16.dp))
            .clickable(onClick = onExpandFullPlayer)
            .testTag("audio_mini_player_bar"),
        shape = RoundedCornerShape(16.dp),
        elevated = true
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(3.dp)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = CategoryAudioTint.copy(alpha = 0.16f),
                    modifier = Modifier.size(40.dp)
                ) {
                    val art = state.activeAudioArt
                    if (art != null && !art.isRecycled) {
                        Image(
                            bitmap = art.asImageBitmap(),
                            contentDescription = "Track artwork",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(40.dp)
                        )
                    } else {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(CyberIcons.AudioFile, contentDescription = null, tint = CategoryAudioTint, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.activeAudioTitle.ifBlank { state.activeAudioNode?.name.orEmpty() },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${state.activeAudioArtist} • ${formatMediaDuration(state.audioPositionMs)} / ${formatMediaDuration(state.audioDurationMs)}",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FilledTonalButton(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.tvFocusOutline().testTag("mini_player_play_pause_btn")
                ) {
                    Text(if (state.isAudioPlaying) "Pause" else "Play")
                }
                OutlinedButton(
                    onClick = onNextTrack,
                    modifier = Modifier.tvFocusOutline().testTag("mini_player_next_btn")
                ) {
                    Text("Next")
                }
                IconButton(
                    onClick = onStopAndClose,
                    modifier = Modifier.tvFocusOutline().testTag("mini_player_close_btn")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Stop audio playback")
                }
            }
        }
    }
}

/**
 * Full-Screen Expandable Audio Player Sheet with Queue Management,
 * Speed/Pitch controls, Sleep Timer, and Equalizer trigger.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UniversalAudioPlayerSheet(
    state: MediaPlaybackUiState,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectPitch: (Float) -> Unit,
    onSelectSleepTimerMinutes: (Int) -> Unit,
    onOpenEqualizer: () -> Unit,
    onPlayQueueIndex: (Int) -> Unit,
    onRemoveQueueIndex: (Int) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onSwitchQueueSlot: (Int) -> Unit = {},
    onToggleAbLoop: () -> Unit = {},
    onStopAndClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showLyrics by remember(state.activeAudioNode?.uriString) { mutableStateOf(false) }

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
                .testTag("full_audio_player_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Universal Audio Player", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        text = "Queue ${state.audioQueueIndex + 1} of ${state.audioQueue.size} • ${state.activeAudioNode?.nodeSource?.label ?: "Offline"}",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.tvFocusOutline()) {
                    Icon(Icons.Rounded.Close, contentDescription = "Minimize audio player")
                }
            }

            // Artwork + Metadata Card
            GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = CategoryAudioTint.copy(alpha = 0.16f),
                        modifier = Modifier.size(72.dp)
                    ) {
                        val art = state.activeAudioArt
                        if (art != null && !art.isRecycled) {
                            Image(
                                bitmap = art.asImageBitmap(),
                                contentDescription = "Album artwork",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(72.dp)
                            )
                        } else {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(CyberIcons.AudioFile, contentDescription = null, tint = CategoryAudioTint, modifier = Modifier.size(34.dp))
                            }
                        }
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = state.activeAudioTitle.ifBlank { state.activeAudioNode?.name.orEmpty() },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = state.activeAudioArtist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                        if (state.activeAudioAlbum.isNotBlank()) {
                            Text(
                                text = state.activeAudioAlbum,
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        val codecBadge = listOfNotNull(
                            state.activeAudioNode?.extension?.uppercase(java.util.Locale.US)?.takeIf { it.isNotBlank() },
                            state.activeAudioBitrateKbps?.let { "$it kbps" },
                            state.activeAudioNode?.sizeBytes?.takeIf { it > 0L }?.let { com.example.data.FileFormatting.formatFileSize(it) }
                        ).joinToString(" • ")
                        if (codecBadge.isNotBlank()) {
                            Text(
                                text = codecBadge,
                                style = TelemetryMonoSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            state.audioErrorMessage?.let { err ->
                Text(text = err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            // Seek Slider (smooth local scrub preview, seeks on release)
            var scrubbingFraction by remember { mutableStateOf<Float?>(null) }
            val displayedFraction = scrubbingFraction ?: if (state.audioDurationMs > 0L) {
                (state.audioPositionMs.toFloat() / state.audioDurationMs.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            val displayedPosMs = if (scrubbingFraction != null && state.audioDurationMs > 0L) {
                ((scrubbingFraction ?: 0f) * state.audioDurationMs).toLong()
            } else {
                state.audioPositionMs
            }
            Column {
                Slider(
                    value = displayedFraction,
                    onValueChange = { frac -> scrubbingFraction = frac.coerceIn(0f, 1f) },
                    onValueChangeFinished = {
                        val target = scrubbingFraction
                        scrubbingFraction = null
                        if (target != null && state.audioDurationMs > 0L) {
                            onSeekTo((target * state.audioDurationMs).toLong())
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatMediaDuration(displayedPosMs), style = TelemetryMonoSmall)
                    Text(formatMediaDuration(state.audioDurationMs), style = TelemetryMonoSmall)
                }
            }

            // Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = onPrevious, modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline()) {
                    Text("Prev")
                }
                Button(
                    onClick = onTogglePlayPause,
                    modifier = Modifier.weight(1.3f).height(48.dp).tvFocusOutline().testTag("full_audio_play_pause_btn")
                ) {
                    if (state.isAudioPlaying) {
                        val barColor = MaterialTheme.colorScheme.onPrimary
                        Canvas(modifier = Modifier.size(16.dp)) {
                            val barW = size.width * 0.28f
                            val barH = size.height * 0.76f
                            val topY = (size.height - barH) / 2f
                            val radius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                            drawRoundRect(
                                color = barColor,
                                topLeft = Offset(size.width * 0.14f, topY),
                                size = Size(barW, barH),
                                cornerRadius = radius
                            )
                            drawRoundRect(
                                color = barColor,
                                topLeft = Offset(size.width * 0.58f, topY),
                                size = Size(barW, barH),
                                cornerRadius = radius
                            )
                        }
                    } else {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(if (state.isAudioPlaying) "Pause" else "Play")
                }
                OutlinedButton(onClick = onNext, modifier = Modifier.weight(1f).height(48.dp).tvFocusOutline()) {
                    Text("Next")
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = state.shuffleEnabled,
                    onClick = onToggleShuffle,
                    label = { Text("Shuffle") },
                    modifier = Modifier.tvFocusOutline()
                )
                FilterChip(
                    selected = state.repeatMode.ordinal > 0,
                    onClick = onCycleRepeat,
                    label = { Text(state.repeatMode.label) },
                    modifier = Modifier.tvFocusOutline()
                )
                val abLabel = when {
                    state.audioLoopStartMs == null -> "A-B Loop"
                    state.audioLoopEndMs == null -> "Set B (${formatMediaDuration(state.audioLoopStartMs)})"
                    else -> "A–B ${formatMediaDuration(state.audioLoopStartMs)}–${formatMediaDuration(state.audioLoopEndMs)}"
                }
                FilterChip(
                    selected = state.audioLoopStartMs != null,
                    onClick = onToggleAbLoop,
                    label = { Text(abLabel) },
                    modifier = Modifier.tvFocusOutline().testTag("full_audio_ab_loop_btn")
                )
                if (state.activeAudioLyrics.isNotBlank()) {
                    FilterChip(
                        selected = showLyrics,
                        onClick = { showLyrics = !showLyrics },
                        label = { Text("Lyrics") },
                        modifier = Modifier.tvFocusOutline().testTag("full_audio_lyrics_btn")
                    )
                }
                FilledTonalButton(
                    onClick = onOpenEqualizer,
                    modifier = Modifier.tvFocusOutline().testTag("full_audio_open_eq_btn")
                ) {
                    Text("EQ & Bass (${state.equalizerPreset.label})")
                }
            }

            if (showLyrics && state.activeAudioLyrics.isNotBlank()) {
                val syncedLines = state.syncedLyrics
                val activeLyricIdx = remember(syncedLines, state.audioPositionMs) {
                    LrcLyricsParser.activeLineIndex(syncedLines, state.audioPositionMs)
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (syncedLines.isNotEmpty()) "SYNCED LYRICS (.LRC — TAP LINE TO SEEK)" else "OFFLINE LYRICS (.TXT)",
                            style = TelemetryMonoSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                        if (syncedLines.isNotEmpty()) {
                            syncedLines.forEachIndexed { idx, lyric ->
                                val isCurrent = idx == activeLyricIdx
                                Text(
                                    text = lyric.text,
                                    style = if (isCurrent) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSeekTo(lyric.timestampMs) }
                                        .padding(vertical = 2.dp)
                                )
                            }
                        } else {
                            Text(
                                text = state.activeAudioLyrics,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            // Speed & Pitch
            Text("PLAYBACK SPEED & PITCH", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { spd ->
                    FilterChip(
                        selected = abs(state.audioSpeed - spd) < 0.01f,
                        onClick = { onSelectSpeed(spd) },
                        label = { Text("${spd}x") },
                        modifier = Modifier.tvFocusOutline()
                    )
                }
                listOf(0.85f to "Low Pitch", 1.0f to "Normal Pitch", 1.15f to "High Pitch").forEach { (pitch, label) ->
                    FilterChip(
                        selected = abs(state.audioPitch - pitch) < 0.02f,
                        onClick = { onSelectPitch(pitch) },
                        label = { Text(label) },
                        modifier = Modifier.tvFocusOutline()
                    )
                }
            }

            // Sleep Timer
            Text(
                text = if (state.sleepTimerRemainingSec > 0) {
                    "SLEEP TIMER (${state.sleepTimerRemainingSec / 60}m ${state.sleepTimerRemainingSec % 60}s left)"
                } else {
                    "SLEEP TIMER"
                },
                style = TelemetryMonoSmall,
                color = MaterialTheme.colorScheme.primary
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "Off", 15 to "15 min", 30 to "30 min", 60 to "60 min").forEach { (mins, label) ->
                    FilterChip(
                        selected = (mins == 0 && state.sleepTimerRemainingSec == 0) ||
                            (mins > 0 && state.sleepTimerRemainingSec in ((mins - 1) * 60 + 1)..(mins * 60)),
                        onClick = { onSelectSleepTimerMinutes(mins) },
                        label = { Text(label) },
                        modifier = Modifier.tvFocusOutline()
                    )
                }
            }

            HorizontalDivider()

            // Musicolet-style 3 Independent Queues
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "MULTI-QUEUE • SLOT ${state.activeAudioQueueSlot + 1} (${state.audioQueue.size})",
                    style = TelemetryMonoSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                OutlinedButton(onClick = onStopAndClear, modifier = Modifier.tvFocusOutline()) {
                    Text("Clear Queue")
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (0..2).forEach { slot ->
                    val slotCount = state.audioQueueSlotCounts.getOrElse(slot) { 0 }
                    FilterChip(
                        selected = state.activeAudioQueueSlot == slot,
                        onClick = { onSwitchQueueSlot(slot) },
                        label = { Text("Queue ${slot + 1} ($slotCount)") },
                        modifier = Modifier.tvFocusOutline().testTag("audio_queue_slot_$slot")
                    )
                }
            }
            if (state.audioQueue.isEmpty()) {
                Text(
                    text = "Queue ${state.activeAudioQueueSlot + 1} is empty. Open any audio folder or track while this slot is active to load a separate playlist.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            state.audioQueue.forEachIndexed { idx, track ->
                val isActive = idx == state.audioQueueIndex
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .tvFocusOutline(RoundedCornerShape(12.dp))
                        .clickable { onPlayQueueIndex(idx) }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "${idx + 1}. ${track.name}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (idx > 0) {
                            OutlinedButton(
                                onClick = { onMoveQueueItem(idx, idx - 1) },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .tvFocusOutline()
                                    .semantics { contentDescription = "Move ${track.name} up in queue" }
                            ) { Text("↑") }
                        }
                        if (idx < state.audioQueue.lastIndex) {
                            OutlinedButton(
                                onClick = { onMoveQueueItem(idx, idx + 1) },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .tvFocusOutline()
                                    .semantics { contentDescription = "Move ${track.name} down in queue" }
                            ) { Text("↓") }
                        }
                        IconButton(onClick = { onRemoveQueueIndex(idx) }, modifier = Modifier.tvFocusOutline()) {
                            Icon(Icons.Rounded.Close, contentDescription = "Remove from queue", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/**
 * 5-Band Equalizer, Bass Boost & Loudness Enhancer Sheet tied to the active audioSessionId.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AudioEqualizerSheet(
    state: MediaPlaybackUiState,
    onSelectPreset: (EqualizerPreset) -> Unit,
    onChangeBandLevel: (Short, Short) -> Unit,
    onChangeBassBoost: (Int) -> Unit,
    onChangeLoudnessGain: (Int) -> Unit,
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
                .testTag("audio_equalizer_sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Equalizer & Audio FX", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        text = "Hardware AudioFX • Presets, Bass Boost & Loudness Enhancer",
                        style = TelemetryMonoSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.tvFocusOutline()) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close equalizer")
                }
            }

            Text("PRESETS", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                EqualizerPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = state.equalizerPreset == preset,
                        onClick = { onSelectPreset(preset) },
                        label = { Text(preset.label) },
                        modifier = Modifier.tvFocusOutline()
                    )
                }
            }

            if (state.eqBands.isEmpty()) {
                Text(
                    text = "Start playing any audio track to tune live hardware Equalizer bands.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text("GRAPHIC EQUALIZER BANDS", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                state.eqBands.forEach { band ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${band.centerFreqHz} Hz", style = TelemetryMonoSmall, fontWeight = FontWeight.SemiBold)
                            Text("${band.levelMb / 100f} dB", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(
                            value = band.levelMb.toFloat(),
                            onValueChange = { v -> onChangeBandLevel(band.bandIndex, v.toInt().toShort()) },
                            valueRange = band.minLevelMb.toFloat()..band.maxLevelMb.toFloat(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            HorizontalDivider()

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Bass Boost", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text("${state.bassBoostStrength / 10}%", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = state.bassBoostStrength.toFloat(),
                    onValueChange = { onChangeBassBoost(it.toInt()) },
                    valueRange = 0f..1000f,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Loudness Enhancer", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text("+${state.loudnessGainMb / 100f} dB", style = TelemetryMonoSmall, color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = state.loudnessGainMb.toFloat(),
                    onValueChange = { onChangeLoudnessGain(it.toInt()) },
                    valueRange = 0f..1500f,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

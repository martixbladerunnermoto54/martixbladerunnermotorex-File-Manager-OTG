@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.example.ui.media

import android.media.audiofx.LoudnessEnhancer
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.data.FileFormatting
import com.example.data.FileItem
import com.example.data.media.AbLoopMath
import com.example.data.media.VideoAspectMode
import com.example.data.media.VideoRepeatMode
import com.example.data.media.VideoViewportMath
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VideoPlayerOverlay(
    item: FileItem,
    onClose: () -> Unit
) {
    BackHandler { onClose() }
    val context = LocalContext.current
    var isPlaying by remember { mutableStateOf(true) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var speed by remember { mutableFloatStateOf(1.0f) }
    var zoom by remember { mutableFloatStateOf(1.0f) }
    var mirrored by remember { mutableStateOf(false) }
    var nightFilter by remember { mutableStateOf(false) }
    var boostPct by remember { mutableFloatStateOf(100f) }
    var aspectMode by remember { mutableStateOf(VideoAspectMode.FIT) }
    var repeatMode by remember { mutableStateOf(VideoRepeatMode.OFF) }
    var loopA by remember { mutableStateOf<Long?>(null) }
    var loopB by remember { mutableStateOf<Long?>(null) }
    var showControls by remember { mutableStateOf(true) }

    val exoPlayer = remember(item.uriString) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(item.uriString.toUri()))
            prepare()
            playWhenReady = true
        }
    }

    val loudness = remember(exoPlayer) {
        runCatching { LoudnessEnhancer(exoPlayer.audioSessionId) }.getOrNull()
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            runCatching { loudness?.release() }
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(boostPct, loudness) {
        val gainMb = (((boostPct - 100f) / 100f) * 1800f).toInt().coerceAtLeast(0)
        runCatching {
            loudness?.setTargetGain(gainMb)
            loudness?.enabled = gainMb > 0
        }
    }

    LaunchedEffect(speed) {
        exoPlayer.setPlaybackSpeed(speed)
    }

    LaunchedEffect(repeatMode) {
        exoPlayer.repeatMode = when (repeatMode) {
            VideoRepeatMode.OFF -> Player.REPEAT_MODE_OFF
            VideoRepeatMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
            VideoRepeatMode.REPEAT_ALL -> Player.REPEAT_MODE_ALL
        }
    }

    LaunchedEffect(exoPlayer, loopA, loopB) {
        while (true) {
            positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            durationMs = exoPlayer.duration.coerceAtLeast(0L)
            if (AbLoopMath.shouldLoopBack(positionMs, loopA, loopB)) {
                loopA?.let { exoPlayer.seekTo(it) }
            }
            delay(250L)
        }
    }

    val currentSpeedState = rememberUpdatedState(speed)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .testTag("video_player_overlay")
    ) {
        val videoBoxModifier = when (aspectMode) {
            VideoAspectMode.RATIO_16_9 -> Modifier.fillMaxWidth().aspectRatio(16f / 9f).align(Alignment.Center)
            VideoAspectMode.RATIO_4_3 -> Modifier.fillMaxWidth().aspectRatio(4f / 3f).align(Alignment.Center)
            VideoAspectMode.RATIO_21_9 -> Modifier.fillMaxWidth().aspectRatio(21f / 9f).align(Alignment.Center)
            else -> Modifier.fillMaxSize()
        }

        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
            },
            update = { pv ->
                pv.resizeMode = when (aspectMode) {
                    VideoAspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    VideoAspectMode.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    VideoAspectMode.ORIGINAL_100, VideoAspectMode.CENTERED -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            },
            modifier = videoBoxModifier
                .graphicsLayer {
                    scaleX = zoom * (if (mirrored) -1f else 1f)
                    scaleY = zoom
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { showControls = !showControls },
                        onDoubleTap = { offset ->
                            val delta = if (offset.x < size.width / 2f) -10_000L else 10_000L
                            exoPlayer.seekTo((exoPlayer.currentPosition + delta).coerceAtLeast(0L))
                        },
                        onLongPress = {
                            val prev = currentSpeedState.value
                            exoPlayer.setPlaybackSpeed(2.0f)
                            speed = 2.0f
                            // User can reset via speed chips; keep long-press snappy
                            if (prev == 2.0f) speed = 1.0f
                        }
                    )
                }
        )

        if (nightFilter) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x55FF8F00))
            )
        }

        if (showControls) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .padding(12.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onClose, modifier = Modifier.testTag("video_close_btn")) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Close video player",
                            tint = Color.White
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.name,
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${aspectMode.label} • ${speed}x • Zoom ${"%.1f".format(zoom)}x • Boost ${boostPct.toInt()}%",
                            color = Color(0xFF80DEEA),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                // Bottom controls
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xCC0D1622)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                FileFormatting.formatDuration(positionMs),
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium
                            )
                            Slider(
                                value = positionMs.toFloat(),
                                onValueChange = {
                                    positionMs = it.toLong()
                                    exoPlayer.seekTo(it.toLong())
                                },
                                valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(),
                                modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                            )
                            Text(
                                FileFormatting.formatDuration(durationMs),
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(onClick = { exoPlayer.seekTo((positionMs - 10_000L).coerceAtLeast(0L)) }) {
                                Text("-10s")
                            }
                            Spacer(Modifier.width(10.dp))
                            Button(
                                onClick = { if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play() },
                                modifier = Modifier.testTag("video_play_pause_btn")
                            ) {
                                Icon(
                                    if (isPlaying) Icons.Rounded.Refresh else Icons.Rounded.PlayArrow,
                                    contentDescription = if (isPlaying) "Pause" else "Play"
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (isPlaying) "Pause" else "Play")
                            }
                            Spacer(Modifier.width(10.dp))
                            Button(onClick = { exoPlayer.seekTo((positionMs + 10_000L).coerceAtMost(durationMs.coerceAtLeast(positionMs + 10_000L))) }) {
                                Text("+10s")
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf(0.5f, 1.0f, 1.5f, 2.0f).forEach { sp ->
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
                                label = {
                                    Text(
                                        when {
                                            loopA == null -> "A-B"
                                            loopB == null -> "A Set"
                                            else -> "A-B On"
                                        }
                                    )
                                }
                            )
                            FilterChip(
                                selected = mirrored,
                                onClick = { mirrored = !mirrored },
                                label = { Text("Mirror") }
                            )
                            FilterChip(
                                selected = nightFilter,
                                onClick = { nightFilter = !nightFilter },
                                label = { Text("Night") }
                            )
                            FilterChip(
                                selected = aspectMode != VideoAspectMode.FIT,
                                onClick = {
                                    val all = VideoAspectMode.entries
                                    aspectMode = all[(all.indexOf(aspectMode) + 1) % all.size]
                                },
                                label = { Text("Ratio: ${aspectMode.label}") }
                            )
                            FilterChip(
                                selected = repeatMode != VideoRepeatMode.OFF,
                                onClick = {
                                    val all = VideoRepeatMode.entries
                                    repeatMode = all[(all.indexOf(repeatMode) + 1) % all.size]
                                },
                                label = { Text(repeatMode.label) }
                            )
                            FilterChip(
                                selected = zoom > 1.0f,
                                onClick = { zoom = if (zoom >= 2.0f) 1.0f else VideoViewportMath.stepZoomIn(zoom) },
                                label = { Text("Zoom+") }
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Boost ${boostPct.toInt()}%", color = Color.White, style = MaterialTheme.typography.labelMedium)
                            Slider(
                                value = boostPct,
                                onValueChange = { boostPct = it },
                                valueRange = 100f..200f,
                                modifier = Modifier.weight(1f).padding(start = 8.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

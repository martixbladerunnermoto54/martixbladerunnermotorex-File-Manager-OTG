package com.example.ui.media

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.util.Rational
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.compat.PlatformCompat
import com.example.data.media.MediaPlaybackUiState
import com.example.data.media.VideoAspectMode
import com.example.data.media.formatMediaDuration
import com.example.ui.components.tvFocusOutline
import com.example.ui.theme.TelemetryMonoSmall
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-screen hardware-accelerated offline Video Player:
 * - Direct playback from Local Storage, SAF, and USB OTG streams
 * - Left-edge brightness swipe, right-edge volume swipe, horizontal/double-tap seek
 * - Playback speed (0.25x–4.0x), aspect ratio modes, audio track switcher, .srt/.vtt/.ass subtitles
 * - Screen lock, Android 8+ Picture-in-Picture (PiP), TV D-pad controls, and external-player fallback
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UniversalVideoPlayerOverlay(
    state: MediaPlaybackUiState,
    doubleTapSeekSeconds: Int,
    subtitleFontScale: Float,
    onAttachSurface: (SurfaceHolder) -> Unit,
    onDetachSurface: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onCycleAspectMode: () -> Unit,
    onToggleLock: () -> Unit,
    onSelectAudioTrack: (Int) -> Unit,
    onPickSubtitleFile: () -> Unit,
    onClearSubtitles: () -> Unit,
    onOpenExternalFallback: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var showAdvancedBar by remember { mutableStateOf(false) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var brightnessLevel by remember {
        mutableFloatStateOf(
            activity?.window?.attributes?.screenBrightness?.takeIf { it in 0f..1f } ?: 0.6f
        )
    }

    BackHandler(onBack = onClose)

    DisposableEffect(Unit) {
        onDispose {
            onDetachSurface()
        }
    }

    val videoAspectRatio = remember(state.videoWidth, state.videoHeight, state.videoAspectMode) {
        val natural = if (state.videoWidth > 0 && state.videoHeight > 0) {
            state.videoWidth.toFloat() / state.videoHeight.toFloat()
        } else {
            16f / 9f
        }
        when (state.videoAspectMode) {
            VideoAspectMode.FIT, VideoAspectMode.ORIGINAL_100 -> natural.coerceIn(0.5f, 3.0f)
            VideoAspectMode.FILL -> 16f / 9f
            VideoAspectMode.STRETCH -> 0f // signals fillMaxSize
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("universal_video_player_overlay")
            .pointerInput(state.isVideoControlsLocked, doubleTapSeekSeconds) {
                detectTapGestures(
                    onTap = {
                        controlsVisible = !controlsVisible
                    },
                    onDoubleTap = { offset ->
                        if (!state.isVideoControlsLocked) {
                            val deltaMs = doubleTapSeekSeconds * 1000L
                            if (offset.x < size.width / 2f) {
                                onSeekBy(-deltaMs)
                                gestureHudText = "-${doubleTapSeekSeconds}s"
                            } else {
                                onSeekBy(deltaMs)
                                gestureHudText = "+${doubleTapSeekSeconds}s"
                            }
                        }
                    }
                )
            }
            .pointerInput(state.isVideoControlsLocked) {
                detectDragGestures(
                    onDragEnd = { gestureHudText = null },
                    onDragCancel = { gestureHudText = null },
                    onDrag = { change, dragAmount ->
                        if (state.isVideoControlsLocked) return@detectDragGestures
                        val dx = dragAmount.x
                        val dy = dragAmount.y
                        if (abs(dx) > abs(dy) * 1.3f) {
                            val seekDelta = (dx * 120f).toLong()
                            onSeekBy(seekDelta)
                            gestureHudText = formatMediaDuration((state.videoPositionMs + seekDelta).coerceAtLeast(0L))
                        } else if (abs(dy) > 2f) {
                            val isLeftHalf = change.position.x < size.width / 2f
                            if (isLeftHalf) {
                                brightnessLevel = (brightnessLevel - dy / 500f).coerceIn(0.05f, 1.0f)
                                activity?.window?.let { win ->
                                    val params = win.attributes
                                    params.screenBrightness = brightnessLevel
                                    win.attributes = params
                                }
                                gestureHudText = "Brightness ${(brightnessLevel * 100).roundToInt()}%"
                            } else if (audioManager != null) {
                                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                val step = if (dy < 0f) 1 else -1
                                val nextVol = (curVol + step).coerceIn(0, maxVol)
                                runCatching {
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
                                }
                                gestureHudText = "Volume ${(nextVol * 100) / maxVol}%"
                            }
                        }
                    }
                )
            }
    ) {
        // Video Surface
        val surfaceModifier = if (videoAspectRatio > 0f) {
            Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .aspectRatio(videoAspectRatio)
        } else {
            Modifier.fillMaxSize()
        }

        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    keepScreenOn = true
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            onAttachSurface(holder)
                        }
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            onDetachSurface()
                        }
                    })
                }
            },
            modifier = surfaceModifier
        )

        // Active Subtitle Overlay (.srt / .vtt / .ass)
        if (state.activeSubtitleText.isNotBlank()) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = if (controlsVisible) 136.dp else 36.dp)
            ) {
                Text(
                    text = state.activeSubtitleText,
                    color = Color.White,
                    fontSize = (16f * subtitleFontScale.coerceIn(0.8f, 1.6f)).sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        // Gesture HUD Pill (Brightness / Volume / Seek)
        gestureHudText?.let { hud ->
            Surface(
                color = Color.Black.copy(alpha = 0.78f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Text(
                    text = hud,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                )
            }
        }

        // Error & External Player Fallback Card
        state.videoErrorMessage?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Hardware Decoder Notice",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(text = err, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onOpenExternalFallback,
                            modifier = Modifier.weight(1f).tvFocusOutline()
                        ) {
                            Text("Open External")
                        }
                        OutlinedButton(
                            onClick = onClose,
                            modifier = Modifier.weight(1f).tvFocusOutline()
                        ) {
                            Text("Close")
                        }
                    }
                }
            }
        }

        // Top & Bottom Overlay Controls
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.tvFocusOutline().testTag("video_close_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close video player", tint = Color.White)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.activeVideoNode?.name ?: "Video Player",
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${state.activeVideoNode?.nodeSource?.label ?: "Local"} • ${state.videoSpeed}x • ${state.videoAspectMode.label}",
                            color = Color.White.copy(alpha = 0.78f),
                            style = TelemetryMonoSmall
                        )
                    }
                    if (!state.isVideoControlsLocked && PlatformCompat.supportsPictureInPicture() && activity != null) {
                        FilledTonalButton(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    runCatching {
                                        val ratio = if (state.videoWidth > 0 && state.videoHeight > 0) {
                                            Rational(state.videoWidth, state.videoHeight)
                                        } else {
                                            Rational(16, 9)
                                        }
                                        activity.enterPictureInPictureMode(
                                            PictureInPictureParams.Builder().setAspectRatio(ratio).build()
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.tvFocusOutline().testTag("video_pip_button")
                        ) {
                            Text("PiP")
                        }
                    }
                    IconButton(
                        onClick = onToggleLock,
                        modifier = Modifier.tvFocusOutline().testTag("video_lock_button")
                    ) {
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = if (state.isVideoControlsLocked) "Unlock controls" else "Lock controls",
                            tint = if (state.isVideoControlsLocked) MaterialTheme.colorScheme.primary else Color.White
                        )
                    }
                }

                // Bottom Controls (hidden when locked)
                if (!state.isVideoControlsLocked) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (showAdvancedBar) {
                            Text("SPEED", color = Color.White.copy(alpha = 0.8f), style = TelemetryMonoSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(0.25f, 0.5f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f, 4.0f).forEach { spd ->
                                    FilterChip(
                                        selected = abs(state.videoSpeed - spd) < 0.01f,
                                        onClick = { onSelectSpeed(spd) },
                                        label = { Text("${spd}x") },
                                        modifier = Modifier.tvFocusOutline()
                                    )
                                }
                            }
                            if (state.videoAudioTracks.size > 1) {
                                Text("AUDIO TRACKS", color = Color.White.copy(alpha = 0.8f), style = TelemetryMonoSmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    state.videoAudioTracks.forEach { track ->
                                        FilterChip(
                                            selected = state.selectedVideoAudioTrackIndex == track.trackIndex,
                                            onClick = { onSelectAudioTrack(track.trackIndex) },
                                            label = { Text(track.label) },
                                            modifier = Modifier.tvFocusOutline()
                                        )
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onPickSubtitleFile,
                                    modifier = Modifier.tvFocusOutline()
                                ) {
                                    Text(state.subtitleLabel?.let { "Sub: $it" } ?: "Load .SRT/.VTT/.ASS")
                                }
                                if (state.subtitleCues.isNotEmpty()) {
                                    OutlinedButton(onClick = onClearSubtitles) { Text("Clear Sub") }
                                }
                                OutlinedButton(onClick = onOpenExternalFallback) { Text("External") }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = formatMediaDuration(state.videoPositionMs),
                                color = Color.White,
                                style = TelemetryMonoSmall
                            )
                            Slider(
                                value = if (state.videoDurationMs > 0L) {
                                    (state.videoPositionMs.toFloat() / state.videoDurationMs.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                },
                                onValueChange = { fraction ->
                                    onSeekTo((fraction * state.videoDurationMs).toLong())
                                },
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = formatMediaDuration(state.videoDurationMs),
                                color = Color.White,
                                style = TelemetryMonoSmall
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilledTonalButton(
                                    onClick = { onSeekBy(-(doubleTapSeekSeconds * 1000L)) },
                                    modifier = Modifier.tvFocusOutline()
                                ) {
                                    Text("-${doubleTapSeekSeconds}s")
                                }
                                Button(
                                    onClick = onTogglePlayPause,
                                    modifier = Modifier.tvFocusOutline().testTag("video_play_pause_btn")
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text(if (state.isVideoPlaying) "Pause" else "Play")
                                }
                                FilledTonalButton(
                                    onClick = { onSeekBy(doubleTapSeekSeconds * 1000L) },
                                    modifier = Modifier.tvFocusOutline()
                                ) {
                                    Text("+${doubleTapSeekSeconds}s")
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = onCycleAspectMode,
                                    modifier = Modifier.tvFocusOutline()
                                ) {
                                    Text(state.videoAspectMode.label, color = Color.White)
                                }
                                OutlinedButton(
                                    onClick = { showAdvancedBar = !showAdvancedBar },
                                    modifier = Modifier.tvFocusOutline().testTag("video_more_controls_btn")
                                ) {
                                    Text(if (showAdvancedBar) "Less" else "Tools", color = Color.White)
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                    }
                } else {
                    Surface(
                        color = Color.Black.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 24.dp)
                    ) {
                        Text(
                            text = "Screen Locked — tap lock icon above to unlock",
                            color = Color.White,
                            style = TelemetryMonoSmall,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }
    }
}

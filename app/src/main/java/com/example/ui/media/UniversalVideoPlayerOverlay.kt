package com.example.ui.media

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.util.Rational
import android.view.TextureView
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.compat.PlatformCompat
import com.example.data.media.EmbeddedSubtitleTrackOption
import com.example.data.media.MediaPlaybackUiState
import com.example.data.media.VideoAspectMode
import com.example.data.media.formatMediaDuration
import com.example.ui.components.tvFocusOutline
import com.example.ui.theme.TelemetryMonoSmall
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class VideoToolPanel {
    NONE,
    ZOOM_DISPLAY,
    TRACKS_SUBTITLES,
    PLAYBACK_TIMER
}

/**
 * BladeRunner OTG v3.0 Full-Featured VLC / KMPlayer-Inspired Offline Video Player.
 *
 * Features:
 * - Full HD / 4K Media3 ExoPlayer playback directly from Internal Storage, MediaStore, Cloud/SAF, and USB OTG
 * - GPU-accelerated Zoom In, Zoom Out, Pinch-to-Zoom & Pan (50%–400%), Default / Original (1:1) Resolution,
 *   Centered View, Fit to Screen, Crop to Fill, and Stretch modes
 * - Multi-audio track switcher, embedded subtitle tracks & external .srt/.vtt/.ass files with size & sync offset
 * - Playback speed (0.25x–4.0x), Loop/Repeat (Off/Video/Folder), Sleep Timer, PiP, Background Audio Play,
 *   Screen Lock, Orientation toggle, Touch Gestures (Brightness/Volume/Seek/Double-Tap), & Android TV D-pad support
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UniversalVideoPlayerOverlay(
    state: MediaPlaybackUiState,
    doubleTapSeekSeconds: Int,
    onAttachTextureView: (TextureView) -> Unit,
    onDetachTextureView: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit,
    onNextVideo: () -> Unit,
    onPreviousVideo: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectAspectMode: (VideoAspectMode) -> Unit,
    onCycleAspectMode: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onPinchTransform: (Float, Float, Float) -> Unit,
    onResetZoom: () -> Unit,
    onCycleRepeatMode: () -> Unit,
    onSelectSleepTimerMinutes: (Int) -> Unit,
    onToggleBackgroundPlay: () -> Unit,
    onSwitchToBackgroundAudio: () -> Unit,
    onToggleLock: () -> Unit,
    onSelectAudioTrack: (Int) -> Unit,
    onSelectEmbeddedSubtitle: (EmbeddedSubtitleTrackOption?) -> Unit,
    onPickSubtitleFile: () -> Unit,
    onAdjustSubtitleSync: (Long) -> Unit,
    onResetSubtitleSync: () -> Unit,
    onChangeSubtitleSize: (Float) -> Unit,
    onClearSubtitles: () -> Unit,
    onToggleAbLoop: () -> Unit = {},
    onToggleMirror: () -> Unit = {},
    onToggleNightFilter: () -> Unit = {},
    onSelectVolumeBoostPercent: (Int) -> Unit = {},
    onCaptureSnapshot: () -> Unit = {},
    onOpenExternalFallback: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val density = LocalDensity.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var activePanel by remember { mutableStateOf(VideoToolPanel.NONE) }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var isLandscapeForced by remember { mutableStateOf(false) }
    var showRemainingTime by remember { mutableStateOf(true) }
    var isHoldSpeedActive by remember { mutableStateOf(false) }
    var speedBeforeHold by remember { mutableFloatStateOf(1.0f) }
    val latestIsLocked by rememberUpdatedState(state.isVideoControlsLocked)
    val latestIsPlaying by rememberUpdatedState(state.isVideoPlaying)
    val latestVideoSpeed by rememberUpdatedState(state.videoSpeed)
    val latestVideoPositionMs by rememberUpdatedState(state.videoPositionMs)
    val latestVideoZoomScale by rememberUpdatedState(state.videoZoomScale)
    val latestIsLandscapeForced by rememberUpdatedState(isLandscapeForced)
    val latestDoubleTapSeekSec by rememberUpdatedState(doubleTapSeekSeconds)
    val originalWindowBrightness = remember(activity) {
        activity?.window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }
    var brightnessLevel by remember {
        mutableFloatStateOf(
            originalWindowBrightness.takeIf { it in 0f..1f } ?: 0.65f
        )
    }
    var scrubbingFraction by remember { mutableStateOf<Float?>(null) }

    var pipSourceRect by remember { mutableStateOf<Rect?>(null) }

    // Keep Android 12+ auto-PiP & smooth source-rect transition synced while video is playing
    LaunchedEffect(activity, state.videoWidth, state.videoHeight, state.isVideoPlaying, pipSourceRect) {
        if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && PlatformCompat.supportsPictureInPicture()) {
            runCatching {
                activity.setPictureInPictureParams(
                    buildSafePipParams(
                        videoWidth = state.videoWidth,
                        videoHeight = state.videoHeight,
                        sourceRect = pipSourceRect,
                        autoEnter = state.isVideoPlaying
                    )
                )
            }
        }
    }

    // Auto-hide gesture HUD pill smoothly after 1.1s
    LaunchedEffect(gestureHudText) {
        if (gestureHudText != null) {
            delay(1100L)
            gestureHudText = null
        }
    }

    // Auto-hide controls after 4.5s while playing (when no tool panel is open)
    LaunchedEffect(controlsVisible, state.isVideoPlaying, activePanel) {
        if (controlsVisible && state.isVideoPlaying && activePanel == VideoToolPanel.NONE) {
            delay(4500L)
            controlsVisible = false
        }
    }

    BackHandler {
        when {
            activePanel != VideoToolPanel.NONE -> activePanel = VideoToolPanel.NONE
            else -> onClose()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && PlatformCompat.supportsPictureInPicture()) {
                runCatching {
                    activity.setPictureInPictureParams(
                        PictureInPictureParams.Builder()
                            .setAutoEnterEnabled(false)
                            .build()
                    )
                }
            }
            if (latestIsLandscapeForced) {
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            activity?.window?.let { win ->
                val params = win.attributes
                params.screenBrightness = originalWindowBrightness
                win.attributes = params
            }
            onDetachTextureView()
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .onGloballyPositioned { coords ->
                val bounds = coords.boundsInWindow()
                val rect = Rect(
                    bounds.left.roundToInt(),
                    bounds.top.roundToInt(),
                    bounds.right.roundToInt(),
                    bounds.bottom.roundToInt()
                )
                if (!rect.isEmpty && rect != pipSourceRect) {
                    pipSourceRect = rect
                }
            }
            .testTag("universal_video_player_overlay")
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (keyEvent.key) {
                    Key.MediaPlayPause, Key.Spacebar -> {
                        onTogglePlayPause()
                        controlsVisible = true
                        true
                    }
                    Key.DirectionLeft -> {
                        if (!controlsVisible) {
                            onSeekBy(-(doubleTapSeekSeconds * 1000L))
                            gestureHudText = "-${doubleTapSeekSeconds}s"
                            true
                        } else {
                            false
                        }
                    }
                    Key.DirectionRight -> {
                        if (!controlsVisible) {
                            onSeekBy(doubleTapSeekSeconds * 1000L)
                            gestureHudText = "+${doubleTapSeekSeconds}s"
                            true
                        } else {
                            false
                        }
                    }
                    Key.DirectionUp, Key.DirectionDown -> {
                        if (!controlsVisible) {
                            controlsVisible = true
                            true
                        } else {
                            false
                        }
                    }
                    Key.MediaNext -> {
                        onNextVideo()
                        true
                    }
                    Key.MediaPrevious -> {
                        onPreviousVideo()
                        true
                    }
                    else -> false
                }
            }
            // Two-finger Pinch-to-Zoom & Drag-to-Pan
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    if (latestIsLocked) return@detectTransformGestures
                    if (abs(zoom - 1f) > 0.005f || latestVideoZoomScale > 1.02f) {
                        onPinchTransform(zoom, pan.x, pan.y)
                        val pct = ((latestVideoZoomScale * zoom).coerceIn(0.5f, 4.0f) * 100f).roundToInt()
                        gestureHudText = "Zoom $pct%"
                    }
                }
            }
            // Tap, Double-Tap Seek, & Long-Press Hold for Instant 2.0x Fast-Forward
            // Keyed on Unit + rememberUpdatedState so boosting speed to 2.0x never restarts & cancels the hold!
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        try {
                            tryAwaitRelease()
                        } finally {
                            if (isHoldSpeedActive) {
                                isHoldSpeedActive = false
                                onSelectSpeed(speedBeforeHold)
                            }
                        }
                    },
                    onLongPress = {
                        if (!latestIsLocked && latestIsPlaying) {
                            speedBeforeHold = latestVideoSpeed
                            isHoldSpeedActive = true
                            onSelectSpeed(2.0f)
                        }
                    },
                    onTap = {
                        if (activePanel != VideoToolPanel.NONE) {
                            activePanel = VideoToolPanel.NONE
                        } else {
                            controlsVisible = !controlsVisible
                        }
                    },
                    onDoubleTap = { offset ->
                        if (!latestIsLocked) {
                            val sec = latestDoubleTapSeekSec
                            val deltaMs = sec * 1000L
                            if (offset.x < size.width / 2f) {
                                onSeekBy(-deltaMs)
                                gestureHudText = "-${sec}s"
                            } else {
                                onSeekBy(deltaMs)
                                gestureHudText = "+${sec}s"
                            }
                        }
                    }
                )
            }
            // Single-finger Brightness / Volume / Horizontal Seek (when not zoomed)
            .pointerInput(Unit) {
                var volumeDragAccumPx = 0f
                val volumeStepPx = with(density) { 28.dp.toPx() }.coerceAtLeast(24f)
                detectDragGestures(
                    onDragStart = { volumeDragAccumPx = 0f },
                    onDragEnd = { volumeDragAccumPx = 0f },
                    onDragCancel = { volumeDragAccumPx = 0f },
                    onDrag = { change, dragAmount ->
                        if (latestIsLocked || latestVideoZoomScale > 1.05f || isHoldSpeedActive) return@detectDragGestures
                        val dx = dragAmount.x
                        val dy = dragAmount.y
                        if (abs(dx) > abs(dy) * 1.35f) {
                            volumeDragAccumPx = 0f
                            val seekDelta = (dx * 110f).toLong()
                            onSeekBy(seekDelta)
                            gestureHudText = formatMediaDuration((latestVideoPositionMs + seekDelta).coerceAtLeast(0L))
                        } else if (abs(dy) > 2.5f) {
                            val isLeftHalf = change.position.x < size.width / 2f
                            if (isLeftHalf) {
                                volumeDragAccumPx = 0f
                                brightnessLevel = (brightnessLevel - dy / 500f).coerceIn(0.05f, 1.0f)
                                activity?.window?.let { win ->
                                    val params = win.attributes
                                    params.screenBrightness = brightnessLevel
                                    win.attributes = params
                                }
                                gestureHudText = "Brightness ${(brightnessLevel * 100).roundToInt()}%"
                            } else if (audioManager != null) {
                                volumeDragAccumPx += dy
                                val stepsToApply = (-volumeDragAccumPx / volumeStepPx).toInt()
                                if (stepsToApply != 0) {
                                    volumeDragAccumPx += stepsToApply * volumeStepPx
                                    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                    val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                    val nextVol = (curVol + stepsToApply).coerceIn(0, maxVol)
                                    runCatching {
                                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextVol, 0)
                                    }
                                    gestureHudText = "Volume ${(nextVol * 100) / maxVol}%"
                                }
                            }
                        }
                    }
                )
            }
    ) {
        val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val natW = if (state.videoWidth > 0) state.videoWidth.toFloat() else 16f
        val natH = if (state.videoHeight > 0) state.videoHeight.toFloat() else 9f
        val videoRatio = (natW / natH).coerceIn(0.35f, 3.5f)
        val containerRatio = containerW / containerH

        val (targetWpx, targetHpx) = remember(
            containerW,
            containerH,
            state.videoWidth,
            state.videoHeight,
            state.videoAspectMode
        ) {
            when (state.videoAspectMode) {
                VideoAspectMode.FIT -> {
                    if (videoRatio > containerRatio) {
                        containerW to (containerW / videoRatio)
                    } else {
                        (containerH * videoRatio) to containerH
                    }
                }
                VideoAspectMode.FILL -> {
                    if (videoRatio > containerRatio) {
                        (containerH * videoRatio) to containerH
                    } else {
                        containerW to (containerW / videoRatio)
                    }
                }
                VideoAspectMode.ORIGINAL_100 -> {
                    if (state.videoWidth > 0 && state.videoHeight > 0) {
                        state.videoWidth.toFloat() to state.videoHeight.toFloat()
                    } else {
                        (containerW * 0.75f) to (containerW * 0.75f / videoRatio)
                    }
                }
                VideoAspectMode.CENTERED -> {
                    val fitW = if (videoRatio > containerRatio) containerW else containerH * videoRatio
                    val fitH = if (videoRatio > containerRatio) containerW / videoRatio else containerH
                    (fitW * 0.85f) to (fitH * 0.85f)
                }
                VideoAspectMode.RATIO_16_9 -> {
                    val targetRatio = 16f / 9f
                    if (targetRatio > containerRatio) containerW to (containerW / targetRatio)
                    else (containerH * targetRatio) to containerH
                }
                VideoAspectMode.RATIO_4_3 -> {
                    val targetRatio = 4f / 3f
                    if (targetRatio > containerRatio) containerW to (containerW / targetRatio)
                    else (containerH * targetRatio) to containerH
                }
                VideoAspectMode.RATIO_21_9 -> {
                    val targetRatio = 21f / 9f
                    if (targetRatio > containerRatio) containerW to (containerW / targetRatio)
                    else (containerH * targetRatio) to containerH
                }
                VideoAspectMode.STRETCH -> {
                    containerW to containerH
                }
            }
        }

        val surfaceWdp = with(density) { targetWpx.toDp() }
        val surfaceHdp = with(density) { targetHpx.toDp() }

        // Transform-capable TextureView for smooth Pinch-to-Zoom, Zoom +/-, Original 1:1, Centered, Fit & Crop
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    keepScreenOn = true
                    onAttachTextureView(this)
                }
            },
            update = { view ->
                view.keepScreenOn = state.isVideoPlaying
            },
            modifier = Modifier
                .align(Alignment.Center)
                .size(width = surfaceWdp, height = surfaceHdp)
                .graphicsLayer {
                    scaleX = if (state.videoMirrored) -state.videoZoomScale else state.videoZoomScale
                    scaleY = state.videoZoomScale
                    translationX = state.videoPanX
                    translationY = state.videoPanY
                }
                .testTag("video_texture_surface")
        )

        if (state.videoNightFilter) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x36FF8C00))
            )
        }

        // Buffering Indicator
        if (state.isVideoBuffering && state.videoErrorMessage == null) {
            CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // Active Subtitle Overlay (Embedded Media3 Cues OR External .srt/.vtt/.ass with Sync Offset)
        if (state.activeSubtitleText.isNotBlank()) {
            Surface(
                color = Color.Black.copy(alpha = 0.74f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = if (controlsVisible) 156.dp else 32.dp)
            ) {
                Text(
                    text = state.activeSubtitleText,
                    color = Color.White,
                    fontSize = (16f * state.subtitleSizeMultiplier.coerceIn(0.7f, 2.0f)).sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        // Hold-to-2x Fast Forward Pill
        if (isHoldSpeedActive) {
            Surface(
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.92f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .safeDrawingPadding()
                    .padding(top = 64.dp)
                    .testTag("video_hold_2x_pill")
            ) {
                Text(
                    text = "2.0x Fast Forward ▶▶",
                    color = MaterialTheme.colorScheme.onPrimary,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }

        // Gesture / Zoom HUD Pill
        gestureHudText?.let { hud ->
            Surface(
                color = Color.Black.copy(alpha = 0.80f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Text(
                    text = hud,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
            }
        }

        // Error & External Fallback Card
        state.videoErrorMessage?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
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
                        text = "Video Playback Notice",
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
                val videoOverlayChipColors = FilterChipDefaults.filterChipColors(
                    containerColor = Color.White.copy(alpha = 0.14f),
                    labelColor = Color.White,
                    iconColor = Color.White,
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
                )
                val videoOutlinedBorder = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f))
                val videoSliderColors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = Color.White.copy(alpha = 0.34f)
                )
                val topScrimBrush = Brush.verticalGradient(
                    colors = listOf(
                        Color.Black.copy(alpha = 0.88f),
                        Color.Black.copy(alpha = 0.62f),
                        Color.Transparent
                    )
                )
                val bottomScrimBrush = Brush.verticalGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color.Black.copy(alpha = 0.78f),
                        Color.Black.copy(alpha = 0.94f)
                    )
                )

                // Top Bar with high-contrast dark gradient scrim
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(topScrimBrush)
                        .padding(horizontal = 8.dp, vertical = 10.dp),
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
                        val resLabel = if (state.videoWidth > 0 && state.videoHeight > 0) {
                            "${state.videoWidth}×${state.videoHeight}"
                        } else {
                            "HD"
                        }
                        val zoomPct = (state.videoZoomScale * 100f).roundToInt()
                        Text(
                            text = "$resLabel • ${state.videoAspectMode.label} • $zoomPct% • ${state.videoSpeed}x",
                            color = Color.White.copy(alpha = 0.86f),
                            style = TelemetryMonoSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!state.isVideoControlsLocked) {
                        // Background Audio Play Shortcut
                        OutlinedButton(
                            onClick = onSwitchToBackgroundAudio,
                            border = videoOutlinedBorder,
                            modifier = Modifier.tvFocusOutline().testTag("video_bg_play_button")
                        ) {
                            Text("Bg Play", color = Color.White, style = TelemetryMonoSmall)
                        }
                        if (PlatformCompat.supportsPictureInPicture() && activity != null) {
                            FilledTonalButton(
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        runCatching {
                                            activity.enterPictureInPictureMode(
                                                buildSafePipParams(
                                                    videoWidth = state.videoWidth,
                                                    videoHeight = state.videoHeight,
                                                    sourceRect = pipSourceRect,
                                                    autoEnter = state.isVideoPlaying
                                                )
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.tvFocusOutline().testTag("video_pip_button")
                            ) {
                                Text("PiP")
                            }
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

                // Bottom Controls (hidden when locked) with high-contrast dark gradient scrim
                if (!state.isVideoControlsLocked) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(bottomScrimBrush)
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Expandable Tool Panels (Zoom & Display | Tracks & Subtitles | Speed, Loop & Timer)
                        if (activePanel != VideoToolPanel.NONE) {
                            Surface(
                                color = Color(0xFF141820).copy(alpha = 0.96f),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 260.dp)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState())
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    when (activePanel) {
                                        VideoToolPanel.ZOOM_DISPLAY -> {
                                            Text(
                                                "ZOOM & RESOLUTION (${(state.videoZoomScale * 100f).roundToInt()}%)",
                                                color = Color.White.copy(alpha = 0.90f),
                                                style = TelemetryMonoSmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                FilledTonalButton(
                                                    onClick = {
                                                        onZoomOut()
                                                        gestureHudText = "Zoom ${((state.videoZoomScale - 0.15f).coerceIn(0.5f, 4f) * 100f).roundToInt()}%"
                                                    },
                                                    modifier = Modifier.weight(1f).tvFocusOutline().testTag("video_zoom_out_btn")
                                                ) {
                                                    Text("Zoom -")
                                                }
                                                OutlinedButton(
                                                    onClick = {
                                                        onResetZoom()
                                                        gestureHudText = "Zoom 100%"
                                                    },
                                                    border = videoOutlinedBorder,
                                                    modifier = Modifier.weight(1f).tvFocusOutline().testTag("video_zoom_reset_btn")
                                                ) {
                                                    Text("100%", color = Color.White)
                                                }
                                                FilledTonalButton(
                                                    onClick = {
                                                        onZoomIn()
                                                        gestureHudText = "Zoom ${((state.videoZoomScale + 0.15f).coerceIn(0.5f, 4f) * 100f).roundToInt()}%"
                                                    },
                                                    modifier = Modifier.weight(1f).tvFocusOutline().testTag("video_zoom_in_btn")
                                                ) {
                                                    Text("Zoom +")
                                                }
                                            }
                                            Text(
                                                "DISPLAY MODE",
                                                color = Color.White.copy(alpha = 0.90f),
                                                style = TelemetryMonoSmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                VideoAspectMode.entries.forEach { mode ->
                                                    val isModeSelected = state.videoAspectMode == mode
                                                    FilterChip(
                                                        selected = isModeSelected,
                                                        onClick = {
                                                            onSelectAspectMode(mode)
                                                            gestureHudText = mode.label
                                                        },
                                                        label = { Text(mode.label) },
                                                        colors = videoOverlayChipColors,
                                                        border = FilterChipDefaults.filterChipBorder(
                                                            enabled = true,
                                                            selected = isModeSelected,
                                                            borderColor = Color.White.copy(alpha = 0.35f)
                                                        ),
                                                        modifier = Modifier.tvFocusOutline().testTag("video_mode_${mode.name.lowercase(java.util.Locale.US)}")
                                                    )
                                                }
                                                FilterChip(
                                                    selected = state.videoMirrored,
                                                    onClick = {
                                                        onToggleMirror()
                                                        gestureHudText = if (!state.videoMirrored) "Mirror On" else "Mirror Off"
                                                    },
                                                    label = { Text("Mirror") },
                                                    colors = videoOverlayChipColors,
                                                    border = FilterChipDefaults.filterChipBorder(
                                                        enabled = true,
                                                        selected = state.videoMirrored,
                                                        borderColor = Color.White.copy(alpha = 0.35f)
                                                    ),
                                                    modifier = Modifier.tvFocusOutline().testTag("video_mirror_btn")
                                                )
                                                FilterChip(
                                                    selected = state.videoNightFilter,
                                                    onClick = {
                                                        onToggleNightFilter()
                                                        gestureHudText = if (!state.videoNightFilter) "Night Comfort On" else "Night Comfort Off"
                                                    },
                                                    label = { Text("Night Filter") },
                                                    colors = videoOverlayChipColors,
                                                    border = FilterChipDefaults.filterChipBorder(
                                                        enabled = true,
                                                        selected = state.videoNightFilter,
                                                        borderColor = Color.White.copy(alpha = 0.35f)
                                                    ),
                                                    modifier = Modifier.tvFocusOutline().testTag("video_night_filter_btn")
                                                )
                                                OutlinedButton(
                                                    onClick = { onCaptureSnapshot() },
                                                    border = videoOutlinedBorder,
                                                    modifier = Modifier.tvFocusOutline().testTag("video_snapshot_btn")
                                                ) {
                                                    Text("Snapshot", color = Color.White)
                                                }
                                                if (activity != null) {
                                                    OutlinedButton(
                                                        onClick = {
                                                            isLandscapeForced = !isLandscapeForced
                                                            activity.requestedOrientation = if (isLandscapeForced) {
                                                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                                            } else {
                                                                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                                                            }
                                                        },
                                                        border = videoOutlinedBorder,
                                                        modifier = Modifier.tvFocusOutline()
                                                    ) {
                                                        Text(if (isLandscapeForced) "Auto Rotate" else "Landscape", color = Color.White)
                                                    }
                                                }
                                            }
                                        }

                                        VideoToolPanel.TRACKS_SUBTITLES -> {
                                            Text(
                                                "AUDIO TRACKS (${state.videoAudioTracks.size})",
                                                color = Color.White.copy(alpha = 0.90f),
                                                style = TelemetryMonoSmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                            if (state.videoAudioTracks.isEmpty()) {
                                                Text(
                                                    "Default audio stream active",
                                                    color = Color.White.copy(alpha = 0.72f),
                                                    style = MaterialTheme.typography.bodySmall
                                                )
                                            } else {
                                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    state.videoAudioTracks.forEachIndexed { idx, track ->
                                                        val isSelected = state.selectedVideoAudioTrackIndex == idx
                                                        FilterChip(
                                                            selected = isSelected,
                                                            onClick = { onSelectAudioTrack(idx) },
                                                            label = { Text(track.label) },
                                                            colors = videoOverlayChipColors,
                                                            border = FilterChipDefaults.filterChipBorder(
                                                                enabled = true,
                                                                selected = isSelected,
                                                                borderColor = Color.White.copy(alpha = 0.35f)
                                                            ),
                                                            modifier = Modifier.tvFocusOutline()
                                                        )
                                                    }
                                                }
                                            }
                                            HorizontalDivider(color = Color.White.copy(alpha = 0.18f))
                                            Text(
                                                "SUBTITLES (${state.subtitleLabel ?: "Off"})",
                                                color = Color.White.copy(alpha = 0.90f),
                                                style = TelemetryMonoSmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                            if (state.embeddedSubtitleTracks.isNotEmpty()) {
                                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    val offSelected = state.selectedEmbeddedSubtitleGroup == -1 && state.subtitleCues.isEmpty()
                                                    FilterChip(
                                                        selected = offSelected,
                                                        onClick = { onSelectEmbeddedSubtitle(null) },
                                                        label = { Text("Off") },
                                                        colors = videoOverlayChipColors,
                                                        border = FilterChipDefaults.filterChipBorder(
                                                            enabled = true,
                                                            selected = offSelected,
                                                            borderColor = Color.White.copy(alpha = 0.35f)
                                                        ),
                                                        modifier = Modifier.tvFocusOutline()
                                                    )
                                                    state.embeddedSubtitleTracks.forEach { sub ->
                                                        val subSelected = state.selectedEmbeddedSubtitleGroup == sub.groupIndex
                                                        FilterChip(
                                                            selected = subSelected,
                                                            onClick = { onSelectEmbeddedSubtitle(sub) },
                                                            label = { Text(sub.label) },
                                                            colors = videoOverlayChipColors,
                                                            border = FilterChipDefaults.filterChipBorder(
                                                                enabled = true,
                                                                selected = subSelected,
                                                                borderColor = Color.White.copy(alpha = 0.35f)
                                                            ),
                                                            modifier = Modifier.tvFocusOutline()
                                                        )
                                                    }
                                                }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                FilledTonalButton(
                                                    onClick = onPickSubtitleFile,
                                                    modifier = Modifier.tvFocusOutline().testTag("video_load_subtitle_btn")
                                                ) {
                                                    Text("Load .SRT/.VTT/.ASS")
                                                }
                                                if (state.subtitleCues.isNotEmpty() || state.selectedEmbeddedSubtitleGroup >= 0) {
                                                    OutlinedButton(
                                                        onClick = onClearSubtitles,
                                                        border = videoOutlinedBorder
                                                    ) {
                                                        Text("Off", color = Color.White)
                                                    }
                                                }
                                            }
                                            // Subtitle Size Slider
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(
                                                    "Size ${(state.subtitleSizeMultiplier * 100f).roundToInt()}%",
                                                    color = Color.White,
                                                    style = TelemetryMonoSmall
                                                )
                                                Slider(
                                                    value = state.subtitleSizeMultiplier,
                                                    onValueChange = onChangeSubtitleSize,
                                                    valueRange = 0.7f..2.0f,
                                                    colors = videoSliderColors,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            // Subtitle Sync Offset (-5.0s to +5.0s)
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    "Sync ${if (state.subtitleSyncOffsetMs >= 0) "+" else ""}${state.subtitleSyncOffsetMs}ms",
                                                    color = Color.White,
                                                    style = TelemetryMonoSmall,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                OutlinedButton(
                                                    onClick = { onAdjustSubtitleSync(-100L) },
                                                    border = videoOutlinedBorder,
                                                    modifier = Modifier.tvFocusOutline().testTag("video_sub_sync_minus_btn")
                                                ) {
                                                    Text("-0.1s", color = Color.White)
                                                }
                                                OutlinedButton(
                                                    onClick = onResetSubtitleSync,
                                                    border = videoOutlinedBorder,
                                                    modifier = Modifier.tvFocusOutline()
                                                ) {
                                                    Text("0", color = Color.White)
                                                }
                                                OutlinedButton(
                                                    onClick = { onAdjustSubtitleSync(100L) },
                                                    border = videoOutlinedBorder,
                                                    modifier = Modifier.tvFocusOutline().testTag("video_sub_sync_plus_btn")
                                                ) {
                                                    Text("+0.1s", color = Color.White)
                                                }
                                            }
                                        }

                                        VideoToolPanel.PLAYBACK_TIMER -> {
                                            Text(
                                                "PLAYBACK SPEED (HOLD VIDEO FOR 2.0x)",
                                                color = Color.White.copy(alpha = 0.90f),
                                                style = TelemetryMonoSmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f, 4.0f).forEach { spd ->
                                                    val spdSelected = abs(state.videoSpeed - spd) < 0.01f
                                                    FilterChip(
                                                        selected = spdSelected,
                                                        onClick = { onSelectSpeed(spd) },
                                                        label = { Text("${spd}x") },
                                                        colors = videoOverlayChipColors,
                                                        border = FilterChipDefaults.filterChipBorder(
                                                            enabled = true,
                                                            selected = spdSelected,
                                                            borderColor = Color.White.copy(alpha = 0.35f)
                                                        ),
                                                        modifier = Modifier.tvFocusOutline()
                                                    )
                                                }
                                            }
                                            Text(
                                                "SOFTWARE VOLUME BOOST (${state.videoVolumeBoostPercent}%)",
                                                color = Color.White.copy(alpha = 0.90f),
                                                style = TelemetryMonoSmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                listOf(100, 125, 150, 200).forEach { pct ->
                                                    val boostSelected = state.videoVolumeBoostPercent == pct
                                                    FilterChip(
                                                        selected = boostSelected,
                                                        onClick = {
                                                            onSelectVolumeBoostPercent(pct)
                                                            gestureHudText = "Volume Boost $pct%"
                                                        },
                                                        label = { Text("$pct%") },
                                                        colors = videoOverlayChipColors,
                                                        border = FilterChipDefaults.filterChipBorder(
                                                            enabled = true,
                                                            selected = boostSelected,
                                                            borderColor = Color.White.copy(alpha = 0.35f)
                                                        ),
                                                        modifier = Modifier.tvFocusOutline().testTag("video_volume_boost_$pct")
                                                    )
                                                }
                                            }
                                            Text(
                                                text = if (state.videoSleepTimerRemainingSec > 0) {
                                                    "SLEEP TIMER (${state.videoSleepTimerRemainingSec / 60}m ${state.videoSleepTimerRemainingSec % 60}s left)"
                                                } else {
                                                    "LOOP, SLEEP TIMER & BACKGROUND"
                                                },
                                                color = Color.White.copy(alpha = 0.90f),
                                                style = TelemetryMonoSmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                val loopSelected = state.videoRepeatMode.ordinal > 0
                                                FilterChip(
                                                    selected = loopSelected,
                                                    onClick = onCycleRepeatMode,
                                                    label = { Text(state.videoRepeatMode.label) },
                                                    colors = videoOverlayChipColors,
                                                    border = FilterChipDefaults.filterChipBorder(
                                                        enabled = true,
                                                        selected = loopSelected,
                                                        borderColor = Color.White.copy(alpha = 0.35f)
                                                    ),
                                                    modifier = Modifier.tvFocusOutline().testTag("video_loop_btn")
                                                )
                                                val abActive = state.videoLoopStartMs != null
                                                val abLabel = when {
                                                    state.videoLoopStartMs == null -> "A-B Loop"
                                                    state.videoLoopEndMs == null -> "Set B (A=${formatMediaDuration(state.videoLoopStartMs)})"
                                                    else -> "A-B ${formatMediaDuration(state.videoLoopStartMs)}–${formatMediaDuration(state.videoLoopEndMs)}"
                                                }
                                                FilterChip(
                                                    selected = abActive,
                                                    onClick = {
                                                        onToggleAbLoop()
                                                        gestureHudText = when {
                                                            state.videoLoopStartMs == null -> "Loop A set"
                                                            state.videoLoopEndMs == null -> {
                                                                if (state.videoPositionMs > state.videoLoopStartMs + 300L) "Loop A-B Active"
                                                                else "Loop A moved"
                                                            }
                                                            else -> "Loop A-B Cleared"
                                                        }
                                                    },
                                                    label = { Text(abLabel) },
                                                    colors = videoOverlayChipColors,
                                                    border = FilterChipDefaults.filterChipBorder(
                                                        enabled = true,
                                                        selected = abActive,
                                                        borderColor = Color.White.copy(alpha = 0.35f)
                                                    ),
                                                    modifier = Modifier.tvFocusOutline().testTag("video_ab_loop_btn")
                                                )
                                                FilterChip(
                                                    selected = state.videoBackgroundPlayEnabled,
                                                    onClick = onToggleBackgroundPlay,
                                                    label = { Text("Keep Audio on Minimize") },
                                                    colors = videoOverlayChipColors,
                                                    border = FilterChipDefaults.filterChipBorder(
                                                        enabled = true,
                                                        selected = state.videoBackgroundPlayEnabled,
                                                        borderColor = Color.White.copy(alpha = 0.35f)
                                                    ),
                                                    modifier = Modifier.tvFocusOutline()
                                                )
                                                listOf(0 to "Timer Off", 15 to "15m", 30 to "30m", 60 to "60m").forEach { (mins, label) ->
                                                    val timerSelected = (mins == 0 && state.videoSleepTimerRemainingSec == 0) ||
                                                        (mins > 0 && state.videoSleepTimerRemainingSec in ((mins - 1) * 60 + 1)..(mins * 60))
                                                    FilterChip(
                                                        selected = timerSelected,
                                                        onClick = { onSelectSleepTimerMinutes(mins) },
                                                        label = { Text(label) },
                                                        colors = videoOverlayChipColors,
                                                        border = FilterChipDefaults.filterChipBorder(
                                                            enabled = true,
                                                            selected = timerSelected,
                                                            borderColor = Color.White.copy(alpha = 0.35f)
                                                        ),
                                                        modifier = Modifier.tvFocusOutline()
                                                    )
                                                }
                                                OutlinedButton(
                                                    onClick = onOpenExternalFallback,
                                                    border = videoOutlinedBorder,
                                                    modifier = Modifier.tvFocusOutline()
                                                ) {
                                                    Text("External App", color = Color.White)
                                                }
                                            }
                                        }

                                        VideoToolPanel.NONE -> Unit
                                    }
                                }
                            }
                        }

                        // Timeline Seek Bar (smooth local scrub preview, seeks on release)
                        val displayedFraction = scrubbingFraction ?: if (state.videoDurationMs > 0L) {
                            (state.videoPositionMs.toFloat() / state.videoDurationMs.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val displayedPositionMs = if (scrubbingFraction != null && state.videoDurationMs > 0L) {
                            ((scrubbingFraction ?: 0f) * state.videoDurationMs).toLong()
                        } else {
                            state.videoPositionMs
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = formatMediaDuration(displayedPositionMs),
                                color = Color.White,
                                style = TelemetryMonoSmall
                            )
                            Slider(
                                value = displayedFraction,
                                onValueChange = { fraction ->
                                    scrubbingFraction = fraction.coerceIn(0f, 1f)
                                },
                                onValueChangeFinished = {
                                    val targetFrac = scrubbingFraction
                                    scrubbingFraction = null
                                    if (targetFrac != null && state.videoDurationMs > 0L) {
                                        onSeekTo((targetFrac * state.videoDurationMs).toLong())
                                    }
                                },
                                colors = videoSliderColors,
                                modifier = Modifier.weight(1f)
                            )
                            val remainingMs = (state.videoDurationMs - displayedPositionMs).coerceAtLeast(0L)
                            Text(
                                text = if (showRemainingTime && state.videoDurationMs > 0L) {
                                    "-${formatMediaDuration(remainingMs)}"
                                } else {
                                    formatMediaDuration(state.videoDurationMs)
                                },
                                color = Color.White,
                                style = TelemetryMonoSmall,
                                modifier = Modifier
                                    .clickable { showRemainingTime = !showRemainingTime }
                                    .padding(horizontal = 4.dp, vertical = 6.dp)
                                    .testTag("video_remaining_time_toggle")
                            )
                        }

                        // Primary Transport Bar
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (state.videoQueue.size > 1) {
                                    OutlinedButton(
                                        onClick = onPreviousVideo,
                                        border = videoOutlinedBorder,
                                        modifier = Modifier.tvFocusOutline()
                                    ) {
                                        Text("Prev", color = Color.White)
                                    }
                                }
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
                                    if (state.isVideoPlaying) {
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
                                    Text(if (state.isVideoPlaying) "Pause" else "Play")
                                }
                                FilledTonalButton(
                                    onClick = { onSeekBy(doubleTapSeekSeconds * 1000L) },
                                    modifier = Modifier.tvFocusOutline()
                                ) {
                                    Text("+${doubleTapSeekSeconds}s")
                                }
                                if (state.videoQueue.size > 1) {
                                    OutlinedButton(
                                        onClick = onNextVideo,
                                        border = videoOutlinedBorder,
                                        modifier = Modifier.tvFocusOutline()
                                    ) {
                                        Text("Next", color = Color.White)
                                    }
                                }
                            }
                        }

                        // Quick VLC/KMPlayer Action Strip (Zoom / Aspect / Subtitles & Audio / Speed & Timer)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            val zoomPanelOpen = activePanel == VideoToolPanel.ZOOM_DISPLAY
                            FilterChip(
                                selected = zoomPanelOpen,
                                onClick = {
                                    activePanel = if (zoomPanelOpen) {
                                        VideoToolPanel.NONE
                                    } else {
                                        VideoToolPanel.ZOOM_DISPLAY
                                    }
                                },
                                label = { Text("Zoom / View (${(state.videoZoomScale * 100f).roundToInt()}%)") },
                                colors = videoOverlayChipColors,
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = zoomPanelOpen,
                                    borderColor = Color.White.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier.tvFocusOutline().testTag("video_zoom_panel_btn")
                            )
                            OutlinedButton(
                                onClick = {
                                    onCycleAspectMode()
                                    gestureHudText = VideoAspectMode.entries[(state.videoAspectMode.ordinal + 1) % VideoAspectMode.entries.size].label
                                },
                                border = videoOutlinedBorder,
                                modifier = Modifier.tvFocusOutline().testTag("video_aspect_cycle_btn")
                            ) {
                                Text(state.videoAspectMode.label, color = Color.White)
                            }
                            val tracksPanelOpen = activePanel == VideoToolPanel.TRACKS_SUBTITLES
                            FilterChip(
                                selected = tracksPanelOpen,
                                onClick = {
                                    activePanel = if (tracksPanelOpen) {
                                        VideoToolPanel.NONE
                                    } else {
                                        VideoToolPanel.TRACKS_SUBTITLES
                                    }
                                },
                                label = { Text("Audio & Subs") },
                                colors = videoOverlayChipColors,
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = tracksPanelOpen,
                                    borderColor = Color.White.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier.tvFocusOutline().testTag("video_tracks_panel_btn")
                            )
                            val timerPanelOpen = activePanel == VideoToolPanel.PLAYBACK_TIMER
                            FilterChip(
                                selected = timerPanelOpen,
                                onClick = {
                                    activePanel = if (timerPanelOpen) {
                                        VideoToolPanel.NONE
                                    } else {
                                        VideoToolPanel.PLAYBACK_TIMER
                                    }
                                },
                                label = { Text("Speed / Loop / Timer") },
                                colors = videoOverlayChipColors,
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = timerPanelOpen,
                                    borderColor = Color.White.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier.tvFocusOutline().testTag("video_more_controls_btn")
                            )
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

@RequiresApi(Build.VERSION_CODES.O)
private fun buildSafePipParams(
    videoWidth: Int,
    videoHeight: Int,
    sourceRect: Rect?,
    autoEnter: Boolean
): PictureInPictureParams {
    val rawRatio = if (videoWidth > 0 && videoHeight > 0) {
        videoWidth.toFloat() / videoHeight.toFloat()
    } else {
        16f / 9f
    }
    // Android enforces PiP aspect ratios strictly inside [1/2.39, 2.39/1]
    val clamped = rawRatio.coerceIn(0.42f, 2.38f)
    val safeRational = Rational((clamped * 1000f).roundToInt(), 1000)
    val builder = PictureInPictureParams.Builder()
        .setAspectRatio(safeRational)
    if (sourceRect != null && !sourceRect.isEmpty) {
        builder.setSourceRectHint(sourceRect)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        builder.setAutoEnterEnabled(autoEnter)
        builder.setSeamlessResizeEnabled(true)
    }
    return builder.build()
}

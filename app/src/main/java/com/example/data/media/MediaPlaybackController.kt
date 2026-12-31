package com.example.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.util.Locale
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.example.data.EqualizerPreset
import com.example.data.UnifiedNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class VideoAspectMode(val label: String) {
    FIT("Fit to Screen"),
    FILL("Crop to Fill"),
    ORIGINAL_100("Original (1:1)"),
    CENTERED("Centered"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3"),
    RATIO_21_9("21:9"),
    STRETCH("Stretch")
}

enum class VideoRepeatMode(val label: String) {
    OFF("Loop Off"),
    REPEAT_ONE("Loop Video"),
    REPEAT_ALL("Loop Folder")
}

enum class AudioRepeatMode(val label: String) {
    OFF("Off"),
    ALL("Repeat All"),
    ONE("Repeat One")
}

@Immutable
data class MediaAudioTrackOption(
    val trackIndex: Int,
    val label: String,
    val groupIndex: Int = -1
)

@Immutable
data class EmbeddedSubtitleTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String
)

@Immutable
data class EqBandState(
    val bandIndex: Short,
    val centerFreqHz: Int,
    val levelMb: Short,
    val minLevelMb: Short,
    val maxLevelMb: Short
)

/**
 * Pure-Kotlin helper for video zoom & subtitle sync math (100% JVM unit-testable).
 */
object VideoViewportMath {
    const val MIN_ZOOM = 0.5f
    const val MAX_ZOOM = 4.0f
    const val ZOOM_STEP = 0.15f
    const val MIN_SUBTITLE_OFFSET_MS = -5000L
    const val MAX_SUBTITLE_OFFSET_MS = 5000L

    fun clampZoom(scale: Float): Float = scale.coerceIn(MIN_ZOOM, MAX_ZOOM)

    fun stepZoomIn(current: Float): Float = clampZoom(current + ZOOM_STEP)

    fun stepZoomOut(current: Float): Float = clampZoom(current - ZOOM_STEP)

    fun clampSubtitleOffset(offsetMs: Long): Long =
        offsetMs.coerceIn(MIN_SUBTITLE_OFFSET_MS, MAX_SUBTITLE_OFFSET_MS)

    fun effectiveSubtitleLookupMs(positionMs: Long, offsetMs: Long): Long =
        (positionMs + offsetMs).coerceAtLeast(0L)
}

/**
 * Pure-Kotlin A-B Loop state machine & boundary check (100% JVM unit-testable).
 */
object AbLoopMath {
    fun shouldLoopBack(positionMs: Long, loopStartMs: Long?, loopEndMs: Long?): Boolean {
        if (loopStartMs == null || loopEndMs == null) return false
        if (loopEndMs <= loopStartMs + 250L) return false
        return positionMs >= loopEndMs
    }

    /** Cycles: (null, null) -> (pos, null) -> (A, pos) -> (null, null). */
    fun nextState(currentPosMs: Long, startMs: Long?, endMs: Long?): Pair<Long?, Long?> = when {
        startMs == null -> currentPosMs.coerceAtLeast(0L) to null
        endMs == null -> {
            if (currentPosMs > startMs + 300L) startMs to currentPosMs
            else currentPosMs.coerceAtLeast(0L) to null
        }
        else -> null to null
    }
}

@Immutable
data class SyncedLyricLine(
    val timestampMs: Long,
    val text: String
)

/**
 * Pure-Kotlin .LRC synced lyrics parser & active line lookup (100% JVM unit-testable).
 */
object LrcLyricsParser {
    private val TIMESTAMP_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")

    fun parse(raw: String): List<SyncedLyricLine> {
        if (raw.isBlank()) return emptyList()
        val parsed = mutableListOf<SyncedLyricLine>()
        raw.lineSequence().forEach { line ->
            val matches = TIMESTAMP_REGEX.findAll(line).toList()
            if (matches.isEmpty()) return@forEach
            val text = line.replace(TIMESTAMP_REGEX, "").trim()
            if (text.isEmpty()) return@forEach
            matches.forEach { m ->
                val mins = m.groupValues[1].toLongOrNull() ?: return@forEach
                val secs = m.groupValues[2].toLongOrNull() ?: return@forEach
                val fracRaw = m.groupValues[3]
                val millis = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fracRaw.take(3).toLongOrNull() ?: 0L
                }
                val tsMs = (mins * 60_000L) + (secs * 1000L) + millis
                parsed.add(SyncedLyricLine(timestampMs = tsMs, text = text))
            }
        }
        return parsed.sortedBy { it.timestampMs }
    }

    fun activeLineIndex(lines: List<SyncedLyricLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        var active = -1
        for (i in lines.indices) {
            if (lines[i].timestampMs <= positionMs) {
                active = i
            } else {
                break
            }
        }
        return active
    }
}

@Immutable
data class MediaPlaybackUiState(
    // Active Video Session (Media3 ExoPlayer)
    val isVideoPlayerOpen: Boolean = false,
    val videoQueue: List<UnifiedNode> = emptyList(),
    val videoQueueIndex: Int = -1,
    val activeVideoNode: UnifiedNode? = null,
    val activeVideoStreamUri: Uri? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val isVideoPlaying: Boolean = false,
    val isVideoBuffering: Boolean = false,
    val videoPositionMs: Long = 0L,
    val videoDurationMs: Long = 0L,
    val videoSpeed: Float = 1.0f,
    val videoAspectMode: VideoAspectMode = VideoAspectMode.FIT,
    val videoZoomScale: Float = 1.0f,
    val videoPanX: Float = 0f,
    val videoPanY: Float = 0f,
    val videoRepeatMode: VideoRepeatMode = VideoRepeatMode.OFF,
    val videoSleepTimerRemainingSec: Int = 0,
    val videoBackgroundPlayEnabled: Boolean = false,
    val isVideoControlsLocked: Boolean = false,
    val videoAudioTracks: List<MediaAudioTrackOption> = emptyList(),
    val selectedVideoAudioTrackIndex: Int = -1,
    val embeddedSubtitleTracks: List<EmbeddedSubtitleTrackOption> = emptyList(),
    val selectedEmbeddedSubtitleGroup: Int = -1,
    val subtitleCues: List<SubtitleCue> = emptyList(),
    val activeSubtitleText: String = "",
    val subtitleLabel: String? = null,
    val subtitleSyncOffsetMs: Long = 0L,
    val subtitleSizeMultiplier: Float = 1.0f,
    val videoLoopStartMs: Long? = null,
    val videoLoopEndMs: Long? = null,
    val videoMirrored: Boolean = false,
    val videoNightFilter: Boolean = false,
    val videoVolumeBoostPercent: Int = 100,
    val videoErrorMessage: String? = null,

    // Active Audio Session + Persistent Mini-Player + Media3 MediaSession + 3 Multi-Queue Slots
    val isFullAudioPlayerOpen: Boolean = false,
    val isEqualizerSheetOpen: Boolean = false,
    val activeAudioQueueSlot: Int = 0,
    val audioQueueSlotCounts: List<Int> = listOf(0, 0, 0),
    val audioQueue: List<UnifiedNode> = emptyList(),
    val audioQueueIndex: Int = -1,
    val activeAudioTitle: String = "",
    val activeAudioArtist: String = "",
    val activeAudioAlbum: String = "",
    val activeAudioBitrateKbps: Int? = null,
    val activeAudioLyrics: String = "",
    val syncedLyrics: List<SyncedLyricLine> = emptyList(),
    val activeAudioArt: Bitmap? = null,
    val isAudioPlaying: Boolean = false,
    val audioPositionMs: Long = 0L,
    val audioDurationMs: Long = 0L,
    val audioSpeed: Float = 1.0f,
    val audioPitch: Float = 1.0f,
    val audioLoopStartMs: Long? = null,
    val audioLoopEndMs: Long? = null,
    val shuffleEnabled: Boolean = false,
    val repeatMode: AudioRepeatMode = AudioRepeatMode.OFF,
    val sleepTimerRemainingSec: Int = 0,
    val equalizerPreset: EqualizerPreset = EqualizerPreset.FLAT,
    val eqBands: List<EqBandState> = emptyList(),
    val bassBoostStrength: Int = 0,
    val loudnessGainMb: Int = 0,
    val audioErrorMessage: String? = null,

    // History for Media Hub
    val recentMedia: List<UnifiedNode> = emptyList()
) {
    val activeAudioNode: UnifiedNode?
        get() = audioQueue.getOrNull(audioQueueIndex)

    val hasActiveAudioSession: Boolean
        get() = activeAudioNode != null
}

/**
 * BladeRunner OTG v3.0 Media3 ExoPlayer + MediaSession Playback Controller.
 *
 * - Full HD / 4K hardware-accelerated video via AndroidX Media3 [ExoPlayer] on [TextureView]
 *   with Pinch-to-Zoom, Zoom In/Out, Original (1:1), Centered, Fit, Crop, multi-audio tracks,
 *   embedded + external (.srt/.vtt/.ass) subtitles with live size & sync offset, loop, sleep timer,
 *   PiP, and Background Play handoff.
 * - Full-featured Audio / Music Player integrated with [PlaybackMediaService] (MediaSession)
 *   for lock-screen & notification controls, queue management, speed/pitch, sleep timer,
 *   and live 5-band Equalizer + Bass Boost + Loudness Enhancer.
 */
@OptIn(UnstableApi::class)
class MediaPlaybackController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val streamUriResolver: (UnifiedNode) -> Uri?
) {
    private val _state = MutableStateFlow(MediaPlaybackUiState())
    val state: StateFlow<MediaPlaybackUiState> = _state.asStateFlow()

    private var videoPlayer: ExoPlayer? = null
    private var videoTextureView: TextureView? = null
    private var videoProgressJob: Job? = null
    private var videoSleepTimerJob: Job? = null
    private var videoLoudnessEnhancer: LoudnessEnhancer? = null
    private var currentVideoTracks: Tracks = Tracks.EMPTY
    private var lastEmbeddedCueText: String = ""

    private data class SavedAudioQueueSlot(
        val queue: List<UnifiedNode> = emptyList(),
        val index: Int = -1,
        val positionMs: Long = 0L
    )

    private val audioQueueSlots = Array(3) { SavedAudioQueueSlot() }

    private var audioPlayer: ExoPlayer? = null
    private var audioProgressJob: Job? = null
    private var metadataJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private val customEqBandLevels = mutableMapOf<Short, Short>()

    private val videoPlayerListener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                _state.update { it.copy(videoWidth = videoSize.width, videoHeight = videoSize.height) }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isVideoPlaying = isPlaying) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = videoPlayer
            val dur = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: _state.value.videoDurationMs
            _state.update {
                it.copy(
                    isVideoBuffering = playbackState == Player.STATE_BUFFERING,
                    videoDurationMs = dur
                )
            }
            if (playbackState == Player.STATE_READY) {
                val sid = player?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET
                if (sid != C.AUDIO_SESSION_ID_UNSET && sid > 0 && _state.value.videoVolumeBoostPercent > 100) {
                    applyVideoLoudnessGain(sid, _state.value.videoVolumeBoostPercent)
                }
            } else if (playbackState == Player.STATE_ENDED) {
                handleVideoEnded()
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0 && _state.value.videoVolumeBoostPercent > 100) {
                applyVideoLoudnessGain(audioSessionId, _state.value.videoVolumeBoostPercent)
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            currentVideoTracks = tracks
            val audioOpts = mutableListOf<MediaAudioTrackOption>()
            val subOpts = mutableListOf<EmbeddedSubtitleTrackOption>()
            var selectedAudioIdx = -1
            var selectedSubGroup = -1

            tracks.groups.forEachIndexed { groupIdx, group ->
                when (group.type) {
                    C.TRACK_TYPE_AUDIO -> {
                        for (tIdx in 0 until group.length) {
                            val fmt = group.getTrackFormat(tIdx)
                            val lang = fmt.language?.takeIf { it.isNotBlank() && it != "und" }?.uppercase(Locale.US)
                                ?: "Audio ${audioOpts.size + 1}"
                            val channels = when (fmt.channelCount) {
                                1 -> "Mono"
                                2 -> "Stereo"
                                6 -> "5.1"
                                8 -> "7.1"
                                else -> ""
                            }
                            val label = listOfNotNull(
                                fmt.label?.takeIf { it.isNotBlank() },
                                lang,
                                channels.takeIf { it.isNotBlank() }
                            ).distinct().joinToString(" • ")
                            val flatIndex = audioOpts.size
                            audioOpts.add(
                                MediaAudioTrackOption(
                                    trackIndex = tIdx,
                                    label = label,
                                    groupIndex = groupIdx
                                )
                            )
                            if (group.isTrackSelected(tIdx)) {
                                selectedAudioIdx = flatIndex
                            }
                        }
                    }

                    C.TRACK_TYPE_TEXT -> {
                        for (tIdx in 0 until group.length) {
                            val fmt = group.getTrackFormat(tIdx)
                            val lang = fmt.language?.takeIf { it.isNotBlank() && it != "und" }?.uppercase(Locale.US)
                                ?: "Sub ${subOpts.size + 1}"
                            val label = fmt.label?.takeIf { it.isNotBlank() }?.let { "$it ($lang)" } ?: lang
                            subOpts.add(
                                EmbeddedSubtitleTrackOption(
                                    groupIndex = groupIdx,
                                    trackIndex = tIdx,
                                    label = label
                                )
                            )
                            if (group.isTrackSelected(tIdx)) {
                                selectedSubGroup = groupIdx
                            }
                        }
                    }
                }
            }
            _state.update {
                it.copy(
                    videoAudioTracks = audioOpts,
                    selectedVideoAudioTrackIndex = selectedAudioIdx,
                    embeddedSubtitleTracks = subOpts,
                    selectedEmbeddedSubtitleGroup = selectedSubGroup
                )
            }
        }

        override fun onCues(cueGroup: CueGroup) {
            val text = cueGroup.cues.mapNotNull { it.text?.toString()?.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            lastEmbeddedCueText = text
            // Only overwrite activeSubtitleText if external cues aren't currently overriding it
            if (_state.value.subtitleCues.isEmpty()) {
                _state.update { it.copy(activeSubtitleText = text) }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.update {
                it.copy(
                    isVideoPlaying = false,
                    isVideoBuffering = false,
                    videoErrorMessage = "Media3 playback error (${error.errorCodeName}): ${error.localizedMessage ?: "Unsupported codec or stream interrupted."}"
                )
            }
        }
    }

    private val audioPlayerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isAudioPlaying = isPlaying) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = audioPlayer ?: return
            val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: _state.value.audioDurationMs
            _state.update { it.copy(audioDurationMs = dur) }
            if (playbackState == Player.STATE_READY) {
                val sid = player.audioSessionId
                if (sid != C.AUDIO_SESSION_ID_UNSET && sid > 0 && equalizer == null) {
                    attachAudioEffects(sid)
                }
            } else if (playbackState == Player.STATE_ENDED) {
                handleAudioTrackCompleted()
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0) {
                attachAudioEffects(audioSessionId)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.update {
                it.copy(
                    isAudioPlaying = false,
                    audioErrorMessage = "Audio error (${error.errorCodeName}): ${error.localizedMessage ?: "Cannot decode track."}"
                )
            }
        }
    }

    // =========================================================================
    // VIDEO PLAYER ENGINE (MEDIA3 EXOPLAYER)
    // =========================================================================

    fun openVideo(
        node: UnifiedNode,
        siblingVideos: List<UnifiedNode> = emptyList(),
        defaultSpeed: Float = 1.0f,
        defaultSubtitleScale: Float = 1.0f,
        subtitleCues: List<SubtitleCue> = emptyList(),
        subtitleLabel: String? = null
    ) {
        if (_state.value.isAudioPlaying) {
            toggleAudioPlayPause()
        }
        val queue = if (siblingVideos.any { it.uriString == node.uriString }) {
            siblingVideos
        } else {
            listOf(node)
        }
        val startIdx = queue.indexOfFirst { it.uriString == node.uriString }.coerceAtLeast(0)
        val streamUri = streamUriResolver(node)
        if (streamUri == null) {
            _state.update {
                it.copy(
                    isVideoPlayerOpen = true,
                    videoQueue = queue,
                    videoQueueIndex = startIdx,
                    activeVideoNode = node,
                    videoErrorMessage = "Unable to open stream for ${node.name}. Try opening in an external player."
                )
            }
            return
        }
        recordRecentMedia(node)
        lastEmbeddedCueText = ""
        _state.update {
            it.copy(
                isVideoPlayerOpen = true,
                videoQueue = queue,
                videoQueueIndex = startIdx,
                activeVideoNode = node,
                activeVideoStreamUri = streamUri,
                videoWidth = 0,
                videoHeight = 0,
                isVideoPlaying = false,
                isVideoBuffering = true,
                videoPositionMs = 0L,
                videoDurationMs = 0L,
                videoSpeed = defaultSpeed.coerceIn(0.25f, 4.0f),
                videoZoomScale = 1.0f,
                videoPanX = 0f,
                videoPanY = 0f,
                isVideoControlsLocked = false,
                subtitleCues = subtitleCues,
                activeSubtitleText = "",
                subtitleLabel = subtitleLabel,
                subtitleSyncOffsetMs = 0L,
                subtitleSizeMultiplier = defaultSubtitleScale.coerceIn(0.7f, 2.0f),
                videoAudioTracks = emptyList(),
                selectedVideoAudioTrackIndex = -1,
                embeddedSubtitleTracks = emptyList(),
                selectedEmbeddedSubtitleGroup = -1,
                videoLoopStartMs = null,
                videoLoopEndMs = null,
                videoErrorMessage = null
            )
        }
        // If TextureView is already attached (e.g. Next/Previous video), prepare immediately
        videoTextureView?.let { prepareVideoOnTexture(it) }
    }

    fun attachVideoTextureView(textureView: TextureView) {
        videoTextureView = textureView
        prepareVideoOnTexture(textureView)
    }

    private fun prepareVideoOnTexture(textureView: TextureView) {
        val uri = _state.value.activeVideoStreamUri ?: return
        val existing = videoPlayer
        if (existing != null && existing.currentMediaItem?.localConfiguration?.uri == uri) {
            existing.setVideoTextureView(textureView)
            if (existing.playbackState == Player.STATE_IDLE) {
                existing.prepare()
            }
            return
        }
        releaseVideoPlayerOnly()
        try {
            val player = ExoPlayer.Builder(context.applicationContext)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    true
                )
                .setHandleAudioBecomingNoisy(true)
                .build()

            player.addListener(videoPlayerListener)
            player.setVideoTextureView(textureView)
            val title = _state.value.activeVideoNode?.name?.substringBeforeLast('.').orEmpty()
            val mediaItem = MediaItem.Builder()
                .setUri(uri)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
                .build()
            player.setMediaItem(mediaItem)
            player.playbackParameters = PlaybackParameters(_state.value.videoSpeed)
            player.repeatMode = when (_state.value.videoRepeatMode) {
                VideoRepeatMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            val resumePos = _state.value.videoPositionMs
            if (resumePos > 0L) {
                player.seekTo(resumePos)
            }
            player.playWhenReady = true
            player.prepare()
            videoPlayer = player
            startVideoProgressLoop()
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    isVideoPlaying = false,
                    isVideoBuffering = false,
                    videoErrorMessage = e.message ?: "Failed to initialize Media3 video player."
                )
            }
        }
    }

    fun detachVideoTextureView() {
        val currentPos = runCatching { videoPlayer?.currentPosition }.getOrNull()
        if (currentPos != null && currentPos > 0L) {
            _state.update { it.copy(videoPositionMs = currentPos) }
        }
        val tv = videoTextureView
        videoTextureView = null
        if (_state.value.videoBackgroundPlayEnabled && _state.value.isVideoPlaying) {
            // Keep audio running smoothly in background; clear only video surface
            if (tv != null) {
                runCatching { videoPlayer?.clearVideoTextureView(tv) }
            }
        } else {
            releaseVideoPlayerOnly()
        }
    }

    fun toggleVideoPlayPause() {
        val player = videoPlayer ?: return
        runCatching {
            if (player.isPlaying) {
                player.pause()
            } else {
                if (player.playbackState == Player.STATE_ENDED) {
                    player.seekTo(0L)
                }
                player.play()
            }
        }
    }

    fun seekVideoTo(positionMs: Long) {
        val player = videoPlayer ?: return
        val maxDur = _state.value.videoDurationMs.coerceAtLeast(0L)
        val clamped = if (maxDur > 0L) positionMs.coerceIn(0L, maxDur) else positionMs.coerceAtLeast(0L)
        runCatching {
            player.seekTo(clamped)
            updateVideoPositionAndSubtitles(clamped)
        }
    }

    fun seekVideoBy(deltaMs: Long) {
        seekVideoTo(_state.value.videoPositionMs + deltaMs)
    }

    fun playNextVideoInQueue() {
        val cur = _state.value
        if (cur.videoQueue.size <= 1) return
        val nextIdx = (cur.videoQueueIndex + 1) % cur.videoQueue.size
        openVideo(
            node = cur.videoQueue[nextIdx],
            siblingVideos = cur.videoQueue,
            defaultSpeed = cur.videoSpeed,
            defaultSubtitleScale = cur.subtitleSizeMultiplier
        )
    }

    fun playPreviousVideoInQueue() {
        val cur = _state.value
        if (cur.videoPositionMs > 3000L) {
            seekVideoTo(0L)
            return
        }
        if (cur.videoQueue.size <= 1) return
        val prevIdx = if (cur.videoQueueIndex <= 0) cur.videoQueue.lastIndex else cur.videoQueueIndex - 1
        openVideo(
            node = cur.videoQueue[prevIdx],
            siblingVideos = cur.videoQueue,
            defaultSpeed = cur.videoSpeed,
            defaultSubtitleScale = cur.subtitleSizeMultiplier
        )
    }

    fun setVideoSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        _state.update { it.copy(videoSpeed = clamped) }
        runCatching { videoPlayer?.playbackParameters = PlaybackParameters(clamped) }
    }

    fun setVideoAspectMode(mode: VideoAspectMode) {
        _state.update {
            it.copy(
                videoAspectMode = mode,
                videoZoomScale = 1.0f,
                videoPanX = 0f,
                videoPanY = 0f
            )
        }
    }

    fun cycleVideoAspectMode() {
        val entries = VideoAspectMode.entries
        val next = entries[(_state.value.videoAspectMode.ordinal + 1) % entries.size]
        setVideoAspectMode(next)
    }

    fun zoomVideoIn() {
        _state.update {
            it.copy(videoZoomScale = VideoViewportMath.stepZoomIn(it.videoZoomScale))
        }
    }

    fun zoomVideoOut() {
        _state.update { current ->
            val next = VideoViewportMath.stepZoomOut(current.videoZoomScale)
            current.copy(
                videoZoomScale = next,
                videoPanX = if (next <= 1.0f) 0f else current.videoPanX,
                videoPanY = if (next <= 1.0f) 0f else current.videoPanY
            )
        }
    }

    fun applyVideoPinchTransform(zoomFactor: Float, panDeltaX: Float, panDeltaY: Float) {
        _state.update { current ->
            val nextZoom = VideoViewportMath.clampZoom(current.videoZoomScale * zoomFactor)
            val maxPan = ((nextZoom - 1f).coerceAtLeast(0f)) * 420f
            val nextPanX = if (nextZoom <= 1.01f) 0f else (current.videoPanX + panDeltaX).coerceIn(-maxPan, maxPan)
            val nextPanY = if (nextZoom <= 1.01f) 0f else (current.videoPanY + panDeltaY).coerceIn(-maxPan, maxPan)
            current.copy(
                videoZoomScale = nextZoom,
                videoPanX = nextPanX,
                videoPanY = nextPanY
            )
        }
    }

    fun resetVideoZoom() {
        _state.update { it.copy(videoZoomScale = 1.0f, videoPanX = 0f, videoPanY = 0f) }
    }

    fun cycleVideoRepeatMode() {
        val entries = VideoRepeatMode.entries
        val next = entries[(_state.value.videoRepeatMode.ordinal + 1) % entries.size]
        _state.update { it.copy(videoRepeatMode = next) }
        runCatching {
            videoPlayer?.repeatMode = when (next) {
                VideoRepeatMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    fun toggleVideoAbLoop() {
        val cur = _state.value
        val (nextA, nextB) = AbLoopMath.nextState(cur.videoPositionMs, cur.videoLoopStartMs, cur.videoLoopEndMs)
        _state.update { it.copy(videoLoopStartMs = nextA, videoLoopEndMs = nextB) }
    }

    fun clearVideoAbLoop() {
        _state.update { it.copy(videoLoopStartMs = null, videoLoopEndMs = null) }
    }

    fun toggleVideoMirror() {
        _state.update { it.copy(videoMirrored = !it.videoMirrored) }
    }

    fun toggleVideoNightFilter() {
        _state.update { it.copy(videoNightFilter = !it.videoNightFilter) }
    }

    fun setVideoVolumeBoostPercent(percent: Int) {
        val clamped = percent.coerceIn(100, 200)
        _state.update { it.copy(videoVolumeBoostPercent = clamped) }
        val sid = runCatching { videoPlayer?.audioSessionId }.getOrNull() ?: C.AUDIO_SESSION_ID_UNSET
        if (sid != C.AUDIO_SESSION_ID_UNSET && sid > 0) {
            applyVideoLoudnessGain(sid, clamped)
        } else if (clamped <= 100) {
            releaseVideoLoudnessEnhancer()
        }
    }

    private fun applyVideoLoudnessGain(audioSessionId: Int, boostPercent: Int) {
        val gainMb = ((boostPercent - 100) * 15).coerceIn(0, 1500)
        if (gainMb <= 0) {
            releaseVideoLoudnessEnhancer()
            return
        }
        runCatching {
            val enhancer = videoLoudnessEnhancer ?: LoudnessEnhancer(audioSessionId).also {
                videoLoudnessEnhancer = it
            }
            enhancer.setTargetGain(gainMb)
            enhancer.enabled = true
        }
    }

    private fun releaseVideoLoudnessEnhancer() {
        runCatching { videoLoudnessEnhancer?.release() }
        videoLoudnessEnhancer = null
    }

    fun captureCurrentVideoFrame(): Bitmap? {
        return runCatching { videoTextureView?.bitmap }.getOrNull()
    }

    fun setVideoSleepTimerMinutes(minutes: Int) {
        videoSleepTimerJob?.cancel()
        if (minutes <= 0) {
            _state.update { it.copy(videoSleepTimerRemainingSec = 0) }
            return
        }
        val totalSec = minutes * 60
        _state.update { it.copy(videoSleepTimerRemainingSec = totalSec) }
        videoSleepTimerJob = scope.launch {
            var remaining = totalSec
            while (remaining > 0 && isActive) {
                delay(1000L)
                remaining--
                _state.update { it.copy(videoSleepTimerRemainingSec = remaining) }
            }
            if (remaining <= 0 && _state.value.isVideoPlaying) {
                videoPlayer?.pause()
            }
        }
    }

    fun toggleVideoBackgroundPlay() {
        val next = !_state.value.videoBackgroundPlayEnabled
        _state.update { it.copy(videoBackgroundPlayEnabled = next) }
    }

    /**
     * Hands the active video's audio track off to the persistent MediaSessionService Audio Engine
     * so the user gets full lock-screen & notification controls while continuing in the background.
     */
    fun switchActiveVideoToBackgroundAudio() {
        val currentNode = _state.value.activeVideoNode ?: return
        val resumePos = _state.value.videoPositionMs
        val speed = _state.value.videoSpeed
        val preset = _state.value.equalizerPreset
        closeVideoPlayer()
        openAudioQueue(
            tracks = listOf(currentNode),
            startIndex = 0,
            openFullPlayer = false,
            defaultSpeed = speed,
            defaultPreset = preset,
            initialSeekMs = resumePos
        )
    }

    fun toggleVideoLock() {
        _state.update { it.copy(isVideoControlsLocked = !it.isVideoControlsLocked) }
    }

    fun selectVideoAudioTrack(optionIndex: Int) {
        val player = videoPlayer ?: return
        val opt = _state.value.videoAudioTracks.getOrNull(optionIndex) ?: return
        val group = currentVideoTracks.groups.getOrNull(opt.groupIndex) ?: return
        runCatching {
            val builder = player.trackSelectionParameters.buildUpon()
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, opt.trackIndex))
            player.trackSelectionParameters = builder.build()
            _state.update { it.copy(selectedVideoAudioTrackIndex = optionIndex) }
        }
    }

    fun selectEmbeddedSubtitleTrack(option: EmbeddedSubtitleTrackOption?) {
        val player = videoPlayer ?: return
        runCatching {
            val builder = player.trackSelectionParameters.buildUpon()
            if (option == null) {
                builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                _state.update {
                    it.copy(
                        selectedEmbeddedSubtitleGroup = -1,
                        subtitleCues = emptyList(),
                        subtitleLabel = null,
                        activeSubtitleText = ""
                    )
                }
            } else {
                val group = currentVideoTracks.groups.getOrNull(option.groupIndex) ?: return
                builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
                _state.update {
                    it.copy(
                        selectedEmbeddedSubtitleGroup = option.groupIndex,
                        subtitleCues = emptyList(),
                        subtitleLabel = "Embedded: ${option.label}"
                    )
                }
            }
            player.trackSelectionParameters = builder.build()
        }
    }

    fun loadExternalSubtitles(cues: List<SubtitleCue>, label: String) {
        // Disable embedded text rendering when external file is active to avoid double captions
        videoPlayer?.let { p ->
            runCatching {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            }
        }
        val lookupMs = VideoViewportMath.effectiveSubtitleLookupMs(
            _state.value.videoPositionMs,
            _state.value.subtitleSyncOffsetMs
        )
        val currentCue = SubtitleParser.findCueAt(cues, lookupMs)
        _state.update {
            it.copy(
                subtitleCues = cues,
                subtitleLabel = label,
                selectedEmbeddedSubtitleGroup = -1,
                activeSubtitleText = currentCue?.text.orEmpty()
            )
        }
    }

    fun adjustSubtitleSyncOffset(deltaMs: Long) {
        val nextOffset = VideoViewportMath.clampSubtitleOffset(_state.value.subtitleSyncOffsetMs + deltaMs)
        _state.update { it.copy(subtitleSyncOffsetMs = nextOffset) }
        updateVideoPositionAndSubtitles(_state.value.videoPositionMs)
    }

    fun resetSubtitleSyncOffset() {
        _state.update { it.copy(subtitleSyncOffsetMs = 0L) }
        updateVideoPositionAndSubtitles(_state.value.videoPositionMs)
    }

    fun setSubtitleSizeMultiplier(scale: Float) {
        _state.update { it.copy(subtitleSizeMultiplier = scale.coerceIn(0.7f, 2.0f)) }
    }

    fun clearSubtitles() {
        selectEmbeddedSubtitleTrack(null)
        _state.update {
            it.copy(
                subtitleCues = emptyList(),
                subtitleLabel = null,
                activeSubtitleText = "",
                subtitleSyncOffsetMs = 0L
            )
        }
    }

    fun closeVideoPlayer() {
        videoSleepTimerJob?.cancel()
        releaseVideoPlayerOnly()
        videoTextureView = null
        lastEmbeddedCueText = ""
        _state.update {
            it.copy(
                isVideoPlayerOpen = false,
                activeVideoNode = null,
                activeVideoStreamUri = null,
                isVideoPlaying = false,
                isVideoBuffering = false,
                videoPositionMs = 0L,
                videoDurationMs = 0L,
                videoZoomScale = 1.0f,
                videoPanX = 0f,
                videoPanY = 0f,
                videoSleepTimerRemainingSec = 0,
                activeSubtitleText = "",
                videoErrorMessage = null
            )
        }
    }

    private fun handleVideoEnded() {
        val cur = _state.value
        when (cur.videoRepeatMode) {
            VideoRepeatMode.REPEAT_ONE -> {
                runCatching {
                    videoPlayer?.seekTo(0L)
                    videoPlayer?.play()
                }
            }
            VideoRepeatMode.REPEAT_ALL -> {
                if (cur.videoQueue.size > 1) {
                    playNextVideoInQueue()
                } else {
                    runCatching {
                        videoPlayer?.seekTo(0L)
                        videoPlayer?.play()
                    }
                }
            }
            VideoRepeatMode.OFF -> {
                _state.update { it.copy(isVideoPlaying = false, videoPositionMs = it.videoDurationMs) }
            }
        }
    }

    private fun updateVideoPositionAndSubtitles(posMs: Long) {
        val cur = _state.value
        val activeText = if (cur.subtitleCues.isNotEmpty()) {
            val lookupMs = VideoViewportMath.effectiveSubtitleLookupMs(posMs, cur.subtitleSyncOffsetMs)
            SubtitleParser.findCueAt(cur.subtitleCues, lookupMs)?.text.orEmpty()
        } else {
            lastEmbeddedCueText
        }
        _state.update {
            it.copy(
                videoPositionMs = posMs,
                activeSubtitleText = activeText
            )
        }
    }

    private fun startVideoProgressLoop() {
        videoProgressJob?.cancel()
        videoProgressJob = scope.launch {
            while (isActive) {
                val player = videoPlayer
                if (player != null) {
                    val pos = runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
                    val dur = runCatching { player.duration.takeIf { it != C.TIME_UNSET && it > 0L } }.getOrNull()
                    if (dur != null && dur != _state.value.videoDurationMs) {
                        _state.update { it.copy(videoDurationMs = dur) }
                    }
                    if (player.isPlaying) {
                        val curState = _state.value
                        if (AbLoopMath.shouldLoopBack(pos, curState.videoLoopStartMs, curState.videoLoopEndMs)) {
                            val startTarget = curState.videoLoopStartMs ?: 0L
                            runCatching { player.seekTo(startTarget) }
                            updateVideoPositionAndSubtitles(startTarget)
                        } else {
                            updateVideoPositionAndSubtitles(pos)
                        }
                    }
                }
                delay(200L)
            }
        }
    }

    private fun releaseVideoPlayerOnly() {
        videoProgressJob?.cancel()
        videoProgressJob = null
        releaseVideoLoudnessEnhancer()
        videoPlayer?.let { p ->
            runCatching {
                p.removeListener(videoPlayerListener)
                p.stop()
                p.release()
            }
        }
        videoPlayer = null
        currentVideoTracks = Tracks.EMPTY
    }

    // =========================================================================
    // AUDIO / MUSIC PLAYER ENGINE (MEDIA3 EXOPLAYER + MEDIASESSION SERVICE)
    // =========================================================================

    private fun syncActiveSlotSnapshot(queue: List<UnifiedNode>, index: Int, positionMs: Long = _state.value.audioPositionMs) {
        val slot = _state.value.activeAudioQueueSlot.coerceIn(0, audioQueueSlots.lastIndex)
        audioQueueSlots[slot] = SavedAudioQueueSlot(queue = queue, index = index, positionMs = positionMs)
        _state.update { it.copy(audioQueueSlotCounts = audioQueueSlots.map { s -> s.queue.size }) }
    }

    fun switchAudioQueueSlot(slotIndex: Int) {
        val targetSlot = slotIndex.coerceIn(0, audioQueueSlots.lastIndex)
        val cur = _state.value
        val curSlot = cur.activeAudioQueueSlot.coerceIn(0, audioQueueSlots.lastIndex)
        if (targetSlot == curSlot) return

        // Persist active slot state with live player position before switching
        val livePos = runCatching { audioPlayer?.currentPosition?.coerceAtLeast(0L) }.getOrNull() ?: cur.audioPositionMs
        audioQueueSlots[curSlot] = SavedAudioQueueSlot(
            queue = cur.audioQueue,
            index = cur.audioQueueIndex,
            positionMs = livePos
        )

        val target = audioQueueSlots[targetSlot]
        val counts = audioQueueSlots.map { it.queue.size }
        if (target.queue.isEmpty()) {
            runCatching { audioPlayer?.pause() }
            _state.update {
                it.copy(
                    activeAudioQueueSlot = targetSlot,
                    audioQueueSlotCounts = counts,
                    audioQueue = emptyList(),
                    audioQueueIndex = -1,
                    isAudioPlaying = false,
                    audioPositionMs = 0L,
                    audioDurationMs = 0L,
                    activeAudioTitle = "",
                    activeAudioArtist = "",
                    activeAudioAlbum = "",
                    activeAudioBitrateKbps = null,
                    activeAudioLyrics = "",
                    syncedLyrics = emptyList(),
                    activeAudioArt = null,
                    audioErrorMessage = null
                )
            }
        } else {
            val safeIndex = target.index.coerceIn(0, target.queue.lastIndex)
            _state.update {
                it.copy(
                    activeAudioQueueSlot = targetSlot,
                    audioQueueSlotCounts = counts,
                    audioQueue = target.queue,
                    audioQueueIndex = safeIndex,
                    audioErrorMessage = null
                )
            }
            playQueueTrackAt(safeIndex, initialSeekMs = target.positionMs)
        }
    }

    fun openAudioQueue(
        tracks: List<UnifiedNode>,
        startIndex: Int = 0,
        openFullPlayer: Boolean = true,
        defaultSpeed: Float = 1.0f,
        defaultPreset: EqualizerPreset = EqualizerPreset.FLAT,
        initialSeekMs: Long = 0L
    ) {
        if (tracks.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        _state.update {
            it.copy(
                audioQueue = tracks,
                audioQueueIndex = safeIndex,
                isFullAudioPlayerOpen = openFullPlayer,
                audioSpeed = defaultSpeed.coerceIn(0.25f, 4.0f),
                equalizerPreset = defaultPreset,
                audioErrorMessage = null
            )
        }
        syncActiveSlotSnapshot(tracks, safeIndex, initialSeekMs)
        playQueueTrackAt(safeIndex, initialSeekMs = initialSeekMs)
    }

    fun enqueuePlayNext(track: UnifiedNode) {
        val current = _state.value
        if (current.audioQueue.isEmpty()) {
            openAudioQueue(listOf(track), startIndex = 0, openFullPlayer = false)
            return
        }
        val mutable = current.audioQueue.toMutableList()
        val insertIndex = (current.audioQueueIndex + 1).coerceIn(0, mutable.size)
        mutable.add(insertIndex, track)
        _state.update { it.copy(audioQueue = mutable) }
        syncActiveSlotSnapshot(mutable, current.audioQueueIndex)
    }

    fun enqueueAppend(tracks: List<UnifiedNode>) {
        if (tracks.isEmpty()) return
        val current = _state.value
        if (current.audioQueue.isEmpty()) {
            openAudioQueue(tracks, startIndex = 0, openFullPlayer = false)
            return
        }
        val merged = current.audioQueue + tracks
        _state.update { it.copy(audioQueue = merged) }
        syncActiveSlotSnapshot(merged, current.audioQueueIndex)
    }

    fun playQueueTrackAt(index: Int, initialSeekMs: Long = 0L) {
        val queue = _state.value.audioQueue
        val node = queue.getOrNull(index) ?: return
        val streamUri = streamUriResolver(node)
        if (streamUri == null) {
            _state.update {
                it.copy(
                    audioQueueIndex = index,
                    isAudioPlaying = false,
                    audioErrorMessage = "Cannot stream ${node.name}."
                )
            }
            return
        }
        // Prevent simultaneous video + audio double-play overlap
        runCatching {
            if (videoPlayer?.isPlaying == true) {
                videoPlayer?.pause()
            }
        }
        recordRecentMedia(node)
        val fallbackTitle = node.name.substringBeforeLast('.')
        _state.update {
            it.copy(
                audioQueueIndex = index,
                activeAudioTitle = fallbackTitle,
                activeAudioArtist = node.nodeSource.label,
                activeAudioAlbum = "",
                activeAudioBitrateKbps = null,
                activeAudioLyrics = "",
                syncedLyrics = emptyList(),
                activeAudioArt = null,
                audioLoopStartMs = null,
                audioLoopEndMs = null,
                audioPositionMs = initialSeekMs.coerceAtLeast(0L),
                audioDurationMs = 0L,
                audioErrorMessage = null
            )
        }
        loadAudioMetadataAsync(streamUri, node)
        try {
            val player = ensureAudioPlayer()
            Media3SessionHost.startServiceIfNeeded(context)
            val mediaItem = MediaItem.Builder()
                .setUri(streamUri)
                .setMediaId(node.uriString)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(fallbackTitle)
                        .setArtist(node.nodeSource.label)
                        .build()
                )
                .build()
            player.setMediaItem(mediaItem)
            player.playbackParameters = PlaybackParameters(
                _state.value.audioSpeed.coerceIn(0.25f, 4.0f),
                _state.value.audioPitch.coerceIn(0.5f, 2.0f)
            )
            if (initialSeekMs > 0L) {
                player.seekTo(initialSeekMs)
            }
            player.playWhenReady = true
            player.prepare()
            startAudioProgressLoop()
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    isAudioPlaying = false,
                    audioErrorMessage = e.message ?: "Failed to play audio track."
                )
            }
        }
    }

    private fun ensureAudioPlayer(): ExoPlayer {
        val existing = audioPlayer
        if (existing != null) return existing
        val shared = Media3SessionHost.getOrCreateAudioPlayer(context)
        shared.removeListener(audioPlayerListener)
        shared.addListener(audioPlayerListener)
        audioPlayer = shared
        return shared
    }

    private fun loadAudioMetadataAsync(uri: Uri, node: UnifiedNode) {
        metadataJob?.cancel()
        metadataJob = scope.launch(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.takeIf { it.isNotBlank() }
                    ?: node.name.substringBeforeLast('.')
                val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?.takeIf { it.isNotBlank() }
                    ?: node.nodeSource.label
                val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    ?.takeIf { it.isNotBlank() }
                    .orEmpty()
                val bitrateKbps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                    ?.toIntOrNull()
                    ?.takeIf { it > 0 }
                    ?.div(1000)
                val rawArtBytes = retriever.embeddedPicture
                val decodedArt = rawArtBytes?.let { bytes -> decodeScaledArtwork(bytes, maxDimPx = 512) }
                // Compress artwork before pushing across Binder IPC to avoid TransactionTooLargeException
                val notificationArtBytes = decodedArt?.let { bmp ->
                    runCatching {
                        ByteArrayOutputStream().use { bos ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 82, bos)
                            bos.toByteArray()
                        }
                    }.getOrNull()
                }
                val lyrics = discoverSiblingLyricsText(node)
                val parsedSyncedLyrics = LrcLyricsParser.parse(lyrics)
                withContext(Dispatchers.Main) {
                    if (!isActive || _state.value.activeAudioNode?.uriString != node.uriString) return@withContext
                    _state.update {
                        it.copy(
                            activeAudioTitle = title,
                            activeAudioArtist = artist,
                            activeAudioAlbum = album,
                            activeAudioBitrateKbps = bitrateKbps,
                            activeAudioLyrics = lyrics,
                            syncedLyrics = parsedSyncedLyrics,
                            activeAudioArt = decodedArt
                        )
                    }
                    // Push updated title/artist/downscaled artwork bytes to MediaSession notification
                    audioPlayer?.let { player ->
                        val curIdx = player.currentMediaItemIndex
                        val curItem = player.currentMediaItem
                        if (curItem != null &&
                            curIdx in 0 until player.mediaItemCount &&
                            curItem.mediaId == node.uriString
                        ) {
                            val updatedMeta = MediaMetadata.Builder()
                                .setTitle(title)
                                .setArtist(artist)
                                .setAlbumTitle(album)
                                .apply {
                                    if (notificationArtBytes != null && notificationArtBytes.isNotEmpty()) {
                                        setArtworkData(notificationArtBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                                    }
                                }
                                .build()
                            val updatedItem = curItem.buildUpon()
                                .setMediaMetadata(updatedMeta)
                                .build()
                            runCatching { player.replaceMediaItem(curIdx, updatedItem) }
                        }
                    }
                }
            } catch (_: Exception) {
                // Keep filename fallback
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    private fun decodeScaledArtwork(bytes: ByteArray, maxDimPx: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null
            var sample = 1
            while (srcW / (sample * 2) >= maxDimPx || srcH / (sample * 2) >= maxDimPx) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
            val maxSide = maxOf(decoded.width, decoded.height)
            if (maxSide <= maxDimPx) return decoded
            val ratio = maxDimPx.toFloat() / maxSide.toFloat()
            val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
            val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
            if (scaled !== decoded) decoded.recycle()
            scaled
        }.getOrNull()
    }

    fun toggleAudioPlayPause() {
        val player = audioPlayer ?: return
        runCatching {
            if (player.isPlaying) {
                player.pause()
            } else {
                if (player.playbackState == Player.STATE_ENDED) {
                    player.seekTo(0L)
                }
                player.play()
            }
        }
    }

    fun seekAudioTo(positionMs: Long) {
        val player = audioPlayer ?: return
        val maxDur = _state.value.audioDurationMs.coerceAtLeast(0L)
        val clamped = if (maxDur > 0L) positionMs.coerceIn(0L, maxDur) else positionMs.coerceAtLeast(0L)
        runCatching {
            player.seekTo(clamped)
            _state.update { it.copy(audioPositionMs = clamped) }
        }
    }

    fun nextAudioTrack() {
        val current = _state.value
        val queue = current.audioQueue
        if (queue.isEmpty()) return
        val nextIndex = if (current.shuffleEnabled && queue.size > 1) {
            val candidates = queue.indices.filter { it != current.audioQueueIndex }
            candidates.random()
        } else {
            (current.audioQueueIndex + 1) % queue.size
        }
        playQueueTrackAt(nextIndex)
    }

    fun previousAudioTrack() {
        val current = _state.value
        if (current.audioPositionMs > 3000L) {
            seekAudioTo(0L)
            return
        }
        val queue = current.audioQueue
        if (queue.isEmpty()) return
        val prevIndex = if (current.audioQueueIndex <= 0) queue.lastIndex else current.audioQueueIndex - 1
        playQueueTrackAt(prevIndex)
    }

    fun toggleShuffle() {
        _state.update { it.copy(shuffleEnabled = !it.shuffleEnabled) }
    }

    fun cycleRepeatMode() {
        val entries = AudioRepeatMode.entries
        val next = entries[(_state.value.repeatMode.ordinal + 1) % entries.size]
        _state.update { it.copy(repeatMode = next) }
    }

    fun toggleAudioAbLoop() {
        val cur = _state.value
        val (nextA, nextB) = AbLoopMath.nextState(cur.audioPositionMs, cur.audioLoopStartMs, cur.audioLoopEndMs)
        _state.update { it.copy(audioLoopStartMs = nextA, audioLoopEndMs = nextB) }
    }

    private fun discoverSiblingLyricsText(node: UnifiedNode): String {
        val rawPath = if (node.uriString.startsWith("file://", ignoreCase = true)) {
            runCatching { node.uriString.toUri().path }.getOrNull()
        } else {
            null
        } ?: return ""
        val audioFile = java.io.File(rawPath)
        val parent = audioFile.parentFile ?: return ""
        val baseName = audioFile.nameWithoutExtension
        val candidates = listOf(
            java.io.File(parent, "$baseName.lrc"),
            java.io.File(parent, "$baseName.txt")
        )
        val found = candidates.firstOrNull { it.exists() && it.isFile && it.length() in 1L..512_000L } ?: return ""
        return runCatching { found.readText(Charsets.UTF_8).trim() }.getOrDefault("")
    }

    fun setAudioSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        _state.update { it.copy(audioSpeed = clamped) }
        runCatching {
            audioPlayer?.playbackParameters = PlaybackParameters(clamped, _state.value.audioPitch)
        }
    }

    fun setAudioPitch(pitch: Float) {
        val clamped = pitch.coerceIn(0.5f, 2.0f)
        _state.update { it.copy(audioPitch = clamped) }
        runCatching {
            audioPlayer?.playbackParameters = PlaybackParameters(_state.value.audioSpeed, clamped)
        }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            _state.update { it.copy(sleepTimerRemainingSec = 0) }
            return
        }
        val totalSec = minutes * 60
        _state.update { it.copy(sleepTimerRemainingSec = totalSec) }
        sleepTimerJob = scope.launch {
            var remaining = totalSec
            while (remaining > 0 && isActive) {
                delay(1000L)
                remaining--
                _state.update { it.copy(sleepTimerRemainingSec = remaining) }
            }
            if (remaining <= 0 && _state.value.isAudioPlaying) {
                audioPlayer?.pause()
            }
        }
    }

    fun removeFromAudioQueue(index: Int) {
        val current = _state.value
        if (index !in current.audioQueue.indices) return
        val mutable = current.audioQueue.toMutableList()
        mutable.removeAt(index)
        if (mutable.isEmpty()) {
            stopAndClearAudio()
            return
        }
        val newActiveIdx = when {
            index < current.audioQueueIndex -> current.audioQueueIndex - 1
            index == current.audioQueueIndex -> index.coerceAtMost(mutable.lastIndex)
            else -> current.audioQueueIndex
        }
        _state.update { it.copy(audioQueue = mutable, audioQueueIndex = newActiveIdx) }
        syncActiveSlotSnapshot(mutable, newActiveIdx)
        if (index == current.audioQueueIndex) {
            playQueueTrackAt(newActiveIdx)
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val current = _state.value
        if (fromIndex !in current.audioQueue.indices || toIndex !in current.audioQueue.indices || fromIndex == toIndex) return
        val mutable = current.audioQueue.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        val updatedIdx = when (val active = current.audioQueueIndex) {
            fromIndex -> toIndex
            in (fromIndex + 1)..toIndex -> active - 1
            in toIndex until fromIndex -> active + 1
            else -> active
        }.coerceIn(0, mutable.lastIndex)
        _state.update { it.copy(audioQueue = mutable, audioQueueIndex = updatedIdx) }
        syncActiveSlotSnapshot(mutable, updatedIdx)
    }

    fun setFullAudioPlayerOpen(open: Boolean) {
        _state.update { it.copy(isFullAudioPlayerOpen = open) }
    }

    fun setEqualizerSheetOpen(open: Boolean) {
        _state.update { it.copy(isEqualizerSheetOpen = open) }
    }

    fun applyEqualizerPreset(preset: EqualizerPreset) {
        customEqBandLevels.clear()
        _state.update { it.copy(equalizerPreset = preset) }
        val eq = equalizer ?: return
        runCatching {
            val bands = eq.numberOfBands.toInt()
            val minMb = eq.bandLevelRange[0]
            val maxMb = eq.bandLevelRange[1]
            for (i in 0 until bands) {
                val target = preset.bandOffsetsMb.getOrElse(i) { 0 }.coerceIn(minMb, maxMb)
                eq.setBandLevel(i.toShort(), target)
            }
            refreshEqBandsSnapshot(eq)
        }
    }

    fun setEqBandLevel(bandIndex: Short, levelMb: Short) {
        val eq = equalizer ?: return
        runCatching {
            val range = eq.bandLevelRange
            val clamped = levelMb.coerceIn(range[0], range[1])
            customEqBandLevels[bandIndex] = clamped
            eq.setBandLevel(bandIndex, clamped)
            refreshEqBandsSnapshot(eq)
        }
    }

    fun setBassBoostStrength(strength: Int) {
        val clamped = strength.coerceIn(0, 1000)
        _state.update { it.copy(bassBoostStrength = clamped) }
        runCatching { bassBoost?.setStrength(clamped.toShort()) }
    }

    fun setLoudnessGainMb(gainMb: Int) {
        val clamped = gainMb.coerceIn(0, 1500)
        _state.update { it.copy(loudnessGainMb = clamped) }
        runCatching { loudnessEnhancer?.setTargetGain(clamped) }
    }

    fun stopAndClearAudio() {
        sleepTimerJob?.cancel()
        audioProgressJob?.cancel()
        audioProgressJob = null
        releaseAudioEffects()
        audioPlayer?.let { player ->
            runCatching {
                player.stop()
                player.clearMediaItems()
            }
        }
        Media3SessionHost.stopServiceIfRunning(context)
        val activeSlot = _state.value.activeAudioQueueSlot.coerceIn(0, audioQueueSlots.lastIndex)
        audioQueueSlots[activeSlot] = SavedAudioQueueSlot()
        val updatedCounts = audioQueueSlots.map { it.queue.size }
        _state.update {
            it.copy(
                isFullAudioPlayerOpen = false,
                isEqualizerSheetOpen = false,
                audioQueue = emptyList(),
                audioQueueIndex = -1,
                audioQueueSlotCounts = updatedCounts,
                isAudioPlaying = false,
                audioPositionMs = 0L,
                audioDurationMs = 0L,
                syncedLyrics = emptyList(),
                sleepTimerRemainingSec = 0,
                audioErrorMessage = null
            )
        }
    }

    private fun handleAudioTrackCompleted() {
        val current = _state.value
        when (current.repeatMode) {
            AudioRepeatMode.ONE -> playQueueTrackAt(current.audioQueueIndex)
            AudioRepeatMode.ALL -> nextAudioTrack()
            AudioRepeatMode.OFF -> {
                if (current.audioQueueIndex < current.audioQueue.lastIndex) {
                    nextAudioTrack()
                } else {
                    _state.update { it.copy(isAudioPlaying = false, audioPositionMs = it.audioDurationMs) }
                }
            }
        }
    }

    private fun attachAudioEffects(audioSessionId: Int) {
        releaseAudioEffects()
        if (audioSessionId <= 0) return
        runCatching {
            val eq = Equalizer(0, audioSessionId).apply { enabled = true }
            equalizer = eq
            if (customEqBandLevels.isNotEmpty()) {
                val bands = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                for (i in 0 until bands) {
                    val idx = i.toShort()
                    val custom = customEqBandLevels[idx]
                    val target = (custom ?: _state.value.equalizerPreset.bandOffsetsMb.getOrElse(i) { 0 })
                        .coerceIn(range[0], range[1])
                    eq.setBandLevel(idx, target)
                }
                refreshEqBandsSnapshot(eq)
            } else {
                applyEqualizerPreset(_state.value.equalizerPreset)
            }
        }
        runCatching {
            val bb = BassBoost(0, audioSessionId).apply {
                enabled = true
                setStrength(_state.value.bassBoostStrength.toShort())
            }
            bassBoost = bb
        }
        runCatching {
            val le = LoudnessEnhancer(audioSessionId).apply {
                enabled = true
                setTargetGain(_state.value.loudnessGainMb)
            }
            loudnessEnhancer = le
        }
    }

    private fun refreshEqBandsSnapshot(eq: Equalizer) {
        val bands = eq.numberOfBands.toInt()
        val range = eq.bandLevelRange
        val list = (0 until bands).map { i ->
            val idx = i.toShort()
            EqBandState(
                bandIndex = idx,
                centerFreqHz = eq.getCenterFreq(idx) / 1000,
                levelMb = eq.getBandLevel(idx),
                minLevelMb = range[0],
                maxLevelMb = range[1]
            )
        }
        _state.update { it.copy(eqBands = list) }
    }

    private fun startAudioProgressLoop() {
        audioProgressJob?.cancel()
        audioProgressJob = scope.launch {
            while (isActive) {
                val player = audioPlayer
                if (player != null) {
                    val playing = runCatching { player.isPlaying }.getOrDefault(false)
                    if (playing) {
                        val pos = runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
                        val dur = runCatching { player.duration.takeIf { it != C.TIME_UNSET && it > 0L } }.getOrNull()
                        val curState = _state.value
                        if (AbLoopMath.shouldLoopBack(pos, curState.audioLoopStartMs, curState.audioLoopEndMs)) {
                            val targetA = curState.audioLoopStartMs ?: 0L
                            runCatching { player.seekTo(targetA) }
                            _state.update { it.copy(audioPositionMs = targetA, audioDurationMs = dur ?: it.audioDurationMs) }
                        } else {
                            _state.update {
                                it.copy(
                                    audioPositionMs = pos,
                                    audioDurationMs = dur ?: it.audioDurationMs
                                )
                            }
                        }
                    }
                }
                delay(250L)
            }
        }
    }

    private fun releaseAudioEffects() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        runCatching { loudnessEnhancer?.release() }
        equalizer = null
        bassBoost = null
        loudnessEnhancer = null
    }

    private fun recordRecentMedia(node: UnifiedNode) {
        _state.update { current ->
            val deduped = listOf(node) + current.recentMedia.filterNot { it.uriString == node.uriString }
            current.copy(recentMedia = deduped.take(30))
        }
    }

    fun releaseAll() {
        sleepTimerJob?.cancel()
        videoSleepTimerJob?.cancel()
        metadataJob?.cancel()
        releaseVideoPlayerOnly()
        audioProgressJob?.cancel()
        releaseAudioEffects()
        audioPlayer?.removeListener(audioPlayerListener)
        audioPlayer = null
    }
}

fun formatMediaDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600L
    val minutes = (totalSec % 3600L) / 60L
    val seconds = totalSec % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

package com.example.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.view.SurfaceHolder
import androidx.compose.runtime.Immutable
import androidx.core.net.toUri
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
    FIT("Fit"),
    FILL("Fill / Crop"),
    STRETCH("Stretch"),
    ORIGINAL_100("100%")
}

enum class AudioRepeatMode(val label: String) {
    OFF("Off"),
    ALL("Repeat All"),
    ONE("Repeat One")
}

@Immutable
data class MediaAudioTrackOption(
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

@Immutable
data class MediaPlaybackUiState(
    // Active Video Session
    val isVideoPlayerOpen: Boolean = false,
    val activeVideoNode: UnifiedNode? = null,
    val activeVideoStreamUri: Uri? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val isVideoPlaying: Boolean = false,
    val videoPositionMs: Long = 0L,
    val videoDurationMs: Long = 0L,
    val videoSpeed: Float = 1.0f,
    val videoAspectMode: VideoAspectMode = VideoAspectMode.FIT,
    val isVideoControlsLocked: Boolean = false,
    val videoAudioTracks: List<MediaAudioTrackOption> = emptyList(),
    val selectedVideoAudioTrackIndex: Int = -1,
    val subtitleCues: List<SubtitleCue> = emptyList(),
    val activeSubtitleText: String = "",
    val subtitleLabel: String? = null,
    val videoErrorMessage: String? = null,

    // Active Audio Session + Persistent Mini-Player
    val isFullAudioPlayerOpen: Boolean = false,
    val isEqualizerSheetOpen: Boolean = false,
    val audioQueue: List<UnifiedNode> = emptyList(),
    val audioQueueIndex: Int = -1,
    val activeAudioTitle: String = "",
    val activeAudioArtist: String = "",
    val activeAudioAlbum: String = "",
    val activeAudioArt: Bitmap? = null,
    val isAudioPlaying: Boolean = false,
    val audioPositionMs: Long = 0L,
    val audioDurationMs: Long = 0L,
    val audioSpeed: Float = 1.0f,
    val audioPitch: Float = 1.0f,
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
 * Pure-Kotlin hardware-accelerated offline Video & Audio Playback Controller.
 * Streams directly from Internal Storage, SAF, and USB OTG via [streamUriResolver],
 * attaches Android SDK Equalizer/BassBoost/LoudnessEnhancer to the active audioSessionId,
 * and cleans up all native MediaPlayer/AudioEffect resources safely.
 */
class MediaPlaybackController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val streamUriResolver: (UnifiedNode) -> Uri?
) {
    private val _state = MutableStateFlow(MediaPlaybackUiState())
    val state: StateFlow<MediaPlaybackUiState> = _state.asStateFlow()

    private var videoPlayer: MediaPlayer? = null
    private var videoProgressJob: Job? = null

    private var audioPlayer: MediaPlayer? = null
    private var audioProgressJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    // =========================================================================
    // VIDEO PLAYER ENGINE
    // =========================================================================

    fun openVideo(
        node: UnifiedNode,
        defaultSpeed: Float = 1.0f,
        subtitleCues: List<SubtitleCue> = emptyList(),
        subtitleLabel: String? = null
    ) {
        // Pause background audio when video starts
        if (_state.value.isAudioPlaying) {
            toggleAudioPlayPause()
        }
        val streamUri = streamUriResolver(node)
        if (streamUri == null) {
            _state.update {
                it.copy(
                    isVideoPlayerOpen = true,
                    activeVideoNode = node,
                    videoErrorMessage = "Unable to open stream for ${node.name}. Try opening in an external player."
                )
            }
            return
        }
        recordRecentMedia(node)
        _state.update {
            it.copy(
                isVideoPlayerOpen = true,
                activeVideoNode = node,
                activeVideoStreamUri = streamUri,
                isVideoPlaying = false,
                videoPositionMs = 0L,
                videoDurationMs = 0L,
                videoSpeed = defaultSpeed.coerceIn(0.25f, 4.0f),
                isVideoControlsLocked = false,
                subtitleCues = subtitleCues,
                activeSubtitleText = "",
                subtitleLabel = subtitleLabel,
                videoAudioTracks = emptyList(),
                selectedVideoAudioTrackIndex = -1,
                videoErrorMessage = null
            )
        }
    }

    fun attachVideoSurface(holder: SurfaceHolder) {
        val uri = _state.value.activeVideoStreamUri ?: return
        releaseVideoPlayerOnly()
        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                setDataSource(context, uri)
                setDisplay(holder)
                setScreenOnWhilePlaying(true)
                setOnVideoSizeChangedListener { _, width, height ->
                    _state.update { it.copy(videoWidth = width, videoHeight = height) }
                }
                setOnPreparedListener { player ->
                    val tracks = extractAudioTracks(player)
                    val targetSpeed = _state.value.videoSpeed
                    applyPlaybackParamsSafe(player, targetSpeed, 1.0f)
                    val resumePos = _state.value.videoPositionMs.toInt()
                    if (resumePos > 0 && resumePos < player.duration) {
                        player.seekTo(resumePos)
                    }
                    player.start()
                    _state.update {
                        it.copy(
                            isVideoPlaying = true,
                            videoDurationMs = player.duration.toLong().coerceAtLeast(0L),
                            videoAudioTracks = tracks,
                            selectedVideoAudioTrackIndex = tracks.firstOrNull()?.trackIndex ?: -1,
                            videoErrorMessage = null
                        )
                    }
                    startVideoProgressLoop()
                }
                setOnCompletionListener {
                    _state.update { it.copy(isVideoPlaying = false, videoPositionMs = it.videoDurationMs) }
                }
                setOnErrorListener { _, what, extra ->
                    _state.update {
                        it.copy(
                            isVideoPlaying = false,
                            videoErrorMessage = "Hardware decoder error ($what/$extra). This codec may require an external player."
                        )
                    }
                    true
                }
                prepareAsync()
            }
            videoPlayer = mp
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    isVideoPlaying = false,
                    videoErrorMessage = e.message ?: "Failed to initialize video stream."
                )
            }
        }
    }

    fun detachVideoSurface() {
        val currentPos = runCatching { videoPlayer?.currentPosition?.toLong() }.getOrNull()
        if (currentPos != null && currentPos > 0L) {
            _state.update { it.copy(videoPositionMs = currentPos) }
        }
        releaseVideoPlayerOnly()
    }

    fun toggleVideoPlayPause() {
        val mp = videoPlayer ?: return
        runCatching {
            if (mp.isPlaying) {
                mp.pause()
                _state.update { it.copy(isVideoPlaying = false) }
            } else {
                mp.start()
                _state.update { it.copy(isVideoPlaying = true) }
            }
        }
    }

    fun seekVideoTo(positionMs: Long) {
        val mp = videoPlayer ?: return
        val clamped = positionMs.coerceIn(0L, _state.value.videoDurationMs.coerceAtLeast(0L))
        runCatching {
            mp.seekTo(clamped.toInt())
            val cue = SubtitleParser.findCueAt(_state.value.subtitleCues, clamped)
            _state.update {
                it.copy(
                    videoPositionMs = clamped,
                    activeSubtitleText = cue?.text.orEmpty()
                )
            }
        }
    }

    fun seekVideoBy(deltaMs: Long) {
        seekVideoTo(_state.value.videoPositionMs + deltaMs)
    }

    fun setVideoSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        _state.update { it.copy(videoSpeed = clamped) }
        videoPlayer?.let { applyPlaybackParamsSafe(it, clamped, 1.0f) }
    }

    fun cycleVideoAspectMode() {
        val entries = VideoAspectMode.entries
        val next = entries[(_state.value.videoAspectMode.ordinal + 1) % entries.size]
        _state.update { it.copy(videoAspectMode = next) }
    }

    fun toggleVideoLock() {
        _state.update { it.copy(isVideoControlsLocked = !it.isVideoControlsLocked) }
    }

    fun selectVideoAudioTrack(trackIndex: Int) {
        val mp = videoPlayer ?: return
        runCatching {
            mp.selectTrack(trackIndex)
            _state.update { it.copy(selectedVideoAudioTrackIndex = trackIndex) }
        }
    }

    fun loadExternalSubtitles(cues: List<SubtitleCue>, label: String) {
        val currentCue = SubtitleParser.findCueAt(cues, _state.value.videoPositionMs)
        _state.update {
            it.copy(
                subtitleCues = cues,
                subtitleLabel = label,
                activeSubtitleText = currentCue?.text.orEmpty()
            )
        }
    }

    fun clearSubtitles() {
        _state.update { it.copy(subtitleCues = emptyList(), subtitleLabel = null, activeSubtitleText = "") }
    }

    fun closeVideoPlayer() {
        releaseVideoPlayerOnly()
        _state.update {
            it.copy(
                isVideoPlayerOpen = false,
                activeVideoNode = null,
                activeVideoStreamUri = null,
                isVideoPlaying = false,
                videoPositionMs = 0L,
                videoDurationMs = 0L,
                activeSubtitleText = "",
                videoErrorMessage = null
            )
        }
    }

    private fun startVideoProgressLoop() {
        videoProgressJob?.cancel()
        videoProgressJob = scope.launch {
            while (isActive) {
                val mp = videoPlayer
                if (mp != null) {
                    val playing = runCatching { mp.isPlaying }.getOrDefault(false)
                    if (playing) {
                        val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L)
                        val cue = SubtitleParser.findCueAt(_state.value.subtitleCues, pos)
                        _state.update {
                            it.copy(
                                videoPositionMs = pos,
                                activeSubtitleText = cue?.text.orEmpty()
                            )
                        }
                    }
                }
                delay(250L)
            }
        }
    }

    private fun extractAudioTracks(player: MediaPlayer): List<MediaAudioTrackOption> {
        return runCatching {
            val info = player.trackInfo
            info.mapIndexedNotNull { idx, track ->
                if (track.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                    val lang = track.language?.takeIf { it.isNotBlank() && it != "und" } ?: "Track ${idx + 1}"
                    MediaAudioTrackOption(trackIndex = idx, label = lang.uppercase())
                } else {
                    null
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun releaseVideoPlayerOnly() {
        videoProgressJob?.cancel()
        videoProgressJob = null
        videoPlayer?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
                mp.reset()
                mp.release()
            }
        }
        videoPlayer = null
    }

    // =========================================================================
    // AUDIO PLAYER ENGINE (QUEUE + MINI-PLAYER + EQUALIZER + SLEEP TIMER)
    // =========================================================================

    fun openAudioQueue(
        tracks: List<UnifiedNode>,
        startIndex: Int = 0,
        openFullPlayer: Boolean = true,
        defaultSpeed: Float = 1.0f,
        defaultPreset: EqualizerPreset = EqualizerPreset.FLAT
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
        playQueueTrackAt(safeIndex)
    }

    fun playQueueTrackAt(index: Int) {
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
        recordRecentMedia(node)
        _state.update {
            it.copy(
                audioQueueIndex = index,
                activeAudioTitle = node.name.substringBeforeLast('.'),
                activeAudioArtist = node.nodeSource.label,
                activeAudioAlbum = "",
                activeAudioArt = null,
                audioPositionMs = 0L,
                audioDurationMs = 0L,
                audioErrorMessage = null
            )
        }
        loadAudioMetadataAsync(streamUri, node)
        releaseAudioPlayerOnly()
        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(context, streamUri)
                setOnPreparedListener { player ->
                    attachAudioEffects(player.audioSessionId)
                    applyPlaybackParamsSafe(player, _state.value.audioSpeed, _state.value.audioPitch)
                    player.start()
                    _state.update {
                        it.copy(
                            isAudioPlaying = true,
                            audioDurationMs = player.duration.toLong().coerceAtLeast(0L),
                            audioErrorMessage = null
                        )
                    }
                    startAudioProgressLoop()
                }
                setOnCompletionListener {
                    handleAudioTrackCompleted()
                }
                setOnErrorListener { _, what, extra ->
                    _state.update {
                        it.copy(
                            isAudioPlaying = false,
                            audioErrorMessage = "Audio playback error ($what/$extra)."
                        )
                    }
                    true
                }
                prepareAsync()
            }
            audioPlayer = mp
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    isAudioPlaying = false,
                    audioErrorMessage = e.message ?: "Failed to play audio track."
                )
            }
        }
    }

    private fun loadAudioMetadataAsync(uri: Uri, node: UnifiedNode) {
        scope.launch(Dispatchers.IO) {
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
                val artBytes = retriever.embeddedPicture
                val bitmap = artBytes?.let { bytes ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                }
                withContext(Dispatchers.Main) {
                    if (_state.value.activeAudioNode?.uriString == node.uriString) {
                        _state.update {
                            it.copy(
                                activeAudioTitle = title,
                                activeAudioArtist = artist,
                                activeAudioAlbum = album,
                                activeAudioArt = bitmap
                            )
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

    fun toggleAudioPlayPause() {
        val mp = audioPlayer ?: return
        runCatching {
            if (mp.isPlaying) {
                mp.pause()
                _state.update { it.copy(isAudioPlaying = false) }
            } else {
                mp.start()
                _state.update { it.copy(isAudioPlaying = true) }
            }
        }
    }

    fun seekAudioTo(positionMs: Long) {
        val mp = audioPlayer ?: return
        val clamped = positionMs.coerceIn(0L, _state.value.audioDurationMs.coerceAtLeast(0L))
        runCatching {
            mp.seekTo(clamped.toInt())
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

    fun setAudioSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        _state.update { it.copy(audioSpeed = clamped) }
        audioPlayer?.let { applyPlaybackParamsSafe(it, clamped, _state.value.audioPitch) }
    }

    fun setAudioPitch(pitch: Float) {
        val clamped = pitch.coerceIn(0.5f, 2.0f)
        _state.update { it.copy(audioPitch = clamped) }
        audioPlayer?.let { applyPlaybackParamsSafe(it, _state.value.audioSpeed, clamped) }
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
                toggleAudioPlayPause()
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
        if (index == current.audioQueueIndex) {
            playQueueTrackAt(newActiveIdx)
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val current = _state.value
        if (fromIndex !in current.audioQueue.indices || toIndex !in current.audioQueue.indices) return
        val mutable = current.audioQueue.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        val activeUri = current.activeAudioNode?.uriString
        val updatedIdx = mutable.indexOfFirst { it.uriString == activeUri }.coerceAtLeast(0)
        _state.update { it.copy(audioQueue = mutable, audioQueueIndex = updatedIdx) }
    }

    fun setFullAudioPlayerOpen(open: Boolean) {
        _state.update { it.copy(isFullAudioPlayerOpen = open) }
    }

    fun setEqualizerSheetOpen(open: Boolean) {
        _state.update { it.copy(isEqualizerSheetOpen = open) }
    }

    fun applyEqualizerPreset(preset: EqualizerPreset) {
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
        releaseAudioPlayerOnly()
        _state.update {
            it.copy(
                isFullAudioPlayerOpen = false,
                isEqualizerSheetOpen = false,
                audioQueue = emptyList(),
                audioQueueIndex = -1,
                isAudioPlaying = false,
                audioPositionMs = 0L,
                audioDurationMs = 0L,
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
            applyEqualizerPreset(_state.value.equalizerPreset)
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
                val mp = audioPlayer
                if (mp != null) {
                    val playing = runCatching { mp.isPlaying }.getOrDefault(false)
                    if (playing) {
                        val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L)
                        _state.update { it.copy(audioPositionMs = pos) }
                    }
                }
                delay(400L)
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

    private fun releaseAudioPlayerOnly() {
        audioProgressJob?.cancel()
        audioProgressJob = null
        releaseAudioEffects()
        audioPlayer?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
                mp.reset()
                mp.release()
            }
        }
        audioPlayer = null
    }

    private fun applyPlaybackParamsSafe(player: MediaPlayer, speed: Float, pitch: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                val params = PlaybackParams().apply {
                    this.speed = speed.coerceIn(0.25f, 4.0f)
                    this.pitch = pitch.coerceIn(0.5f, 2.0f)
                }
                player.playbackParams = params
            }
        }
    }

    private fun recordRecentMedia(node: UnifiedNode) {
        _state.update { current ->
            val deduped = listOf(node) + current.recentMedia.filterNot { it.uriString == node.uriString }
            current.copy(recentMedia = deduped.take(25))
        }
    }

    fun releaseAll() {
        sleepTimerJob?.cancel()
        releaseVideoPlayerOnly()
        releaseAudioPlayerOnly()
    }
}

fun formatMediaDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600L
    val minutes = (totalSec % 3600L) / 60L
    val seconds = totalSec % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}

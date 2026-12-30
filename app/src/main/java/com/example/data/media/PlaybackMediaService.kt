package com.example.data.media

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.MainActivity

/**
 * Shared Media3 ExoPlayer holder connecting [MediaPlaybackController] and [PlaybackMediaService]
 * so audio playback and background video playback expose unified lock-screen, notification,
 * headset, and Android TV media controls via a single Foreground MediaSessionService.
 */
@androidx.media3.common.util.UnstableApi
object Media3SessionHost {
    @Volatile
    private var sharedAudioPlayer: ExoPlayer? = null

    @Volatile
    private var activeService: PlaybackMediaService? = null

    @Synchronized
    fun getOrCreateAudioPlayer(context: Context): ExoPlayer {
        val existing = sharedAudioPlayer
        if (existing != null) return existing
        val created = ExoPlayer.Builder(context.applicationContext)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        sharedAudioPlayer = created
        return created
    }

    internal fun attachService(service: PlaybackMediaService) {
        activeService = service
    }

    internal fun detachService(service: PlaybackMediaService) {
        if (activeService === service) {
            activeService = null
        }
    }

    fun startServiceIfNeeded(context: Context) {
        if (activeService != null) return
        val appContext = context.applicationContext
        val intent = Intent(appContext, PlaybackMediaService::class.java)
        val started = runCatching { appContext.startService(intent) }.isSuccess
        if (!started &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            sharedAudioPlayer?.playWhenReady == true
        ) {
            runCatching { androidx.core.content.ContextCompat.startForegroundService(appContext, intent) }
        }
    }

    fun stopServiceIfRunning(context: Context) {
        runCatching {
            activeService?.stopSelf()
            val intent = Intent(context.applicationContext, PlaybackMediaService::class.java)
            context.applicationContext.stopService(intent)
        }
    }

    @Synchronized
    fun releaseSharedPlayer() {
        runCatching { sharedAudioPlayer?.release() }
        sharedAudioPlayer = null
    }
}

/**
 * AndroidX Media3 [MediaSessionService] providing Play-compliant foreground media playback,
 * lock-screen controls, notification playback transport buttons, and Bluetooth/headset integration.
 */
@androidx.media3.common.util.UnstableApi
class PlaybackMediaService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        Media3SessionHost.attachService(this)
        val player = Media3SessionHost.getOrCreateAudioPlayer(this)
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            3001,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        Media3SessionHost.detachService(this)
        mediaSession?.run {
            release()
        }
        mediaSession = null
        super.onDestroy()
    }
}

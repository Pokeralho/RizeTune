package com.rizetune.app.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.rizetune.app.App
import com.rizetune.app.ui.MainActivity

/** Background playback + system media notification / lock screen / Bluetooth controls. */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val hub = (application as App).hub
        // Paused → leave foreground right away, so the notification can be swiped away (default waits 10 min)
        setForegroundServiceTimeoutMs(0)
        session = MediaSession.Builder(this, object : androidx.media3.common.ForwardingPlayer(hub.exo) {
                override fun play() = hub.play()
                override fun pause() = hub.pause()
                override fun setPlayWhenReady(playWhenReady: Boolean) { if (playWhenReady) hub.play() else hub.pause() }
                override fun seekToNext() = hub.next()
                override fun seekToNextMediaItem() = hub.next()
                override fun seekToPrevious() = hub.prev()
                override fun seekToPreviousMediaItem() = hub.prev()
                override fun seekTo(positionMs: Long) = hub.seekTo(positionMs)
            })
            .setCallback(object : MediaSession.Callback {
                override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent): Boolean {
                    if (intent.getBooleanExtra(DISMISSED_KEY, false)) { hub.close(); return true }
                    return super.onMediaButtonEvent(session, controllerInfo, intent)
                }
            })
            .setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
    }

    companion object { private const val DISMISSED_KEY = "androidx.media3.session.NOTIFICATION_DISMISSED_EVENT_KEY" }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.release() // the player itself is owned by PlayerHub (process lifetime)
        session = null
        super.onDestroy()
    }
}

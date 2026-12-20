package com.rizetune.app.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.rizetune.app.App
import com.rizetune.app.ui.MainActivity

/** Background playback + system media notification / lock screen / Bluetooth controls. */
@OptIn(UnstableApi::class) // setShowNotificationForIdlePlayer, ForwardingPlayer
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val hub = (application as App).hub
        // the media notification is dismissible once paused; swiping it sends STOP → stop playback and clear the queue
        setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER)
        val player = object : ForwardingPlayer(hub.exo) {
            override fun stop() { hub.dismiss() }
            override fun play() = hub.play()
            override fun pause() = hub.pause()
            override fun setPlayWhenReady(playWhenReady: Boolean) { if (playWhenReady) hub.play() else hub.pause() }
            override fun seekToNext() = hub.next()
            override fun seekToNextMediaItem() = hub.next()
            override fun seekToPrevious() = hub.prev()
            override fun seekToPreviousMediaItem() = hub.prev()
            override fun seekTo(positionMs: Long) = hub.seekTo(positionMs)
        }
        session = MediaSession.Builder(this, player)
            .setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        (application as App).scrobbler.flush()
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        (application as App).scrobbler.flush()
        session?.release() // the player itself is owned by PlayerHub (process lifetime)
        session = null
        super.onDestroy()
    }
}

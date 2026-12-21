package com.rizetune.app.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.rizetune.app.App
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.launch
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
            .setBitmapLoader(ArtLoader(this))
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

/** Notification / lock screen covers: the songs' own pictures ("rtart://", see TrackArtFetcher) come through Coil; the rest as usual. */
@OptIn(UnstableApi::class)
private class ArtLoader(private val ctx: android.content.Context) : androidx.media3.common.util.BitmapLoader {
    private val base = androidx.media3.datasource.DataSourceBitmapLoader(ctx)
    override fun supportsMimeType(mimeType: String) = base.supportsMimeType(mimeType)
    override fun decodeBitmap(data: ByteArray) = base.decodeBitmap(data)
    override fun loadBitmap(uri: android.net.Uri): com.google.common.util.concurrent.ListenableFuture<android.graphics.Bitmap> {
        if (uri.scheme != "rtart") return base.loadBitmap(uri)
        val f = com.google.common.util.concurrent.SettableFuture.create<android.graphics.Bitmap>()
        App.instance.scope.launch {
            val r = runCatching {
                coil3.SingletonImageLoader.get(ctx).execute(coil3.request.ImageRequest.Builder(ctx).data(uri.toString()).size(512).allowHardware(false).build())
            }.getOrNull()
            val b = (r as? coil3.request.SuccessResult)?.image?.toBitmap()
            if (b != null) f.set(b) else f.setException(java.io.IOException("no picture"))
        }
        return f
    }
}

package com.rizetune.app.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.rizetune.app.App
import com.rizetune.app.tr
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.launch
import com.rizetune.app.ui.MainActivity

/** Background playback + system media notification / lock screen / Bluetooth controls. */
@OptIn(UnstableApi::class) // setShowNotificationForIdlePlayer, ForwardingPlayer
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    companion object {
        /** The service is up: playback can start without asking Android for it. */
        @Volatile var alive = false; private set
        private const val HEADSET = "com.rizetune.HEADSET"
        private const val CHANNEL = "headset"

        /** Headphones were connected and the service is not running. Android may refuse it with the app in the background. */
        fun start(ctx: Context, p: Phones) {
            runCatching { ctx.startForegroundService(Intent(ctx, PlaybackService::class.java).setAction(HEADSET).putExtra("p", p.name)) }
                .onFailure { android.util.Log.i("RizeTune", "headset: Android did not let playback start in the background", it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != HEADSET) return super.onStartCommand(intent, flags, startId)
        // Android wants a notification at once; the player's own (same id) takes its place when the music starts
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, tr("Fone conectado", "Headphones connected"), NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, CHANNEL).setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon).setContentTitle(tr("Fone conectado", "Headphones connected")).build()
        androidx.core.app.ServiceCompat.startForeground(this, DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, note,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
        val app = application as App
        val p = if (intent.getStringExtra("p") == Phones.WIRED.name) Phones.WIRED else Phones.BLUETOOTH
        app.scope.launch {
            if (!app.headset.goOn(p) && !app.hub.ui.value.playing) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        }
        return START_NOT_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        alive = true
        val hub = (application as App).hub
        // the media notification is dismissible once paused; swiping it sends STOP → stop playback and clear the queue
        setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER)
        val player = object : ForwardingPlayer(hub.exo) {
            override fun stop() { hub.dismiss() }
            // the official player is not seen here, so a headphone's only button always asks for "play"
            override fun play() = if (hub.official.value && hub.ui.value.playing) hub.pause() else hub.play()
            override fun prepare() { if (!hub.official.value) super.prepare() }   // asked before every "play" while ExoPlayer is stopped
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
            .setCallback(object : MediaSession.Callback {
                // ▶ on a headphone or on the system's player card with the app closed: the last queue
                override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val f = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                    (application as App).scope.launch {
                        if (hub.restoreLast()) f.set(MediaSession.MediaItemsWithStartPosition((0 until hub.exo.mediaItemCount).map(hub.exo::getMediaItemAt), hub.exo.currentMediaItemIndex, hub.exo.currentPosition))
                        else f.setException(UnsupportedOperationException("nothing to resume"))
                    }
                    return f
                }
            })
            .build()
            .also(::addSession)   // known to the service even when nobody opened the app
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
        alive = false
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

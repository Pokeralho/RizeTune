package com.rizetune.app.ui

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.rizetune.app.tr
import com.rizetune.app.playback.PlaybackService
import com.rizetune.app.ui.theme.RizeTheme

class MainActivity : ComponentActivity() {
    private var controller: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        // Android 8–9: downloads are written to Music/RizeTune directly, which needs WRITE_EXTERNAL_STORAGE. Installs that
        // got only READ earlier get it now (same permission group: granted without a dialog).
        if (Build.VERSION.SDK_INT <= 28 && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
        }
        setContent { RizeTheme { androidx.compose.foundation.layout.Box { Root(); SideFlipOverlay() } } }
        handleShare(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** A playlist / album link shared from Spotify, Deezer, Apple Music or YouTube → the import dialog. */
    private fun handleShare(intent: android.content.Intent?) {
        if (intent?.action != android.content.Intent.ACTION_SEND) return
        val text = intent.getStringExtra(android.content.Intent.EXTRA_TEXT) ?: return
        intent.action = null   // a rotation / process restore must not open it again
        val link = com.rizetune.app.data.Links.find(text)
        if (link != null) ImportState.open(link)
        else com.rizetune.app.App.instance.store.toast.tryEmit(tr("Não reconheci uma playlist ou álbum nesse link", "No playlist or album was recognized in this link"))
    }

    /** Before Android 12 the video window has to be asked for when the user leaves. */
    override fun onUserLeaveHint() { super.onUserLeaveHint(); leavingApp(this) }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        WatchState.pip = isInPictureInPictureMode
    }

    override fun onStart() {
        super.onStart()
        // Binding a controller keeps the MediaSessionService alive → background playback + media notification
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onStop() {
        com.rizetune.app.App.instance.scrobbler.flush()
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onStop()
    }
}

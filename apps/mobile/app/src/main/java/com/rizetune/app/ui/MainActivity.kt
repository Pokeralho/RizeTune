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
        handleShare(intent)
        setContent { RizeTheme { androidx.compose.foundation.layout.Box { Root(); SideFlipOverlay() } } }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleShare(intent: android.content.Intent?) {
        if (intent == null) return
        // notification tap → open that conversation
        intent.getIntExtra("openChat", 0).takeIf { it > 0 }?.let { com.rizetune.app.data.Chat.openRequest.value = it; return }
        // photos / videos shared from the gallery, WhatsApp… → send in the chat
        val type = intent.type ?: ""
        if ((type.startsWith("image/") || type.startsWith("video/")) && (intent.action == android.content.Intent.ACTION_SEND || intent.action == android.content.Intent.ACTION_SEND_MULTIPLE)) {
            val uris = if (intent.action == android.content.Intent.ACTION_SEND) listOfNotNull(intent.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM))
                else intent.getParcelableArrayListExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM).orEmpty()
            if (uris.isNotEmpty()) com.rizetune.app.data.Chat.sharedMedia.value = uris.take(10)
            return
        }
        if (intent.action != android.content.Intent.ACTION_SEND) return
        val text = intent.getStringExtra(android.content.Intent.EXTRA_TEXT) ?: return
        val store = com.rizetune.app.App.instance.store
        com.rizetune.app.data.PLAYLIST_LINK.find(text)?.value?.let { store.sharedLink.value = it; return }
        com.rizetune.app.data.VIDEO_LINK.find(text)?.value?.let { store.sharedVideo.value = it; return }
        store.toast.tryEmit(tr("Envie um link de música/playlist do YouTube ou do Spotify", "Share a song or playlist link from YouTube or Spotify"))
    }

    override fun onStart() {
        super.onStart()
        // Binding a controller keeps the MediaSessionService alive → background playback + media notification
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onStop() {
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onStop()
    }
}

package com.rizetune.app.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import com.rizetune.app.App
import com.rizetune.app.data.Track
import com.rizetune.app.data.label
import com.rizetune.app.tr
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay

object WatchState { var full by mutableStateOf(false) }

/** Opens the player on the video of [t]. [play] starts it when something else is on. */
fun watchVideo(t: Track, nav: Nav, play: () -> Unit) {
    val hub = App.instance.hub
    if (hub.current()?.id == t.id) { hub.watch(true); hub.play() } else { hub.watching.value = true; play() }
    nav.nowPlaying = true
}

/** The picture of the video playing now; its cover until the first image arrives, or when there is none. */
@Composable
fun VideoPicture(t: Track, modifier: Modifier = Modifier) {
    val hub = App.instance.hub
    val pic by hub.picture.collectAsState()
    val ui by hub.ui.collectAsState()
    LifecycleStartEffect(Unit) { hub.screen(true); onStopOrDispose { hub.screen(false) } }   // in the background only the sound goes on
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        if (!pic.ready) Cover(null, 1024, Modifier.matchParentSize().alpha(if (pic.failed) 1f else 0.45f), androidx.compose.ui.graphics.RectangleShape, art = t.localArt)
        AndroidView({ TextureView(it).also(hub.exo::setVideoTextureView) }, Modifier.matchParentSize().alpha(if (pic.ready) 1f else 0f),
            onRelease = hub.exo::clearVideoTextureView, update = { it.keepScreenOn = ui.playing })
        if (!pic.ready && !pic.failed) Countdown(compact = true)
        if (pic.failed) Text(tr("Sem imagem agora, só o áudio", "No picture right now, only the sound"), style = Type.tech.copy(color = Bone),
            modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp).clip(Corner).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 10.dp, vertical = 5.dp))
    }
}

/** The video alone on the screen, sideways when it is wide. Tap: controls. Double tap on a side: 10 seconds. */
@Composable
fun FullscreenVideo() {
    if (!WatchState.full) return
    val hub = App.instance.hub
    val ui by hub.ui.collectAsState()
    val pic by hub.picture.collectAsState()
    val t = ui.track?.takeIf { it.video } ?: run { LaunchedEffect(Unit) { WatchState.full = false }; return }
    val view = LocalView.current
    val wide = pic.ratio > 1f
    DisposableEffect(wide) {
        val act = view.context as? Activity
        act?.requestedOrientation = if (wide) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose { act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    DisposableEffect(Unit) {
        val ctl = (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl?.hide(WindowInsetsCompat.Type.systemBars())
        Rize.masked++
        onDispose { Rize.masked--; ctl?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    BackHandler { WatchState.full = false }
    val haptic = rememberHaptic()
    var controls by remember { mutableStateOf(true) }
    var poke by remember { mutableIntStateOf(0) }
    LaunchedEffect(controls, poke, ui.playing) { if (controls && ui.playing) { delay(3500); controls = false } }
    fun skip(s: Int) { haptic(Haptic.Light); hub.seekTo((hub.positionMs() + s * 1000L).coerceIn(0, hub.durationMs())); poke++ }
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
        detectTapGestures(onTap = { controls = !controls; poke++ }, onDoubleTap = { o -> skip(if (o.x < size.width / 2) -10 else 10) })
    }, contentAlignment = Alignment.Center) {
        VideoPicture(t, Modifier.aspectRatio(pic.ratio))
        AnimatedVisibility(controls, Modifier.fillMaxSize(), enter = fadeIn(RizeMotion.tween(150)), exit = fadeOut(RizeMotion.tween(220))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).displayCutoutPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Row(Modifier.align(Alignment.TopStart).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconBtn(Ico.Down, tr("Sair da tela cheia", "Leave full screen"), tint = Bone, size = 48.dp) { WatchState.full = false }
                    Column(Modifier.weight(1f)) {
                        Text(t.title, style = Type.title.copy(color = Bone), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.artist.label, style = Type.sub.copy(color = Bone.copy(alpha = 0.75f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Skip("−10", tr("Voltar 10 segundos", "Back 10 seconds")) { skip(-10) }
                    PlayButton(ui.playing, 72.dp) { hub.toggle(); poke++ }
                    Skip("+10", tr("Avançar 10 segundos", "Forward 10 seconds")) { skip(10) }
                }
                Box(Modifier.align(Alignment.BottomCenter)) { MiniSeek { poke++ } }
            }
        }
    }
}

@Composable
private fun Skip(text: String, label: String, go: () -> Unit) = Box(Modifier.size(60.dp).semantics { contentDescription = label; role = Role.Button }.tapCard { go() }, contentAlignment = Alignment.Center) {
    Text(text, style = Type.h2.copy(color = Bone))
}

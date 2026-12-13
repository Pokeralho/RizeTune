package com.rizetune.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rizetune.app.App
import com.rizetune.app.data.Chat
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface Route {
    data object Home : Route
    data object Search : Route
    data class Library(val tab: String = "albums") : Route
    data object Station : Route
    data object Chats : Route
    data object Settings : Route
    data object People : Route
    data class Blend(val id: Int) : Route
    data class Album(val id: Int) : Route
    data class Artist(val id: Int) : Route
    data class Playlist(val id: Int) : Route
}

class Nav {
    val stack = mutableStateListOf<Route>(Route.Home)
    var nowPlaying by mutableStateOf(false)
    val top get() = stack.last()
    fun go(r: Route) { nowPlaying = false; stack.add(r) }
    fun tab(r: Route) { nowPlaying = false; stack.clear(); stack.add(r) }
    fun back(): Boolean = when { nowPlaying -> { nowPlaying = false; true }; stack.size > 1 -> { stack.removeAt(stack.lastIndex); true }; else -> false }
}
val LocalNav = staticCompositionLocalOf { Nav() }

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun Root() {
    val app = App.instance
    val loggedIn by app.session.loggedIn.collectAsState()
    if (!loggedIn) { LoginScreen(); return }
    val nav = remember { Nav() }
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { app.store.toast.collect { toast = it; delay(2600); toast = null } }
    BackHandler(enabled = nav.nowPlaying || nav.stack.size > 1) { nav.back() }
    val shared by app.store.sharedLink.collectAsState()
    val chatOpen by Chat.openRequest.collectAsState()
    LaunchedEffect(chatOpen) { if (chatOpen != null && nav.top != Route.Chats) nav.tab(Route.Chats) }
    val sharedMedia by Chat.sharedMedia.collectAsState()
    LaunchedEffect(sharedMedia) { if (sharedMedia.isNotEmpty() && nav.top != Route.Chats) nav.tab(Route.Chats) }
    val imeVisible = WindowInsets.isImeVisible
    shared?.let { link ->
        if (!com.rizetune.app.data.ServerFeatures.ingest) LaunchedEffect(link) { app.store.sharedLink.value = null; app.store.toast.tryEmit(com.rizetune.app.data.ServerFeatures.DISABLED) }
        else ImportDialog(link) { id -> app.store.sharedLink.value = null; if (id != null) nav.go(Route.Playlist(id)) }
    }
    UpdateDialog()
    val sharedVideo by app.store.sharedVideo.collectAsState()
    LaunchedEffect(sharedVideo) {
        val v = sharedVideo ?: return@LaunchedEffect
        app.store.sharedVideo.value = null
        if (!com.rizetune.app.data.ServerFeatures.ingest) { app.store.toast.tryEmit(com.rizetune.app.data.ServerFeatures.DISABLED); return@LaunchedEffect }
        app.store.toast.tryEmit("Preparando a música…")
        runCatching { app.api.listenUrl(v) }.onSuccess { app.hub.playContext(listOf(it), 0, "DO YOUTUBE"); nav.nowPlaying = true }
            .onFailure { app.store.toast.tryEmit("Falhou: ${it.message}") }
    }

    CompositionLocalProvider(LocalNav provides nav) {
      LGestureLayer {
        Box(Modifier.fillMaxSize().background(Rize.Void)) {
            AnimatedContent(nav.top, transitionSpec = { (fadeIn(androidx.compose.animation.core.tween(220, 40)) + androidx.compose.animation.scaleIn(RizeMotion.sheet(), initialScale = 0.985f) + androidx.compose.animation.slideInVertically(RizeMotion.sheet()) { it / 48 }) togetherWith fadeOut(androidx.compose.animation.core.tween(110)) }, label = "route") { r ->
                Box(Modifier.fillMaxSize().statusBarsPadding().displayCutoutPadding()) {
                    when (r) {
                        Route.Home -> HomeScreen()
                        Route.Search -> SearchScreen()
                        is Route.Library -> LibraryScreen(r.tab)
                        Route.Station -> StationScreen()
                        Route.Chats -> ChatHome()
                        Route.Settings -> SettingsScreen()
                        Route.People -> PeopleScreen()
                        is Route.Blend -> BlendScreen(r.id)
                        is Route.Album -> AlbumScreen(r.id)
                        is Route.Artist -> ArtistScreen(r.id)
                        is Route.Playlist -> PlaylistScreen(r.id)
                    }
                }
            }
            val land = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
            if (!imeVisible) {
                if (land) Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().displayCutoutPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { MiniPlayer { nav.nowPlaying = true } }
                    Box(Modifier.weight(1.3f)) { TabBar(nav) }
                } else Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Ink.Void).navigationBarsPadding()) {   // the dock: always ink (the mask never changes)
                    MiniPlayer { nav.nowPlaying = true }
                    TabBar(nav)
                }
            }
            AnimatedVisibility(nav.nowPlaying, enter = slideInVertically(RizeMotion.sheet()) { it }, exit = slideOutVertically(RizeMotion.sheet()) { it }) {
                NowPlayingScreen { nav.nowPlaying = false }
            }
            FullscreenVisualizer()
            TutorialOverlay()
            AnimatedVisibility(toast != null, Modifier.align(Alignment.BottomCenter).padding(bottom = if (land) 90.dp else 170.dp), enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
                Row(Modifier.padding(horizontal = 16.dp).clip(androidx.compose.ui.graphics.RectangleShape).background(Rize.Elevated).border(1.dp, Rize.BorderFocus, androidx.compose.ui.graphics.RectangleShape).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Mark(Rize.Kakugan, 7.dp); Text(toast ?: "", style = Type.tech.copy(color = Rize.Text))
                }
            }
        }
      }
    }
}

/** Nav = kanji (Mincho) with a tiny Rajdhani label; active = crimson kanji + ink stroke. */
private val TAB_KANJI = mapOf("Sintonizar" to "区", "Frequência" to "探", "Acervo" to "蔵", "Conversa" to "話", "Anteiku" to "喫", "Recap" to "録")

@Composable
private fun TabBar(nav: Nav) {
    val haptic = rememberHaptic()
    val unread by Chat.unread.collectAsState()
    val active = when (val r = nav.stack.first()) { Route.Home -> 0; Route.Search -> 1; is Route.Library -> 2; Route.Chats -> 3; Route.Station, Route.Settings, Route.People, is Route.Blend -> 4; else -> -1 }.let { if (nav.stack.size > 1 && nav.top is Route.Album) 2 else it }
    Row(Modifier.fillMaxWidth().height(58.dp).background(Ink.Void).drawBehind { drawLine(Ink.Rule, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }.padding(horizontal = 4.dp)) {
        listOf(Triple("Sintonizar", Ico.Home, Route.Home), Triple("Frequência", Ico.Search, Route.Search), Triple("Acervo", Ico.Library, Route.Library()), Triple("Conversa", Ico.Chat, Route.Chats), Triple("Anteiku", Ico.Station, Route.Station))
            .forEachIndexed { i, (label, icon, route) ->
                val on = i == active
                Column(Modifier.weight(1f).fillMaxHeight().clip(androidx.compose.ui.graphics.RectangleShape).clickable { haptic(Haptic.Tick); nav.tab(route) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Box {
                        Text(TAB_KANJI[label] ?: "・", style = androidx.compose.ui.text.TextStyle(fontFamily = Mincho, fontSize = 22.sp, lineHeight = 24.sp, color = if (on) Ink.Kakugan else Ink.TextSecondary))
                        if (route == Route.Chats && unread > 0) Box(Modifier.align(Alignment.TopEnd).offset(x = 7.dp, y = (-4).dp).size(15.dp).clip(androidx.compose.ui.graphics.RectangleShape).background(Ink.Accent2), contentAlignment = Alignment.Center) {
                            Text(if (unread > 9) "9+" else "$unread", style = Type.tech.copy(fontSize = androidx.compose.ui.unit.TextUnit(8f, androidx.compose.ui.unit.TextUnitType.Sp), color = com.rizetune.app.ui.theme.Bone))
                        }
                    }
                    Text(label.uppercase(), style = Type.tech.copy(fontSize = 9.sp, color = if (on) Ink.Kakugan else Ink.TextMuted))
                    if (on) InkStroke(width = 22.dp, height = 3.dp) else Spacer(Modifier.height(3.dp))
                }
            }
    }
}

/** Ink strip mini-player: swipe ←/→ to change track, swipe ↑ / tap to open Now Playing; the zipper runs along its top edge. */
@Composable
private fun MiniPlayer(open: () -> Unit) {
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    val jam by app.hub.jam.collectAsState()
    val t = ui.track ?: return
    val haptic = rememberHaptic()
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val scope = rememberCoroutineScope()
    // follows the finger 1:1 with a rubber band; springs home on release
    val drag = remember { androidx.compose.animation.core.Animatable(0f) }
    var pressed by remember { mutableStateOf(false) }
    var dir by remember { mutableIntStateOf(0) }   // -1 → went to next (slides in from the right), +1 → previous
    val press by animateFloatAsState(if (pressed) 0.98f else 1f, androidx.compose.animation.core.spring(stiffness = 900f), label = "press")
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(t.id) { while (true) { androidx.compose.runtime.withFrameMillis { progress = (app.hub.positionMs().toFloat() / app.hub.durationMs().coerceAtLeast(1)).coerceIn(0f, 1f) } } }
    fun rubber(x: Float): Float { val r = 150f * density; return kotlin.math.sign(x) * r * (1f - kotlin.math.exp(-kotlin.math.abs(x) / r)) }
    Box(Modifier.fillMaxWidth().height(66.dp).graphicsLayer { scaleX = press; scaleY = press }.background(Ink.Void)
        .pointerInput(Unit) {
            // one gesture detector: tap → open · swipe ↑ → open · swipe or flick ←/→ → next/prev
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val vt = androidx.compose.ui.input.pointer.util.VelocityTracker()
                vt.addPosition(down.uptimeMillis, down.position)
                pressed = true
                var total = Offset.Zero
                var child = false
                var upAt = down.uptimeMillis
                while (true) {
                    val ev = awaitPointerEvent()
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (ch.isConsumed) child = true // a button inside handled it
                    total += ch.positionChange()
                    upAt = ch.uptimeMillis
                    vt.addPosition(ch.uptimeMillis, ch.position)
                    if (kotlin.math.abs(total.x) > 8 * density && kotlin.math.abs(total.x) > kotlin.math.abs(total.y)) { pressed = false; scope.launch { drag.snapTo(rubber(total.x)) } }
                    if (!ch.pressed) break
                }
                pressed = false
                val vx = vt.calculateVelocity().x / 1000f   // px per ms
                val flick = kotlin.math.abs(vx) > 0.5f * density && kotlin.math.abs(total.x) > 12 * density
                when {
                    child && total.getDistance() < 24 -> Unit
                    total.getDistance() < 24 && upAt - down.uptimeMillis > 450 -> { haptic(Haptic.Success); VisualState.open = true }   // long-press → straight into the visualizer
                    total.y < -60 && kotlin.math.abs(total.y) > kotlin.math.abs(total.x) -> open()
                    total.x < -80 || (flick && vx < 0) -> { haptic(Haptic.Tick); dir = -1; app.hub.next() }
                    total.x > 80 || (flick && vx > 0) -> { haptic(Haptic.Tick); dir = 1; app.hub.prev() }
                    total.getDistance() < 24 -> open()
                }
                scope.launch { drag.animateTo(0f, RizeMotion.vinyl()) }
            }
        }) {
        // the outgoing song keeps its own title/cover while it slides out (keyed by id: a metadata refresh doesn't animate)
        AnimatedContent(t, Modifier.fillMaxSize().graphicsLayer { translationX = drag.value }, label = "mini", contentKey = { it.id },
            transitionSpec = {
                val from = if (dir >= 0) -1 else 1
                (androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.tween(240, easing = androidx.compose.animation.core.CubicBezierEasing(0.23f, 1f, 0.32f, 1f))) { w -> from * w / 3 } + fadeIn(androidx.compose.animation.core.tween(200)))
                    .togetherWith(androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(160)) { w -> -from * w / 4 } + fadeOut(androidx.compose.animation.core.tween(120)))
            }) { shown ->
            Row(Modifier.fillMaxSize().padding(start = 10.dp, end = 6.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Cover(shown.album.coverHash, 128, Modifier.size(42.dp).border(1.dp, Ink.Kakugan))
                Column(Modifier.weight(1f)) {
                    Text(shown.title, style = Type.title.copy(color = Ink.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (jam != null) "● ON AIR • JAM ${jam!!.code}" else shown.artist.name, style = if (jam != null) Type.tech.copy(color = Ink.Accent2) else Type.sub.copy(color = Ink.TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                KakuganIris(ui.playing, 44.dp) { app.hub.toggle() }
                IconBtn(Ico.Next, "Próxima", tint = Ink.Text, iconSize = 22.dp) { haptic(Haptic.Tick); dir = -1; app.hub.next() }
            }
        }
        // the zipper along the top edge (display only — the strip itself owns the swipe gestures)
        ZipperSeek({ progress }, app.hub.durationMs(), {}, Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 10.dp), height = 13.dp,
            showTimes = false, palette = Ink, interactive = false)
    }
}

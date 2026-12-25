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
import androidx.compose.ui.unit.em
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.unit.sp
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.data.label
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
    if (!Look.skinChosen) { SkinChooser(); return }
    CoverColour()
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
    // a search field under the player would bring its keyboard back over it
    val focus = androidx.compose.ui.platform.LocalFocusManager.current; val covered = nav.nowPlaying
    LaunchedEffect(covered) { if (covered) focus.clearFocus(true) }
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
        app.store.toast.tryEmit(tr("Preparando a música…", "Preparing the song…"))
        runCatching { app.api.listenUrl(v) }.onSuccess { app.hub.playContext(listOf(it), 0, both("Da internet", "From the internet")); nav.nowPlaying = true }
            .onFailure { app.store.toast.tryEmit(tr("Falhou: ${it.message}", "Failed: ${it.message}")) }
    }

    CompositionLocalProvider(LocalNav provides nav) {
      LGestureLayer {
        Box(Modifier.fillMaxSize().background(Rize.Void)) {
            AnimatedContent(nav.top, transitionSpec = { (fadeIn(RizeMotion.tween(220, 40)) + androidx.compose.animation.scaleIn(RizeMotion.sheet(), initialScale = 0.985f) + androidx.compose.animation.slideInVertically(RizeMotion.sheet()) { it / 48 }) togetherWith fadeOut(RizeMotion.tween(110)) }, label = "route") { r ->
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
            AnimatedVisibility(toast != null, Modifier.align(Alignment.BottomCenter).padding(bottom = if (land) 90.dp else 170.dp), enter = fadeIn(RizeMotion.tween(150)) + slideInVertically(RizeMotion.sheet()) { it / 2 }, exit = fadeOut(RizeMotion.tween(110))) {
                Row(Modifier.padding(horizontal = 16.dp).clip(Corner).background(Rize.Elevated).border(1.dp, Rize.BorderFocus, Corner).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Mark(Rize.Kakugan, 7.dp); Text(toast ?: "", style = Type.tech.copy(color = Rize.Text))
                }
            }
        }
      }
    }
}

@Composable
private fun TabBar(nav: Nav) {
    val haptic = rememberHaptic()
    val unread by Chat.unread.collectAsState()
    val active = when (nav.stack.first()) { Route.Home -> 0; Route.Search -> 1; is Route.Library -> 2; Route.Chats -> 3; Route.Station, Route.People, is Route.Blend -> 4; Route.Settings -> 5; else -> -1 }.let { if (nav.stack.size > 1 && nav.top is Route.Album) 2 else it }
    Row(Modifier.fillMaxWidth().height(60.dp).background(Ink.Void).drawBehind { drawLine(Ink.Rule, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }.padding(horizontal = 2.dp)) {
        listOf(Triple(tr("Início", "Home"), Ico.NavHome, Route.Home), Triple(tr("Buscar", "Search"), Ico.NavSearch, Route.Search), Triple(tr("Biblioteca", "Library"), Ico.NavLibrary, Route.Library()),
            Triple(tr("Conversa", "Chat"), Ico.NavChat, Route.Chats), Triple("Anteiku", Ico.NavCafe, Route.Station), Triple(tr("Ajustes", "Settings"), Ico.NavSettings, Route.Settings))
            .forEachIndexed { i, (label, icon, route) -> NavTab(label, icon, i == active, if (route == Route.Chats) unread else 0) { haptic(Haptic.Tick); nav.tab(route) } }
    }
}

/** One tab: line icon + short label (web: .tabbar); active = crimson icon, bone label, a 2 dp bar on top. */
@Composable
private fun RowScope.NavTab(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, on: Boolean, badge: Int = 0, onClick: () -> Unit) {
    val ic by androidx.compose.animation.animateColorAsState(if (on) Ink.Kakugan else Ink.TextMuted, androidx.compose.animation.core.tween(160), label = "tabic")
    var pressed by remember { mutableStateOf(false) }
    val sc by animateFloatAsState(if (pressed) 0.92f else 1f, androidx.compose.animation.core.tween(120), label = "tabsc")
    Box(Modifier.weight(1f).fillMaxHeight().pointerInput(Unit) { detectTapGestures(onPress = { pressed = true; tryAwaitRelease(); pressed = false }, onTap = { onClick() }) }
        .semantics(mergeDescendants = true) { role = androidx.compose.ui.semantics.Role.Tab; selected = on }, contentAlignment = Alignment.Center) {
        if (on) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth(0.4f).height(2.dp).background(Ink.Kakugan))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box {
                Icon(icon, null, Modifier.size(22.dp).graphicsLayer { scaleX = sc; scaleY = sc }, tint = ic)
                if (badge > 0) Box(Modifier.align(Alignment.TopEnd).offset(x = 9.dp, y = (-5).dp).size(16.dp).background(Ink.KakuganBtn), contentAlignment = Alignment.Center) {
                    Text(if (badge > 9) "9+" else "$badge", style = Type.tech.copy(fontSize = Type.small(12), letterSpacing = 0.sp, color = Ink.OnAccent))
                }
            }
            Text(label, style = Type.tech.copy(fontSize = Type.small(12), letterSpacing = 0.02.em, color = if (on) Ink.Text else Ink.TextMuted), maxLines = 1, softWrap = false)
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
                Cover(shown.album.coverHash, 128, Modifier.size(42.dp))
                Column(Modifier.weight(1f)) {
                    Text(shown.title, style = Type.title.copy(color = Ink.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (jam != null) tr("● No ar • Jam ${jam!!.code}", "● On air • Jam ${jam!!.code}") else shown.artist.label, style = if (jam != null) Type.tech.copy(color = Ink.Accent2) else Type.sub.copy(color = Ink.TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                PlayButton(ui.playing, 44.dp, palette = Ink) { app.hub.toggle() }
                IconBtn(Ico.Next, tr("Próxima", "Next"), tint = Ink.Text, iconSize = 22.dp) { haptic(Haptic.Tick); dir = -1; app.hub.next() }
            }
        }
        // the zipper along the top edge (display only — the strip itself owns the swipe gestures)
        ZipperSeek({ progress }, app.hub.durationMs(), {}, Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 10.dp), height = 13.dp,
            showTimes = false, palette = Ink, interactive = false)
    }
}

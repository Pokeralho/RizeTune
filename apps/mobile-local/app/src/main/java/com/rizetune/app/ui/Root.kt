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
import kotlinx.coroutines.launch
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
import com.rizetune.app.tr
import com.rizetune.app.data.label
import com.rizetune.app.App
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay

sealed interface Route {
    data object Home : Route
    data object Search : Route
    data class Library(val tab: String = "albums") : Route
    data object Station : Route
    data object Settings : Route
    data class Album(val id: Int) : Route
    data class Artist(val id: Int) : Route
    /** By name: somebody whose songs may not be on the phone. */
    data class WebArtist(val name: String) : Route
    data class WebAlbum(val id: Long, val title: String) : Route
    data class Playlist(val id: Int) : Route
    data object Gestures : Route
    data class Podcast(val url: String, val title: String) : Route
}

class Nav {
    val stack = mutableStateListOf<Route>(Route.Home)
    var nowPlaying by mutableStateOf(false)
    val top get() = stack.last()
    /** The screen on show and how deep it is: what its scroll position is remembered by. */
    val place get() = Place(top, stack.size)
    var move = Move.TAB; private set
    var side = 1; private set
    /** Drops what a screen remembered (scroll, chosen tab): a page opened again starts at its top. */
    var forget: (Place) -> Unit = {}
    fun go(r: Route) { nowPlaying = false; move = Move.OPEN; forget(Place(r, stack.size + 1)); stack.add(r) }
    fun tab(r: Route) {
        nowPlaying = false
        val to = tabOf(r); val from = tabOf(stack.first())
        move = if (to == from) Move.BACK else Move.TAB
        side = if (to >= from) 1 else -1
        stack.clear(); stack.add(r)
    }
    fun back(): Boolean = when { nowPlaying -> { nowPlaying = false; true }; stack.size > 1 -> { move = Move.BACK; stack.removeAt(stack.lastIndex); true }; else -> false }
}
data class Place(val route: Route, val depth: Int)
fun tabOf(r: Route) = when (r) { Route.Home -> 0; Route.Search -> 1; is Route.Library -> 2; Route.Station -> 3; Route.Settings -> 4; else -> -1 }
val LocalNav = staticCompositionLocalOf { Nav() }

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun Root() {
    val app = App.instance
    if (!Look.skinChosen) { SkinChooser(); return }
    CoverColour()
    if (!rememberAudioPermission()) { PermissionScreen(); return }
    val nav = remember { Nav() }
    val kept = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    nav.forget = { kept.removeState(it.toString()) }
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { app.store.toast.collect { toast = it; delay(2600); toast = null } }
    // back on the first page leaves the app: the video goes along, as with the home gesture
    val act = androidx.compose.ui.platform.LocalView.current.context as? android.app.Activity
    val floats = seat(nav) == Seat.MINI && VideoPrefs.pip && nav.stack.size == 1
    BackHandler(enabled = floats) { if (WatchState.canPip) openPip(act) else act?.moveTaskToBack(true) }
    BackHandler(enabled = nav.nowPlaying || nav.stack.size > 1) { nav.back() }
    val imeVisible = WindowInsets.isImeVisible
    // a search field under the player would bring its keyboard back over it
    val focus = androidx.compose.ui.platform.LocalFocusManager.current; val covered = nav.nowPlaying || WatchState.full
    LaunchedEffect(covered) { if (covered) focus.clearFocus(true) }
    UpdateDialog()
    // once, before the first look at the library: which folders hold music (WhatsApp audio, recordings… start unticked)
    var pickFolders by remember { mutableStateOf(app.api.folderRules == null) }
    if (pickFolders) FolderPicker(first = true) { pickFolders = false }

    CompositionLocalProvider(LocalNav provides nav) {
      GestureLayer(nav) {
        Box(Modifier.fillMaxSize().background(Rize.Void)) {
            AnimatedContent(nav.place, transitionSpec = { screenChange(nav.move, nav.side) }, label = "route") { place ->
                val r = place.route
                kept.SaveableStateProvider(place.toString()) { Box(Modifier.fillMaxSize().statusBarsPadding().displayCutoutPadding().padding(officialRoom(nav))) {
                    when (r) {
                        Route.Home -> HomeScreen()
                        Route.Search -> SearchScreen()
                        is Route.Library -> LibraryScreen(r.tab)
                        Route.Station -> StationScreen()
                        Route.Settings -> SettingsScreen()
                        is Route.Album -> AlbumScreen(r.id)
                        is Route.Artist -> ArtistScreen(r.id, null)
                        is Route.WebArtist -> ArtistScreen(null, r.name)
                        is Route.WebAlbum -> WebAlbumScreen(r.id, r.title)
                        is Route.Playlist -> PlaylistScreen(r.id)
                        Route.Gestures -> GesturesScreen()
                        is Route.Podcast -> PodcastScreen(r.url, r.title)
                    }
                } }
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
            val dock = if (imeVisible) 10.dp else (if (land) 92.dp else 138.dp) + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            MiniVideo(dock)
            AnimatedVisibility(nav.nowPlaying, enter = slideInVertically(RizeMotion.sheet()) { it }, exit = slideOutVertically(RizeMotion.sheet()) { it }) {
                NowPlayingScreen { nav.nowPlaying = false }
            }
            FullscreenVisualizer()
            FullscreenVideo()
            OfficialVideo(nav, if (imeVisible) WindowInsets.ime.asPaddingValues().calculateBottomPadding() else dock)
            ImportHost(nav)
            YtLoginHost()
            TutorialOverlay()
            val official = officialOn()   // nothing may cover the official player: messages go to the top
            AnimatedVisibility(toast != null, if (official) Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 4.dp) else Modifier.align(Alignment.BottomCenter).padding(bottom = if (land) 90.dp else 170.dp), enter = fadeIn(RizeMotion.tween(150)) + slideInVertically(RizeMotion.sheet()) { it / 2 }, exit = fadeOut(RizeMotion.tween(110))) {
                Row(Modifier.padding(horizontal = 16.dp).clip(Corner).background(Rize.Elevated).border(1.dp, Rize.BorderFocus, Corner).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Mark(Rize.Kakugan, 7.dp); Text(toast ?: "", style = Type.tech.copy(color = Rize.Text))
                }
            }
            PipVideo()
        }
      }
    }
}

@Composable
private fun TabBar(nav: Nav) {
    val haptic = rememberHaptic()
    val active = tabOf(nav.stack.first()).let { if (nav.stack.size > 1 && nav.top is Route.Album) 2 else it }
    val at by animateFloatAsState(active.toFloat(), RizeMotion.sheet(), label = "tab")   // the bar slides to the tab
    Row(Modifier.fillMaxWidth().height(60.dp).background(Ink.Void).drawBehind {
        drawLine(Ink.Rule, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx())
        val pad = 4.dp.toPx(); val w = (size.width - 2 * pad) / 5
        if (active >= 0) drawRect(Ink.Kakugan, Offset(pad + w * (at + 0.3f), 0f), androidx.compose.ui.geometry.Size(w * 0.4f, 2.dp.toPx()))
    }.padding(horizontal = 4.dp)) {
        listOf(Triple(tr("Início", "Home"), Ico.NavHome, Route.Home), Triple(tr("Buscar", "Search"), Ico.NavSearch, Route.Search), Triple(tr("Biblioteca", "Library"), Ico.NavLibrary, Route.Library()),
            Triple("Recap", Ico.NavRecap, Route.Station), Triple(tr("Ajustes", "Settings"), Ico.NavSettings, Route.Settings))
            .forEachIndexed { i, (label, icon, route) -> NavTab(label, icon, i == active) { haptic(Haptic.Tick); nav.tab(route) } }
    }
}

/** One tab: line icon + short label (web: .tabbar); active = crimson icon, bone label (the 2 dp bar on top is the TabBar's). */
@Composable
private fun RowScope.NavTab(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, on: Boolean, badge: Int = 0, onClick: () -> Unit) {
    val ic by androidx.compose.animation.animateColorAsState(if (on) Ink.Kakugan else Ink.TextMuted, androidx.compose.animation.core.tween(160), label = "tabic")
    var pressed by remember { mutableStateOf(false) }
    val sc by animateFloatAsState(if (pressed) 0.92f else 1f, androidx.compose.animation.core.tween(120), label = "tabsc")
    Box(Modifier.weight(1f).fillMaxHeight().pointerInput(Unit) { detectTapGestures(onPress = { pressed = true; tryAwaitRelease(); pressed = false }, onTap = { onClick() }) }
        .semantics(mergeDescendants = true) { role = androidx.compose.ui.semantics.Role.Tab; selected = on }, contentAlignment = Alignment.Center) {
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
    val nav = LocalNav.current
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
                var opened = false
                var upAt = down.uptimeMillis
                while (true) {
                    val ev = awaitPointerEvent()
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (ch.isConsumed) child = true // a button inside handled it
                    total += ch.positionChange()
                    upAt = ch.uptimeMillis
                    vt.addPosition(ch.uptimeMillis, ch.position)
                    if (kotlin.math.abs(total.x) > 8 * density && kotlin.math.abs(total.x) > kotlin.math.abs(total.y)) { pressed = false; scope.launch { drag.snapTo(rubber(total.x)) } }
                    // up: opens while the finger still moves, no need to let go
                    if (!child && total.y < -28 * density && -total.y > kotlin.math.abs(total.x)) { opened = true; ch.consume(); haptic(Haptic.Light); open(); break }
                    if (!ch.pressed) break
                }
                pressed = false
                val vx = vt.calculateVelocity().x / 1000f   // px per ms
                val flick = kotlin.math.abs(vx) > 0.5f * density && kotlin.math.abs(total.x) > 12 * density
                when {
                    opened -> Unit
                    child && total.getDistance() < 24 -> Unit
                    total.getDistance() < 24 && upAt - down.uptimeMillis > 450 -> { haptic(Haptic.Success); touched(Touch.MINI_HOLD, nav) }
                    total.x < -80 || (flick && vx < 0) -> { haptic(Haptic.Tick); dir = -1; touched(Touch.MINI_LEFT, nav) }
                    total.x > 80 || (flick && vx > 0) -> { haptic(Haptic.Tick); dir = 1; touched(Touch.MINI_RIGHT, nav) }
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
                Cover(shown.album.coverHash, 128, Modifier.size(42.dp), art = shown.localArt)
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

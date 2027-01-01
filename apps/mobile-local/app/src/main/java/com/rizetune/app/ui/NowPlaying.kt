package com.rizetune.app.ui

import androidx.compose.ui.zIndex
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.unit.em
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.rizetune.app.data.LYRICS_FILE
import com.rizetune.app.data.LYRICS_HEARD
import com.rizetune.app.data.LYRICS_VIDEO
import com.rizetune.app.Phrase
import com.rizetune.app.Lang
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.data.label
import com.rizetune.app.App
import com.rizetune.app.data.Lyrics
import com.rizetune.app.data.Track
import com.rizetune.app.playback.AbLoop
import com.rizetune.app.playback.Dsp
import com.rizetune.app.playback.SLEEP_END_OF_TRACK
import com.rizetune.app.playback.Shuffle
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** Two dominant cover colours, darkened so text keeps WCAG AA contrast. */
@Composable
fun rememberMood(hash: String?): Pair<Color, Color> {
    val ctx = LocalContext.current
    var mood by remember { mutableStateOf(Rize.Accent to Rize.Accent2) }
    LaunchedEffect(hash) {
        if (hash == null) { mood = Rize.Accent to Rize.Accent2; return@LaunchedEffect }
        val r = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(App.instance.api.coverUrl(hash, 128)).allowHardware(false).build())
        val bmp = (r as? SuccessResult)?.image?.toBitmap() ?: return@LaunchedEffect
        val p = Palette.from(bmp).maximumColorCount(12).generate()
        fun tame(rgb: Int?): Color? = rgb?.let {
            val hsl = FloatArray(3); androidx.core.graphics.ColorUtils.colorToHSL(it, hsl)
            hsl[1] = hsl[1].coerceIn(0.4f, 0.7f); hsl[2] = hsl[2].coerceIn(0.3f, 0.45f)
            Color(androidx.core.graphics.ColorUtils.HSLToColor(hsl))
        }
        val a = tame(p.vibrantSwatch?.rgb ?: p.dominantSwatch?.rgb) ?: Rize.Accent
        val b = tame(p.darkVibrantSwatch?.rgb ?: p.mutedSwatch?.rgb ?: p.dominantSwatch?.rgb) ?: Rize.Accent2
        mood = a to b
    }
    return mood
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(onClose: () -> Unit) {
    val app = App.instance
    val nav = LocalNav.current
    val ui by app.hub.ui.collectAsState()
    val jam by app.hub.jam.collectAsState()
    val drift by app.hub.drift.collectAsState()
    val likes by app.store.likes.collectAsState()
    val offlineEntries by app.offline.entries.collectAsState()
    val offlineProg by app.offline.progress.collectAsState()
    val t = ui.track ?: run { LaunchedEffect(Unit) { onClose() }; return }
    val haptic = rememberHaptic()
    DisposableEffect(Unit) { Rize.masked++; onDispose { Rize.masked-- } }   // Now Playing wears the mask: always the ink side
    var mode by rememberSaveable { mutableStateOf("cinema") }
    val watching by app.hub.watching.collectAsState()
    val official = officialOn()
    val shown = if (watching && t.watchable && !official) "video" else if (mode == "lyrics" && t.podcast) "cinema" else mode
    fun show(m: String) { if (m == "video") app.hub.watch(true) else { mode = m; if (watching) app.hub.watch(false) } }
    var showDsp by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showAb by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    val ab by app.hub.ab.collectAsState()
    val abMine = ab.trackId == t.id && jam == null   // a Jam keeps everyone at the same second: no loop
    var dragY by remember { mutableFloatStateOf(0f) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    // the cover follows the finger sideways: another song. The new one comes in from the side the queue moved to
    var coverX by remember { mutableFloatStateOf(0f) }
    var cameFrom by remember { mutableIntStateOf(ui.index) }
    LaunchedEffect(ui.index) { cameFrom = ui.index }
    val songChange: AnimatedContentTransitionScope<Track>.() -> ContentTransform = {
        val s = if (ui.index >= cameFrom) 1 else -1
        (slideInHorizontally(RizeMotion.sheet()) { s * it / 3 } + fadeIn(RizeMotion.tween(160))) togetherWith (slideOutHorizontally(RizeMotion.sheet()) { -s * it / 3 } + fadeOut(RizeMotion.tween(110)))
    }
    val (m1, m2) = rememberMood(t.album.coverHash)
    val c1 by animateColorAsState(m1, tween(700), label = "m1")
    val c2 by animateColorAsState(m2, tween(700), label = "m2")

    var peaks by remember(t.id) { mutableStateOf<FloatArray?>(null) }
    val lyrics = rememberLyrics(t)
    val streamed = t.id < 0   // a song from the internet: not in the library, so no like / playlist / album page

    // GPU-only ambient mesh; paused when not playing or with "Reduzir animações" (and Compose stops drawing in background)
    val still = !ui.playing || Look.reduceMotion
    val phase = if (still) 0.5f else rememberInfiniteTransition(label = "mesh").animateFloat(0f, 1f, infiniteRepeatable(tween(26000), RepeatMode.Reverse), label = "d1").value
    val land = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    val coverScale by animateFloatAsState(if (ui.playing) 1f else 0.9f, RizeMotion.vinyl(), label = "breath")

    val close by rememberUpdatedState(onClose)
    LaunchedEffect(PlayerAsk.what) {
        when (PlayerAsk.what ?: return@LaunchedEffect) { Act.QUEUE -> showQueue = true; Act.EQ -> showDsp = true; Act.ADD -> showAdd = true; Act.LYRICS -> show(if (shown == "lyrics") "cinema" else "lyrics"); else -> Unit }
        PlayerAsk.what = null
    }
    Box(Modifier.fillMaxSize().graphicsLayer { translationY = dragY.coerceAtLeast(0f) }.background(Rize.Void)
        // follows the finger down; a flick or a third of the way closes it, else it springs back. A flick up opens the queue
        .draggable(rememberDraggableState { dragY += it }, Orientation.Vertical, onDragStopped = { v ->
            val dp = density.density
            when {
                dragY > 0 && (v > 900 * dp || dragY > 170 * dp && v > -200 * dp) -> close()
                else -> { if (dragY < -40 * dp || v < -900 * dp) touched(Touch.PLAYER_UP, nav); animate(dragY.coerceAtLeast(0f), 0f, v.coerceAtLeast(0f), RizeMotion.vinyl()) { y, _ -> dragY = y } }
            }
        })) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width; val h = size.height
            drawRect(Rize.Void)
            if (Look.skin != "capa") drawRect(Brush.verticalGradient(listOf(c1.copy(alpha = 0.18f), Color.Transparent), endY = h * 0.7f))   // --dyn-1 at 18 %
        }
        Box(Modifier.fillMaxSize().screentone(alpha = 0.09f, fade = 0.85f))
        if (Look.skin.isEmpty()) VerticalKanji("喰種", Modifier.align(Alignment.CenterEnd).padding(end = 4.dp), size = 150.sp, alpha = 0.05f)
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                IconBtn(Ico.Down, tr("Fechar", "Close"), tint = Rize.Text) { onClose() }
                Spacer(Modifier.weight(1f))
                Row(Modifier.clip(Corner).background(Rize.Text.copy(alpha = 0.07f)).padding(3.dp)) {
                    val tabs = listOfNotNull("cinema" to tr("Capa", "Cover"), ("lyrics" to tr("Letra", "Lyrics")).takeUnless { t.podcast }, ("video" to tr("Vídeo", "Video")).takeIf { t.watchable && !official }, ("visual" to "Visual").takeUnless { official })
                    tabs.forEach { (k, l) ->
                        Text(l, style = Type.tech.copy(color = if (shown == k) Rize.OnAccent else Rize.TextSecondary), maxLines = 1,
                            modifier = Modifier.clip(Corner).background(if (shown == k) Rize.KakuganBtn else Color.Transparent).clickable { haptic(Haptic.Light); if (k == "visual") VisualState.open = true else show(k) }.padding(horizontal = if (tabs.size > 3) 9.dp else 12.dp, vertical = 6.dp))
                    }
                }
                Box { IconBtn(Ico.More, tr("Mais opções", "More options"), tint = Rize.Text) { showMenu = true }; TrackMenu(t, showMenu, { showMenu = false }) }
            }
            // where the music comes from: its own full-width line, so it never gets cut by the mode tabs
            if (ui.source.text.isNotBlank()) Row(Modifier.fillMaxWidth().zIndex(1f).padding(start = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Mark(Rize.Kakugan, 6.dp)
                Text(tr("Tocando de ${ui.source.text}", "Playing from ${ui.source.text}"), style = Type.tech.copy(color = Rize.TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val stage: @Composable (Modifier) -> Unit = { mod ->
                if (official) Column(mod, Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    OfficialSlot(Modifier.fillMaxWidth())
                    if (shown == "lyrics") Box(Modifier.weight(1f).fillMaxWidth()) { LyricsView(lyrics, ui.playing, c1, onFind = { showFind = true }) { app.hub.seekTo(it) } }
                    else Text(officialNote(), style = Type.sub, modifier = Modifier.weight(1f, fill = false), overflow = TextOverflow.Ellipsis)
                } else AnimatedContent(shown, mod, transitionSpec = { fadeIn(RizeMotion.tween(180)) togetherWith fadeOut(RizeMotion.tween(100)) }, contentAlignment = Alignment.Center, label = "stage") { on ->
                  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (on == "video") {
                        VideoStage(t, land)
                    } else if (on != "lyrics") {
                        Box((if (land) Modifier.fillMaxHeight(0.9f) else Modifier.fillMaxWidth(0.88f)).aspectRatio(1f)
                            .draggable(rememberDraggableState { coverX += it }, Orientation.Horizontal, onDragStopped = { v ->
                                val dp = density.density
                                if (coverX < -90 * dp || v < -700 * dp && coverX < 0) { haptic(Haptic.Tick); touched(Touch.COVER_LEFT, nav) }
                                else if (coverX > 90 * dp || v > 700 * dp && coverX > 0) { haptic(Haptic.Tick); touched(Touch.COVER_RIGHT, nav) }
                                animate(coverX, 0f, 0f, RizeMotion.vinyl()) { x, _ -> coverX = x }
                            }).graphicsLayer { translationX = coverX * 0.7f; alpha = 1f - (kotlin.math.abs(coverX) / size.width).coerceIn(0f, 0.5f) }
                            .scale(coverScale)
                            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { haptic(Haptic.Light); touched(Touch.COVER_TWICE, nav) }, onLongPress = { haptic(Haptic.Success); touched(Touch.COVER_HOLD, nav) }) }) {
                            AnimatedContent(t, contentKey = { it.id }, transitionSpec = songChange, label = "cover") { shown ->
                                Cover(shown.album.coverHash, 1024, Modifier.fillMaxSize().shadow(if (Look.skin == "capa") 0.dp else 18.dp, CornerLg), CornerLg, art = shown.localArt)
                            }
                        }
                    } else LyricsView(lyrics, ui.playing, c1, onFind = { showFind = true }) { app.hub.seekTo(it) }
                  }
                }
            }
            val controls: @Composable ColumnScope.() -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.clip(Corner).clickable { showDsp = true }) { TechBadge(t.techBadge + if (t.id in offlineEntries) tr(" • No celular", " • On phone") else "", t.audio.lossless || t.id in offlineEntries) }
                jam?.let { Text(tr("● No ar • ±${kotlin.math.abs(drift)} ms", "● On air • ±${kotlin.math.abs(drift)} ms"), style = Type.tech.copy(color = Rize.Accent2)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                Column(Modifier.weight(1f)) {
                    AnimatedContent(t, contentKey = { it.id }, transitionSpec = { fadeIn(RizeMotion.tween(180, 40)) togetherWith fadeOut(RizeMotion.tween(90)) }, label = "title") { s ->
                        val page = !s.podcast && com.rizetune.app.data.knownArtist(s.artist.name)   // a podcast has no artist page
                        Column {
                            Text(s.title, style = Type.display.copy(fontSize = Type.big(if (s.podcast) 26 else 36)), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (!page) s.artist.label else if (s.id < 0 || s.album.title == com.rizetune.app.data.NO_ALBUM.pt) "${s.artist.label} ›" else "${s.artist.label} › · ${s.album.label}", style = Type.sub.copy(fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = if (!page) Modifier else Modifier.clip(Corner).clickable { onClose(); nav.go(if (s.id > 0) Route.Artist(s.artist.id) else Route.WebArtist(s.artist.name)) }.padding(vertical = 5.dp))
                        }
                    }
                }
                if (streamed) StreamDownloadButton(t)
                run {
                    val liked = t.id in likes
                    IconBtn(if (liked) Ico.HeartFill else Ico.Heart, tr("Curtir", "Like"), tint = if (liked) Rize.Accent2 else Rize.Text) { app.toggleLike(t) }
                }
            }
            Waveseek(peaks, { (app.hub.positionMs().toFloat() / app.hub.durationMs().coerceAtLeast(1)).coerceIn(0f, 1f) }, app.hub.durationMs(), { app.hub.seekTo(it) },
                Modifier.padding(top = 14.dp), abA = ab.a.takeIf { abMine }, abB = ab.b.takeIf { abMine })
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                val shuffleTint = when (ui.shuffle) { Shuffle.OFF -> Rize.TextSecondary; Shuffle.REAL -> Rize.Accent; Shuffle.SMART -> Rize.Accent2 }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconBtn(Ico.Shuffle, "Shuffle", tint = shuffleTint, size = 46.dp, iconSize = 24.dp) {
                        app.hub.cycleShuffle(); haptic(if (app.hub.ui.value.shuffle == Shuffle.REAL) Haptic.Success else Haptic.Tick)
                        app.store.toast.tryEmit(when (app.hub.ui.value.shuffle) { Shuffle.OFF -> tr("Em ordem", "In order"); Shuffle.REAL -> tr("Aleatório · sem repetir", "Shuffle · no repeats"); Shuffle.SMART -> "Smart Shuffle" })
                    }
                    if (ui.shuffle != Shuffle.OFF) Mark(shuffleTint, 5.dp)
                }
                IconBtn(Ico.Prev, tr("Anterior", "Previous"), tint = Rize.Text, size = 52.dp, iconSize = 28.dp) { app.hub.prev() }
                PlayButton(ui.playing, 78.dp) { app.hub.toggle() }
                IconBtn(Ico.Next, tr("Próxima", "Next"), tint = Rize.Text, size = 52.dp, iconSize = 28.dp) { app.hub.next() }
                IconBtn(Ico.Queue, tr("Fila", "Queue"), tint = Rize.Text, size = 46.dp, iconSize = 24.dp) { showQueue = true }
            }
            val dspOn by app.hub.dsp.state.collectAsState() // collected: the EQ icon follows changes made in the DSP sheet
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                if (t.podcast) { if (t.watchable && !official) IconBtn(Ico.Video, tr("Vídeo", "Video"), tint = if (shown == "video") Rize.Accent else Rize.TextSecondary) { show(if (shown == "video") "cinema" else "video") } }
                else IconBtn(Ico.Lyrics, tr("Letra", "Lyrics"), tint = if (shown == "lyrics") Rize.Accent else Rize.TextSecondary) { show(if (shown == "lyrics") "cinema" else "lyrics") }
                // the official player's sound is not the app's to change or to look at
                if (!official) {
                IconBtn(Ico.Viz, "Visualizer", tint = Rize.TextSecondary) { haptic(Haptic.Light); VisualState.open = true }
                IconBtn(Ico.Eq, "DSP / EQ", tint = if (dspOn.enabled && dspOn.bands.any { it.levelDb != 0f }) Rize.Ok else Rize.TextSecondary) { showDsp = true }
                val abRange = ab.range.takeIf { abMine }
                IconBtn(Ico.AbLoop, abRange?.let { tr("Loop A-B ligado, ${AbLoop.clock(it.a)} a ${AbLoop.clock(it.b)}", "A-B loop on, ${AbLoop.clock(it.a)} to ${AbLoop.clock(it.b)}") } ?: tr("Loop A-B", "A-B loop"),
                    tint = when { abRange != null -> Rize.Kakugan; abMine && (ab.a != null || ab.b != null) -> Rize.Text; else -> Rize.TextSecondary }) { haptic(Haptic.Light); showAb = true }
                }
                IconBtn(Ico.Plus, tr("Adicionar à playlist", "Add to playlist"), tint = Rize.TextSecondary) { showAdd = true }
                GradeButton(t)
            }
            Text(when (ui.shuffle) { Shuffle.OFF -> tr("Em ordem", "In order"); Shuffle.REAL -> tr("Aleatório", "Shuffle"); Shuffle.SMART -> "Smart Shuffle" }, style = Type.tech.copy(color = Rize.TextMuted, fontSize = Type.small(12)),
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 6.dp))
            }
            if (land) Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                stage(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) { controls() }
            } else if (official) BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {   // on a short screen the controls scroll: the player may not get smaller
                val rest = (maxHeight - LEAST).coerceAtLeast(0.dp)
                Column(Modifier.fillMaxSize()) {
                    stage(Modifier.weight(1f).fillMaxWidth())
                    Column(Modifier.fillMaxWidth().heightIn(max = rest).verticalScroll(rememberScrollState())) { controls() }
                }
            } else {
                stage(Modifier.weight(1f).fillMaxWidth())
                controls()
            }
        }
    }
    if (showDsp) DspSheet { showDsp = false }
    if (showQueue) QueueSheet { showQueue = false }
    if (showAdd) PlaylistPicker(listOf(t)) { showAdd = false }
    if (showAb) AbSheet(t) { showAb = false }
    if (showFind) FindLyrics(t) { showFind = false }
}

/** A lyric look: colours of the sung / unsung text, glow, alignment, depth blur. */
private class LyricTheme(val key: String, val label: Phrase, val on: (Color) -> Color, val off: (Color) -> Color, val glow: (Color) -> Color?,
                         val center: Boolean = false, val blur: Boolean = true, val size: Int = 30, val weight: androidx.compose.ui.text.font.FontWeight? = null,
                         val italic: Boolean = false)
private val LYRIC_THEMES = listOf(
    LyricTheme("ouro", both("Acento", "Accent"), { Rize.Text }, { Rize.Text.copy(alpha = 0.42f) }, { Rize.Accent.copy(alpha = 0.45f) }),
    LyricTheme("capa", both("Cor da capa", "Cover color"), { if (Look.skin == "capa") Rize.Text else androidx.compose.ui.graphics.lerp(it, Rize.Text, 0.35f) }, { Rize.Text.copy(alpha = 0.38f) }, { it.copy(alpha = 0.6f) }),
    LyricTheme("karaoke", both("Karaokê", "Karaoke"), { Rize.Text }, { Rize.Text }, { null }, center = true, blur = false, size = 28,
        weight = androidx.compose.ui.text.font.FontWeight.Black),
    LyricTheme("kakugan", both("Kakugan"), { Rize.Kakugan }, { Rize.Text.copy(alpha = 0.4f) }, { Rize.Kakugan.copy(alpha = 0.7f) },
        weight = androidx.compose.ui.text.font.FontWeight.Black),
    LyricTheme("clean", both("Clean"), { Rize.Text }, { Rize.Text.copy(alpha = 0.3f) }, { null }, blur = false, size = 26),
)

/** SpiceLyrics-style: karaoke fill on the active verse, glow, depth blur by distance, faded edges,
 *  tap a verse to seek; manual scrolling pauses auto-follow for 4 s. A verse that wraps fills line by line, in reading order. */
@Composable
private fun LyricsView(lyrics: Lyrics?, playing: Boolean, mood: Color, onFind: () -> Unit, onSeek: (Long) -> Unit) {
    val app = App.instance
    val haptic = rememberHaptic()
    val state = rememberLazyListState()
    val prefs = remember { app.getSharedPreferences("settings", 0) }
    var themeKey by remember { mutableStateOf((prefs.getString("lyricTheme", "ouro") ?: "ouro").let { if (it == "jojo" || it == "neon") "kakugan" else it }) }   // retired looks ("jojo", "neon") map to Kakugan
    var picking by remember { mutableStateOf(false) }
    val th = LYRIC_THEMES.firstOrNull { it.key == themeKey } ?: LYRIC_THEMES[0]
    // the audio clock: read only where it is needed (the active line's index and its fill), so a frame tick redraws one
    // line instead of recomposing every visible one; ticks per frame only while a synced song plays
    val songId = app.hub.current()?.id
    val pos = remember { mutableLongStateOf(app.hub.lyricMs()) }
    val synced = lyrics?.synced == true
    LaunchedEffect(playing, synced) {
        if (!synced) return@LaunchedEffect
        if (playing) while (true) withFrameMillis { pos.longValue = app.hub.lyricMs() }
        else while (true) { pos.longValue = app.hub.lyricMs(); delay(200) }   // paused: a seek or a new correction still moves the highlight
    }
    // manual scrolling pauses auto-follow for 4 s
    var reading by remember { mutableStateOf(false) }
    var readStamp by remember { mutableIntStateOf(0) }
    LaunchedEffect(state) { state.interactionSource.interactions.collectLatest { if (it is DragInteraction.Start) { reading = true; readStamp++ } } }
    LaunchedEffect(readStamp) { if (reading) { delay(4000); reading = false } }
    if (lyrics == null || lyrics.lines.isEmpty()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Mark(Rize.Kakugan, 9.dp)
            Text(when (lyrics?.status) { "pending" -> tr("Procurando a letra…", "Looking for the lyrics…"); "video" -> tr("Procurando a letra no vídeo…", "Looking for the lyrics in the video…"); "off" -> tr("Busca de letras desligada (Ajustes)", "Lyrics search is off (Settings)"); "error" -> tr("Sem conexão para buscar a letra", "No connection to look for the lyrics"); else -> tr("Sem letra para esta música", "No lyrics for this song") }, style = Type.h2.copy(color = Rize.TextSecondary))
            if (lyrics != null && lyrics.status != "pending" && lyrics.status != "off") TextButton(onFind) { Text(tr("Procurar letra", "Find lyrics"), color = Rize.Accent) }
        }
        return
    }
    val lines = lyrics.lines
    // changes a few times per verse, not every frame
    val idx by remember(lyrics) { derivedStateOf { if (!lyrics.synced) -1 else lines.indexOfLast { it.t <= pos.longValue + 150 } } }
    val padTopPx = with(androidx.compose.ui.platform.LocalDensity.current) { 140.dp.toPx() }
    LaunchedEffect(idx) {
        if (idx >= 0 && !reading) {
            // land the active line's top at ~30% of the viewport whatever its height (the item already sits below the top padding)
            val h = state.layoutInfo.viewportSize.height
            state.animateScrollToItem(idx, scrollOffset = (padTopPx - h * 0.3f).toInt())
        }
    }
    val onC = th.on(mood); val offC = th.off(mood); val glowC = th.glow(mood)
    val align = if (th.center) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize()
            .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.14f to Color.Black, 0.78f to Color.Black, 1f to Color.Transparent),
                    blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
            },
        contentPadding = PaddingValues(top = 140.dp, bottom = 260.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        itemsIndexed(lines) { i, l ->
            val d = if (idx < 0) 0 else kotlin.math.abs(i - idx)
            val active = lyrics.synced && d == 0 && !reading
            val target = when { !lyrics.synced || reading -> 0.9f; d == 0 -> 1f; d == 1 -> 0.5f; d == 2 -> 0.32f; else -> 0.2f }
            val a by animateFloatAsState(target, RizeMotion.lyric(), label = "la")
            val s by animateFloatAsState(if (active && th.blur) 1.04f else 1f, RizeMotion.lyric(), label = "ls")
            val blur by animateFloatAsState(if (!th.blur || !lyrics.synced || reading || d == 0) 0f else (d.coerceAtMost(3) * 1.2f), RizeMotion.lyric(), label = "lb")
            val next = lines.getOrNull(i + 1)?.t ?: (l.t + 5000)
            val gap = l.text.isBlank() && next - l.t > 4000
            val style = Type.lyric.copy(fontSize = if (lyrics.synced) th.size.sp else 21.sp, lineHeight = if (lyrics.synced) (th.size + 8).sp else 30.sp, textAlign = align,
                fontWeight = th.weight ?: Type.lyric.fontWeight, fontStyle = if (th.italic) androidx.compose.ui.text.font.FontStyle.Italic else null,
                shadow = if (active && glowC != null) androidx.compose.ui.graphics.Shadow(glowC, blurRadius = 28f) else null)
            // word timings (Enhanced LRC): only the count of sung words is state, so the line recomposes once per word
            val sungWords = if (active && l.words != null) remember(l) { derivedStateOf { l.words.count { it.first <= pos.longValue + 60 } } }.value else 0
            val text = when {
                gap -> buildAnnotatedString { append("• • •") }
                active && l.words != null -> buildAnnotatedString {
                    l.words.forEachIndexed { k, (_, w) -> withStyle(SpanStyle(color = if (k < sungWords) onC else offC)) { append(w) }; if (k < l.words.size - 1) append(" ") }
                }
                else -> buildAnnotatedString { append(l.text.ifBlank { "♪" }) }
            }
            // line-level karaoke fill when the LRC has no word timings: capped so a verse before a long break still finishes in time
            // an instrumental break fills its "• • •" across the whole gap, so you can see the next verse coming
            val span = (if (gap) next - l.t - 400 else (next - l.t).coerceAtMost(maxOf(2500L, l.text.length * 160L))).coerceAtLeast(1)
            val fill = active && l.words == null
            val restColor = when { active && l.words != null -> Color.Unspecified; active -> offC; d == 0 && !lyrics.synced -> onC; else -> if (th.key == "karaoke") Rize.Text else onC }
            Column(Modifier.fillMaxWidth().padding(start = 2.dp, end = 28.dp) // room for the 1.04× active-line scale
                .graphicsLayer { alpha = a; scaleX = s; scaleY = s; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (th.center) 0.5f else 0f, 0.5f) }
                .then(if (blur > 0.05f) Modifier.blur(blur.dp) else Modifier)
                .clickable(enabled = lyrics.synced) { haptic(Haptic.Tick); reading = false; if (LyricTime.tapping) { LyricTime.tap(songId, l.t, app.hub.lyricMs()); return@clickable }; pos.longValue = l.t; onSeek((l.t - LyricTime.times.shift(songId)).coerceAtLeast(0)) }) {
                Box(Modifier.fillMaxWidth()) {
                    if (!fill) Text(text, style = style.copy(color = restColor), modifier = Modifier.fillMaxWidth())
                    else {
                        var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
                        Text(text, style = style.copy(color = offC, shadow = null), modifier = Modifier.fillMaxWidth(), onTextLayout = { layout = it })
                        Text(text, style = style.copy(color = onC), modifier = Modifier.fillMaxWidth().drawWithContent {
                            val lay = layout ?: return@drawWithContent
                            // the clock is read here, in the draw phase: each frame redraws this line only
                            val sweep = ((pos.longValue - l.t).toFloat() / span).coerceIn(0f, 1f)
                            // walk the visual lines in reading order: earlier lines full, the current one up to the sung width
                            var rem = (0 until lay.lineCount).sumOf { (lay.getLineRight(it) - lay.getLineLeft(it)).toDouble() }.toFloat() * sweep
                            val clip = androidx.compose.ui.graphics.Path()
                            for (li in 0 until lay.lineCount) {
                                if (rem <= 0f) break
                                val left = lay.getLineLeft(li); val w = lay.getLineRight(li) - left
                                val take = minOf(w, rem)
                                clip.addRect(androidx.compose.ui.geometry.Rect(left - 2f, lay.getLineTop(li) - 6f, left + take, lay.getLineBottom(li) + 6f))
                                rem -= w
                            }
                            clipPath(clip) { this@drawWithContent.drawContent() }
                        })
                    }
                }
                // translation (a second line with the same stamp): smaller and dimmer, never filled
                l.translation?.let { tr ->
                    Text(tr, style = style.copy(color = (if (th.key == "karaoke") Rize.Text else onC).copy(alpha = 0.6f), shadow = null,
                        fontSize = (style.fontSize.value * 0.58f).sp, lineHeight = (style.fontSize.value * 0.58f + 6).sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
        }
        lyrics.source?.let { src -> item { Text(when (src) {
            LYRICS_FILE -> tr("Letra: arquivo", "Lyrics: file"); LYRICS_VIDEO -> tr("Letra: legenda do vídeo", "Lyrics: video captions")
            LYRICS_HEARD -> tr("Letra ouvida automaticamente do vídeo: pode ter palavras erradas.", "Lyrics heard automatically from the video: some words may be wrong.")
            else -> tr("Letra: $src", "Lyrics: $src") }, style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.padding(top = 20.dp)) } }
        item { Text(tr("Letra errada? Procurar outra", "Wrong lyrics? Find others"), style = Type.title.copy(color = Rize.TextSecondary), modifier = Modifier.clip(Corner).clickable(onClick = onFind).padding(vertical = 12.dp, horizontal = 2.dp)) }
    }
    // back to the live verse after reading around
    androidx.compose.animation.AnimatedVisibility(reading && lyrics.synced, Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
        enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)) + androidx.compose.animation.scaleIn(androidx.compose.animation.core.tween(200, easing = androidx.compose.animation.core.CubicBezierEasing(0.23f, 1f, 0.32f, 1f)), initialScale = 0.92f),
        exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120))) {
        val scope = rememberCoroutineScope()
        Row(Modifier.clip(Corner).background(Rize.Elevated.copy(alpha = 0.92f)).border(1.dp, Rize.Accent.copy(alpha = 0.35f), Corner)
            .clickable { haptic(Haptic.Tick); reading = false; scope.launch { if (idx >= 0) state.animateScrollToItem(idx, (padTopPx - state.layoutInfo.viewportSize.height * 0.3f).toInt()) } }
            .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Mark(Rize.Kakugan, 7.dp); Text(tr("Ao vivo", "Live"), style = Type.tech.copy(color = Rize.Text))
        }
    }
    // theme picker: grows out of its button
    Row(Modifier.align(Alignment.TopEnd).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    if (lyrics.synced) LyricTimeChip(songId)
    Column(horizontalAlignment = Alignment.End) {
        val bg by androidx.compose.animation.animateColorAsState(if (picking) Rize.Accent else Rize.Text.copy(alpha = 0.1f), androidx.compose.animation.core.tween(160), label = "aa")
        Text("Aa", style = Type.title.copy(color = if (picking) Rize.OnAccent else Rize.Text),
            modifier = Modifier.clip(Corner).background(bg).clickable { haptic(Haptic.Light); picking = !picking }.padding(horizontal = 12.dp, vertical = 6.dp))
        androidx.compose.animation.AnimatedVisibility(picking,
            enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(160)) + androidx.compose.animation.scaleIn(androidx.compose.animation.core.tween(200, easing = androidx.compose.animation.core.CubicBezierEasing(0.23f, 1f, 0.32f, 1f)), initialScale = 0.94f, transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 0f)),
            exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(110)) + androidx.compose.animation.scaleOut(androidx.compose.animation.core.tween(110), targetScale = 0.96f, transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 0f))) {
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 8.dp).clip(Corner).background(Rize.Elevated.copy(alpha = 0.95f)).border(1.dp, Rize.Border, Corner).padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LYRIC_THEMES.forEach { t -> MChip(t.label.text, t.key == themeKey) { haptic(Haptic.Tick); themeKey = t.key; prefs.edit().putString("lyricTheme", t.key).apply() } }
            }
        }
    }
    }
    }
}

/** The song's lyrics, asked again when the user picks others. */
@Composable
internal fun rememberLyrics(t: Track): Lyrics? {
    val app = App.instance
    var lyrics by remember(t.id) { mutableStateOf<Lyrics?>(Lyrics(false, emptyList(), "pending")) }
    val picked by app.api.lyricsPicked.collectAsState()
    LaunchedEffect(t.id, picked) {
        lyrics = com.rizetune.app.data.catching { app.api.lyrics(t) }.getOrElse { Lyrics(false, emptyList(), "error") }
    }
    return lyrics
}

/** Pick the lyrics by hand: the search words are the user's, the choice stays with the song. */
@Composable
private fun FindLyrics(t: Track, onDone: () -> Unit) {
    val app = App.instance
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()
    var q by remember { mutableStateOf(com.rizetune.app.data.searchWords(t.title, t.artist.name.takeUnless { it == com.rizetune.app.data.NO_ARTIST.pt })) }
    var turn by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    var said by remember { mutableStateOf<String?>(null) }
    var found by remember { mutableStateOf<List<com.rizetune.app.data.LyricChoice>>(emptyList()) }
    LaunchedEffect(turn) {
        busy = true; said = null
        com.rizetune.app.data.catching { app.api.searchLyrics(t, q.trim()) }
            .onSuccess { found = it; if (it.isEmpty()) said = tr("Nada encontrado. Tente só o nome da música.", "Nothing found. Try just the song name.") }
            .onFailure { found = emptyList(); said = it.message }
        busy = false
    }
    AlertDialog(onDismissRequest = onDone, containerColor = Rize.Elevated, title = { Text(tr("Procurar letra", "Find lyrics"), style = Type.h2) }, text = {
        Column(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(q, { q = it }, label = { Text(tr("Artista e música", "Artist and song")) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { if (q.isNotBlank()) turn++ }))
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Rize.Kakugan, trackColor = Rize.Border)
            said?.let { Text(it, style = Type.sub) }
            LazyColumn(Modifier.weight(1f, fill = false)) {
                itemsIndexed(found) { _, c ->
                    Column(Modifier.fillMaxWidth().clip(Corner).clickable { haptic(Haptic.Tick); scope.launch { app.api.pickLyrics(t, c.text); onDone() } }.padding(vertical = 10.dp, horizontal = 6.dp)) {
                        Text(c.title, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(c.artist, style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${fmt((c.secs * 1000).toLong())} · ${if (c.synced) tr("no tempo da música", "timed") else tr("só o texto", "text only")}", style = Type.tech.copy(color = if (c.synced) Rize.Kakugan else Rize.TextMuted))
                    }
                }
            }
        }
    }, confirmButton = { TextButton({ turn++ }, enabled = !busy && q.isNotBlank()) { Text(tr("Buscar", "Search"), color = Rize.Accent) } },
        dismissButton = { TextButton(onDone) { Text(tr("Fechar", "Close"), color = Rize.TextSecondary) } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DspSheet(onDismiss: () -> Unit) {
    val dsp = App.instance.hub.dsp
    val s by dsp.state.collectAsState()
    val pace by App.instance.hub.pace.collectAsState()
    val haptic = rememberHaptic()
    ModalBottomSheet(onDismiss, containerColor = Rize.Surface, dragHandle = { SheetGrip() }) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 30.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("DSP · EQ", style = Type.display.copy(fontSize = Type.big(30)))
                    Text(plural(s.bands.size, tr("banda", "band"), tr("bandas", "bands")) + if (s.enabled) tr(" · ligado", " · on") else tr(" · desligado", " · off"), style = Type.tech.copy(color = if (s.enabled) Rize.Kakugan else Rize.TextMuted))
                }
                InkSwitch(s.enabled, { dsp.update(enabled = it) })
            }
            if (!s.available) Text(tr("Equalizador do sistema indisponível neste aparelho.", "The system equalizer is not available on this device."), style = Type.sub.copy(color = Rize.Error))
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(Dsp.PRESETS.keys.toList().size) { i -> val k = Dsp.PRESETS.keys.toList()[i]; MChip(k, s.preset == k) { dsp.applyPreset(k) } }
            }
            s.bands.forEachIndexed { i, b ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (b.centerHz >= 1000) "${b.centerHz / 1000}K" else "${b.centerHz}", style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.width(58.dp))
                    InkSlider(b.levelDb, { v ->
                        // snap to 0 dB near the centre, with a detent
                        val snapped = if (kotlin.math.abs(v) < 0.4f) 0f else v
                        if ((snapped == 0f) != (b.levelDb == 0f)) haptic(Haptic.Detent); dsp.setBand(i, snapped) },
                        valueRange = s.rangeDb.first.coerceAtLeast(-12f)..s.rangeDb.second.coerceAtMost(12f), modifier = Modifier.weight(1f), centered = true)
                    Text("%+.1f".format(Lang.locale, b.levelDb), style = Type.tech.copy(color = if (b.levelDb != 0f) Rize.Text else Rize.TextMuted, fontSize = Type.small(13)), modifier = Modifier.width(64.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.End)
                }
            }
            LabeledSlider("Preamp", s.preampDb, -12f..6f, "%+.1f dB") { dsp.update(preampDb = it) }
            LabeledSlider(tr("Velocidade", "Speed"), pace, 0.5f..2f, "%.2f×") { App.instance.hub.setPace(it) }
            LabeledSlider(tr("TOM", "PITCH"), s.pitch, 0.5f..2f, "%.2f×") { dsp.update(pitch = it) }
            ToggleRow("ReplayGain (EBU R128)", s.replayGain) { dsp.update(replayGain = it) }
            ToggleRow(tr("Pular silêncio (Skip Silence)", "Skip silence"), s.skipSilence) { dsp.update(skipSilence = it) }
            SleepRow()
        }
    }
}

/** Loop A-B (the web's loop menu + typed-times dialog in one sheet): mark A / B at the playhead, type the times, take it off. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AbSheet(t: Track, onDismiss: () -> Unit) {
    val app = App.instance
    val ab by app.hub.ab.collectAsState()
    val jam by app.hub.jam.collectAsState()
    val mine = ab.trackId == t.id
    val dur = app.hub.durationMs()
    var now by remember { mutableLongStateOf(app.hub.positionMs()) }
    LaunchedEffect(Unit) { while (true) { now = app.hub.positionMs(); delay(250) } }
    var fa by remember { mutableStateOf("") }
    var fb by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<Pair<Char, String>?>(null) }
    // the fields follow the marks (tapping "Marcar A" fills A)
    LaunchedEffect(mine, ab.a) { fa = ab.a?.takeIf { mine }?.let { AbLoop.clock(it, true) } ?: fa; err = null }
    LaunchedEffect(mine, ab.b) { fb = ab.b?.takeIf { mine }?.let { AbLoop.clock(it, true) } ?: fb; err = null }
    val range = ab.range.takeIf { mine }
    ModalBottomSheet(onDismiss, containerColor = Rize.Surface, dragHandle = { SheetGrip() }) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 30.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text(tr("Loop A-B", "A-B loop"), style = Type.display.copy(fontSize = Type.big(30)))
                Text(when {
                    jam != null -> tr("Desligado durante o Jam", "Off during the Jam")
                    range != null -> tr("Repetindo ${AbLoop.clock(range.a)} a ${AbLoop.clock(range.b)}", "Repeating ${AbLoop.clock(range.a)} to ${AbLoop.clock(range.b)}")
                    mine && ab.a != null -> tr("Início em ${AbLoop.clock(ab.a!!)} · falta o fim (B)", "Start at ${AbLoop.clock(ab.a!!)} · end (B) not set")
                    mine && ab.b != null -> tr("Fim em ${AbLoop.clock(ab.b!!)} · falta o início (A)", "End at ${AbLoop.clock(ab.b!!)} · start (A) not set")
                    else -> tr("Repetir um trecho", "Repeat a section")
                }, style = Type.tech.copy(color = if (range != null && jam == null) Rize.Kakugan else Rize.TextMuted))
            }
            Text("${t.title} · ${AbLoop.clock(dur)}", style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton(tr("Marcar A · ${AbLoop.clock(now)}", "Set A · ${AbLoop.clock(now)}"), Modifier.weight(1f), color = Rize.Text) { app.hub.abMark('a') }
                GhostButton(tr("Marcar B · ${AbLoop.clock(now)}", "Set B · ${AbLoop.clock(now)}"), Modifier.weight(1f), color = Rize.Text) { app.hub.abMark('b') }
            }
            Text(tr("Ou digite os tempos (m:ss)", "Or type the times (m:ss)"), style = Type.tech.copy(color = Rize.TextMuted))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AbField(tr("Início (A)", "Start (A)"), fa, "1:20", err?.first == 'a', Modifier.weight(1f)) { fa = it; err = null }
                AbField(tr("Fim (B)", "End (B)"), fb, "1:40", err?.first == 'b', Modifier.weight(1f)) { fb = it; err = null }
            }
            err?.let { Text(it.second, style = Type.sub.copy(color = Rize.Error)) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (mine && (ab.a != null || ab.b != null)) GhostButton(tr("Tirar loop", "Remove loop")) { app.hub.abClear(); onDismiss() }
                Spacer(Modifier.weight(1f))
                AccentButton(tr("Repetir trecho", "Repeat section")) {
                    when (val c = app.hub.abSet(AbLoop.parseClock(fa), AbLoop.parseClock(fb))) {
                        is AbLoop.Check.Ok -> onDismiss()
                        is AbLoop.Check.Bad -> err = c.field to c.message
                    }
                }
            }
        }
    }
}

@Composable
private fun AbField(label: String, value: String, hint: String, bad: Boolean, modifier: Modifier, onChange: (String) -> Unit) =
    OutlinedTextField(value, { v -> onChange(v.filter { it.isDigit() || it == ':' || it == '.' || it == ',' }.take(10)) }, modifier = modifier,
        label = { Text(label, style = Type.tech) }, placeholder = { Text(hint, style = Type.tech.copy(color = Rize.TextMuted)) },
        singleLine = true, isError = bad, shape = Corner, textStyle = Type.title.copy(fontFeatureSettings = "tnum"),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Ascii),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Rize.BorderFocus, unfocusedBorderColor = Rize.Border, focusedContainerColor = Rize.Surface, unfocusedContainerColor = Rize.Surface,
            errorBorderColor = Rize.Error, errorContainerColor = Rize.Surface))

private val SLEEP_OPTIONS get() = listOf("Off" to 0, "15 min" to 15, "30 min" to 30, "45 min" to 45, "1 h" to 60, tr("1h30", "1 h 30") to 90, tr("Fim da faixa", "End of song") to SLEEP_END_OF_TRACK)

/** Sleep timer (same options as the web DSP panel); the countdown itself runs in PlayerHub. */
@Composable
private fun SleepRow() {
    val app = App.instance
    val sl by app.hub.sleep.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(sl.endsAt) { while (sl.endsAt > 0) { now = System.currentTimeMillis(); delay(1000) } }
    val left = if (sl.endsAt > 0) ((sl.endsAt - now + 59_999) / 60_000).coerceAtLeast(0) else 0
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Timer", style = Type.tech, modifier = Modifier.weight(1f))
            Text(if (sl.endOfTrack) tr("Fim da faixa", "End of song") else if (sl.endsAt > 0) "$left min" else tr("Desligado", "Off"),
                style = Type.tech.copy(color = if (sl.endOfTrack || sl.endsAt > 0) Rize.Ok else Rize.TextSecondary))
        }
        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(SLEEP_OPTIONS.size) { i ->
                val (label, v) = SLEEP_OPTIONS[i]
                val on = if (v == SLEEP_END_OF_TRACK) sl.endOfTrack else v == 0 && !sl.endOfTrack && sl.endsAt == 0L
                MChip(label, on) {
                    app.hub.setSleep(v)
                    app.store.toast.tryEmit(when (v) { 0 -> tr("Timer desligado", "Timer off"); SLEEP_END_OF_TRACK -> tr("Para no fim desta faixa", "Stops at the end of this song"); else -> tr("A música para em $label", "Music stops in $label") })
                }
            }
        }
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, fmt: String, onChange: (Float) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.width(58.dp))
        InkSlider(value, onChange, Modifier.weight(1f), valueRange = range)
        Text(fmt.format(Lang.locale, value), style = Type.tech.copy(color = Rize.Text, fontSize = Type.small(13)), modifier = Modifier.width(64.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }

@Composable
private fun ToggleRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(label, style = Type.body, modifier = Modifier.weight(1f))
    InkSwitch(on, onChange)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheet(onDismiss: () -> Unit) {
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    ModalBottomSheet(onDismiss, containerColor = Rize.Surface) {
        Text(tr("Próximas", "Up next"), style = Type.display.copy(fontSize = Type.big(30)), modifier = Modifier.padding(horizontal = 20.dp))
        Text(plural((ui.queue.size - ui.index).coerceAtLeast(0), tr("faixa", "song"), tr("faixas", "songs")) + tr(" na fila", " in queue"), style = Type.tech, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        LazyColumn(Modifier.fillMaxHeight(0.7f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            itemsIndexed(ui.queue.drop(ui.index.coerceAtLeast(0))) { k, t ->
                val i = ui.index.coerceAtLeast(0) + k
                Row(Modifier.fillMaxWidth().background(if (k == 0) Rize.Elevated else Color.Transparent).drawLedgerRule()
                    .drawBehind { if (k == 0) drawRect(Rize.Kakugan, Offset.Zero, androidx.compose.ui.geometry.Size(2.dp.toPx(), size.height)) }
                    .clickable { app.hub.jumpTo(i) }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LedgerNo(k + 1, k == 0)
                    Cover(t.album.coverHash, 128, Modifier.size(42.dp), art = t.localArt)
                    Column(Modifier.weight(1f)) { Text(t.title, style = Type.title.copy(color = if (k == 0) Rize.Accent else Rize.Text), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(t.artist.label, style = Type.sub, maxLines = 1) }
                    OfflineMark(t.id)
                    if (k > 0) IconBtn(Ico.Close, tr("Remover", "Remove"), size = 32.dp, iconSize = 16.dp) { app.hub.removeAt(i) }
                }
            }
        }
    }
}

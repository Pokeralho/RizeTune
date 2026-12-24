package com.rizetune.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.rizetune.app.Lang
import com.rizetune.app.Phrase
import com.rizetune.app.tr
import com.rizetune.app.data.label
import com.rizetune.app.App
import com.rizetune.app.data.Track
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay

// The parts of the layout that belong to one style (web: skins.css, js/skins.js): the chooser, Kakugan's poster,
// Sintonia's dial and Capa's covers. Palettes and type are in ui/theme/Skins.kt.

// ---------------------------------------------------------------- choosing a style
/** First opening: pick a style before anything else. Each touch dresses the whole screen, so the choice is what you see. */
@Composable
fun SkinChooser() = Column(Modifier.fillMaxSize().background(Rize.Void).statusBarsPadding().navigationBarsPadding().displayCutoutPadding()) {
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LangChoice(Modifier.padding(bottom = 12.dp))
        Text(tr("Escolha a cara do seu RizeTune", "Choose the look of your RizeTune"), style = Type.display.copy(fontSize = Type.big(38)), modifier = Modifier.semantics { heading() })
        Text(tr("Toque para experimentar. Dá para trocar quando quiser em Ajustes.", "Tap to try it on. You can change it anytime in Settings."), style = Type.body.copy(color = Rize.TextSecondary))
        SkinCards(Modifier.padding(top = 10.dp))
        if (Look.skin == "capa") ToneChoice()
    }
    AccentButton(tr("Usar ${Look.spec.name}", "Use ${Look.spec.name}"), Modifier.padding(horizontal = 20.dp, vertical = 14.dp).fillMaxWidth()) { Look.confirmSkin() }
}

/** Capa: light, dark or as the phone. */
@Composable
fun ToneChoice() = FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    for ((k, n) in Look.TONES) MChip(n, Look.tone == k) { Look.pickTone(k) }
}

/** The app's language, each one written in itself: on the first screens and in Ajustes → Aparência. */
@Composable
fun LangChoice(modifier: Modifier = Modifier) {
    val haptic = rememberHaptic()
    Row(modifier.widthIn(max = 480.dp).fillMaxWidth().height(IntrinsicSize.Min).clip(Corner).background(Rize.Surface).border(1.dp, Rize.Border, Corner).selectableGroup()) {
        Lang.ALL.forEach { (code, name) ->
            val on = Lang.code == code
            Box(Modifier.weight(1f).heightIn(min = 48.dp).fillMaxHeight().clip(Corner).then(if (on) Modifier.background(Rize.KakuganDeep).border(1.5.dp, Rize.Kakugan, Corner) else Modifier)
                .selectable(on, role = Role.RadioButton) { haptic(Haptic.Tick); Lang.pick(code) }.padding(horizontal = 8.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                Text(name, style = Type.tech.copy(color = if (on) Rize.Text else Rize.TextSecondary), textAlign = TextAlign.Center)
            }
        }
    }
}

/** The four styles as small stills, each in its own colours and typeface. */
@Composable
fun SkinCards(modifier: Modifier = Modifier) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val cols = if (maxWidth >= 640.dp) 4 else 2
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SKINS.chunked(cols).forEach { row ->
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) { row.forEach { SkinCard(it, Modifier.weight(1f).fillMaxHeight()) } }
        }
    }
}

@Composable
private fun SkinCard(k: Skin, modifier: Modifier) {
    val on = Look.skin == k.key
    val haptic = rememberHaptic()
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sc by animateFloatAsState(if (pressed) 0.98f else 1f, RizeMotion.tween(120), label = "card")
    Column(modifier.graphicsLayer { scaleX = sc; scaleY = sc }.clip(CornerLg).background(Rize.Void).border(if (on) 2.dp else 1.dp, if (on) Rize.Kakugan else Rize.Border, CornerLg)
        .selectable(on, src, null, role = Role.RadioButton) { haptic(Haptic.Tick); Look.pickSkin(k.key) }.padding(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SkinStill(k.key, Modifier.fillMaxWidth().aspectRatio(1.6f).clip(Corner).clearAndSetSemantics { })
        Column(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(k.name, style = Type.h2.copy(fontSize = Type.big(20)))
            Text(k.about, style = Type.sub)
        }
    }
}

@Composable
private fun SkinStill(key: String, modifier: Modifier) = BoxWithConstraints(modifier) {
    val w = maxWidth; val h = maxHeight
    val ink = Color(0xFF0B0A0A)
    @Composable fun word(text: String, size: Float, color: Color, m: Modifier = Modifier, leading: Float = 1f) = with(LocalDensity.current) {
        val k = skinOf(key)
        // sized by the card, not by the text size setting
        Text(text, m, style = TextStyle(fontFamily = k.display, fontWeight = k.heavy, fontSize = (w * size).toSp(), lineHeight = leading.em, letterSpacing = k.tracking.em, color = color), softWrap = false)
    }
    @Composable fun tile(x: Float, y: Float, tw: Float, th: Float, color: Color, r: Dp = 0.dp) =
        Box(Modifier.offset(w * x, h * y).size(w * tw, h * th).clip(RoundedCornerShape(r)).background(color))
    when (key) {
        "" -> {
            Box(Modifier.fillMaxSize().background(ink))
            word(tr("Início", "Home"), 0.15f, Bone, Modifier.offset(w * 0.08f, h * 0.08f))
            tile(0.08f, 0.41f, 0.2f, 0.28f, Color(0xFF5C0915), 4.dp); tile(0.32f, 0.41f, 0.2f, 0.28f, Color(0xFF3D3733), 4.dp); tile(0.56f, 0.41f, 0.2f, 0.28f, Color(0xFF7A4A35), 4.dp)
            tile(0f, 0.79f, 1f, 0.21f, Color(0xFF161313))
            Box(Modifier.offset(w * 0.455f, h * 0.825f).size(w * 0.09f).background(Color(0xFFE0142F), CircleShape))
        }
        "kakugan" -> {
            Box(Modifier.fillMaxSize().background(ink))
            word("Kaku-\ngan", 0.21f, Bone, Modifier.offset(w * 0.07f, h * 0.06f), 0.8f)
            EyeBars(Modifier.offset(w * 0.07f, h * 0.7f).size(w * 0.86f, h * 0.24f), n = 25, progress = { 0.42f }, on = Color(0xFFE0142F), off = Color(0xFF4A3F42))
        }
        "sintonia" -> {
            Box(Modifier.fillMaxSize().background(SINTONIA.page))
            Box(Modifier.offset(w * 0.06f, h * 0.09f).size(w * 0.88f, h * 0.5f).clip(RoundedCornerShape(6.dp)).glass(0.38f)) {
                Canvas(Modifier.fillMaxSize()) {
                    for (i in 0..12) drawRect(GLASS_INK, Offset(size.width * (0.06f + i * 0.073f), size.height * 0.64f), Size(1.dp.toPx(), size.height * 0.24f))
                    drawRect(NEEDLE, Offset(size.width * 0.4f, size.height * 0.3f), Size(3.dp.toPx(), size.height * 0.62f))
                }
            }
            word("Jazz", 0.13f, GLASS_INK, Modifier.offset(w * 0.12f, h * 0.12f))
            listOf(Color(0xFF2C5A54), Color(0xFFA9CF9A), SINTONIA.sheet2, Color(0xFF5D9A86)).forEachIndexed { i, c -> tile(0.06f + i * 0.23f, 0.67f, 0.19f, 0.24f, c, 4.dp) }
        }
        else -> {
            Box(Modifier.fillMaxSize().background(Color.White))
            tile(0f, 0f, 0.42f, 1f, NO_COVER.bg)
            tile(0.06f, 0.14f, 0.3f, 0.48f, Color(0xFFFFB52E))
            word("Capa", 0.105f, Color.White, Modifier.offset(w * 0.055f, h * 0.72f))
            tile(0.47f, 0.12f, 0.28f, 0.76f, Color(0xFFD9D4CB)); tile(0.77f, 0.12f, 0.17f, 0.37f, Color(0xFF0D0D0F)); tile(0.77f, 0.52f, 0.17f, 0.36f, Color(0xFFE4501A))
        }
    }
}

// ---------------------------------------------------------------- Capa: the app wears the cover that plays
/** Keeps [Rize.cover] on the main colour of the current cover while the Capa style is on. */
@Composable
fun CoverColour() {
    if (Look.skin != "capa") return
    val ui by App.instance.hub.ui.collectAsState()
    val t = ui.track
    val ctx = LocalContext.current
    val art = t?.let { it.localArt ?: it.album.coverHash?.let { h -> App.instance.api.coverUrl(h, 128) } }
    LaunchedEffect(art) {
        if (art == null) { Rize.cover = NO_COVER; return@LaunchedEffect }
        val r = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(art).allowHardware(false).size(128).build())
        val bmp = (r as? SuccessResult)?.image?.toBitmap() ?: run { Rize.cover = NO_COVER; return@LaunchedEffect }
        // the colour that fills most of the cover, preferring a vivid one over a grey of similar size
        val hsl = Palette.from(bmp).maximumColorCount(16).clearFilters().generate().swatches.maxByOrNull { it.population * (0.25f + it.hsl[1]) }?.hsl
        Rize.cover = if (hsl == null) NO_COVER else coverPaint(hsl[0] / 360f, hsl[1], hsl[2])
    }
}

/** Capa's opening: one large cover and two beside it; a tap plays the shelf from that song. */
@Composable
fun CoverWall(tracks: List<Track>, onPlay: (Int) -> Unit) {
    if (tracks.size < 3) return
    @Composable fun cell(i: Int, m: Modifier) = Cover(tracks[i].album.coverHash, if (i == 0) 512 else 256, m.clickable(onClickLabel = tr("Tocar ${tracks[i].title}", "Play ${tracks[i].title}")) { onPlay(i) }, art = tracks[i].localArt)
    Column(Modifier.padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth().aspectRatio(1.5f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            cell(0, Modifier.weight(2f).fillMaxHeight())
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) { cell(1, Modifier.weight(1f).fillMaxWidth()); cell(2, Modifier.weight(1f).fillMaxWidth()) }
        }
        Text(tracks[0].title, style = Type.h2.copy(fontSize = Type.big(26)), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
        Text(tracks[0].artist.label, style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------------------------------------------------------- Kakugan: the song title as a poster
/** Início opens with the song itself: its title as large as the screen allows, and the logo's bars showing how far it is.
 *  With nothing playing, [suggestion] takes the place and "Tocar" starts [onPlay]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PosterHero(suggestion: Track?, onPlay: () -> Unit) {
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    val likes by app.store.likes.collectAsState()
    val cur = ui.track
    val t = cur ?: suggestion ?: return
    var p by remember(t.id) { mutableFloatStateOf(0f) }
    LaunchedEffect(t.id, cur != null) { while (cur != null) { p = (app.hub.positionMs().toFloat() / app.hub.durationMs().coerceAtLeast(1)).coerceIn(0f, 1f); delay(250) } }
    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
        Cover(t.album.coverHash, 512, Modifier.fillMaxWidth(0.46f).aspectRatio(1f), art = t.localArt)
        Text(if (cur != null) tr("Tocando agora", "Now playing") else tr("Que tal começar por aqui", "How about starting here"), style = Type.sub.copy(fontSize = 14.sp), modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Text(t.title, style = Type.display.copy(fontSize = posterSize(t.title, maxWidth.value, LocalDensity.current.fontScale).sp), maxLines = 4, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() })
        }
        Text(t.artist.label, style = Type.body.copy(fontSize = 18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
        FlowRow(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cur != null) {
                AccentButton(if (ui.playing) tr("Pausar", "Pause") else tr("Tocar", "Play")) { app.hub.toggle() }
                GhostButton(tr("Pular", "Skip")) { app.hub.next() }
                GhostButton(if (t.id in likes) tr("Curtida", "Liked") else tr("Curtir", "Like")) { app.toggleLike(t) }
            } else AccentButton(tr("Tocar", "Play")) { onPlay() }
        }
        // Now Playing's seek bar is the accessible way to do this
        EyeBars(Modifier.padding(top = 22.dp).fillMaxWidth().height(84.dp).then(if (cur == null) Modifier else Modifier.pointerInput(t.id) {
            detectTapGestures { o -> p = (o.x / size.width).coerceIn(0f, 1f); app.hub.seekTo((p * app.hub.durationMs()).toLong()) }
        }), open = ui.playing, progress = { p })
    }
}

/** The largest size (sp) at which the longest word of [title] still fits [widthDp], capped by how long the title is. */
fun posterSize(title: String, widthDp: Float, fontScale: Float = 1f): Float {
    val word = title.split(' ', '-', '/').maxOf { it.length }.coerceAtLeast(1)
    val cap = when { title.length > 44 -> 52f; title.length > 26 -> 66f; else -> 92f }
    return minOf(cap, widthDp / (word * 0.43f) / fontScale).coerceAtLeast(26f)
}

// ---------------------------------------------------------------- Sintonia: a radio
private val GLASS_INK = Color(0xFF06201E)
private val NEEDLE = Color(0xFFE4501A)
private fun Modifier.glass(at: Float) = drawBehind {
    val c = Offset(size.width * at, size.height * 1.1f)
    drawRect(Brush.radialGradient(0f to Color(0xFFE9F6BF), 0.22f to Color(0xFFA9CF9A), 0.52f to Color(0xFF5D9A86), 0.9f to Color(0xFF3B7A6C), center = c, radius = maxOf(size.width * 1.1f, size.height * 1.4f)))
}

/** One name on the dial. [source] is what the player shows as "Tocando de": it tells which station is on. */
class Station(val name: String, val source: Phrase, val play: () -> Unit)

fun stationAt(stations: List<Station>, source: Phrase) = stations.indexOfFirst { it.source == source }

/** Início opens with the dial: every mix and shelf is a station, a tap moves the needle and plays it. */
@Composable
fun Dial(stations: List<Station>) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val ui by App.instance.hub.ui.collectAsState()
    val haptic = rememberHaptic()
    val scroll = rememberScrollState()
    val step = maxOf(88.dp, (maxWidth - 12.dp) / stations.size)   // a few stations fill the glass, many scroll
    val at = if (ui.track == null) -1 else stationAt(stations, ui.source)
    val x by animateFloatAsState(at.coerceAtLeast(0).toFloat(), RizeMotion.tween(280), label = "needle")
    val px = with(LocalDensity.current) { step.toPx() }
    LaunchedEffect(at) { if (at >= 0) scroll.animateScrollTo(((at - 1).coerceAtLeast(0) * px).toInt()) }
    Column(Modifier.fillMaxWidth().padding(top = 16.dp).clip(CornerLg).glass(0.2f).padding(top = 18.dp, bottom = 10.dp)) {
        Column(Modifier.padding(horizontal = 18.dp)) {
            val on = stations.getOrNull(at)?.name ?: if (ui.track != null) tr("No ar", "On air") else tr("Sintonize", "Tune in")
            Text(on, style = Type.display.copy(fontSize = Type.big(if (on.length > 16) 32 else 44), color = GLASS_INK), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.heightIn(min = with(LocalDensity.current) { Type.big(43).toDp() }).wrapContentHeight(Alignment.Bottom))   // a long name must not move the page
            Text(ui.track?.let { tr("${it.title}, de ${it.artist.label}", "${it.title}, by ${it.artist.label}") } ?: tr("Toque num nome para começar a tocar", "Tap a name to start playing"), style = Type.body.copy(fontWeight = FontWeight.Medium, color = GLASS_INK), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp))
        }
        Box(Modifier.padding(top = 12.dp).horizontalScroll(scroll).padding(horizontal = 6.dp)) {
            Row {
                stations.forEachIndexed { i, s ->
                    Column(Modifier.width(step).selectable(i == at, role = Role.RadioButton) { haptic(Haptic.Detent); s.play() }.drawBehind {
                        val base = 60.dp.toPx(); val c = size.width / 2
                        val n = (size.width / 9.dp.toPx()).toInt().coerceAtLeast(2)
                        for (k in 1 - n / 2..n / 2) if (k != 0) drawRect(GLASS_INK.copy(alpha = 0.62f), Offset(c + k * size.width / n, base - 16.dp.toPx()), Size(1.dp.toPx(), 16.dp.toPx()))
                        drawRect(GLASS_INK, Offset(c - 1.5.dp.toPx(), base - 34.dp.toPx()), Size(3.dp.toPx(), 34.dp.toPx()))
                    }.padding(start = 4.dp, end = 4.dp, top = 68.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(s.name, style = Type.tech.copy(fontSize = 17.sp, lineHeight = 1.05.em, color = GLASS_INK, textAlign = TextAlign.Center), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (at >= 0) Canvas(Modifier.width(step).height(64.dp).graphicsLayer { translationX = x * px }) {
                val c = size.width / 2
                drawCircle(NEEDLE, 9.dp.toPx(), Offset(c, 15.dp.toPx()))
                drawRect(NEEDLE, Offset(c - 2.dp.toPx(), 15.dp.toPx()), Size(4.dp.toPx(), 47.dp.toPx()))
            }
        }
    }
}

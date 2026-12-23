package com.rizetune.app.ui

import androidx.compose.foundation.border
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay

/** What two or more fingers did: a stroke (the middle of the fingers), or a tap. Seen in the Initial pass so it works over any
 *  screen; once a second finger is down the events are consumed so lists don't scroll underneath. */
fun Modifier.fingers(onTrail: (List<Offset>?) -> Unit, onTap: (Int) -> Unit, onStroke: (List<Offset>) -> Unit): Modifier = pointerInput(Unit) {
    val still = 14.dp.toPx()
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val pts = ArrayList<Offset>()
        var fingers = 0; var end = first.uptimeMillis; var moved = 0f
        val starts = HashMap<androidx.compose.ui.input.pointer.PointerId, Offset>()
        while (true) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = ev.changes.filter { it.pressed }
            ev.changes.forEach { c -> moved = maxOf(moved, (c.position - starts.getOrPut(c.id) { c.position }).getDistance()) }
            end = ev.changes[0].uptimeMillis
            if (pressed.isEmpty()) { if (fingers > 0) ev.changes.forEach { it.consume() }; break }
            if (pressed.size > fingers && pressed.size >= 2) { fingers = pressed.size; pts.clear() }   // a finger joined: the middle jumps, start again
            if (pressed.size >= 2 && pressed.size == fingers) {
                val c = Offset(pressed.sumOf { it.position.x.toDouble() }.toFloat() / pressed.size, pressed.sumOf { it.position.y.toDouble() }.toFloat() / pressed.size)
                if (pts.isEmpty() || (pts.last() - c).getDistance() > 3f) { pts.add(c); if (moved > still) onTrail(pts.toList()) }
            }
            if (fingers > 0) ev.changes.forEach { it.consume() }   // one finger lifted first: ignore the rest of the gesture
        }
        if (fingers > 0) { if (moved <= still) { if (end - first.uptimeMillis < 350) onTap(fingers) } else onStroke(pts) }
        onTrail(null)
    }
}

/** Wraps the whole app: draws the accent trail, finds the user's drawing and does what it is for (see GestureStore). */
@Composable
fun GestureLayer(nav: Nav, content: @Composable () -> Unit) {
    val app = App.instance
    val haptic = rememberHaptic()
    val dp = LocalDensity.current.density
    var trail by remember { mutableStateOf<List<Offset>?>(null) }
    var done by remember { mutableStateOf<Pair<Drawn, String>?>(null) }
    var lastTrail by remember { mutableStateOf<List<Offset>>(emptyList()) }
    val fade = remember { Animatable(0f) }
    LaunchedEffect(done) { if (done != null) { fade.snapTo(1f); delay(850); fade.animateTo(0f, RizeMotion.tween(260)); done = null } }
    Box(Modifier.fillMaxSize().fingers({ t -> trail = t; if (t != null) lastTrail = t }, { n ->
        if (!Tutorial.show) { val t = if (n == 2) Touch.TWO_FINGERS else Touch.THREE_FINGERS; if (GestureStore.now.of(t).act != Act.NONE) { haptic(Haptic.Success); touched(t, nav) } }
    }) { p ->
        if (Tutorial.show) { if (Tutorial.practicing && isL(p, 70 * dp, 55 * dp)) { Tutorial.practiced = true; haptic(Haptic.Success) }; return@fingers }
        val hit = if (strokeLength(p) < 70 * dp) null else GestureStore.now.match(p, 70 * dp, 55 * dp)
        if (hit == null) { if (strokeLength(p) > 160 * dp) app.store.toast.tryEmit(tr("Gesto não reconhecido", "Gesture not recognized")); return@fingers }
        haptic(Haptic.Success)
        perform(hit.does, nav)?.let { done = hit to it }
    }) {
        content()
        // live trail while drawing, then it glows and fades with the card that says what was done
        val pts = trail ?: if (done != null) lastTrail else null
        if (pts != null && pts.size > 1) Canvas(Modifier.fillMaxSize()) {
            val path = Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) } }
            val a = if (trail != null) 1f else fade.value
            drawPath(path, Rize.Accent2.copy(alpha = 0.35f * a), style = Stroke(28f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, SolidColor(Rize.Kakugan), alpha = a, style = Stroke(9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        var shown by remember { mutableStateOf<Pair<Drawn, String>?>(null) }   // kept while the card leaves
        done?.let { shown = it }
        AnimatedVisibility(done != null, Modifier.align(Alignment.Center), enter = scaleIn(RizeMotion.snappy(), 0.92f) + fadeIn(RizeMotion.tween(120)), exit = fadeOut(RizeMotion.tween(160))) {
            Column(Modifier.padding(32.dp).clip(Corner).background(Rize.Elevated).border(1.5.dp, Rize.Kakugan, Corner)
                .padding(horizontal = 24.dp, vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                shown?.let { (d, text) -> StrokeGlyph(d.points, Modifier.size(64.dp)); Text(text, style = Type.title.copy(color = Rize.Text, textAlign = TextAlign.Center), maxLines = 3) }
            }
        }
    }
}

// ============================================================================ first-run tutorial
object Tutorial {
    private fun prefs() = App.instance.getSharedPreferences("settings", 0)
    var show by mutableStateOf(!prefs().getBoolean("tutorial_local_v1", false))
    var practicing by mutableStateOf(false)
    var practiced by mutableStateOf(false)
    fun done() { show = false; practicing = false; prefs().edit().putBoolean("tutorial_local_v1", true).apply() }
    fun replay() { practiced = false; show = true }
}

@Composable
fun TutorialOverlay() {
    if (!Tutorial.show) return
    var page by remember { mutableIntStateOf(0) }
    val pages = 4
    LaunchedEffect(page) { Tutorial.practicing = page == 2 ; if (page == 2) Tutorial.practiced = false }
    LaunchedEffect(Tutorial.practiced) { if (Tutorial.practiced && page == 2) { delay(900); page = 3 } }
    Box(Modifier.fillMaxSize().background(Rize.Void).clickable(enabled = false) {}.statusBarsPadding().navigationBarsPadding()) {
        AnimatedContent(page, transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) }, label = "tut", modifier = Modifier.fillMaxSize()) { p ->
            Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                when (p) {
                    0 -> TutPage(true, tr("Bem-vindo à RizeTune", "Welcome to RizeTune"), tr("Edição Local: sem conta e sem servidor.\n\nInício é sua home · Buscar acha músicas e importa playlists · Biblioteca mostra as músicas do celular · Recap conta o que você ouviu.", "Local Edition: no account and no server.\n\nHome is where you start · Search finds songs and imports playlists · Library shows the music on your phone · Recap tells what you listened to."))
                    1 -> TutPage(true, tr("Tudo fica no celular", "Everything stays on your phone"), tr("As músicas vêm da memória do aparelho (MP3, FLAC, M4A, Opus…). Curtidas, playlists e histórico ficam só aqui — faça backup em Ajustes para levar a outro celular.", "The music comes from your device's storage (MP3, FLAC, M4A, Opus…). Liked songs, playlists and history stay only here. Make a backup in Settings to take them to another phone."))
                    2 -> { LDemo(); Spacer(Modifier.height(18.dp)); TutPage(false, tr("O gesto L", "The L gesture"), if (Tutorial.practiced) tr("Certo, é isso", "Right, that's it") else tr("Com dois dedos, deslize para baixo e depois para a direita, formando um L.\nA música que está tocando vai direto para as suas curtidas.\n\nTente agora, em qualquer lugar da tela:", "With two fingers, slide down and then right, drawing an L.\nThe song that is playing goes straight to your Liked songs.\n\nTry it now, anywhere on the screen:")) }
                    else -> TutPage(true, tr("Pronto", "Done"), tr("Funciona em qualquer tela do app, inclusive com a música aberta ou no visualizer.\n\nEm Ajustes › Gestos você cria os seus: desenhe e escolha a função.", "It works on any screen of the app, even with the song or the visualizer open.\n\nIn Settings › Gestures you can make your own: draw it and choose what it does."))
                }
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) { repeat(pages) { Box(Modifier.size(if (it == page) 22.dp else 8.dp, 8.dp).clip(Corner).background(if (it == page) Rize.Accent else Rize.TextMuted)) } }
            if (page < pages - 1) GhostButton(tr("Pular", "Skip")) { Tutorial.done() }
            Spacer(Modifier.width(10.dp))
            AccentButton(if (page == pages - 1) tr("Começar", "Start") else if (page == 2 && !Tutorial.practiced) tr("Depois", "Later") else tr("Próximo", "Next")) { if (page == pages - 1) Tutorial.done() else page++ }
        }
    }
}

@Composable
private fun TutPage(bars: Boolean, title: String, body: String) {
    if (bars) EyeBars(Modifier.size(168.dp, 60.dp), n = 31)
    Spacer(Modifier.height(14.dp))
    Text(title, style = Type.display.copy(fontSize = Type.big(30), textAlign = TextAlign.Center))
    Spacer(Modifier.height(14.dp))
    Text(body, style = Type.body.copy(color = Rize.TextSecondary, textAlign = TextAlign.Center, lineHeight = 22.sp))
}

/** Two fingertips tracing an L, on loop. */
@Composable
private fun LDemo() {
    val t by rememberInfiniteTransition(label = "l").animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "lt")
    val d = LocalDensity.current
    Canvas(Modifier.size(180.dp)) {
        val s = size.minDimension
        val top = Offset(s * 0.32f, s * 0.12f); val corner = Offset(s * 0.32f, s * 0.78f); val end = Offset(s * 0.86f, s * 0.78f)
        val k = (t / 0.85f).coerceAtMost(1f)
        val pos = if (k < 0.55f) top + (corner - top) * (k / 0.55f) else corner + (end - corner) * ((k - 0.55f) / 0.45f)
        val path = Path().apply { moveTo(top.x, top.y); if (k < 0.55f) lineTo(pos.x, pos.y) else { lineTo(corner.x, corner.y); lineTo(pos.x, pos.y) } }
        drawPath(Path().apply { moveTo(top.x, top.y); lineTo(corner.x, corner.y); lineTo(end.x, end.y) }, Rize.Text.copy(alpha = 0.08f), style = Stroke(with(d) { 18.dp.toPx() }, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(path, Rize.Accent, style = Stroke(with(d) { 6.dp.toPx() }, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val gap = with(d) { 16.dp.toPx() }
        val alpha = if (t > 0.92f) 0f else 1f
        drawCircle(Rize.Text.copy(alpha = 0.9f * alpha), with(d) { 13.dp.toPx() }, pos + Offset(-gap, 0f))
        drawCircle(Rize.Text.copy(alpha = 0.9f * alpha), with(d) { 13.dp.toPx() }, pos + Offset(gap, 0f))
    }
}

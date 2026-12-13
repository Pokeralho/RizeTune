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
import com.rizetune.app.App
import com.rizetune.app.data.Chat
import com.rizetune.app.data.Gestures
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Two-finger stroke: the centroid of both fingers is traced. Observed in the Initial pass so it works over any screen;
 * once a second finger is down the events are consumed so lists don't scroll underneath. Pinches barely move the
 * centroid, so they never reach the recognizer.
 */
fun Modifier.twoFingerStroke(onTrail: (List<Offset>?) -> Unit, onStroke: (List<Offset>) -> Unit): Modifier = pointerInput(Unit) {
    val minPath = 80.dp.toPx()
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val pts = ArrayList<Offset>()
        var two = false
        while (true) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = ev.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (pressed.size >= 2) {
                two = true
                val c = Offset(pressed.sumOf { it.position.x.toDouble() }.toFloat() / pressed.size, pressed.sumOf { it.position.y.toDouble() }.toFloat() / pressed.size)
                if (pts.isEmpty() || (pts.last() - c).getDistance() > 3f) { pts.add(c); onTrail(pts.toList()) }
                ev.changes.forEach { it.consume() }
            } else if (two) ev.changes.forEach { it.consume() }   // one finger lifted first: ignore the rest of the gesture
        }
        val len = (1 until pts.size).sumOf { (pts[it] - pts[it - 1]).getDistance().toDouble() }
        if (two && len >= minPath) onStroke(pts)
        onTrail(null)
    }
}

/** Down stroke then right stroke, each reasonably straight. */
fun isL(p: List<Offset>, minDown: Float, minRight: Float): Boolean {
    if (p.size < 6) return false
    val corner = p.indices.maxBy { p[it].y }
    val a = p.first(); val c = p[corner]; val e = p.last()
    val dy = c.y - a.y; val dx1 = abs(c.x - a.x)
    val dx = e.x - c.x; val dy2 = abs(e.y - c.y)
    return dy >= minDown && dx1 <= dy * 0.7f && dx >= minRight && dy2 <= dx * 0.8f
}

/** Wraps the whole app: draws the accent trail; a bound letter sends the current song to that person (an unbound L → the usual chat). */
@Composable
fun LGestureLayer(content: @Composable () -> Unit) {
    val app = App.instance
    val haptic = rememberHaptic()
    val scope = rememberCoroutineScope()
    var trail by remember { mutableStateOf<List<Offset>?>(null) }
    var burst by remember { mutableStateOf<String?>(null) }
    var glyph by remember { mutableStateOf("L") }
    var lastTrail by remember { mutableStateOf<List<Offset>>(emptyList()) }
    val fade = remember { Animatable(0f) }
    LaunchedEffect(burst) { if (burst != null) { fade.snapTo(1f); delay(1600); fade.animateTo(0f, tween(500)); burst = null } }
    Box(Modifier.fillMaxSize().twoFingerStroke({ t -> trail = t; if (t != null) lastTrail = t }) { pts ->
        val minDown = 70f * app.resources.displayMetrics.density; val minRight = 55f * app.resources.displayMetrics.density
        if (Tutorial.practicing) { if (isL(pts, minDown, minRight) || Gestures.isPlainL(pts)) { Tutorial.practiced = true; haptic(Haptic.Success) }; return@twoFingerStroke }
        val hit = Gestures.match(pts)
        // a letter bound to someone who no longer has an account is ignored
        val toUser = hit?.let { Gestures.bindings.value[it.first] }?.takeIf { id -> Chat.peers.value.isEmpty() || Chat.peers.value.any { it.id == id } }
        if ((hit == null || toUser == null && hit.first != "L") && !(isL(pts, minDown, minRight) || Gestures.isPlainL(pts))) return@twoFingerStroke   // not a gesture we know: stay quiet
        val t = app.hub.current()
        when {
            t == null -> app.store.toast.tryEmit("Nada tocando agora")
            t.id < 0 -> app.store.toast.tryEmit("Essa música é só do celular — envie ao servidor primeiro (⋯ → Enviar ao servidor)")
            else -> {
                haptic(Haptic.Success)
                glyph = hit?.first?.takeIf { it.length == 1 } ?: if (hit == null) "L" else "✓"
                val name = toUser?.let { id -> Chat.peers.value.firstOrNull { it.id == id }?.displayName }
                burst = t.title + (name?.let { " → $it" } ?: "")
                scope.launch {
                    runCatching { Chat.share(trackId = t.id, convId = if (toUser == null) Chat.visible else null, toUserId = toUser) }
                        .onSuccess { to -> burst = "${t.title} → ${to.ifEmpty { "enviado" }}" }
                        .onFailure { burst = null; app.store.toast.tryEmit("Não enviou: ${it.message}") }
                }
            }
        }
    }) {
        content()
        // live trail while drawing, then the L glows and fades with the "sent" card
        val pts = trail ?: if (burst != null) lastTrail else null
        if (pts != null && pts.size > 1) Canvas(Modifier.fillMaxSize()) {
            val path = Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) } }
            val a = if (trail != null) 1f else fade.value
            drawPath(path, Rize.Accent2.copy(alpha = 0.35f * a), style = Stroke(28f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, SolidColor(Rize.Kakugan), alpha = a, style = Stroke(9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        AnimatedVisibility(burst != null, Modifier.align(Alignment.Center), enter = scaleIn(spring(0.5f, 400f)) + fadeIn(), exit = fadeOut()) {
            Column(Modifier.padding(32.dp).clip(androidx.compose.ui.graphics.RectangleShape).background(Color(0xF0131111)).border(1.5.dp, Rize.Kakugan)
                .padding(horizontal = 24.dp, vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(glyph, style = Type.display.copy(fontSize = 54.sp, color = Rize.Accent))
                Text(burst ?: "", style = Type.title.copy(color = Bone, textAlign = TextAlign.Center), maxLines = 3)
            }
        }
    }
}

// ============================================================================ first-run tutorial
object Tutorial {
    private fun prefs() = App.instance.getSharedPreferences("settings", 0)
    var show by mutableStateOf(!prefs().getBoolean("tutorial_v1", false))
    var practicing by mutableStateOf(false)
    var practiced by mutableStateOf(false)
    fun done() { show = false; practicing = false; prefs().edit().putBoolean("tutorial_v1", true).apply() }
    fun replay() { practiced = false; show = true }
}

@Composable
fun TutorialOverlay() {
    if (!Tutorial.show) return
    var page by remember { mutableIntStateOf(0) }
    val pages = 4
    LaunchedEffect(page) { Tutorial.practicing = page == 2 ; if (page == 2) Tutorial.practiced = false }
    LaunchedEffect(Tutorial.practiced) { if (Tutorial.practiced && page == 2) { delay(900); page = 3 } }
    Box(Modifier.fillMaxSize().background(Color(0xF20B0A0A)).clickable(enabled = false) {}.statusBarsPadding().navigationBarsPadding()) {
        AnimatedContent(page, transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) }, label = "tut", modifier = Modifier.fillMaxSize()) { p ->
            Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                when (p) {
                    0 -> TutPage("◆", "Bem-vindo à RizeTune", "Sintonizar é sua home · Frequência busca qualquer música (até as raras, direto do YouTube) · Acervo guarda tudo · Conversa é só de vocês dois · Anteiku tem Jam e ajustes.\n\nTudo — playlists, conversas, figurinhas, perfil — fica salvo no servidor.")
                    1 -> TutPage("話", "Conversas com a sua turma", "Mande fotos, vídeos, áudios (segure o microfone), figurinhas do WhatsApp (botão de figurinhas → Adicionar → Do WhatsApp) e playlists.\n\nFotos e vídeos podem ser de visualização única: abrem uma vez e somem.")
                    2 -> { LDemo(); Spacer(Modifier.height(18.dp)); TutPage(null, "O gesto L", if (Tutorial.practiced) "Certo, é isso" else "Com DOIS dedos, deslize para BAIXO e depois para a DIREITA, formando um L.\nA música que está tocando vai na hora para a outra pessoa.\n\nTente agora, em qualquer lugar da tela:") }
                    else -> TutPage("始", "Pronto", "Funciona em qualquer tela do app — inclusive com a música aberta ou no visualizer. Dá pra rever este tutorial em Anteiku → Ajustes.")
                }
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) { repeat(pages) { Box(Modifier.size(if (it == page) 22.dp else 8.dp, 8.dp).clip(androidx.compose.ui.graphics.RectangleShape).background(if (it == page) Rize.Accent else Rize.TextMuted)) } }
            if (page < pages - 1) GhostButton("Pular") { Tutorial.done() }
            Spacer(Modifier.width(10.dp))
            AccentButton(if (page == pages - 1) "Começar" else if (page == 2 && !Tutorial.practiced) "Depois" else "Próximo") { if (page == pages - 1) Tutorial.done() else page++ }
        }
    }
}

@Composable
private fun TutPage(icon: String?, title: String, body: String) {
    icon?.let { if (it == "◆") Mark(Rize.Kakugan, 20.dp) else Text(it, style = androidx.compose.ui.text.TextStyle(fontFamily = Mincho, fontSize = 64.sp, color = Rize.Kakugan)) }
    Spacer(Modifier.height(14.dp))
    Text(title, style = Type.display.copy(fontSize = 30.sp, textAlign = TextAlign.Center))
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
        drawPath(Path().apply { moveTo(top.x, top.y); lineTo(corner.x, corner.y); lineTo(end.x, end.y) }, Bone.copy(alpha = 0.08f), style = Stroke(with(d) { 18.dp.toPx() }, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(path, Rize.Accent, style = Stroke(with(d) { 6.dp.toPx() }, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val gap = with(d) { 16.dp.toPx() }
        val alpha = if (t > 0.92f) 0f else 1f
        drawCircle(Bone.copy(alpha = 0.9f * alpha), with(d) { 13.dp.toPx() }, pos + Offset(-gap, 0f))
        drawCircle(Bone.copy(alpha = 0.9f * alpha), with(d) { 13.dp.toPx() }, pos + Offset(gap, 0f))
    }
}

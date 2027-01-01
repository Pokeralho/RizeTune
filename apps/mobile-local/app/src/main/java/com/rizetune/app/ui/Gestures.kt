package com.rizetune.app.ui

import android.media.AudioManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rizetune.app.App
import com.rizetune.app.both
import com.rizetune.app.data.catching
import com.rizetune.app.playback.Shuffle
import com.rizetune.app.tr
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch

/** The user's gestures, kept on the phone. */
object GestureStore {
    private val prefs get() = App.instance.getSharedPreferences("settings", 0)
    var now by mutableStateOf(Gestures.parse(prefs.getString("gestures", null)) ?: Gestures()); private set
    fun save(g: Gestures) { now = g; prefs.edit().putString("gestures", g.toJson()).apply() }
    fun reset() { now = Gestures(); prefs.edit().remove("gestures").apply() }
}

/** What the open player shows next (queue, equalizer…): asked by a gesture, taken by NowPlayingScreen. */
object PlayerAsk { var what by mutableStateOf<Act?>(null) }

fun Act.label() = when (this) {
    Act.NONE -> tr("Nada", "Nothing"); Act.LIKE -> tr("Curtir ou descurtir", "Like or unlike"); Act.PLAY -> tr("Tocar ou pausar", "Play or pause")
    Act.NEXT -> tr("Próxima música", "Next song"); Act.PREV -> tr("Música anterior", "Previous song")
    Act.AHEAD -> tr("Avançar 10 segundos", "Skip ahead 10 seconds"); Act.BACK -> tr("Voltar 10 segundos", "Go back 10 seconds")
    Act.SHUFFLE -> tr("Trocar o modo aleatório", "Change the shuffle mode"); Act.SHUFFLE_ALL -> tr("Tocar tudo no aleatório", "Shuffle everything")
    Act.RADIO -> tr("Rádio da música atual", "Radio from this song"); Act.PLAYLIST -> tr("Tocar uma playlist", "Play a playlist")
    Act.ADD -> tr("Adicionar à playlist", "Add to playlist"); Act.DOWNLOAD -> tr("Baixar a música", "Download the song")
    Act.PLAYER -> tr("Abrir ou fechar o player", "Open or close the player"); Act.QUEUE -> tr("Ver a fila", "See the queue")
    Act.LYRICS -> tr("Ver a letra", "See the lyrics"); Act.VISUALIZER -> tr("Abrir o visualizer", "Open the visualizer"); Act.EQ -> tr("Abrir o equalizador", "Open the equalizer")
    Act.SLEEP -> tr("Timer de 30 minutos", "30 minute sleep timer"); Act.LOUDER -> tr("Aumentar o volume", "Volume up"); Act.QUIETER -> tr("Diminuir o volume", "Volume down")
    Act.HOME -> tr("Ir para o Início", "Go to Home"); Act.SEARCH -> tr("Ir para Buscar", "Go to Search"); Act.LIBRARY -> tr("Ir para a Biblioteca", "Go to the Library"); Act.PODCASTS -> tr("Ir para Podcasts", "Go to Podcasts")
}
private fun Touch.label() = when (this) {
    Touch.COVER_TWICE -> tr("Dois toques na capa", "Double tap the cover"); Touch.COVER_HOLD -> tr("Segurar a capa", "Hold the cover")
    Touch.COVER_LEFT -> tr("Arrastar a capa para a esquerda", "Swipe the cover left"); Touch.COVER_RIGHT -> tr("Arrastar a capa para a direita", "Swipe the cover right")
    Touch.PLAYER_UP -> tr("Arrastar o player para cima", "Swipe up on the player"); Touch.MINI_LEFT -> tr("Arrastar o mini player para a esquerda", "Swipe the mini player left")
    Touch.MINI_RIGHT -> tr("Arrastar o mini player para a direita", "Swipe the mini player right"); Touch.MINI_HOLD -> tr("Segurar o mini player", "Hold the mini player")
    Touch.TWO_FINGERS -> tr("Toque com dois dedos", "Two-finger tap"); Touch.THREE_FINGERS -> tr("Toque com três dedos", "Three-finger tap")
}
@Composable
private fun Doing.label(): String {
    val pls by App.instance.store.playlists.collectAsState()
    return if (act == Act.PLAYLIST) pls.firstOrNull { it.id == arg }?.let { tr("Tocar “${it.name}”", "Play “${it.name}”") } ?: tr("Playlist apagada", "Deleted playlist") else act.label()
}

/** Does it, and says what was done when the screen alone would not show it (null = nothing to say). */
fun perform(d: Doing, nav: Nav): String? {
    val app = App.instance; val hub = app.hub
    val t = hub.current()
    fun ask(a: Act) { if (t != null) { PlayerAsk.what = a; nav.nowPlaying = true } }
    if (t == null && d.act in setOf(Act.LIKE, Act.PLAY, Act.NEXT, Act.PREV, Act.AHEAD, Act.BACK, Act.RADIO, Act.ADD, Act.DOWNLOAD, Act.PLAYER, Act.QUEUE, Act.LYRICS, Act.EQ)) return tr("Nada tocando agora", "Nothing playing right now")
    when (d.act) {
        Act.NONE -> Unit
        Act.LIKE -> { val had = t!!.id in app.store.likes.value; app.toggleLike(t); return if (had) tr("${t.title} · removida das curtidas", "${t.title} · removed from Liked songs") else tr("${t.title} · curtida", "${t.title} · liked") }
        Act.PLAY -> { val was = hub.ui.value.playing; hub.toggle(); return if (was) tr("Pausado", "Paused") else tr("Tocando", "Playing") }
        Act.NEXT -> { hub.next(); return tr("Próxima", "Next") }
        Act.PREV -> { hub.prev(); return tr("Anterior", "Previous") }
        Act.AHEAD -> { hub.seekTo((hub.positionMs() + 10_000).coerceAtMost((hub.durationMs() - 500).coerceAtLeast(0))); return "+10 s" }
        Act.BACK -> { hub.seekTo((hub.positionMs() - 10_000).coerceAtLeast(0)); return "−10 s" }
        Act.SHUFFLE -> { hub.cycleShuffle(); return when (hub.ui.value.shuffle) { Shuffle.OFF -> tr("Em ordem", "In order"); Shuffle.REAL -> tr("Aleatório · sem repetir", "Shuffle · no repeats"); Shuffle.SMART -> "Smart Shuffle" } }
        Act.SHUFFLE_ALL -> { app.scope.launch { catching { app.api.tracks() }.onSuccess { l -> if (l.isEmpty()) app.store.toast.tryEmit(tr("Sem faixas.", "No songs.")) else hub.playContext(l, -1, both("Biblioteca • aleatório", "Library • shuffled"), shuffle = Shuffle.REAL) } }; return tr("Biblioteca no aleatório", "Library on shuffle") }
        Act.RADIO -> { if (t!!.id < 0) hub.playWithRadio(t) else hub.startRadio(t); return tr("Rádio • ${t.title}", "Radio • ${t.title}") }
        Act.PLAYLIST -> { app.scope.launch { catching { app.api.playlist(d.arg) }.onSuccess { p -> if (p.tracks.isEmpty()) app.store.toast.tryEmit(tr("Playlist vazia", "Empty playlist")) else { hub.playContext(p.tracks, 0, both("Playlist • ${p.name}")); app.store.toast.tryEmit(p.name) } }
            .onFailure { app.store.toast.tryEmit(tr("Essa playlist não existe mais", "This playlist no longer exists")) } } }
        Act.DOWNLOAD -> { val w = app.api.online.wantOf(t!!) ?: return tr("Essa música já está no celular", "This song is already on your phone"); app.api.online.download(w); return if (app.api.online.restingMs() > 0) null else tr("Baixando “${t.title}”…", "Downloading “${t.title}”…") }
        Act.PLAYER -> nav.nowPlaying = !nav.nowPlaying
        Act.ADD, Act.QUEUE, Act.LYRICS, Act.EQ -> ask(d.act)
        Act.VISUALIZER -> VisualState.open = !VisualState.open
        Act.SLEEP -> { val on = hub.sleep.value.endsAt > 0; hub.setSleep(if (on) 0 else 30); return if (on) tr("Timer desligado", "Sleep timer off") else tr("Timer: 30 min", "Sleep timer: 30 min") }
        Act.LOUDER, Act.QUIETER -> app.getSystemService(AudioManager::class.java).adjustStreamVolume(AudioManager.STREAM_MUSIC, if (d.act == Act.LOUDER) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
        Act.HOME -> { VisualState.open = false; nav.tab(Route.Home) }
        Act.SEARCH -> { VisualState.open = false; nav.tab(Route.Search) }
        Act.LIBRARY -> { VisualState.open = false; nav.tab(Route.Library()) }
        Act.PODCASTS -> { VisualState.open = false; nav.tab(Route.Library("podcasts")) }
    }
    return null
}
/** A ready-made gesture happened: does what the user chose for it. */
fun touched(t: Touch, nav: Nav) { perform(GestureStore.now.of(t), nav)?.takeIf { GestureStore.now.of(t).act !in setOf(Act.NEXT, Act.PREV, Act.PLAY) }?.let { App.instance.store.toast.tryEmit(it) } }

/** The drawing itself, with a dot where it starts. */
@Composable
fun StrokeGlyph(points: List<Offset>, modifier: Modifier = Modifier, color: Color = Rize.Kakugan) = Canvas(modifier) {
    if (points.size < 2) return@Canvas
    val x0 = points.minOf { it.x }; val y0 = points.minOf { it.y }
    val w = points.maxOf { it.x } - x0; val h = points.maxOf { it.y } - y0
    val pad = size.minDimension * 0.16f; val k = (size.minDimension - 2 * pad) / maxOf(w, h, 1f)
    val at = { p: Offset -> Offset((size.width - w * k) / 2 + (p.x - x0) * k, (size.height - h * k) / 2 + (p.y - y0) * k) }
    val path = Path().apply { at(points[0]).let { moveTo(it.x, it.y) }; points.drop(1).forEach { p -> at(p).let { lineTo(it.x, it.y) } } }
    drawPath(path, color, style = Stroke(size.minDimension * 0.07f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawCircle(color, size.minDimension * 0.085f, at(points[0]))
}

/** Ajustes → Gestos. */
@Composable
fun GesturesScreen() {
    val app = App.instance
    val nav = LocalNav.current
    val g = GestureStore.now
    var draw by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Drawn?>(null) }
    var touch by remember { mutableStateOf<Touch?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace)) {
        item {
            IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() }
            ScreenTitle(tr("Gestos", "Gestures"), tr("Desenhe com dois dedos, em qualquer tela", "Draw with two fingers, on any screen"))
            AccentButton(tr("＋ Criar gesto", "＋ Create a gesture")) { draw = true }
            SectionHeader(tr("Seus gestos", "Your gestures"))
            if (g.drawn.isEmpty()) Text(tr("Nenhum gesto desenhado.", "No drawn gestures."), style = Type.sub)
        }
        items(g.drawn) { d ->
            Row(settle().fillMaxWidth().drawLedgerRule().tapCard { editing = d }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                StrokeGlyph(d.points, Modifier.size(52.dp).clip(Corner).background(Rize.Surface))
                Column(Modifier.weight(1f)) { Text(d.does.label(), style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis); Text(tr("Toque para mudar a função", "Tap to change what it does"), style = Type.sub) }
                IconBtn(Ico.Trash, tr("Apagar gesto", "Delete gesture"), tint = Rize.TextMuted) { GestureStore.save(g.copy(drawn = g.drawn - d)) }
            }
        }
        item { SectionHeader(tr("Toques e arrastos", "Taps and swipes")) }
        items(Touch.entries) { t ->
            Row(Modifier.fillMaxWidth().drawLedgerRule().tapCard { touch = t }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(t.label(), style = Type.title, modifier = Modifier.weight(1f))
                Text(g.of(t).label(), style = Type.tech.copy(color = if (g.of(t).act == Act.NONE) Rize.TextMuted else Rize.Accent, textAlign = TextAlign.End), modifier = Modifier.weight(0.8f), maxLines = 2)
            }
        }
        if (g != Gestures()) item { Spacer(Modifier.height(18.dp)); GhostButton(tr("Voltar ao padrão", "Reset to default")) { GestureStore.reset(); app.store.toast.tryEmit(tr("Gestos padrão", "Default gestures")) } }
    }
    if (draw) DrawDialog { draw = false }
    editing?.let { d -> ActPicker(d.does, none = false) { a -> editing = null; if (a != null) GestureStore.save(g.copy(drawn = g.drawn.map { if (it === d) it.copy(does = a) else it })) } }
    touch?.let { t -> ActPicker(g.of(t), none = true) { a -> touch = null; if (a != null) GestureStore.save(g.copy(touches = g.touches + (t to a))) } }
}

/** Every function a gesture can have; a playlist opens the list of playlists. */
@Composable
private fun ActPicker(now: Doing, none: Boolean, done: (Doing?) -> Unit) {
    val pls by App.instance.store.playlists.collectAsState()
    var lists by remember { mutableStateOf(false) }
    @Composable fun line(text: String, on: Boolean, go: () -> Unit) = Row(Modifier.fillMaxWidth().clip(Corner).clickable { go() }.padding(horizontal = 6.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = Type.title.copy(color = if (on) Rize.Kakugan else Rize.Text), modifier = Modifier.weight(1f)); if (on) Mark(Rize.Kakugan, 7.dp)
    }
    AlertDialog(onDismissRequest = { done(null) }, containerColor = Rize.Surface, shape = Corner, modifier = Modifier.border(1.5.dp, Rize.Text.copy(alpha = 0.6f), Corner),
        title = { Text(if (lists) tr("Qual playlist?", "Which playlist?") else tr("O que o gesto faz", "What the gesture does"), style = Type.h2) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                if (lists) {
                    if (pls.isEmpty()) item { Text(tr("Você ainda não tem playlists.", "You have no playlists yet."), style = Type.sub) }
                    items(pls) { p -> line(p.name, now == Doing(Act.PLAYLIST, p.id)) { done(Doing(Act.PLAYLIST, p.id)) } }
                } else items(Act.entries.filter { none || it != Act.NONE }) { a -> line(a.label() + if (a == Act.PLAYLIST) "…" else "", now.act == a) { if (a == Act.PLAYLIST) lists = true else done(Doing(a)) } }
            }
        },
        confirmButton = {}, dismissButton = { GhostButton(tr("Cancelar", "Cancel")) { if (lists) lists = false else done(null) } })
}

/** Draw it, choose what it does, save. In the box one finger is enough. */
@Composable
private fun DrawDialog(done: () -> Unit) {
    val app = App.instance
    val haptic = rememberHaptic()
    var pts by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var drawing by remember { mutableStateOf(false) }
    var does by remember { mutableStateOf<Doing?>(null) }
    var pick by remember { mutableStateOf(false) }
    val min = with(androidx.compose.ui.platform.LocalDensity.current) { 80.dp.toPx() }
    val ready = !drawing && strokeLength(pts) >= min
    val twin = remember(pts, drawing) { if (ready) GestureStore.now.like(pts) else null }
    if (pick) ActPicker(does ?: Doing(Act.NONE), none = false) { pick = false; if (it != null) does = it }
    AlertDialog(onDismissRequest = done, containerColor = Rize.Surface, shape = Corner, modifier = Modifier.border(1.5.dp, Rize.Text.copy(alpha = 0.6f), Corner),
        title = { Text(tr("Criar gesto", "Create a gesture"), style = Type.h2) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.fillMaxWidth().height(240.dp).clip(Corner).background(Rize.Void).border(1.5.dp, if (twin != null) Rize.Error else if (ready) Rize.Kakugan else Rize.Border, Corner)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val d = awaitFirstDown(); d.consume()
                            drawing = true; pts = listOf(d.position)
                            while (true) {
                                val ch = awaitPointerEvent().changes.firstOrNull { it.id == d.id } ?: break
                                ch.consume()
                                if ((ch.position - pts.last()).getDistance() > 3f) pts = pts + ch.position
                                if (!ch.pressed) break
                            }
                            drawing = false; haptic(Haptic.Tick)
                        }
                    }, contentAlignment = Alignment.Center) {
                    if (pts.size < 2) Text(tr("Desenhe aqui com um dedo, sem levantar", "Draw here with one finger, without lifting it"), style = Type.sub.copy(textAlign = TextAlign.Center), modifier = Modifier.padding(24.dp))
                    else Canvas(Modifier.matchParentSize()) {
                        val path = Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) } }
                        drawPath(path, Rize.Kakugan, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)); drawCircle(Rize.Kakugan, 7.dp.toPx(), pts[0])
                    }
                }
                Text(when {
                    twin != null -> tr("Parecido demais com um gesto que você já tem. Desenhe outro.", "Too much like a gesture you already have. Draw another one.")
                    pts.size > 1 && !drawing && !ready -> tr("Curto demais. Desenhe um pouco maior.", "Too short. Draw it a little bigger.")
                    else -> tr("O sentido conta: comece pelo ponto. Na hora de usar, faça com dois dedos.", "Direction matters: start at the dot. When you use it, draw with two fingers.")
                }, style = Type.sub.copy(color = if (twin != null || pts.size > 1 && !drawing && !ready) Rize.Error else Rize.TextSecondary))
                Row(Modifier.fillMaxWidth().clip(Corner).border(1.dp, Rize.Border, Corner).clickable { pick = true }.padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(does?.label() ?: tr("Escolher a função", "Choose what it does"), style = Type.title, modifier = Modifier.weight(1f)); Text(tr("Escolher", "Choose"), style = Type.tech.copy(color = Rize.Accent))
                }
            }
        },
        confirmButton = {
            AccentButton(tr("Salvar", "Save")) {
                val d = does
                when {
                    !ready || twin != null -> app.store.toast.tryEmit(tr("Desenhe o gesto primeiro", "Draw the gesture first"))
                    d == null -> pick = true
                    else -> Gestures.tidy(pts)?.let { p -> GestureStore.save(GestureStore.now.let { it.copy(drawn = it.drawn + Drawn(p, d)) }); haptic(Haptic.Success); app.store.toast.tryEmit(tr("Gesto salvo. Desenhe com dois dedos para usar.", "Gesture saved. Draw it with two fingers to use it.")); done() }
                }
            }
        },
        dismissButton = { GhostButton(tr("Cancelar", "Cancel")) { done() } })
}

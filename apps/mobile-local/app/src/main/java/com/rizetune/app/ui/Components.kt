package com.rizetune.app.ui

import androidx.compose.ui.graphics.graphicsLayer
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.crossfade
import com.rizetune.app.tr
import com.rizetune.app.data.label
import com.rizetune.app.App
import com.rizetune.app.data.Track
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- haptics (DESIGN §6.4)
enum class Haptic { Light, Tick, Detent, Success }
@Composable
fun rememberHaptic(): (Haptic) -> Unit {
    val view = LocalView.current
    return remember(view) {
        { h: Haptic ->
            view.performHapticFeedback(when (h) {
                Haptic.Light -> HapticFeedbackConstants.VIRTUAL_KEY
                Haptic.Tick -> HapticFeedbackConstants.CLOCK_TICK
                Haptic.Detent -> HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
                Haptic.Success -> HapticFeedbackConstants.CONFIRM
            })
        }
    }
}

/** "3:45", "1:57:02". */
fun fmt(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return if (s < 3600) "%d:%02d".format(s / 60, s % 60) else "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) }

@Composable
fun Cover(hash: String?, size: Int, modifier: Modifier = Modifier, shape: androidx.compose.ui.graphics.Shape = Corner, art: String? = null, initial: String? = null) {
    val api = App.instance.api
    Box(modifier.clip(shape).background(Rize.Elevated), contentAlignment = Alignment.Center) {
        // no picture: the first letter of what it is, or the plain mark where it would be too small to read
        val letter = initial?.firstOrNull { it.isLetterOrDigit() }
        if (letter != null) Text(letter.uppercase(), style = Type.display.copy(fontSize = Type.big(64), color = Rize.TextMuted.copy(alpha = 0.55f))) else Mark(Rize.TextMuted.copy(alpha = 0.5f), 10.dp)
        val model = art ?: hash?.let { api.coverUrl(it, size) }
        if (model != null) AsyncImage(model = fadingIn(model), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
    }
}

/** The picture fades in when it had to be read; one already in memory shows at once. */
@Composable
private fun fadingIn(model: Any): coil3.request.ImageRequest {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val still = Look.reduceMotion
    return remember(model, still) { coil3.request.ImageRequest.Builder(ctx).data(model).crossfade(if (still) 0 else 160).build() }
}

@Composable
fun IconBtn(icon: ImageVector, desc: String, modifier: Modifier = Modifier, tint: Color = Rize.TextSecondary, size: Dp = 40.dp, iconSize: Dp = 22.dp, onClick: () -> Unit) {
    val haptic = rememberHaptic()
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, RizeMotion.snappy(), label = "press")
    val beat = beat(icon)   // the heart beats when it fills up
    Box(modifier.size(size).graphicsLayer { scaleX = scale * beat; scaleY = scale * beat }
        .pointerInput(onClick) { detectTapGestures(onPress = { pressed = true; tryAwaitRelease(); pressed = false }, onTap = { haptic(Haptic.Light); onClick() }) },
        contentAlignment = Alignment.Center) {
        Icon(icon, desc, tint = tint, modifier = Modifier.size(iconSize))
    }
}

@Composable
fun Kicker(text: String) = Text(text, style = Type.tech.copy(color = Rize.TextMuted))

/** The title of a card (Ajustes, Recap). */
@Composable
fun CardTitle(text: String) = Text(text, style = Type.h2.copy(fontSize = Type.big(21)), modifier = Modifier.semantics { heading() })

@Composable
fun SectionHeader(title: String, action: String? = null, onAction: (() -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 12.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween) {
    Text(title, style = Type.h2, modifier = Modifier.weight(1f).semantics { heading() })
    if (action != null) Text(action, style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.clip(Corner).clickable { onAction?.invoke() }.padding(horizontal = 8.dp, vertical = 4.dp))
}

/** Primary button: solid accent, the style's corners. Pressed = 3 % smaller. */
@Composable
fun AccentButton(text: String, modifier: Modifier = Modifier, @Suppress("UNUSED_PARAMETER") magenta: Boolean = false, onClick: () -> Unit) {
    val haptic = rememberHaptic()
    var pressed by remember { mutableStateOf(false) }
    val tap by rememberUpdatedState(onClick)
    val k by animateFloatAsState(if (pressed) 0.97f else 1f, RizeMotion.tween(120), label = "btn")
    Box(modifier.graphicsLayer { scaleX = k; scaleY = k }.clip(Corner).background(Rize.KakuganBtn)
        .heightIn(min = 44.dp)
        .semantics(mergeDescendants = true) { role = androidx.compose.ui.semantics.Role.Button; onClick { tap(); true } }
        .pointerInput(onClick) { detectTapGestures(onPress = { pressed = true; tryAwaitRelease(); pressed = false }, onTap = { haptic(Haptic.Light); onClick() }) }
        .padding(horizontal = 20.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
        Text(text, style = Type.tech.copy(color = Rize.OnAccent, fontSize = Type.small(16), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), maxLines = 1, softWrap = false)
    }
}

@Composable
fun GhostButton(text: String, modifier: Modifier = Modifier, color: Color = Rize.TextSecondary, onClick: () -> Unit) =
    Box(modifier.semantics { role = androidx.compose.ui.semantics.Role.Button }.tapCard { onClick() }.heightIn(min = 44.dp).clip(Corner).border(1.dp, Rize.Border, Corner).padding(horizontal = 14.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
        Text(text, style = Type.tech.copy(color = color, fontSize = Type.small(15)), maxLines = 1, softWrap = false)
    }

@Composable
fun MChip(text: String, selected: Boolean, @Suppress("UNUSED_PARAMETER") color: Color = Rize.Accent, onClick: () -> Unit) {
    val haptic = rememberHaptic()
    val fill by androidx.compose.animation.animateColorAsState(if (selected) Rize.KakuganDeep else Rize.Surface, RizeMotion.tween(140), label = "chip")
    val line by androidx.compose.animation.animateColorAsState(if (selected) Rize.Kakugan else Rize.Border, RizeMotion.tween(140), label = "chipline")
    Box(Modifier.clip(Corner).background(fill).border(1.5.dp, line, Corner)
        .clickable { haptic(Haptic.Tick); onClick() }.padding(horizontal = 12.dp, vertical = 7.dp)) {
        Text(text, style = Type.tech.copy(color = if (selected) Rize.Text else Rize.TextSecondary), maxLines = 1, softWrap = false)
    }
}

@Composable
fun TechBadge(text: String, lossless: Boolean, modifier: Modifier = Modifier) {
    val c = if (lossless) Rize.Ok else Rize.TextSecondary
    Row(modifier.border(1.dp, if (lossless) Rize.Ok.copy(alpha = 0.3f) else Rize.Border, Corner).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (lossless) Mark(c, 6.dp)
        Text(text, style = Type.tech.copy(color = c), maxLines = 1)
    }
}

/** Offline state indicator: nothing · accent progress ring · green bar. */
@Composable
fun OfflineMark(trackId: Int) {
    val app = App.instance
    val entries by app.offline.entries.collectAsState()
    val prog by app.offline.progress.collectAsState()
    when {
        entries.containsKey(trackId) -> Mark(Rize.Ok, 7.dp)
        prog.containsKey(trackId) -> ProgressRing(prog[trackId] ?: 0f, 16.dp)
    }
}

@Composable
fun ProgressRing(p: Float, size: Dp, color: Color = Rize.Accent) {
    val anim by animateFloatAsState(p, label = "ring")
    Canvas(Modifier.size(size)) {
        val s = Stroke(width = 2.5.dp.toPx())
        drawArc(color.copy(alpha = 0.2f), 0f, 360f, false, style = s)
        drawArc(color, -90f, 360f * anim.coerceAtLeast(0.03f), false, style = s)
    }
}

// ---------------------------------------------------------------- track row + menu
/** Ledger row (docs/DESIGN.md §4.10): Nº index (iris dot on the current track), hairline separator, no pills —
 *  pressed = raised sheet + 2 dp crimson tick on the left. */
@Composable
fun TrackRow(t: Track, index: Int, current: Boolean, onPlay: () -> Unit, showNo: Boolean = false, extra: String? = null, onRemove: (() -> Unit)? = null) {
    val app = App.instance
    val likes by app.store.likes.collectAsState()
    val liked = t.id in likes
    val grade = app.store.grades.collectAsState().value[t.id]
    var menu by remember { mutableStateOf(false) }
    var grading by remember { mutableStateOf(false) }
    val haptic = rememberHaptic()
    var pressed by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth()
        .background(if (pressed) Rize.Elevated else Color.Transparent)
        .drawWithContent {
            drawContent()
            drawLine(Rize.Rule, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1.dp.toPx())
            if (current || pressed) drawRect(Rize.Kakugan, Offset.Zero, Size(2.dp.toPx(), size.height))
        }
        .pointerInput(t.id) { detectTapGestures(onPress = { pressed = true; tryAwaitRelease(); pressed = false }, onTap = { haptic(Haptic.Tick); onPlay() }, onLongPress = { haptic(Haptic.Light); menu = true }) }
        .padding(start = 6.dp, end = 0.dp, top = Look.rowPadding.dp, bottom = Look.rowPadding.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LedgerNo(if (showNo) t.trackNo ?: (index + 1) else index + 1, current)
        Cover(t.album.coverHash, 128, Modifier.size(44.dp), art = t.localArt)
        Column(Modifier.weight(1f)) {
            Text(t.title, style = Type.title.copy(color = if (current) Rize.Kakugan else Rize.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OfflineMark(t.id)
                Text(listOfNotNull(t.artist.label, extra).joinToString(" · "), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (grade != null) Box(Modifier.heightIn(min = 34.dp).clickable { haptic(Haptic.Light); grading = true }, contentAlignment = Alignment.Center) { GradeBadge(grade) }
        IconBtn(if (liked) Ico.HeartFill else Ico.Heart, tr("Curtir", "Like"), tint = if (liked) Rize.Kakugan else Rize.TextMuted, size = 34.dp, iconSize = 18.dp) { app.toggleLike(t) }
        Box {
            IconBtn(Ico.More, tr("Mais", "More"), size = 34.dp, iconSize = 18.dp) { menu = true }
            TrackMenu(t, menu, { menu = false }, onRemove)
        }
    }
    if (grading) GradePicker(t) { grading = false }
}

/** Little equalizer on the cover of the song that is playing now (frozen while paused). */
@Composable
fun NowBars(playing: Boolean, color: Color = Rize.Accent) {
    val tr = androidx.compose.animation.core.rememberInfiniteTransition(label = "bars")
    val ph by tr.animateFloat(0f, (2 * Math.PI).toFloat(), androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(900, easing = androidx.compose.animation.core.LinearEasing)), label = "ph")
    Canvas(Modifier.size(20.dp, 16.dp)) {
        val w = size.width / 5f
        for (i in 0 until 3) {
            val h = if (playing && !Look.reduceMotion) (0.35f + 0.65f * ((kotlin.math.sin(ph + i * 2.1f) + 1f) / 2f)) else if (playing) 0.7f else 0.3f
            val bh = size.height * h
            drawRoundRect(color, Offset(i * 2 * w, size.height - bh), Size(w, bh), CornerRadius(w / 2))
        }
    }
}

@Composable
fun TrackMenu(t: Track, open: Boolean, onDismiss: () -> Unit, onRemove: (() -> Unit)? = null) {
    val app = App.instance
    val nav = LocalNav.current
    val likes by app.store.likes.collectAsState()
    var pickPlaylist by remember { mutableStateOf(false) }
    var pickGrade by remember { mutableStateOf(false) }
    var override by remember { mutableStateOf(false) }
    DropdownMenu(open, onDismiss, containerColor = Rize.Elevated, shape = Corner) {
        @Composable fun item(label: String, onClick: () -> Unit) = DropdownMenuItem(text = { Text(label, style = Type.title.copy(color = Rize.TextSecondary)) }, onClick = { onDismiss(); onClick() })
        item(tr("Tocar a seguir", "Play next")) { app.hub.addToQueue(listOf(t), true); app.store.toast.tryEmit(tr("Toca a seguir", "Playing next")) }
        item(tr("Adicionar à fila", "Add to queue")) { app.hub.addToQueue(listOf(t), false); app.store.toast.tryEmit(tr("Adicionada à fila", "Added to the queue")) }
        item(if (t.id in likes) tr("Remover das curtidas", "Remove from Liked songs") else tr("Curtir", "Like")) { app.toggleLike(t) }
        item(tr("Adicionar à playlist…", "Add to playlist…")) { pickPlaylist = true }
        item(tr("Dar nota…", "Rate…")) { pickGrade = true }
        onRemove?.let { item(tr("Remover desta playlist", "Remove from this playlist")) { it() } }
        if (t.id < 0) {
            if (t.watchable) item(tr("Assistir ao vídeo", "Watch the video")) { watchVideo(t, nav) { app.hub.playWithRadio(t) } }
            if (!t.podcast) {
                item(tr("Iniciar rádio", "Start radio")) { app.hub.playWithRadio(t) }
                if (com.rizetune.app.data.knownArtist(t.artist.name)) item(tr("Ir para o artista", "Go to artist")) { nav.go(Route.WebArtist(t.artist.name)) }
            }
            item(tr("Baixar no celular", "Download to phone")) { downloadStreamed(t) }
        } else {
            item(tr("Iniciar Smart Radio", "Start Smart Radio")) { app.hub.startRadio(t) }
            item(tr("Ir para o álbum", "Go to album")) { nav.go(Route.Album(t.album.id)) }
            item(tr("Ir para o artista", "Go to artist")) { nav.go(Route.Artist(t.artist.id)) }
        }
    }
    if (pickPlaylist) PlaylistPicker(listOf(t)) { pickPlaylist = false }
    if (pickGrade) GradePicker(t) { pickGrade = false }
    if (override) OverrideDialog(t) { override = false }
}

/** Start saving a song that is playing from the internet into Music/RizeTune. */
fun downloadStreamed(t: Track) {
    val app = App.instance
    val w = app.api.online.wantOf(t) ?: return
    app.api.online.download(w)
    if (app.api.online.restingMs() == 0L) app.store.toast.tryEmit(tr("Baixando “${w.title}”…", "Downloading “${w.title}”…"))   // refused now: Online says that it waits
}
/** Takes a song out of the downloads that wait for the audio server. */
fun forgetDownload(w: com.rizetune.app.data.Want) {
    App.instance.api.online.stopWaiting(w)
    App.instance.store.toast.tryEmit(tr("“${w.title}” saiu da fila de downloads", "“${w.title}” left the download queue"))
}

/** Now Playing's slot for the like button when the song comes from the internet: save it → progress → saved. */
@Composable
fun StreamDownloadButton(t: Track) {
    val app = App.instance
    val haptic = rememberHaptic()
    val w = remember(t.id) { app.api.online.wantOf(t) } ?: return
    val prog by app.api.online.progress.collectAsState()
    val done by app.api.online.done.collectAsState()
    val waiting by app.api.online.waiting.collectAsState()
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        when {
            done[w.key] != null -> Mark(Rize.Ok, 10.dp)
            w.key in prog -> ProgressRing(prog[w.key] ?: 0f, 22.dp)
            w.key in waiting -> IconBtn(Ico.Wait, tr("Na fila: baixa quando o servidor de áudio responder. Toque para tirar", "In the queue: downloads when the audio server answers. Tap to remove"), tint = Rize.TextSecondary) { haptic(Haptic.Light); forgetDownload(w) }
            else -> IconBtn(Ico.Download, tr("Baixar no celular", "Download to phone"), tint = Rize.Accent) { haptic(Haptic.Success); downloadStreamed(t) }
        }
    }
}

@Composable
fun PlaylistPicker(tracks: List<Track>, onDone: () -> Unit) {
    val app = App.instance
    val pls by app.store.playlists.collectAsState()
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()
    var newName by remember { mutableStateOf("") }
    val added = remember { mutableStateListOf<Int>() }
    AlertDialog(onDismissRequest = onDone, containerColor = Rize.Elevated,
        title = { Text(when (tracks.size) { 0 -> tr("Nova playlist", "New playlist"); 1 -> tr("Adicionar “${tracks[0].title}”", "Add “${tracks[0].title}”"); else -> tr("Adicionar ${plural(tracks.size, "música", "músicas")}", "Add ${plural(tracks.size, "song", "songs")}") }, style = Type.h2, maxLines = 2) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (tracks.isEmpty()) tr("Dê um nome e toque em Criar.", "Give it a name and tap Create.") else tr("Toque nas playlists — dá para escolher várias.", "Tap the playlists you want, more than one if you like."), style = Type.sub)
                pls.filter { it.mine || it.collaborative }.forEach { p ->
                    val done = p.id in added
                    Row(Modifier.fillMaxWidth().clip(Corner).background(if (done) Rize.Accent.copy(alpha = 0.12f) else Color.Transparent).clickable(enabled = !done) {
                        haptic(Haptic.Tick)
                        scope.launch { runCatching { app.api.addTracksToPlaylist(p.id, tracks) }.onSuccess { added += p.id; app.refresh() }.onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) } }
                    }.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(p.covers.firstOrNull(), 128, Modifier.size(40.dp))
                        Column(Modifier.weight(1f)) { Text(p.name, style = Type.title, maxLines = 2); Text(plural(p.trackCount, tr("música", "song"), tr("músicas", "songs")), style = Type.sub) }
                        if (done) Text(tr("Adicionada", "Added"), style = Type.tech.copy(color = Rize.Kakugan))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(newName, { newName = it }, placeholder = { Text(tr("Nova playlist…", "New playlist…")) }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton(enabled = newName.isNotBlank(), onClick = {
                        val n = newName.trim(); newName = ""
                        scope.launch { runCatching { app.api.createPlaylistWith(n, tracks) }.onSuccess { id -> added += id; app.refresh(); app.store.toast.tryEmit(tr("“$n” criada", "“$n” created")) } }
                    }) { Text(tr("Criar", "Create"), color = Rize.Accent) }
                }
            }
        },
        confirmButton = { TextButton(onDone) { Text(if (added.isEmpty()) tr("Fechar", "Close") else tr("Pronto", "Done"), color = Rize.Accent) } })
}

@Composable
fun OverrideDialog(t: Track, onDone: () -> Unit) {
    val app = App.instance
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDone, containerColor = Rize.Elevated,
        title = { Text(tr("Corrigir faixa", "Fix song"), style = Type.h2) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("Substitui o áudio de “${t.title}” para todos. Cole um link de vídeo, SoundCloud ou Bandcamp.", "Replaces the audio of “${t.title}” for everyone. Paste a link to a video, SoundCloud or Bandcamp."), style = Type.sub)
            OutlinedTextField(url, { url = it }, singleLine = true, placeholder = { Text("https://www.youtube.com/watch?v=…") }, modifier = Modifier.fillMaxWidth())
        } },
        confirmButton = { TextButton(enabled = url.startsWith("https://"), onClick = {
            scope.launch { runCatching { app.api.override(t.id, url.trim()) }.onSuccess { app.store.toast.tryEmit(tr("Override na fila do worker", "Override queued on the worker")) }.onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) }; onDone() }
        }) { Text(tr("Substituir", "Replace"), color = Rize.Accent) } },
        dismissButton = { TextButton(onDone) { Text(tr("Cancelar", "Cancel"), color = Rize.TextSecondary) } })
}

// ---------------------------------------------------------------- seek: the zipper (waveform as tooth bars when known)
@Composable
fun Waveseek(peaks: FloatArray?, progress: () -> Float, durationMs: Long, onSeek: (Long) -> Unit, modifier: Modifier = Modifier, height: Dp = 44.dp, showTimes: Boolean = true,
             abA: Long? = null, abB: Long? = null) =
    ZipperSeek(progress, durationMs, onSeek, modifier, peaks = peaks, height = height, showTimes = showTimes, abA = abA, abB = abB)

@Composable
fun EmptyState(text: String) = EmptyNote(text)

val GreetingStyle: TextStyle get() = Type.display

package com.rizetune.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import coil3.compose.AsyncImage
import com.rizetune.app.App
import com.rizetune.app.R
import com.rizetune.app.data.Album
import com.rizetune.app.data.Discover
import com.rizetune.app.data.Grades
import com.rizetune.app.data.Mix
import com.rizetune.app.data.Play
import com.rizetune.app.data.homeFeed
import com.rizetune.app.data.Playlist
import com.rizetune.app.data.Session
import com.rizetune.app.data.Track
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalTime

val BottomSpace = 170.dp

@Composable
fun <T> load(vararg keys: Any?, block: suspend () -> T): State<Result<T>?> {
    val v = App.instance.store.libraryVersion.collectAsState().value
    return produceState<Result<T>?>(null, *keys, v) { value = runCatching { block() } }
}

@Composable
fun Loading(r: Result<*>?) {
    when {
        r == null -> Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { Countdown() }
        r.isFailure -> EmptyState("Sem conexão com o servidor.\n${r.exceptionOrNull()?.message ?: ""}\nFaixas baixadas continuam em Biblioteca → Offline.")
    }
}

/** Wordmark: RIZE in the text colour + TUNE in kakugan crimson (Rajdhani Bold, +0.06em). */
val WordmarkStyle get() = Type.h2.copy(fontFamily = Rajdhani, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = 26.sp, letterSpacing = 0.06.em)
fun wordmark() = buildAnnotatedString { append("RIZE"); withStyle(SpanStyle(color = Rize.Kakugan)) { append("TUNE") } }

@Composable
fun gradientTitle(plain: String, accent: String) = buildAnnotatedString {
    append(plain); withStyle(SpanStyle(color = Rize.Kakugan)) { append(accent) }
}

// ---------------------------------------------------------------- Login
@Composable
fun LoginScreen() {
    val app = App.instance
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(app.session.server) }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val submit: () -> Unit = submit@{
        if (busy) return@submit
        val url = server.trim().trimEnd('/').let { if (it.isEmpty() || it.contains("://")) it else "https://$it" }
        if (url.isEmpty()) { err = "Informe o endereço do seu servidor RizeTune"; return@submit }
        busy = true; err = null
        scope.launch {
            runCatching { app.api.login(url, user.trim(), pass) }
                .onFailure { err = if (it.message == "invalid credentials") "Usuário ou senha incorretos" else (it.message ?: "Falha de conexão") }
            busy = false
        }
    }
    // scrolls instead of squeezing the fields when the keyboard takes half the screen
    BoxWithConstraints(Modifier.fillMaxSize().background(Rize.Void).statusBarsPadding().imePadding()) {
      Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
          horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Column(Modifier.padding(24.dp).clip(androidx.compose.ui.graphics.RectangleShape).inkPanel().padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.fillMaxWidth().screentone(alpha = 0.1f)) {
                VerticalKanji("喰種", Modifier.align(Alignment.CenterEnd), size = 54.sp, color = Rize.Kakugan, alpha = 0.85f)
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text("RIZE", style = Type.display.copy(fontSize = 64.sp, lineHeight = 0.86.em))
                    Text("TUNE", style = Type.display.copy(fontSize = 64.sp, lineHeight = 0.86.em, color = Rize.Kakugan))
                }
            }
            Kicker("sintonize sua frequência", Rize.Accent)
            Spacer(Modifier.height(8.dp))
            val colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Rize.BorderFocus, unfocusedBorderColor = Rize.Border, focusedContainerColor = Rize.Surface, unfocusedContainerColor = Rize.Surface)
            OutlinedTextField(server, { server = it }, label = { Text("Servidor") }, placeholder = { Text("https://music.example.com", color = Rize.TextMuted) }, singleLine = true, colors = colors, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(user, { user = it }, label = { Text("Usuário") }, singleLine = true, colors = colors, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(pass, { pass = it }, label = { Text("Senha") }, singleLine = true, colors = colors, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { submit() }), modifier = Modifier.fillMaxWidth())
            err?.let { Text(it, style = Type.sub.copy(color = Rize.Error)) }
            AccentButton(if (busy) "Conectando…" else "Entrar", Modifier.fillMaxWidth()) { submit() }
        }
      }
    }
}

// ---------------------------------------------------------------- Início (Home)
@Composable
fun HomeScreen() {
    val app = App.instance
    val nav = LocalNav.current
    val ui by app.hub.ui.collectAsState()
    val pls by app.store.playlists.collectAsState()
    val likes by app.store.likes.collectAsState()
    val grades by app.store.grades.collectAsState()
    val lib by app.store.libraryVersion.collectAsState()
    val sent by app.scrobbler.sent.collectAsState()
    // like the web: the whole library (the server caps a page at 5000) and the history; an older server without
    // /api/me/history gets its "recent" list as "Continue de onde parou"
    val data by load { app.api.albums() to app.api.tracks(5000) }
    val hist by produceState<Pair<List<Play>?, List<Track>>?>(null, lib, sent) {
        runCatching { app.api.history() to emptyList<Track>() }.recoverCatching { null to app.api.recent(12) }.getOrNull()?.let { value = it }
    }
    val all = data?.getOrNull()?.second
    val feed by app.store.home.collectAsState()
    // ranked off the main thread, again whenever the library, the history, likes or grades change
    LaunchedEffect(all, hist, likes, grades) {
        val tracks = all ?: return@LaunchedEffect
        val (plays, recent) = hist ?: return@LaunchedEffect
        app.store.home.value = withContext(Dispatchers.Default) { homeFeed(tracks, plays, recent, likes, grades, System.currentTimeMillis()) }
    }
    val prof by ProfileStore.profile
    val user = prof?.displayName ?: app.session.user?.username ?: "RizeTune"
    val hour = LocalTime.now().hour
    val greet = when { hour < 5 -> "Boa madrugada"; hour < 12 -> "Bom dia"; hour < 18 -> "Boa tarde"; else -> "Boa noite" }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = BottomSpace)) {
        item {
            ChapterHeader("01", "Início", listOfNotNull(greet, user).joinToString(", ") + " · " + (all?.size?.let { plural(it, "faixa", "faixas") } ?: "— faixas"), "区") {
                Box(Modifier.clip(CircleShape).clickable { nav.tab(Route.Settings) }) { Avatar(38) }
            }
            WeatherCard()
            // two clear actions: shuffle the whole collection, or a Smart Radio seeded by what is playing
            FlowRow(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AccentButton("Aleatório") {
                    all?.let { app.hub.setShuffle(com.rizetune.app.playback.Shuffle.REAL); app.hub.playContext(it, -1, "BIBLIOTECA • ALEATÓRIO") }
                }
                GhostButton("Smart Radio") { (ui.track ?: all?.randomOrNull())?.let { app.hub.startRadio(it) } }
                if (com.rizetune.app.data.ServerFeatures.ingest) GhostButton("Importar") { app.store.sharedLink.value = "" }
            }
        }
        val f = feed
        if (f != null && f.firstRun && !all.isNullOrEmpty()) item { FirstRunCard(all) }
        f?.shelves?.forEach { s ->
            val sub = if (s.key == "grades") "Suas notas ${Grades.info(4, Rize.side)?.short ?: ""} para cima" else s.sub
            item(key = "sh-${s.key}") {
                ShelfHead(s.title, sub) { s.mixes.firstOrNull()?.let(::playMix) ?: app.hub.playContext(s.tracks, -1, s.title.uppercase()) }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (s.mixes.isNotEmpty()) items(s.mixes, key = { it.key }) { m -> MixCard(m) { playMix(m) } }
                    else itemsIndexed(s.tracks, key = { i, t -> "$i:${t.id}" }) { i, t ->
                        ShelfTrackCard(t, grades[t.id], ui.track?.id == t.id) { app.hub.playContext(s.tracks, i, s.title.uppercase()) }
                    }
                }
            }
        }
        if (pls.isNotEmpty()) {
            item { SectionHeader("Suas playlists", "Ver tudo") { nav.go(Route.Library("playlists")) } }
            item { LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(pls.take(8)) { p -> PlaylistCard(p, Modifier.width(140.dp)) { nav.go(Route.Playlist(p.id)) } } } }
        }
        val r = data
        if (r == null || r.isFailure) item { Loading(r) }
        r?.getOrNull()?.let { (albums, _) ->
            item { SectionHeader("No acervo", "Ver tudo") { nav.go(Route.Library("albums")) } }
            item { LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(albums.take(20)) { a -> AlbumCard(a, Modifier.width(140.dp)) { nav.go(Route.Album(a.id)) } } } }
            if (albums.isEmpty()) item { EmptyState("Biblioteca vazia. Use Buscar para trazer músicas para a rádio.") }
        }
    }
}

private fun playMix(m: Mix) = App.instance.hub.playContext(m.tracks, -1, "MIX • ${m.title.removePrefix("Mix de ")}".uppercase())

/** No history yet: what Início will do, and two ways to start. */
@Composable
private fun FirstRunCard(all: List<Track>) {
    val app = App.instance
    val nav = LocalNav.current
    Column(Modifier.padding(top = 24.dp).fillMaxWidth().inkPanel().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Kicker("Feito para você")
        Text("Esta página aprende com você", style = Type.h2)
        Text("Toque algumas músicas, curta as que gostar e dê notas. Depois de poucas faixas aparecem aqui seus mixes, as mais tocadas e o que vale redescobrir.", style = Type.sub)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton("Começar com Smart Shuffle") {
                app.hub.setShuffle(com.rizetune.app.playback.Shuffle.SMART); app.hub.playContext(all, -1, "BIBLIOTECA • SMART SHUFFLE")
            }
            GhostButton("Buscar uma música") { nav.tab(Route.Search) }
        }
    }
}

@Composable
private fun ShelfHead(title: String, sub: String?, onPlay: () -> Unit) = Column {
    SectionHeader(title, "Tocar", onPlay)
    sub?.let { Text(it, style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.offset(y = (-6).dp).padding(bottom = 4.dp)) }
}

/** A song on a shelf: tap plays the shelf from it, long press opens its menu. */
@Composable
private fun ShelfTrackCard(t: Track, grade: Int?, current: Boolean, onPlay: () -> Unit) {
    val haptic = rememberHaptic()
    val play by rememberUpdatedState(onPlay)
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.width(132.dp).pointerInput(t.id) { detectTapGestures(onTap = { haptic(Haptic.Tick); play() }, onLongPress = { haptic(Haptic.Light); menu = true }) },
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box {
            Cover(t.album.coverHash, 256, Modifier.fillMaxWidth().aspectRatio(1f).inkPanel(selected = current))
            grade?.let { Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) { GradeBadge(it) } }
            TrackMenu(t, menu, { menu = false })
        }
        Column {
            Text(t.title, style = Type.title.copy(color = if (current) Rize.Kakugan else Rize.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.artist.name, style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A mix: a mosaic of its covers, tagged MIX (or AGORA for the time-of-day mix); tap plays it as a context. */
@Composable
private fun MixCard(m: Mix, onPlay: () -> Unit) {
    val haptic = rememberHaptic()
    val covers = remember(m) { m.tracks.mapNotNull { it.album.coverHash }.distinct().take(4) }
    Column(Modifier.width(152.dp).clip(androidx.compose.ui.graphics.RectangleShape).clickable { haptic(Haptic.Tick); onPlay() }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            if (covers.size >= 4) Column { for (r in 0..1) Row(Modifier.weight(1f)) { for (c in 0..1) Cover(covers[r * 2 + c], 128, Modifier.weight(1f).fillMaxHeight()) } }
            else Cover(covers.firstOrNull(), 512, Modifier.fillMaxSize())
            Text(if (m.daypart != null) "AGORA" else "MIX", style = Type.tech.copy(color = Rize.OnAccent, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                modifier = Modifier.align(Alignment.TopStart).clip(Notch).background(Rize.KakuganBtn).padding(horizontal = 8.dp, vertical = 3.dp))
        }
        Column {
            Text(m.title, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${m.sub} · ${plural(m.tracks.size, "faixa", "faixas")}", style = Type.sub, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun AlbumCard(a: Album, modifier: Modifier = Modifier, onClick: () -> Unit) = Column(modifier.clickable { onClick() }.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Cover(a.coverHash, 512, Modifier.fillMaxWidth().aspectRatio(1f).inkPanel())
    Column { Text(a.title, style = Type.title, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis); Text((a.artist.name + (a.year?.let { " · $it" } ?: "")), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

@Composable
fun PlaylistCard(p: Playlist, modifier: Modifier = Modifier, onClick: () -> Unit) = Column(modifier.clickable { onClick() }.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val accent = p.color?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() }
    Box(Modifier.fillMaxWidth().aspectRatio(1f).inkPanel().then(if (accent != null) Modifier.border(2.dp, accent, androidx.compose.ui.graphics.RectangleShape) else Modifier)) {
        if (p.covers.size >= 4) Column { for (r in 0..1) Row(Modifier.weight(1f)) { for (c in 0..1) Cover(p.covers[r * 2 + c], 128, Modifier.weight(1f).fillMaxHeight(), 0.dp) } }
        else Cover(p.covers.firstOrNull(), 512, Modifier.fillMaxSize())
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (p.collaborative) Mark(Rize.Accent2, 6.dp)
        Text(p.name, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Text("${plural(p.trackCount, "faixa", "faixas")} · ${p.owner}", style = Type.sub, maxLines = 1)
}

// ---------------------------------------------------------------- Buscar (search + discovery + ingestion)
@Composable
fun SearchScreen() {
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    val scope = rememberCoroutineScope()
    var q by rememberSaveable { mutableStateOf("") }
    var local by remember { mutableStateOf<com.rizetune.app.data.SearchResult?>(null) }
    var disc by remember { mutableStateOf<List<Discover>>(emptyList()) }
    var discErr by remember { mutableStateOf<String?>(null) }
    var yt by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var ytPl by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    val jobs = remember { mutableStateMapOf<Long, Triple<Int?, Float, String>>() } // deezerId → (jobId, progress, stage)
    val done = remember { mutableStateMapOf<Long, Int>() }                         // deezerId → trackId
    val haptic = rememberHaptic()
    val ingest = com.rizetune.app.data.ServerFeatures.ingest   // "Caçar" (web discovery / ingest) can be disabled by the server
    LaunchedEffect(q, ingest) {
        if (q.isBlank()) { local = null; disc = emptyList(); return@LaunchedEffect }
        delay(300)
        ytPl = emptyList(); yt = emptyList()
        if (!ingest) { disc = emptyList(); discErr = null; local = runCatching { app.api.search(q) }.getOrNull(); return@LaunchedEffect }
        if (!com.rizetune.app.data.VIDEO_LINK.containsMatchIn(q) && !com.rizetune.app.data.PLAYLIST_LINK.containsMatchIn(q))
            launch { runCatching { app.api.discoverYoutubePlaylists(q) }.onSuccess { ytPl = it } }
        local = runCatching { app.api.search(q) }.getOrNull()
        runCatching { app.api.discover(q) }.onSuccess { disc = it; discErr = null }.onFailure { discErr = it.message }
        yt = emptyList()
        if (!com.rizetune.app.data.VIDEO_LINK.containsMatchIn(q)) runCatching { app.api.discoverYoutube(q) }.onSuccess { yt = it }
    }
    LaunchedEffect(Unit) {
        app.live.events.collect { m ->
            val jid = m.optInt("jobId", -1)
            val dz = jobs.entries.firstOrNull { it.value.first == jid }?.key ?: return@collect
            when (m.optString("type")) {
                "ingest.progress" -> jobs[dz] = Triple(jid, m.optDouble("progress").toFloat(), m.optString("stage"))
                "track.ready" -> { jobs.remove(dz); done[dz] = m.getInt("trackId"); haptic(Haptic.Success); app.store.toast.tryEmit("Pronto na rádio") }
                "ingest.error" -> { jobs.remove(dz); app.store.toast.tryEmit("Falha: ${m.optString("error")}") }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = BottomSpace)) {
        item {
            ChapterHeader("02", "Buscar", "Música, artista, álbum ou um link de playlist", "探")
            OutlinedTextField(q, { q = it }, placeholder = { Text("Música, artista ou álbum…") }, singleLine = true, shape = androidx.compose.ui.graphics.RectangleShape, modifier = Modifier.fillMaxWidth(),
                leadingIcon = { Icon(Ico.Search, null, tint = Rize.TextMuted) },
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Rize.BorderFocus, unfocusedBorderColor = Rize.Border, focusedContainerColor = Rize.Surface, unfocusedContainerColor = Rize.Surface))
        }
        if (ingest && com.rizetune.app.data.VIDEO_LINK.containsMatchIn(q) && !com.rizetune.app.data.PLAYLIST_LINK.containsMatchIn(q)) item {
            Column(Modifier.fillMaxWidth().padding(top = 16.dp).clip(androidx.compose.ui.graphics.RectangleShape).border(1.dp, Rize.BorderFocus, androidx.compose.ui.graphics.RectangleShape).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("LINK DO YOUTUBE", style = Type.tech.copy(color = Rize.Accent))
                Text("Tocar este vídeo e guardar a música no servidor?", style = Type.sub)
                AccentButton("▶ Tocar este vídeo") { app.store.sharedVideo.value = q.trim() }
            }
        }
        if (ingest && com.rizetune.app.data.PLAYLIST_LINK.containsMatchIn(q)) item {
            Column(Modifier.fillMaxWidth().padding(top = 16.dp).clip(androidx.compose.ui.graphics.RectangleShape).border(1.dp, Rize.BorderFocus, androidx.compose.ui.graphics.RectangleShape).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("LINK DE PLAYLIST DETECTADO", style = Type.tech.copy(color = Rize.Accent))
                Text("Importar como playlist e baixar as músicas para o servidor?", style = Type.sub)
                AccentButton("Importar playlist") { app.store.sharedLink.value = q.trim() }
            }
        }
        local?.let { r ->
            if (r.tracks.isNotEmpty()) {
                item { SectionHeader("No acervo · LOCAL") }
                itemsIndexed(r.tracks.take(10)) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playWithRadio(t) }) }
            }
        }
        if (q.isNotBlank() && ingest) {
            if (disc.isNotEmpty() || discErr != null) item { SectionHeader("Tocar agora") }
            discErr?.let { item { Text(it, style = Type.sub.copy(color = Rize.Error)) } }
            items(disc, key = { it.deezerId }) { d ->
                var listening by remember { mutableStateOf(false) }
                val listen = {
                    haptic(Haptic.Light); listening = true
                    scope.launch {
                        runCatching { app.api.listen(d.deezerId) }
                            .onSuccess { app.hub.playWithRadio(it); app.store.toast.tryEmit(if (it.remote) "Streaming · nada é salvo" else "Já estava no acervo") }
                            .onFailure { app.store.toast.tryEmit(it.message ?: "erro") }
                        listening = false
                    }
                    Unit
                }
                Row(Modifier.fillMaxWidth().clip(androidx.compose.ui.graphics.RectangleShape).clickable(enabled = !listening) { listen() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(46.dp).clip(androidx.compose.ui.graphics.RectangleShape).background(Rize.Elevated)) { AsyncImage(d.cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
                    Column(Modifier.weight(1f)) {
                        Text(d.title, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(jobs[d.deezerId]?.third?.uppercase() ?: "${d.artist} · ${d.album}", style = if (jobs.containsKey(d.deezerId)) Type.tech.copy(color = Rize.Accent) else Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val trackId = d.inLibrary ?: done[d.deezerId]
                    val job = jobs[d.deezerId]
                    Box(Modifier.size(40.dp).clip(androidx.compose.ui.graphics.RectangleShape).border(1.dp, Rize.Border, androidx.compose.ui.graphics.RectangleShape), contentAlignment = Alignment.Center) {
                        if (listening) Countdown(compact = true)
                        else Icon(Ico.Play, "Ouvir sem baixar", tint = Rize.Text, modifier = Modifier.size(18.dp))
                    }
                    if (trackId != null) Mark(Rize.Ok, 8.dp) // already on the server
                }
            }
            // YouTube results: rare songs, covers, versions the catalog doesn't know
            if (yt.isNotEmpty()) item { SectionHeader("No YouTube") }
            items(yt, key = { "yt" + it.optString("videoId") }) { v ->
                var busy by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clip(androidx.compose.ui.graphics.RectangleShape).clickable(enabled = !busy) {
                    busy = true; haptic(Haptic.Light)
                    scope.launch {
                        runCatching { app.api.listenUrl(v.getString("url"), v.optString("title"), v.optString("artist"), v.optLong("durationMs").takeIf { it > 0 }) }
                            .onSuccess { app.hub.playWithRadio(it) }.onFailure { app.store.toast.tryEmit(it.message ?: "erro") }
                        busy = false
                    }
                }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.width(72.dp).height(46.dp).clip(androidx.compose.ui.graphics.RectangleShape).background(Rize.Elevated)) { AsyncImage(v.optString("thumb"), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
                    Column(Modifier.weight(1f)) {
                        Text(v.optString("rawTitle"), style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(v.optString("channel") + (v.optLong("durationMs").takeIf { it > 0 }?.let { " · " + fmt(it) } ?: ""), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (!v.isNull("inLibrary")) Mark(Rize.Ok, 8.dp)
                    Box(Modifier.size(40.dp).clip(androidx.compose.ui.graphics.RectangleShape).border(1.dp, Rize.Border, androidx.compose.ui.graphics.RectangleShape), contentAlignment = Alignment.Center) {
                        if (busy) Countdown(compact = true) else Icon(Ico.Play, "Tocar", tint = Rize.Text, modifier = Modifier.size(18.dp))
                    }
                }
            }
            // YouTube playlists, apart from the songs: listen now (streaming) or import
            if (ytPl.isNotEmpty()) item { SectionHeader("Playlists no YouTube") }
            items(ytPl, key = { "pl" + it.optString("listId") }) { pl ->
                var busy by remember { mutableStateOf(false) }
                val play = {
                    if (!busy) {
                        busy = true; haptic(Haptic.Light)
                        scope.launch {
                            runCatching { app.api.youtubePlaylist(pl.getString("listId")) }
                                .onSuccess { if (it.isEmpty()) app.store.toast.tryEmit("Playlist vazia ou privada") else { app.hub.playContext(it, -1, "YOUTUBE • ${pl.optString("title")}".uppercase()); app.store.toast.tryEmit("${it.size} faixas na fila · streaming") } }
                                .onFailure { app.store.toast.tryEmit(it.message ?: "erro") }
                            busy = false
                        }
                    }
                    Unit
                }
                Row(Modifier.fillMaxWidth().clip(androidx.compose.ui.graphics.RectangleShape).clickable { play() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.width(72.dp).height(46.dp).clip(androidx.compose.ui.graphics.RectangleShape).background(Rize.Elevated)) {
                        AsyncImage(pl.optString("thumb").ifEmpty { null }, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(26.dp).background(Color.Black.copy(alpha = 0.65f)), contentAlignment = Alignment.Center) {
                            Text("≡", style = Type.title.copy(color = Bone))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(pl.optString("title"), style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("PLAYLIST · " + pl.optString("channel") + (pl.optInt("count", 0).takeIf { it > 0 }?.let { " · " + plural(it, "faixa", "faixas") } ?: ""), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.size(40.dp).clip(androidx.compose.ui.graphics.RectangleShape).border(1.dp, Rize.Border, androidx.compose.ui.graphics.RectangleShape).clickable { haptic(Haptic.Light); app.store.sharedLink.value = pl.getString("url") }, contentAlignment = Alignment.Center) {
                        Icon(Ico.Download, "Importar", tint = Rize.Kakugan, modifier = Modifier.size(20.dp))
                    }
                    Box(Modifier.size(40.dp).clip(androidx.compose.ui.graphics.RectangleShape).border(1.dp, Rize.Border, androidx.compose.ui.graphics.RectangleShape), contentAlignment = Alignment.Center) {
                        if (busy) Countdown(compact = true) else Icon(Ico.Play, "Ouvir playlist", tint = Rize.Text, modifier = Modifier.size(18.dp))
                    }
                }
            }
        } else if (q.isBlank()) item { EmptyState(if (ingest) "Busque no seu acervo — ou cace músicas novas\nna web com o Caçar do servidor." else "Busque no seu acervo.") }
    }
}

// ---------------------------------------------------------------- Biblioteca
@Composable
fun LibraryScreen(initial: String) {
    val app = App.instance
    val nav = LocalNav.current
    val ui by app.hub.ui.collectAsState()
    var tab by rememberSaveable { mutableStateOf(initial) }
    val pls by app.store.playlists.collectAsState()
    val offline by app.offline.entries.collectAsState()
    val prog by app.offline.progress.collectAsState()
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(16.dp))
        ChapterHeader("03", "Biblioteca", "Álbuns, playlists, curtidas e faixas", "蔵")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 10.dp)) {
            item { MChip("Baixadas", tab == "offline", Rize.Ok) { tab = "offline" } }
            item { MChip("Playlists", tab == "playlists") { tab = "playlists" } }
            item { MChip("Álbuns", tab == "albums") { tab = "albums" } }
            item { MChip("Curtidas", tab == "liked", Rize.Accent2) { tab = "liked" } }
            item { MChip("Notas", tab == "grades") { tab = "grades" } }
            item { MChip("No aparelho", tab == "device", Rize.Ok) { tab = "device" } }
            item { MChip("Minhas músicas", tab == "mine") { tab = "mine" } }
            item { MChip("Artistas", tab == "artists") { tab = "artists" } }
            item { MChip("Faixas", tab == "tracks") { tab = "tracks" } }
        }
        when (tab) {
            "offline" -> {
                val list = offline.values.map { it.track }.sortedBy { it.artist.name.lowercase() }
                LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) {
                    item {
                        Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (list.isNotEmpty()) AccentButton("Tocar offline") { app.hub.playContext(list, -1, "OFFLINE") }
                            Text("${plural(list.size, "faixa", "faixas").uppercase()} • ${"%.1f".format(app.offline.totalBytes() / 1e6)} MB${if (prog.isNotEmpty()) " • BAIXANDO ${prog.size}" else ""}", style = Type.tech.copy(color = Rize.Ok))
                        }
                    }
                    if (list.isEmpty()) item { EmptyState("Nada baixado no celular ainda.\nUse “Baixar” em álbuns e playlists, ou ⋯ → Baixar no celular.") }
                    itemsIndexed(list) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(list, i, "OFFLINE") }) }
                }
            }
            "playlists" -> LazyVerticalGrid(GridCells.Adaptive(150.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp), contentPadding = PaddingValues(bottom = BottomSpace)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    var c by remember { mutableStateOf(false) }
                    var imp by remember { mutableStateOf(false) }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { AccentButton("Importar playlist") { imp = true }; GhostButton("Nova") { c = true } }
                    if (c) PlaylistPicker(emptyList()) { c = false }
                    if (imp) ImportDialog { id -> imp = false; if (id != null) nav.go(Route.Playlist(id)) }
                }
                items(pls) { p -> PlaylistCard(p) { nav.go(Route.Playlist(p.id)) } }
            }
            "albums" -> { val r by load { app.api.albums() }
                Loading(r)
                r?.getOrNull()?.let { albums -> LazyVerticalGrid(GridCells.Adaptive(150.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp), contentPadding = PaddingValues(bottom = BottomSpace)) {
                    items(albums) { a -> AlbumCard(a) { nav.go(Route.Album(a.id)) } } } } }
            "artists" -> { val r by load { app.api.artists() }
                Loading(r)
                r?.getOrNull()?.let { list -> LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) { items(list) { a ->
                    Row(Modifier.fillMaxWidth().clip(androidx.compose.ui.graphics.RectangleShape).clickable { nav.go(Route.Artist(a.id)) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(46.dp).clip(CircleShape).background(Rize.Elevated), contentAlignment = Alignment.Center) { Text(a.name.take(1).uppercase(), style = Type.h2.copy(color = Rize.Accent)) }
                        Column { Text(a.name, style = Type.title); Text(plural(a.albumCount, "álbum", "álbuns").uppercase(), style = Type.tech) }
                    } } } } }
            "device" -> DeviceMusicTab()
            "grades" -> GradesTab()
            "mine" -> { val r by load { app.api.uploads() }
                Loading(r)
                r?.getOrNull()?.let { list -> LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) {
                    item { Text("Músicas que você enviou. Para enviar: aba “No aparelho” → ⋯ → Enviar ao servidor (ou “Enviar todas”), ou arraste arquivos no site.", style = Type.sub, modifier = Modifier.padding(bottom = 12.dp)) }
                    if (list.isEmpty()) item { EmptyState("Você ainda não enviou músicas.") }
                    itemsIndexed(list) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(list, i, "MINHAS MÚSICAS") }) }
                } } }
            "liked", "tracks" -> { val liked by app.store.likes.collectAsState(); val r by load(tab, if (tab == "liked") liked else null) { if (tab == "liked") app.api.likes() else app.api.tracks() }   // re-read when a heart changes anywhere
                Loading(r)
                r?.getOrNull()?.let { list -> LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) {
                    item { Row(Modifier.padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (list.isNotEmpty()) { AccentButton("Tocar") { app.hub.playContext(list, 0, if (tab == "liked") "CURTIDAS" else "BIBLIOTECA") }; GhostButton("Baixar", color = Rize.Ok) { app.offline.enqueue(list) } }
                        Text(plural(list.size, "faixa", "faixas").uppercase(), style = Type.tech) } }
                    if (list.isEmpty()) item { EmptyState(if (tab == "liked") "Nenhuma curtida ainda." else "Sem faixas.") }
                    itemsIndexed(list) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(list, i, if (tab == "liked") "CURTIDAS" else "BIBLIOTECA") }) }
                } } }
        }
    }
}

// ---------------------------------------------------------------- detail screens
/** Album / playlist page: the cover as a panel with a crimson offset shadow, then a chapter mark whose numeral is the
 *  track count (docs/DESIGN.md §4.1). */
@Composable
private fun DetailHeader(cover: @Composable () -> Unit, count: Int, kicker: String, title: String, sub: String, about: String? = null, kanji: String = "盤",
                         actions: @Composable FlowRowScope.() -> Unit) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() }
        Box(Modifier.padding(start = 4.dp).fillMaxWidth(0.6f).aspectRatio(1f)
            .drawBehind { val o = 6.dp.toPx(); drawRect(Rize.Kakugan, androidx.compose.ui.geometry.Offset(o, o), size) }
            .background(Rize.Elevated).border(1.5.dp, Rize.Text.copy(alpha = 0.5f))) { cover() }
        ChapterHeader("%02d".format(count), title, sub, kanji, titleSize = if (title.length > 16) 30.sp else 40.sp) { Kicker(kicker) }
        about?.takeIf { it.isNotBlank() }?.let { Text(it, style = Type.body.copy(color = Rize.TextSecondary), maxLines = 4, overflow = TextOverflow.Ellipsis) }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = actions)
    }
}

@Composable
fun AlbumScreen(id: Int) {
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    val nav = LocalNav.current
    val r by load(id) { app.api.album(id) }
    var addAll by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace)) {
        val a = r?.getOrNull()
        if (a == null) { item { IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() }; Loading(r) }; return@LazyColumn }
        item {
            val mins = a.tracks.sumOf { it.durationMs } / 60000
            DetailHeader({ Cover(a.coverHash, 512, Modifier.fillMaxSize(), 20.dp) }, a.tracks.size, "Álbum" + (if (a.tracks.any { it.audio.lossless }) " • lossless" else ""), a.title,
                "${a.artist.name}${a.year?.let { " · $it" } ?: ""} · ${plural(a.tracks.size, "faixa", "faixas")} · ${mins.coerceAtLeast(1)} min") {
                AccentButton("Tocar") { app.hub.playContext(a.tracks, 0, "ÁLBUM • ${a.title}".uppercase()) }
                GhostButton("Aleatório") { app.hub.setShuffle(com.rizetune.app.playback.Shuffle.REAL); app.hub.playContext(a.tracks, -1, "ÁLBUM • ${a.title}".uppercase()) }
                GhostButton("Baixar", color = Rize.Ok) { app.offline.enqueue(a.tracks); app.store.toast.tryEmit("Baixando ${plural(a.tracks.size, "música", "músicas")} no celular") }
                if (a.tracks.any { it.id > 0 }) GhostButton("Adicionar à playlist") { addAll = true }
            }
            if (addAll) PlaylistPicker(a.tracks.filter { it.id > 0 }) { addAll = false }
        }
        itemsIndexed(a.tracks) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(a.tracks, i, "ÁLBUM • ${a.title}".uppercase()) }, showNo = true) }
    }
}

@Composable
fun ArtistScreen(id: Int) {
    val app = App.instance
    val nav = LocalNav.current
    val r by load(id) { app.api.artist(id) }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() }
                Kicker("Artista"); Text(r?.getOrNull()?.name ?: "", style = Type.display); Loading(r)
                SectionHeader("Discografia")
            }
        }
        items(r?.getOrNull()?.albums ?: emptyList()) { a -> AlbumCard(a) { nav.go(Route.Album(a.id)) } }
    }
}

@Composable
fun PlaylistScreen(id: Int) {
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val r by load(id, version) { app.api.playlist(id) }
    val imp by load(id, version) { app.api.playlistImport(id) }
    LaunchedEffect(id) {
        var last = 0L
        app.live.events.collect {
            val t = it.optString("type")
            if ((t == "playlist.updated" || t == "import.progress") && it.optInt("playlistId", id) == id) {
                val now = System.currentTimeMillis(); if (now - last > 1200) { last = now; version++ }   // throttle while an import is filling the list
            }
        }
    }
    var editing by remember { mutableStateOf(false) }
    var arrange by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val pNow = r?.getOrNull()
    val accent = pNow?.color?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() }
    if (editing && pNow != null) PlaylistEditDialog(pNow) { deleted -> editing = false; if (deleted) { app.refresh(); nav.back() } else version++ }
    LazyColumn(Modifier.fillMaxSize().then(if (accent != null) Modifier.background(Brush.verticalGradient(0f to accent.copy(alpha = 0.32f), 0.45f to Color.Transparent)) else Modifier),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace)) {
        val p = r?.getOrNull()
        if (p == null) { item { IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() }; Loading(r) }; return@LazyColumn }
        item {
            DetailHeader({
                Box(Modifier.fillMaxSize().clip(androidx.compose.ui.graphics.RectangleShape).then(if (accent != null) Modifier.border(2.dp, accent, androidx.compose.ui.graphics.RectangleShape) else Modifier)) {
                    if (p.covers.size >= 4) Column { for (rr in 0..1) Row(Modifier.weight(1f)) { for (c in 0..1) Cover(p.covers[rr * 2 + c], 512, Modifier.weight(1f).fillMaxHeight(), 0.dp) } }
                    else Cover(p.covers.firstOrNull(), 512, Modifier.fillMaxSize(), 20.dp)
                }
            }, p.tracks.size, if (p.collaborative) "Playlist · colaborativa" else "Playlist", p.name, "${p.owner} · ${plural(p.tracks.size, "faixa", "faixas")}", p.description, kanji = "選") {
                if (p.tracks.isNotEmpty()) {
                    AccentButton("Tocar") { app.hub.playContext(p.tracks, 0, "PLAYLIST • ${p.name}".uppercase()) }
                    GhostButton("Smart") { app.hub.setShuffle(com.rizetune.app.playback.Shuffle.SMART); app.hub.playContext(p.tracks, -1, "PLAYLIST • ${p.name}".uppercase()) }
                    GhostButton("Baixar", color = Rize.Ok) { app.offline.enqueue(p.tracks); app.store.toast.tryEmit("Baixando ${plural(p.tracks.size, "música", "músicas")} no celular") }
                    GhostButton("Mandar") {
                        app.scope.launch { runCatching { com.rizetune.app.data.Chat.share(playlistId = p.id) }.onSuccess { app.store.toast.tryEmit("Playlist enviada${if (it.isNotEmpty()) " pra $it" else ""}") }.onFailure { app.store.toast.tryEmit(it.message ?: "erro") } }
                    }
                }
                if (p.mine) GhostButton("Editar") { editing = true }
                if (p.canEdit && p.tracks.size > 1) {
                    Box {
                        GhostButton("Ordenar") { sortMenu = true }
                        DropdownMenu(sortMenu, { sortMenu = false }, containerColor = Rize.Elevated, shape = androidx.compose.ui.graphics.RectangleShape) {
                            for ((by, label) in listOf("title" to "Por título", "artist" to "Por artista", "album" to "Por álbum", "added" to "Adicionadas recentemente", "duration" to "Por duração", "reverse" to "Inverter ordem", "shuffle" to "Embaralhar de vez"))
                                DropdownMenuItem({ Text(label, style = Type.title.copy(color = Rize.TextSecondary)) }, {
                                    sortMenu = false
                                    scope.launch { runCatching { app.api.sortPlaylist(p.id, by) }.onFailure { app.store.toast.tryEmit(it.message ?: "erro") }; version++ }
                                })
                        }
                    }
                    GhostButton(if (arrange) "Pronto" else "Organizar", color = if (arrange) Rize.Accent else Rize.TextSecondary) { arrange = !arrange }
                }
            }
        }
        if (com.rizetune.app.data.ServerFeatures.ingest) imp?.getOrNull()?.let { i -> item { ImportCard(i) { version++ } } }
        if (p.tracks.isEmpty() && imp?.getOrNull() == null) item { EmptyState("Playlist vazia. Use ⋯ → “Adicionar à playlist” em qualquer faixa.") }
        itemsIndexed(p.tracks, key = { i, t -> t.entryId ?: i.toLong() }) { i, t ->
            Row(Modifier.animateItem(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(p.tracks, i, "PLAYLIST • ${p.name}".uppercase()) },
                        extra = if (p.collaborative) t.addedBy?.let { "$it" } else null,
                        onRemove = if (p.canEdit && t.entryId != null) ({ scope.launch { runCatching { app.api.removeFromPlaylist(p.id, t.entryId) }; version++ } }) else null)
                }
                if (arrange && t.entryId != null) Column {
                    for ((d, sym) in listOf(-1 to "▲", 1 to "▼")) Box(Modifier.size(34.dp, 26.dp).clip(androidx.compose.ui.graphics.RectangleShape).clickable(enabled = (d < 0 && i > 0) || (d > 0 && i < p.tracks.size - 1)) {
                        scope.launch { runCatching { app.api.shiftInPlaylist(p.id, t.entryId, d) }; version++ }
                    }, contentAlignment = Alignment.Center) { Text(sym, style = Type.title.copy(color = Rize.Accent)) }
                }
            }
        }
    }
}

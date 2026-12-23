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
import com.rizetune.app.data.trServer
import com.rizetune.app.data.albumEn
import com.rizetune.app.data.albumLabel
import com.rizetune.app.data.artistLabel
import com.rizetune.app.Lang
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.data.label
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
        r.isFailure -> EmptyState(tr("Sem conexão com o servidor.\n${r.exceptionOrNull()?.message ?: ""}\nFaixas baixadas continuam em Biblioteca → Offline.", "No connection to the server.\n${r.exceptionOrNull()?.message ?: ""}\nDownloaded songs are still in Library → Offline."))
    }
}

/** Wordmark: RIZE in the text colour + TUNE in the accent; "RizeTune" in Capa. */
val WordmarkStyle get() = Type.h2.copy(fontSize = Type.big(27))
fun wordmark() = if (Look.skin == "capa") buildAnnotatedString { append("RizeTune") } else buildAnnotatedString { append("RIZE"); withStyle(SpanStyle(color = Rize.Kakugan)) { append("TUNE") } }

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
        if (url.isEmpty()) { err = tr("Informe o endereço do seu servidor RizeTune", "Enter the address of your RizeTune server"); return@submit }
        busy = true; err = null
        scope.launch {
            runCatching { app.api.login(url, user.trim(), pass) }
                .onFailure { err = if (it.message == "invalid credentials") tr("Usuário ou senha incorretos", "Wrong username or password") else (it.message ?: tr("Falha de conexão", "Connection failed")) }
            busy = false
        }
    }
    // scrolls instead of squeezing the fields when the keyboard takes half the screen
    BoxWithConstraints(Modifier.fillMaxSize().background(Rize.Void).statusBarsPadding().imePadding()) {
      Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
          horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Column(Modifier.padding(24.dp).inkPanel().padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            EyeBars(Modifier.fillMaxWidth(0.7f).height(64.dp), n = 41)
            Text(wordmark(), style = Type.display.copy(fontSize = Type.big(46)))
            Kicker(tr("Sintonize sua frequência", "Tune in to your frequency"))
            LangChoice(Modifier.padding(vertical = 8.dp))
            val colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Rize.BorderFocus, unfocusedBorderColor = Rize.Border, focusedContainerColor = Rize.Surface, unfocusedContainerColor = Rize.Surface)
            OutlinedTextField(server, { server = it }, label = { Text(tr("Servidor", "Server")) }, placeholder = { Text("https://music.example.com", color = Rize.TextMuted) }, singleLine = true, colors = colors, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(user, { user = it }, label = { Text(tr("Usuário", "Username")) }, singleLine = true, colors = colors, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(pass, { pass = it }, label = { Text(tr("Senha", "Password")) }, singleLine = true, colors = colors, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { submit() }), modifier = Modifier.fillMaxWidth())
            err?.let { Text(it, style = Type.sub.copy(color = Rize.Error)) }
            AccentButton(if (busy) tr("Conectando…", "Connecting…") else tr("Entrar", "Log in"), Modifier.fillMaxWidth()) { submit() }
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
    val greet = when { hour < 5 -> tr("Boa madrugada", "Up late"); hour < 12 -> tr("Bom dia", "Good morning"); hour < 18 -> tr("Boa tarde", "Good afternoon"); else -> tr("Boa noite", "Good evening") }
    fun shuffleAll() { all?.let { app.hub.setShuffle(com.rizetune.app.playback.Shuffle.REAL); app.hub.playContext(it, -1, both("Biblioteca • aleatório", "Library • shuffled")) } }
    // Capa opens with covers: the first shelf of songs leaves the list and becomes the wall
    val wall = if (Look.skin == "capa") feed?.shelves?.firstOrNull { it.tracks.size >= 3 } else null
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = BottomSpace)) {
        item {
            val hello = listOfNotNull(greet, user).joinToString(", ") + " · " + (all?.size?.let { plural(it, tr("faixa", "song"), tr("faixas", "songs")) } ?: tr("— faixas", "— songs"))
            // Kakugan opens with the song, Sintonia with the dial; the page title gives way to the wordmark
            val opening = !all.isNullOrEmpty() && (Look.skin == "kakugan" || Look.skin == "sintonia")
            if (opening) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(wordmark(), style = WordmarkStyle, modifier = Modifier.weight(1f))
                Box(Modifier.clip(CircleShape).clickable { nav.tab(Route.Settings) }) { Avatar(38) }
            } else ScreenTitle(tr("Início", "Home"), hello) {
                Box(Modifier.clip(CircleShape).clickable { nav.tab(Route.Settings) }) { Avatar(38) }
            }
            if (opening && Look.skin == "kakugan") {
                val pick = feed?.shelves?.firstOrNull { it.tracks.isNotEmpty() }
                PosterHero(pick?.tracks?.first() ?: all?.firstOrNull()) { pick?.let { app.hub.playContext(it.tracks, 0, it.name) } ?: all?.let { app.hub.playContext(it, 0, both("Biblioteca", "Library")) } }
            }
            if (opening && Look.skin == "sintonia") Dial(listOf(Station(tr("Tudo", "Everything"), both("Biblioteca • aleatório", "Library • shuffled")) { shuffleAll() }) + feed?.shelves.orEmpty().flatMap { s ->
                if (s.mixes.isNotEmpty()) s.mixes.map { m -> Station(m.short.text, m.source) { playMix(m) } }
                else listOf(Station(s.title, s.name) { app.hub.playContext(s.tracks, -1, s.name) })
            })
            wall?.let { s -> CoverWall(s.tracks) { i -> app.hub.playContext(s.tracks, i, s.name) } }
            // two clear actions: shuffle the whole collection, or a Smart Radio seeded by what is playing
            FlowRow(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // under Kakugan's poster the main button is the poster's own
                if (opening && Look.skin == "kakugan") GhostButton(tr("Aleatório", "Shuffle")) { shuffleAll() } else AccentButton(tr("Aleatório", "Shuffle")) { shuffleAll() }
                GhostButton("Smart Radio") { (ui.track ?: all?.randomOrNull())?.let { app.hub.startRadio(it) } }
                if (com.rizetune.app.data.ServerFeatures.ingest) GhostButton(tr("Importar", "Import")) { app.store.sharedLink.value = "" }
            }
            WeatherCard()
        }
        val f = feed
        if (f != null && f.firstRun && !all.isNullOrEmpty()) item { FirstRunCard(all) }
        f?.shelves?.filter { it !== wall }?.forEach { s ->
            val sub = if (s.key == "grades") tr("Suas notas ${Grades.info(4, Rize.side)?.short ?: ""} para cima", "Your songs rated ${Grades.info(4, Rize.side)?.short ?: ""} and up") else s.sub
            item(key = "sh-${s.key}") {
                ShelfHead(s.title, sub) { s.mixes.firstOrNull()?.let(::playMix) ?: app.hub.playContext(s.tracks, -1, s.name) }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (s.mixes.isNotEmpty()) items(s.mixes, key = { it.key }) { m -> MixCard(m) { playMix(m) } }
                    else itemsIndexed(s.tracks, key = { i, t -> "$i:${t.id}" }) { i, t ->
                        ShelfTrackCard(t, grades[t.id], ui.track?.id == t.id) { app.hub.playContext(s.tracks, i, s.name) }
                    }
                }
            }
        }
        if (pls.isNotEmpty()) {
            item { SectionHeader(tr("Suas playlists", "Your playlists"), tr("Ver tudo", "See all")) { nav.go(Route.Library("playlists")) } }
            item { LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(pls.take(8)) { p -> PlaylistCard(p, Modifier.width(140.dp)) { nav.go(Route.Playlist(p.id)) } } } }
        }
        val r = data
        if (r == null || r.isFailure) item { Loading(r) }
        r?.getOrNull()?.let { (albums, _) ->
            item { SectionHeader(tr("No acervo", "In the library"), tr("Ver tudo", "See all")) { nav.go(Route.Library("albums")) } }
            item { LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(albums.take(20)) { a -> AlbumCard(a, Modifier.width(140.dp)) { nav.go(Route.Album(a.id)) } } } }
            if (albums.isEmpty()) item { EmptyState(tr("Biblioteca vazia. Use Buscar para trazer músicas para a rádio.", "The library is empty. Use Search to bring music to the radio.")) }
        }
    }
}

private fun playMix(m: Mix) = App.instance.hub.playContext(m.tracks, -1, m.source)

/** No history yet: what Início will do, and two ways to start. */
@Composable
private fun FirstRunCard(all: List<Track>) {
    val app = App.instance
    val nav = LocalNav.current
    Column(Modifier.padding(top = 24.dp).fillMaxWidth().inkPanel().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Kicker(tr("Feito para você", "Made for you"))
        Text(tr("Esta página aprende com você", "This page learns from you"), style = Type.h2)
        Text(tr("Toque algumas músicas, curta as que gostar e dê notas. Depois de poucas faixas aparecem aqui seus mixes, as mais tocadas e o que vale redescobrir.", "Play some songs, like the ones you enjoy and rate them. After a few songs, your mixes, your most played and what's worth rediscovering show up here."), style = Type.sub)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton(tr("Começar com Smart Shuffle", "Start with Smart Shuffle")) {
                app.hub.setShuffle(com.rizetune.app.playback.Shuffle.SMART); app.hub.playContext(all, -1, both("Biblioteca • Smart Shuffle", "Library • Smart Shuffle"))
            }
            GhostButton(tr("Buscar uma música", "Search for a song")) { nav.tab(Route.Search) }
        }
    }
}

@Composable
private fun ShelfHead(title: String, sub: String?, onPlay: () -> Unit) = Column {
    SectionHeader(title, tr("Tocar", "Play"), onPlay)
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
            Text(t.artist.label, style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A mix: a mosaic of its covers, tagged MIX (or AGORA for the time-of-day mix); tap plays it as a context. */
@Composable
private fun MixCard(m: Mix, onPlay: () -> Unit) {
    val haptic = rememberHaptic()
    val covers = remember(m) { m.tracks.mapNotNull { it.album.coverHash }.distinct().take(4) }
    Column(Modifier.width(152.dp).clip(Corner).clickable { haptic(Haptic.Tick); onPlay() }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            if (covers.size >= 4) Column { for (r in 0..1) Row(Modifier.weight(1f)) { for (c in 0..1) Cover(covers[r * 2 + c], 128, Modifier.weight(1f).fillMaxHeight()) } }
            else Cover(covers.firstOrNull(), 512, Modifier.fillMaxSize())
            Text(if (m.daypart != null) tr("Agora", "Now") else "Mix", style = Type.tech.copy(color = Rize.OnAccent, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                modifier = Modifier.align(Alignment.TopStart).clip(Corner).background(Rize.KakuganBtn).padding(horizontal = 8.dp, vertical = 3.dp))
        }
        Column {
            Text(m.title, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(tr("${m.sub} · ${plural(m.tracks.size, "faixa", "faixas")}", "${m.sub} · ${plural(m.tracks.size, "song", "songs")}"), style = Type.sub, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun AlbumCard(a: Album, modifier: Modifier = Modifier, onClick: () -> Unit) = Column(modifier.clickable { onClick() }.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Cover(a.coverHash, 512, Modifier.fillMaxWidth().aspectRatio(1f).inkPanel())
    Column { Text(albumLabel(a.title), style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis); Text((a.artist.label + (a.year?.let { " · $it" } ?: "")), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

@Composable
fun PlaylistCard(p: Playlist, modifier: Modifier = Modifier, onClick: () -> Unit) = Column(modifier.clickable { onClick() }.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val accent = p.color?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() }
    Box(Modifier.fillMaxWidth().aspectRatio(1f).inkPanel().then(if (accent != null) Modifier.border(2.dp, accent, Corner) else Modifier)) {
        if (p.covers.size >= 4) Column { for (r in 0..1) Row(Modifier.weight(1f)) { for (c in 0..1) Cover(p.covers[r * 2 + c], 128, Modifier.weight(1f).fillMaxHeight(), androidx.compose.ui.graphics.RectangleShape) } }
        else Cover(p.covers.firstOrNull(), 512, Modifier.fillMaxSize())
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (p.collaborative) Mark(Rize.Accent2, 6.dp)
        Text(p.name, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Text(tr("${plural(p.trackCount, "faixa", "faixas")} · ${p.owner}", "${plural(p.trackCount, "song", "songs")} · ${p.owner}"), style = Type.sub, maxLines = 1)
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
                "track.ready" -> { jobs.remove(dz); done[dz] = m.getInt("trackId"); haptic(Haptic.Success); app.store.toast.tryEmit(tr("Pronto na rádio", "Ready on the radio")) }
                "ingest.error" -> { jobs.remove(dz); app.store.toast.tryEmit(tr("Falha: ${m.optString("error")}", "Failed: ${trServer(m.optString("error"))}")) }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = BottomSpace)) {
        item {
            ScreenTitle(tr("Buscar", "Search"), tr("Música, artista, álbum ou um link de playlist", "Song, artist, album or a playlist link"))
            OutlinedTextField(q, { q = it }, placeholder = { Text(tr("Música, artista ou álbum…", "Song, artist or album…")) }, singleLine = true, shape = Corner, modifier = Modifier.fillMaxWidth(),
                leadingIcon = { Icon(Ico.Search, null, tint = Rize.TextMuted) },
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Rize.BorderFocus, unfocusedBorderColor = Rize.Border, focusedContainerColor = Rize.Surface, unfocusedContainerColor = Rize.Surface))
        }
        if (ingest && com.rizetune.app.data.VIDEO_LINK.containsMatchIn(q) && !com.rizetune.app.data.PLAYLIST_LINK.containsMatchIn(q)) item {
            Column(Modifier.fillMaxWidth().padding(top = 16.dp).clip(Corner).border(1.dp, Rize.BorderFocus, Corner).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("Link de vídeo", "Video link"), style = Type.tech.copy(color = Rize.Accent))
                Text(tr("Tocar este vídeo e guardar a música no servidor?", "Play this video and keep the song on the server?"), style = Type.sub)
                AccentButton(tr("▶ Tocar este vídeo", "▶ Play this video")) { app.store.sharedVideo.value = q.trim() }
            }
        }
        if (ingest && com.rizetune.app.data.PLAYLIST_LINK.containsMatchIn(q)) item {
            Column(Modifier.fillMaxWidth().padding(top = 16.dp).clip(Corner).border(1.dp, Rize.BorderFocus, Corner).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("Link de playlist detectado", "Playlist link found"), style = Type.tech.copy(color = Rize.Accent))
                Text(tr("Importar como playlist e baixar as músicas para o servidor?", "Import it as a playlist and download the songs to the server?"), style = Type.sub)
                AccentButton(tr("Importar playlist", "Import playlist")) { app.store.sharedLink.value = q.trim() }
            }
        }
        local?.let { r ->
            if (r.tracks.isNotEmpty()) {
                item { SectionHeader(tr("No acervo · local", "In the library · local")) }
                itemsIndexed(r.tracks.take(10)) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playWithRadio(t) }) }
            }
        }
        if (q.isNotBlank() && ingest) {
            if (disc.isNotEmpty() || discErr != null) item { SectionHeader(tr("Tocar agora", "Play now")) }
            discErr?.let { item { Text(it, style = Type.sub.copy(color = Rize.Error)) } }
            items(disc, key = { it.deezerId }) { d ->
                var listening by remember { mutableStateOf(false) }
                val listen = {
                    haptic(Haptic.Light); listening = true
                    scope.launch {
                        runCatching { app.api.listen(d.deezerId) }
                            .onSuccess { app.hub.playWithRadio(it); app.store.toast.tryEmit(if (it.remote) tr("Streaming · nada é salvo", "Streaming · nothing is saved") else tr("Já estava no acervo", "Already in the library")) }
                            .onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) }
                        listening = false
                    }
                    Unit
                }
                Row(Modifier.fillMaxWidth().clip(Corner).clickable(enabled = !listening) { listen() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(46.dp).clip(Corner).background(Rize.Elevated)) { AsyncImage(d.cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
                    Column(Modifier.weight(1f)) {
                        Text(d.title, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(jobs[d.deezerId]?.third?.let(::trServer) ?: "${d.artist} · ${d.album}", style = if (jobs.containsKey(d.deezerId)) Type.tech.copy(color = Rize.Accent) else Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val trackId = d.inLibrary ?: done[d.deezerId]
                    val job = jobs[d.deezerId]
                    Box(Modifier.size(40.dp).clip(Corner).border(1.dp, Rize.Border, Corner), contentAlignment = Alignment.Center) {
                        if (listening) Countdown(compact = true)
                        else Icon(Ico.Play, tr("Ouvir sem baixar", "Listen without downloading"), tint = Rize.Text, modifier = Modifier.size(18.dp))
                    }
                    if (trackId != null) Mark(Rize.Ok, 8.dp) // already on the server
                }
            }
            // YouTube results: rare songs, covers, versions the catalog doesn't know
            if (yt.isNotEmpty()) item { SectionHeader(tr("Vídeos e versões", "Videos and versions")) }
            items(yt, key = { "yt" + it.optString("videoId") }) { v ->
                var busy by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clip(Corner).clickable(enabled = !busy) {
                    busy = true; haptic(Haptic.Light)
                    scope.launch {
                        runCatching { app.api.listenUrl(v.getString("url"), v.optString("title"), v.optString("artist"), v.optLong("durationMs").takeIf { it > 0 }) }
                            .onSuccess { app.hub.playWithRadio(it) }.onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) }
                        busy = false
                    }
                }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.width(72.dp).height(46.dp).clip(Corner).background(Rize.Elevated)) { AsyncImage(v.optString("thumb"), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
                    Column(Modifier.weight(1f)) {
                        Text(v.optString("rawTitle"), style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(v.optString("channel") + (v.optLong("durationMs").takeIf { it > 0 }?.let { " · " + fmt(it) } ?: ""), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (!v.isNull("inLibrary")) Mark(Rize.Ok, 8.dp)
                    Box(Modifier.size(40.dp).clip(Corner).border(1.dp, Rize.Border, Corner), contentAlignment = Alignment.Center) {
                        if (busy) Countdown(compact = true) else Icon(Ico.Play, tr("Tocar", "Play"), tint = Rize.Text, modifier = Modifier.size(18.dp))
                    }
                }
            }
            // YouTube playlists, apart from the songs: listen now (streaming) or import
            if (ytPl.isNotEmpty()) item { SectionHeader(tr("Playlists da internet", "Playlists from the internet")) }
            items(ytPl, key = { "pl" + it.optString("listId") }) { pl ->
                var busy by remember { mutableStateOf(false) }
                val play = {
                    if (!busy) {
                        busy = true; haptic(Haptic.Light)
                        scope.launch {
                            runCatching { app.api.youtubePlaylist(pl.getString("listId")) }
                                .onSuccess { if (it.isEmpty()) app.store.toast.tryEmit(tr("Playlist vazia ou privada", "The playlist is empty or private")) else { app.hub.playContext(it, -1, both("Playlist • ${pl.optString("title")}")); app.store.toast.tryEmit(tr("${it.size} faixas na fila · streaming", "${it.size} songs queued · streaming")) } }
                                .onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) }
                            busy = false
                        }
                    }
                    Unit
                }
                Row(Modifier.fillMaxWidth().clip(Corner).clickable { play() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.width(72.dp).height(46.dp).clip(Corner).background(Rize.Elevated)) {
                        AsyncImage(pl.optString("thumb").ifEmpty { null }, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(26.dp).background(Color.Black.copy(alpha = 0.65f)), contentAlignment = Alignment.Center) {
                            Text("≡", style = Type.title.copy(color = Bone))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(pl.optString("title"), style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("Playlist · " + pl.optString("channel") + (pl.optInt("count", 0).takeIf { it > 0 }?.let { " · " + plural(it, tr("faixa", "song"), tr("faixas", "songs")) } ?: ""), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.size(40.dp).clip(Corner).border(1.dp, Rize.Border, Corner).clickable { haptic(Haptic.Light); app.store.sharedLink.value = pl.getString("url") }, contentAlignment = Alignment.Center) {
                        Icon(Ico.Download, tr("Importar", "Import"), tint = Rize.Kakugan, modifier = Modifier.size(20.dp))
                    }
                    Box(Modifier.size(40.dp).clip(Corner).border(1.dp, Rize.Border, Corner), contentAlignment = Alignment.Center) {
                        if (busy) Countdown(compact = true) else Icon(Ico.Play, tr("Ouvir playlist", "Play playlist"), tint = Rize.Text, modifier = Modifier.size(18.dp))
                    }
                }
            }
        } else if (q.isBlank()) item { EmptyState(if (ingest) tr("Busque no seu acervo — ou cace músicas novas\nna web com o Caçar do servidor.", "Search your library, or bring in new songs\nfrom the web with your server's Hunt.") else tr("Busque no seu acervo.", "Search your library.")) }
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
        ScreenTitle(tr("Biblioteca", "Library"), tr("Álbuns, playlists, curtidas e faixas", "Albums, playlists, likes and songs"))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 10.dp)) {
            item { MChip(tr("Baixadas", "Downloaded"), tab == "offline", Rize.Ok) { tab = "offline" } }
            item { MChip("Playlists", tab == "playlists") { tab = "playlists" } }
            item { MChip(tr("Álbuns", "Albums"), tab == "albums") { tab = "albums" } }
            item { MChip(tr("Curtidas", "Liked songs"), tab == "liked", Rize.Accent2) { tab = "liked" } }
            item { MChip(tr("Notas", "Ratings"), tab == "grades") { tab = "grades" } }
            item { MChip(tr("No aparelho", "On this device"), tab == "device", Rize.Ok) { tab = "device" } }
            item { MChip(tr("Minhas músicas", "My songs"), tab == "mine") { tab = "mine" } }
            item { MChip(tr("Artistas", "Artists"), tab == "artists") { tab = "artists" } }
            item { MChip(tr("Faixas", "Songs"), tab == "tracks") { tab = "tracks" } }
        }
        when (tab) {
            "offline" -> {
                val list = offline.values.map { it.track }.sortedBy { it.artist.name.lowercase() }
                LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) {
                    item {
                        Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (list.isNotEmpty()) AccentButton(tr("Tocar offline", "Play offline")) { app.hub.playContext(list, -1, both("Offline")) }
                            Text(tr("${plural(list.size, "faixa", "faixas")} • ${"%.1f".format(Lang.locale, app.offline.totalBytes() / 1e6)} MB${if (prog.isNotEmpty()) " • baixando ${prog.size}" else ""}", "${plural(list.size, "song", "songs")} • ${"%.1f".format(Lang.locale, app.offline.totalBytes() / 1e6)} MB${if (prog.isNotEmpty()) " • downloading ${prog.size}" else ""}"), style = Type.tech.copy(color = Rize.Ok))
                        }
                    }
                    if (list.isEmpty()) item { EmptyState(tr("Nada baixado no celular ainda.\nUse “Baixar” em álbuns e playlists, ou ⋯ → Baixar no celular.", "Nothing downloaded to your phone yet.\nUse “Download” on albums and playlists, or ⋯ → Download to phone.")) }
                    itemsIndexed(list) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(list, i, both("Offline")) }) }
                }
            }
            "playlists" -> LazyVerticalGrid(GridCells.Adaptive(150.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp), contentPadding = PaddingValues(bottom = BottomSpace)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    var c by remember { mutableStateOf(false) }
                    var imp by remember { mutableStateOf(false) }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { AccentButton(tr("Importar playlist", "Import playlist")) { imp = true }; GhostButton(tr("Nova", "New")) { c = true } }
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
                    Row(Modifier.fillMaxWidth().clip(Corner).clickable { nav.go(Route.Artist(a.id)) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(46.dp).clip(CircleShape).background(Rize.Elevated), contentAlignment = Alignment.Center) { Text(a.name.take(1).uppercase(), style = Type.h2.copy(color = Rize.Accent)) }
                        Column { Text(artistLabel(a.name), style = Type.title); Text(plural(a.albumCount, tr("álbum", "album"), tr("álbuns", "albums")), style = Type.tech) }
                    } } } } }
            "device" -> DeviceMusicTab()
            "grades" -> GradesTab()
            "mine" -> { val r by load { app.api.uploads() }
                Loading(r)
                r?.getOrNull()?.let { list -> LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) {
                    item { Text(tr("Músicas que você enviou. Para enviar: aba “No aparelho” → ⋯ → Enviar ao servidor (ou “Enviar todas”), ou arraste arquivos no site.", "Songs you uploaded. To upload: “On this device” tab → ⋯ → Upload to server (or “Upload all”), or drop files on the website."), style = Type.sub, modifier = Modifier.padding(bottom = 12.dp)) }
                    if (list.isEmpty()) item { EmptyState(tr("Você ainda não enviou músicas.", "You haven't uploaded any songs yet.")) }
                    itemsIndexed(list) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(list, i, both("Minhas músicas", "My songs")) }) }
                } } }
            "liked", "tracks" -> { val liked by app.store.likes.collectAsState(); val r by load(tab, if (tab == "liked") liked else null) { if (tab == "liked") app.api.likes() else app.api.tracks() }   // re-read when a heart changes anywhere
                Loading(r)
                r?.getOrNull()?.let { list -> LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) {
                    item { Row(Modifier.padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (list.isNotEmpty()) { AccentButton(tr("Tocar", "Play")) { app.hub.playContext(list, 0, if (tab == "liked") both("Curtidas", "Liked songs") else both("Biblioteca", "Library")) }; GhostButton(tr("Baixar", "Download"), color = Rize.Ok) { app.offline.enqueue(list) } }
                        Text(plural(list.size, tr("faixa", "song"), tr("faixas", "songs")), style = Type.tech) } }
                    if (list.isEmpty()) item { EmptyState(if (tab == "liked") tr("Nenhuma curtida ainda.", "No liked songs yet.") else tr("Sem faixas.", "No songs.")) }
                    itemsIndexed(list) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(list, i, if (tab == "liked") both("Curtidas", "Liked songs") else both("Biblioteca", "Library")) }) }
                } } }
        }
    }
}

// ---------------------------------------------------------------- detail screens
/** Album / playlist page: the cover, what it is, its title and the actions. */
@Composable
private fun DetailHeader(cover: @Composable () -> Unit, kicker: String, title: String, sub: String, about: String? = null,
                         actions: @Composable FlowRowScope.() -> Unit) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() }
        Box(Modifier.padding(start = 4.dp).fillMaxWidth(0.6f).aspectRatio(1f)
            .clip(Corner).background(Rize.Elevated)) { cover() }
        Column { Kicker(kicker); ScreenTitle(title, sub, size = if (title.length > 16) 32 else 42) }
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
        if (a == null) { item { IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() }; Loading(r) }; return@LazyColumn }
        item {
            val mins = a.tracks.sumOf { it.durationMs } / 60000
            DetailHeader({ Cover(a.coverHash, 512, Modifier.fillMaxSize()) }, tr("Álbum", "Album") + (if (a.tracks.any { it.audio.lossless }) " • lossless" else ""), albumLabel(a.title),
                tr("${a.artist.label}${a.year?.let { " · $it" } ?: ""} · ${plural(a.tracks.size, "faixa", "faixas")} · ${mins.coerceAtLeast(1)} min", "${a.artist.label}${a.year?.let { " · $it" } ?: ""} · ${plural(a.tracks.size, "song", "songs")} · ${mins.coerceAtLeast(1)} min")) {
                AccentButton(tr("Tocar", "Play")) { app.hub.playContext(a.tracks, 0, both("Álbum • ${a.title}", "Album • ${albumEn(a.title)}")) }
                GhostButton(tr("Aleatório", "Shuffle")) { app.hub.setShuffle(com.rizetune.app.playback.Shuffle.REAL); app.hub.playContext(a.tracks, -1, both("Álbum • ${a.title}", "Album • ${albumEn(a.title)}")) }
                GhostButton(tr("Baixar", "Download"), color = Rize.Ok) { app.offline.enqueue(a.tracks); app.store.toast.tryEmit(tr("Baixando ${plural(a.tracks.size, "música", "músicas")} no celular", "Downloading ${plural(a.tracks.size, "song", "songs")} to your phone")) }
                if (a.tracks.any { it.id > 0 }) GhostButton(tr("Adicionar à playlist", "Add to playlist")) { addAll = true }
            }
            if (addAll) PlaylistPicker(a.tracks.filter { it.id > 0 }) { addAll = false }
        }
        itemsIndexed(a.tracks) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(a.tracks, i, both("Álbum • ${a.title}", "Album • ${albumEn(a.title)}")) }, showNo = true) }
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
                IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() }
                Kicker(tr("Artista", "Artist")); Text(r?.getOrNull()?.name?.let(::artistLabel) ?: "", style = Type.display); Loading(r)
                SectionHeader(tr("Discografia", "Discography"))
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
        if (p == null) { item { IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() }; Loading(r) }; return@LazyColumn }
        item {
            DetailHeader({
                Box(Modifier.fillMaxSize().clip(Corner).then(if (accent != null) Modifier.border(2.dp, accent, Corner) else Modifier)) {
                    if (p.covers.size >= 4) Column { for (rr in 0..1) Row(Modifier.weight(1f)) { for (c in 0..1) Cover(p.covers[rr * 2 + c], 512, Modifier.weight(1f).fillMaxHeight(), androidx.compose.ui.graphics.RectangleShape) } }
                    else Cover(p.covers.firstOrNull(), 512, Modifier.fillMaxSize())
                }
            }, if (p.collaborative) tr("Playlist · colaborativa", "Playlist · collaborative") else "Playlist", p.name, tr("${p.owner} · ${plural(p.tracks.size, "faixa", "faixas")}", "${p.owner} · ${plural(p.tracks.size, "song", "songs")}"), p.description) {
                if (p.tracks.isNotEmpty()) {
                    AccentButton(tr("Tocar", "Play")) { app.hub.playContext(p.tracks, 0, both("Playlist • ${p.name}")) }
                    GhostButton("Smart") { app.hub.setShuffle(com.rizetune.app.playback.Shuffle.SMART); app.hub.playContext(p.tracks, -1, both("Playlist • ${p.name}")) }
                    GhostButton(tr("Baixar", "Download"), color = Rize.Ok) { app.offline.enqueue(p.tracks); app.store.toast.tryEmit(tr("Baixando ${plural(p.tracks.size, "música", "músicas")} no celular", "Downloading ${plural(p.tracks.size, "song", "songs")} to your phone")) }
                    GhostButton(tr("Mandar", "Send")) {
                        app.scope.launch { runCatching { com.rizetune.app.data.Chat.share(playlistId = p.id) }.onSuccess { app.store.toast.tryEmit(tr("Playlist enviada${if (it.isNotEmpty()) " pra $it" else ""}", "Playlist sent${if (it.isNotEmpty()) " to $it" else ""}")) }.onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) } }
                    }
                }
                if (p.mine) GhostButton(tr("Editar", "Edit")) { editing = true }
                if (p.canEdit && p.tracks.size > 1) {
                    Box {
                        GhostButton(tr("Ordenar", "Sort")) { sortMenu = true }
                        DropdownMenu(sortMenu, { sortMenu = false }, containerColor = Rize.Elevated, shape = Corner) {
                            for ((by, label) in listOf("title" to tr("Por título", "By title"), "artist" to tr("Por artista", "By artist"), "album" to tr("Por álbum", "By album"), "added" to tr("Adicionadas recentemente", "Recently added"), "duration" to tr("Por duração", "By length"), "reverse" to tr("Inverter ordem", "Reverse order"), "shuffle" to tr("Embaralhar de vez", "Shuffle for good")))
                                DropdownMenuItem({ Text(label, style = Type.title.copy(color = Rize.TextSecondary)) }, {
                                    sortMenu = false
                                    scope.launch { runCatching { app.api.sortPlaylist(p.id, by) }.onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) }; version++ }
                                })
                        }
                    }
                    GhostButton(if (arrange) tr("Pronto", "Done") else tr("Organizar", "Organize"), color = if (arrange) Rize.Accent else Rize.TextSecondary) { arrange = !arrange }
                }
            }
        }
        if (com.rizetune.app.data.ServerFeatures.ingest) imp?.getOrNull()?.let { i -> item { ImportCard(i) { version++ } } }
        if (p.tracks.isEmpty() && imp?.getOrNull() == null) item { EmptyState(tr("Playlist vazia. Use ⋯ → “Adicionar à playlist” em qualquer faixa.", "This playlist is empty. Use ⋯ → “Add to playlist” on any song.")) }
        itemsIndexed(p.tracks, key = { i, t -> t.entryId ?: i.toLong() }) { i, t ->
            Row(Modifier.animateItem(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(p.tracks, i, both("Playlist • ${p.name}")) },
                        extra = if (p.collaborative) t.addedBy?.let { "$it" } else null,
                        onRemove = if (p.canEdit && t.entryId != null) ({ scope.launch { runCatching { app.api.removeFromPlaylist(p.id, t.entryId) }; version++ } }) else null)
                }
                if (arrange && t.entryId != null) Column {
                    for ((d, sym) in listOf(-1 to "▲", 1 to "▼")) Box(Modifier.size(34.dp, 26.dp).clip(Corner).clickable(enabled = (d < 0 && i > 0) || (d > 0 && i < p.tracks.size - 1)) {
                        scope.launch { runCatching { app.api.shiftInPlaylist(p.id, t.entryId, d) }; version++ }
                    }, contentAlignment = Alignment.Center) { Text(sym, style = Type.title.copy(color = Rize.Accent)) }
                }
            }
        }
    }
}

package com.rizetune.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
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
import com.rizetune.app.data.HomeFeed
import com.rizetune.app.data.Mix
import com.rizetune.app.data.Playlist
import com.rizetune.app.data.Track
import com.rizetune.app.data.catching
import com.rizetune.app.data.friendlyError
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
        r.isFailure -> EmptyState("Não consegui ler as músicas do aparelho.\n${r.exceptionOrNull()?.message ?: ""}")
    }
}

/** Wordmark: RIZE in the text colour + TUNE in the accent; "RizeTune" in Capa. */
val WordmarkStyle get() = Type.h2.copy(fontSize = Type.big(27))
fun wordmark() = if (Look.skin == "capa") buildAnnotatedString { append("RizeTune") } else buildAnnotatedString { append("RIZE"); withStyle(SpanStyle(color = Rize.Kakugan)) { append("TUNE") } }

@Composable
fun gradientTitle(plain: String, accent: String) = buildAnnotatedString {
    append(plain); withStyle(SpanStyle(color = Rize.Kakugan)) { append(accent) }
}

// ---------------------------------------------------------------- permission gate (replaces login: there is no account)
private val audioPerm = if (android.os.Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO else android.Manifest.permission.READ_EXTERNAL_STORAGE
private val permGranted = mutableStateOf<Boolean?>(null)

@Composable
fun rememberAudioPermission(): Boolean {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    if (permGranted.value == null) permGranted.value = ctx.checkSelfPermission(audioPerm) == android.content.pm.PackageManager.PERMISSION_GRANTED
    return permGranted.value == true
}

@Composable
fun PermissionScreen() {
    val app = App.instance
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var denied by remember { mutableStateOf(false) }
    // Android 8–9 also need WRITE_EXTERNAL_STORAGE to save downloads into Music/RizeTune: asked together (same group, one dialog)
    val perms = if (android.os.Build.VERSION.SDK_INT <= 28) arrayOf(audioPerm, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) else arrayOf(audioPerm)
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[audioPerm] == true) { permGranted.value = true; app.rescan() } else denied = true
    }
    Box(Modifier.fillMaxSize().background(Rize.Void).statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(24.dp).inkPanel().padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            EyeBars(Modifier.fillMaxWidth(0.7f).height(64.dp), n = 41)
            Text(wordmark(), style = Type.display.copy(fontSize = Type.big(46)))
            Kicker("edição local • sem conta • sem servidor")
            Text("Toca as músicas que já estão no seu celular. Nada é enviado para lugar nenhum — curtidas, playlists e histórico ficam só aqui.",
                style = Type.sub.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center))
            AccentButton("Permitir acesso às músicas", Modifier.fillMaxWidth()) { ask.launch(perms) }
            if (denied) {
                Text("Sem essa permissão o app não enxerga suas músicas.", style = Type.sub.copy(color = Rize.Error))
                GhostButton("Abrir configurações do app") {
                    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${ctx.packageName}")))
                }
            }
        }
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        if (ctx.checkSelfPermission(audioPerm) == android.content.pm.PackageManager.PERMISSION_GRANTED && permGranted.value != true) { permGranted.value = true; app.rescan() }
        onPauseOrDispose { }
    }
}

// ---------------------------------------------------------------- Início (Home)
/** The last shelves computed: shown at once when Início comes back, while fresh ones are ranked. */
private var lastFeed: HomeFeed? = null

@Composable
fun HomeScreen() {
    val app = App.instance
    val nav = LocalNav.current
    val ui by app.hub.ui.collectAsState()
    val pls by app.store.playlists.collectAsState()
    val likes by app.store.likes.collectAsState()
    val grades by app.store.grades.collectAsState()
    val lib by app.store.libraryVersion.collectAsState()
    val plays by app.api.playsVersion.collectAsState()
    val data by load { app.api.recentlyAdded() to app.api.tracks() }
    var feed by remember { mutableStateOf(lastFeed) }
    // ranked off the main thread (Api.home), again whenever the library, the history, likes or grades change;
    // a burst of changes restarts the wait, so only the last one is ranked (a cancelled run stops between shelves)
    LaunchedEffect(lib, plays, likes, grades) {
        if (feed != null) kotlinx.coroutines.delay(300)
        catching { app.api.home() }.onSuccess { lastFeed = it; feed = it }
    }
    val prof by ProfileStore.profile
    val user = prof?.displayName?.takeIf { it.isNotBlank() }
    val hour = LocalTime.now().hour
    val greet = when { hour < 5 -> "Boa madrugada"; hour < 12 -> "Bom dia"; hour < 18 -> "Boa tarde"; else -> "Boa noite" }
    val all = data?.getOrNull()?.second
    fun shuffleAll() { all?.let { app.hub.playContext(it, -1, "Biblioteca • aleatório", shuffle = com.rizetune.app.playback.Shuffle.REAL) } }
    // Capa opens with covers: the first shelf of songs leaves the list and becomes the wall
    val wall = if (Look.skin == "capa") feed?.shelves?.firstOrNull { it.tracks.size >= 3 } else null
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = BottomSpace)) {
        item {
            val hello = listOfNotNull(greet, user).joinToString(", ") + " · " + (all?.size?.let { plural(it, "faixa", "faixas") } ?: "— faixas")
            // Kakugan opens with the song, Sintonia with the dial; the page title gives way to the wordmark
            val opening = !all.isNullOrEmpty() && (Look.skin == "kakugan" || Look.skin == "sintonia")
            if (opening) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(wordmark(), style = WordmarkStyle, modifier = Modifier.weight(1f))
                Box(Modifier.clip(CircleShape).clickable { nav.tab(Route.Settings) }) { Avatar(38) }
            } else ScreenTitle("Início", hello) {
                Box(Modifier.clip(CircleShape).clickable { nav.tab(Route.Settings) }) { Avatar(38) }
            }
            if (opening && Look.skin == "kakugan") {
                val pick = feed?.shelves?.firstOrNull { it.tracks.isNotEmpty() }
                PosterHero(pick?.tracks?.first() ?: all?.firstOrNull()) { pick?.let { app.hub.playContext(it.tracks, 0, it.title) } ?: all?.let { app.hub.playContext(it, 0, "Biblioteca") } }
            }
            if (opening && Look.skin == "sintonia") Dial(listOf(Station("Tudo", "Biblioteca • aleatório") { shuffleAll() }) + feed?.shelves.orEmpty().flatMap { s ->
                if (s.mixes.isNotEmpty()) s.mixes.map { m -> Station(m.title.removePrefix("Mix de "), mixSource(m)) { playMix(m) } }
                else listOf(Station(s.title, s.title) { app.hub.playContext(s.tracks, -1, s.title) })
            })
            wall?.let { s -> CoverWall(s.tracks) { i -> app.hub.playContext(s.tracks, i, s.title) } }
            // two clear actions: shuffle the whole collection, or a Smart Radio seeded by what is playing
            // (the Smart Shuffle mode is still one tap away on the Now Playing shuffle button)
            FlowRow(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // under Kakugan's poster the main button is the poster's own
                if (opening && Look.skin == "kakugan") GhostButton("Aleatório") { shuffleAll() } else AccentButton("Aleatório") { shuffleAll() }
                GhostButton("Smart Radio") { (ui.track ?: all?.randomOrNull())?.let { app.hub.startRadio(it) } }
                GhostButton("⇣ Importar playlist") { ImportState.open() }
            }
            WeatherCard()
        }
        val f = feed
        if (f != null && f.firstRun && !all.isNullOrEmpty()) item { FirstRunCard(all) }
        f?.shelves?.filter { it !== wall }?.forEach { s ->
            val sub = if (s.key == "grades") "Suas notas ${GradeScale.short(4)} para cima" else s.sub
            item(key = "sh-${s.key}") {
                ShelfHead(s.title, sub) { s.mixes.firstOrNull()?.let(::playMix) ?: app.hub.playContext(s.tracks, -1, s.title) }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (s.mixes.isNotEmpty()) items(s.mixes, key = { it.key }) { m -> MixCard(m) { playMix(m) } }
                    else itemsIndexed(s.tracks, key = { i, t -> "$i:${t.id}" }) { i, t ->
                        ShelfTrackCard(t, grades[t.id], ui.track?.id == t.id) { app.hub.playContext(s.tracks, i, s.title) }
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
            item { SectionHeader("Adicionados recentemente", "Ver tudo") { nav.go(Route.Library("albums")) } }
            item { LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(albums.take(20)) { a -> AlbumCard(a, Modifier.width(140.dp)) { nav.go(Route.Album(a.id)) } } } }
            if (albums.isEmpty()) item { EmptyState("Nenhuma música encontrada no aparelho.\nCopie MP3/FLAC/M4A para a pasta Music do celular — elas aparecem aqui sozinhas.") }
        }
    }
}

private fun mixSource(m: Mix) = "Mix • ${m.title.removePrefix("Mix de ")}"
private fun playMix(m: Mix) = App.instance.hub.playContext(m.tracks, -1, mixSource(m))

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
            AccentButton("Começar com Smart Shuffle") { app.hub.playContext(all, -1, "Biblioteca • Smart Shuffle", shuffle = com.rizetune.app.playback.Shuffle.SMART) }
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
            Cover(t.album.coverHash, 256, Modifier.fillMaxWidth().aspectRatio(1f).inkPanel(selected = current), art = t.localArt)
            grade?.let { GradeBadge(it, Modifier.align(Alignment.TopEnd).padding(6.dp)) }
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
    val covers = remember(m) { com.rizetune.app.data.mosaicCovers(m.tracks) }
    Column(Modifier.width(152.dp).clip(Corner).clickable { haptic(Haptic.Tick); onPlay() }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            if (covers.size >= 4) Column { for (r in 0..1) Row(Modifier.weight(1f)) { for (c in 0..1) Cover(covers[r * 2 + c], 128, Modifier.weight(1f).fillMaxHeight()) } }
            else Cover(covers.firstOrNull(), 512, Modifier.fillMaxSize())
            Text(if (m.daypart != null) "Agora" else "Mix", style = Type.tech.copy(color = Rize.OnAccent, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                modifier = Modifier.align(Alignment.TopStart).clip(Corner).background(Rize.KakuganBtn).padding(horizontal = 8.dp, vertical = 3.dp))
        }
        Column {
            Text(m.title, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${m.sub} · ${plural(m.tracks.size, "faixa", "faixas")}", style = Type.sub, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun AlbumCard(a: Album, modifier: Modifier = Modifier, onClick: () -> Unit) = Column(modifier.clip(Corner).clickable { onClick() }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Cover(a.coverHash, 512, Modifier.fillMaxWidth().aspectRatio(1f).inkPanel())
    Column { Text(a.title, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis); Text((a.artist.name + (a.year?.let { " · $it" } ?: "")), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

@Composable
fun PlaylistCard(p: Playlist, modifier: Modifier = Modifier, onClick: () -> Unit) = Column(modifier.clip(Corner).clickable { onClick() }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(Corner)) {
        if (p.cover != null) Cover(null, 512, Modifier.fillMaxSize(), art = p.cover)
        else if (p.covers.size >= 4) Column { for (r in 0..1) Row(Modifier.weight(1f)) { for (c in 0..1) Cover(p.covers[r * 2 + c], 128, Modifier.weight(1f).fillMaxHeight(), androidx.compose.ui.graphics.RectangleShape) } }
        else Cover(p.covers.firstOrNull(), 512, Modifier.fillMaxSize())
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (p.collaborative) Mark(Rize.Accent2, 6.dp)
        Text(p.name, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Text("${plural(p.trackCount, "faixa", "faixas")} · ${p.owner}", style = Type.sub, maxLines = 1)
}

// ---------------------------------------------------------------- Buscar (search in the phone's library)
@Composable
fun SearchScreen() {
    val app = App.instance
    val nav = LocalNav.current
    val ui by app.hub.ui.collectAsState()
    var q by rememberSaveable { mutableStateOf("") }
    var local by remember { mutableStateOf<com.rizetune.app.data.SearchResult?>(null) }
    var disc by remember { mutableStateOf<List<com.rizetune.app.data.Discover>>(emptyList()) }
    var yt by remember { mutableStateOf<List<com.rizetune.app.data.YtItem>>(emptyList()) }
    var ytPl by remember { mutableStateOf<List<com.rizetune.app.data.YtList>>(emptyList()) }
    var onlineErr by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(q) {
        if (q.isBlank() || com.rizetune.app.data.Links.find(q) != null) { local = null; disc = emptyList(); yt = emptyList(); ytPl = emptyList(); onlineErr = null; searching = false; return@LaunchedEffect }
        delay(150)
        // a new keystroke cancels this block: that is not an error (catching lets cancellation through)
        local = catching { app.api.search(q) }.getOrNull()
        delay(350) // only hit the internet once the user stops typing
        searching = true; onlineErr = null
        val online = app.api.online
        var dzErr: Throwable? = null; var ytErr: Throwable? = null
        try {
            // the three sources in parallel, each section shows up as soon as it arrives
            coroutineScope {
                launch { catching { online.deezer(q) }.onSuccess { disc = it }.onFailure { disc = emptyList(); dzErr = it } }
                launch { catching { online.youtube(q) }.onSuccess { yt = it }.onFailure { yt = emptyList(); ytErr = it } }
                launch { catching { online.youtubePlaylists(q) }.onSuccess { ytPl = it }.onFailure { ytPl = emptyList() } }
            }
        } finally { searching = false }
        if (dzErr != null && ytErr != null) onlineErr = friendlyError(dzErr).let { if (it == "Sem internet") "Sem internet, a busca online volta quando a conexão voltar" else it }
        // the search settled: resolve the top result now, so a tap on it plays at once
        val top = disc.firstOrNull()?.let { online.wantOf(it) } ?: yt.firstOrNull()?.let { online.wantOf(it) }
        top?.let { online.prefetch(it) }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = BottomSpace)) {
        item {
            ScreenTitle("Buscar", "Música, artista, álbum ou um link de playlist")
            OutlinedTextField(q, { q = it }, placeholder = { Text("Música, artista, álbum ou link…") }, singleLine = true, shape = Corner, modifier = Modifier.fillMaxWidth(),
                leadingIcon = { Icon(Ico.Search, null, tint = Rize.TextMuted) },
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Rize.BorderFocus, unfocusedBorderColor = Rize.Border, focusedContainerColor = Rize.Surface, unfocusedContainerColor = Rize.Surface))
        }
        val r = local
        val pasted = com.rizetune.app.data.Links.find(q)
        if (pasted != null) item {
            Column(Modifier.padding(top = 16.dp).fillMaxWidth().border(1.dp, Rize.BorderFocus, Corner).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Kicker("Link de playlist · ${com.rizetune.app.data.Links.sourceName(pasted)}")
                Text("Importe para o celular: as músicas que você já tem entram direto, as outras tocam pela internet.", style = Type.sub)
                AccentButton("⇣ Importar playlist") { ImportState.open(pasted) }
            }
        }
        else if (q.isBlank()) item { EmptyState("Busque músicas, artistas e álbuns — ou cole o link de uma\nplaylist do Spotify, Deezer, Apple Music ou YouTube.") }
        r?.let {
            if (it.tracks.isNotEmpty()) {
                item { SectionHeader("Faixas · ${it.tracks.size}") }
                itemsIndexed(it.tracks.take(50)) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playWithRadio(t) }) }
            }
            if (it.albums.isNotEmpty()) {
                item { SectionHeader("Álbuns") }
                item { LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(it.albums) { a -> AlbumCard(a, Modifier.width(140.dp)) { nav.go(Route.Album(a.id)) } } } }
            }
            if (it.artists.isNotEmpty()) {
                item { SectionHeader("Artistas") }
                items(it.artists) { a ->
                    Row(Modifier.fillMaxWidth().clip(Corner).clickable { nav.go(Route.Artist(a.id)) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(46.dp).clip(CircleShape).background(Rize.Elevated), contentAlignment = Alignment.Center) { Text(a.name.take(1).uppercase(), style = Type.h2.copy(color = Rize.Accent)) }
                        Column { Text(a.name, style = Type.title); Text(plural(a.albumCount, "álbum", "álbuns"), style = Type.tech) }
                    }
                }
            }
        }
        if (q.isNotBlank() && pasted == null) {
            item { SectionHeader("Baixar da internet") }
            if (searching && disc.isEmpty()) item { Loading(null) }
            onlineErr?.let { item { Text(it, style = Type.sub.copy(color = Rize.Error)) } }
            items(disc, key = { "dz" + it.deezerId }) { d ->
                OnlineRow(d.cover, d.title, "${d.artist} · ${d.album}", d.durationMs, false, remember(d) { app.api.online.wantOf(d) })
            }
            if (ytPl.isNotEmpty()) {
                item { SectionHeader("Playlists no YouTube") }
                items(ytPl, key = { "pl" + it.url }) { p -> YtPlaylistRow(p) }
            }
            if (yt.isNotEmpty()) item { SectionHeader("No YouTube") }
            items(yt, key = { "yt" + it.url }) { y ->
                OnlineRow(y.thumb, y.title, y.channel, y.durationMs, true, remember(y) { app.api.online.wantOf(y) })
            }
        }
    }
}

/** A YouTube playlist: ▶ queues it whole at once (each song is resolved only when the player gets to it). */
@Composable
private fun YtPlaylistRow(p: com.rizetune.app.data.YtList) {
    val app = App.instance
    val haptic = rememberHaptic()
    var loading by remember { mutableStateOf(false) }
    fun play() {
        if (loading) return
        haptic(Haptic.Light); loading = true
        // the app scope, not the row's: scrolling the row away must not cancel the playlist the user asked for
        app.scope.launch {
            catching { app.api.online.playlistItems(p.url) }
                .onSuccess { items ->
                    if (items.isEmpty()) app.store.toast.tryEmit("Playlist vazia")
                    else { app.store.toast.tryEmit("Tocando ${plural(items.size, "música", "músicas")} de “${p.title}”"); app.hub.playOnline(items, "YouTube • ${p.title}") }
                }
                .onFailure { app.store.toast.tryEmit("Não abriu a playlist: ${friendlyError(it).replaceFirstChar { c -> c.lowercase() }}") }
            loading = false
        }
    }
    Row(Modifier.fillMaxWidth().clip(Corner).clickable { play() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(72.dp).height(46.dp).clip(Corner).background(Rize.Elevated)) {
            AsyncImage(p.thumb, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(26.dp).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) { Icon(Ico.Queue, null, tint = Bone, modifier = Modifier.size(14.dp)) }
        }
        Column(Modifier.weight(1f)) {
            Text(p.title, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("Playlist · ${p.channel}" + (if (p.count > 0) " · " + plural(p.count, "música", "músicas") else ""), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(40.dp).clip(Corner).border(1.dp, Rize.Border, Corner).clickable(enabled = !loading) { play() }, contentAlignment = Alignment.Center) {
            if (loading) Countdown(compact = true)
            else Icon(Ico.Play, "Tocar playlist", tint = Rize.Text, modifier = Modifier.size(18.dp))
        }
    }
}

/** A song from the internet: ▶ listen now (nothing saved) · ⇩ save into Music/RizeTune. */
@Composable
private fun OnlineRow(cover: String?, title: String, sub: String, durationMs: Long, wide: Boolean, want: com.rizetune.app.data.Want) {
    val app = App.instance
    val haptic = rememberHaptic()
    val prog by app.api.online.progress.collectAsState()
    val done by app.api.online.done.collectAsState()
    val ui by app.hub.ui.collectAsState()
    val queued = remember(want.key) { app.api.online.streamTrack(want) }
    val loadingThis = ui.track?.id == queued.id && ui.buffering
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(if (wide) 72.dp else 46.dp).height(46.dp).clip(Corner).background(Rize.Elevated)) { AsyncImage(cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.title, maxLines = if (wide) 2 else 1, overflow = TextOverflow.Ellipsis)
            Text(sub + (if (durationMs > 0) " · " + fmt(durationMs) else ""), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // plays at once: the stream is resolved by the player itself (errors come back as a toast from PlayerHub)
        Box(Modifier.size(40.dp).clip(Corner).border(1.dp, Rize.Border, Corner).clickable(enabled = !loadingThis) {
            haptic(Haptic.Light); app.hub.playWithRadio(queued)
        }, contentAlignment = Alignment.Center) {
            if (loadingThis) Countdown(compact = true)
            else Icon(Ico.Play, "Ouvir agora", tint = Rize.Text, modifier = Modifier.size(18.dp))
        }
        val savedId = done[want.key]
        Box(Modifier.size(40.dp).clip(Corner).clickable {
            when {
                savedId != null -> app.scope.launch { catching { app.api.track(savedId) }.onSuccess { app.hub.playContext(listOf(it), 0, "No celular") }.onFailure { app.store.toast.tryEmit("Essa música não está mais no celular") } }
                want.key !in prog -> { haptic(Haptic.Success); app.api.online.download(want); app.store.toast.tryEmit("Baixando “${want.title}”…") }
            }
        }, contentAlignment = Alignment.Center) {
            when {
                savedId != null -> Mark(Rize.Ok, 10.dp)
                want.key in prog -> ProgressRing(prog[want.key] ?: 0f, 22.dp)
                else -> Icon(Ico.Download, "Baixar no celular", tint = Rize.Accent, modifier = Modifier.size(22.dp))
            }
        }
    }
}

// ---------------------------------------------------------------- Biblioteca
@Composable
fun LibraryScreen(initial: String) {
    val app = App.instance
    val nav = LocalNav.current
    val ui by app.hub.ui.collectAsState()
    var tab by rememberSaveable { mutableStateOf(initial.takeIf { it in setOf("playlists", "albums", "liked", "grades", "artists", "tracks") } ?: "albums") }
    val pls by app.store.playlists.collectAsState()
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(16.dp))
        ScreenTitle("Biblioteca", "Álbuns, playlists, curtidas, notas e faixas")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 10.dp)) {
            item { MChip("Álbuns", tab == "albums") { tab = "albums" } }
            item { MChip("Playlists", tab == "playlists") { tab = "playlists" } }
            item { MChip("Curtidas", tab == "liked", Rize.Accent2) { tab = "liked" } }
            item { MChip("Notas", tab == "grades") { tab = "grades" } }
            item { MChip("Faixas", tab == "tracks") { tab = "tracks" } }
            item { MChip("Artistas", tab == "artists") { tab = "artists" } }
        }
        when (tab) {
            "playlists" -> LazyVerticalGrid(GridCells.Adaptive(150.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp), contentPadding = PaddingValues(bottom = BottomSpace)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    var c by remember { mutableStateOf(false) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AccentButton("＋ Nova playlist") { c = true }
                        GhostButton("⇣ Importar do Spotify, Deezer…") { ImportState.open() }
                    }
                    if (c) PlaylistPicker(emptyList()) { c = false }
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
                        Column { Text(a.name, style = Type.title); Text(plural(a.albumCount, "álbum", "álbuns"), style = Type.tech) }
                    } } } } }
            "grades" -> GradesTab()
            "liked", "tracks" -> { val liked by app.store.likes.collectAsState(); val r by load(tab, if (tab == "liked") liked else null) { if (tab == "liked") app.api.likes() else app.api.tracks() }   // re-read when a heart changes anywhere
                Loading(r)
                r?.getOrNull()?.let { list -> LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) {
                    item { Row(Modifier.padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (list.isNotEmpty()) { AccentButton("Tocar") { app.hub.playContext(list, 0, if (tab == "liked") "Curtidas" else "Biblioteca") }; GhostButton("Aleatório") { app.hub.playContext(list, -1, if (tab == "liked") "Curtidas" else "Biblioteca", shuffle = com.rizetune.app.playback.Shuffle.REAL) } }
                        Text(plural(list.size, "faixa", "faixas"), style = Type.tech) } }
                    if (list.isEmpty()) item { EmptyState(if (tab == "liked") "Nenhuma curtida ainda." else "Sem faixas.") }
                    itemsIndexed(list) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(list, i, if (tab == "liked") "Curtidas" else "Biblioteca") }) }
                } } }
        }
    }
}

// ---------------------------------------------------------------- detail screens
/** Album / playlist page: the cover, what it is, its title and the actions. */
@Composable
private fun DetailHeader(cover: @Composable () -> Unit, kicker: String, title: String, sub: String, actions: @Composable RowScope.() -> Unit) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() }
        Box(Modifier.padding(start = 4.dp).fillMaxWidth(0.6f).aspectRatio(1f)
            .clip(Corner).background(Rize.Elevated)) { cover() }
        Column { Kicker(kicker); ScreenTitle(title, sub, size = if (title.length > 16) 32 else 42) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

@Composable
fun AlbumScreen(id: Int) {
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    val nav = LocalNav.current
    val r by load(id) { app.api.album(id) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace)) {
        val a = r?.getOrNull()
        if (a == null) { item { IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() }; Loading(r) }; return@LazyColumn }
        item {
            val mins = a.tracks.sumOf { it.durationMs } / 60000
            DetailHeader({ Cover(a.coverHash, 512, Modifier.fillMaxSize()) }, "Álbum" + (if (a.tracks.any { it.audio.lossless }) " • lossless" else ""), a.title,
                "${a.artist.name}${a.year?.let { " · $it" } ?: ""} · ${plural(a.tracks.size, "faixa", "faixas")} · ${mins.coerceAtLeast(1)} min") {
                AccentButton("Tocar") { app.hub.playContext(a.tracks, 0, "Álbum • ${a.title}") }
                GhostButton("Aleatório") { app.hub.playContext(a.tracks, -1, "Álbum • ${a.title}", shuffle = com.rizetune.app.playback.Shuffle.REAL) }
            }
        }
        itemsIndexed(a.tracks) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(a.tracks, i, "Álbum • ${a.title}") }, showNo = true) }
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
    // an import keeps improving covers / albums in the background
    LaunchedEffect(id) { app.api.playlistChanged.collect { if (it == id) version++ } }
    var editing by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val pNow = r?.getOrNull()
    val accent = plAccent(pNow?.color)
    if (editing && pNow != null) PlaylistEditDialog(pNow) { deleted -> editing = false; app.refresh(); if (deleted) nav.back() else version++ }
    LazyColumn(Modifier.fillMaxSize().then(if (accent != null) Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to accent.copy(alpha = 0.32f), 0.45f to Color.Transparent)) else Modifier),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace)) {
        val p = r?.getOrNull()
        if (p == null) { item { IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() }; Loading(r) }; return@LazyColumn }
        item {
            DetailHeader({
                Box(Modifier.fillMaxSize().clip(Corner).then(if (accent != null) Modifier.border(2.dp, accent, Corner) else Modifier)) {
                    if (p.cover != null) Cover(null, 512, Modifier.fillMaxSize(), art = p.cover)
                    else if (p.covers.size >= 4) Column { for (rr in 0..1) Row(Modifier.weight(1f)) { for (c in 0..1) Cover(p.covers[rr * 2 + c], 256, Modifier.weight(1f).fillMaxHeight(), androidx.compose.ui.graphics.RectangleShape) } }
                    else Cover(p.covers.firstOrNull(), 512, Modifier.fillMaxSize())
                }
            }, if (p.collaborative) "Playlist · colaborativa" else "Playlist", p.name, listOfNotNull(p.description ?: p.owner, plural(p.tracks.size, "faixa", "faixas")).joinToString(" · ")) {
                if (p.tracks.isNotEmpty()) {
                    AccentButton("Tocar") { app.hub.playContext(p.tracks, 0, "Playlist • ${p.name}") }
                    GhostButton("Aleatório") { app.hub.playContext(p.tracks, -1, "Playlist • ${p.name}", shuffle = com.rizetune.app.playback.Shuffle.REAL) }
                    GhostButton("Smart") { app.hub.playContext(p.tracks, -1, "Playlist • ${p.name}", shuffle = com.rizetune.app.playback.Shuffle.SMART) }
                }
                GhostButton("Editar") { editing = true }
                if (p.tracks.size > 1) Box {
                    GhostButton("Ordenar") { sortMenu = true }
                    DropdownMenu(sortMenu, { sortMenu = false }, containerColor = Rize.Elevated, shape = Corner) {
                        for ((by, label) in com.rizetune.app.data.PL_SORTS)
                            DropdownMenuItem({ Text(label, style = Type.title.copy(color = Rize.TextSecondary)) }, {
                                sortMenu = false
                                scope.launch { catching { app.api.sortPlaylist(p.id, by) }.onFailure { app.store.toast.tryEmit("Não deu para ordenar: ${it.message}") }; version++ }
                            })
                    }
                }
            }
        }
        if (p.tracks.isEmpty()) item { EmptyState("Playlist vazia. Use ⋯ → “Adicionar à playlist” em qualquer faixa.") }
        itemsIndexed(p.tracks) { i, t ->
            TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(p.tracks, i, "Playlist • ${p.name}") },
                extra = if (p.collaborative) t.addedBy?.let { "$it" } else null,
                onRemove = if (p.canEdit && t.entryId != null) ({ scope.launch { runCatching { app.api.removeFromPlaylist(p.id, t.entryId) }; version++ } }) else null)
        }
    }
}

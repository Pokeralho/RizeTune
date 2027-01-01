package com.rizetune.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rizetune.app.App
import com.rizetune.app.Phrase
import com.rizetune.app.both
import com.rizetune.app.data.*
import com.rizetune.app.playback.Shuffle
import com.rizetune.app.tr
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch

/** A song from the internet: a tap anywhere plays it (nothing saved), a long press or ⋯ opens its menu, ⇩ saves it into Music/RizeTune. */
@Composable
fun OnlineRow(t: Track, title: String, sub: String, wide: Boolean = false, onPlay: () -> Unit = { App.instance.hub.playWithRadio(t) }) {
    val app = App.instance
    val haptic = rememberHaptic()
    val prog by app.api.online.progress.collectAsState()
    val done by app.api.online.done.collectAsState()
    val waiting by app.api.online.waiting.collectAsState()
    val ui by app.hub.ui.collectAsState()
    var menu by remember { mutableStateOf(false) }
    val current = ui.track?.id == t.id
    val want = remember(t.id) { app.api.online.wantOf(t) } ?: return
    val line = sub + (if (t.durationMs > 0) (if (sub.isEmpty()) "" else " · ") + longOrShort(t.durationMs) else "")
    // plays at once: the stream is resolved by the player itself (errors come back as a toast from PlayerHub)
    Row(Modifier.fillMaxWidth().tapCard(onLong = { haptic(Haptic.Light); menu = true }) { haptic(Haptic.Light); if (current) app.hub.toggle() else onPlay() }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(if (wide) 82.dp else 46.dp).height(46.dp), contentAlignment = Alignment.Center) {
            Cover(null, 256, Modifier.matchParentSize(), art = t.localArt)
            if (current) Box(Modifier.matchParentSize().clip(Corner).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                if (ui.buffering) Countdown(compact = true) else NowBars(ui.playing, Bone)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.title.copy(color = if (current) Rize.Kakugan else Rize.Text), maxLines = if (wide) 2 else 1, overflow = TextOverflow.Ellipsis)
            Text(line, style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row {
            when {
                done[want.key] != null -> Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Mark(Rize.Ok, 10.dp) }
                want.key in prog -> Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { ProgressRing(prog[want.key] ?: 0f, 22.dp) }
                want.key in waiting -> IconBtn(Ico.Wait, tr("Na fila: baixa quando o servidor de áudio responder. Toque para tirar", "In the queue: downloads when the audio server answers. Tap to remove"), tint = Rize.TextSecondary) { haptic(Haptic.Light); forgetDownload(want) }
                else -> IconBtn(Ico.Download, tr("Baixar no celular", "Download to phone"), tint = Rize.Accent) { haptic(Haptic.Success); downloadStreamed(t) }
            }
            Box { IconBtn(Ico.More, tr("Mais", "More")) { menu = true }; TrackMenu(t, menu, { menu = false }) }
        }
    }
}
/** "3:45", and "1 h 20 min" from an hour on. */
private fun longOrShort(ms: Long) = if (ms >= 3_600_000) longTime(ms) else fmt(ms)

/** Something from the internet that doesn't change with the library. */
@Composable
fun <T> fromWeb(vararg keys: Any?, block: suspend () -> T): State<Result<T>?> = produceState<Result<T>?>(null, *keys) { value = catching { block() } }

@Composable
private fun Portrait(name: String, picture: String?, size: Int, modifier: Modifier = Modifier) = Cover(null, 256, modifier.size(size.dp), CircleShape, art = picture, initial = name)

@Composable
fun ArtistBubble(a: WebArtist) {
    val nav = LocalNav.current
    Column(Modifier.width(96.dp).tapCard { nav.go(Route.WebArtist(a.name)) }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Portrait(a.name, a.picture, 88)
        Text(a.name, style = Type.sub.copy(color = Rize.Text, textAlign = TextAlign.Center), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
@Composable
fun WebAlbumCard(a: WebAlbum, showArtist: Boolean) {
    val nav = LocalNav.current
    Column(Modifier.width(140.dp).tapCard { nav.go(Route.WebAlbum(a.id, a.title)) }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Cover(null, 512, Modifier.fillMaxWidth().aspectRatio(1f).inkPanel(), art = a.cover, initial = a.title)
        Column {
            Text(a.title, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (showArtist) a.artist else a.year?.toString().orEmpty(), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun LazyListScope.shelf(key: String, title: String, content: LazyListScope.() -> Unit) = item(key = key) {
    Column { SectionHeader(title); LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), content = content) }
}

/** An artist, from the phone ([id]) or by [name]: the songs and albums that are here, then what the catalogue has. */
@Composable
fun ArtistScreen(id: Int?, name: String?) {
    val app = App.instance
    val nav = LocalNav.current
    val ui by app.hub.ui.collectAsState()
    val here by load(id, name) { if (id != null) app.api.artist(id) else app.api.artistNamed(name!!) }
    val local = here?.getOrNull()
    val songs = local?.albums.orEmpty().flatMap { it.tracks }
    val who = name ?: local?.name
    var again by remember { mutableIntStateOf(0) }
    val found by fromWeb(who, again) { who?.takeIf(::knownArtist)?.let { app.api.online.artists.named(it) }?.let { app.api.online.artists.page(it) } }
    val page = found?.getOrNull()
    // somebody the catalogue doesn't know (a small channel, a cover band): what the video search has
    val videos by fromWeb(found, who) { if (found?.isSuccess == true && page == null && who != null && knownArtist(who)) app.api.online.youtube(who).filter { byArtist(it, who) && !longVideo(it) && !notSong(it) } else emptyList() }
    val title = page?.artist?.name ?: who?.let(::artistLabel) ?: ""
    val source = both("Artista • $title", "Artist • $title")
    val top = remember(page, videos) { (page?.top?.map { app.api.online.wantOf(it) } ?: videos?.getOrNull().orEmpty().map { app.api.online.wantOf(it) }).map { app.api.online.streamTrack(it) }.distinctBy { it.id } }
    var allTop by rememberSaveable { mutableStateOf(false) }
    var allHere by rememberSaveable { mutableStateOf(false) }
    val waiting = who == null && here == null || who != null && knownArtist(who) && (found == null || page == null && videos == null)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace)) {
        item(key = "head") {
            IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() }
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (title.isNotEmpty()) Portrait(title, page?.artist?.picture, 104)
                Column(Modifier.weight(1f)) {
                    Kicker(tr("Artista", "Artist"))
                    ScreenTitle(title, if (songs.isNotEmpty()) tr("${plural(songs.size, "música", "músicas")} no celular", "${plural(songs.size, "song", "songs")} on phone") else null, size = if (title.length > 14) 28 else 38)
                }
            }
            val play = songs.ifEmpty { top }
            if (play.isNotEmpty()) FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AccentButton(tr("Tocar", "Play")) { app.hub.playContext(play, 0, source) }
                GhostButton(tr("Aleatório", "Shuffle")) { app.hub.playContext((songs + top).distinctBy { it.id }, -1, source, shuffle = Shuffle.REAL) }
            }
        }
        if (songs.isNotEmpty()) {
            item(key = "h-here") { SectionHeader(tr("No celular", "On phone"), if (songs.size > 5) if (allHere) tr("Ver menos", "See less") else tr("Ver tudo", "See all") else null) { allHere = !allHere } }
            itemsIndexed(if (allHere) songs else songs.take(5), key = { _, t -> "l${t.id}" }) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(songs, i, source) }) }
            val real = local?.albums.orEmpty().filterNot { it.loose }
            if (real.isNotEmpty()) shelf("albums-here", tr("Álbuns no celular", "Albums on phone")) { items(real, key = { it.id }) { a -> AlbumCard(a, Modifier.width(140.dp)) { nav.go(Route.Album(a.id)) } } }
        }
        if (top.isNotEmpty()) {
            item(key = "h-top") { SectionHeader(if (page != null) tr("Populares", "Popular") else tr("Vídeos e versões", "Videos and versions"), if (top.size > 5) if (allTop) tr("Ver menos", "See less") else tr("Ver tudo", "See all") else null) { allTop = !allTop } }
            itemsIndexed(if (allTop) top else top.take(5), key = { _, t -> "w${t.id}" }) { i, t -> OnlineRow(t, t.title, if (page != null) t.album.title else t.artist.label, wide = page == null) { app.hub.playContext(top, i, source) } }
        }
        page?.let { p ->
            val (full, short) = p.albums.partition { it.kind == Release.ALBUM }
            if (full.isNotEmpty()) shelf("albums", tr("Álbuns", "Albums")) { items(full, key = { it.id }) { WebAlbumCard(it, false) } }
            if (short.isNotEmpty()) shelf("singles", tr("Singles e EPs", "Singles and EPs")) { items(short, key = { it.id }) { WebAlbumCard(it, false) } }
            if (p.similar.isNotEmpty()) shelf("similar", tr("Artistas parecidos", "Similar artists")) { items(p.similar, key = { it.id }) { ArtistBubble(it) } }
        }
        when {
            waiting -> item(key = "wait") { Loading(null) }
            found?.isFailure == true -> item(key = "err") {
                Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(friendlyError(found!!.exceptionOrNull()!!), style = Type.sub); GhostButton(tr("Tentar de novo", "Try again")) { again++ }
                }
            }
            songs.isEmpty() && top.isEmpty() -> item(key = "none") { EmptyState(tr("Não achei músicas deste artista.", "Couldn't find songs by this artist.")) }
        }
    }
}

/** A record from the catalogue, played from the internet. */
@Composable
fun WebAlbumScreen(id: Long, title: String) {
    val app = App.instance
    val nav = LocalNav.current
    val r by fromWeb(id) { app.api.online.artists.album(id) }
    val got = r?.getOrNull()
    val list = remember(got) { got?.second.orEmpty().map { app.api.online.streamTrack(app.api.online.wantOf(it)) }.distinctBy { it.id } }
    val source: Phrase = both("Álbum • $title", "Album • $title")
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace)) {
        val a = got?.first
        if (a == null) { item {
            IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() }
            r?.exceptionOrNull()?.let { EmptyState(friendlyError(it)) } ?: Loading(null)
        }; return@LazyColumn }
        item {
            val mins = (list.sumOf { it.durationMs } / 60000).coerceAtLeast(1)
            DetailHeader({ Cover(null, 512, Modifier.fillMaxSize(), art = a.cover, initial = a.title) }, when (a.kind) { Release.ALBUM -> tr("Álbum", "Album"); Release.EP -> "EP"; Release.SINGLE -> "Single" }, a.title,
                listOfNotNull(a.year?.toString(), plural(list.size, tr("faixa", "song"), tr("faixas", "songs")), "$mins min").joinToString(" · "), a.artist.takeIf(::knownArtist)?.let { it to Route.WebArtist(it) }) {
                if (list.isNotEmpty()) {
                    AccentButton(tr("Tocar", "Play")) { app.hub.playContext(list, 0, source) }
                    GhostButton(tr("Aleatório", "Shuffle")) { app.hub.playContext(list, -1, source, shuffle = Shuffle.REAL) }
                }
            }
        }
        itemsIndexed(list, key = { _, t -> t.id }) { i, t -> OnlineRow(t, t.title, t.artist.label) { app.hub.playContext(list, i, source) } }
    }
}

package com.rizetune.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rizetune.app.App
import com.rizetune.app.Phrase
import com.rizetune.app.both
import com.rizetune.app.data.Track
import com.rizetune.app.data.YouTubeAccount
import com.rizetune.app.data.YtList
import com.rizetune.app.data.label
import com.rizetune.app.tr
import com.rizetune.app.ui.theme.*

/** "1 h 20 min", "45 min". */
fun longTime(ms: Long): String { val m = (ms / 60_000).coerceAtLeast(1); return if (m < 60) "$m min" else if (m % 60 == 0L) "${m / 60} h" else "${m / 60} h ${m % 60} min" }

/** Where to go on in an episode: its place, or 0 when it was not started. Follows the one that is playing. */
@Composable
private fun placeOf(t: Track, current: Boolean): Long {
    val app = App.instance
    var at by remember(t.id) { mutableLongStateOf(app.hub.episodePlace(t)) }
    LaunchedEffect(t.id, current) { at = app.hub.episodePlace(t); while (current) { at = app.hub.positionMs(); kotlinx.coroutines.delay(1000) } }
    return at
}
private fun left(t: Track, at: Long) = if (at > 0 && t.durationMs > at) tr("faltam ${longTime(t.durationMs - at)}", "${longTime(t.durationMs - at)} left") else longTime(t.durationMs)

@Composable
private fun EpisodePicture(t: Track, at: Long, modifier: Modifier) = Box(modifier.clip(Corner).background(Rize.Elevated)) {
    Cover(t.album.coverHash, 256, Modifier.matchParentSize(), art = t.localArt)
    if (at > 0 && t.durationMs > 0) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Rize.Void.copy(alpha = 0.6f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth((at.toFloat() / t.durationMs).coerceIn(0f, 1f)).background(Rize.Kakugan))
    }
}

@Composable
private fun EpisodeCard(t: Track, current: Boolean, onPlay: () -> Unit) {
    val at = placeOf(t, current)
    Column(Modifier.width(212.dp).tapCard(onTap = onPlay), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        EpisodePicture(t, at, Modifier.fillMaxWidth().aspectRatio(16f / 9))
        Column {
            Text(t.title, style = Type.title.copy(color = if (current) Rize.Kakugan else Rize.Text), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${left(t, at)} · ${t.artist.label}", style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun EpisodeRow(t: Track, onPlay: () -> Unit) {
    val ui by App.instance.hub.ui.collectAsState()
    val current = ui.track?.id == t.id
    val at = placeOf(t, current)
    val nav = LocalNav.current
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().tapCard(onLong = { menu = true }, onTap = onPlay).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        EpisodePicture(t, at, Modifier.width(104.dp).aspectRatio(16f / 9))
        Column(Modifier.weight(1f)) {
            Text(t.title, style = Type.title.copy(color = if (current) Rize.Kakugan else Rize.Text), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${left(t, at)} · ${t.artist.label}", style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row {
            if (t.watchable) IconBtn(Ico.Video, tr("Assistir ao vídeo", "Watch the video"), tint = Rize.Accent) { watchVideo(t, nav, onPlay) }
            Box { IconBtn(Ico.More, tr("Mais", "More"), size = 34.dp, iconSize = 18.dp) { menu = true }; TrackMenu(t, menu, { menu = false }) }
        }
    }
}

@Composable
private fun PodcastListCard(l: YtList) {
    val nav = LocalNav.current
    Column(Modifier.width(140.dp).tapCard { nav.go(Route.Podcast(l.url, l.title)) }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Cover(null, 256, Modifier.fillMaxWidth().aspectRatio(1f).inkPanel(), art = l.thumb, initial = l.title)
        Column {
            Text(l.title, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (l.count > 0) Text(plural(l.count, tr("episódio", "episode"), tr("episódios", "episodes")), style = Type.sub)
        }
    }
}

/** What the account and the phone have of podcasts. */
private class Podcasts(val ready: Boolean, val phone: List<Track>, val account: List<Track>, val lists: List<YtList>) { val empty get() = phone.isEmpty() && account.isEmpty() && lists.isEmpty() }
@Composable
private fun podcasts(): Podcasts {
    val app = App.instance
    val phone by load { app.api.podcasts() }
    val state by app.api.youtube.state.collectAsState()
    val home by app.api.youtube.home.collectAsState()
    val h = home.takeIf { state != YouTubeAccount.State.OUT }
    val account = remember(h?.episodes) { h?.episodes.orEmpty().map(app.api.online::episodeTrack).distinctBy { it.id } }
    return Podcasts(phone != null, phone?.getOrNull().orEmpty(), account, h?.podcastLists.orEmpty())
}
private val SOURCE = both("Podcasts")

/** Início's podcast shelf: nothing when there are none. */
@Composable
fun PodcastShelf() {
    val app = App.instance
    val nav = LocalNav.current
    val ui by app.hub.ui.collectAsState()
    val p = podcasts()
    if (!p.ready || p.empty) return   // all at once: a shelf that grows at its start would open scrolled
    val all = remember(p.phone, p.account) { (p.phone.take(10) + p.account).distinctBy { it.id } }
    SectionHeader("Podcasts", tr("Ver tudo", "See all")) { nav.go(Route.Library("podcasts")) }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(all, key = { _, t -> t.id }) { i, t -> EpisodeCard(t, ui.track?.id == t.id) { app.hub.playEpisodes(all, i, SOURCE) } }
        items(p.lists, key = { it.url }) { PodcastListCard(it) }
    }
}

private fun LazyListScope.episodes(list: List<Track>, source: Phrase) =
    itemsIndexed(list, key = { _, t -> t.id }) { i, t -> EpisodeRow(t) { App.instance.hub.playEpisodes(list, i, source) } }

/** Biblioteca → Podcasts. */
@Composable
fun PodcastsTab() {
    val p = podcasts()
    LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) {
        if (!p.ready) return@LazyColumn
        if (p.empty) item { EmptyState(tr("Nenhum podcast por aqui.\nArquivos na pasta Podcasts do celular e os episódios da sua conta aparecem nesta aba.", "No podcasts here yet.\nFiles in your phone's Podcasts folder and the episodes from your account show up in this tab.")) }
        if (p.lists.isNotEmpty()) item {
            SectionHeader(tr("Programas", "Shows"))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(p.lists, key = { it.url }) { PodcastListCard(it) } }
        }
        if (p.phone.isNotEmpty()) { item { SectionHeader(tr("No celular", "On phone")) }; episodes(p.phone, SOURCE) }
        val account = p.account.filter { a -> p.phone.none { it.id == a.id } }
        if (account.isNotEmpty()) { item { SectionHeader(tr("Da sua conta", "From your account")) }; episodes(account, SOURCE) }
    }
}

/** A podcast playlist: its episodes, played in order and each from where it stopped. */
@Composable
fun PodcastScreen(url: String, title: String) {
    val app = App.instance
    val nav = LocalNav.current
    val r by load(url) { app.api.episodes(url) }
    val list = r?.getOrNull()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace)) {
        item {
            IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() }
            Kicker("Podcast")
            ScreenTitle(title, list?.let { plural(it.size, tr("episódio", "episode"), tr("episódios", "episodes")) }, size = if (title.length > 16) 32 else 42)
            if (!list.isNullOrEmpty()) AccentButton(tr("Tocar", "Play")) { app.hub.playEpisodes(list, 0, both(title)) }
            Spacer(Modifier.height(10.dp))
        }
        when {
            r == null -> item { Loading(null) }
            list == null -> item { EmptyState(com.rizetune.app.data.friendlyError(r!!.exceptionOrNull()!!)) }
            list.isEmpty() -> item { EmptyState(tr("Nenhum episódio nesta lista.", "No episodes in this list.")) }
            else -> episodes(list, both(title))
        }
    }
}

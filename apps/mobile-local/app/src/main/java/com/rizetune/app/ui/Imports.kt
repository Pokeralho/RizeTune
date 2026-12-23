package com.rizetune.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.data.Links
import com.rizetune.app.data.friendlyError
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch

/** Who asked for the import dialog, and with which link (Home, Biblioteca, Buscar or a link shared into the app). */
object ImportState {
    var link by mutableStateOf<String?>(null)
    fun open(prefill: String = "") { link = prefill }
}

/** Shows the import dialog when [ImportState] asks for it; a finished import opens the new playlist. */
@Composable
fun ImportHost(nav: Nav) {
    val link = ImportState.link ?: return
    ImportDialog(link) { id ->
        ImportState.link = null
        if (id != null) nav.go(Route.Playlist(id))
    }
}

/**
 * Paste (or share into the app) a playlist or album link from Spotify, Deezer, Apple Music or YouTube → a playlist on the phone.
 * Songs already on the phone link to the file; the others play from the internet and ⇩ keeps them.
 */
@Composable
fun ImportDialog(prefill: String, onDone: (playlistId: Int?) -> Unit) {
    val app = App.instance
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()
    val ctx = LocalContext.current
    var url by remember(prefill) { mutableStateOf(prefill) }   // a new shared link replaces the old one
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var notMusic by remember(url) { mutableStateOf<com.rizetune.app.data.ListKind?>(null) }   // the next tap imports it anyway
    val nav = LocalNav.current
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val link = Links.find(url)
    AlertDialog(onDismissRequest = { if (!busy) onDone(null) }, containerColor = Rize.Surface, shape = Corner,
        modifier = Modifier.border(1.5.dp, Rize.Text.copy(alpha = 0.6f), Corner),
        title = { Column { Kicker(tr("Spotify · Deezer · Apple Music · outros links", "Spotify · Deezer · Apple Music · other links")); Text(tr("Importar playlist", "Import playlist"), style = Type.h2, modifier = Modifier.padding(top = 6.dp)) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("Cole o link de uma playlist ou álbum. As músicas que já estão no celular entram direto; as outras tocam pela internet e ⇩ guarda no celular.", "Paste the link of a playlist or album. Songs already on your phone go straight in; the others play over the internet, and ⇩ keeps them on your phone."), style = Type.sub)
                OutlinedTextField(url, { url = it; err = null }, label = { Text("Link", style = Type.tech) }, maxLines = 4, enabled = !busy, modifier = Modifier.fillMaxWidth())
                if (url.isNotBlank() && link == null) Text(tr("Não reconheci uma playlist ou álbum nesse link.", "No playlist or album was recognized in this link."), style = Type.sub.copy(color = Rize.TextMuted))
                if (link != null && Links.sourceName(link) == "Spotify" && link.contains("playlist")) Text(tr("Playlists grandes do Spotify levam até um minuto: o app lê a lista inteira.", "Big Spotify playlists take up to a minute: the app reads the whole list."), style = Type.sub.copy(color = Rize.TextMuted))
                OutlinedTextField(name, { name = it }, label = { Text(tr("Nome (opcional)", "Name (optional)"), style = Type.tech) }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                err?.let { Text(it, style = Type.sub.copy(color = Rize.Error)) }
                if (busy) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Rize.Kakugan, strokeWidth = 2.dp)
                    Text(progress?.let { (n, t) -> if (t > 0) tr("Lendo a playlist… $n de $t", "Reading the playlist… $n of $t") else tr("Lendo a playlist… $n", "Reading the playlist… $n") } ?: tr("Lendo a playlist…", "Reading the playlist…"), style = Type.tech)
                }
            }
        },
        confirmButton = {
            val podcast = notMusic == com.rizetune.app.data.ListKind.PODCAST
            AccentButton(when { busy -> tr("Importando…", "Importing…"); podcast -> tr("Abrir em Podcasts", "Open in Podcasts"); notMusic != null -> tr("Importar mesmo assim", "Import anyway"); else -> tr("Importar", "Import") }) {
                val l = link ?: return@AccentButton
                if (busy) return@AccentButton
                if (podcast) { onDone(null); nav.go(Route.Podcast(l, name.ifBlank { "Podcast" })); return@AccentButton }
                busy = true; err = null; progress = null
                scope.launch {
                    com.rizetune.app.data.catching { app.api.importLink(ctx, l, name, anyway = notMusic != null, onProgress = { n, t -> progress = n to t }) }
                        .onSuccess { r ->
                            haptic(Haptic.Success)
                            val got = plural(r.total, tr("música", "song"), tr("músicas", "songs"))
                            app.store.toast.tryEmit(buildString {
                                append("“${r.name}”: $got")
                                if (r.existing > 0) append(tr(" · ${r.existing} já no celular", " · ${r.existing} already on your phone"))
                                if (r.missingOf > 0) append(tr(" · o ${r.source} só liberou ${r.total} de ${r.missingOf}", " · ${r.source} only let us read ${r.total} of ${r.missingOf}"))
                                if (r.left > 0) append(tr(" · ${plural(r.left, "vídeo que não é música ficou", "vídeos que não são música ficaram")} de fora", " · ${plural(r.left, "video that is not music was", "videos that are not music were")} left out"))
                                if (r.missingOf == 0 && r.cut) append(tr(" · o ${r.source} só liberou ${r.total}", " · ${r.source} only let us read ${r.total}"))
                            })
                            app.refresh(); onDone(r.playlistId)
                        }
                        .onFailure {
                            if (it is com.rizetune.app.data.NotMusicException) { notMusic = it.kind; err = it.message } else err = friendlyError(it)
                            busy = false
                        }
                }
            }
        },
        dismissButton = { GhostButton(tr("Cancelar", "Cancel")) { if (!busy) onDone(null) } })
}

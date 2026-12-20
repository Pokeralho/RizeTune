package com.rizetune.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val link = Links.find(url)
    AlertDialog(onDismissRequest = { if (!busy) onDone(null) }, containerColor = Rize.Surface, shape = androidx.compose.ui.graphics.RectangleShape,
        modifier = Modifier.border(1.5.dp, Rize.Text.copy(alpha = 0.6f)),
        title = { Column { Kicker("Spotify · Deezer · Apple Music · YouTube"); Text("IMPORTAR PLAYLIST", style = Type.h2, modifier = Modifier.padding(top = 6.dp)); InkStroke(Modifier.padding(top = 4.dp), width = 40.dp, height = 4.dp) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Cole o link de uma playlist ou álbum. As músicas que já estão no celular entram direto; as outras tocam pela internet e ⇩ guarda no celular.", style = Type.sub)
                OutlinedTextField(url, { url = it; err = null }, label = { Text("LINK", style = Type.tech) }, maxLines = 4, enabled = !busy, modifier = Modifier.fillMaxWidth())
                if (url.isNotBlank() && link == null) Text("Esse link não é de uma playlist ou álbum do Spotify, Deezer, Apple Music ou YouTube.", style = Type.sub.copy(color = Rize.TextMuted))
                if (link != null && Links.sourceName(link) == "Spotify" && link.contains("playlist")) Text("Playlists grandes do Spotify levam até um minuto: o app lê a lista inteira.", style = Type.sub.copy(color = Rize.TextMuted))
                OutlinedTextField(name, { name = it }, label = { Text("NOME (OPCIONAL)", style = Type.tech) }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                err?.let { Text(it, style = Type.sub.copy(color = Rize.Error)) }
                if (busy) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Rize.Kakugan, strokeWidth = 2.dp)
                    Text(progress?.let { (n, t) -> if (t > 0) "LENDO A PLAYLIST… $n DE $t" else "LENDO A PLAYLIST… $n" } ?: "LENDO A PLAYLIST…", style = Type.tech)
                }
            }
        },
        confirmButton = {
            AccentButton(if (busy) "Importando…" else "Importar") {
                val l = link ?: return@AccentButton
                if (busy) return@AccentButton
                busy = true; err = null; progress = null
                scope.launch {
                    com.rizetune.app.data.catching { app.api.importLink(ctx, l, name, onProgress = { n, t -> progress = n to t }) }
                        .onSuccess { r ->
                            haptic(Haptic.Success)
                            val got = plural(r.total, "música", "músicas")
                            app.store.toast.tryEmit(buildString {
                                append("“${r.name}”: $got")
                                if (r.existing > 0) append(" · ${r.existing} já no celular")
                                if (r.missingOf > 0) append(" · o ${r.source} só liberou ${r.total} de ${r.missingOf}")
                                else if (r.cut) append(" · o ${r.source} só liberou ${r.total}")
                            })
                            app.refresh(); onDone(r.playlistId)
                        }
                        .onFailure { err = friendlyError(it); busy = false }
                }
            }
        },
        dismissButton = { GhostButton("Cancelar") { if (!busy) onDone(null) } })
}

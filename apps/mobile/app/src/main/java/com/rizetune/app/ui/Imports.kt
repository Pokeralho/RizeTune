package com.rizetune.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.data.ImportStatus
import com.rizetune.app.data.SpotifyReader
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch

/** Paste (or share into the app) a Spotify / YouTube playlist link → a RizeTune playlist filled by the server. */
@Composable
fun ImportDialog(prefill: String = "", onDone: (playlistId: Int?) -> Unit) {
    val app = App.instance
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()
    var url by remember { mutableStateOf(prefill) }
    var name by remember { mutableStateOf("") }
    var collab by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf("stream") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    AlertDialog(onDismissRequest = { if (!busy) onDone(null) }, containerColor = Rize.Surface, shape = Corner,
        modifier = Modifier.border(1.5.dp, Rize.Text.copy(alpha = 0.6f), Corner),
        title = { Column { Kicker(tr("Spotify · outros links", "Spotify · other links")); Text(tr("Importar playlist", "Import playlist"), style = Type.h2, modifier = Modifier.padding(top = 6.dp)) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("Cole o link de uma playlist ou álbum do Spotify, ou de outra playlist pública. As músicas aparecem na hora e já dá para ouvir.", "Paste the link of a Spotify playlist or album, or of another public playlist. The songs show up right away, ready to play."), style = Type.sub)
                OutlinedTextField(url, { url = it }, label = { Text("Link", style = Type.tech) }, maxLines = 4, modifier = Modifier.fillMaxWidth())
                if (SpotifyReader.playlistId(url) != null) Text(tr("Playlist do Spotify: o app lê a lista inteira (sem limite de 100) — pode levar ~1 min em playlists grandes.", "Spotify playlist: the app reads the whole list (no 100-song limit). It can take about 1 min for big playlists."), style = Type.sub.copy(color = Rize.TextMuted))
                OutlinedTextField(name, { name = it }, label = { Text(tr("Nome (opcional)", "Name (optional)"), style = Type.tech) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Column(Modifier.weight(1f)) { Text(tr("Colaborativa", "Collaborative"), style = Type.title); Text(tr("Quem usa o servidor pode adicionar", "Anyone on the server can add songs"), style = Type.tech.copy(fontSize = Type.small(12)), maxLines = 1) }
                    InkSwitch(collab, { collab = it })
                }
                err?.let { Text(it, style = Type.sub.copy(color = Rize.Error)) }
                if (busy) Countdown()
            }
        },
        confirmButton = {
            AccentButton(if (busy) tr("Lendo… $progress", "Reading… $progress") else tr("Importar", "Import")) {
                if (busy || url.isBlank()) return@AccentButton
                busy = true; err = null
                scope.launch {
                    // Spotify playlists: read the full list on the phone first; if that fails the server still brings the first 100
                    val read = if (SpotifyReader.playlistId(url) != null) runCatching { SpotifyReader.read(ctx, url) { n, t -> progress = if (t > 0) "$n/$t" else "$n" } }.getOrNull() else null
                    runCatching { app.api.importPlaylist(url.trim(), name.ifBlank { read?.name ?: "" }, collab, mode, read?.items?.takeIf { it.length() > 0 }) }
                        .onSuccess { r ->
                            haptic(Haptic.Success)
                            app.store.toast.tryEmit(if (r.optBoolean("resolving")) tr("“${r.optString("name")}”: lendo ${plural(r.optInt("total"), "faixa", "faixas")} — vão aparecendo aos poucos", "“${r.optString("name")}”: reading ${plural(r.optInt("total"), "song", "songs")}, they will show up little by little") else tr("“${r.optString("name")}”: ${plural(r.optInt("total"), "faixa", "faixas")} · ${r.optInt("existing")} no acervo · ${r.optInt("queued")} baixando", "“${r.optString("name")}”: ${plural(r.optInt("total"), "song", "songs")} · ${r.optInt("existing")} in the library · ${r.optInt("queued")} downloading") + (if (r.optBoolean("truncated")) tr(" · o Spotify só liberou as 100 primeiras", " · Spotify only let us read the first 100") else ""))
                            app.refresh()
                            // an answer without the id (server change / partial import) used to crash here, outside runCatching
                            val id = r.optInt("playlistId").takeIf { it > 0 }
                            if (id == null) app.store.toast.tryEmit(tr("Importação iniciada, mas o servidor não informou a playlist", "Import started, but the server did not say which playlist"))
                            onDone(id)
                        }
                        .onFailure { err = it.message; busy = false }
                }
            }
        },
        dismissButton = { GhostButton(tr("Cancelar", "Cancel")) { if (!busy) onDone(null) } })
}

@Composable
fun ImportCard(i: ImportStatus, onChanged: () -> Unit) {
    val app = App.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val src = if (i.source == "spotify") "Spotify" else "link"
    var syncing by remember { mutableStateOf<String?>(null) }
    val color = if (i.done) Rize.Ok else Rize.Kakugan
    val p by animateFloatAsState(if (i.total > 0) i.ready.toFloat() / i.total else 0f, RizeMotion.sheet(), label = "imp")
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp).inkPanel().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LiveMark(tr("${if (i.done) "Importada" else "Importando"} do $src", "${if (i.done) "Imported" else "Importing"} from $src"), color = color)
        Text(buildString {
            append(tr("${i.ready}/${i.total} prontas", "${i.ready}/${i.total} ready"))
            if (i.running > 0) append(tr(" · ${i.running} baixando", " · ${i.running} downloading"))
            if (i.pending - i.running > 0) append(tr(" · ${i.pending - i.running} na fila", " · ${i.pending - i.running} queued"))
            if (i.failed > 0) append(tr(" · ${i.failed} ${if (i.failed == 1) "falhou" else "falharam"}", " · ${i.failed} failed"))
        }, style = Type.tech)
        // progress as zipper teeth: ready teeth turn crimson (green once the import is done)
        Canvas(Modifier.fillMaxWidth().height(10.dp)) {
            val pitch = 6.dp.toPx(); val tooth = 2.dp.toPx(); val th = 7.dp.toPx(); val cy = size.height / 2
            val n = (size.width / pitch).toInt().coerceAtLeast(1)
            for (k in 0 until n) {
                val y = if (k % 2 == 0) cy - th * 0.75f else cy - th * 0.25f
                drawRect(if ((k + 0.5f) / n <= p) color else Rize.Text.copy(alpha = 0.22f), Offset(k * pitch + (pitch - tooth) / 2, y), Size(tooth, th))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton(if (syncing != null) tr("Lendo… $syncing", "Reading… $syncing") else tr("Sincronizar", "Sync")) {
                if (syncing != null) return@GhostButton
                syncing = ""
                scope.launch {
                    val read = if (i.source == "spotify" && SpotifyReader.playlistId(i.url) != null)
                        runCatching { SpotifyReader.read(ctx, i.url) { n, t -> syncing = if (t > 0) "$n/$t" else "$n" } }.onFailure { app.store.toast.tryEmit(tr("Não consegui ler o Spotify — sincronizando as 100 primeiras", "Couldn't read Spotify, syncing the first 100")) }.getOrNull() else null
                    runCatching { app.api.syncImport(i.id, read?.items?.takeIf { it.length() > 0 }) }.onSuccess { r ->
                        app.store.toast.tryEmit(when {
                            r.optBoolean("resolving") -> tr("Sincronizando ${plural(r.optInt("total"), "faixa", "faixas")} — as novas vão aparecendo", "Syncing ${plural(r.optInt("total"), "song", "songs")}, the new ones will show up")
                            r.optInt("queued") + r.optInt("existing") > 0 -> r.optInt("queued").let { q -> if (q == 1) tr("1 nova baixando", "1 new downloading") else tr("$q novas baixando", "$q new downloading") }
                            else -> tr("Já está em dia", "Already up to date")
                        }); onChanged()
                    }.onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) }
                    syncing = null
                }
            }
            if (i.failed > 0) GhostButton(tr("Tentar de novo", "Try again"), color = Rize.Error) { scope.launch { runCatching { app.api.retryImport(i.id) }; onChanged() } }
            GhostButton(tr("Abrir original", "Open original")) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(i.url))) } }
        }
        if (i.failedItems.isNotEmpty()) Column {
            Text(tr("falharam", "failed"), style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.padding(bottom = 2.dp))
            i.failedItems.take(5).forEachIndexed { k, (title, artist) ->
                Row(Modifier.fillMaxWidth().drawLedgerRule().padding(vertical = 6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    LedgerNo(k + 1, current = false)
                    Text("$title — $artist", style = Type.sub, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            if (i.failedItems.size > 5) Text("+ ${i.failedItems.size - 5}", style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.padding(top = 4.dp))
        }
    }
}

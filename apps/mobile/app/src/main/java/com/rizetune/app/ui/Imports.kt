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
    AlertDialog(onDismissRequest = { if (!busy) onDone(null) }, containerColor = Rize.Surface, shape = androidx.compose.ui.graphics.RectangleShape,
        modifier = Modifier.border(1.5.dp, Rize.Text.copy(alpha = 0.6f)),
        title = { Column { Kicker("Spotify · YouTube"); Text("IMPORTAR PLAYLIST", style = Type.h2, modifier = Modifier.padding(top = 6.dp)); InkStroke(Modifier.padding(top = 4.dp), width = 40.dp, height = 4.dp) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Cole o link de uma playlist ou álbum do Spotify, ou de uma playlist do YouTube. As músicas aparecem na hora e já dá para ouvir.", style = Type.sub)
                OutlinedTextField(url, { url = it }, label = { Text("LINK", style = Type.tech) }, maxLines = 4, modifier = Modifier.fillMaxWidth())
                if (SpotifyReader.playlistId(url) != null) Text("Playlist do Spotify: o app lê a lista inteira (sem limite de 100) — pode levar ~1 min em playlists grandes.", style = Type.sub.copy(color = Rize.TextMuted))
                OutlinedTextField(name, { name = it }, label = { Text("NOME (OPCIONAL)", style = Type.tech) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Column(Modifier.weight(1f)) { Text("Colaborativa", style = Type.title); Text("QUEM USA O SERVIDOR PODE ADICIONAR", style = Type.tech.copy(fontSize = 10.sp), maxLines = 1) }
                    InkSwitch(collab, { collab = it })
                }
                err?.let { Text(it, style = Type.sub.copy(color = Rize.Error)) }
                if (busy) Countdown()
            }
        },
        confirmButton = {
            AccentButton(if (busy) "Lendo… $progress" else "Importar") {
                if (busy || url.isBlank()) return@AccentButton
                busy = true; err = null
                scope.launch {
                    // Spotify playlists: read the full list on the phone first; if that fails the server still brings the first 100
                    val read = if (SpotifyReader.playlistId(url) != null) runCatching { SpotifyReader.read(ctx, url) { n, t -> progress = if (t > 0) "$n/$t" else "$n" } }.getOrNull() else null
                    runCatching { app.api.importPlaylist(url.trim(), name.ifBlank { read?.name ?: "" }, collab, mode, read?.items?.takeIf { it.length() > 0 }) }
                        .onSuccess { r ->
                            haptic(Haptic.Success)
                            app.store.toast.tryEmit(if (r.optBoolean("resolving")) "“${r.optString("name")}”: lendo ${plural(r.optInt("total"), "faixa", "faixas")} — vão aparecendo aos poucos" else "“${r.optString("name")}”: ${plural(r.optInt("total"), "faixa", "faixas")} · ${r.optInt("existing")} no acervo · ${r.optInt("queued")} baixando" + (if (r.optBoolean("truncated")) " · o Spotify só liberou as 100 primeiras" else ""))
                            app.refresh()
                            // an answer without the id (server change / partial import) used to crash here, outside runCatching
                            val id = r.optInt("playlistId").takeIf { it > 0 }
                            if (id == null) app.store.toast.tryEmit("Importação iniciada, mas o servidor não informou a playlist")
                            onDone(id)
                        }
                        .onFailure { err = it.message; busy = false }
                }
            }
        },
        dismissButton = { GhostButton("Cancelar") { if (!busy) onDone(null) } })
}

@Composable
fun ImportCard(i: ImportStatus, onChanged: () -> Unit) {
    val app = App.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val src = if (i.source == "spotify") "Spotify" else "YouTube"
    var syncing by remember { mutableStateOf<String?>(null) }
    val color = if (i.done) Rize.Ok else Rize.Kakugan
    val p by animateFloatAsState(if (i.total > 0) i.ready.toFloat() / i.total else 0f, RizeMotion.sheet(), label = "imp")
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp).inkPanel().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LiveMark("${if (i.done) "Importada" else "Importando"} do $src", color = color)
        Text(buildString {
            append("${i.ready}/${i.total} PRONTAS")
            if (i.running > 0) append(" · ${i.running} BAIXANDO")
            if (i.pending - i.running > 0) append(" · ${i.pending - i.running} NA FILA")
            if (i.failed > 0) append(" · ${i.failed} ${if (i.failed == 1) "FALHOU" else "FALHARAM"}")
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
            GhostButton(if (syncing != null) "Lendo… $syncing" else "Sincronizar") {
                if (syncing != null) return@GhostButton
                syncing = ""
                scope.launch {
                    val read = if (i.source == "spotify" && SpotifyReader.playlistId(i.url) != null)
                        runCatching { SpotifyReader.read(ctx, i.url) { n, t -> syncing = if (t > 0) "$n/$t" else "$n" } }.onFailure { app.store.toast.tryEmit("Não consegui ler o Spotify — sincronizando as 100 primeiras") }.getOrNull() else null
                    runCatching { app.api.syncImport(i.id, read?.items?.takeIf { it.length() > 0 }) }.onSuccess { r ->
                        app.store.toast.tryEmit(when {
                            r.optBoolean("resolving") -> "Sincronizando ${plural(r.optInt("total"), "faixa", "faixas")} — as novas vão aparecendo"
                            r.optInt("queued") + r.optInt("existing") > 0 -> r.optInt("queued").let { q -> if (q == 1) "1 nova baixando" else "$q novas baixando" }
                            else -> "Já está em dia"
                        }); onChanged()
                    }.onFailure { app.store.toast.tryEmit(it.message ?: "erro") }
                    syncing = null
                }
            }
            if (i.failed > 0) GhostButton("Tentar de novo", color = Rize.Error) { scope.launch { runCatching { app.api.retryImport(i.id) }; onChanged() } }
            GhostButton("Abrir original") { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(i.url))) } }
        }
        if (i.failedItems.isNotEmpty()) Column {
            Text("FALHARAM", style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.padding(bottom = 2.dp))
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

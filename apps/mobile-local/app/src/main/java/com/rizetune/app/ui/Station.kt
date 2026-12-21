package com.rizetune.app.ui

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rizetune.app.App
import com.rizetune.app.data.Rewind
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
fun StationScreen() {
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    val nav = LocalNav.current
    var period by remember { mutableStateOf("month") }
    val rewind by load(period) { app.api.rewind(period) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = BottomSpace), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            ChapterHeader("04", "Rize Recap", "Relatório CCG · só neste celular", "録") {
                Box(Modifier.clip(CircleShape).clickable { nav.tab(Route.Settings) }) { Avatar(38) }
            }
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("week" to "7 dias", "month" to "30 dias", "year" to "Ano", "all" to "Tudo")) { (k, l) -> MChip(l, period == k) { period = k } }
            }
        }
        val rw = rewind
        if (rw == null || rw.isFailure) item { Loading(rw) }
        rw?.getOrNull()?.let { r ->
            if (r.plays == 0) item { EmptyState("Nada registrado neste período. Toque algo e volte aqui.") }
            else {
                item { RecapCards(r) }
                item {
                    var export by remember { mutableStateOf(false) }
                    GhostButton("Exportar imagem") { export = true }
                    if (export) RecapExportDialog(r, mapOf("week" to "7 dias", "month" to "30 dias", "year" to "Ano", "all" to "Tudo")[period] ?: period,
                        ProfileStore.profile.value?.displayName?.takeIf { it.isNotBlank() } ?: app.session.user?.username?.takeIf { it.isNotBlank() } ?: "Ouvinte") { export = false }
                }
                item { SectionHeader("Top faixas") }
                itemsIndexed(r.topTracks.take(5)) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(r.topTracks, i, "RIZE RECAP") }) }
                if (r.discovered.isNotEmpty()) item {
                    SectionHeader("Descobertas")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(r.discovered) { name ->
                        val scope = rememberCoroutineScope()
                        MChip(name, false) {
                            // the recap only carries the name: find the artist and open it
                            scope.launch {
                                val a = runCatching { app.api.search(name).artists }.getOrNull().orEmpty()
                                val hit = a.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: a.firstOrNull()
                                if (hit != null) nav.go(Route.Artist(hit.id)) else app.store.toast.tryEmit("Artista não encontrado")
                            }
                        }
                    } }
                }
            }
        }
    }
}

@Composable
private fun Card(border: Color = Rize.Border, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().clip(androidx.compose.ui.graphics.RectangleShape).inkPanel(borderColor = border.takeIf { it != Rize.Border }).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)

/** Rize Recap as a CCG investigation report: file number, minutes, a ledger of stats and a rotated RATE stamp. */
@Composable
private fun RecapCards(r: Rewind) {
    val type = RecapExport.listenerType(r)
    val file = RecapExport.fileNo(r)
    @Composable fun line(k: String, v: String) = Row(Modifier.fillMaxWidth()
        .drawLedgerRule()
        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(k, style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.weight(1f))
        Text(v, style = Type.title, maxLines = 1)
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.fillMaxWidth().inkPanel().screentone(alpha = 0.05f).padding(18.dp)) {
            Box(Modifier.fillMaxWidth()) {
                Column {
                    Text("RELATÓRIO CCG · ARQUIVO Nº $file", style = Type.tech.copy(color = Rize.Kakugan))
                    Text("INVESTIGAÇÃO DE OUVINTE · 20º DISTRITO", style = Type.tech.copy(color = Rize.TextMuted, fontSize = 10.sp))
                    Text("%,d".format(r.minutes).replace(',', '.'), style = Type.display.copy(fontSize = 64.sp, lineHeight = 64.sp), modifier = Modifier.padding(top = 10.dp))
                    Text("MINUTOS OUVIDOS", style = Type.tech)
                }
                RateStamp(ccgRate(r.minutes.toLong()), Modifier.align(Alignment.TopEnd).padding(top = 22.dp, end = 2.dp))
            }
            Spacer(Modifier.height(12.dp))
            line("PLAYS", "${r.plays}")
            line("FAIXAS ÚNICAS", "${r.uniqueTracks}")
            line("ARTISTAS", "${r.uniqueArtists}")
            line("ARTISTA Nº 001", r.topArtists.firstOrNull()?.let { "${it.first} · ${it.second} min" } ?: "—")
            line("PERFIL", type)
            if (r.jamSessions > 0) line("EM DUPLA (JAM)", "${r.jamMinutes} min · ${plural(r.jamSessions, "sessão", "sessões")}")
            Text("RELÓGIO · 00–23 H", style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
            val max = (r.clock.maxOrNull() ?: 1).coerceAtLeast(1)
            Canvas(Modifier.fillMaxWidth().height(40.dp)) {
                val bw = size.width / 24
                r.clock.forEachIndexed { h, m ->
                    val bh = 2f + (m.toFloat() / max) * (size.height - 2f)
                    drawRect(Rize.Kakugan.copy(alpha = 0.3f + 0.7f * m / max), Offset(h * bw + 1, size.height - bh), Size(bw - 3, bh))
                }
            }
        }
        Column {
            r.topArtists.take(5).forEachIndexed { i, (name, min, cover) ->
                Row(Modifier.fillMaxWidth().drawLedgerRule().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LedgerNo(i + 1, false)
                    Cover(cover, 128, Modifier.size(40.dp).clip(CircleShape), 21.dp)
                    Text(name, style = Type.title, modifier = Modifier.weight(1f), maxLines = 1)
                    Text("$min MIN", style = Type.tech)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Ajustes
@Composable
fun SettingsScreen() {
    val app = App.instance
    val nav = LocalNav.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var lyricsOn by remember { mutableStateOf(app.api.onlineLyrics) }
    var hideWa by remember { mutableStateOf(app.api.hideWhatsApp) }
    var pickFolders by remember { mutableStateOf(false) }
    if (pickFolders) FolderPicker(first = false) { pickFolders = false }
    var confirmWipe by remember { mutableStateOf(false) }
    /** A backup most of whose songs were not found here: kept until the user decides. */
    var mismatch by remember { mutableStateOf<Pair<String, com.rizetune.app.data.RestoreMismatch>?>(null) }
    fun restore(json: String, force: Boolean) = scope.launch {
        runCatching { app.api.importBackup(json, force) }
            .onSuccess { app.rescan(); app.store.toast.tryEmit("Backup restaurado") }
            .onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (e is com.rizetune.app.data.RestoreMismatch) mismatch = json to e else app.store.toast.tryEmit("Falhou: ${e.message}")
            }
    }
    val stats by load { app.api.tracks().let { ts -> Triple(ts.size, ts.map { it.album.id }.distinct().size, ts.sumOf { it.durationMs } / 3_600_000) } }
    val exportTo = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(app.api.exportBackup().toByteArray()) } } }
                .onSuccess { app.store.toast.tryEmit("Backup salvo") }.onFailure { app.store.toast.tryEmit("Falhou: ${it.message}") }
        }
    }
    val importFrom = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } } }
                .onSuccess { restore(it, force = false) }.onFailure { app.store.toast.tryEmit("Falhou: ${it.message}") }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { if (nav.stack.size > 1) IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() }; ChapterHeader("07", "Ajustes", "Sala de controle", "設") }
        item {
            Card {
                Kicker("Acervo do celular")
                stats?.getOrNull()?.let { (n, al, h) -> Text(listOf(plural(n, "faixa", "faixas"), plural(al, "álbum", "álbuns"), plural(h.toInt(), "hora", "horas")).joinToString(" · ").uppercase(), style = Type.tech.copy(color = Rize.Ok)) }
                Text("As músicas vêm das pastas que você escolheu. Arquivos novos aparecem sozinhos; se algo não apareceu, reescaneie.", style = Type.sub)
                Row(Modifier.fillMaxWidth().clickable { pickFolders = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Pastas da biblioteca", style = Type.title)
                        Text("Escolha quais pastas do celular entram no acervo.", style = Type.sub)
                    }
                    Text("ESCOLHER", style = Type.tech.copy(color = Rize.Accent))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Ocultar áudios do WhatsApp", style = Type.title)
                        Text("Mensagens de voz e áudios recebidos não aparecem, mesmo fora da pasta do WhatsApp.", style = Type.sub)
                    }
                    InkSwitch(hideWa, { hideWa = it; app.api.hideWhatsApp = it; app.rescan() })
                }
                Text("Músicas baixadas pelo app ficam em Música/RizeTune.", style = Type.sub)
                GhostButton("Reescanear") { app.rescan(); app.store.toast.tryEmit("Acervo atualizado") }
            }
        }
        item { CustomizeCard() }
        item {
            Card {
                Kicker("Privacidade & dados")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Buscar letras online (LRCLIB)", style = Type.title)
                        Text("Envia só título/artista da música que está tocando. Desligado, o app não usa a internet para música.", style = Type.sub)
                    }
                    InkSwitch(lyricsOn, { lyricsOn = it; app.api.onlineLyrics = it })
                }
                Text("Curtidas, notas, playlists e histórico ficam só neste celular. Faça backup para levar a outro aparelho.", style = Type.sub)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton("Exportar backup") { exportTo.launch("rizetune-backup.json") }
                    GhostButton("Restaurar") { importFrom.launch(arrayOf("application/json", "*/*")) }
                }
                GhostButton("Apagar dados do app", color = Rize.Error) { confirmWipe = true }
            }
        }
        item {
            Card {
                Kicker("Sobre")
                LedgerLine("Versão", "RizeTune ${com.rizetune.app.BuildConfig.VERSION_NAME}")
                GhostButton("Verificar atualização") { scope.launch { if (Updater.check() == null) app.store.toast.tryEmit("Você já está na versão mais nova") } }
                LedgerLine("Dispositivo", app.session.deviceName)
                GhostButton("Ver tutorial (gesto L)") { Tutorial.replay() }
            }
        }
    }
    if (confirmWipe) AlertDialog(onDismissRequest = { confirmWipe = false }, containerColor = Rize.Elevated,
        title = { Text("Apagar tudo?", style = Type.h2) },
        text = { Text("Curtidas, notas, playlists e histórico deste app serão apagados. Seus arquivos de música NÃO são apagados. Não dá para desfazer.", style = Type.sub) },
        confirmButton = { TextButton({
            confirmWipe = false
            scope.launch {
                runCatching { app.api.wipe() }
                    .onSuccess { app.rescan(); app.store.toast.tryEmit("Dados apagados") }.onFailure { app.store.toast.tryEmit("Falhou: ${it.message}") }
            }
        }) { Text("Apagar", color = Rize.Error) } },
        dismissButton = { TextButton({ confirmWipe = false }) { Text("Cancelar", color = Rize.TextSecondary) } })
    mismatch?.let { (json, e) ->
        AlertDialog(onDismissRequest = { mismatch = null }, containerColor = Rize.Elevated,
            title = { Text("Restaurar mesmo assim?", style = Type.h2) },
            text = { Text("Só ${e.kept} de ${e.total} músicas do backup foram encontradas neste aparelho. Confira se a biblioteca terminou de carregar. " +
                "Restaurando agora, o que não foi encontrado fica de fora. Os dados atuais são guardados numa cópia antes.", style = Type.sub) },
            confirmButton = { TextButton({ mismatch = null; restore(json, force = true) }) { Text("Restaurar mesmo assim", color = Rize.Error) } },
            dismissButton = { TextButton({ mismatch = null }) { Text("Cancelar", color = Rize.TextSecondary) } })
    }
}

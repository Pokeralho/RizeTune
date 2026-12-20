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
import com.rizetune.app.data.Blend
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
        item { ChapterHeader("06", "Anteiku", "Jam, Connect e Recap", "喫") }
        item { PeopleEntry() }
        item { JamCard() }
        item { ConnectCard() }
        item { BlendsSection() }
        item { SectionHeader("Rize Recap") }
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

@Composable
private fun JamCard() {
    val app = App.instance
    val jam by app.hub.jam.collectAsState()
    val drift by app.hub.drift.collectAsState()
    var code by remember { mutableStateOf("") }
    val j = jam
    Card(if (j != null) Rize.Kakugan else Rize.Border) {
        if (j == null) {
            Kicker("Sessão compartilhada")
            Text("JAM", style = Type.display.copy(fontSize = 34.sp))
            Text("Ouçam juntos em sincronia (±40 ms) com fila colaborativa.", style = Type.sub)
            AccentButton("Abrir sessão") { app.live.createJam() }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, placeholder = { Text("código de 6 dígitos") }, singleLine = true, modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                GhostButton("Entrar") { if (code.length == 6) app.live.joinJam(code) }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiveMark("Ao vivo · " + plural(j.online.size, "ouvinte", "ouvintes"), Modifier.weight(1f))
                Text("±${kotlin.math.abs(drift)} MS", style = Type.tech.copy(color = Rize.TextMuted))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("JAM", style = Type.display.copy(fontSize = 34.sp))
                Text(j.code, style = Type.tech.copy(color = Rize.Kakugan, fontSize = 16.sp, letterSpacing = 3.sp), modifier = Modifier.border(1.5.dp, Rize.Kakugan).padding(horizontal = 8.dp, vertical = 2.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                j.members.forEach { (id, name) ->
                    val on = id in j.online
                    Box(Modifier.size(34.dp).clip(CircleShape).background(if (on) Rize.Kakugan else Rize.Elevated).border(2.dp, Rize.Surface, CircleShape), contentAlignment = Alignment.Center) {
                        Text(name.take(1).uppercase(), style = Type.h2.copy(fontSize = 14.sp, color = if (on) Rize.OnAccent else Rize.TextMuted))
                    }
                }
            }
            j.lastAction?.let { Text(it, style = Type.sub) }
            Text("FILA DO JAM", style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.padding(top = 4.dp))
            if (j.queue.isEmpty()) Text("Vazia — adicione pelo ⋯ das faixas.", style = Type.sub.copy(color = Rize.TextMuted))
            Column {
                j.queue.take(6).forEachIndexed { n, (tid, by, key) ->
                    val t by load(tid) { app.live.track(tid) }
                    Row(Modifier.fillMaxWidth().drawLedgerRule().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LedgerNo(n + 1, false)
                        Cover(t?.getOrNull()?.album?.coverHash, 128, Modifier.size(38.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t?.getOrNull()?.title ?: "…", style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("POR ${by.uppercase()}", style = Type.tech, maxLines = 1)
                        }
                        IconBtn(Ico.Close, "Remover", size = 32.dp, iconSize = 16.dp) { app.live.dequeue(key) }
                    }
                }
            }
            GhostButton("Sair do Jam") { app.live.leaveJam() }
        }
    }
}

@Composable
private fun ConnectCard() {
    val app = App.instance
    val devices by app.live.devices.collectAsState()
    val connected by app.live.connected.collectAsState()
    Card {
        Kicker("Connect")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("DISPOSITIVOS", style = Type.display.copy(fontSize = 34.sp), modifier = Modifier.weight(1f))
            if (devices.isNotEmpty()) Text(plural(devices.size, "aparelho", "aparelhos").uppercase(), style = Type.tech)
        }
        if (!connected) LiveMark("Reconectando…", color = Rize.Warn)
        if (devices.isEmpty()) Text("Abra o RizeTune no PC ou no navegador — eles aparecem aqui para controle remoto e handoff.", style = Type.sub)
        Column {
            devices.forEachIndexed { n, d ->
                Column(Modifier.fillMaxWidth().drawLedgerRule().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LedgerNo(n + 1, d.playing)
                        Column(Modifier.weight(1f)) {
                            Text(d.name, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(d.title?.let { "${if (d.playing) "TOCANDO" else "PAUSADO"} · $it — ${d.artist}".uppercase() } ?: "PARADO",
                                style = Type.tech.copy(color = if (d.playing) Rize.Kakugan else Rize.TextMuted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Row(Modifier.padding(start = 42.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconBtn(Ico.Prev, "Anterior", size = 36.dp, iconSize = 18.dp) { app.live.remote(d.id, "prev") }
                        IconBtn(if (d.playing) Ico.Pause else Ico.Play, "Tocar/pausar", tint = Rize.Text, size = 36.dp, iconSize = 18.dp) { app.live.remote(d.id, "toggle") }
                        IconBtn(Ico.Next, "Próxima", size = 36.dp, iconSize = 18.dp) { app.live.remote(d.id, "next") }
                        Spacer(Modifier.weight(1f))
                        GhostButton("Transferir") { app.live.transferTo(d.id) }
                    }
                }
            }
        }
    }
}

@Composable
private fun BlendView(b: Blend) {
    val app = App.instance
    val scope = rememberCoroutineScope()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.padding(vertical = 8.dp)) {
        Box(Modifier.size(110.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                drawArc(Rize.Kakugan, 0f, 360f, false, style = Stroke(5.dp.toPx()))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${b.compatibility}%", style = Type.display.copy(fontSize = 30.sp))
                Text("COMPATÍVEIS", style = Type.tech.copy(fontSize = 8.sp))
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${App.instance.session.user?.username} + ${b.withName}", style = Type.h2)
            Text(if (b.shared.isNotEmpty()) "Em comum: ${b.shared.joinToString()}" else if (b.enoughData) "Gostos diferentes — ótimo para descobertas." else "Ouçam mais para o Blend ficar preciso.", style = Type.sub)
            if (b.tracks.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccentButton("Tocar Blend") { app.hub.playContext(b.tracks, 0, "BLEND • ${b.withName}".uppercase()) }
                GhostButton("Salvar") { scope.launch { runCatching { app.api.createPlaylist("Blend • ${app.session.user?.username} + ${b.withName}", true, b.tracks.map { it.id }) }.onSuccess { app.refresh(); app.store.toast.tryEmit("Blend salvo como playlist") } } }
            }
        }
    }
}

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
    val scope = rememberCoroutineScope()
    var profile by remember { mutableStateOf(app.offline.profile) }
    var cur by remember { mutableStateOf("") }
    var nxt by remember { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { if (nav.stack.size > 1) IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() }; ChapterHeader("07", "Ajustes", "Sala de controle", "設") }
        item { PeopleEntry() }
        item { CustomizeCard() }
        item {
            Card {
                Kicker("Atualizações")
                LedgerLine("Versão", com.rizetune.app.BuildConfig.VERSION_NAME)
                GhostButton("Verificar atualização") { scope.launch { if (Updater.check() == null) app.store.toast.tryEmit("Você já está na versão mais nova") } }
                GhostButton("Ver tutorial dos gestos") { Tutorial.replay() }
            }
        }
        item {
            Card {
                Kicker("Qualidade offline")
                Text("Original = arquivo do HDD sem recompressão (FLAC/M4A). Opus 160 = transcodificado no servidor, economiza espaço sem perda audível.", style = Type.sub)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("opus160" to "Opus 160", "opus256" to "Opus 256", "original" to "Original").forEach { (k, l) -> MChip(l, profile == k, Rize.Ok) { profile = k; app.offline.profile = k } }
                }
                LedgerLine("No aparelho", "${"%.1f".format(app.offline.totalBytes() / 1e6)} MB")
                LedgerLine("Scrobbles pendentes", "${app.scrobbler.pending()}")
            }
        }
        item {
            Card {
                Kicker("Trocar senha")
                OutlinedTextField(cur, { cur = it }, label = { Text("Senha atual") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(nxt, { nxt = it }, label = { Text("Nova senha (mín. 8)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                AccentButton("Salvar") {
                    scope.launch {
                        runCatching { app.api.changePassword(cur, nxt) }
                            .onSuccess { cur = ""; nxt = ""; app.store.toast.tryEmit("Senha alterada · seus outros aparelhos precisam entrar de novo") }.onFailure { app.store.toast.tryEmit(it.message ?: "erro") }
                    }
                }
            }
        }
        item {
            Card {
                Kicker("Conta")
                LedgerLine("Usuário", app.session.user?.username ?: "—")
                LedgerLine("Servidor", app.session.server.removePrefix("https://").removePrefix("http://"))
                LedgerLine("Dispositivo", app.session.deviceName)
                GhostButton("Sair", color = Rize.Error) { app.signOut() }
            }
        }
    }
}

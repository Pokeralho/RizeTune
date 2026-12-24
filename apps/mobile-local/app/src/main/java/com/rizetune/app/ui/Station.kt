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
import com.rizetune.app.both
import com.rizetune.app.data.artistLabel
import com.rizetune.app.Lang
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.data.Rewind
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The Recap's periods: key of the request → name. */
private fun periods() = listOf("week" to tr("7 dias", "7 days"), "month" to tr("30 dias", "30 days"), "year" to tr("Ano", "Year"), "all" to tr("Tudo", "All time"))

@Composable
fun StationScreen() {
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    val nav = LocalNav.current
    var period by remember { mutableStateOf("month") }
    val rewind by load(period) { app.api.rewind(period) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = BottomSpace), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            ScreenTitle("Rize Recap", tr("Relatório CCG · só neste celular", "CCG report · only on this phone")) {
                Box(Modifier.clip(CircleShape).clickable { nav.tab(Route.Settings) }) { Avatar(38) }
            }
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(periods()) { (k, l) -> MChip(l, period == k) { period = k } }
            }
        }
        val rw = rewind
        if (rw == null || rw.isFailure) item { Loading(rw) }
        rw?.getOrNull()?.let { r ->
            if (r.plays == 0) item { EmptyState(tr("Nada registrado neste período. Toque algo e volte aqui.", "Nothing recorded in this period. Play something and come back.")) }
            else {
                item { RecapCards(r) }
                item {
                    var export by remember { mutableStateOf(false) }
                    GhostButton(tr("Exportar imagem", "Export image")) { export = true }
                    if (export) RecapExportDialog(r, periods().toMap()[period] ?: period,
                        ProfileStore.profile.value?.displayName?.takeIf { it.isNotBlank() } ?: app.session.user?.username?.takeIf { it.isNotBlank() } ?: tr("Ouvinte", "Listener")) { export = false }
                }
                item { SectionHeader(tr("Top faixas", "Top songs")) }
                itemsIndexed(r.topTracks.take(5)) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(r.topTracks, i, both("Rize Recap")) }) }
                if (r.discovered.isNotEmpty()) item {
                    SectionHeader(tr("Descobertas", "Discoveries"))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(r.discovered) { name ->
                        val scope = rememberCoroutineScope()
                        MChip(name, false) {
                            // the recap only carries the name: find the artist and open it
                            scope.launch {
                                val a = runCatching { app.api.search(name).artists }.getOrNull().orEmpty()
                                val hit = a.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: a.firstOrNull()
                                if (hit != null) nav.go(Route.Artist(hit.id)) else app.store.toast.tryEmit(tr("Artista não encontrado", "Artist not found"))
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
    Column(Modifier.fillMaxWidth().clip(Corner).inkPanel(borderColor = border.takeIf { it != Rize.Border }).padding(18.dp),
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
                    Text(tr("Relatório CCG · arquivo $file", "CCG report · file $file"), style = Type.tech.copy(color = Rize.Kakugan))
                    Text(tr("Investigação de ouvinte", "Listener investigation"), style = Type.tech.copy(color = Rize.TextMuted, fontSize = Type.small(12)))
                    Text("%,d".format(Lang.locale, r.minutes), style = Type.display.copy(fontSize = Type.big(64)), modifier = Modifier.padding(top = 10.dp))
                    Text(tr("Minutos ouvidos", "Minutes played"), style = Type.tech)
                }
                RateStamp(ccgRate(r.minutes.toLong()), Modifier.align(Alignment.TopEnd).padding(top = 22.dp, end = 2.dp))
            }
            Spacer(Modifier.height(12.dp))
            line("Plays", "${r.plays}")
            line(tr("Faixas únicas", "Unique songs"), "${r.uniqueTracks}")
            line(tr("Artistas", "Artists"), "${r.uniqueArtists}")
            line(tr("Artista nº 1", "Artist no. 1"), r.topArtists.firstOrNull()?.let { "${artistLabel(it.first)} · ${it.second} min" } ?: "—")
            line(tr("Perfil", "Profile"), type)
            if (r.jamSessions > 0) line(tr("Em dupla (Jam)", "Together (Jam)"), tr("${r.jamMinutes} min · ${plural(r.jamSessions, "sessão", "sessões")}", "${r.jamMinutes} min · ${plural(r.jamSessions, "session", "sessions")}"))
            Text(tr("Horas do dia, de 0 a 23", "Hours of the day, 0 to 23"), style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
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
                    Cover(cover, 128, Modifier.size(40.dp).clip(CircleShape))
                    Text(name, style = Type.title, modifier = Modifier.weight(1f), maxLines = 1)
                    Text("$min min", style = Type.tech)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Ajustes
/** A setting: its name, what it does, and the switch. */
@Composable
fun SwitchRow(title: String, sub: String, on: Boolean, change: (Boolean) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) { Text(title, style = Type.title); Text(sub, style = Type.sub) }
        InkSwitch(on, change)
    }

/** Videos: on or off, the floating players, how sharp. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoCard() {
    val hub = App.instance.hub
    val lines by hub.lines.collectAsState()
    CardTitle(tr("Vídeo", "Video"))
    SwitchRow(tr("Player de vídeo", "Video player"), tr("Desligado, o app toca só o áudio e esconde os botões de vídeo.", "When off, the app plays only the sound and hides the video buttons."), VideoPrefs.on) { VideoPrefs.on = it }
    if (!VideoPrefs.on) return
    SwitchRow(tr("Mini player de vídeo", "Mini video player"), tr("Ao fechar o player, o vídeo continua num canto do app.", "When you close the player, the video goes on in a corner of the app."), VideoPrefs.mini) { VideoPrefs.mini = it }
    SwitchRow(tr("Janela ao sair do app", "Window when leaving the app"), tr("O vídeo continua flutuando sobre os outros apps.", "The video keeps floating over the other apps."), VideoPrefs.pip) { VideoPrefs.pip = it }
    Kicker(tr("Qualidade", "Quality"))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (n in listOf(0, 360, 480, 720, 1080)) MChip(if (n == 0) tr("Automática", "Automatic") else "${n}p", lines == n) { hub.pickLines(n) }
    }
    Text(tr("Automática usa 720p no Wi-Fi e 480p nos dados móveis.", "Automatic uses 720p on Wi-Fi and 480p on mobile data."), style = Type.sub)
}

/** "Tocar ao conectar o fone". */
@Composable
private fun HeadphonesCard() {
    val app = App.instance
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var wired by remember { mutableStateOf(app.headset.wired) }
    var bt by remember { mutableStateOf(app.headset.bluetooth) }
    fun allowed() = android.os.Build.VERSION.SDK_INT < 31 || ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED
    var closed by remember { mutableStateOf(allowed()) }   // works with the app closed too
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { closed = allowed() }
    CardTitle(tr("Fone de ouvido", "Headphones"))
    Text(tr("Ao conectar, a música continua de onde parou. Não interrompe ligações nem outro app que esteja tocando.", "When connected, the music goes on from where it stopped. It never interrupts a call or another app that is playing."), style = Type.sub)
    SwitchRow(tr("Tocar ao conectar fone com fio", "Play when wired headphones connect"), tr("Funciona com o app aberto e até 10 minutos depois de pausar.", "Works while the app is open and up to 10 minutes after you pause."), wired) { wired = it; app.headset.wired = it }
    SwitchRow(tr("Tocar ao conectar por Bluetooth", "Play when Bluetooth connects"), if (bt && !closed) tr("Sem a permissão de dispositivos próximos, só funciona com o app aberto.", "Without the nearby devices permission it only works while the app is open.")
        else tr("Vale para fones, caixas de som e o carro, mesmo com o app fechado.", "For headphones, speakers and the car, even with the app closed."), bt) {
        bt = it; app.headset.bluetooth = it
        if (it && !allowed()) ask.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
    }
    if (bt && !closed) GhostButton(tr("Permitir", "Allow")) { ask.launch(android.Manifest.permission.BLUETOOTH_CONNECT) }
}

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
            .onSuccess { app.rescan(); app.store.toast.tryEmit(tr("Backup restaurado", "Backup restored")) }
            .onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (e is com.rizetune.app.data.RestoreMismatch) mismatch = json to e else app.store.toast.tryEmit(tr("Falhou: ${e.message}", "Failed: ${e.message}"))
            }
    }
    val stats by load { app.api.tracks().let { ts -> Triple(ts.size, ts.filter { it.album.title != com.rizetune.app.data.NO_ALBUM.pt }.map { it.album.id }.distinct().size, ts.sumOf { it.durationMs } / 3_600_000) } }
    val exportTo = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(app.api.exportBackup().toByteArray()) } } }
                .onSuccess { app.store.toast.tryEmit(tr("Backup salvo", "Backup saved")) }.onFailure { app.store.toast.tryEmit(tr("Falhou: ${it.message}", "Failed: ${it.message}")) }
        }
    }
    val importFrom = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } } }
                .onSuccess { restore(it, force = false) }.onFailure { app.store.toast.tryEmit(tr("Falhou: ${it.message}", "Failed: ${it.message}")) }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { if (nav.stack.size > 1) IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() }; ScreenTitle(tr("Ajustes", "Settings"), tr("Sala de controle", "Control room")) }
        item {
            Card {
                CardTitle(tr("Acervo do celular", "Phone library"))
                stats?.getOrNull()?.let { (n, al, h) -> Text(listOf(plural(n, tr("faixa", "song"), tr("faixas", "songs")), plural(al, tr("álbum", "album"), tr("álbuns", "albums")), plural(h.toInt(), tr("hora", "hour"), tr("horas", "hours"))).joinToString(" · "), style = Type.tech.copy(color = Rize.Ok)) }
                Text(tr("As músicas vêm das pastas que você escolheu. Arquivos novos aparecem sozinhos; se algo não apareceu, reescaneie.", "The songs come from the folders you chose. New files show up on their own; if something is missing, rescan."), style = Type.sub)
                Row(Modifier.fillMaxWidth().clickable { pickFolders = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Pastas da biblioteca", "Library folders"), style = Type.title)
                        Text(tr("Escolha quais pastas do celular entram no acervo.", "Choose which folders on your phone go into the library."), style = Type.sub)
                    }
                    Text(tr("Escolher", "Choose"), style = Type.tech.copy(color = Rize.Accent))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Ocultar áudios do WhatsApp", "Hide WhatsApp audio"), style = Type.title)
                        Text(tr("Mensagens de voz e áudios recebidos não aparecem, mesmo fora da pasta do WhatsApp.", "Voice messages and audio you received are not shown, even outside the WhatsApp folder."), style = Type.sub)
                    }
                    InkSwitch(hideWa, { hideWa = it; app.api.hideWhatsApp = it; app.rescan() })
                }
                Text(tr("Músicas baixadas pelo app ficam em Música/RizeTune.", "Songs downloaded by the app are kept in Music/RizeTune."), style = Type.sub)
                GhostButton(tr("Reescanear", "Rescan")) { app.rescan(); app.store.toast.tryEmit(tr("Acervo atualizado", "Library updated")) }
            }
        }
        item { Card { GoogleAccountCard() } }
        item { Card { VideoCard() } }
        item { Card { HeadphonesCard() } }
        item {
            Card {
                CardTitle(tr("Gestos", "Gestures"))
                Text(tr("Desenhe com dois dedos em qualquer tela para curtir, pular, tocar uma playlist e mais. Crie os seus e escolha a função de cada um.", "Draw with two fingers on any screen to like, skip, play a playlist and more. Make your own and choose what each one does."), style = Type.sub)
                AccentButton(tr("Abrir gestos", "Open gestures")) { nav.go(Route.Gestures) }
            }
        }
        item { CustomizeCard() }
        item {
            Card {
                CardTitle(tr("Privacidade & dados", "Privacy & data"))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Buscar letras online (LRCLIB)", "Look for lyrics online (LRCLIB)"), style = Type.title)
                        Text(tr("Envia só título/artista da música que está tocando. Desligado, o app não usa a internet para música.", "Sends only the title and artist of the song that is playing. When off, the app does not use the internet for music."), style = Type.sub)
                    }
                    InkSwitch(lyricsOn, { lyricsOn = it; app.api.onlineLyrics = it })
                }
                Text(tr("Curtidas, notas, playlists e histórico ficam só neste celular. Faça backup para levar a outro aparelho.", "Liked songs, ratings, playlists and history stay only on this phone. Make a backup to take them to another device."), style = Type.sub)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostButton(tr("Exportar backup", "Export backup")) { exportTo.launch("rizetune-backup.json") }
                    GhostButton(tr("Restaurar", "Restore")) { importFrom.launch(arrayOf("application/json", "*/*")) }
                }
                GhostButton(tr("Apagar dados do app", "Delete app data"), color = Rize.Error) { confirmWipe = true }
            }
        }
        item {
            Card {
                CardTitle(tr("Sobre", "About"))
                LedgerLine(tr("Versão", "Version"), "RizeTune ${com.rizetune.app.BuildConfig.VERSION_NAME}")
                GhostButton(tr("Verificar atualização", "Check for updates")) { scope.launch { if (Updater.check() == null) app.store.toast.tryEmit(tr("Você já está na versão mais nova", "You already have the latest version")) } }
                LedgerLine(tr("Dispositivo", "Device"), app.session.deviceName)
                GhostButton(tr("Ver tutorial", "See the tutorial")) { Tutorial.replay() }
            }
        }
    }
    if (confirmWipe) AlertDialog(onDismissRequest = { confirmWipe = false }, containerColor = Rize.Elevated,
        title = { Text(tr("Apagar tudo?", "Delete everything?"), style = Type.h2) },
        text = { Text(tr("Curtidas, notas, playlists e histórico deste app serão apagados, e a conta do Google sai do app. Seus arquivos de música NÃO são apagados. Não dá para desfazer.", "This app's liked songs, ratings, playlists and history will be deleted, and your Google account is signed out. Your music files are NOT deleted. This can't be undone."), style = Type.sub) },
        confirmButton = { TextButton({
            confirmWipe = false
            scope.launch {
                runCatching { app.api.wipe() }
                    .onSuccess { app.rescan(); app.store.toast.tryEmit(tr("Dados apagados", "Data deleted")) }.onFailure { app.store.toast.tryEmit(tr("Falhou: ${it.message}", "Failed: ${it.message}")) }
            }
        }) { Text(tr("Apagar", "Delete"), color = Rize.Error) } },
        dismissButton = { TextButton({ confirmWipe = false }) { Text(tr("Cancelar", "Cancel"), color = Rize.TextSecondary) } })
    mismatch?.let { (json, e) ->
        AlertDialog(onDismissRequest = { mismatch = null }, containerColor = Rize.Elevated,
            title = { Text(tr("Restaurar mesmo assim?", "Restore anyway?"), style = Type.h2) },
            text = { Text(tr("Só ${e.kept} de ${e.total} músicas do backup foram encontradas neste aparelho. Confira se a biblioteca terminou de carregar. ", "Only ${e.kept} of ${e.total} songs in the backup were found on this device. Check that the library has finished loading. ") +
                tr("Restaurando agora, o que não foi encontrado fica de fora. Os dados atuais são guardados numa cópia antes.", "If you restore now, whatever was not found is left out. A copy of the current data is kept first."), style = Type.sub) },
            confirmButton = { TextButton({ mismatch = null; restore(json, force = true) }) { Text(tr("Restaurar mesmo assim", "Restore anyway"), color = Rize.Error) } },
            dismissButton = { TextButton({ mismatch = null }) { Text(tr("Cancelar", "Cancel"), color = Rize.TextSecondary) } })
    }
}

package com.rizetune.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.data.DeviceMusic
import com.rizetune.app.data.Track
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch

/** Songs already on this phone: play them right here (nothing uploaded), or send them to the server. */
@Composable
fun DeviceMusicTab() {
    val app = App.instance
    val ctx = LocalContext.current
    val ui by app.hub.ui.collectAsState()
    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    var granted by remember { mutableStateOf(ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    var tracks by remember { mutableStateOf<List<Track>?>(null) }
    var uploading by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(granted) { if (granted) tracks = runCatching { DeviceMusic.list(ctx) }.getOrDefault(emptyList()) }

    if (!granted) {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            EmptyNote(tr("Toque as músicas que já estão no seu celular — sem enviar nada para o servidor.", "Play the songs already on your phone, without sending anything to the server."))
            AccentButton(tr("Permitir acesso", "Allow access")) { ask.launch(perm) }
        }
        return
    }
    val list = tracks ?: run { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { Countdown() }; return }
    LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) {
        item {
            Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (list.isNotEmpty()) AccentButton(tr("Tocar tudo", "Play all")) { app.hub.playContext(list, 0, both("No aparelho", "On this device")) }
                if (list.isNotEmpty()) GhostButton(uploading?.let { tr("Enviando ${it.first}/${it.second}", "Uploading ${it.first}/${it.second}") } ?: tr("Enviar todas", "Upload all"), color = Rize.Ok) {
                    if (uploading != null) return@GhostButton
                    app.scope.launch {
                        var ok = 0; var dup = 0; var fail = 0
                        list.forEachIndexed { i, t ->
                            uploading = (i + 1) to list.size
                            runCatching { DeviceMusic.upload(ctx, app.api, t) }
                                .onSuccess { if (it.has("error")) fail++ else if (it.optBoolean("existing")) dup++ else ok++ }.onFailure { fail++ }
                        }
                        uploading = null
                        app.store.toast.tryEmit(tr("${plural(ok, "enviada", "enviadas")} · $dup já no acervo${if (fail > 0) " · ${if (fail == 1) "1 falhou" else "$fail falharam"}" else ""}", "$ok uploaded · $dup already in the library${if (fail > 0) " · $fail failed" else ""}"))
                        app.store.libraryVersion.value++
                    }
                }
            }
            LiveMark(tr("${plural(list.size, "música", "músicas")} no aparelho · tocam sem internet", "${plural(list.size, "song", "songs")} on this device · play without internet"), Modifier.padding(bottom = 8.dp), color = Rize.Ok)
        }
        if (list.isEmpty()) item { EmptyNote(tr("Nenhuma música encontrada no aparelho.", "No music found on this device.")) }
        itemsIndexed(list, key = { _, t -> t.id }) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(list, i, both("No aparelho", "On this device")) }) }
    }
}

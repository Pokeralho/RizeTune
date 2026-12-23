package com.rizetune.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rizetune.app.data.aboutLabel
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.data.Playlist
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SWATCHES = listOf("", "#E8B64C", "#E0457B", "#9B5DE5", "#3FA7D6", "#2EC4B6", "#59C36A", "#F2803A", "#E5484D", "#D9D9D9")

/** Owner-only: name, description, own cover, accent color, collaborative, delete. */
@Composable
fun PlaylistEditDialog(p: Playlist, onDone: (deleted: Boolean) -> Unit) {
    val app = App.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()
    var name by remember { mutableStateOf(p.name) }
    var about by remember { mutableStateOf(p.description?.let(::aboutLabel) ?: "") }
    var collab by remember { mutableStateOf(p.collaborative) }
    var color by remember { mutableStateOf(p.color ?: "") }
    var cover by remember { mutableStateOf(if (p.customCover) p.covers.firstOrNull() else null) }
    var coverBusy by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coverBusy = true
        scope.launch {
            runCatching {
                val mime = ctx.contentResolver.getType(uri) ?: "image/jpeg"
                val bytes = withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
                app.api.uploadPlaylistCover(p.id, bytes, mime)
            }.onSuccess { cover = it; haptic(Haptic.Success) }.onFailure { err = it.message }
            coverBusy = false
        }
    }

    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, containerColor = Rize.Surface, shape = Corner,
        modifier = Modifier.border(1.5.dp, Rize.Kakugan, Corner),
        title = { Text(tr("Excluir “${p.name}”?", "Delete “${p.name}”?"), style = Type.h2) },
        text = { Text(tr("A playlist some para todo mundo. As músicas continuam no acervo.", "The playlist disappears for everyone. The songs stay in the library."), style = Type.sub) },
        confirmButton = { AccentButton(tr("Excluir", "Delete")) { confirmDelete = false; scope.launch { runCatching { app.api.deletePlaylist(p.id) }.onSuccess { app.store.toast.tryEmit(tr("Playlist excluída", "Playlist deleted")); onDone(true) }.onFailure { err = it.message } } } },
        dismissButton = { GhostButton(tr("Cancelar", "Cancel")) { confirmDelete = false } })

    AlertDialog(onDismissRequest = { if (!busy) onDone(false) }, containerColor = Rize.Surface, shape = Corner,
        modifier = Modifier.border(1.5.dp, Rize.Text.copy(alpha = 0.6f), Corner),
        title = { Column { Kicker("Playlist"); Text(tr("Editar", "Edit"), style = Type.h2, modifier = Modifier.padding(top = 6.dp)) } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(92.dp).border(1.5.dp, Rize.Border, Corner).clickable(enabled = !coverBusy) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, contentAlignment = Alignment.Center) {
                        val shown = cover ?: p.covers.firstOrNull()
                        Cover(shown, 512, Modifier.fillMaxSize())
                        if (coverBusy) Countdown(compact = true, modifier = Modifier.background(Rize.Void).padding(4.dp))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        GhostButton(if (cover != null) tr("Trocar capa", "Change cover") else tr("Escolher capa", "Choose cover")) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                        if (cover != null) GhostButton(tr("Capa automática", "Automatic cover"), color = Rize.TextMuted) {
                            scope.launch { runCatching { app.api.removePlaylistCover(p.id) }.onSuccess { cover = null } }
                        }
                    }
                }
                OutlinedTextField(name, { name = it.take(100) }, label = { Text(tr("Nome", "Name"), style = Type.tech) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(about, { about = it.take(500) }, label = { Text(tr("Descrição", "Description"), style = Type.tech) }, maxLines = 4, modifier = Modifier.fillMaxWidth())
                Text(tr("COR", "COLOR"), style = Type.tech.copy(color = Rize.TextMuted))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (c in SWATCHES) {
                        val col = if (c.isEmpty()) Rize.Surface else Color(android.graphics.Color.parseColor(c))
                        Box(Modifier.size(34.dp).background(col)
                            .border(if (color == c) 3.dp else 1.5.dp, if (color == c) Rize.Text else Rize.Border, Corner)
                            .clickable { haptic(Haptic.Tick); color = c }, contentAlignment = Alignment.Center) {
                            if (c.isEmpty()) Text(tr("Sem", "None"), style = Type.tech.copy(fontSize = Type.small(12), color = Rize.TextMuted))
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().drawLedgerRule().padding(vertical = 8.dp)) {
                    Column(Modifier.weight(1f)) { Text(tr("Colaborativa", "Collaborative"), style = Type.title); Text(tr("Quem usa o servidor pode adicionar músicas", "Anyone on the server can add songs"), style = Type.sub) }
                    InkSwitch(collab, { collab = it })
                }
                err?.let { Text(it, style = Type.sub.copy(color = Rize.Error)) }
                GhostButton(tr("Excluir playlist", "Delete playlist"), color = Rize.Error) { confirmDelete = true }
            }
        },
        confirmButton = {
            AccentButton(if (busy) tr("Salvando…", "Saving…") else tr("Salvar", "Save")) {
                if (busy || name.isBlank()) return@AccentButton
                busy = true; err = null
                scope.launch {
                    runCatching { app.api.updatePlaylist(p.id, name.trim(), if (about == p.description?.let(::aboutLabel)) p.description else about.trim(), collab, color) }
                        .onSuccess { haptic(Haptic.Success); app.refresh(); onDone(false) }
                        .onFailure { err = it.message; busy = false }
                }
            }
        },
        dismissButton = { GhostButton(tr("Cancelar", "Cancel")) { if (!busy) onDone(false) } })
}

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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import com.rizetune.app.data.aboutLabel
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.data.Playlist
import com.rizetune.app.data.catching
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch

/** The web's playlist swatches ("" = none). */
val PL_SWATCHES = listOf("", "#E8B64C", "#E0457B", "#9B5DE5", "#3FA7D6", "#2EC4B6", "#59C36A", "#F2803A", "#E5484D", "#D9D9D9")

/** A playlist's colour as a Compose colour (null: none or unreadable). */
fun plAccent(hex: String?): Color? = hex?.takeIf { it.isNotEmpty() }?.let { runCatching { Color(it.toColorInt()) }.getOrNull() }

/** Name, description, own cover (a picture from the phone), colour, delete. [onDone]: true when the playlist was deleted. */
@Composable
fun PlaylistEditDialog(p: Playlist, onDone: (deleted: Boolean) -> Unit) {
    val app = App.instance
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()
    var name by remember { mutableStateOf(p.name) }
    var about by remember { mutableStateOf(p.description?.let(::aboutLabel) ?: "") }
    var color by remember { mutableStateOf(p.color ?: "") }
    var cover by remember { mutableStateOf(if (p.customCover) p.cover else null) }
    var coverBusy by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    // the cover is saved at once (like the server app): the picture is copied into the app's storage
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coverBusy = true; err = null
        scope.launch {
            catching { app.api.setPlaylistCover(p.id, uri); app.api.playlist(p.id).cover }
                .onSuccess { cover = it; haptic(Haptic.Success) }.onFailure { err = it.message ?: tr("erro", "error") }
            coverBusy = false
        }
    }
    fun choose() = pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, containerColor = Rize.Surface, shape = Corner,
        modifier = Modifier.border(1.5.dp, Rize.Kakugan, Corner),
        title = { Text(tr("Excluir “${p.name}”?", "Delete “${p.name}”?"), style = Type.h2) },
        text = { Text(tr("As músicas continuam no celular; só a playlist é apagada.", "The songs stay on your phone; only the playlist is deleted."), style = Type.sub) },
        confirmButton = { AccentButton(tr("Excluir", "Delete")) { confirmDelete = false; scope.launch { catching { app.api.deletePlaylist(p.id) }.onSuccess { app.store.toast.tryEmit(tr("Playlist excluída", "Playlist deleted")); onDone(true) }.onFailure { err = it.message ?: tr("erro", "error") } } } },
        dismissButton = { GhostButton(tr("Cancelar", "Cancel")) { confirmDelete = false } })

    // while a cover is being saved the dialog stays: closing it would cancel the save halfway
    AlertDialog(onDismissRequest = { if (!busy && !coverBusy) onDone(false) }, containerColor = Rize.Surface, shape = Corner,
        modifier = Modifier.border(1.5.dp, Rize.Text.copy(alpha = 0.6f), Corner),
        title = { Column { Kicker("Playlist"); Text(tr("Editar", "Edit"), style = Type.h2, modifier = Modifier.padding(top = 6.dp)) } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(92.dp).border(1.5.dp, Rize.Border, Corner).clickable(enabled = !coverBusy) { choose() }.semantics { contentDescription = tr("Capa da playlist", "Playlist cover") }, contentAlignment = Alignment.Center) {
                        val auto = if (p.customCover) null else p.cover
                        Cover(p.covers.firstOrNull(), 512, Modifier.fillMaxSize(), art = cover ?: auto)
                        if (coverBusy) Countdown(compact = true, modifier = Modifier.background(Rize.Void).padding(4.dp))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        GhostButton(if (cover != null) tr("Trocar capa", "Change cover") else tr("Escolher capa", "Choose cover")) { if (!coverBusy) choose() }
                        if (cover != null) GhostButton(tr("Capa automática", "Automatic cover"), color = Rize.TextMuted) {
                            if (!coverBusy) scope.launch { catching { app.api.removePlaylistCover(p.id) }.onSuccess { cover = null }.onFailure { err = it.message ?: tr("erro", "error") } }
                        }
                    }
                }
                OutlinedTextField(name, { name = it.take(100) }, label = { Text(tr("Nome", "Name"), style = Type.tech) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(about, { about = it.take(500) }, label = { Text(tr("Descrição", "Description"), style = Type.tech) }, maxLines = 4, modifier = Modifier.fillMaxWidth())
                Text(tr("COR", "COLOR"), style = Type.tech.copy(color = Rize.TextMuted))
                FlowRow(Modifier.semantics { contentDescription = tr("Cor da playlist", "Playlist color") }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (c in PL_SWATCHES) {
                        Box(Modifier.size(34.dp).background(plAccent(c) ?: Rize.Surface)
                            .border(if (color == c) 3.dp else 1.5.dp, if (color == c) Rize.Text else Rize.Border, Corner)
                            .clickable { haptic(Haptic.Tick); color = c }
                            .semantics { role = androidx.compose.ui.semantics.Role.RadioButton; selected = color == c; contentDescription = c.ifEmpty { tr("Sem cor", "No color") } },
                            contentAlignment = Alignment.Center) {
                            if (c.isEmpty()) Text(tr("Sem", "None"), style = Type.tech.copy(fontSize = Type.small(12), color = Rize.TextMuted))
                        }
                    }
                }
                err?.let { Text(it, style = Type.sub.copy(color = Rize.Error)) }
                GhostButton(tr("Excluir playlist", "Delete playlist"), color = Rize.Error) { if (!coverBusy) confirmDelete = true }
            }
        },
        confirmButton = {
            AccentButton(if (busy) tr("Salvando…", "Saving…") else tr("Salvar", "Save")) {
                if (busy || coverBusy || name.isBlank()) return@AccentButton
                busy = true; err = null
                scope.launch {
                    catching { app.api.updatePlaylist(p.id, name.trim(), if (about == p.description?.let(::aboutLabel)) p.description else about.trim(), color) }
                        .onSuccess { haptic(Haptic.Success); app.refresh(); onDone(false) }
                        .onFailure { err = it.message ?: tr("erro", "error"); busy = false }
                }
            }
        },
        dismissButton = { GhostButton(tr("Cancelar", "Cancel")) { if (!busy && !coverBusy) onDone(false) } })
}

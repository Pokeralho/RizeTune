package com.rizetune.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.data.FolderNode
import com.rizetune.app.data.FolderRules
import com.rizetune.app.data.folderIncluded
import com.rizetune.app.data.folderState
import com.rizetune.app.data.folderTree
import com.rizetune.app.data.toggleFolder
import com.rizetune.app.ui.theme.Ico
import com.rizetune.app.ui.theme.Rize
import com.rizetune.app.ui.theme.Type
import kotlinx.coroutines.launch

/**
 * Which folders of the phone make up the library. Shown once after the permission (nothing is hidden until the
 * user picks, apart from messenger audio and recordings) and from Ajustes → Acervo.
 */
@Composable
fun FolderPicker(first: Boolean, onClose: () -> Unit) {
    val app = App.instance
    val scope = rememberCoroutineScope()
    val data by load { app.api.folders() }
    var rules by remember { mutableStateOf<FolderRules?>(null) }
    val open = remember { mutableStateListOf<String>() }
    val (counts, saved) = data?.getOrNull() ?: (null to null)
    val r = rules ?: saved
    val tree = remember(counts) { counts?.let { folderTree(it) } ?: emptyList() }
    fun save() {
        val chosen = r ?: return onClose()
        scope.launch { app.api.folderRules = chosen; app.rescan(); app.store.toast.tryEmit(tr("Biblioteca atualizada", "Library updated")) }
        onClose()
    }
    Dialog(onDismissRequest = { if (!first) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !first, dismissOnClickOutside = false)) {
        Column(Modifier.fillMaxSize().background(Rize.Void).statusBarsPadding().navigationBarsPadding()) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Kicker(tr("Biblioteca", "Library"))
                Text(tr("De onde vêm suas músicas?", "Where does your music live?"), style = Type.h2)
                Text(
                    if (first) tr("Marque só as pastas com música. Áudios do WhatsApp, Telegram e gravações já vêm desmarcados. Dá para mudar depois em Ajustes.", "Check only the folders with music. WhatsApp and Telegram audio and recordings start unchecked. You can change this later in Settings.")
                    else tr("Só as pastas marcadas entram na biblioteca. Músicas baixadas pelo app sempre aparecem.", "Only the checked folders go into the library. Songs downloaded by the app are always shown."),
                    style = Type.sub,
                )
            }
            Box(Modifier.weight(1f)) {
                when {
                    counts == null -> Text(tr("Procurando músicas…", "Looking for music…"), style = Type.sub, modifier = Modifier.align(Alignment.Center))
                    tree.isEmpty() -> Text(tr("Nenhuma música encontrada no celular.", "No music found on this phone."), style = Type.sub, modifier = Modifier.align(Alignment.Center).padding(24.dp))
                    else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                        val rows = buildList { fun walk(n: FolderNode, depth: Int) { add(n to depth); if (n.path in open || depth == 0) n.children.forEach { walk(it, depth + 1) } }; tree.forEach { walk(it, 0) } }
                        items(rows, key = { it.first.path }) { (n, depth) ->
                            FolderRow(n, depth, if (r == null) false else folderState(n, r), expanded = depth == 0 || n.path in open,
                                onExpand = { if (n.path in open) open.remove(n.path) else open.add(n.path) },
                                onToggle = { on -> r?.let { rules = toggleFolder(it, n.path, on) } })
                        }
                    }
                }
            }
            val shown = r?.let { rr -> counts?.entries?.sumOf { (d, c) -> if (folderIncluded(d, rr)) c else 0 } } ?: 0
            Row(Modifier.fillMaxWidth().background(Rize.Elevated).padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(plural(shown, tr("música", "song"), tr("músicas", "songs")), style = Type.tech.copy(color = Rize.Ok), modifier = Modifier.weight(1f))
                if (!first) GhostButton(tr("Cancelar", "Cancel")) { onClose() }
                AccentButton(if (first) tr("Continuar", "Continue") else tr("Salvar", "Save")) { save() }
            }
        }
    }
}

@Composable
private fun FolderRow(n: FolderNode, depth: Int, state: Boolean?, expanded: Boolean, onExpand: () -> Unit, onToggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = n.children.isNotEmpty() && depth > 0) { onExpand() }
        .padding(start = (8 + 20 * depth).dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (n.children.isNotEmpty() && depth > 0) Icon(Ico.Down, null, tint = Rize.TextSecondary, modifier = Modifier.size(18.dp).rotate(if (expanded) 0f else -90f))
        }
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(n.label, style = if (depth == 0) Type.title else Type.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(plural(n.count, tr("música", "song"), tr("músicas", "songs")), style = Type.sub)
        }
        TriStateCheckbox(
            state = when (state) { true -> ToggleableState.On; false -> ToggleableState.Off; null -> ToggleableState.Indeterminate },
            onClick = { onToggle(state != true) },
            colors = CheckboxDefaults.colors(checkedColor = Rize.Accent, uncheckedColor = Rize.TextMuted, checkmarkColor = Rize.OnAccent),
        )
    }
}

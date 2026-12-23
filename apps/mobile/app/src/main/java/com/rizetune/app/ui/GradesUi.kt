package com.rizetune.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.data.Grades
import com.rizetune.app.data.Track
import com.rizetune.app.data.gradeSections
import com.rizetune.app.ui.theme.*

/** Grade badge: C..SSS (or the CCG ranks), the top two grades filled with crimson (web look.css .grade.gN). */
@Composable
fun GradeBadge(g: Int, big: Boolean = false) {
    val info = Grades.info(g, Rize.side) ?: return
    val (fg, border, bg) = when (g) {
        1 -> Triple(Rize.TextMuted, Rize.Border, Color.Transparent)
        2 -> Triple(Rize.TextSecondary, Rize.TextMuted, Color.Transparent)
        3 -> Triple(Rize.Text, Rize.Text, Color.Transparent)
        4 -> Triple(Rize.Kakugan, Rize.Kakugan, Color.Transparent)
        5 -> Triple(Rize.OnAccent, Rize.KakuganBtn, Rize.KakuganBtn)
        else -> Triple(Rize.OnAccent, Rize.Kakugan, Rize.Kakugan)
    }
    val shape = Corner
    Box(Modifier.widthIn(min = if (big) 40.dp else 26.dp).height(if (big) 30.dp else 20.dp).background(bg, shape).border(1.5.dp, border, shape)
        .padding(horizontal = if (big) 8.dp else 5.dp), contentAlignment = Alignment.Center) {
        Text(info.short, style = Type.tech.copy(color = fg, fontSize = if (big) 16.sp else 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.04.sp), maxLines = 1, softWrap = false)
    }
}

/** Faint "Nota" placeholder for a track with no grade yet. */
@Composable
fun GradeAdd() = Box(Modifier.height(20.dp).border(1.5.dp, Rize.Border, Corner).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
    Text(tr("Nota", "Rate"), style = Type.tech.copy(color = Rize.TextMuted, fontSize = Type.small(12)), maxLines = 1, softWrap = false)
}

/** "Dar nota…": the six grades, highest first, then "Tirar nota" when the track already has one. */
@Composable
fun GradePicker(t: Track, onDone: () -> Unit) {
    val app = App.instance
    val grades by app.store.grades.collectAsState()
    val cur = grades[t.id] ?: 0
    val haptic = rememberHaptic()
    AlertDialog(onDismissRequest = onDone, containerColor = Rize.Elevated, shape = Corner,
        title = { Text(tr("Nota para “${t.title}”", "Rate “${t.title}”"), style = Type.h2, maxLines = 2) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (g in Grades.ORDER) {
                    val info = Grades.info(g, Rize.side) ?: continue
                    val on = g == cur
                    Row(Modifier.fillMaxWidth().clip(Corner).background(if (on) Rize.KakuganDeep else Rize.Surface).border(1.5.dp, if (on) Rize.Kakugan else Rize.Border, Corner)
                        .clickable { haptic(Haptic.Tick); app.setGrade(t, g); onDone() }
                        .semantics { role = Role.RadioButton; selected = on }
                        .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        GradeBadge(g)
                        Text(info.name, style = Type.title, modifier = Modifier.weight(1f), maxLines = 1)
                        Text((if (on) tr("Atual", "Current") else info.hint), style = Type.tech.copy(color = if (on) Rize.Kakugan else Rize.TextMuted), maxLines = 1)
                    }
                }
            }
        },
        confirmButton = { TextButton(onDone) { Text(tr("Fechar", "Close"), color = Rize.Accent) } },
        dismissButton = { if (cur > 0) TextButton({ app.setGrade(t, null); onDone() }) { Text(tr("Tirar nota", "Remove rating"), color = Rize.TextSecondary) } })
}

/** The grade cell in a track row and in Now Playing: the badge, or "Nota" when [showEmpty]; tap opens the picker. */
@Composable
fun GradeCell(t: Track, showEmpty: Boolean, modifier: Modifier = Modifier) {
    if (t.id <= 0) return
    val grades by App.instance.store.grades.collectAsState()
    val g = grades[t.id] ?: 0
    if (g == 0 && !showEmpty) return
    var pick by remember { mutableStateOf(false) }
    val label = Grades.info(g, Rize.side)?.let { tr("Nota: ${it.name}. Trocar", "Rating: ${it.name}. Change") } ?: tr("Dar nota", "Rate this song")
    Box(modifier.heightIn(min = 34.dp).clickable { pick = true }.semantics { contentDescription = label }.padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
        if (g > 0) GradeBadge(g) else GradeAdd()
    }
    if (pick) GradePicker(t) { pick = false }
}

/** Biblioteca → Notas: one automatic list per grade, highest first, each playable in order or shuffled. */
@Composable
fun GradesTab() {
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    val grades by app.store.grades.collectAsState()
    // re-read when a track gains or loses its grade; a grade change only moves it between sections
    val r by load(grades.keys) { app.api.gradedTracks() }
    Loading(r)
    val list = r?.getOrNull() ?: return
    val sections = remember(list, grades) {
        gradeSections(list.filter { it.first.id in grades }) { grades[it.first.id] ?: it.second }.map { (g, l) -> g to l.map { it.first } }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) {
        val total = sections.sumOf { it.second.size }
        if (total == 0) { item { EmptyState(tr("Nenhuma nota ainda.\nUse ⋯ → Dar nota em qualquer faixa, ou o botão Nota no player.", "No ratings yet.\nUse ⋯ → Rate on any song, or the Rate button in the player.")) }; return@LazyColumn }
        item { Text(tr("${plural(total, "faixa", "faixas")} com nota", "${plural(total, "rated song", "rated songs")}"), style = Type.tech, modifier = Modifier.padding(bottom = 4.dp)) }
        for ((g, tracks) in sections) {
            val info = Grades.info(g, Rize.side) ?: continue
            val source = both("Notas • ${info.title.pt}", "Ratings • ${info.title.en}")
            item(key = "h$g") {
                Column(Modifier.padding(top = 22.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        GradeBadge(g, big = true)
                        Column(Modifier.weight(1f)) {
                            Text(info.name, style = Type.h2, maxLines = 1)
                            Text(tr("${info.hint} · ${plural(tracks.size, "faixa", "faixas")}", "${info.hint} · ${plural(tracks.size, "song", "songs")}"), style = Type.sub, maxLines = 1)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        AccentButton(tr("Tocar", "Play")) { app.hub.playContext(tracks, 0, source) }
                        GhostButton(tr("Aleatório", "Shuffle")) { app.hub.setShuffle(com.rizetune.app.playback.Shuffle.REAL); app.hub.playContext(tracks, -1, source) }
                    }
                }
            }
            itemsIndexed(tracks, key = { _, t -> "g$g-${t.id}" }) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(tracks, i, source) }) }
        }
    }
}

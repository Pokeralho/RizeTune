package com.rizetune.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rizetune.app.Phrase
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.data.MAX_GRADE
import com.rizetune.app.data.Track
import com.rizetune.app.playback.Shuffle
import com.rizetune.app.ui.theme.*

/**
 * Per-song grades: one scale (1..6) shown in two vocabularies, as on the web — Ghoul / Humano use the CCG threat
 * ratings (C … SSS); the CCG theme uses the investigators' ranks (Rank 3 … Classe Especial).
 */
object GradeScale {
    class Info(private val badge: Phrase, val title: Phrase, private val says: Phrase) {
        val short get() = badge.text
        val name get() = title.text
        val hint get() = says.text
    }
    private val GHOUL = listOf(
        Info(both("C"), both("Nota C", "Rank C"), both("Passável", "Decent")),
        Info(both("B"), both("Nota B", "Rank B"), both("Boa", "Good")),
        Info(both("A"), both("Nota A", "Rank A"), both("Ótima", "Great")),
        Info(both("S"), both("Nota S", "Rank S"), both("Excelente", "Excellent")),
        Info(both("SS"), both("Nota SS", "Rank SS"), both("Obra-prima", "Masterpiece")),
        Info(both("SSS"), both("Nota SSS", "Rank SSS"), both("Lendária", "Legendary")))
    private val CCG = listOf(
        Info(both("R3"), both("Rank 3"), both("Passável", "Decent")),
        Info(both("R2"), both("Rank 2"), both("Boa", "Good")),
        Info(both("R1"), both("Rank 1"), both("Ótima", "Great")),
        Info(both("1ª", "FC"), both("Primeira Classe", "First Class"), both("Excelente", "Excellent")),
        Info(both("EA", "ASC"), both("Especial Associado", "Associate Special Class"), both("Obra-prima", "Masterpiece")),
        Info(both("ESP", "SC"), both("Classe Especial", "Special Class"), both("Lendária", "Legendary")))
    fun info(g: Int): Info = (if (Rize.side == "ccg") CCG else GHOUL)[(g - 1).coerceIn(0, MAX_GRADE - 1)]
    fun short(g: Int) = info(g).short
    fun name(g: Int) = info(g).name
}

/** The grade mark: louder as it climbs (muted outline → ink → crimson outline → solid crimson). [big]: section headers, picker. */
@Composable
fun GradeBadge(g: Int, modifier: Modifier = Modifier, big: Boolean = false) {
    val (fg, line, fill) = when (g) {
        1 -> Triple(Rize.TextMuted, Rize.Border, Color.Transparent)
        2 -> Triple(Rize.TextSecondary, Rize.TextMuted, Color.Transparent)
        3 -> Triple(Rize.Text, Rize.Text, Color.Transparent)
        4 -> Triple(Rize.Kakugan, Rize.Kakugan, Color.Transparent)
        5 -> Triple(Rize.OnAccent, Rize.KakuganBtn, Rize.KakuganBtn)
        else -> Triple(Rize.OnAccent, Rize.Kakugan, Rize.Kakugan)
    }
    val shape = Corner
    val ink = Rize.Text
    Box(modifier.clip(shape).background(fill).border(1.5.dp, line, shape)
        .drawWithContent { drawContent(); if (g >= MAX_GRADE) drawRect(ink.copy(alpha = 0.35f), Offset(0f, size.height - 3.dp.toPx()), Size(size.width, 3.dp.toPx())) }
        .defaultMinSize(if (big) 40.dp else 26.dp, if (big) 30.dp else 20.dp)
        .padding(horizontal = if (big) 8.dp else 5.dp), contentAlignment = Alignment.Center) {
        Text(GradeScale.short(g), style = Type.tech.copy(color = fg, fontSize = if (big) 16.sp else 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.06.sp), maxLines = 1, softWrap = false)
    }
}

/** Now Playing's grade control: the badge, or a faint "Nota" until the song is graded. */
@Composable
fun GradeButton(t: Track) {
    val app = App.instance
    val grades by app.store.grades.collectAsState()
    val haptic = rememberHaptic()
    var open by remember(t.id) { mutableStateOf(false) }
    val g = grades[t.id]
    Box(Modifier.size(40.dp).clickable { haptic(Haptic.Light); open = true }, contentAlignment = Alignment.Center) {
        if (g != null) GradeBadge(g)
        else Text(tr("Nota", "Rate"), style = Type.tech.copy(color = Rize.TextSecondary, fontSize = Type.small(12)),
            modifier = Modifier.border(1.5.dp, Rize.Border, Corner).padding(horizontal = 4.dp, vertical = 2.dp), maxLines = 1, softWrap = false)
    }
    if (open) GradePicker(t) { open = false }
}

/** Highest first; a tap grades and closes. "Tirar nota" only when the song has one. */
@Composable
fun GradePicker(t: Track, onDone: () -> Unit) {
    val app = App.instance
    val grades by app.store.grades.collectAsState()
    val haptic = rememberHaptic()
    val cur = grades[t.id]
    AlertDialog(onDismissRequest = onDone, containerColor = Rize.Elevated,
        title = { Text(tr("Nota de “${t.title}”", "Rate “${t.title}”"), style = Type.h2, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (g in MAX_GRADE downTo 1) {
                        val on = g == cur
                        Column(Modifier.width(76.dp).clip(Corner).background(if (on) Rize.KakuganDeep else Color.Transparent).border(1.5.dp, if (on) Rize.Kakugan else Rize.Border, Corner)
                            .clickable { haptic(Haptic.Tick); app.setGrade(t, g); onDone() }.padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            GradeBadge(g, big = true)
                            Text(if (on) tr("Atual", "Current") else GradeScale.info(g).hint, style = Type.tech.copy(color = if (on) Rize.Text else Rize.TextMuted, fontSize = Type.small(12)),
                                maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                        }
                    }
                }
                cur?.let { Text("${GradeScale.name(it)} · ${GradeScale.info(it).hint}", style = Type.sub) }
            }
        },
        confirmButton = { TextButton(onDone) { Text(tr("Fechar", "Close"), color = Rize.Accent) } },
        dismissButton = if (cur == null) null else ({ TextButton({ app.setGrade(t, null); onDone() }) { Text(tr("Tirar nota", "Remove rating"), color = Rize.TextSecondary) } }))
}

/** Biblioteca → Notas: one automatic playlist per grade, highest first. */
@Composable
fun GradesTab() {
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    val grades by app.store.grades.collectAsState()
    val r by load(grades) { app.api.gradeTracks() }   // re-read when a grade changes anywhere
    Loading(r)
    val all = r?.getOrNull() ?: return
    val levels = all.map { it.second }.distinct().sortedDescending()
    LazyColumn(contentPadding = PaddingValues(bottom = BottomSpace)) {
        if (all.isEmpty()) { item { EmptyState(tr("Nenhuma nota ainda. Use “Dar nota…” no menu de uma faixa, ou Nota no Now Playing.", "No ratings yet. Use “Rate…” in a song's menu, or Rate in Now Playing.")) }; return@LazyColumn }
        item {
            val best = all.filter { it.second >= minOf(MAX_GRADE, levels.first()) - 1 }.map { it.first }
            Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                AccentButton(tr("Tocar as melhores", "Play the best")) { app.hub.playContext(best, 0, both("Notas • as melhores", "Ratings • the best")) }
                Text(tr("${plural(all.size, "faixa", "faixas")} com nota", "${plural(all.size, "rated song", "rated songs")}"), style = Type.tech)
            }
        }
        for (g in levels) {
            val list = all.filter { it.second == g }.map { it.first }
            val ctx = GradeScale.info(g).title
            item(key = "h$g") {
                Column(Modifier.padding(top = 24.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GradeBadge(g, big = true)
                        Column {
                            Text(GradeScale.name(g), style = Type.h2, maxLines = 1)
                            Text(GradeScale.info(g).hint, style = Type.tech.copy(color = Rize.TextMuted))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GhostButton(tr("Tocar ${list.size}", "Play ${list.size}")) { app.hub.playContext(list, 0, ctx) }
                        GhostButton(tr("Aleatório", "Shuffle")) { app.hub.playContext(list, -1, ctx, shuffle = Shuffle.REAL) }
                    }
                }
            }
            items(list.size, key = { "g$g-${list[it].id}" }) { i -> TrackRow(list[i], i, ui.track?.id == list[i].id, { app.hub.playContext(list, i, ctx) }) }
        }
    }
}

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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    class Info(val short: String, val name: String, val hint: String)
    private val GHOUL = listOf(
        Info("C", "Nota C", "Passável"), Info("B", "Nota B", "Boa"), Info("A", "Nota A", "Ótima"),
        Info("S", "Nota S", "Excelente"), Info("SS", "Nota SS", "Obra-prima"), Info("SSS", "Nota SSS", "Lendária"))
    private val CCG = listOf(
        Info("R3", "Rank 3", "Passável"), Info("R2", "Rank 2", "Boa"), Info("R1", "Rank 1", "Ótima"),
        Info("1ª", "Primeira Classe", "Excelente"), Info("EA", "Especial Associado", "Obra-prima"), Info("ESP", "Classe Especial", "Lendária"))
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
    val shape = if (big) Notch else RectangleShape
    val ink = Rize.Text
    Box(modifier.clip(shape).background(fill).border(1.5.dp, line, shape)
        .drawWithContent { drawContent(); if (g >= MAX_GRADE) drawRect(ink.copy(alpha = 0.35f), Offset(0f, size.height - 3.dp.toPx()), Size(size.width, 3.dp.toPx())) }
        .defaultMinSize(if (big) 40.dp else 26.dp, if (big) 30.dp else 20.dp)
        .padding(horizontal = if (big) 8.dp else 5.dp), contentAlignment = Alignment.Center) {
        Text(GradeScale.short(g), style = Type.tech.copy(color = fg, fontSize = if (big) 16.sp else 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.06.sp), maxLines = 1, softWrap = false)
    }
}

/** Now Playing's grade control: the badge, or a faint "NOTA" until the song is graded. */
@Composable
fun GradeButton(t: Track) {
    val app = App.instance
    val grades by app.store.grades.collectAsState()
    val haptic = rememberHaptic()
    var open by remember(t.id) { mutableStateOf(false) }
    val g = grades[t.id]
    Box(Modifier.size(40.dp).clickable { haptic(Haptic.Light); open = true }, contentAlignment = Alignment.Center) {
        if (g != null) GradeBadge(g)
        else Text("NOTA", style = Type.tech.copy(color = Rize.TextSecondary, fontSize = 10.sp),
            modifier = Modifier.border(1.5.dp, Rize.Border).padding(horizontal = 4.dp, vertical = 2.dp), maxLines = 1, softWrap = false)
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
        title = { Text("Nota de “${t.title}”", style = Type.h2, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (g in MAX_GRADE downTo 1) {
                        val on = g == cur
                        Column(Modifier.width(76.dp).background(if (on) Rize.KakuganDeep else Color.Transparent).border(1.5.dp, if (on) Rize.Kakugan else Rize.Border)
                            .clickable { haptic(Haptic.Tick); app.setGrade(t, g); onDone() }.padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            GradeBadge(g, big = true)
                            Text(if (on) "ATUAL" else GradeScale.info(g).hint.uppercase(), style = Type.tech.copy(color = if (on) Rize.Text else Rize.TextMuted, fontSize = 9.sp),
                                maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                        }
                    }
                }
                cur?.let { Text("${GradeScale.name(it)} · ${GradeScale.info(it).hint}", style = Type.sub) }
            }
        },
        confirmButton = { TextButton(onDone) { Text("Fechar", color = Rize.Accent) } },
        dismissButton = if (cur == null) null else ({ TextButton({ app.setGrade(t, null); onDone() }) { Text("Tirar nota", color = Rize.TextSecondary) } }))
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
        if (all.isEmpty()) { item { EmptyState("Nenhuma nota ainda. Use “Dar nota…” no menu de uma faixa, ou Nota no Now Playing.") }; return@LazyColumn }
        item {
            val best = all.filter { it.second >= minOf(MAX_GRADE, levels.first()) - 1 }.map { it.first }
            Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                AccentButton("Tocar as melhores") { app.hub.playContext(best, 0, "NOTAS • AS MELHORES") }
                Text("${plural(all.size, "faixa", "faixas")} com nota".uppercase(), style = Type.tech)
            }
        }
        for (g in levels) {
            val list = all.filter { it.second == g }.map { it.first }
            val ctx = GradeScale.name(g).uppercase()
            item(key = "h$g") {
                Column(Modifier.padding(top = 24.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GradeBadge(g, big = true)
                        Column {
                            Text(GradeScale.name(g).uppercase(), style = Type.h2, maxLines = 1)
                            Text(GradeScale.info(g).hint.uppercase(), style = Type.tech.copy(color = Rize.TextMuted))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GhostButton("Tocar ${list.size}") { app.hub.playContext(list, 0, ctx) }
                        GhostButton("Aleatório") { app.hub.playContext(list, -1, ctx, shuffle = Shuffle.REAL) }
                    }
                }
            }
            items(list.size, key = { "g$g-${list[it].id}" }) { i -> TrackRow(list[i], i, ui.track?.id == list[i].id, { app.hub.playContext(list, i, ctx) }) }
        }
    }
}

package com.rizetune.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rizetune.app.App
import com.rizetune.app.Lang
import com.rizetune.app.tr
import com.rizetune.app.ui.theme.*
import kotlin.math.abs

// When a lyric line lights up: the player's clock plus the user's own correction (the web's js/lyric-time.js). One is for
// every song (headphones that play late), one for a song (lyrics timed for another edit); they add up. Above 0 = earlier.

/** The corrections: [all] for every song, [by] per song id, oldest first (ms). */
data class LyricTimes(val all: Long = 0, val by: List<Pair<Int, Long>> = emptyList()) {
    fun own(id: Int?) = by.firstOrNull { it.first == id }?.second ?: 0L
    fun shift(id: Int?) = all + own(id)
    /** With a new correction for one song, or for every song ([id] null). The latest [CAP] songs are kept. */
    fun with(id: Int?, ms: Long): LyricTimes {
        val v = ms.coerceIn(-MAX, MAX)
        return if (id == null) copy(all = v) else copy(by = (by.filter { it.first != id } + if (v != 0L) listOf(id to v) else emptyList()).takeLast(CAP))
    }
    /** The line that starts at [line] is the one being sung now, with the lyrics' clock at [now]. */
    fun tap(id: Int?, line: Long, now: Long) = if (id == null) this else with(id, Math.floorDiv(own(id) + line - now + 25, 50L) * 50)
    fun write() = "$all;" + by.joinToString(",") { "${it.first}:${it.second}" }
    companion object {
        const val STEP = 250L; const val MAX = 300_000L; const val CAP = 500
        /** Anything broken reads as no correction. */
        fun read(s: String?): LyricTimes {
            val (a, b) = (s ?: "").split(';', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            fun ms(x: String?) = x?.toLongOrNull()?.coerceIn(-MAX, MAX) ?: 0L
            return LyricTimes(ms(a), b.split(',').mapNotNull { e -> val p = e.split(':'); p[0].toIntOrNull()?.let { it to ms(p.getOrNull(1)) } }.filter { it.second != 0L })
        }
    }
}

object LyricTime {
    private val prefs get() = App.instance.getSharedPreferences("settings", 0)
    var times by mutableStateOf(runCatching { LyricTimes.read(prefs.getString("rt_lyric_time", null)) }.getOrDefault(LyricTimes())); private set
    /** The next line tapped is the one playing now, instead of a place to go to. */
    var tapping by mutableStateOf(false)
    private fun keep(t: LyricTimes) { times = t; prefs.edit().putString("rt_lyric_time", t.write()).apply() }
    fun set(id: Int?, ms: Long) = keep(times.with(id, ms))
    fun tap(id: Int?, line: Long, now: Long) { tapping = false; keep(times.tap(id, line, now)) }
}

/** "+0,5 s", "0 s", "−1,25 s". */
fun showTime(ms: Long, comma: Boolean) = (if (ms > 0) "+" else if (ms < 0) "−" else "") +
    java.math.BigDecimal(abs(ms)).movePointLeft(3).stripTrailingZeros().toPlainString().replace('.', if (comma) ',' else '.') + " s"

/** Over the lyrics: the correction in use; a tap opens later / earlier, for this song or for all of them. */
@Composable
fun LyricTimeChip(id: Int?) {
    val haptic = rememberHaptic()
    var open by remember { mutableStateOf(false) }
    var every by remember { mutableStateOf(false) }
    DisposableEffect(id) { onDispose { LyricTime.tapping = false } }
    val t = LyricTime.times; val comma = Lang.code != "en"
    fun step(by: Long) { haptic(Haptic.Tick); val k = if (every) null else id ?: return; LyricTime.set(k, (if (every) t.all else t.own(id)) + by) }
    Column(horizontalAlignment = Alignment.End) {
        val says = tr("Tempo da letra", "Lyrics timing")
        Text(showTime(t.shift(id), comma), style = Type.title.copy(color = if (open) Rize.OnAccent else Rize.Text),
            modifier = Modifier.clip(Corner).background(if (open) Rize.Accent else Rize.Text.copy(alpha = 0.1f)).clickable { haptic(Haptic.Light); open = !open }
                .semantics { contentDescription = "$says: ${showTime(t.shift(id), comma)}" }.padding(horizontal = 12.dp, vertical = 6.dp))
        if (LyricTime.tapping) Text(tr("Toque no verso que está tocando agora", "Tap the line playing now"), style = Type.sub.copy(color = Rize.Text), textAlign = TextAlign.End,
            modifier = Modifier.padding(top = 8.dp).widthIn(max = 220.dp).clip(Corner).background(Rize.Elevated.copy(alpha = 0.95f)).clickable { LyricTime.tapping = false }.padding(horizontal = 12.dp, vertical = 8.dp))
        AnimatedVisibility(open, enter = fadeIn(tween(160)) + scaleIn(tween(200), initialScale = 0.96f, transformOrigin = TransformOrigin(1f, 0f)),
            exit = fadeOut(tween(110)) + scaleOut(tween(110), targetScale = 0.96f, transformOrigin = TransformOrigin(1f, 0f))) {
            Column(Modifier.padding(top = 8.dp).clip(Corner).background(Rize.Elevated.copy(alpha = 0.95f)).border(1.dp, Rize.Border, Corner).padding(10.dp).width(IntrinsicSize.Max),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(says, style = Type.sub)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MChip(tr("Atrasar", "Later"), false) { step(-LyricTimes.STEP) }
                    Text(showTime(if (every) t.all else t.own(id), comma), style = Type.title.copy(color = Rize.Text), textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 84.dp).weight(1f))
                    MChip(tr("Adiantar", "Earlier"), false) { step(LyricTimes.STEP) }
                }
                MChip(tr("Marcar o verso que está tocando", "Mark the line playing now"), false) { haptic(Haptic.Tick); open = false; LyricTime.tapping = true }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MChip(tr("Nesta música", "This song"), !every) { every = false }
                    MChip(tr("Em todas", "All songs"), every) { every = true }
                }
            }
        }
    }
}

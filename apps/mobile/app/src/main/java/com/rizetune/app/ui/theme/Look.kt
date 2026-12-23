package com.rizetune.app.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rizetune.app.tr
import com.rizetune.app.App

/** Ajustes → Aparência: style, text size, list density, reduced motion (the web's look.js, same keys and values). */
object Look {
    // built when read: the names follow the language
    val TEXT get() = listOf("s" to tr("Menor", "Smaller"), "" to "Normal", "l" to tr("Maior", "Larger"), "xl" to tr("Enorme", "Huge"))
    val DENSITY get() = listOf("compact" to tr("Compacta", "Compact"), "" to "Normal", "roomy" to tr("Espaçosa", "Roomy"))
    private val prefs get() = App.instance.getSharedPreferences("settings", 0)
    private fun read(key: String, allowed: List<Pair<String, String>>) =
        runCatching { prefs.getString(key, "")!!.takeIf { v -> allowed.any { it.first == v } } ?: "" }.getOrDefault("")

    /** Ajustes → Estilo: a [Skin] key, "" = Original. */
    var skin by mutableStateOf(runCatching { prefs.getString("rt_skin", "")!!.takeIf { v -> SKINS.any { it.key == v } } ?: "" }.getOrDefault("")); private set
    val spec get() = skinOf(skin)
    fun pickSkin(v: String) { skin = skinOf(v).key; prefs.edit().putString("rt_skin", skin).apply() }
    /** False until the user has gone through the style chooser once on this phone. */
    var skinChosen by mutableStateOf(runCatching { prefs.getBoolean("rt_skin_ok", false) }.getOrDefault(true)); private set
    fun confirmSkin() { skinChosen = true; prefs.edit().putBoolean("rt_skin_ok", true).apply() }

    var text by mutableStateOf(read("rt_text", TEXT)); private set
    var density by mutableStateOf(read("rt_density", DENSITY)); private set
    var reduceMotion by mutableStateOf(runCatching { prefs.getBoolean("rt_reduce_motion", false) }.getOrDefault(false)); private set

    fun pickText(v: String) { text = if (TEXT.any { it.first == v }) v else ""; prefs.edit().putString("rt_text", text).apply() }
    fun pickDensity(v: String) { density = if (DENSITY.any { it.first == v }) v else ""; prefs.edit().putString("rt_density", density).apply() }
    fun pickReduceMotion(on: Boolean) { reduceMotion = on; prefs.edit().putBoolean("rt_reduce_motion", on).apply() }
    fun reset() { pickText(""); pickDensity(""); pickReduceMotion(false) }

    val textScale get() = textScale(text)
    val rowPadding get() = rowPadding(density)
}

/** Font multiplier per "Tamanho do texto" key (web: --z). */
fun textScale(key: String) = when (key) { "s" -> 0.9f; "l" -> 1.12f; "xl" -> 1.25f; else -> 1f }
/** Track row vertical padding in dp per "Listas de músicas" key (web: .row padding-block). */
fun rowPadding(key: String) = when (key) { "compact" -> 4; "roomy" -> 12; else -> 8 }

package com.rizetune.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/** Language of the app: English or Brazilian Portuguese. Every text is written once in each, side by side, with [tr]. */
object Lang {
    val ALL = listOf("en" to "English", "pt-BR" to "Português (Brasil)")
    private val prefs get() = App.instance.getSharedPreferences("settings", 0)

    // Unit tests have no App: Portuguese. A phone that already chose a style used the app when it only spoke Portuguese.
    var code by mutableStateOf(runCatching {
        prefs.getString("rt_lang", null)?.takeIf { v -> ALL.any { it.first == v } } ?: firstLang(prefs.getBoolean("rt_skin_ok", false), Locale.getDefault().language)
            .also { prefs.edit().putString("rt_lang", it).apply() }
    }.getOrDefault("pt-BR")); private set
    val en get() = code == "en"
    /** For dates and numbers. */
    val locale: Locale get() = Locale.forLanguageTag(code)
    fun pick(v: String) { if (ALL.any { it.first == v }) { code = v; prefs.edit().putString("rt_lang", v).apply() } }
}

fun firstLang(usedBefore: Boolean, system: String) = if (usedBefore || system == "pt") "pt-BR" else "en"

/** The text in the current language. Read it when it is shown (in a composable, a getter or a function), never in a `val` of an object or file. */
fun tr(pt: String, en: String) = if (Lang.en) en else pt

/** A text that is kept or compared (a shelf's name, where the player took its queue from): it holds both languages, so it
 *  still matches after a change of language, and [text] is the one to show. */
data class Phrase(val pt: String, val en: String = pt) { val text get() = tr(pt, en) }
/** [tr] for a text that is kept: both("Curtidas", "Liked songs"). */
fun both(pt: String, en: String = pt) = Phrase(pt, en)

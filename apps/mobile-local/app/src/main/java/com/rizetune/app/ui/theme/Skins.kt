@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package com.rizetune.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rizetune.app.Phrase
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.R
import kotlin.math.abs
import kotlin.math.pow

// The four styles (docs/DESIGN.md §10, web: skins.css). A style is its palette, its type and its corners; the parts of
// the layout that make it what it is live in ui/Skins.kt.

private fun cut(res: Int, weight: Int) = Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
private fun cut(res: Int, weight: Int, width: Float) =
    Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)))

/** Kakugan's posters. */
val SofiaCondensed = FontFamily(cut(R.font.sofia_sans_extra_condensed, 800), cut(R.font.sofia_sans_extra_condensed, 900))
/** Sintonia's dial, titles and labels. */
val BarlowCondensed = FontFamily(Font(R.font.barlow_condensed_semibold, FontWeight.SemiBold), Font(R.font.barlow_condensed_bold, FontWeight.Bold))
/** Capa's text. */
val Archivo = FontFamily(cut(R.font.archivo, 400), cut(R.font.archivo, 500), cut(R.font.archivo, 600), cut(R.font.archivo, 700))
/** Capa's titles: the wide cut. */
val ArchivoWide = FontFamily(cut(R.font.archivo, 800, 112f), cut(R.font.archivo, 900, 112f))

/** One style. [scale]: titles are set this much larger than the Original's, so a condensed face fills the same width. */
class Skin(
    val key: String, val name: String, private val says: Phrase,
    val display: FontFamily, val heavy: FontWeight, val scale: Float, val leading: Float, val tracking: Float,
    val label: FontFamily, val labelWeight: FontWeight, val labelScale: Float,
    val text: FontFamily, radius: Dp, largeRadius: Dp,
) {
    val about get() = says.text
    /** Covers, buttons, rows. */
    val corner = RoundedCornerShape(radius)
    /** Cards, sheets, dialogs. */
    val cornerLg = RoundedCornerShape(largeRadius)
}

val SKINS = listOf(
    Skin("", "Original", both("Tinta e carmesim, com tudo à mão", "Ink and crimson, everything at hand"), Rajdhani, FontWeight.Bold, 1f, 0.95f, -0.015f, Rajdhani, FontWeight.SemiBold, 1f, Inter, 6.dp, 12.dp),
    Skin("kakugan", "Kakugan", both("O título da música em tamanho de cartaz", "The song title, poster-sized"), SofiaCondensed, FontWeight.Black, 1.5f, 0.84f, -0.012f, Inter, FontWeight.Medium, 0.94f, Inter, 0.dp, 0.dp),
    Skin("sintonia", "Sintonia", both("Um rádio com mostrador de estilos", "A radio with a dial of styles"), BarlowCondensed, FontWeight.Bold, 1.1f, 0.95f, -0.005f, BarlowCondensed, FontWeight.SemiBold, 1.14f, Inter, 8.dp, 14.dp),
    Skin("capa", "Capa", both("Claro ou escuro, na cor da capa que toca", "Light or dark, in the color of the cover playing"), ArchivoWide, FontWeight.Black, 0.76f, 1f, -0.025f, Archivo, FontWeight.Medium, 0.95f, Archivo, 0.dp, 0.dp),
)
fun skinOf(key: String) = SKINS.firstOrNull { it.key == key } ?: SKINS[0]

// ---------------------------------------------------------------- Sintonia: a radio's lit glass on dark green
val SINTONIA = Side(Color(0xFF0A2624), Color(0xFF103532), Color(0xFF17443F), Color(0xFFD3ECD6), Color(0xFFA6C9B8), Color(0xFF8FB5A6),
    Color(0x24D3ECD6), Color(0xFFFF8A55), Color(0xFF6B2C10), Color(0xFFA9CF9A), Color(0xFFE9C46A), Color(0xFFFF6A2B), Color(0xFF1C0A02))
/** The dock: one step up from the page. */
val SINTONIA_DOCK = Side(Color(0xFF103532), Color(0xFF17443F), Color(0xFF1F524C), Color(0xFFD3ECD6), Color(0xFFA6C9B8), Color(0xFF97BCAD),
    Color(0x24D3ECD6), Color(0xFFFF8A55), Color(0xFF6B2C10), Color(0xFFA9CF9A), Color(0xFFE9C46A), Color(0xFFFF6A2B), Color(0xFF1C0A02))

// ---------------------------------------------------------------- Capa: white, and the colour of the cover that plays
private val PAPER = Color(0xFFFFFFFF)
private val PRINT = Color(0xFF0D0D0F)
/** The visualizer draws on black, whatever the cover. */
val CAPA_NIGHT = Side(PRINT, Color(0xFF1B1B1E), Color(0xFF27272B), PAPER, Color(0xFFC9C9CF), Color(0xFFA2A2AA), Color(0x2EFFFFFF), PAPER, Color(0xFF27272B), PAPER, PAPER, PAPER, PRINT)

/** A cover's colour ready to use: [bg] is the surface of the player, [on] the text over it, [ink] the same hue dark
 *  enough for text and buttons on white. For the dark page: [dim] is the player's surface under white text, [lit] the hue,
 *  light enough for text on black and under dark text. Every pair keeps 4.5:1. */
class CoverPaint(val bg: Color, val on: Color, val ink: Color, val dim: Color, val lit: Color) {
    val page = Side(PAPER, Color(0xFFF3F3F5), Color(0xFFE9E9EC), PRINT, Color(0xFF44444A), Color(0xFF5F5F67), Color(0x1F0D0D0F),
        ink, ink.copy(alpha = 0.14f).compositeOver(PAPER), Color(0xFF1D6B33), Color(0xFF8A5A00), ink, PAPER)
    /** The dock and Now Playing: one colour, no second hue. */
    val mask = oneColour(bg, on)
    /** The dark page, and the player on it: the cover's colour turned down. */
    val night = Side(PRINT, Color(0xFF17171A), Color(0xFF222226), Color(0xFFF4F4F6), Color(0xFFC9C9CF), Color(0xFFA2A2AA), Color(0x24F4F4F6),
        lit, lit.copy(alpha = 0.24f).compositeOver(PRINT), Color(0xFF7FD18B), Color(0xFFE0A43A), lit, PRINT)
    val nightMask = oneColour(dim, PAPER)
}
private fun oneColour(bg: Color, on: Color): Side {
    val raised = on.copy(alpha = 0.14f).compositeOver(bg)
    return Side(bg, on.copy(alpha = 0.08f).compositeOver(bg), raised, on, on, on, on.copy(alpha = 0.2f), on, raised, on, on, on, bg)
}
val NO_COVER = CoverPaint(Color(0xFF0428B8), PAPER, Color(0xFF0428B8), Color(0xFF031C80), Color(0xFF8FA3FF))

private fun channel(c: Float) = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
private fun luminance(c: Color) = 0.2126f * channel(c.red) + 0.7152f * channel(c.green) + 0.0722f * channel(c.blue)
/** WCAG contrast ratio of two opaque colours. */
fun contrast(a: Color, b: Color): Float { val x = luminance(a); val y = luminance(b); return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f) }

private fun hsl(h: Float, s: Float, l: Float): Color {
    val c = (1 - abs(2 * l - 1)) * s; val p = (h % 1f + 1f) % 1f * 6; val x = c * (1 - abs(p % 2 - 1)); val m = l - c / 2
    val (r, g, b) = when (p.toInt()) { 0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x); 3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x) }
    fun at(v: Float) = (v + m).coerceIn(0f, 1f)
    return Color(at(r), at(g), at(b))
}
/** The web's coverPaint (js/play-math.js): [h], [s], [l] in 0..1. */
fun coverPaint(h: Float, s: Float, l: Float): CoverPaint {
    val sat = if (s < 0.12f) s else minOf(0.9f, s * 1.15f)
    fun at(v: Float) = hsl(h, sat, v)
    var v = l.coerceIn(0.2f, 0.62f)
    var bg = at(v)
    val on = if (contrast(bg, PAPER) >= 4.5f) PAPER else PRINT
    while (contrast(bg, on) < 4.5f) { v += 0.01f; bg = at(v) }   // the narrow band where neither works: a touch lighter
    var d = minOf(v, 0.5f)
    var ink = at(d)
    while (d > 0.05f && contrast(ink, PAPER) < 5.6f) { d -= 0.01f; ink = at(d) }
    var n = minOf(v, 0.26f)
    var dim = at(n)
    while (n > 0.05f && contrast(dim, PAPER) < 7f) { n -= 0.01f; dim = at(n) }
    var u = maxOf(v, 0.6f)
    var lit = at(u)
    while (u < 0.95f && contrast(lit, Color(0xFF222226)) < 5.6f) { u += 0.01f; lit = at(u) }
    return CoverPaint(bg, on, ink, dim, lit)
}

/** The logo's bars: 0..1 heights of [n] bars, an eye with a slit in the middle. */
fun eyeBars(n: Int) = FloatArray(n) { k ->
    val x = (k - (n - 1) / 2f) / ((n - 1) / 2f)
    maxOf(0.05f, (1 - x * x).coerceAtLeast(0f).pow(1.15f) * (if (abs(x) < 0.055f) 0.34f else 1f) * (0.72f + 0.28f * abs(kotlin.math.sin(k * 2.3f))))
}

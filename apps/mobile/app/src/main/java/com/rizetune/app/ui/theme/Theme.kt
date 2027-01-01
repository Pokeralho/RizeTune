package com.rizetune.app.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.rizetune.app.App
import com.rizetune.app.R

/** One side of the page (docs/DESIGN.md "20区 · Ink & Kakugan" §2). */
class Side(
    val page: Color, val sheet: Color, val sheet2: Color, val ink: Color, val ink2: Color, val ink3: Color,
    val rule: Color, val kakugan: Color, val kakuganDeep: Color, val ok: Color, val warn: Color,
    /** Crimson behind bone text (primary buttons, 4.5:1) and the text drawn on it. */
    val btn: Color = kakugan, val onKakugan: Color = Color(0xFFECE4D8),
) {
    /** Dark text on a light page. */
    val light get() = contrast(ink, Color.White) > contrast(ink, Color.Black)
    fun accent(k: Color, deep: Color, b: Color) = Side(page, sheet, sheet2, ink, ink2, ink3, rule, k, deep, ok, warn, b, Color(0xFFECE4D8))
}
val GHOUL = Side(Color(0xFF0B0A0A), Color(0xFF131111), Color(0xFF1C1919), Color(0xFFECE4D8), Color(0xFFA69E93), Color(0xFF8A8279),
    Color(0x24ECE4D8), Color(0xFFE0142F), Color(0xFF5C0915), Color(0xFF7FD18B), Color(0xFFE0A43A), Color(0xFFB8102A))
val HUMAN = Side(Color(0xFFEBE3D6), Color(0xFFE1D8C9), Color(0xFFD6CCBB), Color(0xFF0B0A0A), Color(0xFF4A4540), Color(0xFF615A52),
    Color(0x290B0A0A), Color(0xFFC20E27), Color(0xFFF3C9CD), Color(0xFF2F7A3B), Color(0xFF9A6512))
/** CCG: the investigators' lab. Clinical white page, steel ink, quinque-blue accent. */
val CCG = Side(Color(0xFFEEF1F4), Color(0xFFE2E7EC), Color(0xFFD4DBE2), Color(0xFF0D1117), Color(0xFF3C4652), Color(0xFF56616D),
    Color(0x240D1117), Color(0xFF1F5FC4), Color(0xFFCFDCF2), Color(0xFF24733A), Color(0xFF8F5D0C), onKakugan = Color(0xFFF4F7FA))
/** CCG's mask: the dock and Now Playing become a dark steel case instead of ink. */
val CCG_CASE = Side(Color(0xFF0C1015), Color(0xFF121820), Color(0xFF1A222C), Color(0xFFE6EBF0), Color(0xFF9AA6B2), Color(0xFF7F8B97),
    Color(0x24E6EBF0), Color(0xFF3D8BFF), Color(0xFF0F2547), Color(0xFF7FD18B), Color(0xFFE0A43A), Color(0xFF2463C7), Color(0xFFF4F7FA))

/** Ajustes → Cor de destaque (same values as packages/design-tokens): key → (ink page: accent, deep, button) / (paper page: …). */
val ACCENTS: Map<String, Pair<Triple<Color, Color, Color>, Triple<Color, Color, Color>>> = mapOf(
    "crimson" to (Triple(Color(0xFFE0142F), Color(0xFF5C0915), Color(0xFFB8102A)) to Triple(Color(0xFFC20E27), Color(0xFFF3C9CD), Color(0xFFC20E27))),
    "steel" to (Triple(Color(0xFF3D8BFF), Color(0xFF0F2547), Color(0xFF2463C7)) to Triple(Color(0xFF1F5FC4), Color(0xFFCFDCF2), Color(0xFF1F5FC4))),
    "amber" to (Triple(Color(0xFFF0A020), Color(0xFF4A2C00), Color(0xFF8A5200)) to Triple(Color(0xFFB86E00), Color(0xFFF3DCB0), Color(0xFF8A5200))),
    "violet" to (Triple(Color(0xFFA05CFF), Color(0xFF2C1450), Color(0xFF6D32C9)) to Triple(Color(0xFF7A35D6), Color(0xFFE4D6F7), Color(0xFF6D32C9))),
    "green" to (Triple(Color(0xFF2FC46B), Color(0xFF0D3A20), Color(0xFF17693A)) to Triple(Color(0xFF1F8A4C), Color(0xFFCFEEDA), Color(0xFF17693A))),
)
private fun Side.tinted(key: String, light: Boolean): Side {
    val a = ACCENTS[key] ?: return this
    val (k, d, b) = if (light) a.second else a.first
    return accent(k, d, b)
}

/** Bone: text drawn on crimson, in both sides. */
val Bone = Color(0xFFECE4D8)

/** Shared token names; the values follow the side picked in Ajustes ("Lado: Ghoul / Humano"). */
abstract class Palette {
    protected abstract val s: Side
    val light get() = s.light
    val Void get() = s.page
    val Surface get() = s.sheet
    val Elevated get() = s.sheet2
    /** Opaque: no glass, no blur in this system. */
    val Glass get() = s.sheet
    /** Panel border: ink at 22 % (drawn 1.5 dp). */
    val Border get() = s.ink.copy(alpha = 0.22f)
    /** Hairlines / row separators. */
    val Rule get() = s.rule
    val BorderFocus get() = s.kakugan
    val Text get() = s.ink
    val TextSecondary get() = s.ink2
    val TextMuted get() = s.ink3
    /** The only accent: kakugan crimson. */
    val Kakugan get() = s.kakugan
    val KakuganDeep get() = s.kakuganDeep
    val Accent get() = s.kakugan
    val AccentHi get() = s.kakugan
    val AccentLo get() = s.kakuganDeep
    /** Kept for call sites that used a second hue: there is none any more, it is the same crimson. */
    val Accent2 get() = s.kakugan
    val OnAccent get() = s.onKakugan
    /** Behind bone text: primary buttons. */
    val KakuganBtn get() = s.btn
    val Ok get() = s.ok
    val Warn get() = s.warn
    val Error get() = s.kakugan
    /** No gradients in this system: a solid crimson brush for the old gradient call sites. */
    val AccentGradient: Brush get() = SolidColor(s.kakugan)
}

object Rize : Palette() {
    private val prefs get() = App.instance.getSharedPreferences("settings", 0)
    // declared before `side`: object properties initialise in order, and `side` reads this list
    val SIDES = listOf("ghoul", "human", "ccg")
    /** Ajustes → Tema. Stored as `rt_side` ("ghoul" | "human" | "ccg"), the same names as the web. */
    var side by mutableStateOf(runCatching { prefs.getString("rt_side", "ghoul")!!.takeIf { it in SIDES } ?: "ghoul" }.getOrDefault("ghoul"))
        private set
    val human get() = side == "human"
    fun pickSide(v: String) { if (v !in SIDES) return; side = v; prefs.edit().putString("rt_side", v).apply() }
    /** Ajustes → Cor de destaque: "" = the theme's own accent. */
    var accent by mutableStateOf(runCatching { prefs.getString("rt_accent", "")!!.takeIf { it in ACCENTS } ?: "" }.getOrDefault(""))
        private set
    fun pickAccent(v: String) { accent = if (v in ACCENTS) v else ""; prefs.edit().putString("rt_accent", accent).apply() }
    /** Now Playing and the visualizer wear the mask: while one is open the whole app renders on the ink side. */
    var masked by mutableIntStateOf(0)
    /** The visualizer is open: it draws on black. */
    var blackout by mutableStateOf(false)
    /** Capa: the colour of the cover that plays (ui/Skins.kt keeps it current). */
    var cover by mutableStateOf(NO_COVER)
    /** Ghoul / Humano / CCG belong to Original and Kakugan; Sintonia and Capa have one palette each. */
    val hasSides get() = Look.skin != "sintonia" && Look.skin != "capa"
    /** A light page and nothing masked on top. */
    val isHuman get() = masked == 0 && (if (hasSides) side != "ghoul" else Look.skin == "capa" && !Look.capaDark)
    override val s: Side get() = when {
        Look.skin == "sintonia" -> SINTONIA.tinted(accent, false)
        masked == 0 && Look.capaDark -> cover.night.tinted(accent, false)
        !isHuman -> mask
        Look.skin == "capa" -> cover.page.tinted(accent, true)
        side == "ccg" -> CCG.tinted(accent, true)
        else -> HUMAN.tinted(accent, true)
    }
    /** The mask of the current theme: ink, or CCG's steel case. */
    val mask: Side get() = when (Look.skin) {
        "sintonia" -> SINTONIA_DOCK.tinted(accent, false)
        "capa" -> if (blackout) CAPA_NIGHT else if (Look.capaDark) cover.nightMask else cover.mask
        else -> (if (side == "ccg") CCG_CASE else GHOUL).tinted(accent, false)
    }
    /** Old builds let the user pick an accent colour; there is a single accent now. */
    @Suppress("UNUSED_PARAMETER") fun applyAccent(hex: String) {}
}

/** Always the mask (ink, or CCG's steel case): the dock and Now Playing never turn to paper. */
object Ink : Palette() { override val s: Side get() = Rize.mask }

// ---------------------------------------------------------------- type (bundled OFL fonts — nothing loaded at runtime)
/** The Original's titles, labels and timecodes. */
val Rajdhani = FontFamily(
    Font(R.font.rajdhani_medium, FontWeight.Medium),
    Font(R.font.rajdhani_semibold, FontWeight.SemiBold),
    Font(R.font.rajdhani_bold, FontWeight.Bold),
)
/** Body, lists, lyrics. */
val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)
/** Kanji ornaments: the system Mincho/serif (decorative only). */
val Mincho = FontFamily.Serif

object Type {
    // getters: the colours follow the side, so the styles are rebuilt on read
    private val k get() = Look.spec
    /** A title size given for the Original, set for the current style's face. */
    fun big(sp: Int) = (sp * k.scale).sp
    val display get() = TextStyle(fontFamily = k.display, letterSpacing = k.tracking.em, fontWeight = k.heavy, fontSize = big(40), lineHeight = k.leading.em, color = Rize.Text,
        platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center, androidx.compose.ui.text.style.LineHeightStyle.Trim.Both))
    val h2 get() = TextStyle(fontFamily = k.display, fontWeight = k.heavy, fontSize = big(24), lineHeight = maxOf(k.leading, 0.92f).em, letterSpacing = k.tracking.em, color = Rize.Text, platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false))
    val body get() = TextStyle(fontFamily = k.text, fontWeight = FontWeight.Normal, fontSize = 15.sp, color = Rize.Text)
    val title get() = TextStyle(fontFamily = k.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = Rize.Text)
    val sub get() = TextStyle(fontFamily = k.text, fontWeight = FontWeight.Normal, fontSize = 13.sp, color = Rize.TextSecondary)
    /** Labels, badges and timecodes: sentence case, tabular figures so the time doesn't jitter. */
    val tech get() = TextStyle(fontFamily = k.label, fontWeight = k.labelWeight, fontSize = small(14), letterSpacing = 0.01.em, fontFeatureSettings = "tnum", color = Rize.TextSecondary)
    /** A label size given for the Original, set for the current style's face. */
    fun small(sp: Int) = (sp * k.labelScale).sp
    val lyric get() = TextStyle(fontFamily = k.text, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp)
}

/** The style's corners: [Corner] for covers, buttons and rows, [CornerLg] for cards, sheets and dialogs. */
val Corner get() = Look.spec.corner
val CornerLg get() = Look.spec.cornerLg

/** Motion tokens: cut-like (docs/DESIGN.md §5). "Reduzir animações" turns every one into a cut. */
object RizeMotion {
    private fun <T> cut(s: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> = if (Look.reduceMotion) snap() else s
    fun <T> snappy() = cut(spring<T>(dampingRatio = 1f, stiffness = 900f))
    fun <T> sheet() = cut(spring<T>(dampingRatio = 0.95f, stiffness = 500f))
    fun <T> vinyl() = cut(spring<T>(dampingRatio = 0.9f, stiffness = 400f))
    fun <T> lyric() = cut(spring<T>(dampingRatio = 0.9f, stiffness = 260f))
    fun <T> tween(ms: Int, delay: Int = 0) = cut(androidx.compose.animation.core.tween<T>(ms, delay))
    val NoBounce = Spring.DampingRatioNoBouncy
}

@Composable
fun RizeTheme(content: @Composable () -> Unit) {
    val sys = androidx.compose.foundation.isSystemInDarkTheme()
    SideEffect { Look.systemDark = sys }
    val human = Rize.light
    val base = if (human) lightColorScheme() else darkColorScheme()
    val scheme = base.copy(
        primary = Rize.Kakugan, onPrimary = Rize.OnAccent, primaryContainer = Rize.KakuganDeep, onPrimaryContainer = Rize.Text,
        secondary = Rize.Kakugan, onSecondary = Rize.OnAccent, tertiary = Rize.Kakugan, onTertiary = Rize.OnAccent,
        background = Rize.Void, onBackground = Rize.Text,
        surface = Rize.Surface, onSurface = Rize.Text, surfaceVariant = Rize.Elevated, onSurfaceVariant = Rize.TextSecondary,
        surfaceContainer = Rize.Elevated, surfaceContainerHigh = Rize.Elevated, surfaceContainerHighest = Rize.Elevated, surfaceContainerLow = Rize.Surface,
        surfaceContainerLowest = Rize.Void, outline = Rize.Border, outlineVariant = Rize.Rule, error = Rize.Kakugan, onError = Rize.OnAccent,
    )
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        (view.context as? android.app.Activity)?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, view).apply { isAppearanceLightStatusBars = human; isAppearanceLightNavigationBars = human }
        }
    }
    // Ajustes → Tamanho do texto: every sp in the app follows, like the web's zoom
    val d = androidx.compose.ui.platform.LocalDensity.current
    val z = Look.textScale
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
        if (z == 1f) d else androidx.compose.ui.unit.Density(d.density, d.fontScale * z)) {
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography(bodyLarge = Type.body, bodyMedium = Type.body, labelLarge = Type.title, titleMedium = Type.title),
        shapes = androidx.compose.material3.Shapes(extraSmall = Corner, small = Corner, medium = CornerLg, large = CornerLg, extraLarge = CornerLg),
        content = content,
    )
    }
}

/** The RizeTune mark: a small vertical crimson bar (3 × 12 dp at the default size 8.dp), echoing the logo's centre bar. */
@Composable
fun Mark(color: Color = Rize.Kakugan, size: Dp = 8.dp, modifier: Modifier = Modifier) =
    Box(modifier.width(size * 0.375f).height(size * 1.5f).background(color))

/** Stroke icons built from the same SVG paths the web app uses. */
object Ico {
    private fun icon(name: String, vararg paths: String, fill: Set<Int> = emptySet()) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        paths.forEachIndexed { i, d ->
            val nodes = PathParser().parsePathString(d).toNodes()
            if (i in fill) addPath(nodes, fill = SolidColor(Color.Black))
            else addPath(nodes, stroke = SolidColor(Color.Black), strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }
    }.build()
    private const val CLOUD = "M7 Ya4 4 0 0 1-.6-8 6 6 0 0 1 11.4 1.5A3.5 3.5 0 0 1 17.5 Yz"
    val Play = icon("play", "M8 5v14l11-7z", fill = setOf(0))
    val Pause = icon("pause", "M7 5h3.5v14H7zM13.5 5H17v14h-3.5z", fill = setOf(0))
    val Next = icon("next", "M18 5v14", "M5 5l10 7-10 7z", fill = setOf(1))
    val Prev = icon("prev", "M6 5v14", "M19 5 9 12l10 7z", fill = setOf(1))
    val Shuffle = icon("shuffle", "M3 7h3.5c5 0 6 10 11 10H21M3 17h3.5c1.8 0 3-1.3 4-3M14 9.5c1-1.5 2-2.5 3.5-2.5H21M18 4l3 3-3 3M18 14l3 3-3 3")
    val Heart = icon("heart", "M12 20s-7-4.4-7-10a4 4 0 0 1 7-2.6A4 4 0 0 1 19 10c0 5.6-7 10-7 10z")
    val HeartFill = icon("heartf", "M12 20s-7-4.4-7-10a4 4 0 0 1 7-2.6A4 4 0 0 1 19 10c0 5.6-7 10-7 10z", fill = setOf(0))
    val Home = icon("home", "M4 18V9l8-5 8 5v9", "M8 14a4 4 0 0 1 8 0")
    val Search = icon("search", "M5 11a6 6 0 1 0 12 0 6 6 0 1 0-12 0", "m20 20-4.5-4.5")
    val Library = icon("lib", "M5 4v16M10 4v16", "m15 5 4 15")
    val Station = icon("station", "M4.9 19.1a10 10 0 0 1 0-14.2M19.1 4.9a10 10 0 0 1 0 14.2M7.8 16.2a6 6 0 0 1 0-8.4M16.2 7.8a6 6 0 0 1 0 8.4", "M10.5 12a1.5 1.5 0 1 0 3 0 1.5 1.5 0 1 0-3 0")
    val Queue = icon("queue", "M4 6h12M4 12h12M4 18h8M18 15v6l4-3z")
    val Eq = icon("eq", "M5 4v6M5 14v6M12 4v2M12 10v10M19 4v10M19 18v2", "M3 12a2 2 0 1 0 4 0 2 2 0 1 0-4 0M10 8a2 2 0 1 0 4 0 2 2 0 1 0-4 0M17 16a2 2 0 1 0 4 0 2 2 0 1 0-4 0")
    val Down = icon("down", "m6 9 6 6 6-6")
    val Back = icon("back", "M15 6l-6 6 6 6")
    val More = icon("more", "M4 12a1.3 1.3 0 1 0 2.6 0 1.3 1.3 0 1 0-2.6 0M10.7 12a1.3 1.3 0 1 0 2.6 0 1.3 1.3 0 1 0-2.6 0M17.4 12a1.3 1.3 0 1 0 2.6 0 1.3 1.3 0 1 0-2.6 0", fill = setOf(0))
    val Plus = icon("plus", "M12 5v14M5 12h14")
    val Cloud = icon("cloud", "M7 18a4 4 0 0 1-.6-8 6 6 0 0 1 11.4 1.5A3.5 3.5 0 0 1 17.5 18z", "M12 11v6M9.5 14.5 12 17l2.5-2.5")
    val Download = icon("dl", "M12 4v11M7 10l5 5 5-5M5 20h14")
    val Wait = icon("wait", "M3 12a9 9 0 1 0 18 0 9 9 0 1 0-18 0", "M12 7v5.2l3.4 2")
    val Chat = icon("chat", "M4 5h16v11H9l-5 4z", "M8 9.5h8M8 12.5h5")
    val Send = icon("send", "M4 12 20 4l-4 16-4-7z", "m12 13 8-9")
    val Mic = icon("mic", "M9 5a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0z", "M5.5 11a6.5 6.5 0 0 0 13 0M12 17.5V21")
    val Image = icon("img", "M4 5h16v14H4z", "m4 16 5-5 4 4 2-2 5 5", "M15 9.5a1.5 1.5 0 1 0 3 0 1.5 1.5 0 1 0-3 0")
    val Smile = icon("smile", "M3 12a9 9 0 1 0 18 0 9 9 0 1 0-18 0", "M8.5 14.5c1.8 2 5.2 2 7 0M9 9.5h.01M15 9.5h.01")
    val Share = icon("share", "M12 4v12M7 9l5-5 5 5M5 14v6h14v-6")
    val Once = icon("once", "M3 12a9 9 0 1 0 18 0 9 9 0 1 0-18 0", "M10.5 9 12.5 7.5V16.5")
    val Close = icon("close", "M6 6l12 12M18 6 6 18")
    val Trash = icon("trash", "M5 7h14M10 7V5h4v2M7 7l1 13h8l1-13")
    val Radio = Station
    val Lyrics = icon("lyrics", "M4 6h16M4 11h10M4 16h13M4 21h7")
    val Video = icon("video", "M3 6h13v12H3z", "m16 10.5 5-3v9l-5-3")
    val Shrink = icon("shrink", "M9 4v5H4M15 4v5h5M20 15h-5v5M4 15h5v5")
    val Fill = icon("fill", "M3 6h18v12H3z", "M10 9.5 7.5 12l2.5 2.5M14 9.5l2.5 2.5-2.5 2.5")
    val Window = icon("window", "M20 10V5H3v13h7", "M13 13h8v6h-8z", fill = setOf(1))
    val Subs = icon("subs", "M3 5h18v14H3z", "M7 15h5M15 15h2M7 11.5h2M12 11.5h5")
    val Volume = icon("volume", "M4 9.5h3.5L12 5.5v13l-4.5-4H4z", "M15.5 9a4 4 0 0 1 0 6M18 6.5a8 8 0 0 1 0 11")
    val Lock = icon("lock", "M6 11h12v9H6z", "M8.5 11V8a3.5 3.5 0 0 1 7 0v3")
    val Full = icon("full", "M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5")
    val Viz = icon("viz", "M4 14v4M8 9v9M12 5v13M16 10v8M20 13v5")
    /** Loop A-B (the web's loop button). */
    val AbLoop = icon("abloop", "M4 6v12M20 6v12", "M8 10h8l-2.5-2.5M16 14H8l2.5 2.5")
    val Devices = icon("devices", "M3 6a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2v7H3z", "M1 17h18", "M19 9h2a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1h-2a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1z")
    // navigation (same paths as the web tab bar)
    val NavHome = icon("nhome", "M4 10.5 12 4l8 6.5V20h-5.5v-5.5h-5V20H4z")
    val NavSearch = icon("nsearch", "M4.5 10.5a6 6 0 1 0 12 0 6 6 0 1 0-12 0", "m15 15 5 5")
    val NavLibrary = icon("nlib", "M5 4v16M9.5 4v16M14 4.6l5.4 14.8")
    val NavChat = icon("nchat", "M4 5h16v11H10l-4.5 4V16H4z")
    val NavCafe = icon("ncafe", "M5 9h11v4.5A5.5 5.5 0 0 1 10.5 19h0A5.5 5.5 0 0 1 5 13.5zM16 10.5h1.25a2.75 2.75 0 0 1 0 5.5H15.5M8.5 3.5v2.5M12 3.5v2.5")
    val NavRecap = icon("nrecap", "M5 20v-8M10 20V5M15 20v-6M20 20V9")
    val NavSettings = icon("nset", "M4 7h9M17 7h3M4 17h3M11 17h9", "M13 7a2 2 0 1 0 4 0 2 2 0 1 0-4 0", "M7 17a2 2 0 1 0 4 0 2 2 0 1 0-4 0")
    val Sun = icon("sun", "M8 12a4 4 0 1 0 8 0 4 4 0 1 0-8 0", "M12 3v2M12 19v2M3 12h2M19 12h2M5.6 5.6 7 7M17 17l1.4 1.4M5.6 18.4 7 17M17 7l1.4-1.4")
    val Moon = icon("moon", "M19.5 14.5A8 8 0 0 1 9.5 4.5a8 8 0 1 0 10 10z")
    val Clouds = icon("clouds", CLOUD.replace("Y", "18"))
    val Fog = icon("fog", CLOUD.replace("Y", "14"), "M6 17.5h12M8 20.5h8")
    val Rain = icon("rain", CLOUD.replace("Y", "14"), "M8.5 17l-1 3M12.5 17l-1 3M16.5 17l-1 3")
    val Snow = icon("snow", CLOUD.replace("Y", "14"), "M8 18h.01M12 18h.01M16 18h.01M10 21h.01M14 21h.01")
    val Storm = icon("storm", CLOUD.replace("Y", "14"), "m12.5 15-2.5 3.5h3.5L11 22")
    val Settings = icon("set", "M12 9a3 3 0 1 0 0 6 3 3 0 1 0 0-6", "M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z")
}

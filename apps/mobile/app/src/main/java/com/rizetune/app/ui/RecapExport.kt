package com.rizetune.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import com.rizetune.app.data.artistLabel
import com.rizetune.app.Lang
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.R
import com.rizetune.app.data.Rewind
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Rize Recap as a shareable PNG: the same CCG report as the in-app Recap (docs/DESIGN.md §4.9) — file number, minutes,
 *  ledger of stats, the rotated crimson RATE stamp, the 00–23 h clock and the RIZE/TUNE wordmark, bone on ink. */
object RecapExport {
    private const val W = 1080
    private const val H = 1350
    private const val INK = 0xFF0B0A0A.toInt()
    private const val SHEET = 0xFF131111.toInt()
    private const val BONE = 0xFFECE4D8.toInt()
    private const val BONE2 = 0xFFA69E93.toInt()
    private const val BONE3 = 0xFF8A8279.toInt()
    private const val CRIMSON = 0xFFE0142F.toInt()

    fun fileNo(r: Rewind) = "%05d".format(((r.plays.toLong() * 7919 + r.minutes * 31 + r.uniqueTracks) % 100000).toInt())

    fun listenerType(r: Rewind) =
        mapOf("madrugada" to tr("Criatura da madrugada", "Creature of the night"), "manha" to tr("Ouvinte matinal", "Morning listener"), "tarde" to tr("Trilha da tarde", "Afternoon soundtrack"), "noite" to tr("Alma noturna", "Evening soul"))[r.listenerType] ?: "—"

    fun render(ctx: Context, r: Rewind, period: String, subject: String): Bitmap {
        val raj = ResourcesCompat.getFont(ctx, R.font.rajdhani_bold) ?: Typeface.DEFAULT_BOLD
        val rajSemi = ResourcesCompat.getFont(ctx, R.font.rajdhani_semibold) ?: Typeface.DEFAULT
        val inter = ResourcesCompat.getFont(ctx, R.font.inter_semibold) ?: Typeface.DEFAULT
        val mincho = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        fun paint(tf: Typeface, size: Float, color: Int, tracking: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf; textSize = size; this.color = color; letterSpacing = tracking
        }
        fun fit(p: Paint, s: String, max: Float): String {
            if (p.measureText(s) <= max) return s
            var t = s
            while (t.isNotEmpty() && p.measureText("$t…") > max) t = t.dropLast(1)
            return "$t…"
        }
        val pad = 72f

        // page: ink, screentone fading down from the top, vertical 喰種 in the margin
        c.drawColor(INK)
        val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        val step = 14f
        var y = step / 2; var row = 0
        while (y < H * 0.55f) {
            dot.color = BONE; dot.alpha = (255 * 0.08f * (1f - y / (H * 0.55f))).toInt().coerceAtLeast(0)
            var x = step / 2 + if (row % 2 == 1) step / 2 else 0f
            while (x < W) { c.drawCircle(x, y, 2.2f, dot); x += step }
            y += step; row++
        }
        val kanji = paint(mincho, 300f, BONE).apply { alpha = (255 * 0.05f).toInt(); textAlign = Paint.Align.CENTER }
        c.drawText("喰", W - 170f, 520f, kanji); c.drawText("種", W - 170f, 830f, kanji)

        // report panel (1.5 px ink border at 22 % scaled) with the hard crimson offset shadow
        val panel = RectF(pad, 150f, W - pad, 1130f)
        c.drawRect(RectF(panel.left + 12f, panel.top + 12f, panel.right + 12f, panel.bottom + 12f), Paint().apply { color = CRIMSON })
        c.drawRect(panel, Paint().apply { color = SHEET })
        c.drawRect(panel, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = BONE; alpha = (255 * 0.5f).toInt() })

        // header above the panel
        c.drawText(tr("RELATÓRIO CCG · ARQUIVO Nº ${fileNo(r)}", "CCG REPORT · FILE NO. ${fileNo(r)}"), pad, 92f, paint(rajSemi, 34f, CRIMSON, 0.12f))
        c.drawText(fit(paint(rajSemi, 24f, BONE3, 0.12f), tr("INVESTIGAÇÃO DE OUVINTE · 20º DISTRITO · ${period.uppercase()}", "LISTENER INVESTIGATION · 20TH WARD · ${period.uppercase()}"), W - pad * 2), pad, 128f, paint(rajSemi, 24f, BONE3, 0.12f))

        val l = panel.left + 48f; val rgt = panel.right - 48f
        c.drawText(fit(paint(rajSemi, 28f, BONE2, 0.12f), tr("SUJEITO · ${subject.uppercase(Lang.locale)}", "SUBJECT · ${subject.uppercase(Lang.locale)}"), rgt - l - 260f), l, panel.top + 70f, paint(rajSemi, 28f, BONE2, 0.12f))
        val minutes = "%,d".format(Lang.locale, r.minutes)
        val big = paint(raj, 200f, BONE, -0.01f)
        while (big.measureText(minutes) > rgt - l - 280f && big.textSize > 90f) big.textSize -= 8f
        c.drawText(minutes, l - 6f, panel.top + 250f, big)
        c.drawText(tr("MINUTOS OUVIDOS", "MINUTES PLAYED"), l, panel.top + 300f, paint(rajSemi, 30f, BONE2, 0.12f))

        // RATE stamp, rotated −12°
        val rate = ccgRate(r.minutes.toLong())
        c.save()
        val sx = rgt - 120f; val sy = panel.top + 175f
        c.rotate(-12f, sx, sy)
        val stampW = if (rate.length >= 3) 250f else 210f
        val stamp = RectF(sx - stampW / 2, sy - 95f, sx + stampW / 2, sy + 95f)
        c.drawRect(stamp, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 9f; color = CRIMSON })
        c.drawText("RATE", sx, sy - 45f, paint(rajSemi, 30f, CRIMSON, 0.3f).apply { textAlign = Paint.Align.CENTER })
        c.drawText(rate, sx, sy + 72f, paint(raj, if (rate.length >= 3) 112f else 130f, CRIMSON).apply { textAlign = Paint.Align.CENTER })
        c.restore()

        // ledger
        val rule = Paint().apply { color = BONE; alpha = (255 * 0.14f).toInt(); strokeWidth = 2f }
        val key = paint(rajSemi, 27f, BONE3, 0.12f)
        val value = paint(inter, 32f, BONE).apply { textAlign = Paint.Align.RIGHT }
        var ly = panel.top + 360f
        val rows = buildList {
            add("PLAYS" to "${r.plays}")
            add(tr("FAIXAS ÚNICAS", "UNIQUE SONGS") to "${r.uniqueTracks}")
            add(tr("ARTISTAS", "ARTISTS") to "${r.uniqueArtists}")
            add(tr("ARTISTA Nº 001", "ARTIST NO. 001") to (r.topArtists.firstOrNull()?.let { "${artistLabel(it.first)} · ${it.second} min" } ?: "—"))
            add(tr("PERFIL", "PROFILE") to listenerType(r))
            if (r.jamSessions > 0) add(tr("EM DUPLA (JAM)", "TOGETHER (JAM)") to tr("${r.jamMinutes} min · ${plural(r.jamSessions, "sessão", "sessões")}", "${r.jamMinutes} min · ${plural(r.jamSessions, "session", "sessions")}"))
        }
        rows.forEach { (k, v) ->
            c.drawText(k, l, ly + 44f, key)
            c.drawText(fit(value, v, rgt - l - 300f), rgt, ly + 44f, value)
            c.drawLine(l, ly + 68f, rgt, ly + 68f, rule)
            ly += 68f
        }

        // clock 00–23 h
        ly += 46f
        c.drawText(tr("RELÓGIO · 00–23 H", "CLOCK · 00–23 H"), l, ly, key)
        val max = (r.clock.maxOrNull() ?: 1).coerceAtLeast(1)
        val top = ly + 20f; val bh = panel.bottom - 40f - top
        val bw = (rgt - l) / 24f
        val bar = Paint()
        r.clock.take(24).forEachIndexed { h, m ->
            val hgt = 4f + (m.toFloat() / max) * (bh - 4f)
            bar.color = CRIMSON; bar.alpha = (255 * (0.3f + 0.7f * m / max)).toInt()
            c.drawRect(l + h * bw + 2f, top + bh - hgt, l + (h + 1) * bw - 4f, top + bh, bar)
        }

        // top artists strip under the panel
        var ty = panel.bottom + 70f
        r.topArtists.take(2).forEachIndexed { i, (name, min, _) ->
            c.drawText(tr("Nº %03d", "NO. %03d").format(i + 1), pad, ty, paint(rajSemi, 26f, BONE3, 0.04f))
            c.drawText(fit(paint(inter, 30f, BONE), artistLabel(name), W - pad * 2 - 300f), pad + 120f, ty, paint(inter, 30f, BONE))
            c.drawText("$min MIN", W - pad, ty, paint(rajSemi, 26f, BONE2, 0.12f).apply { textAlign = Paint.Align.RIGHT })
            ty += 46f
        }

        // wordmark: RIZE in bone + TUNE in crimson, the eye bars before it
        val wm = paint(raj, 64f, BONE, 0.06f)
        val bx = pad; val by = H - 60f
        val barP = Paint()
        listOf(0.35f, 0.6f, 0.85f, 1f, 0.85f, 0.6f, 0.35f).forEachIndexed { i, k ->
            barP.color = if (i == 3) CRIMSON else BONE
            val hh = 50f * k
            c.drawRect(bx + i * 11f, by - 25f - hh / 2, bx + i * 11f + 6f, by - 25f + hh / 2, barP)
        }
        val wx = bx + 7 * 11f + 18f
        c.drawText("RIZE", wx, by, wm)
        c.drawText("TUNE", wx + wm.measureText("RIZE"), by, paint(raj, 64f, CRIMSON, 0.06f))
        c.drawText("RIZE RECAP", W - pad, by, paint(rajSemi, 26f, BONE3, 0.12f).apply { textAlign = Paint.Align.RIGHT })
        return bmp
    }

    /** Writes the PNG into the cache (FileProvider "share/") and opens the system share sheet. */
    suspend fun share(ctx: Context, bmp: Bitmap) {
        val uri = withContext(Dispatchers.IO) {
            val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
            val f = File(dir, "rize-recap.png")
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        }
        val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, tr("Compartilhar Rize Recap", "Share Rize Recap")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Preview of the exported report before sharing. */
@Composable
fun RecapExportDialog(r: Rewind, period: String, subject: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(r, period, Lang.code) { bmp = withContext(Dispatchers.Default) { RecapExport.render(ctx, r, period, subject) } }
    Dialog(onDismiss) {
        Column(Modifier.fillMaxWidth().background(Rize.Surface).border(1.5.dp, Rize.Border).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tr("EXPORTAR · ARQUIVO Nº ${RecapExport.fileNo(r)}", "EXPORT · FILE NO. ${RecapExport.fileNo(r)}"), style = Type.tech.copy(color = Rize.Kakugan))
            val b = bmp
            if (b == null) Countdown(Modifier.padding(vertical = 40.dp))
            else Image(b.asImageBitmap(), tr("Prévia do Rize Recap", "Rize Recap preview"), Modifier.fillMaxWidth().aspectRatio(1080f / 1350f).border(1.5.dp, Rize.Border))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                AccentButton(tr("Compartilhar", "Share")) {
                    val img = bmp ?: return@AccentButton
                    scope.launch { runCatching { RecapExport.share(ctx, img) }.onFailure { App.instance.store.toast.tryEmit(tr("Falhou: ${it.message}", "Failed: ${it.message}")) } }
                }
                GhostButton(tr("Fechar", "Close")) { onDismiss() }
            }
        }
    }
}

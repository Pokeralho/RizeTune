package com.rizetune.app.ui

import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.mutableStateMapOf
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import com.rizetune.app.Lang
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.BuildConfig
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest

// ======================================================================= profile & customization
data class Profile(val displayName: String, val avatarHash: String?, val prefs: JSONObject)

object ProfileStore {
    val profile = mutableStateOf<Profile?>(null)
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("profile", Context.MODE_PRIVATE)

    /** Apply cached look instantly at startup, then refresh from the server. */
    fun applyCached(ctx: Context) {
        prefs(ctx).getString("accent", null)?.let { Rize.applyAccent(it) }
    }

    /** Sign-out: drop the previous account's profile and cached look. */
    fun reset(ctx: Context) {
        profile.value = null
        prefs(ctx).edit().clear().apply()
    }

    suspend fun load() {
        val app = App.instance
        runCatching { withContext(Dispatchers.IO) { JSONObject(get("/api/me/profile")) } }.onSuccess { j ->
            val p = Profile(j.optString("displayName"), j.optString("avatarHash").takeIf { it.isNotEmpty() && it != "null" }, j.optJSONObject("prefs") ?: JSONObject())
            profile.value = p
            com.rizetune.app.data.Gestures.loadFrom(p.prefs)
            p.prefs.optString("accent").takeIf { it.isNotEmpty() }?.let { Rize.applyAccent(it); prefs(app).edit().putString("accent", it).apply() }
        }
    }

    suspend fun save(displayName: String? = null, prefs: JSONObject? = null) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply { displayName?.let { put("displayName", it) }; prefs?.let { put("prefs", it) } }
        send("PATCH", "/api/me/profile", body.toString().toRequestBody("application/json".toMediaType()))
        load()
    }

    suspend fun uploadAvatar(ctx: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "avatar.jpg", bytes.toRequestBody((ctx.contentResolver.getType(uri) ?: "image/jpeg").toMediaType())).build()
        send("POST", "/api/me/avatar", form)
        load()
    }

    fun avatarUrl(hash: String?) = hash?.let { "${App.instance.api.base}/api/avatars/$it" }

    private fun get(path: String): String = send("GET", path, null)
    private fun send(method: String, path: String, body: okhttp3.RequestBody?): String = App.instance.api.execute(path) { method(method, body) }
}


@Composable
fun Avatar(size: Int = 40) {
    val p by ProfileStore.profile
    val name = p?.displayName ?: App.instance.session.user?.username ?: "?"
    Box(Modifier.size(size.dp).clip(CircleShape).background(Rize.AccentGradient), contentAlignment = Alignment.Center) {
        Text(name.take(1).uppercase(), style = Type.h2.copy(color = Rize.OnAccent, fontSize = (size / 2.4f).sp))
        ProfileStore.avatarUrl(p?.avatarHash)?.let { AsyncImage(it, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable
fun CustomizeCard() {
    val ctx = LocalContext.current
    val app = App.instance
    val scope = rememberCoroutineScope()
    val p by ProfileStore.profile
    var name by remember(p) { mutableStateOf(p?.displayName ?: "") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { runCatching { ProfileStore.uploadAvatar(ctx, uri) }.onSuccess { app.store.toast.tryEmit(tr("Foto atualizada", "Photo updated")) }.onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) } }
    }
    Column(Modifier.fillMaxWidth().inkPanel().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CardTitle(tr("Personalizar", "Personalize"))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.clickable { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Avatar(72) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text(tr("Seu nome", "Your name")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text(tr("Toque na foto para trocar", "Tap the photo to change it"), style = Type.sub)
            }
        }
        AccentButton(tr("Salvar nome", "Save name")) { scope.launch { runCatching { ProfileStore.save(displayName = name.trim()) }.onSuccess { app.store.toast.tryEmit(tr("Salvo", "Saved")) } } }
        Kicker(tr("Idioma", "Language"))
        LangChoice()
        Kicker(tr("Estilo", "Style"))
        SkinCards()
        if (Look.skin == "capa") { Kicker(tr("Tema", "Theme")); ToneChoice() }
        if (Rize.hasSides) {
        Kicker(tr("Tema", "Theme"))
        Text(tr("O player e o visualizer ficam sempre escuros.", "The player and the visualizer are always dark."), style = Type.sub)
        // the iris grows from the option that was tapped
        val at = remember { mutableStateMapOf<String, androidx.compose.ui.geometry.Offset>() }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((k, n) in listOf("ghoul" to tr("Ghoul · escuro", "Ghoul · dark"), "human" to tr("Humano · claro", "Human · light"), "ccg" to tr("CCG · azul", "CCG · blue")))
                Box(Modifier.onGloballyPositioned { at[k] = it.boundsInRoot().center }) { MChip(n, Rize.side == k) { SideFlip.to(k, at[k] ?: androidx.compose.ui.geometry.Offset.Zero) } }
        }
        }
        Kicker(tr("Cor de destaque", "Accent color"))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((k, n) in listOf("" to if (Look.skin == "capa") tr("Da capa", "From the cover") else if (Rize.hasSides) tr("Do tema", "From the theme") else tr("Do estilo", "From the style"), "crimson" to tr("Carmesim", "Crimson"), "steel" to tr("Aço", "Steel"), "amber" to tr("Âmbar", "Amber"), "violet" to tr("Violeta", "Violet"), "green" to tr("Verde", "Green"))) {
                val sw = com.rizetune.app.ui.theme.ACCENTS[k]?.let { if (Rize.isHuman) it.second.first else it.first.first }
                Row(Modifier.clip(Corner).background(if (Rize.accent == k) Rize.KakuganDeep else Rize.Surface).border(1.5.dp, if (Rize.accent == k) Rize.Kakugan else Rize.Border, Corner)
                    .clickable { Rize.pickAccent(k) }.semantics { role = androidx.compose.ui.semantics.Role.RadioButton; selected = Rize.accent == k }
                    .padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(12.dp).background(sw ?: Rize.Kakugan))
                    Text(n, style = Type.tech.copy(color = if (Rize.accent == k) Rize.Text else Rize.TextSecondary))
                }
            }
        }
        AppearanceControls()
    }
}

/** Ajustes → Aparência, under Tema / Cor de destaque: text size, list density, reduced motion. Applied live. */
@Composable
private fun AppearanceControls() {
    Kicker(tr("Tamanho do texto", "Text size"))
    androidx.compose.foundation.layout.FlowRow(Modifier.semantics { contentDescription = tr("Tamanho do texto", "Text size") }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((k, n) in Look.TEXT) Box(Modifier.semantics { role = androidx.compose.ui.semantics.Role.RadioButton; selected = Look.text == k }) { MChip(n, Look.text == k) { Look.pickText(k) } }
    }
    Kicker(tr("Listas de músicas", "Song lists"))
    androidx.compose.foundation.layout.FlowRow(Modifier.semantics { contentDescription = tr("Densidade das listas", "List density") }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((k, n) in Look.DENSITY) Box(Modifier.semantics { role = androidx.compose.ui.semantics.Role.RadioButton; selected = Look.density == k }) { MChip(n, Look.density == k) { Look.pickDensity(k) } }
    }
    Row(Modifier.fillMaxWidth().clickable { Look.pickReduceMotion(!Look.reduceMotion) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr("Reduzir animações", "Reduce motion"), style = Type.title)
            Text(tr("Transições viram cortes; o player fica sem movimento de fundo.", "Transitions become cuts, and nothing moves behind the player."), style = Type.sub)
        }
        InkSwitch(Look.reduceMotion, { Look.pickReduceMotion(it) })
    }
    if (Look.text.isNotEmpty() || Look.density.isNotEmpty() || Look.reduceMotion)
        GhostButton(tr("Voltar ao padrão", "Reset to default")) { Look.reset(); App.instance.store.toast.tryEmit(tr("Aparência padrão", "Default appearance")) }
}

// ======================================================================= weather (Open-Meteo, no key)
data class Weather(val city: String, val temp: Int, val feels: Int, val code: Int, val isDay: Boolean, val hum: Int, val wind: Int, val days: List<Triple<java.time.DayOfWeek, Int, Pair<Int, Int>>>)

/** "Dom", "Seg"…: the locale's own short name, capitalised and without the dot some locales put after it. */
fun shortDay(d: java.time.DayOfWeek): String = d.getDisplayName(java.time.format.TextStyle.SHORT, Lang.locale).removeSuffix(".").replaceFirstChar { it.titlecase(Lang.locale) }

/** WMO weather code -> (icon, label). */
private fun wmo(code: Int, day: Boolean): Pair<androidx.compose.ui.graphics.vector.ImageVector, String> = when (code) {
    0 -> (if (day) Ico.Sun else Ico.Moon) to tr("Céu limpo", "Clear sky")
    1, 2 -> Ico.Clouds to tr("Poucas nuvens", "Partly cloudy")
    3 -> Ico.Clouds to tr("Nublado", "Cloudy")
    45, 48 -> Ico.Fog to tr("Neblina", "Fog")
    in 51..57 -> Ico.Rain to tr("Garoa", "Drizzle")
    in 61..67, in 80..82 -> Ico.Rain to tr("Chuva", "Rain")
    in 71..77, 85, 86 -> Ico.Snow to tr("Neve", "Snow")
    in 95..99 -> Ico.Storm to tr("Tempestade", "Thunderstorm")
    else -> Ico.Clouds to "—"
}

/** Kept as the city when the place has no name. */
private val HERE = both("Sua localização", "Your location")

object WeatherStore {
    val weather = mutableStateOf<Weather?>(null)
    val needsCity = mutableStateOf(false)
    private fun p(ctx: Context) = ctx.getSharedPreferences("weather", Context.MODE_PRIVATE)

    suspend fun refresh(ctx: Context) {
        val sp = p(ctx)
        val lat = sp.getFloat("lat", Float.NaN); val lon = sp.getFloat("lon", Float.NaN)
        if (lat.isNaN()) { needsCity.value = true; return }
        needsCity.value = false
        runCatching {
            val j = withContext(Dispatchers.IO) { JSONObject(httpGet("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,apparent_temperature,weather_code,is_day,relative_humidity_2m,wind_speed_10m&daily=weather_code,temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=4")) }
            val c = j.getJSONObject("current"); val d = j.getJSONObject("daily")
            val days = (1 until d.getJSONArray("time").length()).map { i ->
                val date = java.time.LocalDate.parse(d.getJSONArray("time").getString(i))
                Triple(date.dayOfWeek, d.getJSONArray("weather_code").getInt(i), d.getJSONArray("temperature_2m_min").getDouble(i).toInt() to d.getJSONArray("temperature_2m_max").getDouble(i).toInt())
            }
            weather.value = Weather(sp.getString("city", "") ?: "", c.getDouble("temperature_2m").toInt(), c.getDouble("apparent_temperature").toInt(), c.getInt("weather_code"),
                c.getInt("is_day") == 1, c.getInt("relative_humidity_2m"), c.getDouble("wind_speed_10m").toInt(), days)
        }
    }

    suspend fun setCity(ctx: Context, name: String): Boolean {
        val j = withContext(Dispatchers.IO) { JSONObject(httpGet("https://geocoding-api.open-meteo.com/v1/search?count=1&language=${Lang.locale.language}&name=${URLEncoder.encode(name, "UTF-8")}")) }
        val r = j.optJSONArray("results")?.optJSONObject(0) ?: return false
        p(ctx).edit().putFloat("lat", r.getDouble("latitude").toFloat()).putFloat("lon", r.getDouble("longitude").toFloat()).putString("city", r.getString("name")).apply()
        refresh(ctx); return true
    }

    @SuppressLint("MissingPermission")
    suspend fun useLocation(ctx: Context): Boolean {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val loc = lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time } ?: return false
        val city = runCatching { withContext(Dispatchers.IO) {
            JSONObject(httpGet("https://geocoding-api.open-meteo.com/v1/reverse?latitude=${loc.latitude}&longitude=${loc.longitude}&language=${Lang.locale.language}&count=1"))
                .optJSONArray("results")?.optJSONObject(0)?.optString("name") } }.getOrNull() ?: HERE.pt
        p(ctx).edit().putFloat("lat", loc.latitude.toFloat()).putFloat("lon", loc.longitude.toFloat()).putString("city", city).apply()
        refresh(ctx); return true
    }

    private fun httpGet(url: String) = App.instance.api.http.newCall(Request.Builder().url(url).header("User-Agent", "RizeTune/1.0").build()).execute().use { it.body.string() }
}

@Composable
fun WeatherCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val w by WeatherStore.weather
    val needs by WeatherStore.needsCity
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { WeatherStore.refresh(ctx) }
    val locPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) scope.launch { if (!WeatherStore.useLocation(ctx)) editing = true }
    }
    val card = Modifier.fillMaxWidth().padding(top = 18.dp).clip(CornerLg)
        .background(Rize.Surface).border(1.dp, Rize.Border, CornerLg)
        .clickable { editing = true }.padding(16.dp)
    if (needs && w == null) {
        Column(card, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.material3.Icon(Ico.Sun, null, tint = Rize.Text, modifier = Modifier.size(28.dp))
                Column {
                    Text(tr("Clima na sua rádio", "Weather on your radio"), style = Type.tech.copy(color = Rize.Text))
                    Text(tr("Mostre a previsão do tempo aqui na home.", "Show the forecast here on Home."), style = Type.sub)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostButton(tr("Localização", "Location"), Modifier.weight(1f)) { locPerm.launch(Manifest.permission.ACCESS_COARSE_LOCATION) }
                GhostButton(tr("Cidade", "City"), Modifier.weight(1f)) { editing = true }
            }
        }
    } else w?.let { x ->
        val (icon, label) = wmo(x.code, x.isDay)
        Column(card, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                androidx.compose.material3.Icon(icon, null, tint = Rize.Text, modifier = Modifier.size(38.dp))
                Column(Modifier.weight(1f)) {
                    Text("${x.temp}°", style = Type.display.copy(fontSize = Type.big(38)))
                    Text(tr("$label • sensação ${x.feels}°", "$label • feels like ${x.feels}°"), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(if (x.city == HERE.pt) HERE.text else x.city, style = Type.tech.copy(color = Rize.Accent), maxLines = 1)
                    Text(tr("Umidade ${x.hum}% · vento ${x.wind} km/h", "Humidity ${x.hum}% · wind ${x.wind} km/h"), style = Type.tech, maxLines = 1)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                x.days.forEach { (d, code, mm) ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(shortDay(d), style = Type.tech); androidx.compose.material3.Icon(wmo(code, true).first, wmo(code, true).second, tint = Rize.TextSecondary, modifier = Modifier.padding(vertical = 3.dp).size(18.dp)); Text("${mm.first}° / ${mm.second}°", style = Type.sub)
                    }
                }
            }
        }
    }
    if (editing) {
        var city by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { editing = false }, containerColor = Rize.Elevated, title = { Text(tr("Cidade do clima", "Weather city"), style = Type.h2) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(city, { city = it }, placeholder = { Text(tr("Ex.: Bauru", "E.g. London")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                TextButton({ editing = false; locPerm.launch(Manifest.permission.ACCESS_COARSE_LOCATION) }) { Text(tr("Usar minha localização", "Use my location"), color = Rize.Accent) }
            } },
            confirmButton = { TextButton(enabled = city.isNotBlank(), onClick = {
                // offline / bad answer must not crash the app (this scope has no exception handler)
                scope.launch {
                    try { if (!WeatherStore.setCity(ctx, city.trim())) App.instance.store.toast.tryEmit(tr("Cidade não encontrada", "City not found")) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { App.instance.store.toast.tryEmit(tr("Não deu para buscar a cidade, verifique a conexão", "Couldn't look up the city, check your connection")) }
                    editing = false
                }
            }) { Text(tr("Salvar", "Save"), color = Rize.Accent) } },
            dismissButton = { TextButton({ editing = false }) { Text(tr("Cancelar", "Cancel"), color = Rize.TextSecondary) } })
    }
}

// ======================================================================= auto-update
/** Public release feed on GitHub Releases (static JSON + APK). The APK url in it may be absolute or relative to the feed. */
const val UPDATE_FEED = "https://github.com/Pokeralho/RizeTune/releases/latest/download/android.json"

object Updater {
    /** Absolute url → as-is; server-relative ("/downloads/rizetune.apk", redirected by the self-hosted proxy to the
     *  GitHub release) → resolved against the server base; anything else → against the feed. */
    fun downloadUrl(url: String): okhttp3.HttpUrl {
        url.toHttpUrlOrNull()?.let { return it }
        val base = App.instance.api.base.takeIf { it.isNotBlank() }?.let { "$it/".toHttpUrlOrNull() }
        return (if (url.startsWith("/") && base != null) base.resolve(url) else UPDATE_FEED.toHttpUrl().resolve(url)) ?: error(tr("url de atualização inválida", "invalid update URL"))
    }
    data class Release(val code: Long, val name: String, val url: String, val sha: String, val size: Long)
    val available = mutableStateOf<Release?>(null)
    val progress = mutableStateOf<Float?>(null)

    suspend fun check(): Release? = runCatching {
        val api = App.instance.api
        val j = withContext(Dispatchers.IO) { api.http.newCall(Request.Builder().url(UPDATE_FEED).build()).execute().use { JSONObject(it.body.string()) } }
        val r = Release(j.getLong("versionCode"), j.getString("versionName"), j.getString("url"), j.optString("sha256"), j.optLong("size"))
        if (r.code > BuildConfig.VERSION_CODE.toLong()) r else null
    }.getOrNull().also { available.value = it }

    suspend fun install(ctx: Context, r: Release) {
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            App.instance.store.toast.tryEmit(tr("Permita “instalar apps” para o RizeTune e toque em Atualizar de novo", "Allow RizeTune to “install apps”, then tap Update again"))
            return
        }
        val api = App.instance.api
        val f = File(ctx.cacheDir, "updates/rizetune.apk").apply { parentFile?.mkdirs() }
        progress.value = 0f
        withContext(Dispatchers.IO) {
            api.http.newCall(Request.Builder().url(downloadUrl(r.url)).build()).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}") // never hand an error page to the installer
                val total = resp.body.contentLength().takeIf { it > 0 } ?: r.size
                val md = MessageDigest.getInstance("SHA-256")
                resp.body.byteStream().use { input -> f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var done = 0L
                    while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); md.update(buf, 0, n); done += n; progress.value = done.toFloat() / total }
                } }
                val sha = md.digest().joinToString("") { "%02x".format(it) }
                if (r.sha.isNotEmpty() && !sha.equals(r.sha, true)) { f.delete(); error(tr("arquivo corrompido", "corrupted file")) }
            }
        }
        progress.value = null
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
fun UpdateDialog() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val r by Updater.available
    val prog by Updater.progress
    var dismissed by remember { mutableStateOf(false) }
    // check at launch and whenever the app comes back to the foreground (at most every 30 min)
    var lastCheck by remember { mutableLongStateOf(0L) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        if (System.currentTimeMillis() - lastCheck > 30 * 60_000L) { lastCheck = System.currentTimeMillis(); dismissed = false; scope.launch { Updater.check() } }
        onPauseOrDispose { }
    }
    val rel = r ?: return
    if (dismissed) return
    AlertDialog(onDismissRequest = { if (prog == null) dismissed = true }, containerColor = Rize.Elevated,
        title = { Text(tr("Nova versão", "New version"), style = Type.h2) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("RizeTune ${rel.name} está disponível. Atualize para receber as novidades.", "RizeTune ${rel.name} is available. Update to get what's new."), style = Type.sub)
            prog?.let { LinearProgressIndicator(progress = { it }, color = Rize.Accent, trackColor = Rize.Surface, modifier = Modifier.fillMaxWidth()) }
        } },
        confirmButton = { TextButton(enabled = prog == null, onClick = {
            scope.launch { runCatching { Updater.install(ctx, rel) }.onFailure { Updater.progress.value = null; App.instance.store.toast.tryEmit(tr("Falha: ${it.message}", "Failed: ${it.message}")) } }
        }) { Text(if (prog == null) tr("Atualizar", "Update") else tr("Baixando…", "Downloading…"), color = Rize.Accent) } },
        dismissButton = { TextButton({ dismissed = true }, enabled = prog == null) { Text(tr("Depois", "Later"), color = Rize.TextSecondary) } })
}

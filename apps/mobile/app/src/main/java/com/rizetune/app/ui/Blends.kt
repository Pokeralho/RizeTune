package com.rizetune.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rizetune.app.App
import com.rizetune.app.data.Chat
import com.rizetune.app.data.ChatPeer
import com.rizetune.app.data.Track
import com.rizetune.app.data.map
import com.rizetune.app.data.toTrack
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch
import org.json.JSONObject

private fun JSONObject.peer(k: String) = optJSONObject(k)?.let { ChatPeer(it.getInt("id"), it.optString("username"), it.optString("displayName", it.optString("username")), it.optString("avatarHash").takeIf { h -> h.isNotEmpty() && h != "null" }) }
private fun JSONObject.tracks(k: String): List<Track> = optJSONArray(k)?.map { it.toTrack() } ?: emptyList()

// ============================================================================ Anteiku: invites + list
@Composable
fun BlendsSection() {
    val app = App.instance
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()
    val peers by Chat.peers.collectAsState()
    var list by remember { mutableStateOf<List<JSONObject>?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(tick) { runCatching { app.api.blends() }.onSuccess { list = it } }
    LaunchedEffect(Unit) { app.live.events.collect { if (it.optString("type") == "blend.updated") tick++ } }
    val blends = list.orEmpty()
    val busyWith = blends.mapNotNull { it.peer("with")?.id }.toSet()
    val candidates = peers.filter { it.username != "admin" && it.id !in busyWith }
    fun act(block: suspend () -> Unit, ok: String) = scope.launch { runCatching { block() }.onSuccess { haptic(Haptic.Success); app.store.toast.tryEmit(ok); tick++ }.onFailure { app.store.toast.tryEmit(it.message ?: "erro") } }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("Blends")
        if (list != null && blends.isEmpty()) Text("Junte o seu gosto com o de alguém numa mistura que muda todo dia. Chame uma pessoa abaixo.", style = Type.sub)
        blends.forEach { b ->
            val p = b.peer("with") ?: return@forEach
            when {
                b.optString("status") == "active" -> BlendTile(p) { nav.go(Route.Blend(b.getInt("id"))) }
                b.optBoolean("incoming") -> InviteTile(p,
                    onAccept = { act({ app.api.acceptBlend(b.getInt("id")) }, "Blend com ${p.displayName} criado") },
                    onDecline = { act({ app.api.declineBlend(b.getInt("id")) }, "Convite recusado") })
                else -> Row(Modifier.fillMaxWidth().inkPanel().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PeerAvatar(p, 38)
                    Column(Modifier.weight(1f)) {
                        Text(p.displayName, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("CONVITE ENVIADO · ESPERANDO", style = Type.tech.copy(fontSize = 11.sp), maxLines = 1)
                    }
                    GhostButton("Cancelar") { act({ app.api.leaveBlend(b.getInt("id")) }, "Convite cancelado") }
                }
            }
        }
        if (candidates.isNotEmpty()) {
            Text("CHAMAR PRA UM BLEND", style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.padding(top = 4.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(candidates, key = { it.id }) { p ->
                    Column(Modifier.width(76.dp).inkPanel().clickable { act({ app.api.inviteBlend(p.id) }, "Convite de Blend enviado pra ${p.displayName}") }.padding(vertical = 8.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box { PeerAvatar(p, 48); Box(Modifier.align(Alignment.BottomEnd).size(18.dp).background(Rize.Kakugan).border(1.5.dp, Rize.Surface), contentAlignment = Alignment.Center) { Text("+", style = Type.tech.copy(color = Bone, fontSize = 12.sp)) } }
                        Text(p.displayName.uppercase(), style = Type.tech.copy(fontSize = 11.sp, color = Rize.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun BlendTile(p: ChatPeer, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().inkPanel()
        .drawWithContent { drawContent(); drawRect(Rize.Kakugan, Offset.Zero, Size(2.dp.toPx(), size.height)) }
        .clickable(interactionSource = src, indication = null, onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        PairAvatars(App.instance.session.user?.let { ChatPeer(it.id, it.username, ProfileStore.profile.value?.displayName ?: it.username, ProfileStore.profile.value?.avatarHash) }, p, 40)
        Column(Modifier.weight(1f)) {
            Text("Você + ${p.displayName}", style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            LiveMark("Mistura do dia pronta")
        }
        Text("混", style = androidx.compose.ui.text.TextStyle(fontFamily = Mincho, fontSize = 24.sp, color = Rize.Kakugan))
    }
}

@Composable
private fun InviteTile(p: ChatPeer, onAccept: () -> Unit, onDecline: () -> Unit) {
    Column(Modifier.fillMaxWidth().inkPanel(selected = true).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PeerAvatar(p, 44)
            Column(Modifier.weight(1f)) {
                Kicker("Convite de Blend")
                Text("${p.displayName} quer fazer um Blend", style = Type.title)
                Text("Uma mistura dos dois gostos, nova todo dia.", style = Type.sub)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton("Aceitar", Modifier.weight(1f), onClick = onAccept)
            GhostButton("Agora não", onClick = onDecline)
        }
    }
}

@Composable
fun PairAvatars(a: ChatPeer?, b: ChatPeer?, size: Int) {
    Box(Modifier.width((size * 1.6f).dp).height(size.dp)) {
        Box(Modifier.border(2.dp, Rize.Surface, CircleShape)) { PeerAvatar(a, size) }
        Box(Modifier.offset(x = (size * 0.6f).dp).border(2.dp, Rize.Surface, CircleShape)) { PeerAvatar(b, size) }
    }
}

// ============================================================================ the blend itself
@Composable
fun BlendScreen(id: Int) {
    val app = App.instance
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()
    val ui by app.hub.ui.collectAsState()
    val res by load(id) { app.api.blendDetail(id) }
    val d = res?.getOrNull()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (d == null) { item { IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() } }; item { Loading(res) }; return@LazyColumn }
        val me = d.peer("me"); val other = d.peer("with")
        val mix = d.tracks("mix")
        // chapter mark: the numeral is the mix's track count (docs/DESIGN.md §4.1)
        item {
            IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() }
            ChapterHeader("%02d".format(mix.size), "Blend", "Você + ${other?.displayName ?: ""} · ${plural(mix.size, "faixa", "faixas")}", "混")
        }
        item { BlendHero(d, me, other) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                AccentButton("Tocar a mistura", Modifier.weight(1f)) { if (mix.isNotEmpty()) { haptic(Haptic.Light); app.hub.playContext(mix, 0, "BLEND • ${other?.displayName}".uppercase()) } }
                GhostButton("Salvar") {
                    scope.launch { runCatching { app.api.saveBlend(id) }.onSuccess { j -> haptic(Haptic.Success); app.refresh(); app.store.toast.tryEmit("Salvo: ${j.optString("name")}"); j.optInt("playlistId").takeIf { it > 0 }?.let { nav.go(Route.Playlist(it)) } }.onFailure { app.store.toast.tryEmit(it.message ?: "erro") } }
                }
            }
        }
        item { Breakdown(d.optJSONObject("breakdown") ?: JSONObject()) }
        d.optJSONObject("bridge")?.toTrack()?.let { bridge ->
            item {
                Column(Modifier.fillMaxWidth().inkPanel().clickable { app.hub.playContext(listOf(bridge), 0, "BLEND • MÚSICA-PONTE") }.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Kicker("A música-ponte")
                    Text("A que fica bem no meio do som de vocês dois.", style = Type.sub)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(bridge.album.coverHash, 256, Modifier.size(64.dp).border(1.dp, Rize.Kakugan))
                        Column(Modifier.weight(1f)) { Text(bridge.title, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(bridge.artist.name.uppercase(), style = Type.tech, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        Box(Modifier.size(42.dp).clip(Notch).background(Rize.Kakugan), contentAlignment = Alignment.Center) { androidx.compose.material3.Icon(Ico.Play, "Tocar", tint = Rize.OnAccent, modifier = Modifier.size(20.dp)) }
                    }
                }
            }
        }
        val top = d.optJSONObject("topArtists")
        if (top != null && (top.optString("me").isNotBlank() || top.optString("them").isNotBlank())) item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TopArtist("VOCÊ NÃO PARA DE OUVIR", top.optString("me").takeIf { it.isNotBlank() && it != "null" } ?: "—", Modifier.weight(1f))
                TopArtist("${other?.displayName?.uppercase()} NÃO PARA DE OUVIR", top.optString("them").takeIf { it.isNotBlank() && it != "null" } ?: "—", Modifier.weight(1f))
            }
        }
        val shared = d.optJSONArray("sharedArtists")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        if (shared.isNotEmpty()) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader("Artistas em comum")
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { shared.forEach { MChip(it, false) {} } }
            }
        }
        listOf(Triple("Ponto de encontro", "vocês dois amam", d.tracks("meetingPoint")),
            Triple("Pra você", "o que ${other?.displayName} ouve e você ainda não", d.tracks("forYou")),
            Triple("Pra ${other?.displayName}", "o que você mostraria", d.tracks("forThem"))).forEach { (title, sub, ts) ->
            if (ts.isNotEmpty()) {
                item { Column { SectionHeader(title); Text(sub.uppercase(), style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.offset(y = (-6).dp)) } }
                itemsIndexed(ts.take(6), key = { i, t -> "$title-${t.id}-$i" }) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(ts, i, "BLEND • ${title.uppercase()}") }) }
            }
        }
        if (!d.optBoolean("enoughData")) item { Text("Ouçam mais algumas músicas e o Blend fica bem mais certeiro.", style = Type.sub) }
        item {
            GhostButton("Sair do Blend", color = Rize.Error) {
                scope.launch { runCatching { app.api.leaveBlend(id) }.onSuccess { app.store.toast.tryEmit("Blend desfeito"); nav.back() } }
            }
        }
    }
}

@Composable
private fun BlendHero(d: JSONObject, me: ChatPeer?, other: ChatPeer?) {
    val target = d.optInt("compatibility")
    val count = remember { Animatable(0f) }
    LaunchedEffect(target) { count.animateTo(target.toFloat(), tween(1100, easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f))) }
    val vibe = d.optJSONObject("vibe")
    Column(Modifier.fillMaxWidth().inkPanel().screentone(alpha = 0.05f).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            PairAvatars(me, other, 48)
            Column(Modifier.weight(1f)) {
                Text("Você + ${other?.displayName ?: ""}", style = Type.h2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("MISTURA DE HOJE · MUDA AMANHÃ", style = Type.tech.copy(color = Rize.TextSecondary), maxLines = 1)
            }
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Text("${count.value.toInt()}", style = Type.display.copy(fontSize = 84.sp, color = Rize.Text))
            Text("%", style = Type.display.copy(fontSize = 36.sp, color = Rize.Kakugan), modifier = Modifier.padding(bottom = 14.dp, start = 2.dp))
            Spacer(Modifier.weight(1f))
            vibe?.let { v ->
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = 12.dp).widthIn(max = 170.dp)) {
                    Text(v.optString("label").uppercase(), style = Type.tech.copy(color = Rize.Kakugan, fontSize = 14.sp))
                    Text(v.optString("detail"), style = Type.sub.copy(fontSize = 12.sp), maxLines = 2)
                }
            }
        }
        Text("DE COMPATIBILIDADE", style = Type.tech.copy(color = Rize.TextSecondary), modifier = Modifier.offset(y = (-14).dp))
    }
}

@Composable
private fun Breakdown(b: JSONObject) {
    val rows = listOf("Artistas" to b.optInt("artists"), "Gêneros" to b.optInt("genres"), "Energia" to b.optInt("energy"), "Ritmo" to b.optInt("tempo"))
    Column(Modifier.fillMaxWidth().inkPanel().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("ONDE VOCÊS COMBINAM", style = Type.h2)
        rows.forEachIndexed { i, (label, v) ->
            val p = remember { Animatable(0f) }
            LaunchedEffect(v) { kotlinx.coroutines.delay(60L * i); p.animateTo(v / 100f, tween(700, easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f))) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label.uppercase(), style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.width(76.dp))
                // zipper teeth instead of a filled bar: played teeth crimson (docs/DESIGN.md §4.5)
                Canvas(Modifier.weight(1f).height(12.dp)) {
                    val pitch = 6.dp.toPx(); val tooth = 2.dp.toPx(); val th = 7.dp.toPx(); val cy = size.height / 2
                    val n = (size.width / pitch).toInt().coerceAtLeast(1)
                    for (k in 0 until n) {
                        val on = (k + 0.5f) / n <= p.value
                        val y = if (k % 2 == 0) cy - th * 0.75f else cy - th * 0.25f
                        drawRect(if (on) Rize.Kakugan else Rize.Text.copy(alpha = 0.22f), Offset(k * pitch + (pitch - tooth) / 2, y), Size(tooth, th))
                    }
                }
                Text("${v}%", style = Type.tech.copy(color = Rize.Text, fontSize = 13.sp), modifier = Modifier.width(44.dp).padding(start = 8.dp))
            }
        }
    }
}

@Composable
private fun TopArtist(label: String, name: String, modifier: Modifier) {
    Column(modifier.inkPanel().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = Type.tech.copy(fontSize = 9.sp, color = Rize.TextMuted), maxLines = 2)
        Text(name, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

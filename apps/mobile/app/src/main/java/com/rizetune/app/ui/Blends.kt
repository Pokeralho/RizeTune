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
import com.rizetune.app.data.trServer
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.data.label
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
    fun act(block: suspend () -> Unit, ok: String) = scope.launch { runCatching { block() }.onSuccess { haptic(Haptic.Success); app.store.toast.tryEmit(ok); tick++ }.onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) } }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("Blends")
        if (list != null && blends.isEmpty()) Text(tr("Junte o seu gosto com o de alguém numa mistura que muda todo dia. Chame uma pessoa abaixo.", "Mix your taste with someone else's in a blend that changes every day. Invite a person below."), style = Type.sub)
        blends.forEach { b ->
            val p = b.peer("with") ?: return@forEach
            when {
                b.optString("status") == "active" -> BlendTile(p) { nav.go(Route.Blend(b.getInt("id"))) }
                b.optBoolean("incoming") -> InviteTile(p,
                    onAccept = { act({ app.api.acceptBlend(b.getInt("id")) }, tr("Blend com ${p.displayName} criado", "Blend with ${p.displayName} created")) },
                    onDecline = { act({ app.api.declineBlend(b.getInt("id")) }, tr("Convite recusado", "Invite declined")) })
                else -> Row(Modifier.fillMaxWidth().inkPanel().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PeerAvatar(p, 38)
                    Column(Modifier.weight(1f)) {
                        Text(p.displayName, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(tr("Convite enviado · esperando", "Invite sent · waiting"), style = Type.tech.copy(fontSize = Type.small(12)), maxLines = 1)
                    }
                    GhostButton(tr("Cancelar", "Cancel")) { act({ app.api.leaveBlend(b.getInt("id")) }, tr("Convite cancelado", "Invite canceled")) }
                }
            }
        }
        if (candidates.isNotEmpty()) {
            Text(tr("Chamar pra um Blend", "Invite to a Blend"), style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.padding(top = 4.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(candidates, key = { it.id }) { p ->
                    Column(Modifier.width(76.dp).inkPanel().clickable { act({ app.api.inviteBlend(p.id) }, tr("Convite de Blend enviado pra ${p.displayName}", "Blend invite sent to ${p.displayName}")) }.padding(vertical = 8.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box { PeerAvatar(p, 48); Box(Modifier.align(Alignment.BottomEnd).size(18.dp).clip(Corner).background(Rize.KakuganBtn).border(1.5.dp, Rize.Surface, Corner), contentAlignment = Alignment.Center) { Text("+", style = Type.tech.copy(color = Bone, fontSize = Type.small(12))) } }
                        Text(p.displayName, style = Type.tech.copy(fontSize = Type.small(12), color = Rize.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            Text(tr("Você + ${p.displayName}", "You + ${p.displayName}"), style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            LiveMark(tr("Mistura do dia pronta", "Today's mix is ready"))
        }
    }
}

@Composable
private fun InviteTile(p: ChatPeer, onAccept: () -> Unit, onDecline: () -> Unit) {
    Column(Modifier.fillMaxWidth().inkPanel(selected = true).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PeerAvatar(p, 44)
            Column(Modifier.weight(1f)) {
                Kicker(tr("Convite de Blend", "Blend invite"))
                Text(tr("${p.displayName} quer fazer um Blend", "${p.displayName} wants to make a Blend"), style = Type.title)
                Text(tr("Uma mistura dos dois gostos, nova todo dia.", "A mix of both your tastes, new every day."), style = Type.sub)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton(tr("Aceitar", "Accept"), Modifier.weight(1f), onClick = onAccept)
            GhostButton(tr("Agora não", "Not now"), onClick = onDecline)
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
        if (d == null) { item { IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() } }; item { Loading(res) }; return@LazyColumn }
        val me = d.peer("me"); val other = d.peer("with")
        val mix = d.tracks("mix")
        // chapter mark: the numeral is the mix's track count (docs/DESIGN.md §4.1)
        item {
            IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() }
            ScreenTitle("Blend", tr("Você + ${other?.displayName ?: ""} · ${plural(mix.size, "faixa", "faixas")}", "You + ${other?.displayName ?: ""} · ${plural(mix.size, "song", "songs")}"))
        }
        item { BlendHero(d, me, other) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                AccentButton(tr("Tocar a mistura", "Play the mix"), Modifier.weight(1f)) { if (mix.isNotEmpty()) { haptic(Haptic.Light); app.hub.playContext(mix, 0, both("Blend • ${other?.displayName}")) } }
                GhostButton(tr("Salvar", "Save")) {
                    scope.launch { runCatching { app.api.saveBlend(id) }.onSuccess { j -> haptic(Haptic.Success); app.refresh(); app.store.toast.tryEmit(tr("Salvo: ${j.optString("name")}", "Saved: ${j.optString("name")}")); j.optInt("playlistId").takeIf { it > 0 }?.let { nav.go(Route.Playlist(it)) } }.onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) } }
                }
            }
        }
        item { Breakdown(d.optJSONObject("breakdown") ?: JSONObject()) }
        d.optJSONObject("bridge")?.toTrack()?.let { bridge ->
            item {
                Column(Modifier.fillMaxWidth().inkPanel().clickable { app.hub.playContext(listOf(bridge), 0, both("Blend • música-ponte", "Blend • bridge song")) }.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Kicker(tr("A música-ponte", "The bridge song"))
                    Text(tr("A que fica bem no meio do som de vocês dois.", "The one that sits right between your sounds."), style = Type.sub)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(bridge.album.coverHash, 256, Modifier.size(64.dp).border(1.dp, Rize.Kakugan, Corner))
                        Column(Modifier.weight(1f)) { Text(bridge.title, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(bridge.artist.label, style = Type.tech, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        Box(Modifier.size(42.dp).clip(Corner).background(Rize.KakuganBtn), contentAlignment = Alignment.Center) { androidx.compose.material3.Icon(Ico.Play, tr("Tocar", "Play"), tint = Rize.OnAccent, modifier = Modifier.size(20.dp)) }
                    }
                }
            }
        }
        val top = d.optJSONObject("topArtists")
        if (top != null && (top.optString("me").isNotBlank() || top.optString("them").isNotBlank())) item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TopArtist(tr("Você não para de ouvir", "You keep playing"), top.optString("me").takeIf { it.isNotBlank() && it != "null" } ?: "—", Modifier.weight(1f))
                TopArtist(tr("${other?.displayName} não para de ouvir", "${other?.displayName} keeps playing"), top.optString("them").takeIf { it.isNotBlank() && it != "null" } ?: "—", Modifier.weight(1f))
            }
        }
        val shared = d.optJSONArray("sharedArtists")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        if (shared.isNotEmpty()) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader(tr("Artistas em comum", "Artists in common"))
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { shared.forEach { MChip(it, false) {} } }
            }
        }
        listOf(Triple(tr("Ponto de encontro", "Meeting point"), tr("vocês dois amam", "you both love these"), d.tracks("meetingPoint")),
            Triple(tr("Pra você", "For you"), tr("o que ${other?.displayName} ouve e você ainda não", "what ${other?.displayName} plays and you don't yet"), d.tracks("forYou")),
            Triple(tr("Pra ${other?.displayName}", "For ${other?.displayName}"), tr("o que você mostraria", "what you'd show them"), d.tracks("forThem"))).forEach { (title, sub, ts) ->
            if (ts.isNotEmpty()) {
                item { Column { SectionHeader(title); Text(sub, style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.offset(y = (-6).dp)) } }
                itemsIndexed(ts.take(6), key = { i, t -> "$title-${t.id}-$i" }) { i, t -> TrackRow(t, i, ui.track?.id == t.id, { app.hub.playContext(ts, i, both("Blend • ${title}")) }) }
            }
        }
        if (!d.optBoolean("enoughData")) item { Text(tr("Ouçam mais algumas músicas e o Blend fica bem mais certeiro.", "Listen to a few more songs and the Blend gets much sharper."), style = Type.sub) }
        item {
            GhostButton(tr("Sair do Blend", "Leave Blend"), color = Rize.Error) {
                scope.launch { runCatching { app.api.leaveBlend(id) }.onSuccess { app.store.toast.tryEmit(tr("Blend desfeito", "Blend ended")); nav.back() } }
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
                Text(tr("Você + ${other?.displayName ?: ""}", "You + ${other?.displayName ?: ""}"), style = Type.h2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr("Mistura de hoje · muda amanhã", "Today's mix · changes tomorrow"), style = Type.tech.copy(color = Rize.TextSecondary), maxLines = 1)
            }
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Text("${count.value.toInt()}", style = Type.display.copy(fontSize = Type.big(84), color = Rize.Text))
            Text("%", style = Type.display.copy(fontSize = Type.big(36), color = Rize.Kakugan), modifier = Modifier.padding(bottom = 14.dp, start = 2.dp))
            Spacer(Modifier.weight(1f))
            vibe?.let { v ->
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = 12.dp).widthIn(max = 170.dp)) {
                    Text(trServer(v.optString("label")), style = Type.tech.copy(color = Rize.Kakugan, fontSize = Type.small(14)))
                    Text(trServer(v.optString("detail")), style = Type.sub.copy(fontSize = 12.sp), maxLines = 2)
                }
            }
        }
        Text(tr("de compatibilidade", "match"), style = Type.tech.copy(color = Rize.TextSecondary), modifier = Modifier.offset(y = (-14).dp))
    }
}

@Composable
private fun Breakdown(b: JSONObject) {
    val rows = listOf(tr("Artistas", "Artists") to b.optInt("artists"), tr("Gêneros", "Genres") to b.optInt("genres"), tr("Energia", "Energy") to b.optInt("energy"), tr("Ritmo", "Rhythm") to b.optInt("tempo"))
    Column(Modifier.fillMaxWidth().inkPanel().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tr("Onde vocês combinam", "Where you match"), style = Type.h2)
        rows.forEachIndexed { i, (label, v) ->
            val p = remember { Animatable(0f) }
            LaunchedEffect(v) { kotlinx.coroutines.delay(60L * i); p.animateTo(v / 100f, tween(700, easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f))) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.width(76.dp))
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
                Text("${v}%", style = Type.tech.copy(color = Rize.Text, fontSize = Type.small(13)), modifier = Modifier.width(44.dp).padding(start = 8.dp))
            }
        }
    }
}

@Composable
private fun TopArtist(label: String, name: String, modifier: Modifier) {
    Column(modifier.inkPanel().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = Type.tech.copy(fontSize = Type.small(12), color = Rize.TextMuted), maxLines = 2)
        Text(name, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

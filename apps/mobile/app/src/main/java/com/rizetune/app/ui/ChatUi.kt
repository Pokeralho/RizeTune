package com.rizetune.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.App
import com.rizetune.app.data.*
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// ============================================================================ entry (tab)
/** "Conversa" tab: with a single partner it goes straight into the conversation; otherwise a list. */
@Composable
fun ChatHome() {
    val convs by Chat.conversations.collectAsState()
    val peers by Chat.peers.collectAsState()
    val open by Chat.openRequest.collectAsState()
    var current by rememberSaveable { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { Chat.refresh(); Chat.loadStickers() }
    LaunchedEffect(open) { open?.let { current = it; Chat.openRequest.value = null } }
    // only one other person on the server: open that conversation directly
    LaunchedEffect(peers, convs) {
        if (current == null) {
            val humans = peers.filter { it.username != "admin" }
            if (humans.size == 1) current = convs.firstOrNull { c -> c.peers.any { it.id == humans[0].id } }?.id ?: runCatching { Chat.conversationWith(humans[0].id) }.getOrNull()
        }
    }
    val c = current
    if (c != null) { ChatScreen(c, back = if (peers.count { it.username != "admin" } > 1) ({ current = null }) else null); return }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 18.dp), contentPadding = PaddingValues(bottom = 170.dp)) {
        item { Column(Modifier.padding(top = 18.dp, bottom = 8.dp)) { ScreenTitle(tr("Conversa", "Chat"), tr("Sua turma", "Your crew")) } }
        item { PeopleEntry(Modifier.padding(bottom = 8.dp)) }
        if (convs.isNotEmpty()) item { SectionHeader(tr("Conversas", "Chats")) }
        itemsIndexed(convs, key = { _, it -> it.id }) { i, cv ->
            Row(Modifier.fillMaxWidth().ledgerTap { current = cv.id }.padding(start = 6.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LedgerNo(i + 1, current = false)
                PeerAvatar(cv.peers.firstOrNull(), 44)
                Column(Modifier.weight(1f)) {
                    Text(cv.title, style = Type.title.copy(color = if (cv.unread > 0) Rize.Kakugan else Rize.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(cv.last?.let { (if (it.mine) tr("Você: ", "You: ") else "") + Chat.preview(it) } ?: tr("Diga oi", "Say hi"), style = Type.sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    cv.last?.let { Text(hhmm(it.createdAt), style = Type.tech.copy(fontSize = Type.small(12), color = Rize.TextMuted)) }
                    if (cv.unread > 0) Box(Modifier.defaultMinSize(minWidth = 22.dp).height(20.dp).background(Rize.KakuganBtn).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
                        Text("${cv.unread}", style = Type.tech.copy(color = Rize.OnAccent, fontSize = Type.small(12)))
                    }
                }
            }
        }
        val without = peers.filter { p -> p.username != "admin" && convs.none { c2 -> c2.peers.any { it.id == p.id } } }
        if (without.isNotEmpty()) item { SectionHeader(tr("Começar conversa", "Start a chat")) }
        items(without, key = { "p" + it.id }) { p ->
            Row(Modifier.fillMaxWidth().ledgerTap { scope.launch { runCatching { Chat.conversationWith(p.id) }.onSuccess { current = it } } }.padding(start = 6.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PeerAvatar(p, 40)
                Text(p.displayName, style = Type.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tr("Escrever", "Write"), style = Type.tech.copy(color = Rize.Kakugan))
            }
        }
        if (convs.isEmpty() && without.isEmpty()) item { EmptyNote(tr("Ninguém para conversar ainda. Chame sua turma em Amigos.", "Nobody to chat with yet. Invite your crew in Friends.")) }
    }
}

@Composable
fun PeerAvatar(p: ChatPeer?, size: Int) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Rize.KakuganBtn), contentAlignment = Alignment.Center) {
        if (p?.avatarHash != null) AsyncImage(App.instance.api.base + "/api/avatars/" + p.avatarHash, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        else Text((p?.displayName ?: "?").take(1).uppercase(), style = Type.h2.copy(color = Rize.OnAccent, fontSize = (size / 2.4).sp))
    }
}

/** Ledger row press (docs/DESIGN.md §4.10): hairline rule below; pressed = raised sheet + a 2 dp crimson tick on the left. */
internal fun Modifier.ledgerTap(onClick: () -> Unit): Modifier = composed {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    this
        .background(if (pressed) Rize.Elevated else Color.Transparent)
        .drawWithContent {
            drawContent()
            drawLine(Rize.Rule, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1.dp.toPx())
            if (pressed) drawRect(Rize.Kakugan, Offset.Zero, Size(2.dp.toPx(), size.height))
        }
        .clickable(src, null, onClick = onClick)
}

/** A dialog drawn as a selected manga panel: sheet, ink border, hard crimson offset shadow (keep 4 dp of room around it). */
internal fun Modifier.inkDialog(): Modifier =
    clip(CornerLg).background(Rize.Surface).border(1.dp, Rize.Border, CornerLg)

// ============================================================================ conversation
private val timeFmt = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
private fun hhmm(iso: String) = runCatching { timeFmt.format(Instant.parse(iso)) }.getOrDefault("")

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(convId: Int, back: (() -> Unit)?) {
    val app = App.instance
    val ctx = LocalContext.current
    val haptic = rememberHaptic()
    val scope = rememberCoroutineScope()
    val convs by Chat.conversations.collectAsState()
    val all by Chat.messages.collectAsState()
    val typing by Chat.typing.collectAsState()
    val peerRead by Chat.peerRead.collectAsState()
    val more by Chat.hasMore.collectAsState()
    val shared by Chat.sharedMedia.collectAsState()
    val conv = convs.firstOrNull { it.id == convId }
    val peer = conv?.peers?.firstOrNull()
    val list = all[convId].orEmpty()
    var text by rememberSaveable { mutableStateOf("") }
    var stickersOpen by remember { mutableStateOf(false) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val imeOpen = WindowInsets.isImeVisible
    LaunchedEffect(imeOpen) { if (imeOpen) stickersOpen = false }   // typing closes the sticker panel
    var attach by remember { mutableStateOf<Pair<Uri, Boolean>?>(null) }      // uri, isVideo
    var viewer by remember { mutableStateOf<Pair<ChatMedia, Boolean>?>(null) } // media, secure (view-once)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }

    DisposableEffect(convId) {
        Chat.visible = convId; Chat.clearNotification(convId)
        onDispose { if (Chat.visible == convId) Chat.visible = null }
    }
    LaunchedEffect(convId) { runCatching { Chat.load(convId) } }
    // notifications permission (Android 13+), asked once when the chat is first used
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    LaunchedEffect(shared) {
        shared.firstOrNull()?.let { u -> attach = u to ((ctx.contentResolver.getType(u) ?: "").startsWith("video")); Chat.sharedMedia.value = shared.drop(1) }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        u?.let { attach = it to ((ctx.contentResolver.getType(it) ?: "").startsWith("video")) }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(list.firstOrNull()?.id) { if (listState.firstVisibleItemIndex <= 2) listState.animateScrollToItem(0) }
    LaunchedEffect(listState.firstVisibleItemIndex, list.size) {
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        if (more[convId] == true && lastVisible >= list.size - 4) runCatching { Chat.load(convId, older = true) }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        // header
        Row(Modifier.fillMaxWidth().drawLedgerRule().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (back != null) IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { back() } else Spacer(Modifier.width(6.dp))
            PeerAvatar(peer, 40)
            Column(Modifier.weight(1f)) {
                Text((conv?.title ?: tr("Conversa", "Chat")), style = Type.h2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val isTyping = (typing[convId] ?: 0L) > now - 4000
                val g = peer?.let { com.rizetune.app.data.Gestures.keyFor(it.id) }?.takeIf { it.length == 1 } ?: "L"
                if (isTyping) LiveMark(tr("Digitando…", "Typing…"))
                else Text(tr("Desenhe $g com 2 dedos para mandar a música", "Draw $g with 2 fingers to send the song"), style = Type.tech.copy(color = Rize.TextMuted, fontSize = Type.small(12)), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val nav = LocalNav.current
            IconBtn(Ico.Plus, tr("Amigos e gestos", "Friends and gestures"), tint = Rize.Kakugan) { nav.go(Route.People) }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, reverseLayout = true, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom)) {   // newest next to the composer, like WhatsApp
            items(list, key = { it.id }) { m ->
                Bubble(m, read = m.mine && !m.pending && (peerRead[convId] ?: 0L) >= m.id, onOpen = { media, secure -> viewer = media to secure })
            }
            if (list.isEmpty()) item { EmptyState(tr("Mandem fotos, vídeos, áudios, figurinhas…\nou desenhe um L com dois dedos para mandar a música que está tocando", "Send photos, videos, voice messages, stickers…\nor draw an L with two fingers to send the song that is playing")) }
        }
        // composer
        val ime = WindowInsets.isImeVisible
        val playing = App.instance.hub.ui.collectAsState().value.track != null
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = if (ime) 8.dp else if (playing) 160.dp else 92.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.weight(1f).clip(Corner).background(Rize.Surface).border(1.5.dp, if (text.isNotEmpty()) Rize.Text.copy(alpha = 0.6f) else Rize.Border, Corner).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Ico.Smile, tr("Figurinhas", "Stickers"), tint = if (stickersOpen) Rize.Kakugan else Rize.TextSecondary) {
                    if (!stickersOpen) { focus.clearFocus(); keyboard?.hide() }   // the panel replaces the keyboard
                    stickersOpen = !stickersOpen
                }
                Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                    if (text.isEmpty()) Text(tr("Mensagem", "Message"), style = Type.body.copy(color = Rize.TextMuted))
                    BasicTextField(text, { text = it; Chat.typing(convId) }, textStyle = Type.body, cursorBrush = SolidColor(Rize.Kakugan), maxLines = 5, modifier = Modifier.fillMaxWidth())
                }
                IconBtn(Ico.Image, tr("Foto ou vídeo", "Photo or video"), tint = Rize.TextSecondary) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
            }
            if (text.isNotBlank()) Box(Modifier.size(48.dp).clip(Corner).background(Rize.KakuganBtn).clickable { haptic(Haptic.Light); Chat.sendText(convId, text.trim()); text = "" }, contentAlignment = Alignment.Center) {
                Icon(Ico.Send, tr("Enviar", "Send"), tint = Rize.OnAccent, modifier = Modifier.size(22.dp))
            } else VoiceButton(convId)
        }
    }
    AnimatedVisibility(stickersOpen, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        Box(Modifier.fillMaxSize().clickable(indication = null, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }) { stickersOpen = false }, contentAlignment = Alignment.BottomCenter) {
            StickerPanel(onPick = { s -> haptic(Haptic.Light); Chat.sendSticker(convId, s); stickersOpen = false })
        }
    }
    attach?.let { (u, video) -> AttachDialog(u, video, onDismiss = { attach = null }) { once, caption -> Chat.sendMedia(ctx, convId, u, if (video) "video" else "image", once, null, caption); attach = null } }
    viewer?.let { (media, secure) -> MediaViewer(media, secure) { viewer = null } }
}

// ============================================================================ bubbles
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: ChatMessage, read: Boolean, onOpen: (ChatMedia, Boolean) -> Unit) {
    val app = App.instance
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()
    var menu by remember { mutableStateOf(false) }
    val align = if (m.mine) Alignment.End else Alignment.Start
    // ink panels, not bubbles: theirs = sheet + ink border; mine = raised sheet + a 2 dp crimson tick on the right edge
    val bg = if (m.mine) Rize.Elevated else Rize.Surface
    val bare = (m.kind == "sticker" || ((m.kind == "image" || m.kind == "video") && !m.viewOnce)) && !m.deleted
    Column(Modifier.fillMaxWidth(), horizontalAlignment = align) {
        Box {
            Column(Modifier.widthIn(max = 290.dp).then(if (bare) Modifier else Modifier.clip(Corner).background(bg).border(1.5.dp, if (m.mine) Rize.Text.copy(alpha = 0.32f) else Rize.Border, Corner)
                    .drawWithContent { drawContent(); if (m.mine) drawRect(Rize.Kakugan, Offset(size.width - 2.dp.toPx(), 0f), Size(2.dp.toPx(), size.height)) })
                .combinedClickable(onClick = {
                    when {
                        m.failed -> Chat.retry(ctx, m)
                        m.viewOnce && m.canOpen -> scope.launch { runCatching { Chat.openOnce(m.id) }.onSuccess { onOpen(it, true) }.onFailure { app.store.toast.tryEmit(it.message ?: tr("erro", "error")) } }
                        m.media != null && (m.kind == "image" || m.kind == "video") -> onOpen(m.media, false)
                        m.kind == "track" && m.track != null -> app.hub.playContext(listOf(m.track), 0, both("Da conversa", "From the chat"))
                        m.kind == "playlist" && m.playlist != null -> nav.go(Route.Playlist(m.playlist.id))
                    }
                }, onLongClick = { haptic(Haptic.Detent); menu = true })
                .padding(start = if (bare) 0.dp else 12.dp, end = if (bare) 0.dp else 14.dp, top = if (bare) 0.dp else 10.dp, bottom = if (bare) 0.dp else 10.dp)) {
                when {
                    m.deleted -> Text(tr("Mensagem apagada", "Message deleted"), style = Type.tech.copy(color = Rize.TextMuted))
                    m.viewOnce -> OnceBody(m)
                    m.kind == "text" -> Text(chatText(m.body ?: ""), style = Type.body)
                    m.kind == "sticker" -> AsyncImage(m.media?.url ?: m.localUri, tr("Figurinha", "Sticker"), Modifier.size(150.dp))
                    m.kind == "image" -> MediaThumb(m, video = false)
                    m.kind == "video" -> MediaThumb(m, video = true)
                    m.kind == "audio" -> VoiceBubble(m)
                    m.kind == "track" -> TrackCard(m)
                    m.kind == "playlist" -> PlaylistCard(m)
                }
                if (!m.deleted && m.body != null && m.kind != "text") Text(m.body, style = Type.body, modifier = Modifier.padding(top = 6.dp, start = if (bare) 4.dp else 0.dp))
            }
            DropdownMenu(menu, { menu = false }, containerColor = Rize.Elevated, shape = Corner) {
                if (!m.mine && (m.kind == "sticker" || (m.kind == "image" && !m.viewOnce)) && !m.deleted)
                    DropdownMenuItem({ Text(tr("Salvar como figurinha", "Save as sticker")) }, { menu = false; scope.launch { runCatching { Chat.stickerFromMessage(m.id) }.onSuccess { app.store.toast.tryEmit(tr("Figurinha salva", "Sticker saved")) } } })
                if (m.kind == "text" && m.body != null) DropdownMenuItem({ Text(tr("Copiar", "Copy")) }, {
                    menu = false
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("msg", chatText(m.body)))
                })
                if (m.mine && !m.pending && !m.deleted) DropdownMenuItem({ Text(tr("Apagar para todos", "Delete for everyone"), color = Rize.Error) }, { menu = false; scope.launch { runCatching { Chat.delete(m.id) } } })
            }
        }
        Row(Modifier.padding(horizontal = 2.dp, vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val meta = Type.tech.copy(fontSize = Type.small(12), color = Rize.TextMuted)
            when {
                m.failed -> Text(tr("Não enviou · toque para tentar de novo", "Not sent · tap to try again"), style = meta.copy(color = Rize.Error))
                m.pending -> Text(m.progress?.let { tr("Enviando ${(it * 100).toInt()}%", "Sending ${(it * 100).toInt()}%") } ?: tr("Enviando…", "Sending…"), style = meta)
                else -> {
                    Text(hhmm(m.createdAt), style = meta)
                    if (m.mine) Text(if (read) tr("· lida", "· read") else tr("· enviada", "· sent"), style = meta.copy(color = if (read) Rize.Kakugan else Rize.TextMuted))
                }
            }
        }
    }
}

@Composable
private fun OnceBody(m: ChatMessage) {
    val video = m.kind == "video"
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) {
        Box(Modifier.size(34.dp).clip(Corner).background(if (m.canOpen) Rize.KakuganBtn else Rize.Void).border(1.5.dp, if (m.canOpen) Rize.Kakugan else Rize.Border, Corner), contentAlignment = Alignment.Center) {
            Icon(Ico.Once, null, tint = if (m.canOpen) Rize.OnAccent else Rize.TextMuted, modifier = Modifier.size(20.dp))
        }
        Column {
            Text(if (video) tr("Vídeo", "Video") else tr("Foto", "Photo"), style = Type.title)
            Text(when {
                m.pending -> tr("Visualização única", "View once")
                m.canOpen -> tr("Toque para abrir · só uma vez", "Tap to open · only once")
                m.mine -> if (m.opened) tr("Aberta", "Opened") else tr("Visualização única · enviada", "View once · sent")
                else -> tr("Aberta", "Opened")
            }, style = Type.tech.copy(color = if (m.canOpen) Rize.Kakugan else Rize.TextMuted, fontSize = Type.small(12)))
        }
    }
}

@Composable
private fun MediaThumb(m: ChatMessage, video: Boolean) {
    val md = m.media
    val ratio = (md?.w ?: 4).toFloat() / (md?.h ?: 3).coerceAtLeast(1)
    Box(Modifier.width(240.dp).aspectRatio(ratio.coerceIn(0.56f, 1.8f)).clip(Corner).background(Rize.Elevated).border(1.5.dp, Rize.Border, Corner), contentAlignment = Alignment.Center) {
        AsyncImage(if (video) md?.posterUrl ?: m.localUri else md?.url ?: m.localUri, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        if (video) Box(Modifier.size(52.dp).clip(Corner).background(Color(0x99000000)), contentAlignment = Alignment.Center) { Icon(Ico.Play, tr("Assistir", "Watch"), tint = Bone, modifier = Modifier.size(26.dp)) }
        if (video && md?.durationMs != null) Text(fmt(md.durationMs), style = Type.tech.copy(color = Bone), modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp))
        m.progress?.let { p ->
            // upload progress: a crimson rule along the bottom edge + the percentage in Rajdhani (no spinner)
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(p.coerceIn(0f, 1f)).height(3.dp).background(Rize.KakuganBtn))
            Text("${(p * 100).toInt()}%", style = Type.tech.copy(color = Bone, fontSize = Type.small(13)), modifier = Modifier.background(Color(0x99000000)).padding(horizontal = 8.dp, vertical = 4.dp))
        }
    }
}

@Composable
private fun TrackCard(m: ChatMessage) {
    val t = m.track ?: return Text(tr("Música indisponível", "Song unavailable"), style = Type.sub)
    val ui by App.instance.hub.ui.collectAsState()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Cover(t.album.coverHash, 512, Modifier.size(60.dp).border(1.dp, Rize.Kakugan, Corner))
        Column(Modifier.widthIn(max = 170.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Mark(Rize.Kakugan, 6.dp)
                Text(if (m.mine) tr("Você mandou", "You sent") else tr("Ouve essa", "Listen to this"), style = Type.tech.copy(color = Rize.Kakugan, fontSize = Type.small(12)))
            }
            Text(t.title, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(t.artist.label, style = Type.tech, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(40.dp).clip(Corner).background(Rize.KakuganBtn), contentAlignment = Alignment.Center) {
            Icon(if (ui.track?.id == t.id && ui.playing) Ico.Pause else Ico.Play, tr("Tocar", "Play"), tint = Rize.OnAccent, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun PlaylistCard(m: ChatMessage) {
    val p = m.playlist ?: return Text(tr("Playlist indisponível", "Playlist unavailable"), style = Type.sub)
    val app = App.instance
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(64.dp).clip(Corner).background(Rize.Surface).border(1.dp, Rize.Border, Corner)) {
                if (p.covers.size >= 4) Column { for (r in 0..1) Row(Modifier.weight(1f)) { for (c in 0..1) Cover(p.covers[r * 2 + c], 128, Modifier.weight(1f).fillMaxHeight(), androidx.compose.ui.graphics.RectangleShape) } }
                else Cover(p.covers.firstOrNull(), 512, Modifier.matchParentSize(), androidx.compose.ui.graphics.RectangleShape)
            }
            Column(Modifier.widthIn(max = 180.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Mark(Rize.Kakugan, 6.dp)
                    Text("Playlist", style = Type.tech.copy(color = Rize.Kakugan, fontSize = Type.small(12)))
                }
                Text(p.name, style = Type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(tr("${plural(p.trackCount, "faixa", "faixas")} · de ${p.owner}", "${plural(p.trackCount, "song", "songs")} · by ${p.owner}"), style = Type.tech, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton(tr("Abrir", "Open"), color = Rize.Text) { nav.go(Route.Playlist(p.id)) }
            if (!m.mine) GhostButton(tr("Salvar cópia", "Save a copy"), color = Rize.Kakugan) { scope.launch { runCatching { Chat.copyPlaylist(p.id) }.onSuccess { id -> app.store.toast.tryEmit(tr("Playlist salva na sua biblioteca", "Playlist saved to your library")); nav.go(Route.Playlist(id)) }.onFailure { app.store.toast.tryEmit(it.message ?: tr("Não consegui salvar a playlist", "Couldn't save the playlist")) } } }
        }
    }
}

// ============================================================================ voice notes
/** Separate player for voice notes; the music ducks underneath instead of stopping. */
object VoicePlayer {
    val current = mutableStateOf<Long?>(null)
    val playing = mutableStateOf(false)
    val progress = mutableFloatStateOf(0f)
    private var player: ExoPlayer? = null
    private fun get(): ExoPlayer = player ?: ExoPlayer.Builder(App.instance).build().also { p ->
        player = p
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing.value = isPlaying; if (!isPlaying) unduck() else duck() }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) { current.value = null; progress.floatValue = 0f; unduck() } }
        })
        App.instance.scope.launch { while (true) { delay(100); if (p.isPlaying) progress.floatValue = (p.currentPosition.toFloat() / p.duration.coerceAtLeast(1)).coerceIn(0f, 1f) } }
    }
    // through PlayerHub's own volume mix: writing exo.volume here was undone by fades and restored a stale level
    private fun duck() = App.instance.hub.duck(true)
    private fun unduck() = App.instance.hub.duck(false)
    fun toggle(id: Long, url: String) {
        val p = get()
        if (current.value == id) { if (p.isPlaying) p.pause() else p.play(); return }
        current.value = id; progress.floatValue = 0f
        p.setMediaItem(MediaItem.fromUri(url)); p.prepare(); p.play()
    }
}

@Composable
private fun VoiceBubble(m: ChatMessage) {
    val cur by VoicePlayer.current
    val playing by VoicePlayer.playing
    val prog by VoicePlayer.progress
    val mine = cur == m.id
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.width(230.dp)) {
        Box(Modifier.size(40.dp).clip(Corner).background(Rize.KakuganBtn).clickable(enabled = m.media != null) { m.media?.let { VoicePlayer.toggle(m.id, it.url) } }, contentAlignment = Alignment.Center) {
            if (m.pending) Countdown(compact = true, color = Rize.OnAccent)
            else Icon(if (mine && playing) Ico.Pause else Ico.Play, tr("Ouvir", "Listen"), tint = Rize.OnAccent, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f)) {
            // pseudo-waveform: deterministic bars from the message id, filled as it plays
            Row(Modifier.fillMaxWidth().height(26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                val n = 26; val seed = m.id
                for (i in 0 until n) {
                    val h = 0.25f + (((seed * 31 + i * 17) % 13).toFloat().let { if (it < 0) -it else it } / 13f) * 0.75f
                    Box(Modifier.weight(1f).fillMaxHeight(h).background(if (mine && i < prog * n) Rize.Kakugan else Rize.Text.copy(alpha = 0.22f)))
                }
            }
            Text(m.media?.durationMs?.let { fmt(it) } ?: tr("Áudio", "Audio"), style = Type.tech.copy(fontSize = Type.small(12)))
        }
    }
}

/** Hold to record, release to send, slide ← to cancel. */
@Composable
private fun VoiceButton(convId: Int) {
    val ctx = LocalContext.current
    val app = App.instance
    val haptic = rememberHaptic()
    var recording by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) app.store.toast.tryEmit(tr("Pronto! Segure o microfone para gravar", "All set! Hold the microphone to record")) }
    LaunchedEffect(recording) { while (recording) { elapsed = System.currentTimeMillis() - startedAt; delay(100) } }
    val scale by animateFloatAsState(if (recording) 1.35f else 1f, label = "mic")
    Box(contentAlignment = Alignment.CenterEnd) {
        if (recording) Row(Modifier.offset(x = (-64).dp).clip(Corner).background(Rize.Elevated).border(1.5.dp, Rize.Border, Corner).padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).background(if (cancelling) Rize.TextMuted else Rize.Kakugan))
            Text(fmt(elapsed), style = Type.tech.copy(color = Rize.Text))
            Text(if (cancelling) tr("Solte para cancelar", "Release to cancel") else tr("‹ Deslize para cancelar", "‹ Slide to cancel"), style = Type.tech.copy(color = Rize.TextMuted), maxLines = 1)
        }
        Box(Modifier.size(48.dp).graphicsLayer { scaleX = scale; scaleY = scale }.clip(Corner).background(Rize.KakuganBtn)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { perm.launch(Manifest.permission.RECORD_AUDIO); return@awaitEachGesture }
                    val file = File(ctx.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
                    val rec = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()).apply {
                        setAudioSource(MediaRecorder.AudioSource.MIC); setOutputFormat(MediaRecorder.OutputFormat.MPEG_4); setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                        setAudioEncodingBitRate(96_000); setAudioSamplingRate(44_100); setOutputFile(file.absolutePath)
                    }
                    val ok = runCatching { rec.prepare(); rec.start() }.isSuccess
                    if (!ok) { rec.release(); file.delete(); return@awaitEachGesture }
                    haptic(Haptic.Detent); recording = true; cancelling = false; startedAt = System.currentTimeMillis()
                    // the gesture is cancelled if the screen goes away mid-recording: the mic must still be released
                    var released = false
                    try {
                        var dx = 0f
                        while (true) {
                            val ev = awaitPointerEvent(); val ch = ev.changes.firstOrNull() ?: break
                            dx += ch.positionChange().x; cancelling = dx < -140f
                            if (!ch.pressed) break
                        }
                        val dur = System.currentTimeMillis() - startedAt
                        val stopped = runCatching { rec.stop() }.isSuccess // fails when nothing was captured
                        rec.release(); released = true; recording = false
                        if (cancelling || dur < 700 || !stopped) { file.delete(); if (dur < 700 && !cancelling) app.store.toast.tryEmit(tr("Segure o microfone para gravar", "Hold the microphone to record")) }
                        else { haptic(Haptic.Success); Chat.sendMedia(ctx, convId, Uri.fromFile(file), "audio", false, dur) }
                    } finally {
                        if (!released) { runCatching { rec.stop() }; rec.release(); file.delete(); recording = false }
                    }
                }
            }, contentAlignment = Alignment.Center) {
            Icon(Ico.Mic, tr("Segure para gravar", "Hold to record"), tint = Rize.OnAccent, modifier = Modifier.size(22.dp))
        }
    }
}

// ============================================================================ stickers
/** WhatsApp keeps every sticker it has seen here (one file per received copy). */
private val WA_DIRS = listOf("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Stickers", "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Stickers")

private var waCache: List<File>? = null
/** Instant listing (newest first), then refined: exact duplicates removed (same size + first 4 KB). Cached for the session. */
private suspend fun whatsappStickers(onQuick: (List<File>) -> Unit): List<File> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    waCache?.let { return@withContext it }
    val root = android.os.Environment.getExternalStorageDirectory()
    val files = WA_DIRS.flatMap { d -> File(root, d).listFiles { f -> f.isFile && f.name.endsWith(".webp", true) }?.toList().orEmpty() }.sortedByDescending { it.lastModified() }
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { onQuick(files) }
    val seen = HashSet<String>(); val out = ArrayList<File>()
    val buf = ByteArray(4096)
    for (f in files) {
        val key = runCatching { f.inputStream().use { val n = it.read(buf); f.length().toString() + ":" + java.util.Arrays.hashCode(buf.copyOf(maxOf(n, 0))) } }.getOrNull() ?: continue
        if (seen.add(key)) out.add(f)
    }
    out.also { waCache = it }
}

private fun hasAllFiles() = Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager()

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickerPanel(onPick: (Sticker) -> Unit) {
    val ctx = LocalContext.current
    val app = App.instance
    val scope = rememberCoroutineScope()
    val list by Chat.stickers.collectAsState()
    var tab by rememberSaveable { mutableStateOf("mine") }
    var adding by remember { mutableIntStateOf(0) }
    var wa by remember { mutableStateOf<List<File>?>(null) }
    var allowed by remember { mutableStateOf(hasAllFiles()) }
    // re-check after coming back from the system settings screen
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { allowed = hasAllFiles(); onPauseOrDispose { } }
    LaunchedEffect(tab, allowed) { if (tab == "wa" && allowed && wa == null) wa = whatsappStickers { quick -> if (wa == null) wa = quick } }
    val importMany: (List<Uri>) -> Unit = { uris ->
        if (uris.isNotEmpty()) scope.launch {
            adding = uris.size; var ok = 0
            for (u in uris) { runCatching { Chat.addSticker(ctx, u) }.onSuccess { ok++ }; adding-- }
            app.store.toast.tryEmit(if (ok > 0) plural(ok, tr("figurinha salva", "sticker saved"), tr("figurinhas salvas", "stickers saved")) else tr("Não consegui importar", "Couldn't import"))
        }
    }
    val fromGallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(30)) { importMany(it) }
    Column(Modifier.fillMaxWidth().height(560.dp).padding(bottom = 150.dp).background(Rize.Surface)
        .border(1.5.dp, Rize.Text.copy(alpha = 0.6f), Corner).clickable(enabled = false) {}.padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MChip(tr("Minhas", "Mine"), tab == "mine") { tab = "mine" }
            MChip("WhatsApp", tab == "wa", Rize.Ok) { tab = "wa" }
            Spacer(Modifier.weight(1f))
            if (adding > 0) Text(tr("Salvando $adding…", "Saving $adding…"), style = Type.tech.copy(color = Rize.Kakugan))
            else if (tab == "mine") GhostButton(tr("Da galeria", "From gallery"), color = Rize.Kakugan) { fromGallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        }
        if (tab == "mine") {
            if (list.isEmpty()) EmptyNote(tr("Suas figurinhas ficam aqui, salvas no servidor. Na aba WhatsApp, as que você mandar entram aqui sozinhas.", "Your stickers live here, saved on the server. The ones you send from the WhatsApp tab are added on their own."))
            LazyVerticalGrid(GridCells.Adaptive(76.dp), Modifier.fillMaxSize().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(list, key = { it.id }) { s ->
                    var menu by remember { mutableStateOf(false) }
                    Box(Modifier.aspectRatio(1f).clip(Corner).combinedClickable(onClick = { onPick(s) }, onLongClick = { menu = true })) {
                        AsyncImage(s.url, tr("Figurinha", "Sticker"), Modifier.fillMaxSize().padding(4.dp))
                        DropdownMenu(menu, { menu = false }, containerColor = Rize.Elevated, shape = Corner) { DropdownMenuItem({ Text(tr("Remover figurinha", "Remove sticker")) }, { menu = false; scope.launch { runCatching { Chat.deleteSticker(s.id) } } }) }
                    }
                }
            }
        } else if (!allowed) {
            Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(tr("Para ler as figurinhas do WhatsApp direto do celular, o Android pede que você libere “Acesso a todos os arquivos” para a RizeTune (uma vez só).", "To read WhatsApp stickers straight from your phone, Android needs you to allow “All files access” for RizeTune (just once)."), style = Type.sub)
                AccentButton(tr("Liberar acesso", "Allow access")) {
                    runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }
                        .onFailure { ctx.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                }
            }
        } else {
            val files = wa
            if (files == null) Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Countdown() }
            else if (files.isEmpty()) EmptyNote(tr("Nenhuma figurinha encontrada no WhatsApp deste celular.", "No WhatsApp stickers found on this phone."))
            else {
                Text(tr("${plural(files.size, "figurinha", "figurinhas")} · toque para mandar", "${plural(files.size, "sticker", "stickers")} · tap to send"), style = Type.tech, modifier = Modifier.padding(top = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                LazyVerticalGrid(GridCells.Adaptive(76.dp), Modifier.fillMaxSize().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(files, key = { it.absolutePath }) { f ->
                        var busy by remember { mutableStateOf(false) }
                        Box(Modifier.aspectRatio(1f).clip(Corner).clickable(enabled = !busy) {
                            busy = true
                            scope.launch {
                                runCatching { Chat.addSticker(ctx, Uri.fromFile(f)) }.onSuccess { onPick(it) }.onFailure { app.store.toast.tryEmit(tr("Não consegui: ${it.message}", "Couldn't do it: ${it.message}")) }
                                busy = false
                            }
                        }, contentAlignment = Alignment.Center) {
                            AsyncImage(coil3.request.ImageRequest.Builder(ctx).data(f).size(192).build(), tr("Figurinha", "Sticker"), Modifier.fillMaxSize().padding(4.dp))
                            if (busy) Countdown(compact = true)
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================ attach + viewer
@Composable
private fun AttachDialog(uri: Uri, video: Boolean, onDismiss: () -> Unit, onSend: (Boolean, String?) -> Unit) {
    var once by remember { mutableStateOf(false) }
    var caption by remember { mutableStateOf("") }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Ico.Close, tr("Cancelar", "Cancel"), tint = Bone) { onDismiss() }
                Spacer(Modifier.weight(1f))
                Row(Modifier.clickable { once = !once }.clip(Corner).background(if (once) Rize.KakuganBtn else Color.Transparent).border(1.5.dp, if (once) Rize.Kakugan else Bone.copy(alpha = 0.3f), Corner).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Ico.Once, null, tint = if (once) Rize.OnAccent else Bone, modifier = Modifier.size(18.dp))
                    Text(if (once) tr("Visualização única", "View once") else tr("Ver uma vez?", "View once?"), style = Type.tech.copy(color = if (once) Rize.OnAccent else Bone), maxLines = 1)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (video) VideoPlayer(uri.toString(), autoplay = false) else AsyncImage(uri, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            if (once) Text(tr("Só pode ser aberta uma vez. Depois some do servidor.", "It can only be opened once. Then it is gone from the server."), style = Type.tech.copy(color = Ink.Kakugan), modifier = Modifier.padding(horizontal = 16.dp))
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f).clip(Corner).background(Color(0x22FFFFFF)).border(1.5.dp, Bone.copy(alpha = 0.22f), Corner).padding(horizontal = 16.dp, vertical = 14.dp)) {
                    if (caption.isEmpty()) Text(tr("Legenda…", "Caption…"), style = Type.body.copy(color = Color(0x88FFFFFF)))
                    BasicTextField(caption, { caption = it }, textStyle = Type.body.copy(color = Bone), cursorBrush = SolidColor(Bone), maxLines = 3)
                }
                Box(Modifier.size(52.dp).clip(Corner).background(Ink.Kakugan).clickable { onSend(once, caption.ifBlank { null }) }, contentAlignment = Alignment.Center) {
                    Icon(Ico.Send, tr("Enviar", "Send"), tint = Rize.OnAccent, modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}

@Composable
private fun MediaViewer(media: ChatMedia, secure: Boolean, onClose: () -> Unit) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(secure) {
            if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)   // no screenshots / screen recording of view-once media
            onDispose { }
        }
        var scale by remember { mutableFloatStateOf(1f) }
        var off by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            if (media.mime.startsWith("video")) VideoPlayer(media.url, autoplay = true)
            else AsyncImage(media.url, null, Modifier.fillMaxSize().pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ -> scale = (scale * zoom).coerceIn(1f, 5f); off = if (scale > 1f) off + pan else androidx.compose.ui.geometry.Offset.Zero }
            }.graphicsLayer { scaleX = scale; scaleY = scale; translationX = off.x; translationY = off.y }, contentScale = ContentScale.Fit)
            Row(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Ico.Close, tr("Fechar", "Close"), tint = Bone) { onClose() }
                if (secure) LiveMark(tr("Visualização única · some ao fechar", "View once · gone when you close it"), color = Ink.Kakugan)
            }
        }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class) // PlayerView.setShowBuffering
private fun VideoPlayer(url: String, autoplay: Boolean) {
    val ctx = LocalContext.current
    val hub = App.instance.hub
    val player = remember { ExoPlayer.Builder(ctx).build().apply { setMediaItem(MediaItem.fromUri(url)); prepare(); playWhenReady = autoplay } }
    DisposableEffect(Unit) {
        val wasPlaying = hub.exo.isPlaying
        if (autoplay && wasPlaying) hub.holdForOverlay() // a bare pause was undone by the Jam sync tick
        onDispose { player.release(); if (autoplay && wasPlaying) hub.releaseOverlay() }
    }
    AndroidView({ PlayerView(it).apply { this.player = player; useController = true; setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING) } }, Modifier.fillMaxSize())
}

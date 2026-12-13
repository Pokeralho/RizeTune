package com.rizetune.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.rizetune.app.App
import com.rizetune.app.data.Chat
import com.rizetune.app.data.ChatPeer
import com.rizetune.app.data.Gestures
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** Someone you invited (with their one-time password while it's fresh) */
private data class Invite(val id: Int, val username: String, val name: String, val joined: Boolean, val password: String? = null)

private fun JSONObject.toInvite() = Invite(getInt("id"), optString("username"), optString("displayName", optString("username")), optBoolean("joined"), optString("password").takeIf { it.isNotEmpty() })

// ============================================================================ sharing helpers
object Invites {
    /** Names go inside WhatsApp formatting: drop the markers (* _ ~ `), control chars and line breaks so nothing breaks the layout. */
    fun clean(s: String) = s.replace(Regex("[*_~`>\\p{Cntrl}\\u200B-\\u200F\\u2028-\\u202E]"), " ").replace(Regex("\\s+"), " ").trim().take(40)

    /** Same text as the web (social.js): WhatsApp bold/monospace, links on their own line so they stay tappable. */
    fun message(name: String, username: String, password: String): String {
        val app = App.instance
        val base = app.session.server.trimEnd('/')
        val me = clean(ProfileStore.profile.value?.displayName?.takeIf { it.isNotBlank() } ?: app.session.user?.username ?: "Alguém")
        // generic for any self-hosted server: the server address comes from this session, the app from the public releases
        return listOf(
            "*RizeTune* · convite",
            "",
            "Oi, ${clean(name)}! *$me* te convidou para um servidor RizeTune — música auto-hospedada, só da nossa turma.",
            "",
            "*1. Baixe o app* (Android, Windows, Linux e Mac)",
            "https://github.com/Pokeralho/RizeTune/releases/latest",
            "",
            "*2. Servidor* (cole no app ao entrar)",
            base,
            "",
            "*3. Seu acesso*",
            "Usuário: ```${clean(username)}```",
            "Senha: ```${password.filter { it.isLetterOrDigit() || it == '-' }}```",
            "",
            "_Depois de entrar, troque a senha em Anteiku → Ajustes._",
        ).joinToString("\n")
    }

    /** The installed APK, copied where the FileProvider can hand it to WhatsApp. */
    private suspend fun apkUri(ctx: Context): Uri = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "Radio-Rize.apk")
        val src = File(ctx.applicationInfo.sourceDir)
        if (!out.exists() || out.length() != src.length()) src.copyTo(out, overwrite = true)
        FileProvider.getUriForFile(ctx, ctx.packageName + ".files", out)
    }

    /** WhatsApp first (normal, then Business), the system sheet if neither is installed. */
    suspend fun whatsapp(ctx: Context, text: String, withApk: Boolean = false) {
        val apk = if (withApk) apkUri(ctx) else null
        val base = Intent(Intent.ACTION_SEND).apply {
            if (apk != null) { type = "application/vnd.android.package-archive"; putExtra(Intent.EXTRA_STREAM, apk); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            else type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            try { ctx.startActivity(Intent(base).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: ActivityNotFoundException) {}
        }
        ctx.startActivity(Intent.createChooser(base, "Enviar convite").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun copy(ctx: Context, text: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Convite RizeTune", text))
    }
}

// ============================================================================ screen
@Composable
fun PeopleScreen() {
    val app = App.instance
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val peers by Chat.peers.collectAsState()
    val bindings by Gestures.bindings
    var invites by remember { mutableStateOf<List<Invite>>(emptyList()) }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var fresh by remember { mutableStateOf<Invite?>(null) }          // the credentials card
    var picking by remember { mutableStateOf<ChatPeer?>(null) }      // gesture picker
    suspend fun reload() { runCatching { app.api.invites().map { it.toInvite() } }.onSuccess { invites = it }; Chat.refresh() }
    LaunchedEffect(Unit) { reload() }
    val people = peers.filter { it.username != "admin" }
    val invitedIds = invites.associateBy { it.id }

    fun create() {
        val n = name.trim(); if (n.isEmpty() || busy) return
        busy = true
        scope.launch {
            runCatching { app.api.createInvite(n).toInvite() }
                .onSuccess { fresh = it; name = ""; reload() }
                .onFailure { app.store.toast.tryEmit(it.message ?: "Não deu pra criar o convite") }
            busy = false
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            IconBtn(Ico.Back, "Voltar", tint = Rize.Text) { nav.back() }
            ChapterHeader("05", "Amigos", "Amigos & gestos", "友")
        }
        item {
            Panel {
                Text("Chamar alguém", style = Type.h2)
                Text("Crie a conta e mande tudo numa mensagem só: o app, o usuário e a senha.", style = Type.sub)
                OutlinedTextField(name, { name = it.take(40) }, singleLine = true, label = { Text("NOME", style = Type.tech) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { create() }), colors = fieldColors(), modifier = Modifier.fillMaxWidth())
                AccentButton(if (busy) "Criando…" else "Criar convite", Modifier.fillMaxWidth()) { create() }
            }
        }
        item {
            Column(Modifier.padding(top = 8.dp)) {
                SectionHeader("Pessoas")
                Text("Desenhe a letra com DOIS dedos em qualquer tela e a música que está tocando vai direto pra essa pessoa.", style = Type.sub, modifier = Modifier.padding(bottom = 4.dp))
            }
        }
        if (people.isEmpty()) item { KanjiEmpty("Ninguém por aqui ainda — chame alguém aí em cima.", "友") }
        itemsIndexed(people, key = { _, it -> it.id }) { i, p ->
            val inv = invitedIds[p.id]
            PersonRow(i + 1, p, inv, Gestures.keyFor(p.id).also { bindings.size },
                onGesture = { picking = p },
                onChat = { scope.launch { runCatching { Chat.conversationWith(p.id) }.onSuccess { Chat.openRequest.value = it; nav.tab(Route.Chats) } } },
                onReset = inv?.let { { scope.launch { runCatching { app.api.resetInvite(it.id).toInvite() }.onSuccess { r -> fresh = r.copy(joined = it.joined) }.onFailure { e -> app.store.toast.tryEmit(e.message ?: "erro") } } } })
        }
    }

    fresh?.let { inv ->
        InviteSheet(inv,
            onWhatsApp = { withApk -> scope.launch { runCatching { Invites.whatsapp(ctx, Invites.message(inv.name, inv.username, inv.password!!), withApk) }.onFailure { app.store.toast.tryEmit("Não abriu o WhatsApp: ${it.message}") } } },
            onCopy = { Invites.copy(ctx, Invites.message(inv.name, inv.username, inv.password!!)); app.store.toast.tryEmit("Convite copiado") },
            onGesture = { fresh = null; picking = peers.firstOrNull { it.id == inv.id } ?: ChatPeer(inv.id, inv.username, inv.name, null) },
            onClose = { fresh = null })
    }
    picking?.let { p -> GesturePicker(p, onClose = { picking = null }) }
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().clip(androidx.compose.ui.graphics.RectangleShape).inkPanel().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(focusedBorderColor = Rize.Text.copy(alpha = 0.6f), unfocusedBorderColor = Rize.Border, focusedLabelColor = Rize.Kakugan, cursorColor = Rize.Kakugan)

@Composable
private fun PersonRow(n: Int, p: ChatPeer, inv: Invite?, gesture: String?, onGesture: () -> Unit, onChat: () -> Unit, onReset: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().ledgerTap(onChat).padding(start = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LedgerNo(n, current = false)
        PeerAvatar(p, 40)
        Column(Modifier.weight(1f)) {
            Text(p.displayName, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val status = when { inv == null -> "@${p.username}"; inv.joined -> "@${p.username} · convidado por você"; else -> "@${p.username} · ainda não entrou" }
            Text(status.uppercase(), style = Type.tech.copy(fontSize = 11.sp, color = if (inv != null && !inv.joined) Rize.Kakugan else Rize.TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onReset != null) Text("NOVA SENHA", style = Type.tech.copy(color = Rize.TextMuted, fontSize = 11.sp), maxLines = 1, modifier = Modifier.border(1.dp, Rize.Border).clickable(onClick = onReset).padding(horizontal = 8.dp, vertical = 6.dp))
        GestureChip(gesture, onGesture)
    }
}

/** The bound gesture drawn as a tiny glyph — or a dashed "+" slot when there's none. */
@Composable
fun GestureChip(key: String?, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.94f else 1f, spring(stiffness = 900f), label = "chip")
    val shape = key?.let { Gestures.shape(it) }
    Box(Modifier.size(44.dp).scale(s)
        .background(if (shape != null) Rize.KakuganDeep else Color.Transparent)
        .border(1.5.dp, if (shape != null) Rize.Kakugan else Rize.Border)
        .clickable(interactionSource = src, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        if (shape != null) GestureGlyph(shape, Modifier.size(26.dp), Rize.Kakugan, 2.6.dp) else Text("+", style = Type.h2.copy(color = Rize.TextMuted))
    }
}

/** A stroke fitted into its box, with a dot where it starts (so you know which way to draw it). */
@Composable
fun GestureGlyph(shape: List<Offset>, modifier: Modifier, color: Color, width: Dp = 3.dp) {
    Canvas(modifier) {
        if (shape.size < 2) return@Canvas
        val x0 = shape.minOf { it.x }; val x1 = shape.maxOf { it.x }; val y0 = shape.minOf { it.y }; val y1 = shape.maxOf { it.y }
        val k = minOf(size.width / maxOf(x1 - x0, 1e-3f), size.height / maxOf(y1 - y0, 1e-3f)) * 0.86f
        val off = Offset((size.width - (x1 - x0) * k) / 2, (size.height - (y1 - y0) * k) / 2)
        fun m(o: Offset) = Offset((o.x - x0) * k, (o.y - y0) * k) + off
        val path = Path().apply { moveTo(m(shape[0]).x, m(shape[0]).y); shape.drop(1).forEach { lineTo(m(it).x, m(it).y) } }
        drawPath(path, color, style = Stroke(width.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, width.toPx() * 1.25f, m(shape[0]))
    }
}

// ============================================================================ credentials card
@Composable
private fun InviteSheet(inv: Invite, onWhatsApp: (Boolean) -> Unit, onCopy: () -> Unit, onGesture: () -> Unit, onClose: () -> Unit) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.padding(20.dp).fillMaxWidth().inkDialog().padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Kicker(if (inv.joined) "Nova senha" else "Convite pronto", Rize.Kakugan)
            Text(inv.name.uppercase(), style = Type.display.copy(fontSize = 34.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Column(Modifier.fillMaxWidth().background(Rize.Void).border(1.dp, Rize.Border).screentone(alpha = 0.05f).padding(horizontal = 14.dp, vertical = 6.dp)) {
                Cred("USUÁRIO", inv.username); Cred("SENHA", inv.password ?: "—")
            }
            Text("A senha só aparece agora. Mande pelo WhatsApp e pronto — dá pra gerar outra depois se perder.", style = Type.sub)
            AccentButton("Enviar no WhatsApp", Modifier.fillMaxWidth()) { onWhatsApp(false) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                SoftButton("Mandar o APK", Modifier.weight(1f)) { onWhatsApp(true) }
                SoftButton("Copiar", Modifier.weight(1f), onClick = onCopy)
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                GhostButton("Escolher gesto", color = Rize.Kakugan, onClick = onGesture)
                Spacer(Modifier.weight(1f))
                GhostButton("Pronto", onClick = onClose)
            }
        }
    }
}

@Composable
private fun Cred(label: String, value: String) = Row(Modifier.fillMaxWidth().drawLedgerRule().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(label, style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.width(78.dp))
    Text(value, style = Type.tech.copy(fontSize = 18.sp, color = Rize.Text, letterSpacing = 0.8.sp), maxLines = 1)
}

@Composable
private fun SoftButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    Box(modifier.graphicsLayer { if (pressed) { translationX = 1.dp.toPx(); translationY = 1.dp.toPx() } }.height(44.dp).border(1.5.dp, if (pressed) Rize.Text.copy(alpha = 0.6f) else Rize.Border)
        .clickable(interactionSource = src, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text.uppercase(), style = Type.tech.copy(color = Rize.Text, fontSize = 13.sp), maxLines = 1)
    }
}

// ============================================================================ gesture picker
@Composable
private fun GesturePicker(p: ChatPeer, onClose: () -> Unit) {
    val app = App.instance
    val scope = rememberCoroutineScope()
    val haptic = rememberHaptic()
    val bindings by Gestures.bindings
    val peers by Chat.peers.collectAsState()
    var drawing by remember { mutableStateOf(false) }
    var stroke by remember { mutableStateOf<List<Offset>>(emptyList()) }
    val current = Gestures.keyFor(p.id).also { bindings.size }
    fun bind(key: String?, drawn: List<Offset>? = null) = scope.launch {
        runCatching { Gestures.bind(key ?: current ?: return@launch, if (key == null) null else p.id, drawn) }
            .onSuccess { haptic(Haptic.Success); app.store.toast.tryEmit(if (key == null) "Gesto removido" else "Pronto: desenhe com dois dedos pra mandar pra ${p.displayName}"); onClose() }
            .onFailure { app.store.toast.tryEmit(it.message ?: "Não salvou") }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.padding(16.dp).fillMaxWidth().inkDialog().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Kicker("Gesto", Rize.Kakugan)
            Text("PRA ${p.displayName.uppercase()}", style = Type.h2.copy(fontSize = 24.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!drawing) {
                Text("Escolha uma letra. O ponto mostra por onde começar.", style = Type.sub)
                val letters = Gestures.LETTERS.keys.toList()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    letters.chunked(6).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { k ->
                                val owner = bindings[k]?.takeIf { it != p.id }?.let { id -> peers.firstOrNull { it.id == id }?.displayName }
                                LetterTile(k, selected = current == k, owner = owner, Modifier.weight(1f)) { bind(k) }
                            }
                            repeat(6 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    GhostButton("Desenhar", color = Rize.Kakugan) { drawing = true; stroke = emptyList() }
                    Spacer(Modifier.weight(1f))
                    if (current != null) { GhostButton("Remover", color = Rize.Error) { bind(null) }; Spacer(Modifier.width(8.dp)) }
                    GhostButton("Fechar", onClick = onClose)
                }
            } else {
                Text("Desenhe com um dedo, de uma vez só. Depois é só repetir com dois dedos em qualquer tela.", style = Type.sub)
                DrawPad(stroke) { stroke = it }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    GhostButton("Voltar") { drawing = false }
                    Spacer(Modifier.weight(1f))
                    GhostButton("Limpar") { stroke = emptyList() }
                    Spacer(Modifier.width(8.dp))
                    AccentButton("Usar") {
                        val len = (1 until stroke.size).sumOf { (stroke[it] - stroke[it - 1]).getDistance().toDouble() }
                        if (stroke.size < 8 || len < 120) app.store.toast.tryEmit("Desenhe um traço maior") else bind(Gestures.nextCustomKey(), stroke)
                    }
                }
            }
        }
    }
}

@Composable
private fun LetterTile(k: String, selected: Boolean, owner: String?, modifier: Modifier, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.94f else 1f, spring(stiffness = 900f), label = "tile")
    val tint = when { selected -> Rize.Kakugan; owner != null -> Rize.TextMuted; else -> Rize.Text }
    Box(modifier.aspectRatio(0.86f).scale(s)
        .background(if (selected) Rize.KakuganDeep else Rize.Void)
        .border(1.5.dp, if (selected) Rize.Kakugan else Rize.Border)
        .clickable(interactionSource = src, indication = null, onClick = onClick)) {
        GestureGlyph(Gestures.LETTERS[k]!!, Modifier.align(Alignment.Center).padding(bottom = 10.dp).size(24.dp), tint, 2.2.dp)
        Text((owner?.take(6) ?: k).uppercase(), style = Type.tech.copy(fontSize = 9.sp, color = if (selected) Rize.Kakugan else Rize.TextMuted), maxLines = 1,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp))
    }
}

@Composable
private fun DrawPad(stroke: List<Offset>, onStroke: (List<Offset>) -> Unit) {
    var live by remember { mutableStateOf<List<Offset>>(emptyList()) }
    val shown = live.ifEmpty { stroke }
    Box(Modifier.fillMaxWidth().aspectRatio(1.3f).clip(androidx.compose.ui.graphics.RectangleShape).background(Rize.Void).screentone(alpha = 0.06f).border(1.5.dp, Rize.Border)
        .pointerInput(Unit) {
            detectDragGestures(
                onDragStart = { live = listOf(it) },
                onDrag = { ch, _ -> live = live + ch.position },
                onDragEnd = { onStroke(live); live = emptyList() },
                onDragCancel = { live = emptyList() },
            )
        }, contentAlignment = Alignment.Center) {
        AnimatedVisibility(shown.isEmpty(), enter = fadeIn(tween(150)), exit = fadeOut(tween(100))) { Text("DESENHE AQUI", style = Type.tech.copy(color = Rize.TextMuted)) }
        Canvas(Modifier.fillMaxSize()) {
            if (shown.size > 1) {
                val path = Path().apply { moveTo(shown[0].x, shown[0].y); shown.drop(1).forEach { lineTo(it.x, it.y) } }
                drawPath(path, Rize.Kakugan, style = Stroke(7f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawCircle(Rize.Kakugan, 9f, shown[0])
            }
        }
    }
}

/** Entry card (Anteiku / Ajustes / Conversa): faces of your people + the way in. */
@Composable
fun PeopleEntry(modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    val peers by Chat.peers.collectAsState()
    val people = peers.filter { it.username != "admin" }
    val src = remember { MutableInteractionSource() }
    Row(modifier.fillMaxWidth().inkPanel()
        .clickable(interactionSource = src, indication = null) { nav.go(Route.People) }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width((34 + 18 * (people.take(3).size - 1).coerceAtLeast(0)).dp).height(34.dp)) {
            if (people.isEmpty()) Box(Modifier.size(34.dp).border(1.5.dp, Rize.Kakugan), contentAlignment = Alignment.Center) { Text("+", style = Type.h2.copy(color = Rize.Kakugan)) }
            people.take(3).forEachIndexed { i, p -> Box(Modifier.offset(x = (18 * i).dp).border(2.dp, Rize.Surface, CircleShape)) { PeerAvatar(p, 34) } }
        }
        Column(Modifier.weight(1f)) {
            Text("AMIGOS & GESTOS", style = Type.h2.copy(fontSize = 18.sp))
            Text("Convide pelo WhatsApp · uma letra pra cada pessoa".uppercase(), style = Type.tech.copy(fontSize = 10.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text("友", style = androidx.compose.ui.text.TextStyle(fontFamily = Mincho, fontSize = 26.sp, color = Rize.Kakugan))
    }
}

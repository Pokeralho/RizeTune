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
import com.rizetune.app.tr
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
        val me = clean(ProfileStore.profile.value?.displayName?.takeIf { it.isNotBlank() } ?: app.session.user?.username ?: tr("Alguém", "Someone"))
        // generic for any self-hosted server: the server address comes from this session, the app from the public releases
        return listOf(
            tr("*RizeTune* · convite", "*RizeTune* · invite"),
            "",
            tr("Oi, ${clean(name)}! *$me* te convidou para um servidor RizeTune — música auto-hospedada, só da nossa turma.", "Hi, ${clean(name)}! *$me* invited you to a RizeTune server: self-hosted music, just for our crew."),
            "",
            tr("*1. Baixe o app* (Android, Windows, Linux e Mac)", "*1. Get the app* (Android, Windows, Linux and Mac)"),
            "https://github.com/Pokeralho/RizeTune/releases/latest",
            "",
            tr("*2. Servidor* (cole no app ao entrar)", "*2. Server* (paste it in the app when you log in)"),
            base,
            "",
            tr("*3. Seu acesso*", "*3. Your login*"),
            tr("Usuário: ```${clean(username)}```", "Username: ```${clean(username)}```"),
            tr("Senha: ```${password.filter { it.isLetterOrDigit() || it == '-' }}```", "Password: ```${password.filter { it.isLetterOrDigit() || it == '-' }}```"),
            "",
            tr("_Depois de entrar, troque a senha em Ajustes._", "_After you log in, change your password in Settings._"),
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
        ctx.startActivity(Intent.createChooser(base, tr("Enviar convite", "Send invite")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun copy(ctx: Context, text: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(tr("Convite RizeTune", "RizeTune invite"), text))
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
                .onFailure { app.store.toast.tryEmit(it.message ?: tr("Não deu pra criar o convite", "Couldn't create the invite")) }
            busy = false
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = BottomSpace), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            IconBtn(Ico.Back, tr("Voltar", "Back"), tint = Rize.Text) { nav.back() }
            ScreenTitle(tr("Amigos", "Friends"), tr("Amigos e gestos", "Friends and gestures"))
        }
        item {
            Panel {
                Text(tr("Chamar alguém", "Invite someone"), style = Type.h2)
                Text(tr("Crie a conta e mande tudo numa mensagem só: o app, o usuário e a senha.", "Create the account and send everything in one message: the app, the username and the password."), style = Type.sub)
                OutlinedTextField(name, { name = it.take(40) }, singleLine = true, label = { Text(tr("Nome", "Name"), style = Type.tech) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { create() }), colors = fieldColors(), modifier = Modifier.fillMaxWidth())
                AccentButton(if (busy) tr("Criando…", "Creating…") else tr("Criar convite", "Create invite"), Modifier.fillMaxWidth()) { create() }
            }
        }
        item {
            Column(Modifier.padding(top = 8.dp)) {
                SectionHeader(tr("Pessoas", "People"))
                Text(tr("Desenhe a letra com DOIS dedos em qualquer tela e a música que está tocando vai direto pra essa pessoa.", "Draw the letter with TWO fingers on any screen and the song that is playing goes straight to that person."), style = Type.sub, modifier = Modifier.padding(bottom = 4.dp))
            }
        }
        if (people.isEmpty()) item { EmptyNote(tr("Ninguém por aqui ainda — chame alguém aí em cima.", "Nobody here yet. Invite someone up above.")) }
        itemsIndexed(people, key = { _, it -> it.id }) { i, p ->
            val inv = invitedIds[p.id]
            PersonRow(i + 1, p, inv, Gestures.keyFor(p.id).also { bindings.size },
                onGesture = { picking = p },
                onChat = { scope.launch { runCatching { Chat.conversationWith(p.id) }.onSuccess { Chat.openRequest.value = it; nav.tab(Route.Chats) } } },
                onReset = inv?.let { { scope.launch { runCatching { app.api.resetInvite(it.id).toInvite() }.onSuccess { r -> fresh = r.copy(joined = it.joined) }.onFailure { e -> app.store.toast.tryEmit(e.message ?: tr("erro", "error")) } } } })
        }
    }

    fresh?.let { inv ->
        InviteSheet(inv,
            onWhatsApp = { withApk -> scope.launch { runCatching { Invites.whatsapp(ctx, Invites.message(inv.name, inv.username, inv.password!!), withApk) }.onFailure { app.store.toast.tryEmit(tr("Não abriu o WhatsApp: ${it.message}", "Couldn't open WhatsApp: ${it.message}")) } } },
            onCopy = { Invites.copy(ctx, Invites.message(inv.name, inv.username, inv.password!!)); app.store.toast.tryEmit(tr("Convite copiado", "Invite copied")) },
            onGesture = { fresh = null; picking = peers.firstOrNull { it.id == inv.id } ?: ChatPeer(inv.id, inv.username, inv.name, null) },
            onClose = { fresh = null })
    }
    picking?.let { p -> GesturePicker(p, onClose = { picking = null }) }
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().clip(Corner).inkPanel().padding(18.dp),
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
            val status = when { inv == null -> "@${p.username}"; inv.joined -> tr("@${p.username} · convidado por você", "@${p.username} · invited by you"); else -> tr("@${p.username} · ainda não entrou", "@${p.username} · has not joined yet") }
            Text(status, style = Type.tech.copy(fontSize = Type.small(12), color = if (inv != null && !inv.joined) Rize.Kakugan else Rize.TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onReset != null) Text(tr("Nova senha", "New password"), style = Type.tech.copy(color = Rize.TextMuted, fontSize = Type.small(12)), maxLines = 1, modifier = Modifier.border(1.dp, Rize.Border, Corner).clickable(onClick = onReset).padding(horizontal = 8.dp, vertical = 6.dp))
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
        .border(1.5.dp, if (shape != null) Rize.Kakugan else Rize.Border, Corner)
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
            Kicker(if (inv.joined) tr("Nova senha", "New password") else tr("Convite pronto", "Invite ready"))
            Text(inv.name, style = Type.display.copy(fontSize = Type.big(34)), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Column(Modifier.fillMaxWidth().clip(Corner).background(Rize.Void).border(1.dp, Rize.Border, Corner).screentone(alpha = 0.05f).padding(horizontal = 14.dp, vertical = 6.dp)) {
                Cred(tr("Usuário", "Username"), inv.username); Cred(tr("Senha", "Password"), inv.password ?: "—")
            }
            Text(tr("A senha só aparece agora. Mande pelo WhatsApp e pronto — dá pra gerar outra depois se perder.", "The password is only shown now. Send it on WhatsApp and you're done — you can create another one later if it gets lost."), style = Type.sub)
            AccentButton(tr("Enviar no WhatsApp", "Send on WhatsApp"), Modifier.fillMaxWidth()) { onWhatsApp(false) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                SoftButton(tr("Mandar o APK", "Send the APK"), Modifier.weight(1f)) { onWhatsApp(true) }
                SoftButton(tr("Copiar", "Copy"), Modifier.weight(1f), onClick = onCopy)
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                GhostButton(tr("Escolher gesto", "Choose gesture"), color = Rize.Kakugan, onClick = onGesture)
                Spacer(Modifier.weight(1f))
                GhostButton(tr("Pronto", "Done"), onClick = onClose)
            }
        }
    }
}

@Composable
private fun Cred(label: String, value: String) = Row(Modifier.fillMaxWidth().drawLedgerRule().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(label, style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.width(78.dp))
    Text(value, style = Type.tech.copy(fontSize = Type.small(18), color = Rize.Text, letterSpacing = 0.8.sp), maxLines = 1)
}

@Composable
private fun SoftButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    Box(modifier.graphicsLayer { if (pressed) { translationX = 1.dp.toPx(); translationY = 1.dp.toPx() } }.height(44.dp).border(1.5.dp, if (pressed) Rize.Text.copy(alpha = 0.6f) else Rize.Border, Corner)
        .clickable(interactionSource = src, indication = null, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, style = Type.tech.copy(color = Rize.Text, fontSize = Type.small(13)), maxLines = 1)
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
            .onSuccess { haptic(Haptic.Success); app.store.toast.tryEmit(if (key == null) tr("Gesto removido", "Gesture removed") else tr("Pronto: desenhe com dois dedos pra mandar pra ${p.displayName}", "Done: draw it with two fingers to send to ${p.displayName}")); onClose() }
            .onFailure { app.store.toast.tryEmit(it.message ?: tr("Não salvou", "Not saved")) }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.padding(16.dp).fillMaxWidth().inkDialog().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Kicker(tr("Gesto", "Gesture"))
            Text(tr("Pra ${p.displayName}", "For ${p.displayName}"), style = Type.h2.copy(fontSize = Type.big(24)), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!drawing) {
                Text(tr("Escolha uma letra. O ponto mostra por onde começar.", "Choose a letter. The dot shows where to start."), style = Type.sub)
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
                    GhostButton(tr("Desenhar", "Draw"), color = Rize.Kakugan) { drawing = true; stroke = emptyList() }
                    Spacer(Modifier.weight(1f))
                    if (current != null) { GhostButton(tr("Remover", "Remove"), color = Rize.Error) { bind(null) }; Spacer(Modifier.width(8.dp)) }
                    GhostButton(tr("Fechar", "Close"), onClick = onClose)
                }
            } else {
                Text(tr("Desenhe com um dedo, de uma vez só. Depois é só repetir com dois dedos em qualquer tela.", "Draw with one finger, in a single stroke. Then just repeat it with two fingers on any screen."), style = Type.sub)
                DrawPad(stroke) { stroke = it }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    GhostButton(tr("Voltar", "Back")) { drawing = false }
                    Spacer(Modifier.weight(1f))
                    GhostButton(tr("Limpar", "Clear")) { stroke = emptyList() }
                    Spacer(Modifier.width(8.dp))
                    AccentButton(tr("Usar", "Use")) {
                        val len = (1 until stroke.size).sumOf { (stroke[it] - stroke[it - 1]).getDistance().toDouble() }
                        if (stroke.size < 8 || len < 120) app.store.toast.tryEmit(tr("Desenhe um traço maior", "Draw a longer stroke")) else bind(Gestures.nextCustomKey(), stroke)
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
        .border(1.5.dp, if (selected) Rize.Kakugan else Rize.Border, Corner)
        .clickable(interactionSource = src, indication = null, onClick = onClick)) {
        GestureGlyph(Gestures.LETTERS[k]!!, Modifier.align(Alignment.Center).padding(bottom = 10.dp).size(24.dp), tint, 2.2.dp)
        Text((owner?.take(6) ?: k), style = Type.tech.copy(fontSize = Type.small(12), color = if (selected) Rize.Kakugan else Rize.TextMuted), maxLines = 1,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp))
    }
}

@Composable
private fun DrawPad(stroke: List<Offset>, onStroke: (List<Offset>) -> Unit) {
    var live by remember { mutableStateOf<List<Offset>>(emptyList()) }
    val shown = live.ifEmpty { stroke }
    Box(Modifier.fillMaxWidth().aspectRatio(1.3f).clip(Corner).background(Rize.Void).screentone(alpha = 0.06f).border(1.5.dp, Rize.Border, Corner)
        .pointerInput(Unit) {
            detectDragGestures(
                onDragStart = { live = listOf(it) },
                onDrag = { ch, _ -> live = live + ch.position },
                onDragEnd = { onStroke(live); live = emptyList() },
                onDragCancel = { live = emptyList() },
            )
        }, contentAlignment = Alignment.Center) {
        AnimatedVisibility(shown.isEmpty(), enter = fadeIn(tween(150)), exit = fadeOut(tween(100))) { Text(tr("Desenhe aqui", "Draw here"), style = Type.tech.copy(color = Rize.TextMuted)) }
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
            if (people.isEmpty()) Box(Modifier.size(34.dp).border(1.5.dp, Rize.Kakugan, Corner), contentAlignment = Alignment.Center) { Text("+", style = Type.h2.copy(color = Rize.Kakugan)) }
            people.take(3).forEachIndexed { i, p -> Box(Modifier.offset(x = (18 * i).dp).border(2.dp, Rize.Surface, CircleShape)) { PeerAvatar(p, 34) } }
        }
        Column(Modifier.weight(1f)) {
            Text(tr("Amigos e gestos", "Friends and gestures"), style = Type.h2.copy(fontSize = Type.big(18)))
            Text(tr("Convide pelo WhatsApp · uma letra pra cada pessoa", "Invite on WhatsApp · a letter for each person"), style = Type.tech.copy(fontSize = Type.small(12)), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

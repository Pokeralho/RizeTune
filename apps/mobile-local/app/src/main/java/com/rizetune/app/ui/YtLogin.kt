package com.rizetune.app.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.rizetune.app.App
import com.rizetune.app.data.YouTubeAccount
import com.rizetune.app.tr
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.launch

/** Opens Google's login page over the app (from Início or Ajustes). */
object YtLoginState { var open by mutableStateOf(false) }

private val GOOGLE = Regex("""(^|\.)(google\.[a-z.]{2,6}|youtube\.com|gstatic\.com|googleusercontent\.com)$""")
/** The login never leaves Google's own https pages: anything else opens in the browser. */
fun loginPageOk(scheme: String?, host: String?) = scheme == "https" && host != null && GOOGLE.containsMatchIn(host)

/**
 * Google's own login page. The app has no access to what is typed: it only looks at the address, and when the page
 * reaches YouTube it checks that the account is there and closes. See [YouTubeAccount] for what is kept.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YtLoginHost() {
    if (!YtLoginState.open) return
    val app = App.instance
    var host by remember { mutableStateOf("accounts.google.com") }
    var busy by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf<String?>(null) }
    var web by remember { mutableStateOf<WebView?>(null) }
    fun close() { YtLoginState.open = false }
    fun done() {
        if (!YtLoginState.open || !app.api.youtube.captured()) return
        close()
        app.store.toast.tryEmit(tr("Conta do Google conectada", "Google account connected"))
        app.scope.launch { app.api.refreshYouTube(force = true) }
    }
    BackHandler { web?.takeIf { it.canGoBack() }?.goBack() ?: close() }
    Column(Modifier.fillMaxSize().background(Rize.Void).pointerInput(Unit) { detectTapGestures { } }.statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconBtn(Ico.Back, tr("Fechar", "Close"), tint = Rize.Text) { close() }
            Column(Modifier.weight(1f)) {
                Text(tr("Entrar com o Google", "Sign in with Google"), style = Type.title)
                Text(tr("$host · o RizeTune não vê sua senha", "$host · RizeTune does not see your password"), style = Type.sub, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (busy) CircularProgressIndicator(Modifier.padding(end = 10.dp).size(18.dp), color = Rize.Kakugan, strokeWidth = 2.dp)
        }
        problem?.let { p ->
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(p, style = Type.sub.copy(color = Rize.Error))
                GhostButton(tr("Tentar de novo", "Try again")) { problem = null; web?.loadUrl(start()) }
            }
        }
        AndroidView(modifier = Modifier.fillMaxWidth().weight(1f), factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                        if (loginPageOk(req.url.scheme, req.url.host)) return false
                        if (req.isForMainFrame && req.url.scheme == "https") runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, req.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        return true
                    }
                    override fun onPageStarted(view: WebView, url: String, icon: android.graphics.Bitmap?) { busy = true; Uri.parse(url).host?.let { host = it } }
                    override fun onPageFinished(view: WebView, url: String) {
                        busy = false
                        val u = Uri.parse(url)
                        if (u.host == "www.youtube.com" || u.host == "m.youtube.com") done()
                        else if (u.path.orEmpty().contains("/rejected")) problem = tr("O Google recusou o login nesta janela. Tente de novo mais tarde ou use outra conta.", "Google refused the login in this window. Try again later or use another account.")
                    }
                    override fun onReceivedError(view: WebView, req: WebResourceRequest, error: android.webkit.WebResourceError) {
                        if (req.isForMainFrame) { busy = false; problem = tr("Não deu para abrir a página do Google. Confira a internet.", "Couldn't open Google's page. Check your internet connection.") }
                    }
                }
                web = this
                loadUrl(start())
            }
        }, onRelease = { it.stopLoading(); it.destroy(); web = null })
    }
}
private fun start() = "https://accounts.google.com/ServiceLogin?service=youtube&hl=" + tr("pt-BR", "en") + "&continue=" + Uri.encode("https://www.youtube.com/")

// ---------------------------------------------------------------- Ajustes
/** The account's state and what it is for. */
@Composable
fun GoogleAccountCard() {
    val app = App.instance
    val state by app.api.youtube.state.collectAsState()
    val home by app.api.youtube.home.collectAsState()
    val failed by app.api.youtube.failed.collectAsState()
    CardTitle(tr("Conta do Google", "Google account"))
    val inn = state == YouTubeAccount.State.IN
    Text(when (state) {
        YouTubeAccount.State.IN -> home?.let { h -> tr("Conectada: ${plural(h.liked.size, "curtida", "curtidas")} e ${plural(h.lists.size, "playlist", "playlists")} do seu YouTube no Início.", "Connected: ${plural(h.liked.size, "liked song", "liked songs")} and ${plural(h.lists.size, "playlist", "playlists")} from your YouTube on Home.") }
            ?: if (failed) tr("Conectada, mas não consegui ler seu YouTube agora. Confira a internet e toque em Atualizar agora.", "Connected, but couldn't read your YouTube right now. Check your connection and tap Refresh now.") else tr("Conectada. Lendo seu YouTube…", "Connected. Reading your YouTube…")
        YouTubeAccount.State.ENDED -> tr("O YouTube encerrou a sessão. Entre de novo para atualizar o Início.", "YouTube ended the session. Sign in again to update Home.")
        YouTubeAccount.State.OUT -> tr("Traz para o Início o que você ouve no YouTube, suas curtidas e suas playlists. É opcional.", "Brings what you listen to on YouTube, your likes and your playlists to Home. It is optional.")
    }, style = Type.sub.copy(color = if (state == YouTubeAccount.State.ENDED) Rize.Error else Rize.TextSecondary))
    if (!inn) Text(tr("O login é na página do próprio Google: o RizeTune não vê sua senha, e a sessão fica só neste celular.", "You sign in on Google's own page: RizeTune does not see your password, and the session stays on this phone."), style = Type.sub)
    if (inn) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GhostButton(tr("Atualizar agora", "Refresh now")) { app.store.toast.tryEmit(tr("Lendo seu YouTube…", "Reading your YouTube…")); app.scope.launch { app.api.refreshYouTube(force = true) } }
        GhostButton(tr("Sair da conta", "Sign out")) { app.api.youtube.signOut(); app.store.toast.tryEmit(tr("Você saiu da conta do Google", "You signed out of your Google account")) }
    } else AccentButton(tr("Entrar com o Google", "Sign in with Google")) { YtLoginState.open = true }
}

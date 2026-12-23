package com.rizetune.app.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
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
import com.rizetune.app.data.LoginStep
import com.rizetune.app.data.YouTubeAccount
import com.rizetune.app.data.loginStep
import com.rizetune.app.data.sessionCode
import com.rizetune.app.data.signedIn
import com.rizetune.app.tr
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Opens Google's login page over the app (from Início or Ajustes). */
object YtLoginState { var open by mutableStateOf(false) }

private val GOOGLE = Regex("""(^|\.)(google\.[a-z.]{2,6}|youtube\.com|gstatic\.com|googleusercontent\.com)$""")
/** The login never leaves Google's own https pages: anything else opens in the browser. */
fun loginPageOk(scheme: String?, host: String?) = scheme == "https" && host != null && GOOGLE.containsMatchIn(host)

/**
 * Google's own login page. The app has no access to what is typed: it only looks at the address and at YouTube's cookies,
 * and once the account is there it reads it and closes. See [YouTubeAccount] for what is kept.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YtLoginHost() {
    if (!YtLoginState.open) return
    val app = App.instance
    var host by remember { mutableStateOf("accounts.google.com") }
    var busy by remember { mutableStateOf(true) }
    var finishing by remember { mutableStateOf(false) }   // the account is in; reading it
    var attempt by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf<String?>(null) }
    var web by remember { mutableStateOf<WebView?>(null) }
    fun close() { YtLoginState.open = false }
    // The cookies say when the login ended, not the page: which page YouTube shows last, and when, changes too much.
    LaunchedEffect(attempt) {
        val yt = app.api.youtube
        var since = 0L; var again = false
        while (true) {
            delay(400)
            val at = Uri.parse(web?.url ?: continue)
            if (at.host != "www.youtube.com" && at.host != "m.youtube.com") { since = 0; finishing = false; continue }   // Google may still ask something
            val now = SystemClock.elapsedRealtime()
            if (since == 0L) since = now
            finishing = signedIn(yt.cookies())
            when (loginStep(yt.cookies(), now - since, again)) {
                LoginStep.WAIT -> {}
                LoginStep.SIGN_IN_AGAIN -> { again = true; since = 0; web?.loadUrl(start()) }
                LoginStep.NO_ACCOUNT -> { problem = tr("A página abriu sem a sua conta. Tente de novo.", "The page opened without your account. Try again.") + " (${sessionCode(yt.cookies())})"; break }
                LoginStep.READ -> {
                    val code = sessionCode(yt.cookies())
                    yt.captured()
                    app.api.refreshYouTube(force = true)
                    if (yt.state.value == YouTubeAccount.State.IN) { close(); app.store.toast.tryEmit(tr("Conta do Google conectada", "Google account connected")) }
                    else { yt.signOut(); finishing = false; problem = tr("O Google aceitou o login, mas a conta não abriu para o app. Tente de novo.", "Google accepted the login, but the account did not open to the app. Try again.") + " ($code)" }
                    break
                }
            }
        }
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
                GhostButton(tr("Tentar de novo", "Try again")) { problem = null; finishing = false; web?.loadUrl(start()); attempt++ }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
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
                        if (u.path.orEmpty().contains("/rejected")) problem = tr("O Google recusou o login nesta janela. Tente de novo mais tarde ou use outra conta.", "Google refused the login in this window. Try again later or use another account.")
                    }
                    override fun onReceivedError(view: WebView, req: WebResourceRequest, error: android.webkit.WebResourceError) {
                        if (req.isForMainFrame) { busy = false; problem = tr("Não deu para abrir a página do Google. Confira a internet.", "Couldn't open Google's page. Check your internet connection.") }
                    }
                }
                web = this
                loadUrl(start())
            }
        }, onRelease = { it.stopLoading(); it.destroy(); web = null })
            if (problem != null) Box(Modifier.fillMaxSize().background(Rize.Void).pointerInput(Unit) { detectTapGestures { } })   // the page behind says nothing useful
            else if (finishing) Column(Modifier.fillMaxSize().background(Rize.Void).pointerInput(Unit) { detectTapGestures { } }.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Rize.Kakugan, strokeWidth = 2.dp)
                Text(tr("Login feito. Lendo suas músicas…", "Signed in. Reading your music…"), style = Type.title)
            }
        }
    }
}
/** Through YouTube's own /signin, as its "Sign in" button does: that is where YouTube's half of the session is given. */
private fun start(): String {
    val hl = tr("pt-BR", "en")
    return "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&hl=$hl&continue=" +
        Uri.encode("https://www.youtube.com/signin?action_handle_signin=true&app=desktop&hl=$hl&next=" + Uri.encode("https://www.youtube.com/"))
}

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
        YouTubeAccount.State.IN -> home?.let { h -> tr("Conectada: ${plural(h.liked.size, "curtida", "curtidas")} e ${plural(h.musicLists.size, "playlist de música", "playlists de música")} da sua conta no Início.", "Connected: ${plural(h.liked.size, "liked song", "liked songs")} and ${plural(h.musicLists.size, "music playlist", "music playlists")} from your account on Home.") }
            ?: if (failed) tr("Conectada, mas não consegui ler sua conta agora. Confira a internet e toque em Atualizar agora.", "Connected, but couldn't read your account right now. Check your connection and tap Refresh now.") else tr("Conectada. Lendo suas músicas…", "Connected. Reading your music…")
        YouTubeAccount.State.ENDED -> tr("A sessão terminou. Entre de novo para atualizar o Início.", "The session ended. Sign in again to update Home.")
        YouTubeAccount.State.OUT -> tr("Lê o histórico de vídeos, as curtidas e as playlists da sua conta do Google e traz só o que é música e podcast. É opcional.", "Reads the video history, likes and playlists of your Google account and brings only the music and podcasts. It is optional.")
    }, style = Type.sub.copy(color = if (state == YouTubeAccount.State.ENDED) Rize.Error else Rize.TextSecondary))
    if (!inn) Text(tr("O login é na página do próprio Google: o RizeTune não vê sua senha, e a sessão fica só neste celular.", "You sign in on Google's own page: RizeTune does not see your password, and the session stays on this phone."), style = Type.sub)
    val showOther by app.api.youtube.showOther.collectAsState()
    val others = home?.otherLists ?: 0
    if (inn && (others > 0 || showOther)) SwitchRow(tr("Mostrar playlists que não são de música", "Show playlists that are not music"),
        tr("${plural(others, "playlist ficou", "playlists ficaram")} de fora do Início. Ligue se alguma for de música.", "${plural(others, "playlist was", "playlists were")} left out of Home. Turn this on if one of them is music."), showOther) { app.api.youtube.setShowOther(it) }
    if (inn) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GhostButton(tr("Atualizar agora", "Refresh now")) { app.store.toast.tryEmit(tr("Lendo sua conta…", "Reading your account…")); app.scope.launch { app.api.refreshYouTube(force = true) } }
        GhostButton(tr("Sair da conta", "Sign out")) { app.api.youtube.signOut(); app.store.toast.tryEmit(tr("Você saiu da conta do Google", "You signed out of your Google account")) }
    } else AccentButton(tr("Entrar com o Google", "Sign in with Google")) { YtLoginState.open = true }
}

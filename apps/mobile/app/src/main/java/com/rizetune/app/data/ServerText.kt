package com.rizetune.app.data

import com.rizetune.app.Lang

/** What the server says in Portuguese → English. Keys are the server's exact text (server/api/src). */
private val SERVER = mapOf(
    // sign-in, people, invites
    "sessão expirada" to "session expired",
    "senha atual incorreta" to "wrong current password",
    "usuário já existe" to "user already exists",
    "esse usuário já existe" to "that username is taken",
    "escolha outro usuário" to "choose another user",
    "não achei um nome de usuário livre" to "couldn't find a free username",
    "digite um nome" to "type a name",
    "usuário não encontrado" to "user not found",
    "pessoa não encontrada" to "person not found",
    "só quem convidou pode gerar outra senha" to "only the person who sent the invite can create another password",
    "essa pessoa já entrou; ela troca a senha no perfil" to "that person has already joined; they can change the password in their profile",
    "convite não encontrado" to "invite not found",
    // library, playlists, covers
    "música não encontrada" to "song not found",
    "faixa não encontrada" to "song not found",
    "playlist não encontrada" to "playlist not found",
    "não encontrado" to "not found",
    "playlist não é colaborativa" to "this playlist isn't collaborative",
    "só quem criou pode trocar a capa" to "only the person who created it can change the cover",
    "envie uma imagem" to "upload an image",
    "imagem inválida" to "invalid image",
    "formato não suportado" to "format not supported",
    "arquivo grande demais (máx. 400 MB)" to "file too large (400 MB max)",
    // chat
    "escolha outra pessoa" to "choose someone else",
    "mensagem vazia" to "empty message",
    "figurinha não encontrada" to "sticker not found",
    "arquivo ausente" to "missing file",
    "essa mídia já foi aberta" to "that media was already opened",
    "link expirado" to "link expired",
    "nada para compartilhar" to "nothing to share",
    "ninguém para compartilhar" to "nobody to share with",
    // web search, imports
    "Caçar (ingestão da web) está desativado neste servidor" to "Hunt (downloading from the web) is turned off on this server",
    "não consegui ler a playlist do Spotify" to "couldn't read the Spotify playlist",
    "playlist do Spotify vazia ou privada" to "the Spotify playlist is empty or private",
    "a playlist está vazia (ou é privada)" to "the playlist is empty (or private)",
    "link não reconhecido — use uma playlist/álbum do Spotify ou uma playlist do YouTube/YouTube Music" to "link not recognized — use a Spotify playlist/album or another public playlist",
    "link não reconhecido — use uma playlist/álbum do Spotify ou uma playlist do YouTube / YouTube Music" to "link not recognized — use a Spotify playlist/album or another public playlist",
    "link do YouTube inválido" to "invalid video link",   // servers up to 0.1.8
    "link de vídeo inválido" to "invalid video link",
    "link não reconhecido — use uma playlist/álbum do Spotify ou outra playlist pública" to "link not recognized — use a Spotify playlist/album or another public playlist",
    "deezerId ou url" to "deezerId or url",
    "nenhuma fonte encontrada" to "no source found",
    "nada encontrado no catálogo" to "nothing found in the catalog",
    "fonte não permitida" to "source not allowed",
    "download não gerou arquivo" to "the download produced no file",
    "payload inválido" to "invalid request",
    // stages of a download
    "na fila" to "queued",
    "baixando" to "downloading",
    "metadados" to "reading details",
    "procurando fonte" to "finding a source",
    "padronizando" to "normalizing",
    "catalogando" to "cataloging",
    "analisando" to "analyzing",
    "letras" to "lyrics",
    "já estava no acervo" to "was already in the library",
    "fonte substituída" to "source replaced",
    "pronto" to "ready",
    "vazio" to "empty",
    // jam and connect
    "sem sessão" to "no session",
    "muitas tentativas, espere um minuto" to "too many attempts, wait a minute",
    "faixa inválida" to "invalid song",
    "sessão não encontrada ou encerrada" to "session not found or ended",
    "dispositivo offline" to "device offline",
    // what someone did in the jam, shown after the name
    "abriu a sessão" to "started the session",
    "entrou" to "joined",
    "saiu" to "left",
    "tocou" to "pressed play",
    "pausou" to "paused",
    "pulou" to "jumped to another point",
    "trocou a faixa" to "changed the song",
    "adicionou à fila" to "added to the queue",
    "próxima" to "went to the next song",
    "anterior" to "went to the previous song",
    "fim da fila" to "reached the end of the queue",
    "desconectou" to "disconnected",
    // blends
    "convide essa pessoa pra um Blend primeiro (Anteiku → Blends)" to "invite that person to a Blend first (Anteiku → Blends)",
    "blend não encontrado" to "Blend not found",
    "Alta voltagem" to "High voltage",
    "vocês dois gostam de som no talo" to "you both like it loud",
    "Meia-luz" to "Dim lights",
    "clima calmo, de fone e madrugada" to "a calm mood, for headphones late at night",
    "balanço no meio do caminho, bom pra andar" to "a mid-tempo swing, good for walking",
    "Acelerado" to "Fast lane",
    "BPM alto nos dois lados" to "high BPM on both sides",
    "Misturado" to "All mixed up",
    "cada um puxa pra um lado, e a mistura fica boa" to "each of you pulls a different way, and the mix works",
)
/** Texts with a part that changes: "$1" is that part, translated too when it is one of the above. */
private val SERVER_PATTERNS = listOf(
    Regex("^Spotify respondeu HTTP (\\d+) \\(playlist privada\\?\\)$") to "Spotify answered HTTP $1 (private playlist?)",
    Regex("^arquivo inválido: (.+)$") to "invalid file: $1",
    Regex("^catálogo indisponível: (.+)$") to "catalog unavailable: $1",
    Regex("^fonte indisponível: (.+)$") to "source unavailable: $1",
    Regex("^limite de (\\d+) convites atingido$") to "you've reached the limit of $1 invites",
    Regex("^a fila já tem (\\d+) faixas$") to "the queue already has $1 songs",
    Regex("^nova tentativa (\\d+/\\d+)$") to "trying again $1",
)

/** A text that came from the server, in the current language. One it does not know, or anything in Portuguese, is shown as it came. */
fun trServer(msg: String): String {
    if (!Lang.en) return msg
    SERVER[msg]?.let { return it }
    for ((rx, en) in SERVER_PATTERNS) rx.find(msg)?.let { return en.replace("$1", trServer(it.groupValues[1])) }
    return msg
}

private val IMPORTED = Regex("^Importada do (.+)$")
private val BLEND_ABOUT = Regex("^(\\d+)% de compatibilidade · (.+) · mistura de (.+)$")

/** A playlist's description as shown: the ones the server writes follow the language, anything a person wrote is left alone. */
fun aboutLabel(text: String): String {
    if (text == "Importada do YouTube" || text == "Importada do link") return com.rizetune.app.tr("Importada por link", "Imported from a link")
    if (!Lang.en) return text
    IMPORTED.find(text)?.let { return "Imported from ${it.groupValues[1]}" }
    BLEND_ABOUT.find(text)?.let { val (n, vibe, day) = it.destructured; return "$n% match · ${trServer(vibe)} · mix of $day" }
    return text
}

/** The two messages the server writes in a chat by itself. Everything else there was typed by a person. */
private val CHAT = mapOf(
    "Blend aceito. Nossa mistura já está em Anteiku → Blends." to "Blend accepted. Our mix is in Anteiku → Blends.",
    "Bora fazer um Blend? Junta o meu gosto com o seu numa mistura que muda todo dia. Aceita em Anteiku → Blends." to
        "Want to make a Blend? It mixes my taste with yours in a blend that changes every day. Accept it in Anteiku → Blends.",
)
fun chatText(body: String): String = if (Lang.en) CHAT[body] ?: body else body

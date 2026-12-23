package com.rizetune.app

import com.rizetune.app.data.*
import com.rizetune.app.ui.Station
import com.rizetune.app.ui.stationAt
import com.rizetune.app.ui.theme.Look
import com.rizetune.app.ui.theme.SKINS
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LangTest {
    /** There is no App here, so only the choice is made, not saved. */
    private fun speak(code: String) { runCatching { Lang.pick(code) }; assertEquals(code, Lang.code) }
    @After fun back() = speak("pt-BR")

    @Test fun firstLanguage() {
        assertEquals("pt-BR", firstLang(false, "pt"))
        assertEquals("en", firstLang(false, "en"))
        assertEquals("en", firstLang(false, "ja"))
        assertEquals("pt-BR", firstLang(true, "en"))  // used the app when it only spoke Portuguese
    }

    @Test fun textsFollowTheLanguage() {
        assertEquals("Início", tr("Início", "Home"))
        assertEquals("Maior", Look.TEXT.toMap()["l"])
        val keys = Look.TEXT.map { it.first } + Look.DENSITY.map { it.first }
        val about = SKINS.map { it.about }
        speak("en")
        assertEquals("Home", tr("Início", "Home"))
        assertEquals("Larger", Look.TEXT.toMap()["l"])
        assertEquals("Compact", Look.DENSITY.toMap()["compact"])
        assertEquals(keys, Look.TEXT.map { it.first } + Look.DENSITY.map { it.first })
        SKINS.forEachIndexed { i, k -> assertTrue(k.key, k.about != about[i]) }
        assertEquals("en", Lang.locale.language)
    }

    @Test fun aKeptSourceStillMatchesAfterAChangeOfLanguage() {
        fun dial() = listOf(Station(tr("Tudo", "Everything"), both("Biblioteca • aleatório", "Library • shuffled")) {},
            Station("X", Mix("mix-1", both("Mix de X", "X mix"), both("X"), emptyList(), short = both("X")).source) {})
        val playing = dial().map { it.source }
        speak("en")
        assertEquals(listOf(0, 1), playing.map { stationAt(dial(), it) })
        assertEquals("Library • shuffled", playing[0].text)
        assertEquals("Mix • X", playing[1].text)
        assertEquals(-1, stationAt(dial(), both("Fila", "Queue")))
    }

    @Test fun placeholdersAreShownInTheLanguage() {
        val a = ArtistRef(0, NO_ARTIST.pt)
        assertEquals(NO_ARTIST.pt, a.label)
        speak("en")
        assertEquals(NO_ARTIST.en, a.label)
        assertEquals("Caetano", ArtistRef(1, "Caetano").label)
        assertEquals("Imported from Spotify", aboutLabel("Importada do Spotify"))
        assertEquals("Músicas da praia", aboutLabel("Músicas da praia"))
    }

    @Test fun serverTexts() {
        assertEquals("playlist não encontrada", trServer("playlist não encontrada"))
        speak("en")
        assertEquals("playlist not found", trServer("playlist não encontrada"))
        assertEquals("trying again 2/3", trServer("nova tentativa 2/3"))
        assertEquals("the queue already has 200 songs", trServer("a fila já tem 200 faixas"))
        assertEquals("Spotify answered HTTP 404 (private playlist?)", trServer("Spotify respondeu HTTP 404 (playlist privada?)"))
        assertEquals("source unavailable: empty", trServer("fonte indisponível: vazio"))
        assertEquals("catalog unavailable: $1 HTTP 500", trServer("catálogo indisponível: $1 HTTP 500"))
        assertEquals("only the owner can edit details", trServer("only the owner can edit details"))
        assertEquals("82% match · Dim lights · mix of 2026-01-02", aboutLabel("82% de compatibilidade · Meia-luz · mistura de 2026-01-02"))
    }

    @Test fun aServerErrorIsReadInTheLanguageOfTheMoment() {
        val e = ApiException(404, errorText("""{"error":"figurinha não encontrada"}""", 404))
        assertEquals("figurinha não encontrada", e.message)
        speak("en")
        assertEquals("sticker not found", e.message)
        assertEquals("invalid credentials", ApiException(401, "invalid credentials").message)
    }

    @Test fun onlyTheServersOwnChatMessagesAreTranslated() {
        speak("en")
        assertEquals("Blend accepted. Our mix is in Anteiku → Blends.", chatText("Blend aceito. Nossa mistura já está em Anteiku → Blends."))
        assertEquals("pronto", chatText("pronto"))
    }

    /** Every Portuguese text on screen has an English one beside it. */
    @Test fun noPortugueseLeftOutOfTr() {
        val root = File("src/main/java")
        assertTrue(root.absolutePath, root.isDirectory)
        val left = root.walkTopDown().filter { it.extension == "kt" && it.name !in SKIP }.flatMap { f ->
            literals(f.readText()).filter { it.arg != 0 && portuguese(it.text) && DATA.none { (file, start) -> file == f.name && it.text.startsWith(start) } }.map { "${f.name}:${it.line} ${it.text}" }
        }.toList()
        assertTrue(left.joinToString("\n", "\n"), left.isEmpty())
    }

    @Test fun theScannerSeesWhatItShould() {
        fun args(s: String) = literals(s).map { it.text to it.arg }
        assertEquals(listOf("Início" to 0, "Home" to 1), args("""Text(tr("Início", "Home"))"""))
        assertEquals(listOf("Olá" to -1), args("""// "não"
            Text("Olá")"""))
        assertEquals(listOf("oi" to 0, "a \u0000" to 0, "hi" to 1), args("tr(\"a \${f(\"oi\", 2)}\", \"hi\")").sortedBy { it.first != "oi" })
        assertTrue(portuguese("Tocar") && portuguese("Não") && portuguese("Sem tela") && portuguese("falhou"))
        assertTrue(!portuguese("Play next") && !portuguese("capa") && !portuguese("/api/playlists"))
    }

    // ---------------------------------------------------------------- scanner
    /** [arg]: which argument of tr( / both( the text is in, -1 when it is in neither. \u0000 stands for a "${…}". */
    private class Lit(val text: String, val arg: Int, val line: Int)

    private fun portuguese(s: String): Boolean {
        if (Regex("[áéíóúàâêôãõç]", RegexOption.IGNORE_CASE).containsMatchIn(s)) return true
        if (Regex("[a-z]+").matches(s)) return s in LONE
        return Regex("\\b[A-Za-z]+\\b").findAll(s).any { it.value.lowercase() in WORDS }
    }

    private fun literals(s: String): List<Lit> {
        class Call(val tr: Boolean) { var arg = 0 }
        val out = mutableListOf<Lit>()
        fun arg(st: List<Call>, outer: Int) = if (outer >= 0) outer else st.firstOrNull { it.tr }?.arg ?: -1
        lateinit var string: (Int, Int) -> Int
        /** Reads code from [from] to the end, or to the "}" that closes a template. */
        fun code(from: Int, inTemplate: Boolean, outer: Int): Int {
            var i = from
            val st = mutableListOf<Call>()
            while (i < s.length) when {
                s.startsWith("//", i) -> i = s.indexOf('\n', i).let { if (it < 0) s.length else it }
                s.startsWith("/*", i) -> i = s.indexOf("*/", i) + 2
                s[i] == '\'' -> { i++; while (s[i] != '\'') i += if (s[i] == '\\') 2 else 1; i++ }
                s[i] == '"' -> i = string(i, arg(st, outer))
                s[i] == '}' && inTemplate && st.isEmpty() -> return i + 1
                s[i] in "([{" -> { st += Call(s[i] == '(' && Regex("(^|[^\\w])(tr|both)$").containsMatchIn(s.substring(maxOf(0, i - 6), i))); i++ }
                s[i] in ")]}" -> { st.removeAt(st.lastIndex); i++ }
                else -> { if (s[i] == ',') st.lastOrNull()?.let { it.arg++ }; i++ }
            }
            return i
        }
        string = { from, a ->
            val q = if (s.startsWith("\"\"\"", from)) "\"\"\"" else "\""
            var i = from + q.length
            val text = StringBuilder()
            while (!s.startsWith(q, i)) when {
                s.startsWith("\${", i) -> { i = code(i + 2, true, a); text.append('\u0000') }
                s[i] == '\\' && q.length == 1 -> { text.append(' '); i += 2 }
                s[i] == '$' && s[i + 1].isLetter() -> { i++; while (s[i].isLetterOrDigit() || s[i] == '_') i++; text.append('\u0000') }
                else -> text.append(s[i++])
            }
            out += Lit(text.toString(), a, s.take(from).count { it == '\n' } + 1)
            i + q.length
        }
        code(0, false, -1)
        return out
    }

    private companion object {
        val SKIP = setOf<String>("ServerText.kt")
        /** Kept, compared or sent, not shown as they are (see where each one is used): file → how the text starts. */
        val DATA = listOf(
            "Lang.kt" to "Português (Brasil)", "Skins.kt" to "Capa",
        )
        val WORDS = ("abrir acervo adicionar adicionada agora ajustes aleatorio amigos aparelho aparelhos apagar arquivo artista artistas atual baixada baixadas baixando baixar banda bandas busca buscar " +
            "cancelado cancelar capa celular cidade conta convite copiar criar curtida curtidas curtir da das de depois desligado dispositivo dos embaralhar entrar enviada enviado enviando enviar erro escolha " +
            "estilo faixa faixas falha falhou falharam fechar fila gosto hoje hora horas importar letra ligado limpar mais mandar mensagem minha minhas nada nenhuma nota notas nova novo ordenar para pausar perfil " +
            "pessoa pessoas pronto que remover ritmo sair salvar salvo seguir sem senha servidor seu sua suas tema tentar tirar tocando tocar todas toque trocar tudo uma usar usuario ver voltar").split(" ").toSet()
        /** A lone lower-case word is most often a key ("capa", "fila"); these are texts. */
        val LONE = setOf("erro", "falhou", "falharam", "cancelado", "faixa", "faixas", "banda", "bandas", "aparelho", "aparelhos", "hora", "horas", "enviada", "enviadas", "enviado", "ouvinte", "ouvintes", "vazio")
    }
}

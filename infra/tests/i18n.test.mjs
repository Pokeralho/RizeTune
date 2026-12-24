// The two languages of the web / PC interface: node --test "infra/tests/*.test.mjs"
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { keyOf, tr, translate, translateMsg, trMsg } from '../../apps/web/js/i18n.js';
import EN, { MESSAGES } from '../../apps/web/js/lang/en.js';
import { friendly } from '../../apps/web/local/match.js';
import { literals } from './literals.mjs';

const WEB = new URL('../../apps/web/', import.meta.url);
const read = (f) => readFileSync(new URL(f, WEB), 'utf8');
const sources = ['js', 'local'].flatMap((d) => readdirSync(new URL(`${d}/`, WEB)).filter((f) => f.endsWith('.js')).map((f) => `${d}/${f}`));
const lits = sources.flatMap((file) => literals(read(file)).map((l) => ({ ...l, file, at: `${file}:${l.line}`, key: (l.wrap === 'trc' ? `${l.ctx}::` : '') + keyOf(l.parts) })));
const used = new Map(lits.filter((l) => l.wrap).map((l) => [l.key, l.at]));

// the texts of the two pages: what localize() looks up
const pages = ['index.html', 'local/index.html'].map((f) => {
  const body = read(f).replace(/^[\s\S]*?<body>/, '').replace(/<!--[\s\S]*?-->|<(script|style)\b[\s\S]*?<\/\1>/g, '');
  return new Set([...[...body.matchAll(/>([^<]+)</g)].map((m) => m[1].trim()), ...[...body.matchAll(/\s(?:aria-label|title|placeholder|alt)="([^"]*)"/g)].map((m) => m[1])].filter(Boolean));
});
const inPages = new Set(pages.flatMap((p) => [...p]));

// Portuguese, as far as a scanner can tell: an accent, or one of the words the interface is made of
const ACCENT = /[áàâãéêíóôõúç]/i;
const WORDS = 'abrir|abra|adicionar|adicionada|agora|ainda|ajustes|algo|anterior|apagar|aqui|arquivos?|artistas?|baixar|baixando|biblioteca|buscar|busque|capas?|chamar|claro|colar|cole|com|compartilhar|conectad[oa]|conta|conversas?|copiad[oa]|copiar|criar|curtidas?|curtir|desde|desligad[oa]|desligar|digite|editar|entrar|enviar|enviad[oa]|envie|escolha|escolher|escuro|estilo|excluir|faixas?|falha|falhou|falta|fechar|fila|foto|grande|hoje|importada|importar|instalad[oa]s?|instalar|lendo|letras?|ligad[oa]|ligar|limpo|lista|mais|marcar|mensagem|menor|maior|nada|navegador|nenhuma?|nome|notas?|nova|novas?|novos?|ouvindo|ouvir|parado|pastas?|pausar|pausado|pelo|perfil|permitir|por|procurar|procurando|pronto|pular|quando|remover|removid[oa]|sair|salvar|salv[oa]|sem|senha|seus?|sim|sobre|suas?|tema|tentar|tocando|tocar|toque|todas|trocar|tudo|usar|usando|vazi[oa]|voltar|amigos|atual|atualizar|aceitar|baixadas|bom dia|boa|cancelar|carregando|conectando|convite|criad[oa]|digitando|digitar|dispositivos|energia|enviad[oa]s|falharam|gesto|idioma|ordenar|pessoas|pode|reconectando|repetir|restaurar|silenciar|sincronizando|velocidade|verificando';
const WORD = new RegExp(`(?<![\\w./#\\-="'\`:?&\\[$])(?:${WORDS})(?![\\w/\\-=\\]:(]|\\.\\w)`, 'i');
const GLUE = /\S\s(?:de|do|da|dos|das|um|uma|ao|que|pra|para|em|os)\s\S/i;
// markup goes, its readable attributes stay
const isPortuguese = (text) => { const t = text.replace(/\b(?:aria-label|title|placeholder|alt)="([^"]*)(?:"|$)/g, '> $1 <').replace(/<[^>]*>/g, ' ').replace(/\s(?:class|data-[\w-]+|href|id|style)="[^"]*"?/g, ' '); return ACCENT.test(t) || WORD.test(t) || GLUE.test(t); };

// Portuguese that is right to stay as it is. An entry has to be found, or the test asks to drop it.
const ALLOWED = {
  'js/discover.js': ['nada novo por aqui agora', 'nada novo nesse estilo agora', // caught right there and logged
    'Eletrônica'], // a key of STYLES (local/online.js)
  'js/look.js': ['Idioma / Language'], // both languages on purpose
  'js/i18n.js': ['Português (Brasil)'],
  'js/core.js': ['Capa', 'capa'], 'js/skins.js': ['<b>Capa</b>'], 'js/app.js': ['capa'], // the name (and id) of a style
  'js/share-code.js': ['com'], // a word songs are matched by
  'local/library.js': ['Artista desconhecido', 'Sem álbum', 'Baixadas', 'Músicas importadas'], // names saved in the library; shownName() / sourceName() translate them
  'local/api.js': ['Artista desconhecido', 'Sem álbum'],
};
const DATA = { 'local/online.js': /^(Matuê|Marília Mendonça|Zé Neto & Cristiano|Péricles|Grupo Menos É Mais|Baco Exu do Blues|Eletrônica|J. Cole)$/ }; // artists and styles
const DATA_FILES = new Set(['local/match.js', 'local/tags.js', 'local/taste.js', 'local/lrc.js', 'js/lang/en.js']); // words that songs are matched by (friendly()'s sentences are checked below)

test('every text the code translates is in the English dictionary', () => {
  assert.ok(used.size > 500, 'the scanner found the texts');
  assert.deepEqual([...used].filter(([k]) => EN[k] == null).map(([k, at]) => `${at} ${k}`), []);
});
test('the texts of index.html are in the dictionary', () => {
  assert.deepEqual([...inPages].filter((t) => isPortuguese(t) && EN[t] == null), []);
});
test('translated texts reach the page: the functions are imported, and ${…} is never inside plain quotes', () => {
  assert.deepEqual(lits.filter((l) => l.quoted && l.parts[0].includes('${')).map((l) => l.at), []);
  for (const file of sources.filter((f) => f !== 'js/i18n.js')) {
    const src = read(file), imported = /import \{([^}]*)\} from '[^']*i18n\.js'/.exec(src)?.[1].split(',').map((x) => x.trim()) ?? [];
    for (const fn of ['tr', 'trc', 'trMsg']) assert.equal(new RegExp(`(?<![\\w.$])${fn}[(\`]`).test(src), imported.includes(fn), `${file}: ${fn}`);
  }
});
test('no text of the dictionary is left over', () => {
  assert.deepEqual(Object.keys(EN).filter((k) => !used.has(k) && !inPages.has(k)), []);
});
test('translations keep the variable parts, the tags and the line breaks', () => {
  const marks = (s) => (s.match(/\{\d+\}|<\/?[a-z]+|\n/g) ?? []).sort().join(' ');
  for (const [k, v] of [...Object.entries(EN), ...Object.entries(MESSAGES)]) {
    assert.ok(v.trim(), k);
    if (marks(k) !== marks(v)) assert.fail(`${k} → ${v}`);
  }
  for (const [k, v] of Object.entries(EN)) assert.ok(!ACCENT.test(v), `still Portuguese? ${v}`);
});
test('no Portuguese text is shown without going through tr()', () => {
  const hits = [], spent = new Set();
  const messages = new Set(Object.keys(MESSAGES));
  for (const l of lits) {
    if (l.wrap || DATA_FILES.has(l.file) || /console\.\w+\((?:[^()]*,\s*)?$/.test(l.before) || /\btrc\($/.test(l.before)) continue;
    if (messages.has(keyOf(l.parts))) continue; // translated where it is shown (trMsg)
    for (const p of l.parts) {
      if (!isPortuguese(p) || DATA[l.file]?.test(p)) continue;
      const ok = ALLOWED[l.file]?.find((a) => p.includes(a));
      if (ok) spent.add(`${l.file} ${ok}`); else hits.push(`${l.at} ${p.trim().slice(0, 90)}`);
    }
  }
  assert.deepEqual(hits, []);
  assert.deepEqual(Object.entries(ALLOWED).flatMap(([f, a]) => a.map((x) => `${f} ${x}`)).filter((x) => !spent.has(x)), []);
});
test('the scanner sees Portuguese in strings, templates and markup, and leaves code alone', () => {
  const seen = (src) => literals(src).filter((l) => !l.wrap && l.parts.some(isPortuguese)).length;
  assert.equal(seen("toast('Fila vazia')"), 1);
  assert.equal(seen('x = `<b>${n} faixas</b>`'), 1);
  assert.equal(seen('x = `<i aria-label="Fim do loop"></i><i title="Remover ${n}"></i>`'), 1);
  assert.equal(seen('x = `<b>${tr`${n} faixas`}</b>`'), 0);
  assert.equal(seen("// 'Fila vazia'\nconst r = /'[^/]+ fila'/, s = tr('Fila');"), 0);
  assert.equal(seen("el.dataset.capa = 'x-capa'; $('#nota').id = 'capa-1';"), 0);
});
test('messages from the server and the PC app: whole, with a variable part, or untouched', () => {
  const en = (s) => translateMsg(MESSAGES, s);
  assert.equal(en('sessão expirada'), 'session expired');
  assert.equal(en('limite de 20 convites atingido'), "you've reached the limit of 20 invites");
  assert.equal(en('Só 3 de 10 músicas do backup estão no acervo agora — confira se as pastas terminaram de carregar.'), "Only 3 of the backup's 10 songs are in the library now — check that the folders have finished loading.");
  assert.equal(en('fonte indisponível: nenhuma fonte encontrada'), 'source unavailable: no source found');
  assert.equal(en('Permita o acesso à pasta “letras” (Ajustes → Suas músicas)'), 'Allow access to the folder “letras” (Settings → Your songs)');
  assert.equal(en('ERROR: something from yt-dlp'), 'ERROR: something from yt-dlp');
  assert.equal(en(undefined), '');
  assert.ok(!MESSAGES['invalid credentials'] && !MESSAGES['not found'], 'the code compares these');
});
test("a blocked network is still recognised in English (player.js asks for the Google account)", () => {
  const blocked = /bloqueando esta rede|blocking this network/;
  assert.ok(read('js/player.js').includes(blocked.source));
  for (const acc of ['', 'ok', 'ended']) {
    const { text } = friendly("Sign in to confirm you're not a bot", acc);
    assert.match(text, blocked); assert.match(translateMsg(MESSAGES, text), blocked);
  }
});
test("every sentence of friendly() has its English", () => {
  const said = [...read('local/match.js').matchAll(/say\('([^']+)'/g)].map((m) => m[1]);
  assert.ok(said.length > 8);
  assert.deepEqual(said.filter((s) => !MESSAGES[s]), []);
});
test('without a dictionary the Portuguese text comes out, filled in', () => {
  assert.equal(tr('Início'), 'Início');
  assert.equal(tr`Usar ${'Kakugan'}`, 'Usar Kakugan');
  assert.equal(translate(EN, 'Início', []), 'Home');
  assert.equal(translate(EN, Object.assign(['Usar ', ''], { raw: ['Usar ', ''] }), ['{0} $& x']), 'Use {0} $& x');
  assert.equal(trMsg('sessão expirada'), 'sessão expirada');
});

// Japanese lyrics helpers: script detection and kana → romaji (Hepburn). Pure, no DOM: unit-tested with `node --test`.
// Kanji readings come from kuromoji (loaded lazily in js/ja-worker.js); this module only turns its tokens into words.

const KANA = /[ぁ-ゖゝゞァ-ヺヽヾㇰ-ㇿｦ-ﾝ]/u;
const CJK = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}　-〿！-｠]/u;
const JA = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]/u;

/** Has hiragana or katakana (what tells Japanese apart from Chinese). */
export const hasKana = (s) => KANA.test(String(s ?? ''));
/** Has Chinese, Japanese or Korean characters (or their full-width punctuation): the line gets CJK typography. */
export const hasCJK = (s) => CJK.test(String(s ?? ''));
/** A line that needs a romaji reading: has kana or kanji. */
export const needsRomaji = (s) => JA.test(String(s ?? ''));
/** Rough time to sing a line without timings: a kana or kanji is a syllable, so it lasts longer than a Latin letter. */
export const singMs = (s) => {
  const t = String(s ?? ''), ja = t.match(/[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}]/gu)?.length ?? 0;
  return (t.length - ja) * 160 + ja * 360;
};
/** A song is treated as Japanese when any of its lines (or translations) has kana. */
export const isJapanese = (lines) => (lines ?? []).some((l) => hasKana(l?.text) || (l?.words ?? []).some((w) => hasKana(w.text)));

// ------------------------------------------------------------------ kana → romaji
const ROWS = {
  ア: 'a', イ: 'i', ウ: 'u', エ: 'e', オ: 'o',
  カ: 'ka', キ: 'ki', ク: 'ku', ケ: 'ke', コ: 'ko', ガ: 'ga', ギ: 'gi', グ: 'gu', ゲ: 'ge', ゴ: 'go',
  サ: 'sa', シ: 'shi', ス: 'su', セ: 'se', ソ: 'so', ザ: 'za', ジ: 'ji', ズ: 'zu', ゼ: 'ze', ゾ: 'zo',
  タ: 'ta', チ: 'chi', ツ: 'tsu', テ: 'te', ト: 'to', ダ: 'da', ヂ: 'ji', ヅ: 'zu', デ: 'de', ド: 'do',
  ナ: 'na', ニ: 'ni', ヌ: 'nu', ネ: 'ne', ノ: 'no',
  ハ: 'ha', ヒ: 'hi', フ: 'fu', ヘ: 'he', ホ: 'ho', バ: 'ba', ビ: 'bi', ブ: 'bu', ベ: 'be', ボ: 'bo',
  パ: 'pa', ピ: 'pi', プ: 'pu', ペ: 'pe', ポ: 'po',
  マ: 'ma', ミ: 'mi', ム: 'mu', メ: 'me', モ: 'mo', ヤ: 'ya', ユ: 'yu', ヨ: 'yo',
  ラ: 'ra', リ: 'ri', ル: 'ru', レ: 're', ロ: 'ro', ワ: 'wa', ヰ: 'i', ヱ: 'e', ヲ: 'o', ン: 'n', ヴ: 'vu',
  ァ: 'a', ィ: 'i', ゥ: 'u', ェ: 'e', ォ: 'o', ャ: 'ya', ュ: 'yu', ョ: 'yo', ヮ: 'wa', ヵ: 'ka', ヶ: 'ke',
};
const PAIRS = {
  シェ: 'she', ジェ: 'je', チェ: 'che', ティ: 'ti', ディ: 'di', トゥ: 'tu', ドゥ: 'du', テュ: 'tyu', デュ: 'dyu',
  ファ: 'fa', フィ: 'fi', フェ: 'fe', フォ: 'fo', フュ: 'fyu', ウィ: 'wi', ウェ: 'we', ウォ: 'wo',
  ヴァ: 'va', ヴィ: 'vi', ヴェ: 've', ヴォ: 'vo', ツァ: 'tsa', ツィ: 'tsi', ツェ: 'tse', ツォ: 'tso',
  イェ: 'ye', クァ: 'kwa', グァ: 'gwa', キェ: 'kye', ニェ: 'nye', ヒェ: 'hye',
};
// キャ kya, シャ sha, チャ cha, ジャ ja …
for (const k of 'キギシジチヂニヒビピミリ') {
  const stem = ROWS[k].slice(0, -1), y = /^(sh|ch|j)$/.test(stem) ? '' : 'y';
  PAIRS[k + 'ャ'] = stem + y + 'a'; PAIRS[k + 'ュ'] = stem + y + 'u'; PAIRS[k + 'ョ'] = stem + y + 'o';
}

/** Hiragana (and half-width katakana) → full-width katakana. */
export const toKatakana = (s) => String(s ?? '').normalize('NFKC').replace(/[ぁ-ゖゝゞ]/g, (c) => String.fromCharCode(c.charCodeAt(0) + 0x60));

/**
 * Kana (katakana or hiragana) → Hepburn romaji, lower case: っ doubles the next consonant (っち → tchi), ん before a
 * vowel or y is n', ー repeats the vowel before it (コーヒー → koohii), ゃゅょ and the small vowels form one sound.
 * Characters that are not kana pass through unchanged.
 */
export function kanaToRomaji(kana) {
  const s = toKatakana(kana);
  let out = '', geminate = false, afterN = false;
  for (let i = 0; i < s.length;) {
    const c = s[i];
    if (c === 'ッ') { geminate = true; i++; continue; }
    if (c === 'ー') { const v = /[aeiou]$/.exec(out); if (v && !afterN) out += v[0]; i++; continue; }
    let r = PAIRS[s.slice(i, i + 2)];
    if (r) i += 2; else { r = ROWS[c]; i++; }
    if (r === undefined) { out += c; geminate = false; afterN = false; continue; }
    if (afterN && /^[aeiouy]/.test(r)) out += "'";
    if (geminate) { if (r.startsWith('ch')) r = 't' + r; else if (/^[^aeiou]/.test(r)) r = r[0] + r; geminate = false; }
    out += r;
    afterN = c === 'ン';
  }
  return out;
}

// ------------------------------------------------------------------ kuromoji tokens → spaced romaji words
const PARTICLE = { は: 'wa', へ: 'e', を: 'o' };
const GLUE_AFTER = new Set(['動詞', '形容詞', '助動詞']); // what an inflection (た, ない, ます, て …) hangs on to
const TE = new Set(['て', 'で', 'ば', 'ちゃ', 'じゃ', 'たり', 'だり']);
const CLOSE = /^[、。，．,.!?！？」』）)\]】〉》…~〜～:;：；]+$/u;
const OPEN = /^[「『（(\[【〈《]+$/u;
const PUNCT = { '、': ',', '。': '.', '，': ',', '．': '.', '「': '"', '」': '"', '『': '"', '』': '"', '【': '[', '】': ']', '〈': '<', '〉': '>', '《': '<', '》': '>', '〜': '~', '…': '...' };
const punct = (s) => [...s.normalize('NFKC')].map((c) => PUNCT[c] ?? c).join('');
const isKanaOnly = (s) => /^[ぁ-ゖゝゞァ-ーｦ-ﾟ]+$/u.test(s);

/** Does token `t` belong to the word that `p` (the previous token) is in? Inflections and suffixes do. */
function glues(p, t) {
  if (!p) return false;
  if (p.pos === '接頭詞') return true; // お + 母さん
  if (t.pos === '助動詞') return GLUE_AFTER.has(p.pos); // 食べ+ませ+ん, 行っ+た; 好き だ stays apart
  if (t.pos === '助詞' && t.pos_detail_1 === '接続助詞' && TE.has(t.surface_form)) return GLUE_AFTER.has(p.pos); // 思っ+て
  if (t.pos_detail_1 === '接尾' && (t.pos === '動詞' || t.pos === '形容詞')) return true; // られる, っぽい
  if (t.pos === '名詞' && t.pos_detail_1 === '接尾' && p.pos === '名詞') return true; // 君+たち
  return false;
}

/**
 * kuromoji tokens ({ surface_form, reading, pos, pos_detail_1 }) → one romaji line, a space between words.
 * Particles are their own words (は → wa, へ → e, を → o); inflections stay on their verb (tabetakatta);
 * Latin words, numbers and punctuation pass through (、→ , and 。→ .).
 */
export function romanizeTokens(tokens) {
  const words = []; // { kana, lit } — kana is joined then converted, so っ across tokens (行っ+た) geminates
  let cur = null, prev = null, open = '';
  const flush = () => { if (cur) words.push(cur); cur = null; };
  for (const t of tokens ?? []) {
    const surf = t.surface_form ?? '';
    if (!surf.trim()) { flush(); prev = null; continue; } // spaces
    if (t.pos === '記号' || !/[\p{L}\p{N}]/u.test(surf)) {
      flush(); prev = null;
      if (surf === '・') continue;
      if (CLOSE.test(surf) && words.length) words.at(-1).tail = (words.at(-1).tail ?? '') + punct(surf);
      else if (OPEN.test(surf)) open += punct(surf);
      else words.push({ lit: punct(surf) });
      continue;
    }
    const reading = t.reading && t.reading !== '*' && isKanaOnly(t.reading) ? t.reading : isKanaOnly(surf) ? surf : null;
    const particle = t.pos === '助詞' ? PARTICLE[surf] : undefined;
    if (particle || !reading) { // a word of its own, already in Latin letters (or untranslatable)
      flush();
      words.push({ lit: particle ?? surf.normalize('NFKC'), head: open }); open = '';
      prev = particle ? t : null;
      continue;
    }
    if (cur && glues(prev, t)) cur.kana += reading;
    else { flush(); cur = { kana: reading, head: open }; open = ''; }
    prev = t;
  }
  flush();
  return words.map((w) => (w.head ?? '') + (w.lit ?? kanaToRomaji(w.kana)) + (w.tail ?? '')).join(' ')
    .replace(/\s+/g, ' ').trim();
}

/** Lines of text → the unique ones that need a reading (repeated choruses are tokenized once). */
export const uniqueJaLines = (texts) => [...new Set((texts ?? []).filter(needsRomaji))];

/** Stored choice for Japanese lyrics: 'orig' | 'roma' | 'both' (default). */
export const JA_MODES = ['orig', 'roma', 'both'];
export const jaMode = (v) => (JA_MODES.includes(v) ? v : 'both');

// Synthetic tests for the Japanese lyrics helpers (romaji, script detection): `node --test "infra/tests/*.test.mjs"`
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { hasCJK, hasKana, isJapanese, jaMode, kanaToRomaji, needsRomaji, romanizeTokens, singMs, toKatakana, uniqueJaLines } from '../../apps/web/js/ja.js';

// ------------------------------------------------------------------ kana → romaji
test('basic syllables, both scripts', () => {
  assert.equal(kanaToRomaji('ありがとう'), 'arigatou');
  assert.equal(kanaToRomaji('サクラ'), 'sakura');
  assert.equal(kanaToRomaji('しちつふじ'), 'shichitsufuji');
  assert.equal(kanaToRomaji('ヂヅヲ'), 'jizuo');
});

test('small ya/yu/yo combine with the consonant before', () => {
  assert.equal(kanaToRomaji('きょう'), 'kyou');
  assert.equal(kanaToRomaji('しゃしん'), 'shashin');
  assert.equal(kanaToRomaji('ちゅうい'), 'chuui');
  assert.equal(kanaToRomaji('じょうず'), 'jouzu');
  assert.equal(kanaToRomaji('りゅう'), 'ryuu');
  assert.equal(kanaToRomaji('ぴゃ'), 'pya');
});

test('small tsu doubles the next consonant, and before ch it is t', () => {
  assert.equal(kanaToRomaji('がっこう'), 'gakkou');
  assert.equal(kanaToRomaji('ちょっと'), 'chotto');
  assert.equal(kanaToRomaji('マッチ'), 'matchi');
  assert.equal(kanaToRomaji('いっしょ'), 'issho');
  assert.equal(kanaToRomaji('ざっし'), 'zasshi');
  assert.equal(kanaToRomaji('あっ'), 'a'); // a cut-off at the end is not written
});

test("n before a vowel or y is n', elsewhere plain n", () => {
  assert.equal(kanaToRomaji('げんいん'), "gen'in");
  assert.equal(kanaToRomaji('きんよう'), "kin'you");
  assert.equal(kanaToRomaji('しんぶん'), 'shinbun');
  assert.equal(kanaToRomaji('せんせい'), 'sensei');
  assert.equal(kanaToRomaji('ほん'), 'hon');
});

test('the long-vowel mark repeats the vowel before it', () => {
  assert.equal(kanaToRomaji('コーヒー'), 'koohii');
  assert.equal(kanaToRomaji('スーパー'), 'suupaa');
  assert.equal(kanaToRomaji('ラーメン'), 'raamen');
});

test('foreign sounds written in katakana', () => {
  assert.equal(kanaToRomaji('パーティー'), 'paatii');
  assert.equal(kanaToRomaji('ファン'), 'fan');
  assert.equal(kanaToRomaji('ヴァイオリン'), 'vaiorin');
  assert.equal(kanaToRomaji('チェック'), 'chekku');
  assert.equal(kanaToRomaji('ウィンドウ'), 'windou');
});

test('half-width katakana and non-kana characters', () => {
  assert.equal(toKatakana('ｶﾀｶﾅ'), 'カタカナ');
  assert.equal(kanaToRomaji('ｶﾀｶﾅ'), 'katakana');
  assert.equal(kanaToRomaji('ABCあ1'), 'ABCa1');
});

// ------------------------------------------------------------------ tokens → words
const T = (surface_form, reading, pos, pos_detail_1 = '*') => ({ surface_form, reading, pos, pos_detail_1 });

test('particles は, へ, を read wa, e, o and stand alone', () => {
  const r = romanizeTokens([T('僕', 'ボク', '名詞', '代名詞'), T('は', 'ハ', '助詞', '係助詞'), T('東京', 'トウキョウ', '名詞', '固有名詞'),
    T('へ', 'ヘ', '助詞', '格助詞'), T('夢', 'ユメ', '名詞', '一般'), T('を', 'ヲ', '助詞', '格助詞'), T('見る', 'ミル', '動詞', '自立')]);
  assert.equal(r, 'boku wa toukyou e yume o miru');
});

test('は inside a word is still ha', () => {
  assert.equal(romanizeTokens([T('花', 'ハナ', '名詞', '一般'), T('は', 'ハ', '助詞', '係助詞')]), 'hana wa');
  assert.equal(romanizeTokens([T('はじめ', 'ハジメ', '名詞', '一般')]), 'hajime');
});

test('inflections stay on their verb, so small tsu crosses token borders', () => {
  // 行っ + た, 待っ + て + いる, 食べ + たかっ + た
  assert.equal(romanizeTokens([T('行っ', 'イッ', '動詞', '自立'), T('た', 'タ', '助動詞')]), 'itta');
  assert.equal(romanizeTokens([T('待っ', 'マッ', '動詞', '自立'), T('て', 'テ', '助詞', '接続助詞'), T('いる', 'イル', '動詞', '非自立')]), 'matte iru');
  assert.equal(romanizeTokens([T('食べ', 'タベ', '動詞', '自立'), T('たかっ', 'タカッ', '助動詞'), T('た', 'タ', '助動詞')]), 'tabetakatta');
  assert.equal(romanizeTokens([T('信じ', 'シンジ', '動詞', '自立'), T('られ', 'ラレ', '動詞', '接尾'), T('ない', 'ナイ', '助動詞')]), 'shinjirarenai');
});

test('a copula after a noun is its own word', () => {
  assert.equal(romanizeTokens([T('好き', 'スキ', '名詞', '形容動詞語幹'), T('だ', 'ダ', '助動詞'), T('よ', 'ヨ', '助詞', '終助詞')]), 'suki da yo');
});

test('Latin words, spaces and punctuation pass through', () => {
  const r = romanizeTokens([T('Baby', undefined, '名詞', '固有名詞'), T(' ', undefined, '記号', '空白'), T('「', '「', '記号', '括弧開'),
    T('さよなら', 'サヨナラ', '感動詞'), T('」', '」', '記号', '括弧閉'), T('、', '、', '記号', '読点'), T('ね', 'ネ', '助詞', '終助詞'), T('!', undefined, '名詞', 'サ変接続')]);
  assert.equal(r, 'Baby "sayonara", ne!');
});

test('a kana word without a reading is read from its spelling', () => {
  assert.equal(romanizeTokens([T('きらきら', undefined, '副詞')]), 'kirakira');
  assert.equal(romanizeTokens([]), '');
});

// ------------------------------------------------------------------ detection
test('script detection: Japanese, Chinese, Korean, Latin', () => {
  assert.ok(hasKana('君の名は') && hasCJK('君の名は') && needsRomaji('君の名は'));
  assert.ok(!hasKana('我爱你') && hasCJK('我爱你'));
  assert.ok(hasCJK('사랑해') && !needsRomaji('사랑해'));
  assert.ok(!hasCJK('Hello world') && !needsRomaji('Hello world'));
  assert.ok(isJapanese([{ text: 'Oh yeah' }, { text: '夢を見た' }]));
  assert.ok(!isJapanese([{ text: '我爱你' }, { text: 'Hello' }]));
  assert.ok(isJapanese([{ text: '', words: [{ text: 'さくら' }] }]));
});

test('repeated lines are tokenized once; Latin lines are skipped', () => {
  assert.deepEqual(uniqueJaLines(['夢を見た', 'Oh yeah', '夢を見た', '', '空へ']), ['夢を見た', '空へ']);
});

test('the display mode falls back to both', () => {
  assert.equal(jaMode('roma'), 'roma');
  assert.equal(jaMode('orig'), 'orig');
  assert.equal(jaMode(null), 'both');
  assert.equal(jaMode('weird'), 'both');
});

test('a kana syllable takes longer to sing than a Latin letter', () => {
  assert.equal(singMs('abc'), 480);
  assert.equal(singMs('あい'), 720);
});

// ------------------------------------------------------------------ kuromoji integration (the vendored browser build + dictionary)
const VENDOR = fileURLToPath(new URL('../../apps/web/assets/vendor/kuromoji/', import.meta.url)).replace(/\\/g, '/');
test('kuromoji + IPADIC give readable romaji for kanji lines', { timeout: 120000 }, async (t) => {
  if (!fs.existsSync(VENDOR + 'kuromoji.js') || !fs.existsSync(VENDOR + 'dict/base.dat.gz')) return t.skip('kuromoji not vendored');
  // the browser build loads the dictionary with XMLHttpRequest: serve it from disk
  const had = globalThis.XMLHttpRequest;
  globalThis.XMLHttpRequest = class {
    open(_m, url) { this.url = url; }
    send() {
      fs.readFile(this.url, (e, b) => {
        if (e) { this.onerror?.(e); return; }
        this.status = 200; this.response = b.buffer.slice(b.byteOffset, b.byteOffset + b.byteLength); this.onload();
      });
    }
  };
  let kuromoji;
  try { kuromoji = createRequire(import.meta.url)(VENDOR + 'kuromoji.js'); } catch (e) { globalThis.XMLHttpRequest = had; return t.skip(`kuromoji did not load: ${e.message}`); }
  const tok = await new Promise((res, rej) => kuromoji.builder({ dicPath: VENDOR + 'dict/' }).build((e, x) => (e ? rej(e) : res(x))));
  globalThis.XMLHttpRequest = had;
  const ro = (s) => romanizeTokens(tok.tokenize(s.normalize('NFKC')));
  assert.equal(ro('君の名前を呼んでいた'), 'kimi no namae o yonde ita');
  assert.equal(ro('僕は知らない、でも待っている！'), 'boku wa shiranai, demo matte iru!');
  assert.equal(ro('東京へ行きたかった'), 'toukyou e ikitakatta');
  assert.equal(ro('学校で勉強した'), 'gakkou de benkyou shita');
  assert.equal(ro('コーヒーを飲みませんか？'), 'koohii o nomimasen ka?');
  assert.equal(ro('Baby 君が好きだよ'), 'Baby kimi ga suki da yo');
});

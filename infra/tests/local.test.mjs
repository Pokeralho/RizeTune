// Synthetic tests for RizeTune Local's pure helpers: `node --test "infra/tests/*.test.mjs"`
import test from 'node:test';
import assert from 'node:assert/strict';
import { score, rank, friendly, titleWords, artistWords, MAX_SCORE } from '../../apps/web/local/match.js';
import { parseLrc, pickLyrics, lyricNames, searchWords, findLyrics, findTimed, searchTyped, choices, cleanTitle } from '../../apps/web/local/lrc.js';

const yt = (title, channel, sec, extra = {}) => ({ title, channel, durationMs: sec * 1000, url: `https://www.youtube.com/watch?v=${title.length}`, ...extra });

// ------------------------------------------------------------------ matching
test('official audio beats live, cover and sped-up uploads', () => {
  const want = { title: 'Unravel', artist: 'TK from Ling tosite sigure', durationMs: 239000 };
  const list = [
    yt('Unravel (Live at Budokan)', 'TK from Ling tosite sigure', 241),
    yt('Unravel - Piano Cover', 'Animenz', 240),
    yt('unravel sped up', 'nightcore world', 190),
    yt('Unravel', 'TK from Ling tosite sigure - Topic', 239),
  ];
  assert.equal(rank(want, list)[0].channel, 'TK from Ling tosite sigure - Topic');
  assert.equal(rank(want, list).length, 1);
});

test('"live" inside a word does not count as a live version', () => {
  const want = { title: 'Stayin Alive', artist: 'Bee Gees', durationMs: 285000 };
  assert.ok(score(want, yt('Bee Gees - Stayin Alive (Official Video)', 'beegees', 290)) < 15);
});

test('a live song is accepted when the wanted title is the live one', () => {
  const want = { title: 'Hotel California (Live)', artist: 'Eagles', durationMs: 430000 };
  assert.equal(rank(want, [yt('Eagles - Hotel California (Live 1994)', 'Eagles', 432)]).length, 1);
});

test('a concert by any of its names is the live version that was asked for', () => {
  const want = { title: 'Paper River (Ao Vivo)', artist: 'Copper Lantern', durationMs: 155000 };
  const list = [yt('Copper Lantern - Paper River - TOP HITS', 'Top Hits', 148), yt('Copper Lantern - Paper River feat. Tin | Live DVD in Lisbon', 'Copper Lantern', 158), yt('Copper Lantern - Paper River | Blue Moments', 'Copper Lantern', 157)];
  assert.deepEqual(rank(want, list).map((c) => c.durationMs / 1000), [158, 157, 148]);
  assert.ok(score({ ...want, title: 'Paper River' }, list[1]) > MAX_SCORE); // the studio one was asked for
});

test('another song by the same artist with the same length is rejected', () => {
  const want = { title: 'Hello', artist: 'Adele', durationMs: 295000 };
  const list = [yt('Adele - Someone Like You', 'Adele', 290), yt('Adele - Hello (Official Music Video)', 'AdeleVEVO', 367)];
  const r = rank(want, list);
  assert.equal(r[0].title, 'Adele - Hello (Official Music Video)');
  assert.equal(r.length, 1);
});

test('"The" in an artist name is not used to match', () => {
  assert.deepEqual(artistWords('The Weeknd'), ['weeknd']);
  assert.deepEqual(artistWords('Anitta, Cardi B'), ['anitta']);
  const want = { title: 'Blinding Lights', artist: 'The Weeknd', durationMs: 200000 };
  assert.ok(score(want, yt('The Killers - Blinding Lights', 'The Killers', 200)) > score(want, yt('The Weeknd - Blinding Lights', 'TheWeekndVEVO', 203)));
});

test('non-Latin titles still match by words', () => {
  const want = { title: '夜に駆ける', artist: 'YOASOBI', durationMs: 261000 };
  assert.equal(rank(want, [yt('YOASOBI「夜に駆ける」Official Music Video', 'Ayase / YOASOBI', 261), yt('YOASOBI「群青」', 'Ayase / YOASOBI', 250)]).length, 1);
});

test('feat. and remaster suffixes are not required in the upload title', () => {
  assert.deepEqual(titleWords('Despacito (feat. Daddy Yankee)'), ['despacito']);
  assert.deepEqual(titleWords('Here Comes the Sun - Remastered 2019'), ['here', 'comes', 'sun']);
});

test('nothing believable → empty list; live streams are skipped', () => {
  const want = { title: 'Música Que Não Existe', artist: 'Ninguém', durationMs: 180000 };
  assert.deepEqual(rank(want, [yt('Top 10 gols da rodada', 'Esporte', 600), { ...yt('Música Que Não Existe', 'Ninguém', 0), durationMs: -1000 }]), []);
  assert.ok(MAX_SCORE > 30);
});

test('yt-dlp errors become Portuguese', () => {
  assert.equal(friendly(new Error('[youtube] abc: Sign in to confirm your age. This video may be inappropriate')).text, 'vídeo com restrição de idade');
  assert.equal(friendly('[youtube] abc: Sign in to confirm you’re not a bot').retry, true); // one more upload, then the network message
  assert.match(friendly('Sign in to confirm you’re not a bot').text, /VPN/);
  assert.match(friendly('Sign in to confirm you’re not a bot').text, /Entre com sua conta/);
  for (const [acc, re] of [['ok', /mesmo com sua conta/], ['ended', /Entre de novo/]]) {
    const t = friendly('Sign in to confirm you’re not a bot', acc).text;
    assert.match(t, re); assert.match(t, /bloqueando esta rede/); // the player looks for these words
  }
  assert.equal(friendly('ERROR: [youtube] x: Video unavailable').text, 'vídeo indisponível');
  assert.equal(friendly('getaddrinfo failed').text, 'sem internet');
  assert.equal(friendly('weird english error').text, 'não consegui tocar esta música');
});

// ------------------------------------------------------------------ lyrics
test('LRC: BOM, CRLF, metadata, several stamps per line, offset', () => {
  const l = parseLrc('﻿[ti:Song]\r\n[offset:+500]\r\n[00:01.00][00:10.50]Refrão\r\n[00:05.20]Verso\r\n');
  assert.equal(l.synced, true);
  assert.deepEqual(l.lines.map((x) => [x.t, x.text]), [[500, 'Refrão'], [4700, 'Verso'], [10000, 'Refrão']]);
});

test('LRC: [mm:ss], [mm:ss:xx] and 3-digit fractions', () => {
  const l = parseLrc('[01:02]a\n[01:03:50]b\n[01:04.123]c');
  assert.deepEqual(l.lines.map((x) => x.t), [62000, 63500, 64123]);
});

test('LRC: untimed lines in a synced file do not jump to the top', () => {
  const l = parseLrc('[00:03.00]one\n\nstray credit line\n[00:06.00]two');
  assert.deepEqual(l.lines.map((x) => x.text), ['one', 'two']);
});

test('LRC: same stamp twice = translation under the original', () => {
  const l = parseLrc('[00:01.00]こんにちは\n[00:01.00]Olá\n[00:04.00]さようなら');
  assert.equal(l.lines.length, 2);
  assert.equal(l.lines[0].sub, 'Olá');
});

test('LRC: enhanced word timings become words, tags never shown', () => {
  const l = parseLrc('[00:10.00]<00:10.00>Hello <00:10.60>world<00:11.20>');
  assert.equal(l.lines[0].text, 'Hello world');
  assert.deepEqual(l.lines[0].words.map((w) => [w.t, w.text]), [[10000, 'Hello'], [10600, 'world']]);
});

test('LRC: brackets inside a lyric line are kept', () => {
  assert.equal(parseLrc('[00:01.00]eu disse [baixinho]').lines[0].text, 'eu disse [baixinho]');
});

test('plain lyrics: trimmed, single blank lines kept between stanzas', () => {
  const l = parseLrc('\n\nlinha 1\nlinha 2\n\n\nlinha 3\n\n');
  assert.equal(l.synced, false);
  assert.deepEqual(l.lines.map((x) => x.text), ['linha 1', 'linha 2', '', 'linha 3']);
  assert.equal(parseLrc('   ').status, 'none');
});

test('LRCLIB: picks the same song, timed first, never a different song', () => {
  const hits = [
    { trackName: 'Other Song', artistName: 'Adele', duration: 295, syncedLyrics: '[00:01.00]x' },
    { trackName: 'Hello', artistName: 'Adele', duration: 296, plainLyrics: 'hello' },
    { trackName: 'Hello', artistName: 'Adele', duration: 299, syncedLyrics: '[00:01.00]hello' },
    { trackName: 'Hello', artistName: 'Lionel Richie', duration: 295, syncedLyrics: '[00:01.00]wrong' },
    { trackName: 'Hello', artistName: 'Adele', duration: 367, syncedLyrics: '[00:09.00]video' },
  ];
  const want = { title: 'Hello', artist: 'Adele', secs: 295 };
  assert.equal(pickLyrics(hits, want).text, '[00:01.00]hello');
  assert.equal(pickLyrics([hits[0], hits[3]], want), null);
  // another cut of the song: the words, without times that would be wrong
  assert.deepEqual([pickLyrics([hits[4]], want).text, pickLyrics([hits[4]], want).synced], ['video', false]);
  // no artist known: only a title that is the same and a length that agrees
  assert.equal(pickLyrics([hits[2]], { title: 'Hello', artist: null, secs: 295 }).synced, true);
  assert.equal(pickLyrics([hits[4]], { title: 'Hello', artist: null, secs: 295 }), null);
});
test('lyrics: an artist filed under a slightly longer name, when title and length are the same', () => {
  const hit = (artistName, duration, trackName = 'Rua de Papel') => [{ trackName, artistName, duration, syncedLyrics: '[00:01.00]x' }], want = { title: 'Rua de Papel', artist: 'Fula', secs: 200 };
  assert.ok(pickLyrics(hit('FulaB Dina', 201), want)?.synced); assert.ok(pickLyrics(hit('Fula', 200), { ...want, artist: 'FulaB' })?.synced);
  for (const h of [hit('FulaB', 206), hit('Fulanito', 200), hit('Beto', 200), hit('FulaB', 200, 'Rua de Papel e Tinta')]) assert.equal(pickLyrics(h, want), null);
});
test('lyrics: the song behind an upload title', () => {
  const first = (t, a) => { const n = lyricNames(t, a)[0]; return `${n.artist} / ${n.title}`; };
  const has = (t, a, artist, title) => assert.ok(lyricNames(t, a).some((n) => n.title === title && n.artist === artist), `${t}: ${JSON.stringify(lyricNames(t, a))}`);
  assert.equal(first('Redento', 'VMZ'), 'VMZ / Redento');
  has('VMZ - REDENTO (Ichigo) ft. Rodrigo Zin', 'VMZ', 'VMZ', 'REDENTO');
  has('Redento (Ichigo) (part. Rodrigo Zin)', 'VMZ', 'VMZ', 'Redento');
  assert.equal(first('REDENTO | VMZ (Prod. WB)', 'VMZ Oficial'), 'VMZ / REDENTO');
  has('Banda Tal - Uma Música Pt. 2 (Clipe Oficial)', 'Canal Qualquer', 'Banda Tal', 'Uma Música Pt. 2');
  assert.equal(first('Bohemian Rhapsody - Remastered 2011', 'Queen'), 'Queen / Bohemian Rhapsody');
  assert.equal(first('Numb [Official Music Video]', 'Linkin Park - Topic'), 'Linkin Park / Numb');
  assert.equal(first('Sequel (Part. 2)', 'Someone'), 'Someone / Sequel (Part. 2)');
  assert.equal(searchWords('VMZ - REDENTO (Ichigo) ft. Rodrigo Zin', 'VMZ'), 'VMZ REDENTO');
});
test('lyrics: looks on with the other names, and tells "none" from "no answer"', async () => {
  const asked = [];
  const db = [{ trackName: 'Redento', artistName: 'VMZ, Rodrigo Zin', duration: 276, plainLyrics: 'letra' }];
  const get = async (path, q) => { asked.push(path); return path === 'search' && (q.track_name ?? q.q).toLowerCase().endsWith('redento') ? db : path === 'search' ? [] : null; };
  assert.equal((await findLyrics(get, { title: 'VMZ - REDENTO (Ichigo) ft. Rodrigo Zin', artist: 'VMZ', secs: 290 })).text, 'letra');
  assert.ok(asked.length <= 6);
  assert.equal(await findLyrics(async () => null, { title: 'Nada', artist: 'X', secs: 100 }), null);
});
test('lyrics: an artist written in another way does not hide the song', async () => {
  const db = [{ trackName: 'Botas de Vidro', artistName: 'Fulano', duration: 137, syncedLyrics: '[00:01.00]verso', plainLyrics: 'verso' }, { trackName: 'Botas de Vidro', artistName: 'Outra Pessoa', duration: 166, plainLyrics: 'errada' }];
  const has = (q, h) => words(q).every((w) => words(`${h.artistName} ${h.trackName}`).includes(w)); // like LRCLIB: every word has to be there
  const get = async (path, q) => (path === 'search' ? db.filter((h) => has([q.track_name, q.artist_name, q.q].filter(Boolean).join(' '), h)) : null);
  const words = (s) => s.toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '').split(/\s+/);
  for (const artist of ['Acústico Fulano', 'F u l a n o', 'Fulano Ao Vivo - Topic']) {
    assert.equal((await findLyrics(get, { title: 'Botas de Vidro', artist, secs: 166 }))?.text, 'verso', artist);
    assert.equal((await findTimed(get, { title: 'Botas de Vidro', artist, secs: 166 }))[0]?.secs, 137, artist);
    assert.equal((await searchTyped(get, `${artist} Botas de Vidro`, { title: 'Botas de Vidro', artist }))[0].artistName, 'Fulano', artist);
  }
  assert.equal(searchWords('Botas de Vidro', 'F u l a n o'), 'Fulano Botas de Vidro');
  assert.equal(await findLyrics(get, { title: 'Botas de Vidro', artist: 'Beltrano', secs: 137 }), null); // someone else's song stays out
  assert.deepEqual(await searchTyped(get, 'outra coisa', { title: 'Botas de Vidro', artist: 'Fulano' }), []);
});
test('lyrics: the list to pick from puts the timed ones that fit first', () => {
  const l = choices([{ trackName: 'A', artistName: 'B', duration: 100, plainLyrics: 'p' }, { trackName: 'A', artistName: 'B', duration: 200, syncedLyrics: '[00:01.00]longe' }, { trackName: 'A', artistName: 'B', duration: 101, syncedLyrics: '[00:01.00]t' }, { trackName: 'vazia' }], 100);
  assert.deepEqual(l.map((x) => [x.synced, x.text]), [[true, '[00:01.00]t'], [false, 'p'], [false, 'longe']]);
});

test('cleanTitle drops video noise and features', () => {
  assert.equal(cleanTitle('Hello (Official Music Video) [4K]'), 'Hello');
  assert.equal(cleanTitle('Despacito ft. Daddy Yankee'), 'Despacito');
});

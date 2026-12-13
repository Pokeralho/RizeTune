// Synthetic tests for sharing: Código RizeTune, the QR encoder / decoder, the image scanner, fuzzy matching.
// `node --test "infra/tests/*.test.mjs"` — no DOM, no network, no real devices.
import test from 'node:test';
import assert from 'node:assert/strict';
import { encode, decodeMatrix, capacity, ECC, rsCorrect, rsEncode } from '../../apps/web/js/qr.js';
import { scan } from '../../apps/web/js/qr-scan.js';
import * as SC from '../../apps/web/js/share-code.js';

// deterministic pseudo-random numbers, so a failure can be replayed
let seed = 0x5eed;
const rnd = (k) => { seed = (Math.imul(seed, 1103515245) + 12345) >>> 0; return (seed >>> 8) % k; };
const randomText = (n) => {
  const pool = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 -_:/.?=&çãéíõú夜に駆ける';
  let s = ''; while (new TextEncoder().encode(s).length < n) s += pool[rnd(pool.length)];
  while (new TextEncoder().encode(s).length > n) s = s.slice(0, -1);
  return s;
};

// ------------------------------------------------------------------ Código RizeTune
const unravel = { title: 'Unravel', artist: { name: 'TK from Ling tosite sigure' }, album: { title: 'Fantastic Magic' }, durationMs: 239000 };

test('track code round-trips every field', async () => {
  const t = { title: 'Unravel', artist: { name: 'TK' }, album: { title: 'Unravel' }, durationMs: 239000 };
  const info = SC.trackInfo(t, { yt: 'https://www.youtube.com/watch?v=dQw4w9WgXcQ', dz: 123456, isrc: 'JPU901400123' });
  const code = SC.trackCode(info);
  assert.match(code, /^rize:t:[A-Za-z0-9_-]+$/);
  const p = await SC.parseCode(code);
  assert.equal(p.kind, 'track');
  assert.deepEqual(p.track, { artist: 'TK', title: 'Unravel', album: 'Unravel', seconds: 239, yt: 'dQw4w9WgXcQ', dz: 123456, isrc: 'JPU901400123' });
  // longer names: the ISRC and the Deezer id give way, the YouTube id stays
  const long = (await SC.parseCode(SC.trackCode(SC.trackInfo(unravel, { yt: 'dQw4w9WgXcQ', dz: 123456, isrc: 'JPU901400123' })))).track;
  assert.equal(long.yt, 'dQw4w9WgXcQ'); assert.equal(long.isrc, null); assert.equal(long.album, 'Fantastic Magic');
});

test('track codes stay under the limit, dropping optional fields first', async () => {
  for (let i = 0; i < 200; i++) {
    const t = { title: randomText(5 + rnd(140)), artist: randomText(2 + rnd(90)), album: randomText(rnd(90)), durationMs: rnd(600000) };
    const code = SC.trackCode(SC.trackInfo(t, { yt: 'abcdefghijk', dz: 99999999, isrc: 'USRC17607839' }));
    assert.ok(code.length <= SC.TRACK_MAX, `${code.length} > ${SC.TRACK_MAX}`);
    const back = (await SC.parseCode(code)).track;
    assert.ok(back.title.length > 0 && back.artist.length > 0);
    if (code.length < 100) assert.equal(back.yt, 'abcdefghijk'); // the YouTube id survives while there is room
  }
  const short = SC.trackCode(SC.trackInfo(unravel));
  assert.ok(short.length < 120, short);
});

test('album and playlist codes round-trip, compressed when that is shorter', async () => {
  const tracks = Array.from({ length: 14 }, (_, i) => SC.trackInfo({ title: `Faixa número ${i + 1}`, artist: i % 5 ? 'Legião Urbana' : 'Renato Russo', durationMs: 180000 + i * 1000 }, { yt: i % 3 ? null : 'abcdefghijk' }));
  const code = await SC.listCode('album', { name: 'Dois', artist: 'Legião Urbana', year: 1986 }, tracks);
  assert.match(code, /^rize:a:z\./);
  const p = await SC.parseCode(code);
  assert.equal(p.kind, 'album'); assert.equal(p.name, 'Dois'); assert.equal(p.artist, 'Legião Urbana'); assert.equal(p.year, 1986);
  assert.equal(p.tracks.length, 14);
  p.tracks.forEach((t, i) => { assert.equal(t.title, tracks[i].title); assert.equal(t.artist, tracks[i].artist); assert.equal(t.seconds, tracks[i].seconds); assert.equal(t.yt, tracks[i].yt); });
  const one = await SC.listCode('playlist', { name: 'Só uma' }, [SC.trackInfo(unravel)]);
  assert.match(one, /^rize:p:/);
  assert.equal((await SC.parseCode(one)).tracks[0].artist, 'TK from Ling tosite sigure');
});

test('.rize file round-trips a long playlist', async () => {
  const tracks = Array.from({ length: 300 }, (_, i) => SC.trackInfo({ title: randomText(12), artist: randomText(8), durationMs: 200000 + i }));
  const file = SC.listFile('playlist', { name: 'Grande' }, tracks);
  const p = await SC.parseCode(file);
  assert.equal(p.kind, 'playlist'); assert.equal(p.tracks.length, 300); assert.equal(p.tracks[299].title, tracks[299].title);
});

test('codes are found inside links, chat messages and broken lines', async () => {
  const code = SC.trackCode(SC.trackInfo(unravel));
  const link = SC.linkFor(code, 'https://radio.example.org/');
  assert.equal(link, `https://radio.example.org/#/r/t/${code.slice(7)}`);
  for (const text of [link, `olha essa: ${code} 🙂`, code.slice(0, 30) + '\n' + code.slice(30), `  ${code}\n`]) {
    assert.equal((await SC.parseCode(text)).track.title, 'Unravel', text);
  }
  assert.equal(await SC.parseCode('uma frase qualquer'), null);
  await assert.rejects(SC.parseCode('rize:t:AAAAAAAAAAAA'), /danificado/);
  assert.ok(SC.looksLikeCode(link) && !SC.looksLikeCode('rize'));
});

test('readable fallbacks for people without RizeTune', () => {
  const o = SC.trackInfo(unravel);
  assert.equal(SC.human(o), 'TK from Ling tosite sigure — Unravel');
  assert.equal(SC.youtubeLink(o), 'https://www.youtube.com/results?search_query=TK%20from%20Ling%20tosite%20sigure%20Unravel');
  assert.equal(SC.youtubeLink({ ...o, yt: 'dQw4w9WgXcQ' }), 'https://www.youtube.com/watch?v=dQw4w9WgXcQ');
});

// ------------------------------------------------------------------ fuzzy matching
test('library matching: same song with accents, feat. and ±3 s; not a different song', () => {
  const want = { artist: 'Anitta', title: 'Envolver', seconds: 193 };
  const lib = [
    { title: 'Envolver (feat. Ninguém)', artist: { name: 'ANITTA' }, durationMs: 195000 },
    { title: 'Envolver', artist: { name: 'Anitta' }, durationMs: 260000 }, // a live / extended version
    { title: 'Girl From Rio', artist: { name: 'Anitta' }, durationMs: 193000 },
  ];
  assert.equal(SC.bestMatch(want, lib), lib[0]);
  assert.equal(SC.matchScore({ artist: 'Legião Urbana', title: 'Tempo Perdido', seconds: 300 }, { title: 'Tempo perdido', artist: 'Legiao Urbana', durationMs: 302000 }) > 0.8, true);
  assert.equal(SC.matchScore({ artist: 'Legião Urbana', title: 'Tempo Perdido', seconds: 300 }, { title: 'Tempo Perdido', artist: 'Capital Inicial', durationMs: 300000 }), 0);
  assert.equal(SC.matchScore({ artist: 'YOASOBI', title: '夜に駆ける', seconds: 261 }, { title: '夜に駆ける', artist: { name: 'YOASOBI' }, durationMs: 261500 }) > 0.8, true);
  assert.equal(SC.bestMatch({ artist: 'X', title: 'Nada', seconds: 100 }, lib), null);
  // unknown length on one side still matches on names
  assert.ok(SC.matchScore({ artist: 'Anitta', title: 'Envolver' }, lib[0]) > 0.8);
});

// ------------------------------------------------------------------ QR encoder ⇄ decoder
test('QR encode → decode for random payloads at every version and level', () => {
  for (let v = 1; v <= 40; v++) for (const e of ['L', 'M', 'Q', 'H']) {
    const n = Math.max(1, capacity(v, ECC[e]) - rnd(3));
    const text = randomText(n);
    const q = encode(text, { ecc: e, minVersion: v });
    assert.equal(q.version, v);
    assert.equal(q.size, 17 + 4 * v);
    const r = decodeMatrix(q.get, q.size);
    assert.ok(r, `v${v}${e} did not decode`);
    assert.equal(r.text, text); assert.equal(r.ecc, e); assert.equal(r.version, v);
  }
});

test('QR picks the smallest version, every mask decodes', () => {
  assert.equal(encode('rize', { ecc: 'M' }).version, 1);
  assert.equal(encode('x'.repeat(capacity(5, ECC.H) + 1), { ecc: 'H' }).version, 6);
  assert.throws(() => encode('x'.repeat(capacity(10, ECC.M) + 1), { ecc: 'M', maxVersion: 10 }), /longo demais/);
  for (let mask = 0; mask < 8; mask++) {
    const q = encode('https://radio.example.org/#/r/t/eyJhIjoiQSIsInQiOiJCIn0', { ecc: 'Q', mask });
    assert.equal(q.mask, mask); assert.equal(decodeMatrix(q.get, q.size).text, 'https://radio.example.org/#/r/t/eyJhIjoiQSIsInQiOiJCIn0');
  }
});

// Reference matrix written by ZXing-C++ (zxing-wasm writer 3.1.7) for this text at level M: it chose mask 1 too.
const ZXING_V2M = ["#######.##..#.##..#######", "#.....#..##..#..#.#.....#", "#.###.#.#.##.##.#.#.###.#", "#.###.#.....##..#.#.###.#", "#.###.#...##...#..#.###.#",
  "#.....#.###.....#.#.....#", "#######.#.#.#.#.#.#######", ".........##.#.#..........", "#.#...##.#.#####...#..#.#", "#.#..#.###.###..#..#..###", ".##.###..##.#..#.#..##..#",
  "##...#.##..###....#.##.#.", "##..###..##.##..#.#..#.#.", "....#..##...#..##.##.#..#", "##..#.###.#.####.#..#.#.#", "..........###.###..#....#", "##..#.###....##.#####..##",
  "........##...##.#...#.###", "#######.##.#....#.#.##..#", "#.....#......#.##...##.##", "#.###.#...####.######..##", "#.###.#...#.#...##..##.#.", "#.###.#.##..####.##.#####",
  "#.....#...###.#.#.#.#....", "#######.#....##.#.##....#"];
test('QR known vector: identical to ZXing-C++ output, module for module', () => {
  const q = encode('rize:t:eyJhIjoiQSJ9', { ecc: 'M' });
  assert.equal(q.mask, 1);
  assert.deepEqual(Array.from({ length: q.size }, (_, y) => Array.from({ length: q.size }, (_, x) => (q.get(x, y) ? '#' : '.')).join('')), ZXING_V2M);
});

test('QR format information matches the standard table for every level and mask', () => {
  const TABLE = { L: ['111011111000100', '111001011110011', '111110110101010', '111100010011101', '110011000101111', '110001100011000', '110110001000001', '110100101110110'],
    M: ['101010000010010', '101000100100101', '101111001111100', '101101101001011', '100010111111001', '100000011001110', '100111110010111', '100101010100000'],
    Q: ['011010101011111', '011000001101000', '011111100110001', '011101000000110', '010010010110100', '010000110000011', '010111011011010', '010101111101101'],
    H: ['001011010001001', '001001110111110', '001110011100111', '001100111010000', '000011101100010', '000001001010101', '000110100001100', '000100000111011'] };
  for (const e of Object.keys(TABLE)) for (let mask = 0; mask < 8; mask++) {
    const q = encode('RizeTune', { ecc: e, mask }), N = q.size;
    // bits 14 … 0 along the second copy: column 8 bottom-up is bits 0–6, row 8 right part is bits 7–14
    const bits = [];
    for (let i = 14; i >= 8; i--) bits.push(q.get(8, N - 15 + i) ? 1 : 0);
    for (let i = 7; i >= 0; i--) bits.push(q.get(N - 1 - i, 8) ? 1 : 0);
    assert.equal(bits.join(''), TABLE[e][mask], `${e}${mask}`);
  }
});

test('Reed–Solomon corrects up to half the check bytes, and refuses (almost always) beyond that', () => {
  let refused = 0, beyond = 0;
  for (let k = 0; k < 300; k++) {
    const ec = [10, 16, 22, 28, 30][rnd(5)], data = Uint8Array.from({ length: 5 + rnd(40) }, () => rnd(256));
    const good = rsEncode(data, ec), bad = good.slice(), errs = rnd(ec / 2 + 3);
    const at = new Set(); while (at.size < errs) at.add(rnd(bad.length));
    for (const i of at) bad[i] ^= 1 + rnd(255);
    const ok = rsCorrect(bad, ec);
    if (errs <= ec / 2) { assert.ok(ok, `${errs} errors, ${ec} check bytes`); assert.deepEqual(bad, good); }
    else { beyond++; if (!ok) refused++; }
  }
  assert.ok(refused >= beyond * 0.95, `${refused}/${beyond}`);
});

test('QR survives damaged modules (logo area, scratches) within its error-correction budget', () => {
  for (let i = 0; i < 40; i++) {
    const text = SC.trackCode(SC.trackInfo({ title: randomText(10 + rnd(60)), artist: randomText(4 + rnd(30)), durationMs: rnd(400000) }, { yt: 'abcdefghijk' }));
    const q = encode(text, { ecc: 'H' });
    const m = q.modules.slice(), N = q.size, c = Math.max(5, Math.round(N * 0.22)) | 1, s = (N - c) / 2;
    for (let y = s; y < s + c; y++) for (let x = s; x < s + c; x++) m[y * N + x] = 0; // the bar mark covers the centre
    const r = decodeMatrix((x, y) => m[y * N + x] === 1, N);
    assert.equal(r?.text, text, `v${q.version}`);
  }
});

// ------------------------------------------------------------------ the image scanner
function render(q, { ms = 4, ang = 0, persp = 0, noise = 0, invert = false, mirror = false } = {}) {
  const N = q.size, W = Math.ceil((N + 14) * ms * 1.45), d = new Uint8ClampedArray(W * W * 4);
  const c = Math.cos(-ang), s = Math.sin(-ang);
  for (let y = 0; y < W; y++) for (let x = 0; x < W; x++) {
    let X = x + 0.5 - W / 2, Y = y + 0.5 - W / 2;
    const z = 1 + persp * Y / W; X /= z; Y /= z;
    let u = (X * c - Y * s) / ms + N / 2, v = (X * s + Y * c) / ms + N / 2;
    if (mirror) [u, v] = [v, u];
    let L = q.get(Math.floor(u), Math.floor(v)) ? 28 : 232;
    if (u < -4 || v < -4 || u >= N + 4 || v >= N + 4) L = 110 + (((x >> 4) + (y >> 4)) % 2) * 70; // a busy background
    if (invert) L = 255 - L;
    L += (rnd(1000) / 1000 - 0.5) * noise;
    const o = (y * W + x) * 4; d[o] = d[o + 1] = d[o + 2] = L; d[o + 3] = 255;
  }
  return { d, W };
}
test('scanner reads codes turned, tilted, noisy, mirrored and inverted', () => {
  const cases = [{ ms: 3 }, { ms: 5.5, ang: 0.35 }, { ms: 4.2, ang: Math.PI / 2 + 0.05, noise: 70 }, { ms: 6, ang: Math.PI, persp: 0.2 }, { ms: 4.5, ang: -0.7 }, { ms: 4, mirror: true }, { ms: 4, invert: true }];
  let n = 0, ok = 0;
  for (const v of [2, 4, 6, 7, 9, 10, 13, 17, 22]) for (const e of ['M', 'H']) {
    const text = randomText(Math.max(1, capacity(v, ECC[e]) - rnd(3)));
    const q = encode(text, { ecc: e, minVersion: v });
    for (const c of cases) { const { d, W } = render(q, c); n++; if (scan(d, W, W)?.text === text) ok++; else console.log('scan miss', v, e, JSON.stringify(c)); }
  }
  assert.ok(ok / n >= 0.97, `${ok}/${n}`);
});
test('scanner returns null when there is no code', () => {
  const W = 200, d = new Uint8ClampedArray(W * W * 4);
  for (let i = 0; i < d.length; i += 4) { const v = (i / 4) % W < 100 ? 30 : 220; d[i] = d[i + 1] = d[i + 2] = v; d[i + 3] = 255; }
  assert.equal(scan(d, W, W), null);
});

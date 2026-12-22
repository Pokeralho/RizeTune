// Synthetic tests for the high-quality formats: tag/stream-info parsing of AIFF, ALAC, WavPack, Monkey's Audio, DSF,
// DSDIFF and WebM, the AIFF → WAV conversion of the web edition, and the HI-RES badge. `node --test "infra/tests/*.test.mjs"`
import test from 'node:test';
import assert from 'node:assert/strict';
import { readTags } from '../../apps/web/local/tags.js';

// library.js / core.js expect a browser: just enough of one for their pure helpers
globalThis.window ??= { RM_LOCAL: true };
globalThis.location ??= { hostname: 'localhost', protocol: 'http:' };
Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: { m: new Map(), getItem(k) { return this.m.get(k) ?? null; }, setItem(k, v) { this.m.set(k, String(v)); }, removeItem(k) { this.m.delete(k); } } });
const { aiffToWav, unplayableHere } = await import('../../apps/web/local/library.js');
const { techBadge, isHiRes } = await import('../../apps/web/js/core.js');

// ------------------------------------------------------------------ byte builders
const cat = (...parts) => { const n = parts.reduce((s, p) => s + p.length, 0), o = new Uint8Array(n); let i = 0; for (const p of parts) { o.set(p, i); i += p.length; } return o; };
const ascii = (s) => Uint8Array.from(s, (c) => c.charCodeAt(0));
const utf8 = (s) => new TextEncoder().encode(s);
const be = (v, n) => { const o = new Uint8Array(n); for (let i = n - 1; i >= 0; i--) { o[i] = Number(BigInt(v) & 0xffn); v = BigInt(v) >> 8n; } return o; };
const le = (v, n) => be(v, n).reverse();
const file = (bytes, name = 'x') => new File([bytes], name);

/** ID3v2.3 with TIT2 / TPE1 / TALB / TRCK (Latin-1). */
function id3(tags) {
  const frames = Object.entries(tags).map(([id, text]) => { const body = cat(new Uint8Array([0]), ascii(text)); return cat(ascii(id), be(body.length, 4), new Uint8Array(2), body); });
  const body = cat(...frames);
  const n = body.length, ss = new Uint8Array([(n >> 21) & 0x7f, (n >> 14) & 0x7f, (n >> 7) & 0x7f, n & 0x7f]);
  return cat(ascii('ID3'), new Uint8Array([3, 0, 0]), ss, body);
}
/** APEv2 tag (footer only, as WavPack / Monkey's Audio write it). */
function apev2(items, cover) {
  const parts = Object.entries(items).map(([k, v]) => { const val = utf8(v); return cat(le(val.length, 4), le(0, 4), ascii(k), new Uint8Array([0]), val); });
  if (cover) { const val = cat(ascii('cover.png\0'), cover); parts.push(cat(le(val.length, 4), le(2, 4), ascii('Cover Art (Front)'), new Uint8Array([0]), val)); }
  const body = cat(...parts);
  return cat(body, ascii('APETAGEX'), le(2000, 4), le(body.length + 32, 4), le(parts.length, 4), le(0, 4), new Uint8Array(8));
}
const ext80 = (rate) => { const e = Math.floor(Math.log2(rate)); return cat(be(16383 + e, 2), be(BigInt(rate) << BigInt(63 - e), 8)); };
function aiff({ rate, ch, bits, frames, comp, samples, extra = [] }) {
  const bps = Math.ceil(bits / 8);
  const data = samples ?? new Uint8Array(frames * ch * bps);
  const comm = cat(be(ch, 2), be(frames, 4), be(bits, 2), ext80(rate), comp ? cat(ascii(comp), new Uint8Array([0, 0])) : new Uint8Array());
  const chunks = [cat(ascii('COMM'), be(comm.length, 4), comm), cat(ascii('SSND'), be(data.length + 8, 4), new Uint8Array(8), data), ...extra];
  const body = cat(ascii(comp ? 'AIFC' : 'AIFF'), ...chunks);
  return cat(ascii('FORM'), be(body.length, 4), body);
}
const chunkBE = (id, body) => cat(ascii(id), be(body.length, 4), body, body.length % 2 ? new Uint8Array(1) : new Uint8Array());

// ------------------------------------------------------------------ AIFF
test('AIFF 24-bit / 96 kHz with an ID3 chunk', async () => {
  const tag = id3({ TIT2: 'Unravel', TPE1: 'TK', TALB: 'Fantastic Magic', TRCK: '3/12' });
  const t = await readTags(file(aiff({ rate: 96000, ch: 2, bits: 24, frames: 96000 * 2, extra: [chunkBE('ID3 ', tag)] })));
  assert.equal(t.codec, 'AIFF');
  assert.equal(t.lossless, true);
  assert.deepEqual([t.sampleRate, t.bitDepth, t.channels, t.durationMs], [96000, 24, 2, 2000]);
  assert.deepEqual([t.title, t.artist, t.album, t.trackNo], ['Unravel', 'TK', 'Fantastic Magic', 3]);
});

test('AIFC: sowt is lossless, µ-law is not; NAME / AUTH chunks as a fallback', async () => {
  const s = await readTags(file(aiff({ rate: 44100, ch: 2, bits: 16, frames: 44100, comp: 'sowt', extra: [chunkBE('NAME', ascii('Title')), chunkBE('AUTH', ascii('Who'))] })));
  assert.deepEqual([s.codec, s.lossless, s.sampleRate, s.durationMs, s.title, s.artist], ['AIFF', true, 44100, 1000, 'Title', 'Who']);
  const u = await readTags(file(aiff({ rate: 8000, ch: 1, bits: 16, frames: 8000, comp: 'ulaw' })));
  assert.equal(u.lossless, false);
});

// ------------------------------------------------------------------ ALAC
test('ALAC 24-bit / 192 kHz: rate and depth come from the magic cookie', async () => {
  const box = (t, ...b) => { const body = cat(...b); return cat(be(body.length + 8, 4), ascii(t), body); };
  const full = (t, ...b) => box(t, new Uint8Array(4), ...b);
  const cookie = cat(be(4096, 4), new Uint8Array([0, 24, 40, 10, 14, 2]), be(255, 2), be(0, 4), be(0, 4), be(192000, 4));
  const entry = box('alac', new Uint8Array(6), be(1, 2), new Uint8Array(8), be(2, 2), be(24, 2), new Uint8Array(4), be(0, 4), full('alac', cookie));
  const stbl = box('stbl', full('stsd', be(1, 4), entry));
  const moov = box('moov', full('mvhd', be(0, 4), be(0, 4), be(192000, 4), be(192000 * 5, 4), new Uint8Array(80)),
    box('trak', box('mdia', box('minf', stbl))));
  const t = await readTags(file(cat(box('ftyp', ascii('M4A '), be(0, 4)), moov)));
  assert.deepEqual([t.codec, t.lossless, t.sampleRate, t.bitDepth, t.channels, t.durationMs], ['ALAC', true, 192000, 24, 2, 5000]);
});

// ------------------------------------------------------------------ WavPack
test('WavPack: 24-bit header, odd sample rate sub-block, APEv2 tags and cover', async () => {
  const png = cat(new Uint8Array([0x89, 0x50, 0x4e, 0x47]), new Uint8Array(20));
  // flags: 3 bytes/sample (2), stereo, rate index 15 (custom) → ID_SAMPLE_RATE 0x27 = 352800
  const flags = 2 | (15 << 23);
  const meta = cat(new Uint8Array([0x27 | 0x40, 2]), le(352800, 3), new Uint8Array(1));
  const block = cat(ascii('wvpk'), le(24 + meta.length, 4), le(0x410, 2), new Uint8Array([0, 0]), le(352800 * 3, 4), le(0, 4), le(4096, 4), le(flags, 4), le(0, 4), meta);
  const t = await readTags(file(cat(block, new Uint8Array(1000), apev2({ Title: 'Kakugan', Artist: 'Ghoul', Album: 'Anteiku', Track: '7/10', Year: '2014', REPLAYGAIN_TRACK_GAIN: '-6.5 dB' }, png))));
  assert.deepEqual([t.codec, t.lossless, t.bitDepth, t.channels, t.sampleRate, t.durationMs], ['WAVPACK', true, 24, 2, 352800, 3000]);
  assert.deepEqual([t.title, t.artist, t.album, t.trackNo, t.year, t.rgTrackDb], ['Kakugan', 'Ghoul', 'Anteiku', 7, 2014, -6.5]);
  assert.equal(t.picture.mime, 'image/png');
  assert.equal(t.picture.data.length, png.length);
});

test('WavPack hybrid (lossy) is not called lossless; standard rate table; ID3v1 after the APE tag', async () => {
  const flags = 1 | 8 | (9 << 23); // 16-bit, hybrid, 44.1 kHz
  const block = cat(ascii('wvpk'), le(24, 4), le(0x407, 2), new Uint8Array([0, 0]), le(44100 * 10, 4), le(0, 4), le(4096, 4), le(flags, 4), le(0, 4));
  const v1 = cat(ascii('TAG'), new Uint8Array(125));
  const t = await readTags(file(cat(block, apev2({ Title: 'Lossy' }), v1)));
  assert.deepEqual([t.lossless, t.bitDepth, t.sampleRate, t.durationMs, t.title], [false, 16, 44100, 10000, 'Lossy']);
});

// ------------------------------------------------------------------ Monkey's Audio
test("Monkey's Audio (3.99 header) with APEv2", async () => {
  const desc = cat(ascii('MAC '), le(3990, 2), le(0, 2), le(52, 4), le(24, 4), le(0, 4), le(44, 4), le(0, 4), le(0, 4), le(0, 4), new Uint8Array(16));
  // header: level 2000, flags 0, 73728·4 blocks/frame, final 1000, 3 frames, 24-bit, 2 ch, 96 kHz
  const hdr = cat(le(2000, 2), le(0, 2), le(294912, 4), le(1000, 4), le(3, 4), le(24, 2), le(2, 2), le(96000, 4));
  const t = await readTags(file(cat(desc, hdr, new Uint8Array(500), apev2({ Title: 'Glassy Sky', Artist: 'Donna Burke', Disc: '2' }))));
  assert.deepEqual([t.codec, t.lossless, t.bitDepth, t.channels, t.sampleRate], ['APE', true, 24, 2, 96000]);
  assert.equal(t.durationMs, Math.round((2 * 294912 + 1000) / 96000 * 1000));
  assert.deepEqual([t.title, t.artist, t.discNo], ['Glassy Sky', 'Donna Burke', 2]);
});

test("Monkey's Audio old header (3.97), behind an ID3v2 tag", async () => {
  // level 3000, flags 0 → 16-bit, 2 ch, 44.1 kHz, 2 frames, final 100
  const hdr = cat(ascii('MAC '), le(3970, 2), le(3000, 2), le(0, 2), le(2, 2), le(44100, 4), le(0, 4), le(0, 4), le(2, 4), le(100, 4));
  const t = await readTags(file(cat(id3({ TIT2: 'Old' }), hdr, new Uint8Array(100))));
  assert.deepEqual([t.codec, t.bitDepth, t.sampleRate, t.title], ['APE', 16, 44100, 'Old']);
  assert.equal(t.durationMs, Math.round((294912 + 100) / 44100 * 1000));
});

// ------------------------------------------------------------------ DSD
test('DSF (DSD64) with ID3v2 at the metadata pointer', async () => {
  const tag = id3({ TIT2: 'Kanon', TPE1: 'Orchestra' });
  const rate = 2822400, count = rate * 3, data = new Uint8Array(4096 * 2);
  const total = 28 + 52 + 12 + data.length + tag.length;
  const f = cat(ascii('DSD '), le(28, 8), le(total, 8), le(28 + 52 + 12 + data.length, 8),
    ascii('fmt '), le(52, 8), le(1, 4), le(0, 4), le(2, 4), le(2, 4), le(rate, 4), le(1, 4), le(count, 8), le(4096, 4), le(0, 4),
    ascii('data'), le(12 + data.length, 8), data, tag);
  const t = await readTags(file(f));
  assert.deepEqual([t.codec, t.lossless, t.bitDepth, t.sampleRate, t.channels, t.durationMs], ['DSD64', true, 1, 2822400, 2, 3000]);
  assert.deepEqual([t.title, t.artist], ['Kanon', 'Orchestra']);
  assert.equal(techBadge({ audio: { ...t, codec: t.codec } }).text, 'DSD64 • 2.8 MHz • Hi-Res • Local');
});

test('DSDIFF (DSD128) with DIIN title / artist', async () => {
  const ck = (id, body) => cat(ascii(id), be(body.length, 8), body, body.length % 2 ? new Uint8Array(1) : new Uint8Array());
  const rate = 5644800, secs = 2, ch = 2;
  const prop = cat(ascii('SND '), ck('FS  ', be(rate, 4)), ck('CHNL', cat(be(ch, 2), ascii('SLFTSRGT'))), ck('CMPR', ascii('DSD \x0enot compressed\0')));
  const txt = (s) => cat(be(s.length, 4), ascii(s));
  const body = cat(ascii('DSD '), ck('FVER', be(0x01050000, 4)), ck('PROP', prop), ck('DIIN', cat(ck('DITI', txt('Title DFF')), ck('DIAR', txt('Artist DFF')))), ck('DSD ', new Uint8Array(rate / 8 * ch * secs)));
  const t = await readTags(file(cat(ascii('FRM8'), be(body.length, 8), body)));
  assert.deepEqual([t.codec, t.sampleRate, t.channels, t.durationMs, t.title, t.artist], ['DSD128', 5644800, 2, 2000, 'Title DFF', 'Artist DFF']);
});

// ------------------------------------------------------------------ WebM (YouTube downloads)
test('WebM / Opus: codec, rate, channels and duration from the EBML header', async () => {
  const el = (id, body) => { const n = body.length; return cat(be(id, id > 0xffffff ? 4 : id > 0xffff ? 3 : id > 0xff ? 2 : 1), new Uint8Array([0x01]), be(n, 7), body); };
  const f64 = (v) => { const b = new Uint8Array(8); new DataView(b.buffer).setFloat64(0, v); return b; };
  const f32 = (v) => { const b = new Uint8Array(4); new DataView(b.buffer).setFloat32(0, v); return b; };
  const info = el(0x1549a966, cat(el(0x2ad7b1, be(1000000, 3)), el(0x4489, f64(213456))));
  const tracks = el(0x1654ae6b, el(0xae, cat(el(0x86, ascii('A_OPUS')), el(0xe1, cat(el(0xb5, f32(48000)), el(0x9f, be(2, 1)))))));
  const seg = el(0x18538067, cat(info, tracks, el(0x1f43b675, new Uint8Array(64))));
  const t = await readTags(file(cat(el(0x1a45dfa3, el(0x4282, ascii('webm'))), seg, new Uint8Array(200000))));
  assert.deepEqual([t.codec, t.lossless, t.sampleRate, t.channels, t.durationMs], ['OPUS', false, 48000, 2, 213456]);
  assert.ok(t.bitrate > 0);
  assert.equal(t.bitDepth, undefined);
});

// ------------------------------------------------------------------ robustness: nothing throws on garbage
test('truncated or hostile headers never throw', async () => {
  for (const head of ['FORM\0\0\0\x10AIFFCOMM', 'wvpk\xff\xff\xff\xff', 'MAC \x96\x0f', 'DSD \x1c', 'FRM8\0\0\0\0\0\0\0\x08DSD ', '\x1a\x45\xdf\xa3\x01\xff\xff\xff\xff\xff\xff\xff']) {
    const t = await readTags(file(cat(ascii(head), new Uint8Array(40).fill(0xff))));
    assert.equal(typeof t, 'object');
  }
});

// ------------------------------------------------------------------ web edition: AIFF → WAV, and what only the PC app plays
test('AIFF → WAV keeps every sample (24-bit big-endian → little-endian; 8-bit signed → unsigned)', async () => {
  const frames = 1000, ch = 2;
  const pcm = Array.from({ length: frames * ch }, (_, i) => Math.round(Math.sin(i / 7) * 8000000));
  const raw = new Uint8Array(frames * ch * 3);
  pcm.forEach((s, i) => raw.set(be(s & 0xffffff, 3), i * 3));
  const wav = new Uint8Array(await (await aiffToWav(file(aiff({ rate: 96000, ch, bits: 24, frames, samples: raw })))).arrayBuffer());
  const dv = new DataView(wav.buffer);
  assert.equal(String.fromCharCode(...wav.subarray(0, 4)), 'RIFF');
  assert.deepEqual([dv.getUint16(22, true), dv.getUint32(24, true), dv.getUint16(34, true), dv.getUint32(40, true)], [2, 96000, 24, frames * ch * 3]);
  const back = Array.from({ length: frames * ch }, (_, i) => (wav[44 + i * 3] | (wav[45 + i * 3] << 8) | (wav[46 + i * 3] << 16)) << 8 >> 8);
  assert.deepEqual(back, pcm);
  const w8 = new Uint8Array(await (await aiffToWav(file(aiff({ rate: 8000, ch: 1, bits: 8, frames: 3, samples: new Uint8Array([0x80, 0x00, 0x7f]) })))).arrayBuffer());
  assert.deepEqual([...w8.subarray(44)], [0x00, 0x80, 0xff]);
  await assert.rejects(aiffToWav(file(aiff({ rate: 8000, ch: 1, bits: 16, frames: 4, comp: 'ulaw' }))));
});

test('WavPack, APE, DSD (and ALAC outside Safari) say clearly that only the PC app plays them', () => {
  for (const path of ['a/b.wv', 'x.ape', 'y.DSF', 'z.dff']) assert.equal(unplayableHere({ path }), 'Formato tocável só no app para PC');
  assert.equal(unplayableHere({ path: 'a.m4a', codec: 'ALAC' }), 'Formato tocável só no app para PC');
  for (const path of ['a.flac', 'b.mp3', 'c.aiff', 'd.wav']) assert.equal(unplayableHere({ path }), null);
  assert.equal(unplayableHere({ path: 'a.m4a', codec: 'AAC' }), null);
});

// ------------------------------------------------------------------ badges
test('HI-RES: ≥ 24-bit or > 48 kHz lossless, or DSD; never lossy', () => {
  assert.equal(isHiRes({ lossless: true, bitDepth: 16, sampleRate: 44100 }), false);
  assert.equal(isHiRes({ lossless: true, bitDepth: 16, sampleRate: 96000 }), true);
  assert.equal(isHiRes({ lossless: true, bitDepth: 24, sampleRate: 48000 }), true);
  assert.equal(isHiRes({ lossless: true, codec: 'DSD64', bitDepth: 1 }), true);
  assert.equal(isHiRes({ lossless: false, codec: 'OPUS', sampleRate: 96000 }), false);
  assert.equal(techBadge({ audio: { codec: 'ALAC', lossless: true, bitDepth: 24, sampleRate: 192000 } }).text, 'ALAC • 24 bits/192 kHz • Hi-Res • Local');
  assert.equal(techBadge({ audio: { codec: 'WAV', lossless: true, bitDepth: 16, sampleRate: 44100 } }).text, 'WAV • 16 bits/44.1 kHz • Local');
  assert.equal(techBadge({ audio: { codec: 'OPUS', lossless: false, bitrate: 129000 } }).text, 'OPUS • 129 kbps • Local');
});

// ------------------------------------------------------------------ WAV tags (LIST/INFO after the audio, "id3 " chunk)
const chunk = (id, body) => cat(ascii(id), le(body.length, 4), body, body.length & 1 ? new Uint8Array(1) : new Uint8Array(0));
function wav({ rate = 44100, ch = 2, bits = 16, frames = 44100, after = [] }) {
  const fmt = cat(le(1, 2), le(ch, 2), le(rate, 4), le(rate * ch * bits / 8, 4), le(ch * bits / 8, 2), le(bits, 2));
  const body = cat(ascii('WAVE'), chunk('fmt ', fmt), chunk('data', new Uint8Array(frames * ch * bits / 8)), ...after);
  return cat(ascii('RIFF'), le(body.length, 4), body);
}
const info = (kv) => chunk('LIST', cat(ascii('INFO'), ...Object.entries(kv).map(([k, v]) => chunk(k, cat(utf8(v), new Uint8Array([0]))))));
test('WAV: LIST/INFO tags after the audio (UTF-8 too)', async () => {
  const t = await readTags(file(wav({ after: [info({ INAM: 'Licht und Schatten', IART: 'Yutaka Yamada', IPRD: 'Tokyo Ghoul OST', ICRD: '2014-07-04', ITRK: '6' })] }), 'a.wav'));
  assert.deepEqual([t.title, t.artist, t.album, t.year, t.trackNo, t.codec, t.durationMs], ['Licht und Schatten', 'Yutaka Yamada', 'Tokyo Ghoul OST', 2014, 6, 'WAV', 1000]);
  const u = await readTags(file(wav({ after: [info({ INAM: 'Álbum çãõ', IART: 'Österreich' })] }), 'b.wav'));
  assert.deepEqual([u.title, u.artist], ['Álbum çãõ', 'Österreich']);
});
test('WAV: "id3 " chunk', async () => {
  const t = await readTags(file(wav({ after: [chunk('id3 ', id3({ TIT2: 'Unravel', TPE1: 'TK', TALB: 'Fantastic Magic', TRCK: '1' }))] }), 'c.wav'));
  assert.deepEqual([t.title, t.artist, t.album, t.trackNo], ['Unravel', 'TK', 'Fantastic Magic', 1]);
});

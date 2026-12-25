// Lyrics put on the time of the sound (apps/web/local/hear.js), with an invented singer. `node --test infra/tests/hear.test.mjs`
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { RATE, hearVoice, placeLyrics, readNet } from '../../apps/web/local/hear.js';
import { timedVersions } from '../../apps/web/local/lrc.js';

const FPS = RATE / 441;
const rnd = (seed) => { seed = Math.imul(seed + 1, 0x9e3779b1); return () => { seed = (seed + 0x6d2b79f5) | 0; let t = Math.imul(seed ^ (seed >>> 15), 1 | seed); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; }; };
/** 40 lines with uneven pauses; `seed` makes another song. */
function song(seed) {
  const r = rnd(seed), lines = [], verse = 5 + Math.floor(r() * 6); let t = 4000 + r() * 12000;
  for (let i = 0; i < 40; i++) { const len = 14 + Math.floor(r() * 26); lines.push({ t, text: 'la '.repeat(len / 3) }); t += 1800 + len * 70 + Math.floor(r() * 1500) + (i % verse === verse - 1 ? 5000 + r() * 9000 : 0); }
  return lines;
}
/** What the network would say of a recording where the lines are sung `by(line)` ms later, with noise. */
function sung(lines, by, secs = 260, noise = 1.5) {
  const n = Math.round(secs * FPS), r = rnd(99), voice = new Float32Array(n).fill(-1), start = new Float32Array(n).fill(-4);
  lines.forEach((l, i) => { const a = Math.round((l.t + by(i)) / 1000 * FPS), b = a + Math.round((0.6 + 0.09 * l.text.length) * FPS); for (let k = a; k < b; k++) if (k >= 0 && k < n) voice[k] = 1; for (let k = -2; k <= 2; k++) if (a + k >= 0 && a + k < n) start[a + k] = -1; });
  for (let t = 0; t < n; t++) { voice[t] += (r() - 0.5) * 2 * noise; start[t] += (r() - 0.5) * noise; }
  return { voice, start };
}

test('lyrics that come early or late move to the voice', () => {
  const L = song(3);
  for (const by of [-6400, -900, 700, 2300, 21000]) { const p = placeLyrics(sung(L, () => by), L); assert.ok(p, `${by}`); assert.ok(Math.abs(p.segs[0][1] - by) < 120, `${by} ${JSON.stringify(p)}`); }
});
test('lyrics on time stay as they are', () => { const L = song(3); assert.deepEqual(placeLyrics(sung(L, () => 60), L).segs, []); });
test('the lyrics of another song, or a song without a voice, are left alone', () => {
  const L = song(3); for (const s of [5, 11, 23, 42]) assert.equal(placeLyrics(sung(song(s), () => 0), L), null, `${s}`);
  const r = rnd(5), n = 5000, h = { voice: Float32Array.from({ length: n }, () => r() - 1), start: Float32Array.from({ length: n }, () => r() - 4) };
  assert.equal(placeLyrics(h, L), null); assert.equal(placeLyrics(h, L.slice(0, 4)), null);
});
test('the stretches the captions gave are fine-tuned one by one', () => {
  const L = song(3), h = sung(L, (i) => (i < 20 ? 3000 : 11000)), p = placeLyrics(h, L, { segs: [[0, 2500], [L[20].t, 11600]] });
  assert.ok(Math.abs(p.segs[0][1] - 3000) < 150 && Math.abs(p.segs[1][1] - 11000) < 150, JSON.stringify(p));
});
test('the network: right size, finite answers, and silence is not a voice', () => {
  const b = fs.readFileSync(new URL('../../apps/web/local/voice.bin', import.meta.url)), net = readNet(b.buffer.slice(b.byteOffset, b.byteOffset + b.length));
  assert.deepEqual(net.map((l) => [l.ni, l.no]), [[630, 48], [48, 24], [24, 2]]);
  const r = rnd(1), n = RATE * 12, l = Float32Array.from({ length: n }, () => (r() - 0.5) * 0.2), h = hearVoice(net, l, l);
  assert.equal(h.voice.length, 1 + Math.floor((n - 1024) / 441)); assert.ok(h.voice.every(Number.isFinite) && h.start.every(Number.isFinite));
  const q = hearVoice(net, new Float32Array(n), new Float32Array(n)); assert.ok(q.voice.every(Number.isFinite));
});
test('every timed version of a song is worth trying once', () => {
  const lrc = (d) => Array.from({ length: 9 }, (_, i) => `[00:${String(i * 4 + d).padStart(2, '0')}.00]line ${i}`).join('\n');
  const hit = (d, duration, x = {}) => ({ trackName: 'Rio de Cobre', artistName: 'Test Band', duration, syncedLyrics: lrc(d), ...x });
  const v = timedVersions([hit(1, 200), hit(1, 214), hit(5, 260), hit(9, 215, { trackName: 'Another Song' }), hit(3, 0, { syncedLyrics: null, plainLyrics: 'x' })], { title: 'Rio de Cobre (Official Video)', artist: 'Test Band', secs: 215 });
  assert.deepEqual(v.map((x) => x.secs), [214, 260]);
});

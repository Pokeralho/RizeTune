// The rhythm engine against made-up songs: tempo, beats, kicks and snares have to land where they were written.
import test from 'node:test';
import assert from 'node:assert/strict';
import { Rhythm } from '../../apps/web/js/rhythm.js';
import { SR, kick, song } from './songs.mjs';

const LATE = 0.12, FPS = 60; // speakers 120 ms behind, as with some Bluetooth ones
function listen(s, sec = s.sec) {
  const r = new Rhythm(SR), got = { r, beats: [], kicks: [], snares: [], drops: [] }; let at = 0;
  const was = { beats: 0, kicks: 0, snares: 0, drops: 0 };
  for (let f = 1; f / FPS < sec; f++) {
    const now = f / FPS, end = Math.min(s.x.length, Math.round(now * SR));
    r.push(s.x.subarray(at, end), now); at = end; r.tick(now - LATE);
    for (const k of Object.keys(was)) if (r[k] > was[k]) { was[k] = r[k]; if (k !== 'beats' || r.locked) got[k].push(now - LATE); }
  }
  return got;
}
/** Share of `want` met within 50 ms, share of `got` that is right, mean delay in ms. */
function score(got, want, from) {
  const end = want.at(-1) - 0.3, g = got.filter((t) => t >= from && t < end), w = want.filter((t) => t >= from && t < end);
  const near = (t, l) => l.reduce((b, x) => (Math.abs(x - t) < Math.abs(b - t) ? x : b), Infinity);
  const hit = w.filter((t) => Math.abs(near(t, g) - t) <= 0.05), ok = g.filter((t) => Math.abs(near(t, w) - t) <= 0.05);
  return { recall: hit.length / w.length, precision: ok.length / g.length, ms: hit.reduce((a, t) => a + near(t, g) - t, 0) / hit.length * 1000 };
}

const SONGS = {
  house: { bpm: 124 },
  rock: { bpm: 100, k: 'x.......x.x.....' },
  'drum and bass': { bpm: 172, k: 'x.........x.....' },
  trap: { bpm: 140, k: 'x.....x...x.....', s: '........x.......', h: 'xxxxxxxxxxxxxxxx' },
  syncopated: { bpm: 110, k: 'x..x..x...x..x..' },
  swing: { bpm: 96, swing: 0.33, k: 'x.....x.x.......' },
  funk: { bpm: 130, k: 'x..x..x.x..x..x.', s: '....x..x.....x..' },
  'no kick': { bpm: 118, k: '................' },
  'played by hand, very quiet': { bpm: 105, jitter: 0.012, gain: 0.05, k: 'x.......x.x.....' },
};
for (const [name, c] of Object.entries(SONGS)) test(`beats of ${name}`, () => {
  const s = song({ bars: Math.ceil(16 * c.bpm / 240), ...c }), got = listen(s);
  assert.ok(Math.abs(got.r.bpm / c.bpm - 1) < 0.015, `${got.r.bpm} bpm, should be ${c.bpm}`);
  const b = score(got.beats, s.beats, 7), sn = score(got.snares, s.snares, 2);
  assert.ok(b.recall >= 0.9 && b.precision >= 0.9 && Math.abs(b.ms) < 20, `beats ${JSON.stringify(b)}`);
  assert.ok(sn.recall >= 0.85 && sn.precision >= 0.85 && Math.abs(sn.ms) < 25, `snares ${JSON.stringify(sn)}`);
  if (s.kicks.length) { const k = score(got.kicks, s.kicks, 2); assert.ok(k.recall >= 0.8 && Math.abs(k.ms) < 25, `kicks ${JSON.stringify(k)}`); }
});

test('a drop is seen once, when the lows come back', () => {
  const s = song({ bpm: 126, bars: 14, k: 'x...x...x...x...'.repeat(6) + '................'.repeat(4) + 'x...x...x...x...'.repeat(4), s: ('....x.......x...'.repeat(6) + '................'.repeat(4) + '....x.......x...'.repeat(4)), bass: false });
  const { drops } = listen(s), at = s.kicks.find((t, i) => i && t - s.kicks[i - 1] > 3);
  assert.equal(drops.length, 1); assert.ok(Math.abs(drops[0] - at) < 0.06, `${drops[0]} / ${at}`);
});

test('silence is still: no hits, no tempo, everything at rest', () => {
  const { r, kicks, snares } = listen({ x: new Float32Array(SR * 5), sec: 5 });
  assert.equal(kicks.length + snares.length, 0); assert.equal(r.locked, false); assert.ok(r.level < 0.01 && r.bands.every((v) => v < 0.01));
});

test('paused: the motion runs down; a seek keeps the tempo, another song does not', () => {
  const s = song({ bpm: 120, bars: 5 }), { r } = listen(s, s.sec - 0.7);
  assert.ok(r.level > 0.1); const t = r.lastNow;
  for (let i = 1; i < 120; i++) r.tick(t, false);
  assert.ok(r.level < 0.01 && r.kick < 0.01 && r.beat < 0.01);
  r.reset(true); assert.ok(Math.abs(r.bpm - 120) < 2); r.reset(); assert.equal(r.bpm, 0);
});

test('a single kick shows at its own time, not when it was heard', () => {
  const x = new Float32Array(SR * 2); kick(x, 1);
  const { kicks } = listen({ x, sec: 2 });
  assert.equal(kicks.length, 1); assert.ok(Math.abs(kicks[0] - 1) < 0.03, String(kicks[0]));
});

test('the bar starts on the one, not on the loudest snare', () => {
  for (const c of [{ bpm: 124 }, { bpm: 126, k: 'x...x..xx...x...' }, { bpm: 110, k: 'x..x..x...x..x..' }, { bpm: 100, k: 'x.......x.x.....' }]) {
    const s = song({ bars: Math.ceil(20 * c.bpm / 240), ...c }), r = new Rhythm(SR); let at = 0, beats = 0, right = 0, all = 0;
    for (let f = 1; f / FPS < s.sec; f++) {
      const now = f / FPS, end = Math.min(s.x.length, Math.round(now * SR));
      r.push(s.x.subarray(at, end), now); at = end; r.tick(now - LATE);
      if (r.beats > beats) { beats = r.beats; if (now > 8) { all++; if (Math.round((now - LATE - s.beats[0]) * c.bpm / 60) % 4 === r.bar) right++; } }
    }
    assert.ok(right / all > 0.9, `${c.bpm} ${c.k ?? ''}: ${right}/${all}`);
  }
});

// Made-up songs with known beats and hits, for the rhythm tests.
export const SR = 48000;
export function rng(seed) { let a = seed >>> 0; return () => { a = (a + 0x6d2b79f5) >>> 0; let t = Math.imul(a ^ (a >>> 15), 1 | a); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; }; }
const add = (x, at, sec, fn) => { const a = Math.round(at * SR), n = Math.round(sec * SR); for (let i = 0; i < n && a + i < x.length; i++) if (a + i >= 0) x[a + i] += fn(i / SR); };
export const kick = (x, t, g = 0.8) => { let ph = 0; add(x, t, 0.28, (s) => { ph += 2 * Math.PI * (48 + 110 * Math.exp(-s * 38)) / SR; return g * Math.sin(ph) * Math.exp(-s * 13) * Math.min(1, s * 900); }); };
export const snare = (x, t, r, g = 0.45) => add(x, t, 0.2, (s) => g * ((r() * 2 - 1) * Math.exp(-s * 22) + 0.5 * Math.sin(2 * Math.PI * 190 * s) * Math.exp(-s * 30)) * Math.min(1, s * 1500));
export const hat = (x, t, r, g = 0.13) => { let p = 0; add(x, t, 0.06, (s) => { const w = r() * 2 - 1, y = w - p; p = w; return g * y * Math.exp(-s * 75); }); };
export const tone = (x, t, sec, f, g = 0.1) => add(x, t, sec, (s) => { let v = 0; for (let h = 1; h < 7; h++) v += Math.sin(2 * Math.PI * f * h * s + Math.sin(s * 34) * 0.12 * h) / h; return g * v * Math.min(1, s * 60) * Math.min(1, (sec - s) * 30); });
/** pattern: per bar of `steps` (16 = sixteenths), strings with x at the hits. Returns { x, beats, kicks, snares }. */
export function song({ bpm = 120, bars = 14, steps = 16, k = 'x...x...x...x...', s = '....x.......x...', h = 'x.x.x.x.x.x.x.x.', bass = true, pad = true, swing = 0, noise = 0.004, seed = 7, start = 0.31, gain = 1, jitter = 0, warp = null }) {
  const beatOf = (b) => (warp ? warp(b) : start + b * 60 / bpm), per = steps / 4;
  const beatsPerBar = 4, r = rng(seed), end = beatOf(bars * beatsPerBar) + 0.5, x = new Float32Array(Math.ceil(end * SR));
  const out = { x, beats: [], kicks: [], snares: [], sec: end };
  for (let b = 0; b < bars * beatsPerBar; b++) out.beats.push(beatOf(b));
  const notes = [55, 65.4, 49, 58.3];
  for (let bar = 0; bar < bars; bar++) {
    for (let i = 0; i < steps; i++) {
      const pos = bar * beatsPerBar + i / per + (i % 2 && swing ? swing / per : 0), t = beatOf(pos) + (r() - 0.5) * 2 * jitter;
      const on = (p) => p[(i + (Math.floor(p.length / steps) > 1 ? steps * (bar % (p.length / steps)) : 0)) % p.length] === 'x';
      if (on(k)) { kick(x, t); out.kicks.push(t); }
      if (on(s)) { snare(x, t, r); out.snares.push(t); }
      if (on(h)) hat(x, t, r);
      if (bass && i % 2 === 0 && r() < 0.7) tone(x, t, 60 / bpm / 2.2, notes[bar % 4], 0.09);
    }
    if (pad) for (const m of [4, 5, 6]) tone(x, beatOf(bar * beatsPerBar), beatOf((bar + 1) * beatsPerBar) - beatOf(bar * beatsPerBar), notes[bar % 4] * m, 0.03);
    for (let q = 0; q < 6; q++) tone(x, beatOf(bar * beatsPerBar + r() * 4), 0.35, 330 * 2 ** (Math.floor(r() * 12) / 12), 0.05); // a voice off the grid
  }
  for (let i = 0; i < x.length; i++) x[i] = gain * Math.tanh((x[i] + (r() * 2 - 1) * noise) * 1.1);
  return out;
}

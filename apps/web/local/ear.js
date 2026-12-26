// The sound of a song for hear.js: fetches it from where the player gets it, decodes it small and listens in a worker.
import { RATE } from './hear.js';

const MOST = 48 * 1024 * 1024, LONGEST = 15 * 60; // bytes, seconds: mixes and podcasts are left alone
let worker = null, seq = 0, queue = Promise.resolve();
const waiting = new Map(), kept = new Map(); // kept: the last songs, when their lyrics are changed by hand

async function bytes(src) {
  const parts = []; let got = 0, total = Infinity;
  while (got < total) { // the app's proxy answers one piece at a time
    const r = await fetch(src, src.startsWith('blob:') ? {} : { headers: { Range: `bytes=${got}-` }, signal: AbortSignal.timeout(60_000) });
    if (!r.ok) throw new Error(`audio ${r.status}`);
    const b = await r.arrayBuffer(), of = +(/\/(\d+)$/.exec(r.headers.get('Content-Range') ?? '')?.[1] ?? 0);
    parts.push(b); got += b.byteLength; total = of || got;
    if (!b.byteLength || got > MOST || total > MOST) throw new Error('audio size');
  }
  return parts.length === 1 ? parts[0] : new Blob(parts).arrayBuffer();
}
function ask(left, right) {
  worker ??= (() => {
    const w = new Worker(new URL('./hear-worker.js', import.meta.url), { type: 'module' });
    const end = (m) => { waiting.get(m.id)?.(m.error ? null : m); waiting.delete(m.id); };
    w.onmessage = (e) => end(e.data);
    w.onerror = () => { for (const id of [...waiting.keys()]) end({ id, error: 'worker' }); worker = null; };
    return w;
  })();
  const id = ++seq;
  return new Promise((res) => { waiting.set(id, res); worker.postMessage({ id, left, right }, [...new Set([left.buffer, right.buffer])]); });
}
let raw = null; // { key, blob }: the last song as it came, so that listening to its words doesn't fetch it again
/** The song as the speech model wants it: 16 kHz, mono, 16-bit. */
export async function soundOf(key, src) {
  const Ctx = globalThis.OfflineAudioContext ?? globalThis.webkitOfflineAudioContext; if (!Ctx || !src) return null;
  const a = await new Ctx(1, 1, 16000).decodeAudioData(raw?.key === key ? await raw.blob.arrayBuffer() : await bytes(src));
  if (a.sampleRate !== 16000 || a.duration > LONGEST) return null;
  const ch = Array.from({ length: a.numberOfChannels }, (_, i) => a.getChannelData(i)), out = new Int16Array(a.length);
  for (let i = 0; i < out.length; i++) { let x = 0; for (const c of ch) x += c[i]; out[i] = Math.max(-1, Math.min(1, x / ch.length)) * 32767; }
  return out;
}
async function run(key, src) {
  if (kept.has(key)) return kept.get(key);
  const Ctx = globalThis.OfflineAudioContext ?? globalThis.webkitOfflineAudioContext; if (!Ctx) return null;
  const file = await bytes(src); raw = { key, blob: new Blob([file]) };
  const a = await new Ctx(2, 1, RATE).decodeAudioData(file); // comes out at RATE
  if (a.sampleRate !== RATE || a.duration > LONGEST) return null;
  const left = a.getChannelData(0).slice(), h = await ask(left, a.numberOfChannels > 1 ? a.getChannelData(1).slice() : left);
  if (h) { kept.set(key, { voice: h.voice, start: h.start, secs: a.duration }); while (kept.size > 4) kept.delete(kept.keys().next().value); }
  return kept.get(key) ?? null;
}
/** { voice, start, secs } of the song at `src`, one song at a time; null when it can't be heard. */
export function hearSong(key, src, secs = 0) {
  if (!src || secs > LONGEST) return Promise.resolve(null);
  return (queue = queue.then(() => run(key, src)).catch(() => null));
}

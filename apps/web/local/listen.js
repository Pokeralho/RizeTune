// RizeTune Local, PC app only: the words of a song heard by the app itself (src/listen.rs), for lyrics that nothing else can put
// in place. Off until the user turns it on: it downloads a model once (190 MB) and takes about a minute per song.
import { soundOf } from './ear.js';
import { ONLINE as DESKTOP } from './online.js';

const KEY = 'rt_listen';
const inv = (cmd, args) => window.__TAURI__.core.invoke(cmd, args);
const kept = () => { try { return localStorage.getItem(KEY); } catch { return null; } };
const keep = (v) => { try { localStorage.setItem(KEY, v); } catch { /* until the app closes */ } };
let last = null; // { able, ready, getting, percent }
export async function state() {
  if (!DESKTOP) return { able: false, on: false };
  last = await inv('listen_state').catch(() => null);
  return { able: !!last?.able, ready: !!last?.ready, getting: !!last?.getting, percent: last?.percent ?? 0, on: !!last?.able && kept() === 'on', asked: kept() != null };
}
/** Whether songs can be heard now. */
export const listening = async () => { const s = await state(); return s.on && s.ready; };
export async function turnOn() {
  keep('on');
  try { await inv('listen_get'); } catch (e) { keep('off'); throw e instanceof Error ? e : new Error(String(e)); }
}
export async function turnOff() { keep('off'); await inv('listen_drop').catch(() => {}); }
export const notNow = () => keep('off');

let job = null; // { key, p }: one song at a time
/** [[ms, word], …] of the song at `src`, or null. `now`: it is the one playing, so any other gives way. */
export async function wordsOf(key, src, now) {
  if (job?.key === key) return job.p;
  while (job) { if (now) inv('listen_stop').catch(() => {}); await job.p; if (job?.key === key) return job.p; }
  const mine = { key };
  mine.p = (async () => {
    try { const pcm = await soundOf(key, src); return pcm && await inv('listen_song', new Uint8Array(pcm.buffer)); } catch { return null; } finally { if (job === mine) job = null; }
  })();
  job = mine;
  return mine.p;
}

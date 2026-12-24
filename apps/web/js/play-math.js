// Pure playback helpers (no DOM, no audio): what to load ahead of time, and the A-B loop math.
// Shared by player.js / abloop.js and unit-tested in infra/tests/play-math.test.mjs.

// ---------------------------------------------------------------- loading ahead
/** Start buffering the next song on the idle deck this many seconds into the current one (so Next is instant)… */
export const PREP_AFTER_S = 0.5;
/** …or, on a data-saving connection, only this close to the end (enough for a gapless change). */
export const PREP_LATE_S = 30;
/** How many upcoming songs get their stream link resolved in advance (internet songs: the slow yt-dlp step). */
export const WARM_AHEAD = 2;

/** List indices of the next `n` songs after order position `pos` (each list entry once, never the current one). */
export function upcoming(order, pos, n = WARM_AHEAD) {
  const out = [];
  if (!Array.isArray(order) || n <= 0) return out;
  const seen = new Set([order[pos]]);
  for (let i = Math.max(-1, pos) + 1; i < order.length && out.length < n; i++) {
    const k = order[i];
    if (k == null || seen.has(k)) continue;
    seen.add(k); out.push(k);
  }
  return out;
}

/** List indices still in the play order (played or to come), in list order. Songs removed from the queue are left out,
 *  so a new shuffle / unshuffle doesn't bring them back. An empty order means "everything". */
export function stillQueued(n, order) {
  const kept = new Set(order ?? []), out = [];
  for (let i = 0; i < n; i++) if (kept.has(i)) out.push(i);
  return out.length ? out : Array.from({ length: n }, (_, i) => i);
}

/** Should the idle deck load the next song now? `t` = seconds played, `rem` = seconds left. */
export function shouldPrepare({ t, rem, looping = false, saveData = false, hold = false }) {
  if (looping || hold || !Number.isFinite(rem) || !Number.isFinite(t)) return false;
  if (rem < PREP_LATE_S) return true;
  return !saveData && t >= PREP_AFTER_S;
}

// ---------------------------------------------------------------- A-B loop
/** Shortest loop the player accepts (seconds). */
export const LOOP_MIN_S = 0.5;
/** Default head start for the jump back to A: the next pass starts this early so the seam has no gap. */
export const LOOP_LEAD_S = 0.03;

/** "1:20", "01:20.5", "1:02:03", "80" or "80,5" → seconds; NaN when it isn't a time. */
export function parseClock(s) {
  const v = String(s ?? '').trim().replace(',', '.');
  if (!v) return NaN;
  if (/^\d+(\.\d+)?$/.test(v)) return +v;
  const m = /^(?:(\d+):)?(\d{1,3}):(\d{1,2}(?:\.\d+)?)$/.exec(v);
  if (!m) return NaN;
  const h = +(m[1] ?? 0), min = +m[2], sec = +m[3];
  if (sec >= 60 || (m[1] != null && min >= 60)) return NaN;
  return h * 3600 + min * 60 + sec;
}

/** Seconds → "1:20" (or "1:20.5" with `tenths` when there is a fraction; "1:02:03" past an hour). */
export function clock(sec, tenths = false) {
  const x = Number.isFinite(sec) && sec > 0 ? (tenths ? Math.round(sec * 10) / 10 : Math.floor(sec)) : 0;
  const whole = Math.floor(x), frac = Math.round((x - whole) * 10);
  const h = Math.floor(whole / 3600), m = Math.floor(whole / 60) % 60, s = whole % 60;
  const ss = String(s).padStart(2, '0') + (tenths && frac ? '.' + frac : '');
  return h ? `${h}:${String(m).padStart(2, '0')}:${ss}` : `${Math.floor(whole / 60)}:${ss}`;
}

const r3 = (x) => Math.round(x * 1000) / 1000;
/** A loop the player can use, or null: inside the song, A before B (swapped if needed), at least LOOP_MIN_S long. */
export function makeLoop(a, b, dur) {
  if (!Number.isFinite(a) || !Number.isFinite(b)) return null;
  if (a > b) [a, b] = [b, a];
  const end = Number.isFinite(dur) && dur > 0 ? dur : Infinity;
  if (end < LOOP_MIN_S) return null;
  a = Math.max(0, Math.min(a, end)); b = Math.max(0, Math.min(b, end));
  if (b - a < LOOP_MIN_S) {
    if (a + LOOP_MIN_S <= end) b = a + LOOP_MIN_S;
    else { b = end; a = end - LOOP_MIN_S; }
  }
  return { a: r3(a), b: r3(b) };
}

/** Where playback must jump now (A, in seconds), or -1 to keep going. Past B (a seek beyond it) also returns to A. */
export function loopJump(t, loop, lead = LOOP_LEAD_S) {
  if (!loop || !Number.isFinite(t)) return -1;
  return t >= loop.b - lead ? loop.a : -1;
}

/** Wall-clock ms until the jump is due at playback `rate` (for a timer that keeps looping in a background tab). */
export function msToJump(t, loop, rate = 1, lead = LOOP_LEAD_S) {
  if (!loop || !Number.isFinite(t)) return Infinity;
  return Math.max(0, ((loop.b - lead - t) / (rate > 0 ? rate : 1)) * 1000);
}

/** Fraction (0..1) of the song where a time sits, for drawing A, B and the range on the seek bar. */
export const frac = (sec, dur) => (Number.isFinite(sec) && dur > 0 ? Math.min(1, Math.max(0, sec / dur)) : 0);

// ---------------------------------------------------------------- remembered loops ("Lembrar este trecho")
export const AB_KEY = 'rt_ab';
export const AB_CAP = 300;
/** The stored list ([[trackId, a, b], …], oldest first) from its JSON; anything broken reads as empty. */
export function readSaved(raw) {
  try {
    const j = JSON.parse(raw || '[]');
    return Array.isArray(j) ? j.filter((e) => Array.isArray(e) && e.length === 3 && Number.isFinite(e[1]) && Number.isFinite(e[2]) && e[2] > e[1]) : [];
  } catch { return []; }
}
/** The remembered loop for a song, or null. */
export function savedLoop(list, id) {
  const e = list.find((x) => x[0] === id);
  return e ? { a: e[1], b: e[2] } : null;
}
/** A new list with `id`'s loop replaced (or removed when loop is null); the most recent AB_CAP songs are kept. */
export function withLoop(list, id, loop, cap = AB_CAP) {
  const out = list.filter((x) => x[0] !== id);
  if (loop) out.push([id, loop.a, loop.b]);
  return out.slice(-cap);
}

// ---------------------------------------------------------------- the cover's colour as a surface (the Capa style)
const hslRgb = (h, s, l) => { const k = (n) => (n + h * 12) % 12, a = s * Math.min(l, 1 - l); return [0, 8, 4].map((n) => l - a * Math.max(-1, Math.min(k(n) - 3, 9 - k(n), 1))); };
const lum = (rgb) => { const [r, g, b] = rgb.map((v) => (v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4)); return 0.2126 * r + 0.7152 * g + 0.0722 * b; };
export const contrast = (a, b) => { const [x, y] = [lum(a), lum(b)].sort((p, q) => q - p); return (x + 0.05) / (y + 0.05); };
export const hexRgb = (h) => [1, 3, 5].map((i) => parseInt(h.slice(i, i + 2), 16) / 255);
const toHex = (rgb) => `#${rgb.map((v) => Math.round(v * 255).toString(16).padStart(2, '0')).join('')}`;
/** h, s, l (0..1) of a cover's main colour -> bg = the surface, on = readable text over it, ink = the same hue, dark
 *  enough for text and buttons on white. For the dark page: dim = the surface under white text, lit = the hue, light
 *  enough for text on black and under dark text. Every pair keeps 4.5:1. */
export function coverPaint(h, s, l) {
  const sat = s < 0.12 ? s : Math.min(0.9, s * 1.15), at = (v) => toHex(hslRgb(h, sat, v));
  const WHITE = '#ffffff', DARK = '#0d0d0f', ok = (a, b, min = 4.5) => contrast(hexRgb(a), hexRgb(b)) >= min;
  let v = Math.min(0.62, Math.max(0.2, l)), bg = at(v);
  const on = ok(bg, WHITE) ? WHITE : DARK;
  while (!ok(bg, on)) bg = at((v += 0.01)); // the narrow band where neither works: a touch lighter
  let d = Math.min(v, 0.5), ink = at(d);
  while (d > 0.05 && !ok(ink, WHITE, 5.6)) ink = at((d -= 0.01));
  let n = Math.min(0.26, v), dim = at(n);
  while (n > 0.05 && !ok(dim, WHITE, 7)) dim = at((n -= 0.01));
  let u = Math.max(0.6, v), lit = at(u);
  while (u < 0.95 && !ok(lit, '#222226', 5.6)) lit = at((u += 0.01));
  return { bg, on, ink, dim, lit };
}

/** The stretch of the queue kept for the next start, in play order: a few songs back, the rest ahead. */
export function stretch(order, pos, max = 400) {
  const from = order.length <= max ? 0 : Math.max(0, Math.min(order.length - max, pos - Math.floor(max / 5)));
  return { ids: order.slice(from, from + max), pos: pos - from };
}

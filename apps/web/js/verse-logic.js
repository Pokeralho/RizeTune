// The Verso visualizer without its drawing: which verse is on, when each of its words is sung and how it breaks into lines.
// Pure, tested with `node --test`. The Android apps have the same rules in ui/VerseLogic.kt.
import { hasCJK, singMs } from './ja.js';

export const HOLD = 1600;   // a sung verse stays this long when nothing follows
const LONG = 4000;          // silence worth showing as a break
const EARLY = 150;          // a verse comes in this much before its first word

/** How long a line takes to sing when only its start is known. */
const span = (text, room) => Math.max(1, Math.min(room, Math.max(2500, singMs(text))));

/** The pieces of a line, each with its time: [{ text, sp, t0, t1 }] (sp: a space follows). Japanese and Chinese go sign by sign. */
export function pieces(line, nextT) {
  const room = Math.max(1, (nextT ?? line.t + 8000) - line.t);
  if (line.words?.length) {
    return line.words.map((w, i, a) => ({ text: w.text, sp: w.sp !== false && i < a.length - 1, t0: w.t, t1: a[i + 1]?.t ?? Math.min(w.t + Math.max(300, singMs(w.text)), line.t + Math.max(room, w.t - line.t + 300)) }));
  }
  const out = [];
  for (const w of line.text.trim().split(/\s+/).filter(Boolean)) {
    if (!hasCJK(w)) { out.push({ text: w, sp: true }); continue; }
    const signs = [...w]; signs.forEach((c, i) => out.push({ text: c, sp: i === signs.length - 1 }));
  }
  if (out.length) out.at(-1).sp = false;
  const weight = (x) => x.text.length + 1, all = out.reduce((n, x) => n + weight(x), 0), len = span(line.text, room);
  let at = 0;
  for (const x of out) { x.t0 = line.t + len * at / all; at += weight(x); x.t1 = line.t + len * at / all; }
  return out;
}

/** What to show at `ms`: { kind: 'verse', i } or { kind: 'break', next } (before, between and after the verses; next: index or -1). */
export function stageAt(lines, ms) {
  let i = -1;
  for (let lo = 0, hi = lines.length - 1; lo <= hi;) { const m = (lo + hi) >> 1; if (lines[m].t <= ms + EARLY) { i = m; lo = m + 1; } else hi = m - 1; }
  const wordy = (k) => { while (k < lines.length && !lines[k].text.trim()) k++; return k < lines.length ? k : -1; };
  if (i < 0) return { kind: 'break', next: wordy(0) };
  let v = i; while (v >= 0 && !lines[v].text.trim()) v--; // a blank line ends the verse before it
  const next = wordy(i + 1);
  if (v < 0) return { kind: 'break', next };
  const nextT = next < 0 ? Infinity : lines[next].t;
  const cut = lines[v + 1]?.t ?? Infinity, last = lines[v].words?.at(-1);
  const end = last ? last.t + Math.max(300, singMs(last.text)) : lines[v].t + span(lines[v].text, cut - lines[v].t);
  if (nextT - end > LONG && ms > end + HOLD) return { kind: 'break', next };
  return { kind: 'verse', i: v };
}

/**
 * Breaks pieces into the lines that let the letters be largest in a box: { size, rows: [[index…]], width }.
 * widths and space are measured at size 1.
 */
export function fit(widths, spaces, boxW, boxH, { lead = 1, max = Infinity, rows: most = 7 } = {}) {
  const n = widths.length; if (!n) return { size: 0, rows: [], width: 0 };
  const wide = (a, b) => { let w = 0; for (let k = a; k < b; k++) w += widths[k] + (k < b - 1 ? spaces[k] : 0); return w; };
  let best = null;
  const lo0 = Math.max(...widths), hi0 = wide(0, n);
  for (let r = 1; r <= Math.min(most, n); r++) {
    // the narrowest column that holds the text in r rows
    const pack = (w) => { const rows = [[]]; let x = 0; for (let k = 0; k < n; k++) { const add = widths[k] + (rows.at(-1).length ? spaces[k - 1] : 0); if (rows.at(-1).length && x + add > w + 1e-6) { rows.push([k]); x = widths[k]; } else { rows.at(-1).push(k); x += add; } } return rows; };
    let lo = lo0, hi = hi0;
    for (let k = 0; k < 18; k++) { const mid = (lo + hi) / 2; if (pack(mid).length <= r) hi = mid; else lo = mid; }
    const rows = pack(hi), width = Math.max(...rows.map((x) => wide(x[0], x.at(-1) + 1)));
    const size = Math.min(max, boxW / width, boxH / (rows.length * lead));
    if (!best || size > best.size * 1.02) best = { size, rows, width: width * size };
  }
  return best;
}

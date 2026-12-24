// Lyrics on the video's own time (pure, unit-tested in infra/tests/cut.test.mjs). A music video is often another cut of
// the song: an intro, a scene in the middle. Lyrics databases carry the album's times, sometimes filed under the
// video's length, so the length alone can't tell. The video's captions say when each line is sung: the lyrics keep
// their words and their own fine timing, and move in whole stretches to where the captions put them.
// The Android app has the same rules in data/LyricCut.kt; change both.
import { words } from './match.js';

const CJK = /[\u3040-\u30ff\u3400-\u9fff]/;
const NEAR = 1200;   // a line agrees with a stretch when it is this close (ms): captions come a little early or late
const ON_TIME = 700; // closer than this the lyrics' own times are the better ones
const tokens = (s) => words(s).flatMap((w) => (CJK.test(w) ? [...w] : [w]));
const median = (a) => { const s = [...a].sort((x, y) => x - y), m = s.length >> 1; return s.length % 2 ? s[m] : Math.round((s[m - 1] + s[m]) / 2); };

/** Per lyric line: how much later the captions have it (ms), or null when they don't say. `cues`: [[ms, text], …]. */
function lags(lines, cues) {
  const a = [], b = [];
  lines.forEach((l, i) => tokens(l.text).forEach((w, k) => a.push({ w, i, k })));
  cues.forEach(([t, text], i) => {
    const ws = tokens(text), step = Math.min(400, Math.max(0, (cues[i + 1]?.[0] ?? t + 4000) - t) / Math.max(1, ws.length));
    ws.forEach((w, k) => b.push({ w, t: t + k * step }));
  });
  const out = lines.map(() => null), n = a.length, m = b.length;
  if (!n || !m || n * m > 9e6) return out;
  // the longest common run of words, in order; neighbours that match together count more than scattered ones
  const W = m + 1, S = new Uint16Array((n + 1) * W), D = new Uint8Array((n + 1) * W);
  for (let i = 1; i <= n; i++) for (let j = 1; j <= m; j++) {
    const at = i * W + j, up = S[at - W], left = S[at - 1];
    let best = up, d = 1;
    if (left > best) { best = left; d = 2; }
    if (a[i - 1].w === b[j - 1].w) { const s = S[at - W - 1] + 2 + (D[at - W - 1] === 3 ? 1 : 0); if (s >= best) { best = s; d = 3; } }
    S[at] = best; D[at] = d;
  }
  const hit = lines.map(() => []);
  for (let i = n, j = m; i && j;) { const d = D[i * W + j]; if (d === 3) { i--; j--; hit[a[i].i].unshift({ k: a[i].k, t: b[j].t }); } else if (d === 1) i--; else j--; }
  lines.forEach((l, i) => {
    const size = tokens(l.text).length, h = hit[i];
    if (h.length && h.length >= size / 2 && h[0].k <= 2) out[i] = Math.round(h[0].t - h[0].k * 300 - l.t);
  });
  return out;
}

/**
 * Where the lyrics have to move to follow this video: [[from, by], …] (ms; a line belongs to the last `from` at or
 * before it). [] = they are on time already. null = the captions don't tell (other words, too few lines).
 */
export function cutOf(lines, cues) {
  const sung = lines.filter((l) => l.text?.trim()), lag = lags(sung, cues ?? []), known = lag.filter((x) => x != null);
  if (known.length < 4) return null;
  const ways = []; // the shifts several lines agree on
  for (const x of [...known].sort((p, q) => p - q)) {
    const near = known.filter((y) => Math.abs(y - x) <= NEAR / 2);
    if (near.length >= 3 && !(ways.length && x - ways.at(-1) < NEAR / 2)) ways.push(median(near));
  }
  if (!ways.length) return null;
  // one shift per line: agree with the captions, and change as seldom as possible
  let cost = ways.map(() => 0); const back = [];
  for (const x of lag) {
    const from = cost.indexOf(Math.min(...cost));
    back.push(cost.map((c, w) => (c <= cost[from] + 3 ? w : from)));
    cost = cost.map((c, w) => Math.min(c, cost[from] + 3) + (x == null ? 0 : Math.min(1, Math.abs(x - ways[w]) / NEAR)));
  }
  const way = []; for (let i = lag.length - 1, w = cost.indexOf(Math.min(...cost)); i >= 0; i--) { way[i] = w; w = back[i][w]; }
  const segs = []; let agree = 0;
  for (let i = 0; i < sung.length;) {
    let j = i; while (j < sung.length && way[j] === way[i]) j++;
    const near = lag.slice(i, j).filter((x) => x != null && Math.abs(x - ways[way[i]]) <= NEAR);
    agree += near.length;
    const by = near.length ? median(near) : ways[way[i]];
    segs.push([i ? sung[i].t : 0, Math.abs(by) < ON_TIME ? 0 : by]);
    i = j;
  }
  if (agree < Math.max(4, known.length * 0.6, sung.length * 0.3)) return null;
  return segs.every((s) => !s[1]) ? [] : segs;
}

/** The lines moved by `cutOf`'s answer. */
export function applyCut(lines, segs) {
  if (!segs?.length) return lines;
  let last = 0;
  return lines.map((l) => {
    const by = segs.findLast((s) => s[0] <= l.t)?.[1] ?? 0, t = Math.max(last, l.t + by); last = t;
    return { ...l, t, ...(l.words ? { words: l.words.map((w) => ({ ...w, t: Math.max(0, w.t + by) })) } : {}) };
  });
}

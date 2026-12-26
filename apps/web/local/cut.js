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
    const size = tokens(l.text).length, mid = hit[i].length ? median(hit[i].map((x) => x.t)) : 0;
    const h = hit[i].filter((x) => Math.abs(x.t - mid) <= 1500 + size * 500); // a word far from the others was matched by chance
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
  // there and back again: no video does that, a chorus was taken for its repetition
  for (let i = 1; i + 1 < segs.length;) if (Math.abs(segs[i + 1][1] - segs[i - 1][1]) <= NEAR) segs.splice(i, 2); else i++;
  if (agree < Math.max(4, known.length * 0.8, sung.length * 0.3)) return null;
  return segs.every((s) => !s[1]) ? [] : segs;
}

/** How many of the lines the captions know are where the captions have them (0 … 1). */
export function fitOf(lines, cues) {
  const known = lags(lines.filter((l) => l.text?.trim()), cues ?? []).filter((x) => x != null);
  return known.length ? known.filter((x) => Math.abs(x) <= NEAR).length / known.length : 0;
}
/**
 * Moving the lines in stretches, or one by one, brings the captions' own mistakes along. Worth it? `now` and `then`: fitOf before
 * and after. Stretches: when they put many more lines in place. One by one: only when most lines are out of place.
 */
export const worth = (now, then, each) => then >= now + 0.15 && (each ? now < 0.5 : then >= 0.85);

/**
 * Lyrics of a recording sung at another pace: no stretch moves as a whole, so each line moves as much as the lines around it
 * do in the captions. Returns the lines, or null when the captions don't tell.
 */
export function followOf(lines, cues) {
  const lag = lags(lines, cues ?? []), known = lag.flatMap((x, i) => (x == null ? [] : [i])), sung = lines.filter((l) => l.text?.trim()).length;
  if (known.length < Math.max(6, sung * 0.45)) return null;
  // a line that moves in another way than its neighbours was matched to the wrong place
  const sure = known.filter((k, n) => Math.abs(lag[k] - median(known.slice(Math.max(0, Math.min(n - 2, known.length - 5)), Math.max(5, n + 3)).map((x) => lag[x]))) <= 2500);
  if (sure.length < 5) return null;
  let last = 0;
  return lines.map((l, i) => {
    // between two that are sure: on the way from one to the other, or with the nearer one when a scene lies between
    const n = sure.findIndex((k) => k >= i), z = sure[n] ?? sure.at(-1), a = n < 0 ? z : sure[n - 1] ?? z, d = lag[z] - lag[a];
    const f = z > a ? (l.t - lines[a].t) / Math.max(1, lines[z].t - lines[a].t) : 0, by = Math.round(lag[a] + d * (Math.abs(d) > 4000 ? Math.round(f) : f));
    last = Math.max(last, l.t + by);
    return { ...l, t: last, ...(l.words ? { words: l.words.map((w) => ({ ...w, t: Math.max(0, w.t + by) })) } : {}) };
  });
}

/**
 * A time for every line of lyrics that have none: from the captions, line by line. Lines the captions missed go between
 * their neighbours. null = the captions don't tell.
 */
export function timesOf(lines, cues, least = 6) {
  const sung = lines.filter((l) => l.text?.trim()), at = lags(sung.map((l) => ({ text: l.text, t: 0 })), cues ?? []);
  let last = -1; at.forEach((t, i) => { if (t == null) return; if (t < last) at[i] = null; else last = t; });
  const known = at.flatMap((t, i) => (t == null ? [] : [i]));
  if (known.length < Math.max(least, sung.length * 0.45)) return null;
  const size = sung.map((l) => Math.max(1, tokens(l.text).length)), out = at.map((t) => t);
  for (let i = known[0] - 1; i >= 0; i--) out[i] = Math.max(0, out[i + 1] - size[i] * PACE);
  for (let k = 0; k < known.length; k++) {
    const a = known[k], b = known[k + 1] ?? sung.length, room = b < sung.length ? at[b] - at[a] : Infinity;
    const words = size.slice(a, b).reduce((x, y) => x + y, 0), pace = Math.min(PACE, room / words);
    for (let i = a + 1; i < b; i++) out[i] = Math.round(out[i - 1] + size[i - 1] * pace);
  }
  return sung.map((l, i) => ({ t: Math.max(0, out[i]), text: l.text, ...(l.sub ? { sub: l.sub } : {}) }));
}
const PACE = 400; // ms a word takes, about

/**
 * A video may sing a part again that the lyrics have only once. Where nothing is shown for long while the captions have
 * lines of the song, those are shown there too. Returns all the lines, or null when nothing is missing.
 */
export function againOf(lines, cues) {
  const sung = lines.filter((l) => l.text?.trim()), plain = sung.map((l) => ({ t: 0, text: l.text, ...(l.sub ? { sub: l.sub } : {}) })), more = [];
  for (let i = -1; i < sung.length && sung.length; i++) {
    const from = i < 0 ? 0 : sung[i].t + 1500 + PACE * tokens(sung[i].text).length, to = sung[i + 1]?.t ?? Infinity;
    const gap = to - from < 12000 ? [] : (cues ?? []).filter(([t]) => t > from && t < to - 500);
    if (gap.reduce((n, c) => n + tokens(c[1]).length, 0) < 10) continue;
    const at = lags(plain, gap), runs = []; // lines that follow each other, in the lyrics and in time
    at.forEach((t, k) => {
      if (t == null) return; const r = runs.at(-1), z = r?.at(-1);
      if (r && k - z <= 3 && t >= at[z] && t - at[z] < 20000) r.push(k); else runs.push([k]);
    });
    for (const r of runs) {
      const a = r[0], b = r.at(-1); if (r.length < 3) continue;
      const part = timesOf(plain.slice(a, b + 1), gap.filter(([t]) => t >= at[a] - 1500 && t < at[b] + 5000), 3)?.filter((l) => l.t > from && l.t < to - 500);
      if (part?.length >= 3) more.push(part);
    }
  }
  if (!more.length) return null;
  const inside = (l) => !l.text?.trim() && more.some((p) => l.t >= p[0].t && l.t <= p.at(-1).t); // a pause that is none here
  return [...lines.filter((l) => !inside(l)), ...more.flat()].sort((a, b) => a.t - b.t);
}

// ---------------------------------------------------------------- the captions themselves
const HIDDEN = /[\u200b-\u200f\u202a-\u202e\u2060-\u2064\ufeff]/g;
const NOTES = /\[[^\]]*\]|\((?:m[uú]sica|music|aplausos|applause|risos|laughter)\)|[♪♫♬]|^\s*(?:>>+|-)\s*/gi; // "[Music]": what is heard, not sung
const said = (s) => s.replace(HIDDEN, '').replace(NOTES, ' ').replace(/\s+/g, ' ').trim();
/**
 * The captions as lines to sing: [{ t, end, text, words? }]. `cap`: { written, heard }, what people wrote and what was heard
 * automatically, each [[ms, lasts, [[after, text], …]], …] or null. The heard ones know when each word comes; the written
 * ones know the words, but may show several lines at once: inside such a block the heard ones say when each line comes.
 */
export function captionLines(cap) {
  if (!cap?.written?.length) return heardLines(cap?.heard ?? []);
  const lines = writtenLines(cap.written), by = cap.heard?.length ? timesOf(lines, heardLines(cap.heard).flatMap((l) => l.words.map((w) => [w.t, w.text]))) : null;
  if (by) lines.forEach((l, i) => { const t = by[i].t; if (l.block && t > l.block[0] - 500 && t < l.block[1]) l.t = Math.max(t, lines[i - 1]?.t ?? 0); });
  return lines.map(({ block, ...l }, i) => (block ? { ...l, end: Math.min(block[1], Math.max(l.end, l.t + 1000)) } : l));
}
function heardLines(ev) {
  const out = [];
  for (const [t, lasts, segs] of ev) {
    const words = segs.map(([after, s]) => ({ t: t + after, text: said(s) })).filter((w) => w.text);
    if (words.length) out.push({ t: words[0].t, end: Math.min(t + (lasts || 4000), words.at(-1).t + 1500), text: words.map((w) => w.text).join(' '), words });
  }
  return out;
}
/** Written captions may be animated: the same line again for every frame. */
function writtenLines(ev) {
  const out = [], animated = ev.length > 20 && median(ev.map((e) => e[1])) < 500; let open = [];
  for (const [t, lasts, segs] of ev) {
    const parts = segs.map((s) => s[1]).join('').split('\n').map(said).filter(Boolean), size = parts.map((p) => p.length + 1), all = size.reduce((a, b) => a + b, 0); let from = 0;
    open = open.filter((o) => (animated ? o.end + 200 >= t : o.t + 50 >= t));
    parts.forEach((text, i) => {
      const at = animated ? t : Math.round(t + lasts * from / all); from += size[i];
      const o = open.find((x) => x.text === text || (animated && (x.text.startsWith(text) || (text.startsWith(x.text) && t - x.t < 3000)))); // still there, fading out, or still being written
      if (o) { o.end = Math.max(o.end, t + lasts); if (text.length > o.text.length) o.text = text; return; }
      const line = { t: at, end: animated ? t + lasts : Math.round(t + lasts * from / all), text, ...(!animated && i ? { block: [t, t + lasts] } : {}) }; out.push(line); open.push(line);
    });
  }
  return out.sort((a, b) => a.t - b.t);
}
/** What the captions say, and when: [[ms, text], …], a word at a time when they have it. */
export const captionCues = (cap) => captionLines(cap).flatMap((l) => (l.words ? l.words.map((w) => [w.t, w.text]) : [[l.t, l.text]]));

const stamp = (t) => `${String(Math.floor(t / 60000)).padStart(2, '0')}:${(t % 60000 / 1000).toFixed(2).padStart(5, '0')}`;
/** Timed lines → LRC, with a blank line where nobody sings for a while. */
export const toLrc = (lines) => lines.flatMap((l, i) => {
  const next = lines[i + 1]?.t ?? Infinity, body = l.words ? l.words.map((w) => `<${stamp(w.t)}>${w.text}`).join(' ') : l.text;
  return [`[${stamp(l.t)}]${body}`, ...(l.sub ? [`[${stamp(l.t)}]${l.sub}`] : []), ...(l.end && next - l.end > 5000 && next !== Infinity ? [`[${stamp(l.end)}]`] : [])];
}).join('\n');
/** Words heard one by one ([[ms, word], …], local/listen.js) as automatic captions: a line ends at a pause, or where a sentence starts. */
export function capOf(words) {
  const heard = []; let line = null, size = 0;
  for (const [t, w] of words) {
    const prev = line && line[0] + line[2].at(-1)[0], gap = line ? t - prev : 0;
    if (!line || gap > 1500 || size + w.length > 48 || (line[2].length >= 3 && (gap > 700 || /^\p{Lu}/u.test(w)))) { line = [t, 0, []]; heard.push(line); size = 0; }
    line[2].push([t - line[0], w]); line[1] = t - line[0] + 1500; size += w.length + 1;
  }
  return { written: [], heard };
}
/** The captions as lyrics (LRC), or null when they say too little to be the words of a song. */
export function captionLrc(cap) {
  const l = captionLines(cap);
  const n = l.reduce((x, y) => x + tokens(y.text).length, 0);
  return l.length >= 6 && n >= 30 && (cap.written?.length || n > l.at(-1).end / 1000 * 0.45) ? toLrc(l) : null; // an automatic one that caught a word here and there is no lyrics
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

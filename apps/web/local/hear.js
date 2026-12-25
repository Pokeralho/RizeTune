// Lyrics on the time of the audio that plays, by listening to it (pure, unit-tested in infra/tests/hear.test.mjs).
// Timed lyrics come from somebody else's copy of the song: about one in six is off by more than half a second even when the
// length agrees. A small network (voice.bin) says for every 40 ms how likely it is that somebody sings and that a line
// starts; the lyrics then slide to where their lines and pauses fit the voice best. When no place stands out, nothing moves.
// The Android app has the same rules in data/Hear.kt; change both.
export const RATE = 11025;          // the audio is taken at this rate, stereo
const N = 1024, HOP = 441, BANDS = 30, FPS = RATE / HOP;
const REACH = 30;                   // seconds the lyrics may slide to each side
const NEAR = [[0, 0], [-2, -1], [1, 2], [-8, -3], [3, 8], [-30, -9], [9, 30]]; // frames around each one, averaged
const clamp = (v, a, b) => (v < a ? a : v > b ? b : v);

/** The network's weights: sizes, then per layer the scale and bias of each neuron and its weights as signed bytes. */
export function readNet(buf) {
  const d = new DataView(buf), sizes = [0, 1, 2, 3].map((i) => d.getUint16(i * 2, true)), layers = []; let at = 8;
  for (let l = 0; l < 3; l++) {
    const ni = sizes[l], no = sizes[l + 1], f = () => { const v = d.getFloat32(at, true); at += 4; return v; };
    const scale = Array.from({ length: no }, f), bias = Float32Array.from({ length: no }, f), w = new Float32Array(ni * no);
    for (let o = 0; o < no; o++) for (let i = 0; i < ni; i++) w[o * ni + i] = d.getInt8(at++) * scale[o];
    layers.push({ ni, no, bias, w });
  }
  return layers;
}

// ---------------------------------------------------------------- the sound
let kit = null;
function tools() {
  if (kit) return kit;
  const cos = new Float32Array(N / 2), sin = new Float32Array(N / 2), rev = new Uint16Array(N), win = new Float32Array(N), bits = Math.log2(N);
  for (let i = 0; i < N / 2; i++) { cos[i] = Math.cos(2 * Math.PI * i / N); sin[i] = -Math.sin(2 * Math.PI * i / N); }
  for (let i = 0; i < N; i++) { let r = 0; for (let k = 0; k < bits; k++) if (i >> k & 1) r |= 1 << (bits - 1 - k); rev[i] = r; win[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (N - 1)); }
  const mel = (f) => 2595 * Math.log10(1 + f / 700), hz = (m) => 700 * (10 ** (m / 2595) - 1), lo = mel(80), hi = mel(5400);
  const edge = Array.from({ length: BANDS + 2 }, (_, i) => hz(lo + (hi - lo) * i / (BANDS + 1)));
  const bands = Array.from({ length: BANDS }, (_, b) => {
    const from = [], w = []; let sum = 0;
    for (let k = 0; k <= N / 2; k++) { const f = k * RATE / N, v = Math.min((f - edge[b]) / (edge[b + 1] - edge[b]), (edge[b + 2] - f) / (edge[b + 2] - edge[b + 1])); if (v > 0) { if (!w.length) from.push(k); w.push(v); sum += v; } }
    return { k: from[0] ?? 0, w: Float32Array.from(w, (v) => v / (sum + 1e-9)) };
  });
  return (kit = { cos, sin, rev, win, bands });
}
/** Loudness per band of the middle and of the sides (a singer is in the middle), 25 times a second: [frames × 90], normalised over the song. */
function listen(left, right) {
  const { cos, sin, rev, win, bands } = tools(), n = Math.max(0, 1 + Math.floor((left.length - N) / HOP)), F = BANDS * 3, x = new Float32Array(n * F);
  const re = new Float32Array(N), im = new Float32Array(N), mid = new Float32Array(N / 2 + 1), side = new Float32Array(N / 2 + 1);
  for (let t = 0; t < n; t++) {
    for (let i = 0, p = t * HOP; i < N; i++, p++) { const a = left[p], b = right[p], j = rev[i]; re[j] = (a + b) / 2 * win[i]; im[j] = (a - b) / 2 * win[i]; } // two real signals in one transform
    for (let len = 2; len <= N; len <<= 1) for (let i = 0, half = len >> 1, step = N / len; i < N; i += len) for (let k = 0; k < half; k++) {
      const a = i + k, b = a + half, c = cos[k * step], s = sin[k * step], u = re[b] * c - im[b] * s, v = re[b] * s + im[b] * c;
      re[b] = re[a] - u; im[b] = im[a] - v; re[a] += u; im[a] += v;
    }
    for (let k = 0; k <= N / 2; k++) {
      const j = (N - k) & (N - 1), a = re[k], b = im[k], c = re[j], d = im[j];
      mid[k] = Math.hypot(a + c, b - d) / 2; side[k] = Math.hypot(b + d, c - a) / 2;
    }
    for (let q = 0; q < BANDS; q++) { const { k, w } = bands[q]; let m = 0, s = 0; for (let i = 0; i < w.length; i++) { m += mid[k + i] * w[i]; s += side[k + i] * w[i]; } x[t * F + q] = Math.log(m + 1e-3); x[t * F + BANDS + q] = Math.log(s + 1e-3); }
  }
  for (let t = 0; t < n; t++) for (let q = 0, o = t * F; q < BANDS; q++) x[o + 2 * BANDS + q] = 0;
  for (let q = 0; q < 2 * BANDS; q++) {
    let m = 0, v = 0; for (let t = 0; t < n; t++) m += x[t * F + q]; m /= n || 1;
    for (let t = 0; t < n; t++) v += (x[t * F + q] - m) ** 2; const d = Math.sqrt(v / (n || 1)) + 0.3;
    for (let t = 0; t < n; t++) { const o = t * F, raw = x[o + q]; if (q < BANDS) x[o + 2 * BANDS + q] += raw; else x[o + BANDS + q] -= raw; x[o + q] = (raw - m) / d; }
  }
  for (let t = 0; t < n; t++) for (let q = 2 * BANDS; q < F; q++) x[t * F + q] = clamp(x[t * F + q], 0, 6) / 3 - 1; // how much louder the middle is
  return { x, n, F };
}
/** Per frame, how likely it is that somebody sings (`voice`) and that a line starts (`start`), as log-odds. */
export function hearVoice(net, left, right) {
  const { x, n, F } = listen(left, right), [A, B, C] = net, voice = new Float32Array(n), start = new Float32Array(n);
  const sum = new Float64Array((n + 1) * F); for (let t = 0; t < n; t++) for (let q = 0; q < F; q++) sum[(t + 1) * F + q] = sum[t * F + q] + x[t * F + q];
  const inp = new Float32Array(A.ni), h = new Float32Array(A.no), g = new Float32Array(B.no);
  const layer = (L, from, to) => { for (let o = 0; o < L.no; o++) { let s = L.bias[o]; for (let i = 0, p = o * L.ni; i < L.ni; i++) s += L.w[p + i] * from[i]; to[o] = s > 0 ? s : 0; } };
  for (let t = 0; t < n; t++) {
    NEAR.forEach(([a, b], c) => { const lo = clamp(t + a, 0, n), hi = clamp(t + b + 1, 0, n), d = 1 / Math.max(1, hi - lo); for (let q = 0; q < F; q++) inp[c * F + q] = (sum[hi * F + q] - sum[lo * F + q]) * d; });
    layer(A, inp, h); layer(B, h, g);
    for (let o = 0; o < 2; o++) { let s = C.bias[o]; for (let i = 0; i < C.ni; i++) s += C.w[o * C.ni + i] * g[i]; (o ? start : voice)[t] = s; }
  }
  return { voice, start };
}

// ---------------------------------------------------------------- the lyrics
const WORD = /[\p{L}\p{N}]/u;
/** When each line is sung, in seconds: until the next one, or as long as its words take. */
function sungLines(lines) {
  const out = [];
  lines.forEach((l, i) => { if (WORD.test(l.text ?? '')) { const t = l.t / 1000, next = i + 1 < lines.length ? lines[i + 1].t / 1000 : t + 5; out.push({ i, t, e: Math.min(next, t + Math.max(1.2, 0.6 + 0.09 * l.text.length)) }); } });
  return out;
}
/** For each line, how well every slide (−REACH … REACH, 40 ms apart) puts it on the voice. */
function fits({ voice, start }, sung) {
  const n = voice.length, D = Math.round(REACH * FPS), K = 2 * D + 1; let mv = 0, ms = 0;
  const v = voice.map((x) => clamp(x, -3, 3)), s = start.map((x) => clamp(x, -6, 2)); for (let t = 0; t < n; t++) { mv += v[t]; ms += s[t]; } mv /= n; ms /= n;
  let sv = 0, ss = 0; for (let t = 0; t < n; t++) { sv += (v[t] - mv) ** 2; ss += (s[t] - ms) ** 2; } sv = Math.sqrt(sv / n) || 1; ss = Math.sqrt(ss / n) || 1;
  const sum = new Float64Array(n + 1); for (let t = 0; t < n; t++) sum[t + 1] = sum[t] + (v[t] - mv) / sv;
  let len = 0; for (const l of sung) len += (l.e - l.t) * FPS;
  const wv = 1 / Math.sqrt(len * Math.max(0.05, 1 - len / n)), ws = 2 / Math.sqrt(sung.length); // both in "how unlikely by chance"
  return { D, K, rows: sung.map((l) => {
    const a = Math.round(l.t * FPS), b = Math.round(l.e * FPS), row = new Float32Array(K);
    for (let k = 0; k < K; k++) { const p = a + k - D, q = b + k - D; row[k] = wv * (sum[clamp(q, 0, n)] - sum[clamp(p, 0, n)]) + ws * (p >= 0 && p < n ? (s[p] - ms) / ss : -1); }
    return row;
  }) };
}
/** The best slide of some lines: { by (s), top, lead: how far above the next best place }. */
function slide(rows, D, from, to) {
  const K = 2 * D + 1, all = new Float32Array(K); for (const r of rows) for (let k = 0; k < K; k++) all[k] += r[k];
  let at = from; for (let k = from; k <= to; k++) if (all[k] > all[at]) at = k;
  let next = -1e9; for (let k = from; k <= to; k++) if (Math.abs(k - at) > 40 && all[k] > next) next = all[k];
  const a = all[at - 1] ?? 0, b = all[at], c = all[at + 1] ?? 0, bend = a - 2 * b + c;
  return { by: (at - D + (bend < 0 ? clamp(0.5 * (a - c) / bend, -0.5, 0.5) : 0)) / FPS, top: b, lead: b - next };
}
export const SURE = 8;      // no lyrics of another song reached this lead in 99 % of the tries
const LIKELY = 4.5;         // enough when the slide is also what the two lengths suggest
const STILL = 200;          // ms: closer than this the lyrics' own times are as good
const round = (s) => { const ms = Math.round(s * 1000); return Math.abs(ms) < STILL ? 0 : ms; };

/**
 * Where these lyrics have to move to follow the voice: { segs: [[from, by], …] (ms, as in cut.js), lead }, or null when the
 * sound doesn't tell. `secs`: the length of the audio; `own`: the length the lyrics were made for, when known; `segs`: the
 * stretches the captions gave, which are then only fine-tuned.
 */
export function placeLyrics(heard, lines, { secs = 0, own = 0, segs = null } = {}) {
  const sung = sungLines(lines); if (sung.length < 6 || heard.voice.length < FPS * 30) return null;
  const { D, K, rows } = fits(heard, sung), at = (s) => clamp(Math.round(s * FPS) + D, 1, K - 2);
  if (segs?.length > 1) {
    const out = segs.map(([from, by], i) => {
      const part = rows.filter((_, r) => { const t = lines[sung[r].i].t; return t >= from && t < (segs[i + 1]?.[0] ?? Infinity); });
      if (part.length < 5) return [from, by];
      const s = slide(part, D, at(by / 1000 - 1), at(by / 1000 + 1)); let now = 0; for (const r of part) now += r[at(by / 1000)];
      return Math.abs(s.by - by / 1000) > 0.95 || s.top - now < 1 ? [from, by] : [from, Math.round(s.by * 1000)];
    });
    return { segs: out, lead: SURE };
  }
  const best = slide(rows, D, 1, K - 2), extra = own && secs ? secs - own : null;
  const fair = (by) => extra != null && by > Math.min(0, extra) - 1.5 && by < Math.max(0, extra) + 1.5;
  if (best.lead >= SURE || (best.lead >= LIKELY && fair(best.by))) return { segs: round(best.by) ? [[0, round(best.by)]] : [], lead: best.lead };
  return null;
}

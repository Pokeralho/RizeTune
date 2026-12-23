// The rhythm of what is playing, for everything that moves with it (Kagune, the extensions). No DOM and no WebAudio here:
// it takes mono samples with their time and is asked what is audible now, so it is tested against made-up songs with
// known beats (infra/tests/rhythm.test.mjs). The Android apps have the same engine in playback/Spectrum.kt.
//
// 1. Every 512 samples: loudness-normalised bands, and how much the spectrum grew in the lows / mids / highs.
// 2. Those jumps give the hits (kick, snare, hat) and, over the last seconds, the tempo (autocorrelation).
// 3. A cumulative score keeps the beats on the tempo and predicts the next one, so soft or missing kicks don't stop it.
// Everything carries its own time and is let out only when the speakers reach it (Bluetooth can be 200 ms late).
export const BANDS = 48;
const N = 1024, BIG = 2048, HOP = 512;
const LAG = 0.0065;       // the jump of a hit peaks this long after the hit itself, seen from the middle of the window
const ODF = 768;          // ~8 s of jumps
const clamp = (v, a = 0, b = 1) => (v < a ? a : v > b ? b : v);

function makeFft(n) {
  const cos = new Float32Array(n / 2), sin = new Float32Array(n / 2), rev = new Uint16Array(n), win = new Float32Array(n);
  for (let i = 0; i < n / 2; i++) { cos[i] = Math.cos(-2 * Math.PI * i / n); sin[i] = Math.sin(-2 * Math.PI * i / n); }
  for (let i = 0, b = Math.log2(n); i < n; i++) { let r = 0; for (let k = 0; k < b; k++) if (i >> k & 1) r |= 1 << (b - 1 - k); rev[i] = r; win[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / n); }
  const re = new Float32Array(n), im = new Float32Array(n), mag = new Float32Array(n / 2);
  /** Magnitudes (a full-scale sine reads ~1) of the last n samples of a ring that ends at `w`. */
  return (ring, w) => {
    const mask = ring.length - 1;
    for (let i = 0; i < n; i++) { re[rev[i]] = ring[(w - n + i) & mask] * win[i]; im[i] = 0; }
    for (let len = 2; len <= n; len <<= 1) for (let i = 0, half = len >> 1, step = n / len; i < n; i += len) for (let k = 0; k < half; k++) {
      const a = i + k, b = a + half, c = cos[k * step], s = sin[k * step], x = re[b] * c - im[b] * s, y = re[b] * s + im[b] * c;
      re[b] = re[a] - x; im[b] = im[a] - y; re[a] += x; im[a] += y;
    }
    for (let i = 0; i < n / 2; i++) mag[i] = Math.sqrt(re[i] * re[i] + im[i] * im[i]) * 4 / n;
    return mag;
  };
}

/** Hits of one register: a jump that stands out from the last half second, at most one per `rest` seconds. */
class Hits {
  constructor(k, floor, rest) { Object.assign(this, { k, floor, rest }); this.reset(); }
  reset() { this.mean = 0; this.dev = 0.02; this.top = 0; this.a = 0; this.b = 0; this.last = -9; }
  /** Takes the jump at time t; returns the strength (0..1) of a hit one step earlier, or 0. */
  step(v, t, dt) {
    const { a, b } = this; let hit = 0;
    const over = b - this.mean;
    this.top *= Math.exp(-dt / 4);
    // the strongest hits of the last seconds set the bar: a bass note is not a kick
    if (b >= a && b > v && over > this.k * this.dev && b > this.floor && over > this.top * 0.45 && t - this.last > this.rest) {
      this.top = Math.max(this.top, over); hit = clamp(over / this.top) ** 0.7; this.last = t;
    }
    const e = 1 - Math.exp(-dt / 0.5);
    this.mean += (b - this.mean) * e; this.dev += (Math.abs(b - this.mean) - this.dev) * e;
    this.a = b; this.b = v;
    return hit;
  }
}

export class Rhythm {
  constructor(sampleRate = 48000) {
    this.sampleRate = sampleRate;
    this.dt = HOP / sampleRate;
    this.ring = new Float32Array(4096); this.w = 0; this.since = 0;
    this.fft = makeFft(N); this.fftBig = makeFft(BIG);
    const hz = sampleRate / BIG, lo = Math.log(35), hi = Math.log(Math.min(15000, sampleRate / 2.2));
    this.edge = Array.from({ length: BANDS + 1 }, (_, i) => Math.exp(lo + (hi - lo) * i / BANDS) / hz);
    this.prev = new Float32Array(N / 2);
    const bin = (f) => Math.max(1, Math.round(f * N / sampleRate));
    this.cut = [bin(150), bin(2200), Math.min(N / 2 - 1, bin(11000))];
    this.snareLo = bin(1200);
    this.kickHits = new Hits(2.6, 0.1, 0.13); this.snareHits = new Hits(3, 0.06, 0.13); this.hatHits = new Hits(2.2, 0.04, 0.07);
    this.odf = new Float32Array(ODF); this.score = new Float32Array(ODF); this.x = new Float32Array(ODF);
    // ---- what the visuals read, always at the audible moment
    this.bands = new Float32Array(BANDS);   // 0..1, up at once, down softly
    this.peaks = new Float32Array(BANDS);
    this.reset();
  }

  /** Another song or a gap: nothing heard before says anything about what comes. After a seek the tempo stays. */
  reset(keepTempo = false) {
    const { period, bpm } = this;
    this.queue = []; this.pool ??= [];
    this.prev.fill(0); this.first = true; this.ref = 0.02;
    this.kickHits.reset(); this.snareHits.reset(); this.hatHits.reset();
    this.n = 0; this.odf.fill(0); this.score.fill(0); this.odfMean = 0;
    this.period = 0; this.cand = 0; this.candHits = 0; this.nextTempo = Math.round(2.2 / this.dt); this.nextAt = 0; this.sure = 0;
    this.grid = [];                          // times of beats: the last ones and the next
    this.hits = []; this.anchor = null; this.astray = 0;
    this.barScore = [0, 0, 0, 0]; this.barN = 0; this.one = 0;
    this.lowFast = 0; this.lowSlow = 0; this.thin = 0;
    this.level = 0; this.energy = 0; this.bass = 0; this.mid = 0; this.high = 0;
    this.kick = 0; this.snare = 0; this.hat = 0; this.beat = 0; this.drop = 0;
    this.kicks = 0; this.snares = 0; this.hats = 0; this.beats = 0; this.drops = 0;
    this.phase = 0; this.bar = 0; this.bpm = 0; this.locked = false;
    this.lastBeat = -9; this.lastNow = null; this.cur = null;
    if (keepTempo && period) { this.period = period; this.bpm = bpm; this.sure = 0.3; this.nextAt = Math.round(0.8 / this.dt); }
  }

  // ---------------------------------------------------------------- listening
  /** Mono samples; `end` is the time (s) right after the last one. */
  push(x, end) {
    const total = x.length, sr = this.sampleRate;
    for (let i = 0; i < total; i++) {
      this.ring[this.w] = x[i]; this.w = (this.w + 1) & 4095;
      if (++this.since === HOP) { this.since = 0; this.#hop(end - (total - 1 - i) / sr); }
    }
  }

  #hop(end) {
    const f = this.pool.pop() ?? { v: new Float32Array(BANDS) };
    // ---- bands: 45 dB below the loudest of the last seconds is the bottom, so quiet masters move as much as loud ones
    const big = this.fftBig(this.ring, this.w);
    let top = 0;
    for (let k = 0; k < BANDS; k++) {
      const a = Math.max(1, this.edge[k]), b = Math.max(a, this.edge[k + 1]), i0 = Math.floor(a), i1 = Math.max(i0 + 1, Math.ceil(b));
      let m = 0;
      if (i1 - i0 < 2) m = big[i0] + (big[i0 + 1] - big[i0]) * ((a + b) / 2 - i0); // narrower than a bin: between two
      else for (let i = i0; i < i1; i++) m = Math.max(m, big[i]);
      m *= 0.55 + 1.9 * (k / BANDS) ** 1.3 * 2;                                    // highs carry less energy than lows
      f.v[k] = m; if (m > top) top = m;
    }
    this.ref = Math.max(top, this.ref * Math.exp(-this.dt / 7), 0.004);
    let sum = 0;
    for (let k = 0; k < BANDS; k++) sum += f.v[k] = clamp(1 + 20 * Math.log10(f.v[k] / this.ref + 1e-7) / 45) ** 1.5;
    f.level = sum / BANDS;

    // ---- growth of the spectrum per register, on a log scale and relative to the same reference
    const mag = this.fft(this.ring, this.w), g = 24 / this.ref, [c0, c1, c2] = this.cut;
    let low = 0, mid = 0, high = 0, sn = 0;
    for (let i = 1; i <= c2; i++) {
      const m = Math.log1p(mag[i] * g), d = m - this.prev[i]; this.prev[i] = m;
      if (d <= 0 || this.first) continue;
      if (i <= c0) low += d; else if (i <= c1) { mid += d; if (i > this.snareLo) sn += d; } else high += d;
    }
    this.first = false;
    low /= c0; mid /= c1 - c0; high /= c2 - c1; sn /= c1 - this.snareLo;
    const t = end - N / 2 / this.sampleRate - LAG;
    f.t = t; f.kick = this.kickHits.step(low, t, this.dt); f.hat = this.hatHits.step(high, t, this.dt);
    // a snare is wide: mids and highs jump together
    f.snare = this.snareHits.step(Math.min(sn, high * 1.6), t, this.dt); f.beats = null; f.drop = 0;

    if (f.kick || f.snare) { this.hits.push({ t, w: f.kick + f.snare, snare: f.snare > 0 }); while (this.hits[0].t < t - 8) this.hits.shift(); }

    // ---- a drop: the lows come back at full weight after a thin passage
    let lows = 0; for (let k = 0; k < 9; k++) lows += f.v[k]; lows /= 9;
    this.lowFast += (lows - this.lowFast) * (1 - Math.exp(-this.dt / 0.25)); this.lowSlow += (lows - this.lowSlow) * (1 - Math.exp(-this.dt / 5));
    this.thin = this.lowFast < this.lowSlow * 0.62 ? this.thin + this.dt : Math.max(0, this.thin - this.dt * 2);
    if (f.kick && this.thin > 1.2 && this.n > 6 / this.dt) { f.drop = 1; this.thin = 0; }

    this.#track(0.42 * low + 0.2 * mid + 0.08 * high + 0.6 * Math.min(sn, high * 1.6), t, f); // the snare says more about where the beat is than anything
    this.queue.push(f);
    if (this.queue.length > 400) this.pool.push(this.queue.shift());
  }

  /** Beat tracking by cumulative score (Ellis; Stark, Davies & Plumbley). */
  #track(o, t, f) {
    const { odf, score } = this, at = (i) => ((i % ODF) + ODF) % ODF, n = this.n++;
    this.odfMean += (o - this.odfMean) * (n < 40 ? 0.2 : 0.012);
    const v = Math.max(0, o - this.odfMean);
    odf[n % ODF] = v;
    const P = this.period || 0.5 / this.dt;
    let best = 0;
    for (let d = Math.round(P / 2), hi = Math.min(n, Math.round(P * 2)); d <= hi; d++) {
      const l = Math.log(d / P) * 7, s = score[at(n - d)] * Math.exp(-0.5 * l * l);
      if (s > best) best = s;
    }
    let pull = 1; // what falls between the beats the hits point to counts for less
    if (this.anchor != null && this.period) { const x = (t - this.anchor) / (this.period * this.dt), d = (x - Math.round(x)) / 0.12; pull = 0.3 + 0.9 * Math.exp(-0.5 * d * d); }
    score[n % ODF] = v * 0.12 * pull + best * 0.88;
    if (n >= this.nextTempo) { this.nextTempo = n + Math.round(0.5 / this.dt); this.#tempo(); }
    if (!this.period) return;
    if (!this.nextAt) this.nextAt = n + 1; // the first tempo: look for the beat right away
    if (n < this.nextAt) return;
    // half a beat after the last one: run the score ahead without new hits and take its best moment as the next beat
    const p = this.period, len = Math.round(p * 1.5), past = Math.round(p * 2), fut = this.fut ??= new Float32Array(ODF);
    let bi = 1, bv = -1;
    for (let k = 1; k <= len; k++) {
      let m = 0;
      for (let d = Math.round(p / 2); d <= past; d++) {
        const l = Math.log(d / p) * 7, s = (d < k ? fut[k - d] : score[at(n + k - d)]) * Math.exp(-0.5 * l * l);
        if (s > m) m = s;
      }
      fut[k] = m;
      const z = (k - p / 2) / (p * 0.28), e = m * (this.grid.length ? Math.exp(-0.5 * z * z) : 1); // it should be half a beat away
      if (k <= p * 1.05 && e > bv) { bv = e; bi = k; }
    }
    // hop precision (11 ms) is too coarse for a swing of motion: a parabola through the peak
    const y0 = fut[bi - 1] || 0, y1 = fut[bi], y2 = fut[bi + 1] || 0, den = y0 - 2 * y1 + y2;
    const frac = bi > 1 && den < 0 ? clamp(0.5 * (y0 - y2) / den, -0.5, 0.5) : 0;
    // which of every four beats weighs the most: the first of the bar. A snare marks the 2 and the 4, however loud it is
    const back = Math.round(p / 2); let w = 0;
    for (let k = -3; k <= 3; k++) w = Math.max(w, odf[at(n - back + k)]);
    const was = t - back * this.dt;
    for (let i = this.hits.length - 1; i >= 0 && this.hits[i].t > was - 0.06; i--) if (this.hits[i].snare && this.hits[i].t < was + 0.06) { w *= 0.3; break; }
    const b = this.barN++ % 4;
    this.barScore[b] = this.barScore[b] * 0.85 + w;
    const top = this.barScore.indexOf(Math.max(...this.barScore));
    if (!(this.barScore[this.one] * 1.15 >= this.barScore[top])) this.one = top; // only a clear winner takes the place
    f.beats = { t: t + (bi + frac) * this.dt, period: p * this.dt, sure: this.sure, one: (b + 1) % 4 === this.one };
    this.nextAt = n + bi + Math.max(1, Math.round(p / 2));
    // the hits say the beat is somewhere else (songs that start syncopated), twice in a row: move there
    if (this.anchor != null) {
      const per = p * this.dt, x = (f.beats.t - this.anchor) / per, d = x - Math.round(x);
      if (Math.abs(d) > 0.2) { if (++this.astray >= 2) { this.nextAt += Math.round((d > 0 ? 1 - d : -d) * p); this.astray = 0; this.#lean(n, t, per); } } else this.astray = 0;
    }
  }

  /** Rewrite the memory of the score so that it peaks on the beats of the anchor. */
  #lean(n, t, per) {
    const len = Math.round(this.period * 2) + 1; let top = 0;
    for (let k = 0; k < len; k++) top = Math.max(top, this.score[(n - k + ODF) % ODF]);
    for (let k = 0; k < len; k++) { const x = (t - k * this.dt - this.anchor) / per, d = (x - Math.round(x)) / 0.07; this.score[(n - k + ODF) % ODF] = top * Math.exp(-0.5 * d * d); }
  }

  /** How well a beat of length `p` (s) explains the last hits, −1..1, and where its beats fall. Snares sit on the beat,
   *  kicks often do; a tempo in 3 against 2 or half a beat off leaves them in between. */
  #fits(p) {
    const now = this.hits.at(-1)?.t ?? 0, list = this.hits.filter((h) => h.t > now - Math.max(8 * p, 5));
    let best = 0, phase = null;
    if (list.length < 4) return { fit: 0, phase };
    for (const a of list) {
      let sum = 0, w = 0, off = 0, ow = 0;
      for (const h of list) {
        const x = (h.t - a.t) / p, d = x - Math.round(x), e = Math.abs(d);
        sum += h.w * (h.snare ? (e < 0.11 ? 1 : e > 0.39 ? -0.5 : -0.9) : e < 0.11 ? 0.6 : e > 0.39 ? 0 : -0.35); w += h.w;
        if (e < 0.11) { off += d * h.w; ow += h.w; }
      }
      if (this.anchor != null) { const x = (a.t - this.anchor) / p; if (Math.abs(x - Math.round(x)) < 0.12) sum += 0.15 * w; } // stay unless it is clearly better
      if (phase === null || sum / w > best) { best = sum / w; phase = a.t + off / ow * p; }
    }
    return { fit: best, phase };
  }

  #tempo() {
    const L = Math.min(this.n, Math.round(6.5 / this.dt), ODF), { x, odf, dt } = this;
    let e0 = 0;
    for (let i = 0; i < L; i++) { x[i] = odf[(this.n - L + i) % ODF]; e0 += x[i] * x[i]; }
    if (e0 < 1e-4) { this.sure *= 0.7; return; }
    const acf = (l) => { let s = 0; for (let i = l; i < L; i++) s += x[i] * x[i - l]; return s / (L - l); };
    const lo = Math.floor(60 / 200 / dt), hi = Math.min(Math.ceil(60 / 60 / dt), Math.floor(L / 2.2)), top = Math.min(hi * 4 + 4, Math.floor(L * 0.8));
    const r = new Float32Array(top + 2);
    for (let l = lo - 1; l <= top; l++) r[l] = acf(l);
    let best = 0, bs = 0; const s = new Float32Array(hi + 2);
    for (let l = lo; l <= hi; l++) {
      // a real beat also repeats after 2 and 4 beats, the bar most of all: 3 against 2 (trap, funk, drum and bass) does not
      let num = r[l] * 0.5, den = 0.5;
      for (const [m, w] of [[2, 1.2], [4, 2]]) { const c = m * l; if (c + 2 > top) break; let q = 0; for (let k = -2; k <= 2; k++) q = Math.max(q, r[c + k]); num += q * w; den += w; }
      const bpm = 60 / (l * dt), oct = Math.log2(bpm / 118) / 0.62;
      let k = num / den * Math.exp(-0.5 * oct * oct);
      if (this.period) { const z = Math.log2(l / this.period) / 0.06; k *= 1 + 0.35 * Math.exp(-0.5 * z * z); } // tempos rarely change
      s[l] = k;
    }
    // the lag of four beats measures one beat four times finer
    const fine = (l) => {
      let p = l;
      for (const m of [2, 4]) {
        const c = Math.round(p * m); if (c + 3 > top) break;
        let q = c; for (let k = -2; k <= 2; k++) if (r[c + k] > r[q]) q = c + k;
        const y0 = r[q - 1], y1 = r[q], y2 = r[q + 1], den = y0 - 2 * y1 + y2;
        const v = (q + (den < 0 ? clamp(0.5 * (y0 - y2) / den, -0.5, 0.5) : 0)) / m;
        if (Math.abs(v / p - 1) < 0.06) p = v;
      }
      return p;
    };
    const tops = [];
    for (let l = lo; l <= hi; l++) if (s[l] > 0 && s[l] >= (s[l - 1] || 0) && s[l] >= s[l + 1]) tops.push(l);
    let p = 0, where = null;
    for (const l of tops.sort((a, b) => s[b] - s[a]).slice(0, 8)) {
      const q = fine(l), { fit, phase } = this.#fits(q * dt), v = s[l] * Math.exp(1.6 * fit);
      if (v > bs) { bs = v; best = l; p = q; where = phase; }
    }
    if (!best) return;
    let rep = r[best]; // how much of the music repeats after one, two or four beats
    for (const m of [2, 4]) for (let k = -2; k <= 2; k++) if (best * m + k <= top) rep = Math.max(rep, r[best * m + k]);
    this.sure += (clamp(rep / (e0 / L) * 2.2 - 0.25) - this.sure) * 0.4;
    this.anchor = where;
    if (!this.period) this.period = p;
    else if (Math.abs(p / this.period - 1) < 0.04) { this.period += (p - this.period) * 0.4; this.candHits = 0; }
    else if (this.cand && Math.abs(p / this.cand - 1) < 0.04) { if (++this.candHits >= 3) { this.period = p; this.candHits = 0; } }
    else { this.cand = p; this.candHits = 1; }
  }

  // ---------------------------------------------------------------- showing
  /** Move to the audible moment `now` (same clock as push). Call once per frame. */
  tick(now, playing = true) {
    const dt = clamp(this.lastNow == null ? 0.016 : now - this.lastNow, 0, 0.1); this.lastNow = now;
    return this.#show(now, playing ? dt : 0.016, playing);
  }
  #show(now, dt, playing) {
    const fall = (v, r) => v * Math.exp(-dt * r);
    this.kick = fall(this.kick, 7); this.snare = fall(this.snare, 8); this.hat = fall(this.hat, 14); this.beat = fall(this.beat, 5.5); this.drop = fall(this.drop, 0.9);
    let f = null;
    while (playing && this.queue.length && this.queue[0].t <= now) {
      if (f) this.pool.push(f);
      f = this.queue.shift();
      const late = Math.max(0, now - f.t);
      if (f.kick) { this.kick = Math.max(this.kick, f.kick * Math.exp(-late * 7)); this.kicks++; }
      if (f.snare) { this.snare = Math.max(this.snare, f.snare * Math.exp(-late * 8)); this.snares++; }
      if (f.hat) { this.hat = Math.max(this.hat, f.hat * Math.exp(-late * 14)); this.hats++; }
      if (f.drop) { this.drop = 1; this.drops++; }
      if (f.beats) this.grid.push(f.beats);
    }
    const down = 1 - Math.exp(-dt * (playing ? 9 : 5)), up = 1 - Math.exp(-dt * 60);
    let sum = 0;
    for (let k = 0; k < BANDS; k++) {
      const v = f ? f.v[k] : playing ? this.bands[k] : 0;
      this.bands[k] += (v - this.bands[k]) * (v > this.bands[k] ? up : down);
      this.peaks[k] = Math.max(this.bands[k], this.peaks[k] - dt * 0.4);
      sum += this.bands[k];
    }
    if (f) this.pool.push(f);
    const mean = (a, b) => { let s = 0; for (let i = a; i < b; i++) s += this.bands[i]; return s / (b - a); };
    this.level = sum / BANDS; this.bass = mean(0, 10); this.mid = mean(14, 30); this.high = mean(34, BANDS);
    this.energy += (this.level - this.energy) * (1 - Math.exp(-dt * 0.9));
    if (!playing) return this;
    // ---- the beat grid: due beats become the current one, the phase runs towards the next
    while (this.grid.length && this.grid[0].t <= now) {
      const b = this.grid.shift();
      if (now - b.t > 1) continue;
      this.cur = b; this.lastBeat = b.t; this.beats++; this.bar = b.one ? 0 : (this.bar + 1) % 4;
      this.locked = b.sure > 0.12; this.bpm = 60 / b.period;
      if (this.locked) this.beat = Math.exp(-(now - b.t) * 5.5);
    }
    if (this.cur && now - this.lastBeat < 2) {
      const next = this.grid[0]?.t ?? this.lastBeat + this.cur.period;
      this.phase = clamp((now - this.lastBeat) / Math.max(0.1, next - this.lastBeat), 0, 0.999);
    } else this.locked = false;
    return this;
  }
  /** Beats and the part of the current one: a clock for anything that should move in time. */
  get clock() { return this.beats + this.phase; }
  /** Plain numbers and small arrays, for the extensions. */
  snapshot() {
    const { level, energy, bass, mid, high, kick, snare, hat, beat, drop, kicks, snares, hats, beats, drops, phase, bar, bpm, locked } = this;
    return { bands: this.bands.slice(), level, energy, bass, mid, high, kick, snare, hat, beat, drop, kicks, snares, hats, beats, drops, phase, bar, bpm: Math.round(bpm * 10) / 10, locked };
  }
}

/** Reads an AnalyserNode into a Rhythm: only what is new since the last frame, and shows what the speakers play now. */
export class Listener {
  constructor(analyser) {
    this.an = analyser; this.ctx = analyser.context; this.r = new Rhythm(this.ctx.sampleRate);
    this.buf = new Float32Array(analyser.fftSize); this.at = -1;
  }
  frame(playing) {
    const now = this.ctx.currentTime, sr = this.ctx.sampleRate, late = this.ctx.outputLatency || this.ctx.baseLatency || 0;
    if (now !== this.seen) {
      this.seen = now;
      const end = Math.round(now * sr), fresh = end - this.at;
      if (this.at < 0 || fresh > this.buf.length) { if (this.at >= 0) this.r.reset(); this.at = end; } // the page was hidden or stalled
      else if (fresh > 0) {
        this.an.getFloatTimeDomainData(this.buf);
        if (playing) this.r.push(this.buf.subarray(this.buf.length - fresh), now);
        this.at = end; this.wall = performance.now();
      }
    }
    // currentTime moves in blocks of the audio device: between two of them the clock on the wall fills in
    const run = this.wall ? Math.min(0.03, (performance.now() - this.wall) / 1000) : 0;
    return this.r.tick(now + run - Math.min(0.6, late), playing);
  }
}

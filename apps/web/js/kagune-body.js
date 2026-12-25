// The body of the kagune: eight tentacles as curves in space that move with the rhythm. Only numbers here (no DOM, no
// WebGL): kagune.js draws them and ui/Kagune.kt is the same thing on Android.
export const SEG = 56;          // points per tentacle, plus one
export const DISC = 0.34;       // radius of the cover; 1 = half of the short side of the screen
// a: where it leaves the cover (degrees, 90 = up), l: length, r: thickness, z: how far behind it starts, b: the bands it listens to
export const ARMS = [
  { a: 47, l: 1.62, r: 0.098, z: -0.30, b: [0, 6], ph: 0.0 }, { a: 136, l: 1.50, r: 0.102, z: -0.34, b: [2, 9], ph: 1.9 },
  { a: 8, l: 1.48, r: 0.086, z: -0.42, b: [8, 16], ph: 3.1 }, { a: 176, l: 1.60, r: 0.084, z: -0.40, b: [10, 19], ph: 4.4 },
  { a: -38, l: 1.30, r: 0.076, z: -0.32, b: [18, 28], ph: 5.3 }, { a: 222, l: 1.38, r: 0.080, z: -0.36, b: [20, 31], ph: 0.8 },
  { a: 78, l: 1.34, r: 0.054, z: -0.70, b: [30, 42], ph: 2.6 }, { a: 254, l: 1.12, r: 0.054, z: -0.66, b: [34, 47], ph: 3.9 },
];
const WAVES = 6;                // hits running along the body at the same time
const RISE = 0.09;              // seconds a hit takes to reach its strength: a body with weight never jumps from one frame to the next
const clamp = (v, a = 0, b = 1) => (v < a ? a : v > b ? b : v);
const smooth = (x) => { x = clamp(x); return x * x * (3 - 2 * x); };

export class Body {
  constructor() {
    this.p = ARMS.map(() => new Float32Array((SEG + 1) * 4)); // x, y, z, radius
    this.n = ARMS.map(() => new Float32Array((SEG + 1) * 4)); // a direction across the body, distance along it in radii
    this.open = ARMS.map(() => ({ x: 0.2, v: 0 }));           // how far each one is stretched: a spring, so it overshoots
    this.waves = Array.from({ length: WAVES }, () => ({ at: 9, age: 9, s: 0, side: 1, snare: false }));
    this.side = 1;
    this.clock = 0; this.flow = 0; this.wild = 0; this.pose = 0; this.poseTo = 0; this.shock = 9; this.shockS = 0; this.push = 0; this.hit = 0; this.boom = 0; this.lift = 0; this.burst = 0;
    this.was = { kicks: 0, snares: 0, drops: 0, beats: 0 };
  }
  #wave(s, side, snare) { let k = 0; this.waves.forEach((w, i) => { if (w.at > this.waves[k].at) k = i; }); this.waves[k] = { at: 0, age: 0, s, side, snare }; } // in the place of the one nearest to its end

  /** How much closer the camera is, how strong the ring of pressure is and the radius of the cover: they follow the hits without a jump. */
  get zoom() { return 1 + 0.035 * this.push + 0.06 * this.boom; }
  get ring() { return this.shockS * Math.exp(-this.shock * 2.2) * smooth(this.shock / RISE); }
  get disc() { return DISC * (1 + 0.05 * this.lift + 0.05 * this.push) * this.zoom; }

  /** One frame: `r` is the rhythm (rhythm.js), `aspect` width / height. */
  step(r, dt, aspect) {
    const beat = r.locked && r.bpm ? 60 / r.bpm : 0.6, was = this.was, live = clamp(r.level * 5);
    // hits become waves that run from the cover to the tips: kicks to alternate sides, snares whip everything
    if (r.kicks !== was.kicks) { was.kicks = r.kicks; this.side = -this.side; this.#wave(0.45 + 0.55 * r.kick, this.side, false); this.hit = Math.max(this.hit, r.kick); }
    if (r.snares !== was.snares) { was.snares = r.snares; this.#wave(0.5 + 0.5 * r.snare, -this.side, true); }
    if (r.drops !== was.drops) { was.drops = r.drops; this.shock = 0; this.shockS = 1; this.burst = 7; }
    if (r.beats !== was.beats) { was.beats = r.beats; if (r.locked && r.bar === 0) { this.poseTo = 1 - this.poseTo; if (this.shock > 1.2) { this.shock = 0; this.shockS = 0.28 * live; } } }
    for (const w of this.waves) { w.at += dt / (beat * 0.8); w.age += dt; }
    this.shock += dt; this.hit *= Math.exp(-dt * 7);
    this.push += (this.hit - this.push) * (1 - Math.exp(-dt * 32)); this.boom += (r.drop - this.boom) * (1 - Math.exp(-dt * 18)); this.lift += (r.bass - this.lift) * (1 - Math.exp(-dt * 22));
    // the clock runs on the tempo and closes in on the beat without ever jumping
    let rate = r.locked ? r.bpm / 60 : 0.35 + 1.3 * live;
    if (r.locked) { const d = r.clock - this.clock, off = d - Math.round(d); rate *= 1 + clamp(off, -0.4, 0.4) * 0.9; }
    this.clock += dt * rate * (0.12 + 0.88 * live);
    this.wild += (clamp(r.energy * 2.1 + r.drop * 0.5) - this.wild) * (1 - Math.exp(-dt * 1.6));
    this.pose += (this.poseTo - this.pose) * (1 - Math.exp(-dt * 2.4));
    this.flow += dt * (0.05 + 0.25 * r.level + 0.9 * r.kick * r.kick + 0.9 * r.drop);
    const burst = this.burst * (1 - Math.exp(-dt * 22)); this.burst -= burst;
    ARMS.forEach((arm, i) => {
      let e = 0; for (let k = arm.b[0]; k < arm.b[1]; k++) e += r.bands[k]; e /= arm.b[1] - arm.b[0];
      const o = this.open[i], to = 0.16 + 0.42 * this.wild + 0.5 * e + 0.2 * this.push + 0.35 * this.boom; o.v += burst;
      for (let k = 0, h = dt / 3; k < 3; k++) { o.v += ((to - o.x) * 150 - o.v * 13) * h; o.x += o.v * h; }
      this.#bend(i, arm, clamp(o.x, 0.05, 1.5), e, aspect);
    });
    return this;
  }

  #bend(i, arm, open, e, aspect) {
    const P = this.p[i], N = this.n[i], a0 = arm.a * Math.PI / 180, out = Math.cos(a0) >= 0 ? 1 : -1;
    const wide = Math.max(1, aspect), tall = Math.max(1, 1 / aspect), c = Math.cos(a0), s = Math.sin(a0);
    const room = 1 + (Math.min(wide, 1.9) - 1) * 0.75 * c * c + (Math.min(tall, 1.9) - 1) * 0.75 * s * s; // use the long side of the screen
    const len = arm.l * room * (0.5 + 0.62 * open), t = this.clock * Math.PI / 2;
    const side = s >= -0.25 ? out : -out;            // the upper ones hook inwards over the cover, the lower ones up and around
    const calm = 1 - smooth(open), hook = 2.9 + 1.9 * calm - 0.6 * open + 0.5 * Math.sin(arm.ph * 3) + (i % 2 ? 0.4 : -0.4) * (this.pose - 0.5) * 2;
    const swing = 0.16 + 0.26 * this.wild + 0.2 * e, R = arm.r * (0.82 + 0.3 * open + 0.1 * this.push);
    let x = c * DISC * 0.55, y = s * DISC * 0.55, z = arm.z, along = 0, nx = 0, ny = 0, nz = 1;
    const du = 1 / SEG;
    for (let k = 0; k <= SEG; k++) {
      const u = k * du, w1 = Math.sin(u * 5.2 - t * 1 + arm.ph), w2 = Math.sin(u * 9.4 - t * 2 + arm.ph * 1.7);
      let th = a0 - side * 0.62 * smooth(u * 2.2) * (0.6 + 0.4 * open) + side * hook * smooth((u - 0.26) / 0.8) ** 1.25 + swing * u ** 0.6 * (w1 + 0.42 * w2), fat = 0;
      for (const w of this.waves) {
        if (w.at > 1.6) continue;
        const d = (u - w.at) / 0.15, g = Math.exp(-d * d) * w.s * smooth(w.age / RISE) * Math.sqrt(u + 0.03);
        th += g * w.side * (w.snare ? 0.62 : 0.4) * (w.snare ? out : 1); fat += g * (w.snare ? 0.08 : 0.24);
      }
      const ph = 0.55 * Math.sin(u * 3.4 - t * 0.5 + arm.ph * 2.3) * u + (0.25 + 0.75 * calm) * 0.9 * smooth((u - 0.35) / 0.6) - 0.05;
      const cp = Math.cos(ph), dx = Math.cos(th) * cp, dy = Math.sin(th) * cp, dz = Math.sin(ph);
      // a neck where it leaves the body, a belly, a long taper to a point
      const rad = R * (0.62 + 0.38 * smooth(u * 5)) * (1 - u) ** 0.85 * (1 + fat) + 0.0016;
      const dot = nx * dx + ny * dy + nz * dz; nx -= dot * dx; ny -= dot * dy; nz -= dot * dz;
      const l = Math.hypot(nx, ny, nz) || 1; nx /= l; ny /= l; nz /= l;
      const j = k * 4;
      P[j] = x; P[j + 1] = y; P[j + 2] = z; P[j + 3] = rad;
      N[j] = nx; N[j + 1] = ny; N[j + 2] = nz; N[j + 3] = along;
      x += dx * len * du; y += dy * len * du; z += dz * len * du; along += len * du / Math.max(rad, R * 0.16);
    }
  }
}

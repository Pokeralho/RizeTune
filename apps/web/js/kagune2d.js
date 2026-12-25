import { calm } from './core.js';
// Kagune without WebGL 2: the same idea drawn flat.
// Original procedural 2D canvas: the album cover as a disc that breathes with the bass, four bezier tendrils (kagune)
// sweeping out from behind it — their reach and curl follow the low/mid spectrum, the stroke runs deep crimson → kakugan
// and flashes bone on detected kicks — plus faint sparks, trails from a translucent fill and a crimson progress ring.
// No images other than the cover. Reduced motion: one static frame, refreshed slowly (cover / title changes).
// Palette keys keep their old names: "cyan" is now bone (#ece4d8) and "magenta" the deep crimson (#5c0915).
const KG = { void: [11, 10, 10], cyan: [236, 228, 216], magenta: [150, 14, 32], crimson: [224, 20, 47] };
const kmix = (a, b, k) => a.map((v, i) => Math.round(v + (b[i] - v) * k));
const krgb = (c, a = 1) => `rgba(${c[0]},${c[1]},${c[2]},${a})`;
// four tendrils: two to each side, slightly asymmetric; each listens to its own band
const TENDRILS = [
  { angle: -2.55, band: 'sub', phase: 0.0, side: -1 },
  { angle: 2.62, band: 'bass', phase: 1.7, side: 1 },
  { angle: -0.6, band: 'lowMid', phase: 3.1, side: 1 },
  { angle: 0.52, band: 'mid', phase: 4.4, side: -1 },
];
let kaguneRaf = 0, kaguneTimer = 0, kaguneOnVis = null;

export function startFlat(canvas, rhythm, info) {
  stopFlat();
  const g = canvas.getContext('2d');
  const reduce = calm();
  const st = { sub: 0, bass: 0, lowMid: 0, mid: 0, high: 0, kick: 0, pulse: 0, level: 0 };
  const sparks = [];
  let img = null, imgKey = '', last = performance.now(), fresh = true, cardA = 1;

  // cubic bezier point + tangent
  const bez = (p, t) => {
    const u = 1 - t, a = u * u * u, b = 3 * u * u * t, c = 3 * u * t * t, d = t * t * t;
    const x = a * p[0] + b * p[2] + c * p[4] + d * p[6], y = a * p[1] + b * p[3] + c * p[5] + d * p[7];
    const tx = 3 * u * u * (p[2] - p[0]) + 6 * u * t * (p[4] - p[2]) + 3 * t * t * (p[6] - p[4]);
    const ty = 3 * u * u * (p[3] - p[1]) + 6 * u * t * (p[5] - p[3]) + 3 * t * t * (p[7] - p[5]);
    const l = Math.hypot(tx, ty) || 1;
    return [x, y, -ty / l, tx / l];
  };
  // a tapered ribbon along the curve (root wide, tip sharp)
  const ribbon = (p, w0, steps = 36) => {
    const L = [], R = [];
    for (let i = 0; i <= steps; i++) {
      const t = i / steps, [x, y, nx, ny] = bez(p, t), w = w0 * Math.pow(1 - t, 0.85) + 0.6;
      L.push(x + nx * w, y + ny * w); R.push(x - nx * w, y - ny * w);
    }
    g.beginPath(); g.moveTo(L[0], L[1]);
    for (let i = 2; i < L.length; i += 2) g.lineTo(L[i], L[i + 1]);
    for (let i = R.length - 2; i >= 0; i -= 2) g.lineTo(R[i], R[i + 1]);
    g.closePath();
  };

  const frame = (now) => {
    const dt = Math.min(0.1, (now - last) / 1000); last = now;
    const W = canvas.clientWidth, H = canvas.clientHeight;
    if (!W || !H) return false; // pane still hidden / animating in
    const dpr = Math.min(2, devicePixelRatio || 1, Math.sqrt(2_000_000 / (W * H))); // ≤ 2 MP of 2D drawing per frame
    if (canvas.width !== Math.round(W * dpr) || canvas.height !== Math.round(H * dpr)) { canvas.width = Math.round(W * dpr); canvas.height = Math.round(H * dpr); fresh = true; }
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    const t = info(), sec = now / 1000, md = Math.min(W, H), cx = W / 2, cy = H * 0.46;
    if (t.cover !== imgKey) { imgKey = t.cover; img = null; if (t.cover) { const im = new Image(); im.onload = () => { if (imgKey === t.cover) img = im; }; im.src = t.cover; } }

    const r = reduce ? null : rhythm?.(), live = !!r && t.playing;
    if (r) { Object.assign(st, { sub: r.bass, bass: (r.bass + r.kick) / 2, lowMid: r.mid, mid: r.mid, high: r.high, kick: r.kick, level: r.level }); st.pulse = r.bass; }
    else if (reduce) Object.assign(st, { sub: 0.42, bass: 0.36, lowMid: 0.32, mid: 0.28, high: 0.2, level: 0.3 });

    // ---- backdrop: translucent fill = trails (a full clear when the canvas was just resized / in reduced motion)
    g.globalCompositeOperation = 'source-over';
    g.fillStyle = fresh || reduce ? krgb(KG.void) : krgb(KG.void, 0.24); g.fillRect(0, 0, W, H); fresh = false;
    const halo = g.createRadialGradient(cx, cy, md * 0.05, cx, cy, md * 0.75);
    halo.addColorStop(0, krgb(kmix(KG.crimson, KG.cyan, st.kick * 0.4), 0.05 + 0.08 * st.level)); halo.addColorStop(1, krgb(KG.void, 0));
    g.fillStyle = halo; g.fillRect(0, 0, W, H);

    const R = md * 0.17 * (1 + 0.07 * st.pulse + 0.04 * st.kick);
    const idle = live ? 1 : 0.35;

    // ---- tendrils (drawn first: they grow from behind the cover)
    g.globalCompositeOperation = 'lighter';
    for (const td of TENDRILS) {
      const e = st[td.band], sway = Math.sin(sec * (0.5 + e * 0.8) + td.phase) * 0.28 * idle + Math.sin(sec * 1.7 + td.phase * 2) * 0.06 * idle;
      const reach = R * (1.15 + 2.6 * e + 0.5 * st.kick) + md * 0.04;
      const curl = td.side * (0.35 + 1.25 * e + 0.25 * Math.sin(sec * 0.8 + td.phase)) + sway;
      const a0 = td.angle + sway * 0.4, dir = (a) => [Math.cos(a), Math.sin(a)];
      const [rx, ry] = dir(a0), root = [cx + rx * R * 0.55, cy + ry * R * 0.55];
      const [ax, ay] = dir(a0 + curl * 0.25), [bx, by] = dir(a0 + curl * 0.8), [tx, ty] = dir(a0 + curl * 1.35);
      const p = [root[0], root[1],
        root[0] + ax * reach * 0.55, root[1] + ay * reach * 0.55,
        root[0] + bx * reach * 1.0, root[1] + by * reach * 1.0,
        root[0] + tx * reach * 1.45, root[1] + ty * reach * 1.45];
      const tip = [p[6], p[7]];
      const tint = kmix(KG.crimson, KG.cyan, st.kick * 0.55), base = kmix(KG.magenta, KG.crimson, 0.35 + st.kick * 0.5);
      const grad = g.createLinearGradient(root[0], root[1], tip[0], tip[1]);
      grad.addColorStop(0, krgb(base, 0.9)); grad.addColorStop(1, krgb(tint, 0.85));
      const w0 = R * (0.16 + 0.22 * e);
      ribbon(p, w0 * 2.1); g.fillStyle = krgb(kmix(base, tint, 0.5), 0.07 + 0.1 * e); g.fill(); // soft outer glow pass
      ribbon(p, w0); g.fillStyle = grad; g.globalAlpha = 0.55 + 0.4 * Math.max(e, st.kick); g.fill(); g.globalAlpha = 1;
      // bright core along the spine
      g.beginPath(); for (let i = 0; i <= 24; i++) { const [x, y] = bez(p, i / 24 * 0.92); i ? g.lineTo(x, y) : g.moveTo(x, y); }
      g.strokeStyle = krgb([255, 255, 255], 0.18 + 0.3 * e); g.lineWidth = 1.2; g.stroke();
      // sparks shed from the tip with the highs, a burst on each kick
      if (!reduce) {
        const n = (st.high * 1.4 + (st.kick > 0.95 ? 3 : 0)) * dt * 60 * 0.5;
        const count = Math.floor(n) + (Math.random() < n % 1 ? 1 : 0);
        for (let i = 0; i < count; i++) {
          if (sparks.length > 160) break;
          const [, , nx, ny] = bez(p, 0.98), sp = md * (0.04 + Math.random() * 0.12);
          sparks.push({ x: tip[0], y: tip[1], vx: (nx * (Math.random() - 0.5) * 2 + tx * 0.6) * sp, vy: (ny * (Math.random() - 0.5) * 2 + ty * 0.6) * sp, life: 1, c: st.kick > 0.5 ? KG.cyan : KG.crimson });
        }
      }
    }
    for (let i = sparks.length - 1; i >= 0; i--) {
      const s = sparks[i]; s.life -= dt * 1.4; if (s.life <= 0) { sparks.splice(i, 1); continue; }
      s.x += s.vx * dt; s.y += s.vy * dt; s.vx *= 0.97; s.vy *= 0.97;
      g.fillStyle = krgb(s.c, s.life * 0.7); g.beginPath(); g.arc(s.x, s.y, 1 + s.life * 1.6, 0, 7); g.fill();
    }

    // ---- the cover disc
    g.globalCompositeOperation = 'source-over';
    g.save(); g.beginPath(); g.arc(cx, cy, R, 0, Math.PI * 2); g.closePath(); g.clip();
    if (img) { const q = Math.min(img.naturalWidth, img.naturalHeight); g.drawImage(img, (img.naturalWidth - q) / 2, (img.naturalHeight - q) / 2, q, q, cx - R, cy - R, R * 2, R * 2); } // the middle of a wide cover
    else { // no artwork: the logo's equaliser bars
      g.fillStyle = '#131111'; g.fillRect(cx - R, cy - R, R * 2, R * 2);
      const hs = [0.16, 0.46, 0.68, 0.82, 0.68, 0.46, 0.16];
      hs.forEach((h, i) => { const x = cx + (i - 3) * R * 0.19, hh = R * h * (0.85 + 0.3 * st.level); g.fillStyle = i === 3 ? krgb(KG.crimson) : krgb(KG.cyan, 0.9); g.fillRect(x - R * 0.05, cy - hh, R * 0.1, hh * 2); });
    }
    g.restore();
    g.lineWidth = Math.max(2, md * 0.004); g.strokeStyle = krgb(KG.cyan, 0.9); g.beginPath(); g.arc(cx, cy, R + g.lineWidth, 0, Math.PI * 2); g.stroke();
    if (t.dur > 0) { // progress: a crimson arc around the disc
      const k = Math.min(1, Math.max(0, t.pos / t.dur));
      g.strokeStyle = krgb(KG.crimson, 0.95); g.lineWidth = Math.max(2.5, md * 0.006);
      g.beginPath(); g.arc(cx, cy, R + md * 0.022, -Math.PI / 2, -Math.PI / 2 + k * Math.PI * 2); g.stroke();
    }

    // ---- title card (fades out while the Now Playing controls are shown over the visual)
    cardA += ((canvas.closest('.np')?.classList.contains('ui-on') ? 0 : 1) - cardA) * (reduce ? 1 : 1 - Math.exp(-dt * 10));
    if (cardA < 0.02) return true;
    g.globalAlpha = cardA;
    const fs = Math.round(Math.max(18, Math.min(40, md * 0.042)));
    g.textAlign = 'center'; g.textBaseline = 'alphabetic';
    g.font = `700 ${Math.round(fs * 1.15)}px Rajdhani, system-ui, sans-serif`; g.fillStyle = 'rgba(236,228,216,0.96)';
    if ('letterSpacing' in g) g.letterSpacing = '1px';
    g.fillText((t.title || '').toUpperCase(), cx, H * 0.84, W * 0.86);
    g.font = `600 ${Math.round(fs * 0.5)}px Rajdhani, system-ui, sans-serif`; g.fillStyle = 'rgba(166,158,147,0.92)';
    if ('letterSpacing' in g) g.letterSpacing = '2px';
    g.fillText((t.artist || '').toUpperCase(), cx, H * 0.84 + fs * 0.95, W * 0.86);
    if ('letterSpacing' in g) g.letterSpacing = '0px';
    g.globalAlpha = 1;
    return true;
  };

  if (reduce) { // static frame, refreshed slowly for cover / title / progress
    const tick = () => { frame(performance.now()); kaguneTimer = setTimeout(tick, 1000); };
    tick();
    return;
  }
  const loop = (now) => { frame(now); kaguneRaf = requestAnimationFrame(loop); };
  kaguneOnVis = () => {
    cancelAnimationFrame(kaguneRaf); kaguneRaf = 0;
    if (!document.hidden) { last = performance.now(); fresh = true; kaguneRaf = requestAnimationFrame(loop); }
  };
  document.addEventListener('visibilitychange', kaguneOnVis);
  if (!document.hidden) kaguneRaf = requestAnimationFrame(loop);
}
export function stopFlat() {
  cancelAnimationFrame(kaguneRaf); kaguneRaf = 0;
  clearTimeout(kaguneTimer); kaguneTimer = 0;
  if (kaguneOnVis) { document.removeEventListener('visibilitychange', kaguneOnVis); kaguneOnVis = null; }
}

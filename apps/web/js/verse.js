// Verso visualizer: the verse being sung fills the screen and its letters are the window the spectrum is seen through.
// Words light up as they are sung (verse-logic.js), every kick pushes the one being sung. Songs without timed lyrics roll
// their text with the song; songs without lyrics show their name in the same letters.
import { calm } from './core.js';
import { tr } from './i18n.js';
import { fit, pieces, stageAt } from './verse-logic.js';

const BONE = '#ece4d8';
const out = (x) => 1 - (1 - x) ** 4, clamp = (x) => (x < 0 ? 0 : x > 1 ? 1 : x);
let stopIt = null;

/** `#rrggbb` lifted until it reads on black. */
function lift(hex) {
  let [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) || 0);
  for (let k = 0; k < 12 && 0.2126 * r + 0.7152 * g + 0.0722 * b < 84; k++) [r, g, b] = [r, g, b].map((c) => Math.min(255, c * 1.12 + 9));
  return [r, g, b].map(Math.round);
}
const hex = (s) => (/^#[0-9a-f]{6}$/i.test(s) ? s : null);

/** info(): { title, artist, pos, dur, lyrics: { synced, status, lines: [{ t, text, words? }] } } */
export function startVerse(canvas, rhythm, info) {
  stopVerse();
  const g = canvas.getContext('2d'), layer = document.createElement('canvas'), l = layer.getContext('2d');
  const css = getComputedStyle(canvas), still = calm();
  let font = '', upper = false, accent = [224, 20, 47], mood = [92, 9, 21], styled = -1e9;
  const restyle = (now) => { // the style and the cover's colours may change with the song
    if (now - styled < 700) return;
    styled = now;
    const v = (n) => css.getPropertyValue(n).trim(), hot = hex(v('--kakugan')) ?? '#e0142f', dyn = hex(v('--dyn-1')) ?? '#5c0915';
    const f = v('--font-display') || 'sans-serif', grey = lift(hot).every((c, _, a) => Math.abs(c - a[0]) < 40);
    accent = lift(grey ? dyn : hot); mood = lift(dyn);
    if (f !== font) { font = f; sets.clear(); }
    upper = v('--title-case') === 'uppercase';
  };
  // ---------- setting type
  const sets = new Map(); // text + box → rows with their places
  const at = (c, size) => { c.font = `800 ${size}px ${font}`; c.textBaseline = 'alphabetic'; };
  function setting(key, units, w, h, max, most) {
    const id = `${key}|${w}|${h}|${max}`, had = sets.get(id); if (had) return had;
    if (sets.size > 40) sets.clear();
    at(g, 100);
    const text = units.map((u) => (upper ? u.text.toUpperCase() : u.text)), space = g.measureText(' ').width / 100;
    const widths = text.map((t) => g.measureText(t).width / 100), spaces = units.map((u) => (u.sp ? space : 0)), lead = 0.98;
    const { size, rows } = fit(widths, spaces, w, h, { lead, max, rows: most });
    const put = []; rows.forEach((row, r) => { let x = 0; for (const k of row) { put[k] = { text: text[k], x, y: (r + 0.8) * size * lead, w: widths[k] * size, row: r }; x += (widths[k] + spaces[k]) * size; } });
    const s = { size, put, h: rows.length * size * lead, w: Math.max(...put.map((p) => p.x + p.w)) };
    sets.set(id, s); return s;
  }
  // ---------- the spectrum, only where letters already are
  function ink(r, x, y, w, h, power) {
    l.globalCompositeOperation = 'source-atop';
    const n = 32, bw = w / n, grad = l.createLinearGradient(0, y, 0, y + h);
    grad.addColorStop(0, `rgb(${accent.map((c) => Math.min(255, Math.round(c * 1.25 + 24)))})`); grad.addColorStop(1, `rgb(${accent})`);
    l.fillStyle = grad;
    for (let i = 0; i < n; i++) {
      const u = i / (n - 1), v = r.bands[Math.round(u * 40)] ?? 0;
      const lift = clamp(v * (0.85 + 0.25 * power) + 0.35 * r.kick * Math.exp(-u * u * 9) + 0.25 * r.snare * Math.exp(-((u - 0.5) ** 2) * 12) + 0.3 * r.hat * Math.exp(-((1 - u) ** 2) * 12));
      l.fillRect(x + i * bw, y + h * (1 - lift), bw + 0.6, h * lift);
    }
    l.globalCompositeOperation = 'source-over';
  }
  const quiet = { bands: new Float32Array(48).fill(still ? 0.35 : 0), level: 0, kick: 0, snare: 0, hat: 0, drop: 0, bass: 0 };
  let last = 0, raf = 0, shown = null, leaving = null, push = 0, roll = null;

  /** One verse (or name) on the layer, then on the screen. `t` = null: all of it lit. */
  function verse(s, units, t, r, W, H, x, y, { alpha = 1, rise = 0, power = 0, now = 0, born = 0 } = {}) {
    const enter = (i) => (still ? 1 : out(clamp((now - born - Math.min(i, 14) * 26) / 380)));
    at(g, s.size); g.fillStyle = BONE;
    l.setTransform(1, 0, 0, 1, 0, 0); l.clearRect(0, 0, layer.width, layer.height); l.setTransform(...scaleT); at(l, s.size); l.fillStyle = BONE;
    s.put.forEach((p, i) => {
      const u = units[i], e = enter(i), px = x + p.x, py = y + p.y + (1 - e) * s.size * 0.32 + rise;
      const done = t == null ? 1 : clamp((t - u.t0) / Math.max(1, u.t1 - u.t0)), on = t != null && done > 0 && done < 1;
      const k = on ? 1 + 0.07 * push : 1, cx = px + p.w / 2;
      const draw = (c) => { if (k === 1) return c.fillText(p.text, px, py); c.save(); c.translate(cx, py); c.scale(k, k); c.fillText(p.text, -p.w / 2, 0); c.restore(); };
      if (done < 1) { g.globalAlpha = 0.24 * e * alpha; draw(g); }
      if (done > 0) {
        l.globalAlpha = e;
        if (done < 1) { l.save(); l.beginPath(); l.rect(px - s.size * 0.1, py - s.size * 1.2, (p.w * k + s.size * 0.14) * done, s.size * 1.7); l.clip(); draw(l); l.restore(); } else draw(l);
      }
    });
    l.globalAlpha = 1; ink(r, x - s.size * 0.12, y + rise, s.w + s.size * 0.24, s.h * 1.04, power);
    g.save(); g.setTransform(1, 0, 0, 1, 0, 0); g.globalAlpha = alpha; g.drawImage(layer, 0, 0); g.restore(); g.globalAlpha = 1;
  }
  let scaleT = [1, 0, 0, 1, 0, 0];
  const small = (text, x, y, size, alpha, w) => { at(g, size); g.globalAlpha = alpha; g.fillStyle = BONE; let t = upper ? text.toUpperCase() : text; while (t.length > 2 && g.measureText(t).width > w) t = t.slice(0, -2).trimEnd() + '…'; g.fillText(t, x, y); g.globalAlpha = 1; };

  const frame = (now) => {
    const dt = Math.min(0.05, Math.max(0.001, (now - (last || now - 16)) / 1000)); last = now;
    const w = canvas.clientWidth, h = canvas.clientHeight; if (!w || !h) return;
    const dpr = Math.min(devicePixelRatio || 1, 2, Math.sqrt(3_000_000 / (w * h))), W = Math.round(w * dpr), H = Math.round(h * dpr);
    if (canvas.width !== W || canvas.height !== H) { for (const c of [canvas, layer]) { c.width = W; c.height = H; } }
    restyle(now);
    const r = (!still && rhythm?.()) || quiet, s = info(), ly = s.lyrics;
    push = Math.max(r.kick, push * Math.exp(-dt * 9));
    scaleT = [dpr, 0, 0, dpr, 0, 0]; g.setTransform(...scaleT);
    g.fillStyle = '#050404'; g.fillRect(0, 0, w, h);
    // the room: the cover's colour, brighter with the lows
    const glow = g.createRadialGradient(w * 0.2, h * 1.05, 0, w * 0.2, h * 1.05, Math.hypot(w, h) * (0.62 + 0.1 * push));
    glow.addColorStop(0, `rgba(${mood},${(0.2 + 0.2 * push + 0.12 * r.drop).toFixed(3)})`); glow.addColorStop(1, `rgba(${mood},0)`);
    g.fillStyle = glow; g.fillRect(0, 0, w, h);

    const x = Math.max(24, w * 0.07), bw = w - 2 * x, bh = h * 0.56, lines = ly?.lines ?? [];
    const name = () => { const u = pieces({ t: 0, text: s.title || 'RizeTune' }); return [u, setting('n' + s.title, u, bw, h * 0.42, h * 0.24, 4)]; };
    if (ly?.synced && lines.length) {
      const st = stageAt(lines, s.pos), id = st.kind === 'verse' ? `v${st.i}` : `b${st.next}`;
      if (!shown || shown.id !== id || shown.ly !== ly) { leaving = shown && shown.ly === ly && !still ? { ...shown, gone: now } : null; shown = { id, ly, st, born: now }; }
      const show = (it, alpha, rise) => {
        const [units, set] = it.st.kind === 'verse' ? (() => { const L = lines[it.st.i], u = (it.units ??= pieces(L, lines[it.st.i + 1]?.t)); return [u, setting('v' + L.text, u, bw, bh, h * 0.23)]; })() : name();
        const y = (h - set.h) / 2 - h * 0.02;
        verse(set, units, it.st.kind === 'verse' ? s.pos + 60 : null, r, W, H, x, y, { alpha, rise, power: it.st.kind === 'verse' ? 0 : 1, now, born: it.born });
        return [y, set];
      };
      if (leaving) { const k = (now - leaving.gone) / 200; if (k >= 1) leaving = null; else show(leaving, 1 - k, -h * 0.05 * out(k)); }
      const [y, set] = show(shown, 1, 0), cap = Math.min(30, Math.max(16, h * 0.032));
      if (st.kind === 'verse') { const n = lines.slice(st.i + 1).find((q) => q.text.trim()); if (n) small(n.text, x, Math.min(h - 40, y + set.h + cap * 2.1), cap, 0.46, bw); } else {
        small(s.artist || '', x, y + set.h + cap * 1.5, cap, 0.62, bw);
        const to = st.next >= 0 ? lines[st.next].t - s.pos : 0; // the next verse is coming: a line that empties
        if (to > 0) { g.fillStyle = `rgb(${accent})`; g.fillRect(x, y + set.h + cap * 2.4, bw * Math.min(1, to / 12000), 3); }
      }
    } else if (lines.length) { // no times: the text rolls with the song, nothing claims to be the verse being sung
      shown = null;
      const size = Math.max(24, Math.min(w * 0.05, h * 0.064)), key = `${size}|${bw}|${font}`;
      if (roll?.ly !== ly || roll.key !== key) {
        const rows = []; let y = 0;
        for (const q of lines) { if (!q.text.trim()) { y += size * 0.7; continue; } const u = pieces({ t: 0, text: q.text }), widths = []; at(g, size); let cx = 0; for (const p of u) { const t = upper ? p.text.toUpperCase() : p.text, pw = g.measureText(t).width; if (cx && cx + pw > bw) { rows.push({ y, text: widths.join('') }); widths.length = 0; y += size * 1.04; cx = 0; } widths.push(t + (p.sp ? ' ' : '')); cx += pw + (p.sp ? g.measureText(' ').width : 0); } rows.push({ y, text: widths.join('') }); y += size * 1.34; }
        roll = { ly, key, rows, h: y };
      }
      const top = h * 0.5 - clamp(s.dur ? s.pos / s.dur : 0) * roll.h;
      l.setTransform(1, 0, 0, 1, 0, 0); l.clearRect(0, 0, W, H); l.setTransform(...scaleT); at(l, size); l.fillStyle = BONE;
      for (const q of roll.rows) { const y = top + q.y; if (y < -size || y > h + size) continue; const far = Math.abs(y - h * 0.5) / (h * 0.5); l.globalAlpha = clamp(1.05 - far * far) * 0.94; l.fillText(q.text, x, y); }
      l.globalAlpha = 1; ink(r, x, h * 0.12, bw, h * 0.76, 0.4);
      g.save(); g.setTransform(1, 0, 0, 1, 0, 0); g.drawImage(layer, 0, 0); g.restore();
    } else {
      if (shown?.id !== 'name' || shown.title !== s.title) shown = { id: 'name', title: s.title, born: now };
      const [u, set] = name(), y = (h - set.h) / 2 - h * 0.02, cap = Math.min(30, Math.max(16, h * 0.032));
      verse(set, u, null, r, W, H, x, y, { power: 1, now, born: shown.born });
      small(s.artist || '', x, y + set.h + cap * 1.5, cap, 0.62, bw);
      if (ly) small(ly.status === 'error' ? tr('Não consegui buscar a letra') : tr('Sem letra para esta faixa'), x, y + set.h + cap * 3, cap * 0.8, 0.5, bw);
    }
  };
  const loop = (now) => { raf = requestAnimationFrame(loop); frame(now); };
  const timer = still ? setInterval(() => frame(performance.now()), 200) : 0; // reduced motion: words still light up, nothing moves
  const seen = () => { cancelAnimationFrame(raf); raf = 0; if (!document.hidden && !still) { last = 0; raf = requestAnimationFrame(loop); } };
  document.addEventListener('visibilitychange', seen);
  document.fonts?.ready.then(() => sets.clear());
  if (still) requestAnimationFrame(frame); else seen();
  stopIt = () => { cancelAnimationFrame(raf); raf = 0; clearInterval(timer); document.removeEventListener('visibilitychange', seen); };
}
export function stopVerse() { stopIt?.(); stopIt = null; }

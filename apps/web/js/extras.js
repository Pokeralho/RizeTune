// Weather (Open-Meteo), profile customization (name / photo / Ghoul–Humano side), Kagune visualizer.
import { $, LOCAL, S, api, calm, esc, modal, toast } from './core.js';

// The user-selectable accent (Ciano, Magenta…) is gone: crimson is fixed and the choice is now the side (Ghoul / Humano).
// Older builds wrote the accent as inline custom properties on <html>; nothing reads prefs.accent any more.

// the Local edition keeps the photo itself (a data: URL) where the server keeps a hash
export const avatarUrl = (h) => (!h ? null : h.startsWith('data:image/') ? h : `/api/avatars/${h}`);

// square-crop and shrink a picked photo to a 256 px JPEG data: URL
async function shrinkPhoto(file) {
  const bmp = await createImageBitmap(file);
  const side = Math.min(bmp.width, bmp.height), c = document.createElement('canvas');
  c.width = c.height = 256;
  c.getContext('2d').drawImage(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side, 0, 0, 256, 256);
  bmp.close?.();
  return c.toDataURL('image/jpeg', 0.86);
}
export async function loadProfile() {
  try { S.profile = await api('/api/me/profile'); } catch { return; }
  const tag = $('#userTag');
  if (tag) tag.innerHTML = `${S.profile.avatarHash ? `<img class="avatar-img" src="${avatarUrl(S.profile.avatarHash)}" alt="">` : `<span class="avatar-ini" aria-hidden="true">${esc((S.profile.displayName || '?').slice(0, 1).toUpperCase())}</span>`}<span>${esc(S.profile.displayName)}</span>`;
}

export function customizeCard() {
  const p = S.profile ?? { displayName: S.user?.username, prefs: {} };
  return `<section class="panel-card"><h3>Perfil</h3>
    <div class="profile-row">
      <label class="avatar-pick" title="Trocar foto">${p.avatarHash ? `<img src="${avatarUrl(p.avatarHash)}" alt="">` : `<span>${esc((p.displayName || '?')[0].toUpperCase())}</span>`}
        <input type="file" accept="image/*" id="avatarFile" hidden></label>
      <form id="nameForm" class="inline-form" style="flex:1;margin:0"><label class="sr-only" for="profileName">Seu nome</label><input id="profileName" name="name" maxlength="40" value="${esc(p.displayName || '')}" placeholder="Seu nome"><button class="btn-ghost">Salvar</button></form>
    </div>
    <p class="dim small">Toque na foto para trocar.${p.avatarHash ? ' <button type="button" class="link-btn" data-avatar-remove>Remover foto</button>' : ''}${LOCAL ? ' Fica só neste aparelho.' : ''}</p>
  </section>`;
}
export function bindCustomize(onDone) {
  $('#avatarFile')?.addEventListener('change', async (e) => {
    const f = e.target.files?.[0]; if (!f) return;
    if (LOCAL) {
      let avatar;
      try { avatar = await shrinkPhoto(f); } catch { return toast('Não consegui abrir essa imagem', 'error'); }
      await api('/api/me/profile', { method: 'PATCH', body: JSON.stringify({ avatar }) });
      await loadProfile(); toast('Foto atualizada'); return onDone?.();
    }
    const fd = new FormData(); fd.append('file', f, f.name);
    const r = await fetch('/api/me/avatar', { method: 'POST', headers: { Authorization: 'Bearer ' + S.token }, body: fd });
    if (!r.ok) return toast('Falha ao enviar a foto', 'error');
    await loadProfile(); toast('Foto atualizada'); onDone?.();
  });
  $('[data-avatar-remove]')?.addEventListener('click', async () => {
    if (!LOCAL) return toast('Envie outra foto para trocar', 'info');
    await api('/api/me/profile', { method: 'PATCH', body: JSON.stringify({ avatar: null }) });
    await loadProfile(); toast('Foto removida'); onDone?.();
  });
  $('#nameForm')?.addEventListener('submit', async (e) => {
    e.preventDefault();
    await api('/api/me/profile', { method: 'PATCH', body: JSON.stringify({ displayName: new FormData(e.target).get('name') }) });
    await loadProfile(); toast('Salvo'); onDone?.();
  });
}

// ---------------------------------------------------------------- weather
// weather glyphs are kanji (晴 clear, 月 clear night, 曇 clouds, 霧 fog, 雨 rain, 雪 snow, 雷 storm)
const WMO = (c, day = true) => c === 0 ? [day ? '晴' : '月', 'Céu limpo'] : c <= 2 ? [day ? '晴' : '月', 'Poucas nuvens'] : c === 3 ? ['曇', 'Nublado'] : c <= 48 ? ['霧', 'Neblina']
  : c <= 57 ? ['雨', 'Garoa'] : c <= 67 || (c >= 80 && c <= 82) ? ['雨', 'Chuva'] : c <= 77 || c === 85 || c === 86 ? ['雪', 'Neve'] : c >= 95 ? ['雷', 'Tempestade'] : ['気', '—'];
// ~1 km is plenty for a forecast: the exact GPS position is never stored (localStorage) nor sent to the weather API
const coarse = (v) => Math.round(Number(v) * 100) / 100;
const setLoc = (l) => { try { localStorage.setItem('rm_weather', JSON.stringify({ lat: coarse(l.lat), lon: coarse(l.lon), city: l.city })); } catch { /* ignore */ } };
const getLoc = () => {
  try {
    const l = JSON.parse(localStorage.getItem('rm_weather') || 'null');
    if (!l) return null;
    if (l.lat !== coarse(l.lat) || l.lon !== coarse(l.lon)) setLoc(l); // saved by an older version: drop the precision
    return { ...l, lat: coarse(l.lat), lon: coarse(l.lon) };
  } catch { return null; }
};

export function weatherSlot() { return '<div id="weather" class="weather"></div>'; }
export async function renderWeather() {
  const box = $('#weather'); if (!box) return;
  const loc = getLoc();
  if (!loc) {
    box.innerHTML = `<div class="weather-empty"><span class="wx-emoji rt-kanji" aria-hidden="true">晴</span><div><b>Clima na sua rádio</b><span class="dim">Mostre a previsão do tempo aqui.</span></div>
      <div class="actions" style="margin:0"><button class="btn-ghost rt-tech" data-wx="geo">Usar minha localização</button><button class="btn-ghost rt-tech" data-wx="city">Digitar cidade</button></div></div>`;
  } else {
    try {
      const r = await fetch(`https://api.open-meteo.com/v1/forecast?latitude=${loc.lat}&longitude=${loc.lon}&current=temperature_2m,apparent_temperature,weather_code,is_day,relative_humidity_2m,wind_speed_10m&daily=weather_code,temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=4`).then((x) => x.json());
      const c = r.current, d = r.daily, [emo, label] = WMO(c.weather_code, c.is_day === 1);
      const days = ['Dom', 'Seg', 'Ter', 'Qua', 'Qui', 'Sex', 'Sáb'];
      box.innerHTML = `<div class="weather-now" data-wx="city" title="Trocar cidade" role="button" tabindex="0"><span class="wx-emoji rt-kanji" aria-hidden="true">${emo}</span>
        <div><b class="wx-temp">${Math.round(c.temperature_2m)}°</b><span class="dim">${label} • sensação ${Math.round(c.apparent_temperature)}°</span></div>
        <div class="wx-meta"><span class="rt-tech hot">${esc(loc.city.toUpperCase())}</span><span class="rt-tech dim">Umid ${c.relative_humidity_2m}% · Vento ${Math.round(c.wind_speed_10m)} km/h</span></div></div>
        <div class="wx-days">${d.time.slice(1).map((t, i) => `<div><span class="rt-tech dim">${days[new Date(t + 'T12:00').getDay()].toUpperCase()}</span><span class="rt-kanji wx-k" aria-hidden="true">${WMO(d.weather_code[i + 1])[0]}</span><span class="dim small">${Math.round(d.temperature_2m_min[i + 1])}° / ${Math.round(d.temperature_2m_max[i + 1])}°</span></div>`).join('')}</div>`;
    } catch { box.innerHTML = '<p class="dim small">Clima indisponível agora.</p>'; }
  }
  box.onclick = async (e) => {
    const b = e.target.closest('[data-wx]'); if (!b) return;
    if (b.dataset.wx === 'geo') {
      navigator.geolocation?.getCurrentPosition(async (pos) => {
        const lat = coarse(pos.coords.latitude), lon = coarse(pos.coords.longitude);
        let city = 'Sua localização';
        try { city = (await fetch(`https://geocoding-api.open-meteo.com/v1/reverse?latitude=${lat}&longitude=${lon}&language=pt&count=1`).then((x) => x.json())).results?.[0]?.name || city; } catch { /* ignore */ }
        setLoc({ lat, lon, city }); renderWeather();
      }, () => toast('Não consegui acessar a localização', 'error'));
    } else {
      modal(`<h2>Cidade do clima</h2><form id="wxForm" class="form"><input name="city" placeholder="Ex.: Bauru" required>
        <div class="actions"><button type="button" class="btn-ghost" data-close>Cancelar</button><button class="btn-primary">Salvar</button></div></form>`, {
        onMount: (el, close) => $('#wxForm', el).addEventListener('submit', async (ev) => {
          ev.preventDefault();
          const q = new FormData(ev.target).get('city');
          const r = await fetch(`https://geocoding-api.open-meteo.com/v1/search?count=1&language=pt&name=${encodeURIComponent(q)}`).then((x) => x.json()).catch(() => ({}));
          const g = r.results?.[0]; if (!g) return toast('Cidade não encontrada', 'error');
          setLoc({ lat: g.latitude, lon: g.longitude, city: g.name }); close(); renderWeather();
        }),
      });
    }
  };
}

// ---------------------------------------------------------------- Kagune visualizer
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

/** `analyser` may be the AnalyserNode or a getter (the audio graph is built lazily on first play). */
export function startKagune(canvas, analyser, info) {
  stopKagune();
  const g = canvas.getContext('2d');
  const reduce = calm();
  const getAn = typeof analyser === 'function' ? analyser : () => analyser;
  let freq = new Uint8Array(1024);
  const st = { sub: 0, bass: 0, lowMid: 0, mid: 0, high: 0, bassAvg: 0, kick: 0, lastKick: 0, pulse: 0, level: 0 };
  const sparks = [];
  let img = null, imgKey = '', last = performance.now(), fresh = true, cardA = 1;

  const avg = (an, lo, hi) => {
    const binHz = an.context.sampleRate / an.fftSize;
    const a = Math.max(1, Math.floor(lo / binHz)), b = Math.min(freq.length - 1, Math.max(a, Math.ceil(hi / binHz)));
    let s = 0; for (let i = a; i <= b; i++) s += freq[i];
    return s / (b - a + 1) / 255;
  };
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

    // ---- analysis: band energies with fast attack / slow release, kick = bass spike over its running average
    const an = getAn();
    if (an && !reduce) {
      if (freq.length !== an.frequencyBinCount) freq = new Uint8Array(an.frequencyBinCount);
      an.getByteFrequencyData(freq);
    }
    const live = !!an && t.playing && !reduce;
    const target = live
      ? { sub: avg(an, 30, 70), bass: avg(an, 60, 160), lowMid: avg(an, 160, 500), mid: avg(an, 500, 2000), high: avg(an, 2000, 9000) }
      : reduce ? { sub: 0.42, bass: 0.36, lowMid: 0.32, mid: 0.28, high: 0.2 } : { sub: 0, bass: 0, lowMid: 0, mid: 0, high: 0 };
    for (const k of Object.keys(target)) {
      const v = target[k] ** 1.4;
      st[k] = reduce ? v : st[k] + (v - st[k]) * (v > st[k] ? 1 - Math.exp(-dt * 30) : 1 - Math.exp(-dt * 5));
    }
    st.level = (st.sub + st.bass + st.lowMid + st.mid + st.high) / 5;
    st.bassAvg += (st.bass - st.bassAvg) * (1 - Math.exp(-dt * 2.2));
    if (live && st.bass > st.bassAvg * 1.22 && st.bass > 0.22 && now - st.lastKick > 220) { st.kick = 1; st.lastKick = now; }
    else st.kick = Math.max(0, st.kick - dt * 3.2);
    st.pulse += ((st.bass * 0.7 + st.sub * 0.3) - st.pulse) * (1 - Math.exp(-dt * 14));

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
    if (img) g.drawImage(img, cx - R, cy - R, R * 2, R * 2);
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
export function stopKagune() {
  cancelAnimationFrame(kaguneRaf); kaguneRaf = 0;
  clearTimeout(kaguneTimer); kaguneTimer = 0;
  if (kaguneOnVis) { document.removeEventListener('visibilitychange', kaguneOnVis); kaguneOnVis = null; }
}

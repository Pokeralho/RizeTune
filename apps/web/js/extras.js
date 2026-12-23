// Weather (Open-Meteo), profile customization (name / photo / Ghoul–Humano side).
import { lang, tr } from './i18n.js';
import { $, LOCAL, S, api, calm, esc, modal, toast } from './core.js';

// The user-selectable accent (Ciano, Magenta…) is gone: crimson is fixed and the choice is now the side (Ghoul / Humano).
// Older builds wrote the accent as inline custom properties on <html>; nothing reads prefs.accent any more.

// the Local edition keeps the photo itself (a data: URL) where the server keeps a hash. Both are checked strictly
// (same rule as local/library.js AVATAR_RE): a restored backup can carry anything, and this lands in an src attribute.
const AVATAR_DATA = /^data:image\/(jpeg|png|webp);base64,[A-Za-z0-9+/=]+$/;
export const avatarUrl = (h) => (typeof h !== 'string' || !h ? null : h.startsWith('data:') ? (AVATAR_DATA.test(h) ? h : null)
  : /^[A-Za-z0-9_-]{1,128}$/.test(h) ? `/api/avatars/${h}` : null);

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
  const src = avatarUrl(S.profile.avatarHash);
  if (tag) tag.innerHTML = `${src ? `<img class="avatar-img" src="${esc(src)}" alt="">` : `<span class="avatar-ini" aria-hidden="true">${esc((S.profile.displayName || '?').slice(0, 1).toUpperCase())}</span>`}<span>${esc(S.profile.displayName)}</span>`;
}

export function customizeCard() {
  const p = S.profile ?? { displayName: S.user?.username, prefs: {} };
  const src = avatarUrl(p.avatarHash);
  return `<section class="panel-card"><h3>${tr('Perfil')}</h3>
    <div class="profile-row">
      <label class="avatar-pick" title="${tr('Trocar foto')}">${src ? `<img src="${esc(src)}" alt="">` : `<span>${esc((p.displayName || '?')[0].toUpperCase())}</span>`}
        <input type="file" accept="image/*" id="avatarFile" hidden></label>
      <form id="nameForm" class="inline-form" style="flex:1;margin:0"><label class="sr-only" for="profileName">${tr('Seu nome')}</label><input id="profileName" name="name" maxlength="40" value="${esc(p.displayName || '')}" placeholder="${tr('Seu nome')}"><button class="btn-ghost">${tr('Salvar')}</button></form>
    </div>
    <p class="dim small">${tr('Toque na foto para trocar.')}${p.avatarHash ? ` <button type="button" class="link-btn" data-avatar-remove>${tr('Remover foto')}</button>` : ''}${LOCAL ? ` ${tr('Fica só neste aparelho.')}` : ''}</p>
  </section>`;
}
export function bindCustomize(onDone) {
  $('#avatarFile')?.addEventListener('change', async (e) => {
    const f = e.target.files?.[0]; if (!f) return;
    if (LOCAL) {
      let avatar;
      try { avatar = await shrinkPhoto(f); } catch { return toast(tr('Não consegui abrir essa imagem'), 'error'); }
      await api('/api/me/profile', { method: 'PATCH', body: JSON.stringify({ avatar }) });
      await loadProfile(); toast(tr('Foto atualizada')); return onDone?.();
    }
    const fd = new FormData(); fd.append('file', f, f.name);
    const r = await fetch('/api/me/avatar', { method: 'POST', headers: { Authorization: 'Bearer ' + S.token }, body: fd });
    if (!r.ok) return toast(tr('Falha ao enviar a foto'), 'error');
    await loadProfile(); toast(tr('Foto atualizada')); onDone?.();
  });
  $('[data-avatar-remove]')?.addEventListener('click', async () => {
    if (!LOCAL) return toast(tr('Envie outra foto para trocar'), 'info');
    await api('/api/me/profile', { method: 'PATCH', body: JSON.stringify({ avatar: null }) });
    await loadProfile(); toast(tr('Foto removida')); onDone?.();
  });
  $('#nameForm')?.addEventListener('submit', async (e) => {
    e.preventDefault();
    await api('/api/me/profile', { method: 'PATCH', body: JSON.stringify({ displayName: new FormData(e.target).get('name') }) });
    await loadProfile(); toast(tr('Salvo')); onDone?.();
  });
}

// ---------------------------------------------------------------- weather
// weather glyphs are kanji (晴 clear, 月 clear night, 曇 clouds, 霧 fog, 雨 rain, 雪 snow, 雷 storm)
const WMO = (c, day = true) => c === 0 ? [day ? '晴' : '月', tr('Céu limpo')] : c <= 2 ? [day ? '晴' : '月', tr('Poucas nuvens')] : c === 3 ? ['曇', tr('Nublado')] : c <= 48 ? ['霧', tr('Neblina')]
  : c <= 57 ? ['雨', tr('Garoa')] : c <= 67 || (c >= 80 && c <= 82) ? ['雨', tr('Chuva')] : c <= 77 || c === 85 || c === 86 ? ['雪', tr('Neve')] : c >= 95 ? ['雷', tr('Tempestade')] : ['気', '—'];
const getLoc = () => { try { return JSON.parse(localStorage.getItem('rm_weather') || 'null'); } catch { return null; } };
const setLoc = (l) => { try { localStorage.setItem('rm_weather', JSON.stringify(l)); } catch { /* ignore */ } };

export function weatherSlot() { return '<div id="weather" class="weather"></div>'; }
export async function renderWeather() {
  const box = $('#weather'); if (!box) return;
  const loc = getLoc();
  if (!loc) {
    box.innerHTML = `<div class="weather-empty"><span class="wx-emoji rt-kanji" aria-hidden="true">晴</span><div><b>${tr('Clima na sua rádio')}</b><span class="dim">${tr('Mostre a previsão do tempo aqui.')}</span></div>
      <div class="actions" style="margin:0"><button class="btn-ghost rt-tech" data-wx="geo">${tr('Usar minha localização')}</button><button class="btn-ghost rt-tech" data-wx="city">${tr('Digitar cidade')}</button></div></div>`;
  } else {
    try {
      const r = await fetch(`https://api.open-meteo.com/v1/forecast?latitude=${loc.lat}&longitude=${loc.lon}&current=temperature_2m,apparent_temperature,weather_code,is_day,relative_humidity_2m,wind_speed_10m&daily=weather_code,temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=4`).then((x) => x.json());
      const c = r.current, d = r.daily, [emo, label] = WMO(c.weather_code, c.is_day === 1);
      const days = tr('Dom Seg Ter Qua Qui Sex Sáb').split(' ');
      box.innerHTML = `<div class="weather-now" data-wx="city" title="${tr('Trocar cidade')}" role="button" tabindex="0"><span class="wx-emoji rt-kanji" aria-hidden="true">${emo}</span>
        <div><b class="wx-temp">${Math.round(c.temperature_2m)}°</b><span class="dim">${tr`${label} • sensação ${Math.round(c.apparent_temperature)}°`}</span></div>
        <div class="wx-meta"><span class="rt-tech hot">${esc(loc.city)}</span><span class="rt-tech dim">${tr`Umid ${c.relative_humidity_2m}% · Vento ${Math.round(c.wind_speed_10m)} km/h`}</span></div></div>
        <div class="wx-days">${d.time.slice(1).map((t, i) => `<div><span class="rt-tech dim">${days[new Date(t + 'T12:00').getDay()].toUpperCase()}</span><span class="rt-kanji wx-k" aria-hidden="true">${WMO(d.weather_code[i + 1])[0]}</span><span class="dim small">${Math.round(d.temperature_2m_min[i + 1])}° / ${Math.round(d.temperature_2m_max[i + 1])}°</span></div>`).join('')}</div>`;
    } catch { box.innerHTML = `<p class="dim small">${tr('Clima indisponível agora.')}</p>`; }
  }
  box.onclick = async (e) => {
    const b = e.target.closest('[data-wx]'); if (!b) return;
    if (b.dataset.wx === 'geo') {
      navigator.geolocation?.getCurrentPosition(async (pos) => {
        const { latitude: lat, longitude: lon } = pos.coords;
        let city = tr('Sua localização');
        try { city = (await fetch(`https://geocoding-api.open-meteo.com/v1/reverse?latitude=${lat}&longitude=${lon}&language=${lang.slice(0, 2)}&count=1`).then((x) => x.json())).results?.[0]?.name || city; } catch { /* ignore */ }
        setLoc({ lat, lon, city }); renderWeather();
      }, () => toast(tr('Não consegui acessar a localização'), 'error'));
    } else {
      modal(`<h2>${tr('Cidade do clima')}</h2><form id="wxForm" class="form"><input name="city" placeholder="${tr('Ex.: Bauru')}" required>
        <div class="actions"><button type="button" class="btn-ghost" data-close>${tr('Cancelar')}</button><button class="btn-primary">${tr('Salvar')}</button></div></form>`, {
        onMount: (el, close) => $('#wxForm', el).addEventListener('submit', async (ev) => {
          ev.preventDefault();
          const q = new FormData(ev.target).get('city');
          const r = await fetch(`https://geocoding-api.open-meteo.com/v1/search?count=1&language=${lang.slice(0, 2)}&name=${encodeURIComponent(q)}`).then((x) => x.json()).catch(() => ({}));
          const g = r.results?.[0]; if (!g) return toast(tr('Cidade não encontrada'), 'error');
          setLoc({ lat: g.latitude, lon: g.longitude, city: g.name }); close(); renderWeather();
        }),
      });
    }
  };
}

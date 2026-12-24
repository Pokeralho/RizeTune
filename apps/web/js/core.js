// Shared state + helpers.
import { tr, trMsg } from './i18n.js';

export const $ = (s, el = document) => el.querySelector(s);
export const $$ = (s, el = document) => [...el.querySelectorAll(s)];

/** RizeTune Local (web): no server, music from this device (see /local/). */
export const LOCAL = !!window.RM_LOCAL;

// Caçar (web ingestion) is optional on self-hosted servers; older servers don't send the flag → on.
export const hunt = () => LOCAL || S.user?.features?.ingest !== false;
export const S = {
  token: LOCAL ? 'local' : localStorage.getItem('rm_token'),
  user: null,
  likes: new Set(),
  playlists: [],
  deviceId: localStorage.getItem('rm_device') || (() => { const d = 'web-' + crypto.randomUUID().slice(0, 8); localStorage.setItem('rm_device', d); return d; })(),
};

// Tiny pub/sub between modules
const listeners = new Map();
export const on = (ev, fn) => { (listeners.get(ev) ?? listeners.set(ev, new Set()).get(ev)).add(fn); return () => listeners.get(ev).delete(fn); };
export const emit = (ev, data) => listeners.get(ev)?.forEach((fn) => { try { fn(data); } catch (e) { console.error(e); } });

export const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
export const fmt = (ms) => { if (ms == null || !isFinite(ms) || ms < 0) return '0:00'; const s = Math.floor(ms / 1000); return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`; };
// the server renders 128 / 512 / 1024 only: snap any requested size up to one of those (256 used to 400 → no cover)
const coverSize = (n) => (n <= 128 ? 128 : n <= 512 ? 512 : 1024);
export const coverUrl = (h, size = 512) => (!h ? null : LOCAL ? window.RM_COVER(h) : `/api/covers/${h}/${coverSize(+size || 512)}`);
export const coverAttrs = (h, size) => (coverUrl(h, size) ? `style="background-image:url('${coverUrl(h, size)}')"` : '');
export const coverClass = (h) => (coverUrl(h) ? '' : ' empty');

/** "1 faixa", "12 faixas"… */
export const nTracks = (n) => (n === 1 ? tr('1 faixa') : tr`${n} faixas`);
export const nSongs = (n) => (n === 1 ? tr('1 música') : tr`${n} músicas`);
export const nAlbums = (n) => (n === 1 ? tr('1 álbum') : tr`${n} álbuns`);

/** Hi-Res Audio: lossless at more than CD quality (≥ 24-bit or > 48 kHz), or DSD. */
export const isHiRes = (a) => !!a?.lossless && (/^DSD/i.test(a.codec || '') || (a.bitDepth ?? 0) >= 24 || (a.sampleRate ?? 0) > 48000);
export function techBadge(t) {
  if (!t) return { text: '', lossless: false, hires: false };
  const a = t.audio || {};
  const codec = (a.codec || a.container || '').split(/[\s(]/)[0].toUpperCase().replace('MPEG', 'MP3');
  const parts = [codec || 'AUDIO'];
  if (/^DSD/.test(codec) && a.sampleRate) parts.push(`${+(a.sampleRate / 1e6).toFixed(1)} MHz`); // DSD64 • 2.8 MHz
  else if (a.lossless && a.bitDepth && a.sampleRate) parts.push(`${a.bitDepth} bits/${+(a.sampleRate / 1000).toFixed(1)} kHz`);
  else if (a.bitrate) parts.push(`${Math.round(a.bitrate / 1000)} kbps`);
  const hires = isHiRes(a);
  if (hires) parts.push('Hi-Res');
  if (t.bpm) parts.push(`${Math.round(t.bpm)} BPM`);
  parts.push(t.online ? 'Internet' : 'Local');
  return { text: parts.join(' • '), lossless: !!a.lossless, hires };
}

// ---------------------------------------------------------------- 20区 · Ink & Kakugan helpers (docs/DESIGN.md)
/** Page title: an optional quiet line above, the title and a one-line subtitle. */
export const chapter = ({ title, sub = '', kicker = '' }) => `
  <header class="chapter">
    ${kicker ? `<p class="ch-kicker rt-tech">${kicker}</p>` : ''}
    <h1 class="ch-title">${title}</h1>
    ${sub ? `<p class="ch-sub">${sub}</p>` : ''}
  </header>`;

/** Loading state "1000 − 7": counts down 1000 · 993 · 986 … (one step / 90 ms) instead of a spinner. */
let countT = 0;
const paintCount = (el) => { const n = +el.dataset.count; el.innerHTML = `<b>${n}</b><i>·</i>${n - 7}<i>·</i>${n - 14}`; };
export function countdown(label = tr('Carregando')) {
  if (!countT) countT = setInterval(() => {
    const els = document.querySelectorAll('[data-count]');
    if (!els.length) { clearInterval(countT); countT = 0; return; }
    els.forEach((el) => { const n = +el.dataset.count - 7; el.dataset.count = n < 14 ? 1000 : n; paintCount(el); });
  }, 90);
  return `<p class="countdown rt-tech" role="status"><span class="sr-only">${esc(label)}…</span><span class="cd-n" data-count="1000" aria-hidden="true"><b>1000</b><i>·</i>993<i>·</i>986</span></p>`;
}

/** Run `update` inside a View Transition when the page is painting; if no frame comes within 300 ms
 *  (minimized window, background tab) the transition is skipped and `update` runs right away, exactly once. */
export async function transition(update, before) {
  let ran = false;
  const once = () => { if (!ran) { ran = true; update(); } };
  if (!document.startViewTransition || document.hidden) return once();
  before?.();
  const vt = document.startViewTransition(once);
  vt.ready.catch(() => {}); vt.finished.catch(() => {}); // a skipped transition is not an error
  await Promise.race([vt.updateCallbackDone.catch(() => {}), new Promise((r) => setTimeout(r, 300))]);
  if (!ran) { vt.skipTransition(); once(); }
  return vt;
}

/** Three sides of the same page: Ghoul (ink) / Humano (paper) / CCG (the lab). Stored as rt_side, applied before first paint by index.html. */
export const SIDE_NAME = { ghoul: 'Ghoul', human: tr('Humano'), ccg: 'CCG' };
export const SIDES = Object.keys(SIDE_NAME);
const SIDE_META = { ghoul: '#0b0a0a', human: '#ebe3d6', ccg: '#eef1f4' };
/** Styles (Ajustes > Aparência > Estilo, /skins.css). '' = Original. Sintonia and Capa bring their own colours: the side
 *  below only says whether they are dark or light, and the user's own side waits in rt_side. */
export const SKIN_NAME = { '': 'Original', kakugan: 'Kakugan', sintonia: 'Sintonia', capa: 'Capa' };
const SKIN_BASE = { sintonia: ['ghoul', '#0a2624'], capa: ['ccg', '#ffffff'], capaDark: ['ghoul', '#0d0d0f'] }; // index.html has the same pairs, for the first paint
/** Capa's light or dark page: rt_look.tone = '' (light) | 'dark' | 'auto' (as the system). */
const systemDark = globalThis.matchMedia?.('(prefers-color-scheme: dark)');
export const tone = () => { try { return JSON.parse(localStorage.getItem('rt_look') || '{}')?.tone || ''; } catch { return ''; } };
export const isDark = () => (skin() === 'capa' ? tone() === 'dark' || (tone() === 'auto' && systemDark?.matches) : skin() === 'sintonia' || storedSide() === 'ghoul');
const skinBase = () => SKIN_BASE[skin() === 'capa' && isDark() ? 'capaDark' : skin()];
systemDark?.addEventListener?.('change', () => { if (skin() === 'capa' && tone() === 'auto') applySide(); });
export const skin = () => (SKIN_NAME[document.documentElement.dataset.skin] ? document.documentElement.dataset.skin : '');
const storedSide = () => { try { const s = localStorage.getItem('rt_side'); return SIDE_NAME[s] ? s : 'ghoul'; } catch { return side(); } };
/** Put the side the current style calls for on the page. */
export function applySide(s = storedSide()) { document.documentElement.dataset.side = skinBase()?.[0] ?? s; paintSide(); emit('side', side()); }
export const side = () => (SIDE_NAME[document.documentElement.dataset.side] ? document.documentElement.dataset.side : 'ghoul');
/** Motion is off when the OS asks for it or when Ajustes > Aparência says so. */
export const calm = () => document.documentElement.dataset.motion === 'reduce' || matchMedia('(prefers-reduced-motion: reduce)').matches;
export function paintSide() {
  const s = side();
  document.querySelectorAll('[data-side-label]').forEach((el) => (el.textContent = skin() === 'capa' ? (isDark() ? tr('Escuro') : tr('Claro')) : SIDE_NAME[s]));
  document.querySelectorAll('[data-side-set]').forEach((b) => b.setAttribute('aria-pressed', b.dataset.sideSet === s));
  const meta = document.querySelector('meta[name="theme-color"]'); if (meta) meta.content = skinBase()?.[1] ?? SIDE_META[s];
}
/** Switch sides: a crimson iris opens from the toggle and the page inverts behind it (instant with reduced motion). */
export function setSide(next, from) {
  next = SIDE_NAME[next] ? next : 'ghoul';
  if (next === side()) return;
  try { localStorage.setItem('rt_side', next); } catch { /* private mode */ }
  reveal(() => applySide(next), from);
}
/** Swap the look behind a circle that opens from the pressed control (instant with reduced motion). */
export function reveal(apply, from) {
  const r = from?.getBoundingClientRect?.();
  if (!r || calm()) return apply();
  const x = r.left + r.width / 2, y = r.top + r.height / 2, R = Math.ceil(Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y)));
  if (document.startViewTransition && !document.hidden) {
    const d = document.documentElement;
    d.style.setProperty('--vt-x', `${x}px`); d.style.setProperty('--vt-y', `${y}px`); d.style.setProperty('--vt-r', `${R}px`);
    d.classList.add('vt-theme');
    transition(apply).then((vt) => vt?.finished).catch(() => {}).finally(() => d.classList.remove('vt-theme'));
    return;
  }
  const iris = document.createElement('div');
  iris.className = 'side-iris'; iris.setAttribute('aria-hidden', 'true');
  iris.style.cssText = `left:${x - R}px;top:${y - R}px;width:${R * 2}px;height:${R * 2}px`;
  document.body.append(iris);
  iris.animate([{ transform: 'scale(0.02)' }, { transform: 'scale(1)' }], { duration: 130, easing: 'cubic-bezier(.2,.8,.2,1)', fill: 'forwards' }).finished
    .then(() => { apply(); return iris.animate([{ opacity: 1 }, { opacity: 0 }], { duration: 110, easing: 'ease-out', fill: 'forwards' }).finished; })
    .catch(() => apply()).finally(() => iris.remove());
  // never leave the overlay on screen (throttled/background tabs can stall the animation)
  setTimeout(() => { if (iris.isConnected) { apply(); iris.remove(); } }, 700);
}

let toastT;
export function toast(msg, kind = '') {
  if (kind === 'error') msg = trMsg(msg); // errors may come as text from the server or the PC app
  const el = $('#toast');
  el.className = `toast rt-tech ${kind}`;
  el.innerHTML = `<i class="rt-mark"></i><span>${esc(msg)}</span>`;
  el.hidden = false;
  clearTimeout(toastT);
  toastT = setTimeout(() => { el.classList.add('leaving'); toastT = setTimeout(() => (el.hidden = true), 180); }, kind === 'error' ? Math.min(8000, 2800 + String(msg).length * 30) : 2800); // errors: time to read them
}

export async function api(path, opts = {}) {
  const r = await fetch(path, {
    ...opts,
    headers: { ...(opts.body ? { 'Content-Type': 'application/json' } : {}), ...(S.token ? { Authorization: 'Bearer ' + S.token } : {}), ...opts.headers },
  });
  if (r.status === 401 && S.token && !path.startsWith('/api/auth')) { emit('logout'); throw new Error(trMsg('sessão expirada')); }
  if (!r.ok) throw new Error(trMsg((await r.json().catch(() => ({}))).error || r.statusText));
  return r.status === 204 ? null : r.json();
}
export const post = (path, body, method = 'POST') => api(path, { method, body: JSON.stringify(body ?? {}) });

// ---------------------------------------------------------------- modal & context menu
export function modal(html, { onMount, wide } = {}) {
  const wrap = document.createElement('div');
  wrap.className = 'modal-wrap';
  wrap.innerHTML = `<div class="modal${wide ? ' wide' : ''}" role="dialog" aria-modal="true">${html}</div>`;
  const close = () => { wrap.classList.add('closing'); setTimeout(() => wrap.remove(), 160); document.removeEventListener('keydown', onKey); };
  const onKey = (e) => { if (e.key === 'Escape') close(); };
  wrap.addEventListener('click', (e) => { if (e.target === wrap || e.target.closest('[data-close]')) close(); });
  document.addEventListener('keydown', onKey);
  document.body.append(wrap);
  onMount?.(wrap.firstElementChild, close);
  wrap.querySelector('input, button:not([data-close])')?.focus();
  return close;
}

export function menu(anchor, items) {
  document.querySelectorAll('.ctx').forEach((x) => x.remove());
  const m = document.createElement('div');
  m.className = 'ctx';
  m.setAttribute('role', 'menu');
  m.innerHTML = items.filter(Boolean).map((it, i) => it === '-' ? '<hr>' :
    `<button role="menuitem" data-i="${i}" ${it.disabled ? 'disabled' : ''}>${it.icon ?? ''}<span>${esc(it.label)}</span>${it.hint ? `<small class="rt-tech">${esc(it.hint)}</small>` : ''}</button>`).join('');
  document.body.append(m);
  const r = anchor.getBoundingClientRect();
  const w = m.offsetWidth, h = m.offsetHeight;
  const left = Math.max(8, Math.min(innerWidth - w - 8, r.right - w)), up = r.bottom + h + 8 > innerHeight;
  m.style.left = `${left}px`;
  m.style.top = `${up ? Math.max(8, r.top - h - 6) : r.bottom + 6}px`;
  m.style.transformOrigin = `${Math.round(Math.min(w, Math.max(0, r.left + r.width / 2 - left)))}px ${up ? '100%' : '0'}`;
  const close = () => {
    document.removeEventListener('pointerdown', outside, true);
    if (calm()) return m.remove();
    m.classList.add('leaving'); setTimeout(() => m.remove(), 120);
  };
  const outside = (e) => { if (!m.contains(e.target)) close(); };
  setTimeout(() => document.addEventListener('pointerdown', outside, true));
  m.addEventListener('click', (e) => {
    const b = e.target.closest('[data-i]');
    if (!b) return;
    close();
    items.filter(Boolean)[+b.dataset.i]?.action?.();
  });
  m.querySelector('button')?.focus();
}

export const ICON = {
  heart: '<svg viewBox="0 0 24 24"><path d="M12 20s-7-4.4-7-10a4 4 0 0 1 7-2.6A4 4 0 0 1 19 10c0 5.6-7 10-7 10z"/></svg>',
  plus: '<svg viewBox="0 0 24 24"><path d="M12 5v14M5 12h14"/></svg>',
  rank: '<svg viewBox="0 0 24 24"><path d="M6 10l6-5 6 5M6 15l6-5 6 5M6 20l6-5 6 5"/></svg>',
  queue: '<svg viewBox="0 0 24 24"><path d="M4 6h12M4 12h12M4 18h8M18 15v6l4-3z"/></svg>',
  radio: '<svg viewBox="0 0 24 24"><path d="M4.9 19.1a10 10 0 0 1 0-14.2M19.1 4.9a10 10 0 0 1 0 14.2M7.8 16.2a6 6 0 0 1 0-8.4M16.2 7.8a6 6 0 0 1 0 8.4"/><circle cx="12" cy="12" r="1.5"/></svg>',
  album: '<svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="8"/><circle cx="12" cy="12" r="2"/></svg>',
  wrench: '<svg viewBox="0 0 24 24"><path d="M14.7 6.3a4 4 0 0 0-5.4 5.4L4 17v3h3l5.3-5.3a4 4 0 0 0 5.4-5.4l-2.5 2.5-2.4-.6-.6-2.4z"/></svg>',
  trash: '<svg viewBox="0 0 24 24"><path d="M5 7h14M10 7V5h4v2M7 7l1 13h8l1-13"/></svg>',
  download: '<svg viewBox="0 0 24 24"><path d="M12 4v11M7 10l5 5 5-5M5 20h14"/></svg>',
  cloud: '<svg viewBox="0 0 24 24"><path d="M7 18a4 4 0 0 1-.6-8 6 6 0 0 1 11.4 1.5A3.5 3.5 0 0 1 17.5 18z"/><path d="M12 11v6M9.5 14.5 12 17l2.5-2.5"/></svg>',
  more: '<svg viewBox="0 0 24 24"><circle cx="5" cy="12" r="1.3" class="fill"/><circle cx="12" cy="12" r="1.3" class="fill"/><circle cx="19" cy="12" r="1.3" class="fill"/></svg>',
};

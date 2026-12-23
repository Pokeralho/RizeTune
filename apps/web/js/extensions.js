// Extensions host: visualizers and panels that run isolated in <iframe sandbox="allow-scripts"> (opaque origin, strict CSP).
// They get the current song, playback state, lyrics line, live audio and theme colours over postMessage, and may send
// a few player commands if they declared "player.control" and the user allowed it at install. docs/EXTENSIONS.md.
import { lang, tr, trc, trMsg } from './i18n.js';
import { $, $$, calm, coverUrl, emit, esc, menu, modal, on, toast } from './core.js';
import * as player from './player.js';
import {
  API_VERSION, CSP, MAX_FILE_BYTES, TYPE_LABEL, buildSrcdoc, checkCommand, describeAccess, hasPermission, installPlan,
  luminance, parseManifest, rateLimiter, sanitizeIncoming, toHex,
} from './ext-core.js';

const BUILTIN = ['rinkaku', 'kakugan', 'espectro', 'osciloscopio'];
// the built-ins' names are Portuguese in their manifests; an installed extension keeps the name its author gave it
const BUILTIN_NAME = { espectro: tr('Espectro'), osciloscopio: tr('Osciloscópio') };
const nameOf = (e) => (e.builtin && BUILTIN_NAME[e.manifest.id]) || e.manifest.name;
const ICON = {
  visualizer: '<svg viewBox="0 0 24 24"><path d="M4 14v4M8 9v9M12 5v13M16 10v8M20 13v5"/></svg>',
  panel: '<svg viewBox="0 0 24 24"><rect x="4" y="4" width="16" height="16"/><path d="M14 4v16"/></svg>',
  cover: '<svg viewBox="0 0 24 24"><rect x="4" y="4" width="16" height="16"/><circle cx="12" cy="12" r="3"/></svg>',
};

// stylesheet of the extension UI (kept out of app.css)
document.head.append(Object.assign(document.createElement('link'), { rel: 'stylesheet', href: '/extensions/host.css' }));

// ---------------------------------------------------------------- storage (per device)
// Installed extensions: IndexedDB "rizetune-ext". On/off switches and the chosen visualizer: localStorage "rt_ext".
let dbP = null;
const db = () => (dbP ??= new Promise((res, rej) => {
  const r = indexedDB.open('rizetune-ext', 1);
  r.onupgradeneeded = () => r.result.createObjectStore('ext', { keyPath: 'id' });
  r.onsuccess = () => res(r.result); r.onerror = () => rej(r.error);
}));
const tx = async (mode, fn) => { const t = (await db()).transaction('ext', mode); const r = fn(t.objectStore('ext')); return new Promise((res, rej) => { t.oncomplete = () => res(r?.result); t.onerror = () => rej(t.error); }); };
const prefs = (() => { try { return { off: [], viz: '', ...JSON.parse(localStorage.getItem('rt_ext') || '{}') }; } catch { return { off: [], viz: '' }; } })();
const savePrefs = () => { try { localStorage.setItem('rt_ext', JSON.stringify(prefs)); } catch { /* private mode */ } };

/** id → { manifest, html, builtin, granted, enabled } */
const exts = new Map();
let loaded = null;
export const ready = () => (loaded ??= (async () => {
  const builtins = await Promise.all(BUILTIN.map((n) => fetch(`/extensions/${n}.html`).then((r) => (r.ok ? r.text() : '')).catch(() => '')));
  builtins.forEach((html, i) => {
    const p = parseManifest(html);
    if (!p.ok) return console.warn('built-in extension', BUILTIN[i], p.errors);
    exts.set(p.manifest.id, { manifest: p.manifest, html, builtin: true, granted: [] });
  });
  const installed = await tx('readonly', (s) => s.getAll()).catch(() => []);
  for (const r of installed || []) {
    const p = parseManifest(r.html); // re-validated on every start: storage is not trusted either
    if (p.ok && !exts.has(p.manifest.id)) exts.set(p.manifest.id, { manifest: p.manifest, html: r.html, builtin: false, granted: (r.granted || []).filter((x) => p.manifest.permissions.includes(x)) });
  }
  for (const e of exts.values()) e.enabled = !prefs.off.includes(e.manifest.id);
})());
const list = (type) => [...exts.values()].filter((e) => !type || e.manifest.type === type);

// ---------------------------------------------------------------- diagnostics (read-only, for tests and support)
export const diag = [];
const note = (id, event, detail = '') => { diag.push({ id, event, detail, at: Date.now() }); if (diag.length > 60) diag.shift(); };
window.RM_EXT = { get diag() { return diag.map((d) => ({ ...d })); }, get frames() { return [...frames].map((f) => ({ id: f.ext.manifest.id, kind: f.kind, ready: f.ready, visible: f.visible })); } };

// ---------------------------------------------------------------- frames
const frames = new Set();
function mount(ext, parent, kind) {
  const iframe = document.createElement('iframe');
  iframe.setAttribute('sandbox', 'allow-scripts'); // no allow-same-origin: opaque origin, no storage, no app access
  iframe.setAttribute('csp', CSP);                 // the same policy again, where the browser supports embedded CSP
  iframe.setAttribute('referrerpolicy', 'no-referrer');
  iframe.setAttribute('allow', '');
  iframe.className = 'ext-frame';
  iframe.title = tr`Extensão: ${nameOf(ext)}`;
  const f = { ext, iframe, kind, ready: false, visible: true, loads: 0, msgs: rateLimiter(400, 1000), cmds: rateLimiter(4, 1000), logs: rateLimiter(10, 1000) };
  iframe.addEventListener('load', () => {
    // the first load is our srcdoc; any other means the extension navigated its frame away: stop it right there
    if (++f.loads > 1) return kill(f, tr('navegou para outro endereço'));
    post(f, { type: 'hello', api: API_VERSION, kind, theme: themeOf(parent), reducedMotion: calm(), lang });
  });
  iframe.srcdoc = buildSrcdoc(ext.html);
  frames.add(f);
  parent.append(iframe);
  note(ext.manifest.id, 'mount', kind);
  tickState();
  return f;
}
function unmount(f) {
  if (!f) return;
  frames.delete(f);
  f.iframe.remove();
  note(f.ext.manifest.id, 'unmount', f.kind);
  tickState();
}
function kill(f, why) {
  unmount(f);
  const id = f.ext.manifest.id;
  note(id, 'killed', why);
  setEnabled(id, false);
  toast(tr`Extensão “${nameOf(f.ext)}” desligada: ${why}`, 'error');
}
const post = (f, msg, transfer) => { try { f.iframe.contentWindow?.postMessage(msg, '*', transfer); } catch { /* frame gone */ } };
const broadcast = (make) => { if (!frames.size) return; const m = make(); frames.forEach((f) => f.ready && post(f, m)); };

addEventListener('message', (e) => {
  let f = null;
  for (const x of frames) if (x.iframe.contentWindow === e.source) { f = x; break; }
  if (!f) return; // not from one of our extension frames
  if (!f.msgs.take(performance.now())) return;
  const m = sanitizeIncoming(e.data);
  if (!m) return;
  const id = f.ext.manifest.id;
  if (m.type === 'ready') {
    if (f.ready) return;
    f.ready = true;
    post(f, trackMsg()); post(f, stateMsg()); post(f, lyricMsg());
    sendCover(f);
    kick();
  } else if (m.type === 'resize') {
    if (f.kind === 'panel') f.iframe.style.height = `${m.height}px`;
  } else if (m.type === 'log') {
    if (f.logs.take(performance.now())) console.info(`[extensão ${id}]`, m.text);
  } else if (m.type === 'command') {
    const v = checkCommand(f.ext, m, f.cmds, performance.now());
    if (!v.ok) { note(id, 'denied', `${m.command ?? '?'}: ${v.reason}`); post(f, { type: 'denied', command: m.command, reason: v.reason }); return; }
    note(id, 'command', m.command);
    ({ play: player.play, pause: player.pause, toggle: player.toggle, next: player.next, prev: player.prev, seek: () => player.seekMs(m.positionMs) })[m.command]();
  }
});

// ---------------------------------------------------------------- what extensions see
function trackMsg() {
  const t = player.current();
  return { type: 'track', track: t ? { title: String(t.title ?? ''), artist: String(t.artist?.name ?? ''), album: String(t.album?.title ?? ''), durationMs: Math.round(player.durSec() * 1000) || t.durationMs || 0, cover: covers.get(t.album?.coverHash) || null } : null };
}
const stateMsg = () => ({ type: 'state', state: { playing: player.isPlaying(), positionMs: player.positionMs(), durationMs: Math.round(player.durSec() * 1000), volume: player.vol.muted ? 0 : +player.vol.level.toFixed(3), visible: !document.hidden } });
const lyricMsg = () => ({ type: 'lyric', text: player.lyricLine() });

// covers go out as small JPEG data URLs, never as app URLs (those carry the session)
const covers = new Map();
function coverData(hash) {
  if (!hash) return Promise.resolve(null);
  if (covers.has(hash)) return Promise.resolve(covers.get(hash));
  return new Promise((res) => {
    const img = new Image();
    img.onload = () => {
      try {
        const c = document.createElement('canvas'); c.width = c.height = 256;
        const s = Math.min(img.naturalWidth, img.naturalHeight);
        c.getContext('2d').drawImage(img, (img.naturalWidth - s) / 2, (img.naturalHeight - s) / 2, s, s, 0, 0, 256, 256);
        const url = c.toDataURL('image/jpeg', 0.86);
        if (covers.size > 12) covers.delete(covers.keys().next().value);
        covers.set(hash, url); res(url);
      } catch { res(null); }
    };
    img.onerror = () => res(null);
    img.src = coverUrl(hash, 512);
  });
}
function sendCover(f) {
  const hash = player.current()?.album?.coverHash;
  if (!hash || covers.has(hash)) return;
  coverData(hash).then((url) => { if (url && player.current()?.album?.coverHash === hash) (f ? post(f, trackMsg()) : broadcast(trackMsg)); });
}
let lastTrack = null;
const onTrack = () => {
  const t = player.current();
  if (t === lastTrack) return;
  lastTrack = t;
  broadcast(trackMsg); broadcast(lyricMsg); broadcast(stateMsg); sendCover();
};
on('queue', onTrack);
on('track', () => { lastTrack = null; onTrack(); });
for (const ev of ['state', 'seek', 'volume']) on(ev, () => { broadcast(stateMsg); kick(); });
on('lyric', () => broadcast(lyricMsg));

// theme: the token colours of the element hosting the frame, as plain #rrggbb
const reduced = matchMedia('(prefers-reduced-motion: reduce)');
let probe;
function hexOf(css, fallback) {
  probe ??= document.createElement('canvas').getContext('2d', { willReadFrequently: true });
  probe.canvas.width = probe.canvas.height = 1;
  probe.clearRect(0, 0, 1, 1); probe.fillStyle = fallback; probe.fillStyle = css || fallback; probe.fillRect(0, 0, 1, 1);
  const [r, g, b] = probe.getImageData(0, 0, 1, 1).data;
  return toHex(`rgb(${r},${g},${b})`);
}
function themeOf(el) {
  const cs = getComputedStyle(el), v = (n, d) => hexOf(cs.getPropertyValue(n).trim(), d);
  const bg = v('--page', '#0b0a0a');
  return { bg, surface: v('--sheet', '#131111'), surface2: v('--sheet-2', '#1c1919'), fg: v('--ink', '#ece4d8'), muted: v('--ink-2', '#a69e93'), faint: v('--ink-3', '#8a8279'),
    accent: v('--kakugan', '#e0142f'), accentInk: v('--kakugan-ink', '#f03a4c'), accentDeep: v('--kakugan-deep', '#5c0915'), onAccent: v('--on-kakugan', '#ece4d8'),
    mood: [v('--dyn-1', '#5c0915'), v('--dyn-2', '#1c1919')], dark: luminance(bg) < 0.4 };
}
let themeT = 0;
const themeChanged = () => {
  cancelAnimationFrame(themeT);
  themeT = requestAnimationFrame(() => frames.forEach((f) => {
    if (!f.ready) return;
    const th = themeOf(f.iframe.parentElement || document.documentElement), key = JSON.stringify(th) + calm();
    if (key === f.themeKey) return;
    f.themeKey = key; post(f, { type: 'theme', theme: th, reducedMotion: calm() });
  }));
};
new MutationObserver(themeChanged).observe(document.documentElement, { attributes: true, attributeFilter: ['data-side', 'data-theme', 'data-accent', 'data-motion', 'class', 'style'] });
on('side', themeChanged);
reduced.addEventListener?.('change', themeChanged);

// ---------------------------------------------------------------- live audio: ~60 fps while playing and someone is looking
let raf = 0, lastFrame = 0, stateTimer = 0;
const wantsAudio = () => player.isPlaying() && !document.hidden && [...frames].some((f) => f.ready && f.visible);
function kick() { if (!raf && wantsAudio()) raf = requestAnimationFrame(pump); }
function pump(now) {
  raf = 0;
  if (!wantsAudio()) return;
  raf = requestAnimationFrame(pump);
  if (now - lastFrame < 15) return; // 60 fps cap on fast screens
  lastFrame = now;
  const an = player.getAnalyser();
  if (!an) return;
  const freq = new Uint8Array(an.frequencyBinCount), wave = new Uint8Array(an.fftSize);
  an.getByteFrequencyData(freq); an.getByteTimeDomainData(wave);
  const sampleRate = an.context.sampleRate, beat = player.rhythm()?.snapshot(), targets = [...frames].filter((f) => f.ready && f.visible);
  targets.forEach((f, i) => {
    const last = i === targets.length - 1, fr = last ? freq : freq.slice(), wv = last ? wave : wave.slice();
    post(f, { type: 'audio', freq: fr, wave: wv, sampleRate, rhythm: beat }, [fr.buffer, wv.buffer]); // transferred, not copied
  });
}
// position heartbeat (1 s) while something is mounted and playing; extensions interpolate in between
function tickState() {
  clearInterval(stateTimer); stateTimer = 0;
  if (frames.size) stateTimer = setInterval(() => { if (player.isPlaying() && !document.hidden) broadcast(stateMsg); }, 1000);
  kick();
}
document.addEventListener('visibilitychange', () => { broadcast(stateMsg); kick(); });

// ---------------------------------------------------------------- on / off
function setEnabled(id, on_) {
  const e = exts.get(id); if (!e) return;
  e.enabled = on_;
  prefs.off = prefs.off.filter((x) => x !== id); if (!on_) prefs.off.push(id);
  savePrefs();
  if (!on_) {
    for (const f of [...frames]) if (f.ext.manifest.id === id) unmount(f);
    if (panel?.id === id) closePanel();
  }
  syncViz(); emit('extensions');
}

// ---------------------------------------------------------------- Now Playing: visualizer instead of the cover art
let stage = null, vizFrame = null;
function setupStage() {
  const np = $('#np'), cover = np && $('.np-cinema .cover-lg', np);
  if (!cover) return;
  const slot = document.createElement('div'); slot.className = 'ext-viz';
  const pick = document.createElement('button');
  pick.className = 'ext-pick rt-tech'; pick.type = 'button';
  pick.setAttribute('aria-haspopup', 'menu');
  pick.addEventListener('click', (e) => { e.stopPropagation(); openPicker(pick); });
  pick.addEventListener('dblclick', (e) => e.stopPropagation());
  cover.append(slot, pick);
  stage = { np, cover, slot, pick, cinema: cover.closest('.np-cinema') };
  const mo = new MutationObserver(syncViz);
  mo.observe(np, { attributes: true, attributeFilter: ['class'] });
  mo.observe(stage.cinema, { attributes: true, attributeFilter: ['hidden'] });
  document.addEventListener('visibilitychange', syncViz);
  syncViz();
}
function syncViz() {
  if (!stage) return;
  const e = prefs.viz && exts.get(prefs.viz), on_ = !!(e?.enabled && e.manifest.type === 'visualizer');
  stage.cover.classList.toggle('ext-on', on_);
  stage.pick.innerHTML = `${on_ ? ICON.visualizer : ICON.cover}<span>${esc(on_ ? nameOf(e) : trc('imagem', 'Capa'))}</span>`;
  stage.pick.setAttribute('aria-label', tr`Visual: ${on_ ? nameOf(e) : tr('capa do álbum')}. Trocar`);
  const np = stage.np, shown = np.classList.contains('open') && !stage.cinema.hidden && !np.classList.contains('mode-milkdrop') && !np.classList.contains('mode-lyrics');
  if (on_ && shown) {
    if (vizFrame?.ext !== e) { unmount(vizFrame); vizFrame = mount(e, stage.slot, 'visualizer'); }
    const vis = !document.hidden;
    if (vizFrame.visible !== vis) { vizFrame.visible = vis; post(vizFrame, stateMsg()); kick(); }
  } else if (vizFrame) { unmount(vizFrame); vizFrame = null; }
}
function chooseViz(id) { prefs.viz = id; savePrefs(); syncViz(); }
async function openPicker(anchor) {
  await ready();
  const vis = list('visualizer').filter((e) => e.enabled), panels = list('panel').filter((e) => e.enabled), cur = prefs.viz && exts.get(prefs.viz)?.enabled ? prefs.viz : '';
  menu(anchor, [
    { label: tr('Capa do álbum'), icon: ICON.cover, hint: cur ? '' : tr('Atual'), action: () => chooseViz('') },
    ...vis.map((e) => ({ label: nameOf(e), icon: ICON.visualizer, hint: cur === e.manifest.id ? tr('Atual') : '', action: () => chooseViz(e.manifest.id) })),
    panels.length ? '-' : null,
    ...panels.map((e) => ({ label: nameOf(e), icon: ICON.panel, hint: tr('Painel'), action: () => openPanel(e.manifest.id) })),
    '-',
    { label: tr('Gerenciar extensões'), icon: '<svg viewBox="0 0 24 24"><path d="M5 7h14M5 12h14M5 17h9"/></svg>', action: () => { $('[data-act="close-np"]')?.click(); location.hash = '#/settings'; setTimeout(() => $('[data-ext-settings]')?.scrollIntoView({ block: 'start' }), 400); } },
  ]);
}

// ---------------------------------------------------------------- panels: a drawer at the right edge
let panel = null;
export async function openPanel(id) {
  await ready();
  const e = exts.get(id);
  if (!e?.enabled || e.manifest.type !== 'panel') return;
  closePanel();
  const el = document.createElement('aside');
  el.className = 'ext-drawer';
  el.setAttribute('aria-label', tr`Extensão ${nameOf(e)}`);
  el.innerHTML = `<header class="ext-drawer-h"><span class="meta"><span class="rt-tech dim">${tr`Extensão · ${esc(e.manifest.author)}`}</span><b>${esc(nameOf(e))}</b></span>
    <button class="ctl" data-ext-close aria-label="${tr('Fechar painel')}"><svg viewBox="0 0 24 24"><path d="M6 6l12 12M18 6 6 18"/></svg></button></header><div class="ext-drawer-body"></div>`;
  document.body.append(el);
  const f = mount(e, $('.ext-drawer-body', el), 'panel');
  const onKey = (k) => { if (k.key === 'Escape' && !document.querySelector('.modal-wrap')) closePanel(); };
  document.addEventListener('keydown', onKey);
  panel = { id, el, f, onKey };
  $('[data-ext-close]', el).addEventListener('click', closePanel);
  $('[data-ext-close]', el).focus();
}
export function closePanel() {
  if (!panel) return;
  unmount(panel.f); panel.el.remove(); document.removeEventListener('keydown', panel.onKey);
  panel = null;
}

// ---------------------------------------------------------------- install / remove
async function install(file) {
  if (!file) return;
  if (file.size > MAX_FILE_BYTES) return toast(tr('Arquivo grande demais (máximo 2 MB)'), 'error');
  await ready();
  const html = await file.text();
  const p = parseManifest(html);
  if (!p.ok) {
    return modal(`<p class="modal-kicker rt-tech">${tr('Instalar extensão')}</p><h2>${tr('Não deu para instalar')}</h2>
      <p class="dim">${tr`${esc(file.name)} não é uma extensão válida:`}</p><ul class="ext-errs">${p.errors.map((x) => `<li>${esc(trMsg(x))}</li>`).join('')}</ul>
      <div class="actions"><button class="btn-primary" data-close>Ok</button></div>`);
  }
  const m = p.manifest, old = exts.get(m.id), plan = installPlan(m, old && !old.builtin ? old.manifest : null, BUILTIN.map((n) => exts.get(n)?.manifest.id ?? n));
  if (plan === 'builtin' || old?.builtin) return toast(tr`“${m.id}” é o nome de uma extensão que já vem no app`, 'error');
  const acc = describeAccess(m);
  const verb = { new: tr('Instalar'), update: tr('Atualizar'), same: tr('Reinstalar'), downgrade: tr('Voltar versão') }[plan];
  modal(`<p class="modal-kicker rt-tech">${plan === 'new' ? tr('Instalar extensão') : tr`Já instalada: v${esc(old.manifest.version)}`}</p>
    <h2>${esc(m.name)}</h2>
    <p class="dim">${tr`${trMsg(TYPE_LABEL[m.type])} · por ${esc(m.author)} · v${esc(m.version)}`}</p>
    ${m.description ? `<p>${esc(m.description)}</p>` : ''}
    <div class="ext-access">
      <p class="rt-tech">${tr('Pode')}</p><ul>${acc.can.slice(0, 1).map((x) => `<li>${esc(trMsg(x))}</li>`).join('')}</ul>
      ${m.permissions.map((perm) => `<label class="check"><input type="checkbox" data-grant="${esc(perm)}" checked> <span>${esc(trMsg(acc.can[1 + m.permissions.indexOf(perm)]))}</span></label>`).join('')}
      <p class="rt-tech">${tr('Não pode')}</p><ul class="no">${acc.cannot.map((x) => `<li>${esc(trMsg(x))}</li>`).join('')}</ul>
    </div>
    ${plan === 'downgrade' ? `<p class="hot small">${tr('Esta versão é mais antiga que a instalada.')}</p>` : ''}
    <p class="dim small">${tr('Instale só extensões de quem você confia. Ela fica só neste aparelho.')}</p>
    <div class="actions"><button class="btn-ghost" data-close>${tr('Cancelar')}</button><button class="btn-primary" data-ext-confirm>${verb}</button></div>`, {
    onMount: (el, close) => $('[data-ext-confirm]', el).addEventListener('click', async () => {
      const granted = $$('[data-grant]', el).filter((c) => c.checked).map((c) => c.dataset.grant).filter((x) => m.permissions.includes(x));
      try { await tx('readwrite', (s) => s.put({ id: m.id, html, granted, installedAt: Date.now() })); } catch (err) { return toast(tr`Não deu para salvar: ${err.message}`, 'error'); }
      for (const f of [...frames]) if (f.ext.manifest.id === m.id) unmount(f);
      if (panel?.id === m.id) closePanel();
      exts.set(m.id, { manifest: m, html, builtin: false, granted, enabled: true });
      prefs.off = prefs.off.filter((x) => x !== m.id); savePrefs();
      close(); syncViz(); emit('extensions');
      toast(m.type === 'visualizer' ? tr`${m.name} instalada. Escolha no Now Playing, sobre a capa` : tr`${m.name} instalada`);
    }),
  });
}
function remove(id) {
  const e = exts.get(id); if (!e || e.builtin) return;
  modal(`<p class="modal-kicker rt-tech">${tr('Remover extensão')}</p><h2>${esc(e.manifest.name)}</h2><p class="dim">${tr('Ela sai deste aparelho. Dá para instalar de novo a partir do arquivo.')}</p>
    <div class="actions"><button class="btn-ghost" data-close>${tr('Cancelar')}</button><button class="btn-primary" data-ext-rm>${tr('Remover')}</button></div>`, {
    onMount: (el, close) => $('[data-ext-rm]', el).addEventListener('click', async () => {
      for (const f of [...frames]) if (f.ext.manifest.id === id) unmount(f);
      if (panel?.id === id) closePanel();
      await tx('readwrite', (s) => s.delete(id)).catch(() => {});
      exts.delete(id);
      prefs.off = prefs.off.filter((x) => x !== id); if (prefs.viz === id) prefs.viz = ''; savePrefs();
      close(); syncViz(); emit('extensions'); toast(tr`${e.manifest.name} removida`);
    }),
  });
}

// ---------------------------------------------------------------- Ajustes → Extensões
function access(e) {
  if (hasPermission(e, 'player.control')) return tr('Lê a música e o som · pode controlar o player');
  if (e.manifest.permissions.includes('player.control')) return tr('Lê a música e o som · controle do player não permitido');
  return tr('Só lê a música, a letra e o som');
}
const row = (e) => {
  const m = e.manifest;
  return `<div class="ext-row${e.enabled ? '' : ' off'}" data-ext-id="${esc(m.id)}">
    <span class="ext-ic" aria-hidden="true">${ICON[m.type]}</span>
    <span class="meta"><span class="t1">${esc(nameOf(e))}${e.builtin ? ` <i class="ext-tag rt-tech">${tr('No app')}</i>` : ''}</span>
      <span class="t2">${tr`${trMsg(TYPE_LABEL[m.type])} · por ${esc(m.author)} · v${esc(m.version)}`}</span>
      <span class="t3">${esc(access(e))}</span></span>
    <span class="ext-acts">
      ${m.type === 'panel' && e.enabled ? `<button class="btn-ghost" data-ext-open>${tr('Abrir')}</button>` : ''}
      ${e.builtin ? '' : `<button class="ctl" data-ext-remove aria-label="${tr`Remover ${esc(m.name)}`}" title="${tr('Remover')}"><svg viewBox="0 0 24 24"><path d="M5 7h14M10 7V5h4v2M7 7l1 13h8l1-13"/></svg></button>`}
      <label class="switch" title="${e.enabled ? tr('Ligada') : tr('Desligada')}"><input type="checkbox" data-ext-toggle ${e.enabled ? 'checked' : ''} aria-label="${esc(nameOf(e))}"><span></span></label>
    </span></div>`;
};
export async function mountSettings(el) {
  if (!el) return;
  await ready();
  const paint = () => {
    if (!el.isConnected) return off();
    const all = list(), added = all.filter((e) => !e.builtin).length;
    el.innerHTML = `<section class="panel-card ext-card"><h3>${tr('Extensões')}</h3>
      <p class="dim small">${tr('Visualizadores e painéis rodam isolados: veem a música, a letra e o som, mas não abrem seus arquivos, não usam a internet e não leem os dados do app.')}</p>
      <div class="ext-list">${all.map(row).join('')}</div>
      <div class="actions"><label class="btn-ghost rt-tech file-btn">${tr('Instalar extensão')}<input type="file" accept=".html,.htm,text/html" data-ext-install hidden></label>
      <span class="dim small">${tr('Arquivo .html')} · ${added === 1 ? tr('1 instalada') : tr`${added} instaladas`}</span></div></section>`;
  };
  const off = on('extensions', paint);
  paint();
  el.addEventListener('change', (ev) => {
    const t = ev.target;
    if (t.matches('[data-ext-install]')) { install(t.files[0]); t.value = ''; }
    else if (t.matches('[data-ext-toggle]')) setEnabled(t.closest('[data-ext-id]').dataset.extId, t.checked);
  });
  el.addEventListener('click', (ev) => {
    const id = ev.target.closest('[data-ext-id]')?.dataset.extId;
    if (ev.target.closest('[data-ext-open]')) openPanel(id);
    else if (ev.target.closest('[data-ext-remove]')) remove(id);
  });
}

ready().then(setupStage);

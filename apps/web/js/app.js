// Boot + shell wiring.
import { lang, tr, trMsg } from './i18n.js';
import { $, $$, LOCAL, S, api, coverAttrs, coverClass, emit, esc, fmt, modal, on, paintSide, setSide, side, SIDES, skin, toast } from './core.js';
import {
  lyricsShown,  EQ_FREQS, EQ_PRESETS, P, applyDsp, audio, bindSeek, current, cycleShuffle, drawWaveforms, dsp, jumpTo, lyricBoxEvents,
  next, nextPreset, prev, removeFromQueue, resizeVisualizer, setVolume, startVisualizer, stopVisualizer, toggle, toggleMute, vol,
} from './player.js';
import { L, connect, disconnect } from './live.js';
import { loadProfile } from './extras.js';
import { startKagune, stopKagune } from './kagune.js';
import { startVerse, stopVerse } from './verse.js';
import { rhythm, current as curTrack, lyricMs, audio as audioEl, repaintMini, seekMs, durSec, sleep, setSleep } from './player.js';
import { coverUrl } from './core.js';
import { initChatBadge } from './social.js';
import { gradePicker, refreshGrades } from './grades.js';
import { offerSkins } from './skins.js';
import { flipTone, langSeg } from './look.js';
import { resumeLast } from './resume.js';
import './extensions.js'; // sandboxed visualizers and panels (docs/EXTENSIONS.md)
import './discord.js'; // Discord Rich Presence, PC app only (docs/DISCORD.md)
import { abMenu } from './abloop.js'; // A-B loop: button menu, typed times, markers on the seek bars
import { addToPlaylists, canImport, createPlaylistModal, openImport, refreshLikes, refreshPlaylists, route, toggleLike, trackMenu } from './views.js';

// ---------------------------------------------------------------- auth
function logout() {
  if (LOCAL) return;
  S.token = null; localStorage.removeItem('rm_token');
  audio.pause(); audio.removeAttribute('src'); audio._track = null;
  disconnect();
  boot();
}
on('logout', logout);
paintSide();
// the Local edition's 6th tab is Rize Recap (a listening report) instead of the Anteiku café
if (LOCAL) {
  $$('[data-station-ico]').forEach((k) => (k.innerHTML = '<path d="M5 20v-8M10 20V5M15 20v-6M20 20V9"/>'));
  $$('[data-station-label]').forEach((k) => (k.textContent = 'Recap'));
}
// the accent swatches (Ciano, Magenta…) were replaced by the Ghoul / Humano sides: drop the stored accent
try { localStorage.setItem('rm_accent', ''); } catch { /* private mode */ }
$('#logout').onclick = logout;
if (LOCAL) $('#logout').style.display = 'none'; // no account in the local edition
$('.login-card')?.insertAdjacentHTML('afterbegin', langSeg());
$('#loginForm').addEventListener('submit', async (e) => {
  e.preventDefault();
  $('#loginErr').textContent = '';
  try {
    const r = await api('/api/auth/login', { method: 'POST', body: JSON.stringify({ username: $('#u').value.trim(), password: $('#p').value }) });
    S.token = r.token; localStorage.setItem('rm_token', S.token);
    $('#p').value = '';
    boot();
  } catch (err) { $('#loginErr').textContent = err.message === 'invalid credentials' ? tr('Usuário ou senha incorretos') : trMsg(err.message); }
});

async function boot() {
  $('#login').hidden = !!S.token;
  $('#app').hidden = !S.token;
  if (!S.token) return;
  try { S.user = await api('/api/me'); } catch { return; }
  $('#userTag').textContent = LOCAL ? tr('Ajustes · suas músicas') : tr`${S.user.username} · ajustes`;
  await Promise.all([refreshLikes(), refreshPlaylists(), loadProfile(), refreshGrades(), resumeLast()]);
  connect();
  if (!LOCAL) initChatBadge();
  if (location.hash === '#/mini') enterMini(); else { route(); offerSkins(); }
}

// ---------------------------------------------------------------- sidebar playlists
on('playlists', () => {
  // the Índice (目次): playlists as a table of contents — Nº, name, dotted leader, track count
  $('#sidePlaylists').innerHTML = S.playlists.map((p, i) => `<a href="#/playlist/${p.id}" class="side-item"><span class="no">${String(i + 1).padStart(2, '0')}</span><span class="nm">${esc(p.name)}${p.collaborative ? ` <i class="collab rt-tech" title="${tr('Colaborativa')}">C</i>` : ''}</span><i class="lead" aria-hidden="true"></i><span class="ct">${p.trackCount ?? ''}</span></a>`).join('')
    || `<p class="side-empty">${tr('Nenhuma playlist')}</p>`;
  if (canImport()) $('#sidePlaylists').insertAdjacentHTML('afterbegin', `<button type="button" class="side-item side-import" data-act="import-playlist"><span class="no">⇣</span><span class="nm">${tr('Importar playlist')}</span></button>`);
});

// ---------------------------------------------------------------- queue panel
function renderQueue() {
  const upcoming = P.order.slice(P.pos, P.pos + 80).map((i, k) => ({ t: P.list[i], pos: P.pos + k }));
  $('#queueMeta').textContent = P.list.length ? tr`${P.order.length - P.pos} na fila` : '';
  $('#queueList').innerHTML = upcoming.length ? upcoming.map(({ t, pos }, k) => `
    <li class="row compact${k === 0 ? ' current' : ''}" data-qpos="${pos}">
      <span class="idx">${String(k).padStart(2, '0')}</span>
      <span class="cover cover-sm${coverClass(t.album.coverHash)}" ${coverAttrs(t.album.coverHash, 128)}></span>
      <span class="meta"><div class="t1">${esc(t.title)}</div><div class="t2">${t.suggested ? `<span class="sugg-badge" title="${tr('Sugestão do Smart Shuffle')}">${tr('Sugestão')}</span> ` : ''}${esc(t.artist.name)}</div></span>
      ${t.suggested && k ? `<button class="ctl tiny" data-qkeep="${pos}" aria-label="${tr`Guardar ${esc(t.title)} numa playlist`}" title="${tr('Guardar numa playlist')}"><svg viewBox="0 0 24 24"><path d="M12 5v14M5 12h14"/></svg></button>` : ''}
      ${k ? `<button class="ctl tiny" data-qremove="${pos}" aria-label="${tr('Remover da fila')}"><svg viewBox="0 0 24 24"><path d="M6 6l12 12M18 6 6 18"/></svg></button>` : `<span class="dur">${fmt(t.durationMs)}</span>`}
    </li>`).join('') : `<li class="empty-state small">${tr('Fila vazia. Toque numa faixa para começar.')}</li>`;
}
on('queue', renderQueue);
renderQueue(); // the empty state shows before anything plays
$('#queueList').addEventListener('click', (e) => {
  const rm = e.target.closest('[data-qremove]');
  if (rm) return removeFromQueue(+rm.dataset.qremove);
  const keep = e.target.closest('[data-qkeep]'); // Smart Shuffle suggestion: keep it in a playlist
  if (keep) { const t = P.list[P.order[+keep.dataset.qkeep]]; if (t) addToPlaylists(keep, [t]); return; }
  const li = e.target.closest('[data-qpos]');
  if (li && +li.dataset.qpos !== P.pos) jumpTo(+li.dataset.qpos);
});
// the side panel shows the queue or the synced lyrics; the dock has one button for each
const narrowPanel = () => matchMedia('(max-width: 1240px)').matches || ['sintonia', 'capa'].includes(skin()); // there the panel opens on demand at any width
const panelShown = () => (narrowPanel() ? $('.shell').classList.contains('panel-open') : !$('.shell').classList.contains('no-panel'));
function setPanelTab(tab) {
  $$('[data-ptab]').forEach((x) => x.setAttribute('aria-selected', x.dataset.ptab === tab));
  $$('[data-ppane]').forEach((p) => (p.hidden = p.dataset.ppane !== tab));
  $('[data-panel-title]').textContent = tab === 'lyrics' ? tr('Letras') : tr('Próximas');
  $('#queueMeta').hidden = tab === 'lyrics';
  try { localStorage.setItem('rt_ptab', tab); } catch { /* private mode */ }
  paintPanelButtons();
}
function paintPanelButtons() {
  const tab = $('[data-ptab][aria-selected="true"]')?.dataset.ptab, shown = panelShown();
  $$('[data-act="queue"]').forEach((b) => b.setAttribute('aria-pressed', shown && tab === 'queue'));
  $$('[data-act="side-lyrics"]').forEach((b) => b.setAttribute('aria-pressed', shown && tab === 'lyrics'));
}
// open the panel on `tab`; pressing the button of the tab already showing closes it
function togglePanel(tab) {
  const cls = narrowPanel() ? 'panel-open' : 'no-panel';
  const cur = $('[data-ptab][aria-selected="true"]')?.dataset.ptab;
  if (panelShown() && cur === tab) $('.shell').classList.toggle(cls);
  else { setPanelTab(tab); if (!panelShown()) $('.shell').classList.toggle(cls); }
  paintPanelButtons();
}
$$('[data-ptab]').forEach((b) => b.addEventListener('click', () => setPanelTab(b.dataset.ptab)));
try { if (localStorage.getItem('rt_ptab') === 'lyrics') setPanelTab('lyrics'); else paintPanelButtons(); } catch { paintPanelButtons(); }
matchMedia('(max-width: 1240px)').addEventListener('change', paintPanelButtons);
on('side', paintPanelButtons);

// ---------------------------------------------------------------- shuffle UI (3 states)
on('shuffle', (mode) => {
  $$('.ctl.shuffle').forEach((b) => {
    b.classList.toggle('real', mode === 'real'); b.classList.toggle('smart', mode === 'smart');
    b.title = mode === 'real' ? tr('Aleatório ligado. Toque para Smart Shuffle') : mode === 'smart' ? tr('Smart Shuffle ligado: do seu gosto, com sugestões. Toque para desligar') : tr('Em ordem. Toque para tocar aleatório');
    b.setAttribute('aria-label', b.title); b.setAttribute('aria-pressed', String(mode !== 'off'));
  });
  $$('[data-shuffle-label]').forEach((l) => { l.textContent = mode === 'real' ? tr('Aleatório') : mode === 'smart' ? 'Smart Shuffle' : tr('Em ordem'); l.dataset.mode = mode; });
});
emit('shuffle', P.shuffle);

// ---------------------------------------------------------------- ON AIR (Jam) indicator
on('jam', (j) => {
  const pill = $('#onairPill'), side = $('#onairSide');
  document.body.classList.toggle('in-jam', !!j);
  for (const el of [pill, ...$$('[data-onair]')]) {
    el.hidden = !j;
    if (j) el.innerHTML = `<i class="rt-mark"></i> ${tr`No ar · ${(j.online ?? []).length} ouvindo`} <span data-drift>±${Math.abs(L.drift)}ms</span>`;
  }
  side.hidden = !j;
  if (j) side.innerHTML = `<a href="#/station" class="rt-tech"><i class="rt-mark"></i> ${tr`No ar · Jam ${j.code}`}</a>`;
});

// ---------------------------------------------------------------- Now Playing
const np = $('#np');
np.inert = true;
let npMode = 'cinema';
const VISUAL = ['milkdrop', 'kagune', 'verse'];
function runViz(mode) {
  if (mode === 'milkdrop') startVisualizer($('#milkdrop')); else stopVisualizer();
  if (mode === 'kagune') startKagune($('#kagune'), rhythm, songInfo); else stopKagune();
  if (mode === 'verse') startVerse($('#verse'), rhythm, songInfo); else stopVerse();
}
/** The page behind the player, out of reach of the keyboard and screen readers while it is open (the queue panel opens over it). */
const behind = (off) => $$('#view, .spine, .index, .dock, .tabbar').forEach((e) => (e.inert = off));
function openNP() {
  if (!current()) return;
  const byKey = np.inert && document.activeElement?.matches(':focus-visible');
  np.classList.add('open'); np.inert = false; behind(true); if (byKey) $('[data-act="close-np"]', np).focus();
  setTimeout(drawWaveforms, 50); if (VISUAL.includes(npMode)) runViz(npMode);
}
function closeNP() {
  const byKey = np.contains(document.activeElement) && document.activeElement.matches(':focus-visible');
  np.classList.remove('open', 'ui-on'); np.inert = true; behind(false); runViz(null); if (byKey) $('#dockNow').focus();
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
}
const songInfo = () => { const t = curTrack(); return { title: t?.title, artist: t?.artist?.name, cover: t?.album?.coverHash ? coverUrl(t.album.coverHash, 512) : null,
  pos: lyricMs(), dur: Math.round(durSec() * 1000), playing: !audioEl.paused, lyrics: lyricsShown() }; };
// visual modes are immersive: only the visual; controls fade in on mouse move / tap and hide again
let uiTimer = 0;
function pokeUI() { np.classList.add('ui-on'); clearTimeout(uiTimer); uiTimer = setTimeout(() => np.classList.remove('ui-on'), 3200); }
np.addEventListener('pointermove', (e) => { if (e.pointerType === 'mouse' && np.classList.contains('mode-milkdrop')) pokeUI(); });
np.addEventListener('focusin', (e) => { if (np.classList.contains('mode-milkdrop') && e.target.matches(':focus-visible')) pokeUI(); }); // the keyboard finds them too
$$('#milkdrop, #kagune, #verse').forEach((c) => c.addEventListener('click', () => { if (np.classList.contains('ui-on')) np.classList.remove('ui-on'); else pokeUI(); }));
$('#dockNow').addEventListener('click', openNP);
$$('.np-modes [data-mode]').forEach((b) => b.addEventListener('click', () => {
  npMode = b.dataset.mode;
  $$('.np-modes [data-mode]').forEach((x) => x.setAttribute('aria-selected', x === b));
  $$('[data-pane]', np).forEach((p) => (p.hidden = p.dataset.pane !== npMode));
  const visual = VISUAL.includes(npMode);
  np.classList.toggle('mode-milkdrop', visual);
  np.classList.toggle('mode-verse', npMode === 'verse');
  if (visual) { pokeUI(); if (!document.fullscreenElement) np.requestFullscreen?.().catch(() => {}); }
  else if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  np.classList.toggle('mode-lyrics', npMode === 'lyrics');
  runViz(npMode);
}));
$('#milkdrop').addEventListener('dblclick', () => nextPreset());
/** Straight into the visualizer (the last one used): dock button, double-click on the cover, or the V key. */
function openViz() {
  if (!current()) return;
  let last = 'kagune'; try { last = localStorage.getItem('rm_viz') || 'kagune'; } catch {}
  if (!VISUAL.includes(last)) { last = 'kagune'; try { localStorage.setItem('rm_viz', last); } catch {} } // migrates the retired 'jojo'
  openNP(); $(`.np-modes [data-mode="${last}"]`)?.click();
}
$$('.np-modes [data-mode]').forEach((b) => b.addEventListener('click', () => { if (VISUAL.includes(b.dataset.mode)) try { localStorage.setItem('rm_viz', b.dataset.mode); } catch {} }));
// the verse over MilkDrop and Kagune (Verso is made of it)
const vizLyric = () => np.classList.contains('viz-lyric-on');
function setVizLyric(on) {
  np.classList.toggle('viz-lyric-on', on);
  $('[data-act="viz-lyric"]').setAttribute('aria-pressed', on);
  try { localStorage.setItem('rt_viz_lyric', on ? '1' : '0'); } catch {}
}
setVizLyric((() => { try { return localStorage.getItem('rt_viz_lyric') !== '0'; } catch { return true; } })());
$('.np-cinema').addEventListener('dblclick', openViz);
document.addEventListener('keydown', (e) => {
  if (e.repeat || e.target.closest?.('input, textarea, select, [contenteditable]') || e.ctrlKey || e.metaKey || e.altKey || e.key.toLowerCase() !== 'v') return;
  if (np.classList.contains('open') && np.classList.contains('mode-milkdrop')) $('.np-modes [data-mode="cinema"]').click(); else openViz();
});
on('preset', (k) => toast(`MilkDrop • ${k.slice(0, 48)}`));
addEventListener('resize', () => resizeVisualizer($('#milkdrop')));
$$('[data-lyrics]').forEach(lyricBoxEvents);
$$('[data-seek]').forEach(bindSeek);

// ---------------------------------------------------------------- volume (dock slider: drag, click, wheel, arrows; M mutes)
function paintVol() {
  const v = vol.muted ? 0 : vol.level;
  $$('[data-vol]').forEach((w) => {
    w.dataset.level = v === 0 ? 'mute' : v < 0.34 ? 'low' : v < 0.67 ? 'mid' : 'high';
    const t = w.querySelector('.vol-track');
    t.style.setProperty('--v', v.toFixed(3)); t.setAttribute('aria-valuenow', Math.round(v * 100));
    t.querySelector('.vol-tip').textContent = Math.round(v * 100);
    w.querySelector('.vol-btn').setAttribute('aria-label', v === 0 ? tr('Ativar som') : tr('Silenciar'));
  });
}
on('volume', paintVol); paintVol();
$$('[data-vol] .vol-track').forEach((t) => {
  const at = (e) => { const r = t.getBoundingClientRect(); return Math.max(0, Math.min(1, (e.clientX - r.left) / r.width)); };
  t.addEventListener('pointerdown', (e) => { if (e.button) return; t.setPointerCapture(e.pointerId); t.classList.add('dragging'); setVolume(at(e)); });
  t.addEventListener('pointermove', (e) => { if (t.classList.contains('dragging')) setVolume(at(e)); });
  const end = () => t.classList.remove('dragging');
  t.addEventListener('pointerup', end); t.addEventListener('pointercancel', end);
  let wt;
  t.closest('[data-vol]').addEventListener('wheel', (e) => {
    e.preventDefault(); setVolume(vol.level + (e.deltaY < 0 ? 0.05 : -0.05));
    t.classList.add('wheeling'); clearTimeout(wt); wt = setTimeout(() => t.classList.remove('wheeling'), 700);
  }, { passive: false });
  t.addEventListener('keydown', (e) => {
    const d = { ArrowRight: 0.05, ArrowUp: 0.05, ArrowLeft: -0.05, ArrowDown: -0.05, PageUp: 0.2, PageDown: -0.2, Home: -1, End: 1 }[e.key];
    if (!d) return; e.preventDefault(); setVolume(vol.level + d);
  });
});
document.addEventListener('keydown', (e) => {
  if (e.repeat || e.target.closest?.('input, textarea, select, [contenteditable]') || e.ctrlKey || e.metaKey || e.altKey || e.key.toLowerCase() !== 'm') return;
  toggleMute();
});

// swipe-down to close (follows the finger, then springs)
let swipe = null;
np.addEventListener('touchstart', (e) => { if (e.target.closest('[data-seek], [data-lyrics]')) return; swipe = { y: e.touches[0].clientY, dy: 0 }; np.style.transition = 'none'; }, { passive: true });
np.addEventListener('touchmove', (e) => { if (!swipe) return; swipe.dy = Math.max(0, e.touches[0].clientY - swipe.y); np.style.transform = `translateY(${swipe.dy}px)`; }, { passive: true });
np.addEventListener('touchend', () => { if (!swipe) return; np.style.transition = ''; np.style.transform = ''; if (swipe.dy > 120) closeNP(); swipe = null; });

// ---------------------------------------------------------------- EQ / DSP panel
function eqModal() {
  const snap = (v, at = 0, r = 0.4) => (Math.abs(v - at) < r ? at : v); // "magnetic detent" at 0 dB / 1.0×
  modal(`<div class="eq-head"><div><p class="modal-kicker rt-tech">${tr('Mesa de som · EQ 10 bandas')}</p><h2>DSP</h2></div>
      <label class="switch"><input type="checkbox" id="eqOn" ${dsp.enabled ? 'checked' : ''}><span></span></label></div>
    <div class="chips" id="eqPresets">${Object.keys(EQ_PRESETS).map((k) => `<button class="chip" data-preset="${k}">${k}</button>`).join('')}</div>
    <div class="eq-bands">${EQ_FREQS.map((f, i) => `<label class="band"><output class="rt-tech" id="bo${i}">${dsp.bands[i] > 0 ? '+' : ''}${dsp.bands[i].toFixed(1)}</output>
      <input type="range" min="-12" max="12" step="0.5" value="${dsp.bands[i]}" data-band="${i}" orient="vertical" aria-label="${f} Hz">
      <span class="rt-tech dim">${f >= 1000 ? f / 1000 + 'k' : f}</span></label>`).join('')}</div>
    <div class="eq-row"><span class="rt-tech">${tr('Volume de entrada')}</span><input type="range" min="-12" max="6" step="0.5" value="${dsp.preamp}" id="eqPre"><output class="rt-tech" id="eqPreO">${dsp.preamp.toFixed(1)} dB</output></div>
    <div class="eq-row"><span class="rt-tech">${tr('Velocidade')}</span><input type="range" min="0.5" max="2" step="0.01" value="${dsp.rate}" id="eqRate"><output class="rt-tech" id="eqRateO">${dsp.rate.toFixed(2)}×</output></div>
    <div class="eq-row"><span class="rt-tech">Crossfade</span><input type="range" min="0" max="12" step="1" value="${dsp.crossfade || 0}" id="eqXf"><output class="rt-tech" id="eqXfO">${dsp.crossfade ? dsp.crossfade + ' s' : tr('Sem pausa')}</output></div>
    <div class="eq-row eq-sleep"><span class="rt-tech">${tr('Desligar em')}</span><div class="chips" id="eqSleep">${[['Off', 0], ['15 min', 15], ['30 min', 30], ['45 min', 45], ['1 h', 60], ['1h30', 90], [tr('Fim da faixa'), 'track']].map(([l, v]) => `<button class="chip" data-sleep="${v}">${l}</button>`).join('')}</div><output class="rt-tech" id="eqSleepO"></output></div>
    <label class="check"><input type="checkbox" id="eqPitch" ${dsp.keepPitch ? 'checked' : ''}> <span>${tr('Manter tom ao mudar o tempo')}</span></label>
    <label class="check"><input type="checkbox" id="eqRg" ${dsp.replayGain ? 'checked' : ''}> <span>${tr('ReplayGain (normalização EBU R128)')} <small class="dim">${current()?.replayGain?.trackDb != null ? tr`• faixa ${current().replayGain.trackDb} dB` : ''}</small></span></label>
    <div class="actions"><button class="btn-primary" data-close>${tr('Fechar')}</button></div>`, {
    wide: true,
    onMount: (el) => {
      el.addEventListener('input', (e) => {
        const t = e.target;
        if (t.dataset.band) { const i = +t.dataset.band; dsp.bands[i] = snap(+t.value); t.value = dsp.bands[i]; $(`#bo${i}`, el).textContent = `${dsp.bands[i] > 0 ? '+' : ''}${dsp.bands[i].toFixed(1)}`; }
        if (t.id === 'eqPre') { dsp.preamp = snap(+t.value); t.value = dsp.preamp; $('#eqPreO', el).textContent = `${dsp.preamp.toFixed(1)} dB`; }
        if (t.id === 'eqRate') { dsp.rate = snap(+t.value, 1, 0.03); t.value = dsp.rate; $('#eqRateO', el).textContent = `${dsp.rate.toFixed(2)}×`; }
        if (t.id === 'eqXf') { dsp.crossfade = +t.value; $('#eqXfO', el).textContent = dsp.crossfade ? dsp.crossfade + ' s' : tr('Sem pausa'); }
        if (t.id === 'eqOn') dsp.enabled = t.checked;
        if (t.id === 'eqPitch') dsp.keepPitch = t.checked;
        if (t.id === 'eqRg') dsp.replayGain = t.checked;
        applyDsp();
      });
      const paintSleep = () => {
        const left = sleep.at ? Math.max(0, Math.ceil((sleep.at - Date.now()) / 60_000)) : 0;
        const cur = sleep.endOfTrack ? 'track' : '';
        $$('#eqSleep [data-sleep]', el).forEach((b) => b.setAttribute('aria-pressed', b.dataset.sleep === cur || (!cur && !sleep.at && b.dataset.sleep === '0')));
        $('#eqSleepO', el).textContent = sleep.endOfTrack ? tr('Fim da faixa') : sleep.at ? `${left} min` : tr('Desligado');
      };
      paintSleep();
      const sleepTick = setInterval(() => (el.isConnected ? paintSleep() : clearInterval(sleepTick)), 15_000);
      $('#eqSleep', el).addEventListener('click', (e) => {
        const b = e.target.closest('[data-sleep]'); if (!b) return;
        const v = b.dataset.sleep; setSleep(v === 'track' ? 'track' : +v); paintSleep();
        toast(v === '0' ? tr('Timer desligado') : v === 'track' ? tr('Para no fim desta faixa') : tr`A música para em ${b.textContent}`);
      });
      $('#eqPresets', el).addEventListener('click', (e) => {
        const b = e.target.closest('[data-preset]'); if (!b) return;
        dsp.bands = [...EQ_PRESETS[b.dataset.preset]]; dsp.enabled = true; applyDsp();
        $$('[data-band]', el).forEach((s, i) => { s.value = dsp.bands[i]; $(`#bo${i}`, el).textContent = `${dsp.bands[i] > 0 ? '+' : ''}${dsp.bands[i].toFixed(1)}`; });
        $('#eqOn', el).checked = true;
      });
    },
  });
}
on('dsp', () => $$('[data-act="eq"]').forEach((b) => b.classList.toggle('dsp-on', dsp.enabled && dsp.bands.some((x) => x !== 0))));
emit('dsp');

// ---------------------------------------------------------------- Mini player (Document PiP / Tauri / floating)
const mini = $('#mini');
let pip = null;
async function tauriWin() {
  const T = window.__TAURI__;
  if (!T?.window) return null;
  return { w: T.window.getCurrentWindow(), dpi: T.dpi ?? T.window };
}
let savedSize = null;
async function enterMini() {
  const tw = await tauriWin();
  if (tw) { // Desktop app: shrink the real window into an always-on-top frameless mini player
    const { w } = tw;
    savedSize = await w.innerSize();
    document.body.classList.add('mini-mode'); mini.hidden = false;
    await w.setDecorations(false); await w.setAlwaysOnTop(true);
    await w.setSize(new (window.__TAURI__.dpi.LogicalSize)(MINI_W, MINI_H));
    repaintMini(); applyOverlay();
    return;
  }
  if ('documentPictureInPicture' in window) {
    try {
      pip = await documentPictureInPicture.requestWindow({ width: MINI_W, height: MINI_H });
      for (const s of document.styleSheets) {
        try { const st = document.createElement('style'); st.textContent = [...s.cssRules].map((r) => r.cssText).join('\n'); pip.document.head.append(st); }
        catch { const l = document.createElement('link'); l.rel = 'stylesheet'; l.href = s.href; pip.document.head.append(l); }
      }
      pip.document.body.className = 'pip-body ' + document.body.className;
      mini.hidden = false;
      pip.document.body.append(mini);
      window.__pipDoc = pip.document;
      pip.document.addEventListener('click', shellClick); repaintMini();
      new MutationObserver(() => (pip.document.body.className = 'pip-body ' + document.body.className)).observe(document.body, { attributes: true, attributeFilter: ['class'] });
      pip.addEventListener('pagehide', () => { mini.hidden = true; document.body.append(mini); window.__pipDoc = null; pip = null; });
      return;
    } catch { /* fall through */ }
  }
  mini.hidden = false; mini.classList.add('floating'); repaintMini();
}
async function exitMini() {
  const tw = await tauriWin();
  if (tw && document.body.classList.contains('mini-mode')) {
    const { w } = tw;
    document.body.classList.remove('mini-mode', 'mp-overlay'); mini.hidden = true; setOpacity(1);
    await w.setAlwaysOnTop(false); await w.setDecorations(true);
    if (savedSize) await w.setSize(savedSize);
    if (location.hash === '#/mini') location.hash = '#/home';
    return;
  }
  if (pip) { pip.close(); return; }
  mini.hidden = true; mini.classList.remove('floating');
}
// drag the frameless Tauri mini window (anywhere except controls)
mini.addEventListener('mousedown', (e) => { if (!e.target.closest('button, input, [data-mp-seek], [data-mp-pop]') && document.body.classList.contains('mini-mode')) window.__TAURI__?.window.getCurrentWindow().startDragging(); });

// Mini player v2 tools: lyric ⇄ wave view, seek bar, overlay (desktop: translucent window that turns solid under the mouse)
const MINI_W = 400, MINI_H = 172;
const pref = (k, d) => { try { return localStorage.getItem(k) ?? d; } catch { return d; } };
const savePref = (k, v) => { try { localStorage.setItem(k, v); } catch {} };
mini.dataset.view = pref('rm_mini_view', 'lyrics');
let overlay = pref('rm_mini_overlay', '0') === '1', alpha = +pref('rm_mini_alpha', '70');
const invoke = window.__TAURI__?.core?.invoke;
invoke?.('set_lang', { lang }).catch(() => {}); // the tray, the window titles and the update notice (an older PC app has no such command)
let opWarned = false;
function setOpacity(a) { if (invoke) invoke('set_opacity', { alpha: a }).catch(() => { if (a < 1 && !opWarned) { opWarned = true; toast(tr('Overlay precisa do app de PC 1.2 ou mais novo: baixe em /downloads')); } }); }
function applyOverlay() {
  const on = overlay && document.body.classList.contains('mini-mode');
  document.body.classList.toggle('mp-overlay', on);
  mini.querySelector('[data-mp="overlay"]')?.classList.toggle('on', overlay);
  setOpacity(on ? alpha / 100 : 1);
}
function bindMini(doc) {
  const m = doc.getElementById('mini');
  if (!m?.querySelector('[data-mp-alpha]')) return; // old cached page: never block boot
  m.addEventListener('click', (e) => {
    const b = e.target.closest('[data-mp]'); if (!b) return;
    const pop = m.querySelector('[data-mp-pop]');
    if (b.dataset.mp === 'view') { m.dataset.view = m.dataset.view === 'lyrics' ? 'wave' : 'lyrics'; savePref('rm_mini_view', m.dataset.view); }
    if (b.dataset.mp === 'overlay') {
      if (!invoke) { toast(tr('Overlay transparente: só no app de PC')); return; }
      if (!overlay) { overlay = true; savePref('rm_mini_overlay', '1'); applyOverlay(); pop.hidden = false; }
      else pop.hidden = !pop.hidden;
    }
    if (b.dataset.mp === 'overlay-off') { overlay = false; savePref('rm_mini_overlay', '0'); pop.hidden = true; applyOverlay(); }
  });
  const a = m.querySelector('[data-mp-alpha]'), ao = m.querySelector('[data-mp-alpha-o]');
  a.value = alpha; ao.textContent = alpha + '%';
  a.addEventListener('input', () => { alpha = +a.value; ao.textContent = alpha + '%'; savePref('rm_mini_alpha', alpha); setOpacity(alpha / 100); });
  // the chosen opacity is applied live while dragging and stays put (no "solid on hover" — that hid the effect)
  m.addEventListener('mouseleave', () => { m.querySelector('[data-mp-pop]').hidden = true; });
  const bar = m.querySelector('[data-mp-seek]');
  const at = (e) => { const r = bar.getBoundingClientRect(); return Math.max(0, Math.min(1, (e.clientX - r.left) / r.width)); };
  bar.addEventListener('pointerdown', (e) => { const t = curTrack(); if (t) seekMs(at(e) * t.durationMs); });
}
bindMini(document);

// ---------------------------------------------------------------- shell actions
function shellClick(e) {
  const b = e.target.closest('[data-act]');
  if (!b) return;
  const t = current();
  ({
    toggle, next, prev,
    shuffle: cycleShuffle,
    queue: () => togglePanel('queue'),
    'side-lyrics': () => togglePanel('lyrics'),
    'viz-lyric': () => setVizLyric(!vizLyric()),
    'close-panel': () => closeSheet(),
    fullscreen: openNP, 'close-np': closeNP, viz: openViz,
    like: () => t && toggleLike(t),
    grade: () => t && gradePicker(b, t),
    ab: () => abMenu(b),
    eq: eqModal, mute: toggleMute,
    mini: enterMini, 'mini-close': exitMini,
    'new-playlist': () => createPlaylistModal(),
    'import-playlist': () => openImport(),
    'add-playlist': () => t && addToPlaylists(b, [t]),
    side: () => (skin() === 'capa' ? flipTone(b) : setSide(SIDES[(SIDES.indexOf(side()) + 1) % SIDES.length], b)),
  })[b.dataset.act]?.();
}
document.addEventListener('click', shellClick);
// Esc (and the back gesture's route change on phones) closes the topmost sheet: the queue first, then the player
const closeSheet = () => { $('.shell').classList.remove('panel-open'); paintPanelButtons(); };
document.addEventListener('keydown', (e) => {
  if (e.key !== 'Escape' || document.querySelector('.modal-wrap')) return;
  if (narrowPanel() && $('.shell').classList.contains('panel-open')) closeSheet(); else if (np.classList.contains('open')) closeNP();
});
// the open panel hides the page (phones, narrow windows): going to a page shows it, even the one that was already there
const pageHidden = () => matchMedia('(max-width: 860px)').matches || getComputedStyle($('#view')).visibility === 'hidden';
window.addEventListener('hashchange', () => { if (pageHidden()) closeSheet(); });
document.addEventListener('click', (e) => { if (e.target.closest('.shell a[href^="#/"]') && $('.shell').classList.contains('panel-open') && pageHidden()) closeSheet(); });
$('#dockNow').addEventListener('contextmenu', (e) => { const t = current(); if (t) { e.preventDefault(); trackMenu(e.currentTarget, t, '_'); } });

// PWA shell cache
// (not inside the desktop app's bundled UI: its files ship with the app, and a cached shell could mix old HTML with new JS)
if ('serviceWorker' in navigator && location.hostname === 'tauri.localhost') navigator.serviceWorker.getRegistrations().then((rs) => rs.forEach((r) => r.unregister())).catch(() => {});
else if ('serviceWorker' in navigator && location.protocol !== 'file:') navigator.serviceWorker.register('/sw.js', { updateViaCache: 'none' }).catch(() => {});

boot();

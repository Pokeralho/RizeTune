// Views + router + track interactions (context menu, likes, playlists, discovery/ingestion).
import { lang, tr, trc, trMsg } from './i18n.js';
import { $, $$, ICON, LOCAL, S, api, calm, chapter, transition, countdown, hunt, coverAttrs, coverClass, emit, esc, fmt, isHiRes, menu, modal, nAlbums, nSongs, nTracks, on, post, toast } from './core.js';
import { P, addToQueue, current, localTracks, playContext, playWithRadio, startRadio } from './player.js';
import { L, createJam, joinJam, leaveJam, remote, send, transferTo, getTrack } from './live.js';
import { bindCustomize, customizeCard, renderWeather, weatherSlot } from './extras.js';
import { appearanceCard, bindAppearance } from './look.js';
import { bindDiscord, discordCard } from './discord.js';
import { bindYtDiag, ytDiagCard } from './ytdiag.js';
import { mountLoginNotice } from './ytlogin.js';
import { MAX_GRADE, gradeBadge, gradeCell, gradeInfo, gradePicker } from './grades.js';
import { chatView, peopleView, setupChat, setupPeople } from './social.js';
import { mountSettings as mountExtensions } from './extensions.js';
import { homeData, homeShelves, mountHome } from './discover.js';
import { mountHero } from './skins.js';
import { SHARE_ICON, codeCard, looksLikeCode, shareList, shareTrack } from './share.js';

// ---------------------------------------------------------------- shared renderers
const contexts = new Map();
const bindTracks = (ctx, tracks, source, extra = {}) => contexts.set(ctx, { tracks, source, ...extra });

export const trackRow = (t, i, ctx, opts = {}) => `
  <div class="row${current()?.id === t.id ? ' current' : ''}" data-ctx="${ctx}" data-i="${i}" data-id="${t.id}">
    <span class="idx"><small>${tr('Nº')}</small>${String(opts.trackNo ? (t.trackNo ?? i + 1) : i + 1).padStart(3, '0')}</span>
    <span class="cover cover-sm${coverClass(t.album.coverHash)}" ${coverAttrs(t.album.coverHash, 128)}></span>
    <span class="meta"><div class="t1">${esc(t.title)}</div><div class="t2">${esc(t.artist.name)} · ${esc(t.album.title)}${opts.addedBy && t.addedBy ? ` <span class="added-by"><i class="rt-mark"></i> ${esc(t.addedBy)}</span>` : ''}${opts.from ? ` <span class="added-by"><i class="rt-mark"></i> ${esc(t.from)}</span>` : ''}</div></span>
    <span class="badge-col">${gradeCell(t)}${t.local ? '<span class="tech-badge rt-tech">Local</span>' : t.audio?.lossless ? `<span class="tech-badge lossless rt-tech">${isHiRes(t.audio) ? 'Hi-Res' : 'Lossless'}</span>` : ''}</span>
    <button class="ctl like${S.likes.has(t.id) ? ' on' : ''}" data-like-id="${t.id}" aria-label="${tr('Curtir')}">${ICON.heart}</button>
    <span class="dur">${fmt(t.durationMs)}</span>
    <button class="ctl more" data-more aria-label="${tr('Mais opções')}">${ICON.more}</button>
  </div>`;

const albumCard = (a) => `
  <a class="card" href="#/album/${a.id}">
    <span class="cover cover-md${coverClass(a.coverHash)}" ${coverAttrs(a.coverHash, 512)}></span>
    <span class="cap"><div class="t1">${esc(a.title)}</div><div class="t2">${esc(a.artist.name)}${a.year ? ' · ' + a.year : ''}</div></span>
  </a>`;
const artistCard = (a) => `
  <a class="card" href="#/artist/${a.id}">
    <span class="cover cover-md empty artist-cover"><b aria-hidden="true">${esc((a.name || '?').slice(0, 1).toUpperCase())}</b></span>
    <span class="cap"><div class="t1">${esc(a.name)}</div><div class="t2 rt-tech">${a.albumCount ? nAlbums(a.albumCount) : tr('Artista')}</div></span>
  </a>`;
const mosaic = (covers) => covers.length >= 4
  ? `<span class="cover cover-md mosaic">${covers.slice(0, 4).map((h) => `<i ${coverAttrs(h, 128)}></i>`).join('')}</span>`
  : `<span class="cover cover-md${coverClass(covers[0])}" ${coverAttrs(covers[0], 512)}></span>`;
const playlistCard = (p) => `
  <a class="card" href="#/playlist/${p.id}">
    ${mosaic(p.covers)}
    <span class="cap"><div class="t1">${esc(p.name)}${p.collaborative ? ` <i class="collab rt-tech" title="${tr('Colaborativa')}">C</i>` : ''}</div><div class="t2">${nTracks(p.trackCount)} · ${esc(p.owner.username)}</div></span>
  </a>`;
const SRC_LABEL = { spotify: 'Spotify', youtube: 'link' };
const importCard = (i) => {
  const pct = i.total ? Math.round((i.ready / i.total) * 100) : 0;
  return `<div class="import-card${i.done ? ' done' : ''}" data-import-card="${i.id}">
    <div class="import-head">
      <span class="rt-tech"><i class="rt-mark"></i> ${i.done ? tr`Importada do ${SRC_LABEL[i.source]}` : tr`Importando do ${SRC_LABEL[i.source]}`}</span>
      <span class="rt-tech dim">${tr`${i.ready}/${i.total} prontas`}${i.running ? ` • ${tr`${i.running} baixando`}` : ''}${i.pending - i.running > 0 ? ` • ${tr`${i.pending - i.running} na fila`}` : ''}${i.failed ? ` • <b style="color:var(--danger)">${tr`${i.failed} falharam`}</b>` : ''}</span>
    </div>
    <div class="import-bar"><i style="transform:scaleX(${pct / 100})"></i></div>
    <div class="actions" style="margin-top:10px">
      <button class="btn-ghost rt-tech" data-import-sync="${i.id}">${tr`↻ Sincronizar com ${SRC_LABEL[i.source]}`}</button>
      ${i.failed ? `<button class="btn-ghost rt-tech" data-import-retry="${i.id}">${tr`Tentar de novo (${i.failed})`}</button>` : ''}
      <a class="btn-ghost rt-tech" href="${esc(i.url)}" target="_blank" rel="noopener">${tr('Abrir original ↗')}</a>
    </div>
    ${i.failedItems?.length ? `<details class="import-failed"><summary class="rt-tech dim">${tr('Ver faixas com falha')}</summary>${i.failedItems.map((f) => `<p class="small"><b>${esc(f.title)}</b> — ${esc(f.artist)} <span class="dim">· ${esc(trMsg(f.error || '').slice(0, 90))}</span></p>`).join('')}</details>` : ''}
  </div>`;
};

export function importModal(prefill = '') {
  modal(`<h2>${tr('Importar playlist')}</h2>
    <p class="dim">${tr('Cole o link de uma <b>playlist ou álbum do Spotify</b>, ou de <b>outra playlist pública</b>. As músicas aparecem na hora e já dá para ouvir.')}</p>
    <form id="impForm" class="form">
      <textarea name="url" rows="3" placeholder="https://open.spotify.com/playlist/…  •  https://…" required style="resize:vertical">${esc(prefill)}</textarea>
      <p class="dim small">${tr('Playlist com mais de 100 músicas? No Spotify do PC abra a playlist, aperte <b>Ctrl+A</b> e <b>Ctrl+C</b> e cole aqui — vem a lista inteira.')}</p>
      <input name="name" placeholder="${tr('Nome (opcional — usa o nome original)')}" maxlength="100">
      <label class="check"><input type="checkbox" name="collab"> <span>${tr('Colaborativa')} <small class="dim">${tr('— amigos podem adicionar faixas')}</small></span></label>
      <p class="err" id="impErr"></p>
      <div class="actions"><button type="button" class="btn-ghost" data-close>${tr('Cancelar')}</button><button class="btn-primary" id="impBtn">${tr('Importar')}</button></div>
    </form>`, {
    onMount: (el, close) => $('#impForm', el).addEventListener('submit', async (e) => {
      e.preventDefault();
      const f = new FormData(e.target), btn = $('#impBtn', el);
      btn.disabled = true; btn.textContent = tr('Lendo playlist…'); $('#impErr', el).textContent = '';
      try {
        const r = await post('/api/playlists/import', { url: f.get('url').trim(), name: f.get('name') || undefined, collaborative: f.get('collab') === 'on' });
        close(); await refreshPlaylists();
        toast(r.resolving ? tr`“${r.name}”: lendo ${r.total} faixas — vão aparecendo aos poucos` : [`“${r.name}”: ${nTracks(r.total)}`, tr`${r.existing} já no acervo`, tr`${r.queued} baixando`, r.truncated && tr('o Spotify só liberou 100: cole as faixas (Ctrl+A, Ctrl+C) para trazer todas')].filter(Boolean).join(' • '));
        location.hash = `#/playlist/${r.playlistId}`;
      } catch (err) { $('#impErr', el).textContent = trMsg(err.message); btn.disabled = false; btn.textContent = tr('Importar'); }
    }),
  });
}
const PC = LOCAL && !!window.__TAURI__?.core && location.hostname === 'tauri.localhost';
let ytResults = [];
const VIDEO_LINK = /https?:\/\/(?:(?:www|m|music)\.)?(?:youtube\.com\/(?:watch\?\S*v=|shorts\/)|youtu\.be\/)[A-Za-z0-9_-]{11}/i;
const PLAYLIST_LINK = /^(https?:\/\/(open\.spotify\.com\/(intl-[a-z-]+\/)?(playlist|album)\/|((www|music|m)\.)?youtube\.com\/.*[?&]list=)|spotify:(playlist|album):)/i;

// ---------------------------------------------------------------- your own files: upload to the server, or just play them here
export async function uploadFiles(files) {
  const list = [...files].filter((f) => /\.(mp3|flac|m4a|aac|ogg|oga|opus|wav|aiff?|wv|ape|alac|mp4)$/i.test(f.name));
  if (!list.length) return toast(tr('Nenhum arquivo de áudio suportado'), 'error');
  let ok = 0, dup = 0, fail = 0;
  for (const [i, f] of list.entries()) {
    toast(tr`Enviando ${i + 1}/${list.length} • ${f.name}`);
    const fd = new FormData(); fd.append('file', f, f.name); // one file per request (Cloudflare caps a request at 100 MB)
    try {
      const r = await fetch('/api/upload', { method: 'POST', headers: { Authorization: 'Bearer ' + S.token }, body: fd });
      const j = await r.json();
      const res = j.results?.[0];
      if (!r.ok || res?.error) { fail++; console.warn(f.name, res?.error ?? j.error); } else if (res?.existing) dup++; else ok++;
    } catch { fail++; }
  }
  toast([ok === 1 ? tr('1 enviada') : tr`${ok} enviadas`, dup && (dup === 1 ? tr('1 já estava no acervo') : tr`${dup} já estavam no acervo`), fail && (fail === 1 ? tr('1 falhou') : tr`${fail} falharam`)].filter(Boolean).join(' • '), fail ? 'error' : '');
  if (location.hash === '#/library/mine') route({ keepScroll: true }); else location.hash = '#/library/mine';
}
function pickFiles(upload) {
  const inp = document.createElement('input');
  inp.type = 'file'; inp.multiple = true; inp.accept = 'audio/*,.flac,.opus,.m4a,.ogg,.wav,.aiff';
  inp.onchange = () => {
    if (!inp.files?.length) return;
    if (upload) uploadFiles(inp.files);
    else { const trk = localTracks(inp.files); if (trk.length) { playContext(trk, 0, tr('No computador')); toast(trk.length === 1 ? tr('1 arquivo local — tocando sem enviar') : tr`${trk.length} arquivos locais — tocando sem enviar`); } }
  };
  inp.click();
}
// drag & drop anywhere on the app → upload
addEventListener('dragover', (e) => { if (S.token && e.dataTransfer?.types?.includes('Files')) { e.preventDefault(); document.body.classList.add('dropping'); } });
addEventListener('dragleave', (e) => { if (e.target === document.documentElement || !e.relatedTarget) document.body.classList.remove('dropping'); });
addEventListener('drop', (e) => { document.body.classList.remove('dropping'); if (S.token && e.dataTransfer?.files?.length) { e.preventDefault(); uploadFiles(e.dataTransfer.files); } });

const empty = (msg) => `<div class="empty-state rt-tone"><p>${msg}</p></div>`;
const greeting = () => { const h = new Date().getHours(); return h < 5 ? tr('Boa madrugada') : h < 12 ? tr('Bom dia') : h < 18 ? tr('Boa tarde') : tr('Boa noite'); };

export async function refreshLikes() { S.likes = new Set(await api('/api/likes/ids').catch(() => [])); emit('likes'); }
export async function refreshPlaylists() { S.playlists = await api('/api/playlists').catch(() => []); emit('playlists'); }

export async function toggleLike(t) {
  const liked = S.likes.has(t.id);
  liked ? S.likes.delete(t.id) : S.likes.add(t.id); // optimistic
  emit('likes');
  try { await api(`/api/likes/${t.id}`, { method: liked ? 'DELETE' : 'PUT' }); }
  catch (e) { liked ? S.likes.add(t.id) : S.likes.delete(t.id); emit('likes'); toast(e.message, 'error'); }
}
on('toggle-like', toggleLike);
on('likes', () => $$('[data-like-id]').forEach((b) => b.classList.toggle('on', S.likes.has(+b.dataset.likeId))));

export function createPlaylistModal(trackIds = []) {
  modal(`<h2>${tr('Nova playlist')}</h2>
    <form id="plForm" class="form">
      <input name="name" placeholder="${tr('Nome')}" required maxlength="100">
      <input name="description" placeholder="${tr('Descrição (opcional)')}" maxlength="500">
      <label class="check"><input type="checkbox" name="collab"> <span>${tr('Colaborativa')} <small class="dim">${tr('— amigos podem adicionar faixas')}</small></span></label>
      <div class="actions"><button type="button" class="btn-ghost" data-close>${tr('Cancelar')}</button><button class="btn-primary">${tr('Criar')}</button></div>
    </form>`, {
    onMount: (el, close) => $('#plForm', el).addEventListener('submit', async (e) => {
      e.preventDefault();
      const f = new FormData(e.target);
      const { id } = await post('/api/playlists', { name: f.get('name'), description: f.get('description') || undefined, collaborative: f.get('collab') === 'on', trackIds });
      close(); await refreshPlaylists();
      toast(tr('Playlist criada')); location.hash = `#/playlist/${id}`;
    }),
  });
}

async function addToPlaylist(pl, tracks) {
  try { await post(`/api/playlists/${pl.id}/tracks`, { trackIds: tracks.map((t) => t.id) }); toast(tr`Adicionada a “${pl.name}”`); refreshPlaylists(); }
  catch (e) { toast(e.message, 'error'); }
}

function overrideModal(t) {
  modal(`<h2>${tr('Corrigir faixa')}</h2>
    <p class="dim">${tr`Substitui o áudio de ${`<b>${esc(t.title)}</b>`} para todos (ex.: trocar versão ao vivo/clipe pela versão de estúdio). Cole um link de vídeo, SoundCloud ou Bandcamp.`}</p>
    <form id="ovForm" class="form"><input name="url" type="url" placeholder="https://…" required>
      <div class="actions"><button type="button" class="btn-ghost" data-close>${tr('Cancelar')}</button><button class="btn-primary">${tr('Substituir fonte')}</button></div></form>`, {
    onMount: (el, close) => $('#ovForm', el).addEventListener('submit', async (e) => {
      e.preventDefault();
      try { await post(`/api/tracks/${t.id}/override`, { url: new FormData(e.target).get('url') }); close(); toast(tr('Override na fila do worker')); }
      catch (err) { toast(err.message, 'error'); }
    }),
  });
}

export function addToPlaylists(anchor, tracks) { playlistPicker(anchor, tracks); }
export function trackMenu(anchor, t, ctx) {
  const c = contexts.get(ctx);
  menu(anchor, [
    { label: tr('Tocar a seguir'), icon: ICON.queue, action: () => addToQueue([t], true) },
    { label: tr('Adicionar à fila'), icon: ICON.plus, action: () => addToQueue([t]) },
    { label: S.likes.has(t.id) ? tr('Remover das curtidas') : tr('Curtir'), icon: ICON.heart, action: () => toggleLike(t) },
    { label: tr('Dar nota…'), icon: ICON.rank, action: () => gradePicker(anchor, t) },
    { label: tr('Iniciar Smart Radio'), icon: ICON.radio, action: () => startRadio(t) },
    t.online ? { label: tr('Baixar no PC'), icon: ICON.plus, action: async () => { const o = await onlineMod(); const w = o?.wantOf(t.id); if (!w) return; if (unwait(o, w)) return; toast(tr`Baixando “${w.title}”…`); o.download(w, (err) => toast(err ? tr`Falhou: ${trMsg(err.message ?? err)}` : tr`“${w.title}” salva no PC`, err ? 'error' : ''), (min) => toast(waitText(w, min))); } } : null,
    '-',
    { label: tr('Adicionar à playlist…'), icon: ICON.plus, action: () => playlistPicker(anchor, [t]) },
    { label: tr('Compartilhar'), icon: SHARE_ICON, action: () => shareTrack(t) },
    c?.playlist?.canEdit && t.entryId ? { label: tr('Remover desta playlist'), icon: ICON.trash, action: async () => { await api(`/api/playlists/${c.playlist.id}/tracks/${t.entryId}`, { method: 'DELETE' }); route(); } } : null,
    '-',
    // internet songs and files opened from the computer have no album / artist page (their ids are 0 or not in the library)
    !t.online && t.album?.id ? { label: tr('Ir para o álbum'), icon: ICON.album, action: () => (location.hash = `#/album/${t.album.id}`) } : null,
    !t.online && t.artist?.id ? { label: tr('Ir para o artista'), icon: ICON.album, action: () => (location.hash = `#/artist/${t.artist.id}`) } : null,
    hunt() ? { label: tr('Corrigir faixa (Override)'), icon: ICON.wrench, action: () => overrideModal(t) } : null,
  ]);
}
function playlistPicker(anchor, tracks) {
  const editable = S.playlists.filter((p) => p.mine || p.collaborative);
  menu(anchor, [
    { label: tr('Nova playlist…'), icon: ICON.plus, action: () => createPlaylistModal(tracks.map((t) => t.id)) },
    editable.length ? '-' : null,
    ...editable.map((p) => ({ label: p.name, hint: p.collaborative ? tr('Colab') : '', action: () => addToPlaylist(p, tracks) })),
  ]);
}

// ---------------------------------------------------------------- views
const views = {
  async blend(id) {
    const d = await api(`/api/blends/${+id}`);
    bindTracks('blend', d.mix, `Blend • ${d.with.displayName}`);
    for (const k of ['meetingPoint', 'forYou', 'forThem']) bindTracks(`blend-${k}`, d[k], 'Blend');
    if (d.bridge) bindTracks('blend-bridge', [d.bridge], tr('Blend • Música-ponte'));
    const bars = [[tr('Artistas'), d.breakdown.artists], [tr('Gêneros'), d.breakdown.genres], [tr('Energia'), d.breakdown.energy], [tr('Ritmo'), d.breakdown.tempo]]
      .map(([l, v]) => `<div class="bd-row"><span>${l}</span><span class="dial" aria-hidden="true">${Array.from({ length: 20 }, (_, k) => `<i${k < Math.round(v / 5) ? ' class="on"' : ''}></i>`).join('')}</span><b class="rt-tech">${v}%</b></div>`).join('');
    const sect = (key, title, sub) => d[key].length ? `<div class="section-h"><h2>${esc(title)}</h2><span class="dim small">${esc(sub)}</span></div><div class="tracks">${d[key].slice(0, 8).map((t, i) => trackRow(t, i, `blend-${key}`, { from: true })).join('')}</div>` : '';
    return `<a class="btn-ghost tiny-btn" href="#/station">‹ Anteiku</a>
      <section class="blend-hero">
        <div class="bh-left"><p class="rt-tech dim">${tr`Você + ${esc(d.with.displayName)} · Mistura de hoje`}</p>
          <div class="bh-pct"><b>${d.compatibility}</b><span>%</span></div><p class="dim">${tr('de compatibilidade')}</p></div>
        <div class="bh-right"><p class="vibe">${esc(trMsg(d.vibe.label))}</p><p class="dim small">${esc(trMsg(d.vibe.detail))}</p>
          <div class="actions"><button class="btn-primary magenta" data-play-all="blend">${tr('Tocar a mistura')}</button><button class="btn-ghost" data-blend-save="${d.id}">${tr('Salvar como playlist')}</button></div></div>
      </section>
      <div class="blend-grid">
        <section class="bd-card"><h3>${tr('Onde vocês combinam')}</h3>${bars}</section>
        ${d.bridge ? `<button class="bd-card bridge" data-play-all="blend-bridge"><h3>${tr('A música-ponte')}</h3><p class="dim small">${tr('a que fica bem no meio do som de vocês dois')}</p><div class="bridge-row"><span class="cover cover-sm${coverClass(d.bridge.album.coverHash)}" ${coverAttrs(d.bridge.album.coverHash, 256)}></span><span class="meta"><span class="t1">${esc(d.bridge.title)}</span><span class="t2">${esc(d.bridge.artist.name)}</span></span></div></button>` : ''}
        <section class="bd-card"><h3>${tr('Não param de ouvir')}</h3><p><span class="dim small">${tr('Você')}</span><br><b>${esc(d.topArtists.me || '-')}</b></p><p><span class="dim small">${esc(d.with.displayName)}</span><br><b>${esc(d.topArtists.them || '-')}</b></p></section>
      </div>
      ${d.sharedArtists.length ? `<div class="chips" style="margin-top:18px">${d.sharedArtists.map((a) => `<span class="chip magenta">${esc(a)}</span>`).join('')}</div>` : ''}
      ${sect('meetingPoint', tr('Ponto de encontro'), tr('vocês dois amam'))}
      ${sect('forYou', tr('Pra você'), tr`o que ${d.with.displayName} ouve e você ainda não`)}
      ${sect('forThem', tr`Pra ${d.with.displayName}`, tr('o que você mostraria'))}
      ${d.enoughData ? '' : `<p class="dim" style="margin-top:20px">${tr('Ouçam mais algumas músicas e o Blend fica bem mais certeiro')}</p>`}
      <p style="margin-top:28px"><button class="btn-ghost" data-blend-leave="${d.id}" data-back="1">${tr('Sair do Blend')}</button></p>`;
  },
  people: () => peopleView(),
  chat: (arg) => chatView(arg),
  async home() {
    // personal shelves (js/discover.js): built from your plays, likes and grades only
    const d = await homeData();
    bindTracks('all', d.tracks, tr('Biblioteca'));
    if (LOCAL && !PC && !d.tracks.length) return localWelcome();
    return `<div data-hero></div>
      ${chapter({ title: tr('Início'), kicker: [tr('No ar'), d.tracks.length && nTracks(d.tracks.length), LOCAL && 'local', L.jam && `Jam ${L.jam.code}`].filter(Boolean).join(' · '),
        sub: `${greeting()}, <b>${esc(S.profile?.displayName || S.user.username)}</b>. ${tr('A rádio está na sua frequência.')}` })}
      ${LOCAL ? localBanner() : ''}
      ${PC ? '' : weatherSlot()}
      ${d.tracks.length ? `<div class="actions home-actions">
        ${d.home.firstRun ? '' : `<button class="btn-primary" data-play-all="all" data-mode="smart">${tr('Smart Shuffle na biblioteca')}</button>`}
        ${!canImport() ? '' : `<button class="btn-ghost rt-tech" data-import-playlist>${tr('⇣ Importar playlist')}</button>`}
        <button class="btn-ghost rt-tech" data-radio>Smart Radio</button>
        ${LOCAL ? `<a class="btn-ghost rt-tech" href="#/settings">${tr('＋ Mais músicas')}</a>` : '<a class="btn-ghost rt-tech" href="#/station">● Jam</a>'}
      </div>` : ''}
      ${homeShelves(d, { playlistCard, albumCard, playlists: S.playlists })}
      ${PC && !d.tracks.length ? localWelcome(true) : ''}
      ${PC ? weatherSlot() : ''}`;
  },

  async search() {
    return `${chapter({ title: tr('Buscar'), sub: tr('Sintonize algo: música, artista, álbum ou um link de playlist.') })}
      <label class="search-field"><span class="rt-tech">${tr('Procurar')}</span><input class="search-input" id="q" type="search" placeholder="${tr('Música, artista ou álbum')}" autocomplete="off" value="${esc(sessionStorage.getItem('rm_q') || '')}"></label>
      <div class="actions search-tools"><button class="btn-ghost rt-tech" data-open-code>${tr('Abrir código')}</button></div>
      <div id="results"></div>`;
  },

  async library(sub = 'albums') {
    const tabs = [['albums', tr('Álbuns')], ['playlists', 'Playlists'], ['liked', tr('Curtidas')], ['grades', tr('Notas')], ...(LOCAL ? [] : [['mine', tr('Minhas músicas')]]), ['tracks', tr('Faixas')], ['artists', tr('Artistas')]];
    const chips = tabs.map(([k, l]) => `<a class="chip${k === 'liked' ? ' magenta' : ''}" href="#/library/${k}" aria-pressed="${k === sub}">${l}</a>`).join('');
    let body;
    if (sub === 'mine') {
      const tracks = await api('/api/uploads');
      bindTracks('lib', tracks, tr('Minhas músicas'));
      body = `<div class="actions" style="margin:0 0 14px"><button class="btn-primary" data-upload>${tr('⇪ Enviar músicas para o servidor')}</button>
        <button class="btn-ghost rt-tech" data-local-play>${tr('▶ Tocar arquivos do computador (sem enviar)')}</button>
        ${tracks.length ? `<button class="btn-ghost rt-tech" data-play-all="lib">${tr`▶ Tocar ${tracks.length}`}</button>` : ''}</div>
        <p class="dim small" style="margin:0 0 14px">${tr('Você também pode arrastar arquivos MP3/FLAC/M4A/Opus para esta página. As músicas vão para o seu acervo no servidor (com capa, letras e waveform).')}</p>
        ${tracks.length ? `<div class="tracks">${tracks.map((t, i) => trackRow(t, i, 'lib')).join('')}</div>` : empty(tr('Você ainda não enviou músicas.'))}`;
    } else if (sub === 'tracks' || sub === 'liked') {
      const tracks = await api(sub === 'liked' ? '/api/likes' : LOCAL ? '/api/tracks' : '/api/tracks?limit=1000');
      bindTracks('lib', tracks, sub === 'liked' ? tr('Curtidas') : tr('Biblioteca'));
      body = tracks.length ? `<div class="actions" style="margin:0 0 14px"><button class="btn-primary" data-play-all="lib">${tr('▶ Tocar')}</button><button class="btn-ghost rt-tech" data-play-all="lib" data-mode="real">${tr('Aleatório')}</button><span class="rt-tech dim">${nTracks(tracks.length)}</span></div>
              <div class="tracks">${tracks.map((t, i) => trackRow(t, i, 'lib')).join('')}</div>` : empty(sub === 'liked' ? tr('Nenhuma curtida ainda. Toque no coração de qualquer faixa.') : tr('Sem faixas.'));
    } else if (sub === 'grades') {
      body = await gradesBody();
    } else if (sub === 'artists') body = `<div class="grid">${(await api(LOCAL ? '/api/artists' : '/api/artists?limit=500')).map(artistCard).join('')}</div>`;
    else if (sub === 'playlists') {
      await refreshPlaylists();
      body = `<div class="actions" style="margin:0 0 18px">${!canImport() ? '' : `<button class="btn-primary" data-import-playlist>${PC ? tr('⇣ Importar do Spotify / Deezer / Apple Music / link') : tr('⇣ Importar do Spotify ou de um link')}</button>`}<button class="${LOCAL ? 'btn-primary' : 'btn-ghost rt-tech'}" data-new-playlist>${tr('＋ Nova playlist')}</button></div>
              ${S.playlists.length ? `<div class="grid">${S.playlists.map(playlistCard).join('')}</div>` : empty(tr('Nenhuma playlist ainda.'))}`;
    } else { const al = await api(LOCAL ? '/api/albums' : '/api/albums?limit=5000'); body = al.length ? `<div class="grid">${al.map(albumCard).join('')}</div>` : LOCAL ? localWelcome(true) : empty(tr('Biblioteca vazia.')); }
    return `${chapter({ title: tr('Biblioteca'), sub: tr('Sua rádio, em ordem: álbuns, playlists, curtidas e faixas.') })}
            <div class="chips lib-tabs">${chips}</div>${body}`;
  },

  async album(id) {
    const a = await api(`/api/albums/${id}`);
    bindTracks('album', a.tracks, tr`Álbum • ${a.title}`, { album: a });
    const total = a.tracks.reduce((s, t) => s + (t.durationMs || 0), 0);
    return `<div class="album-hero rt-tone">
        <span class="cover${coverClass(a.coverHash)}" ${coverAttrs(a.coverHash, 512)}></span>
        <div class="ah-body"><p class="kicker rt-tech">${tr('Álbum')}${a.tracks.some((t) => isHiRes(t.audio)) ? ' · Hi-Res' : a.tracks.some((t) => t.audio.lossless) ? ' · Lossless' : ''}${a.tracks[0]?.genre ? ` · ${esc(a.tracks[0].genre)}` : ''}</p>
          <h1>${esc(a.title)}</h1>
          <div class="by"><a href="#/artist/${a.artist.id}">${esc(a.artist.name)}</a>${a.year ? ` · ${a.year}` : ''}<span class="rt-tech dim"> · ${nTracks(a.tracks.length)} · ${Math.max(1, Math.round(total / 60000))} min</span></div>
          <div class="actions"><button class="btn-primary" data-play-all="album">${tr('▶ Tocar')}</button><button class="btn-ghost rt-tech" data-play-all="album" data-mode="real">${tr('Aleatório')}</button><button class="ctl" data-add-all="album" aria-label="${tr('Adicionar todas à playlist')}">${ICON.plus}</button><button class="ctl" data-share="album" aria-label="${tr('Compartilhar')}" title="${tr('Compartilhar')}">${SHARE_ICON}</button></div></div>
      </div>
      <div class="tracks">${a.tracks.map((t, i) => trackRow(t, i, 'album', { trackNo: true })).join('')}</div>`;
  },

  async artist(id) {
    const a = await api(`/api/artists/${id}`);
    return `${chapter({ title: esc(a.name), kicker: `${tr('Artista')} · ${nAlbums(a.albums.length)}` })}
            <div class="section-h"><h2>${tr('Discografia')}</h2></div><div class="grid">${a.albums.map(albumCard).join('')}</div>`;
  },

  async playlist(id) {
    const [p, imp] = await Promise.all([api(`/api/playlists/${id}`), api(`/api/playlists/${id}/import`).catch(() => null)]);
    bindTracks('pl', p.tracks, `Playlist • ${p.name}`, { playlist: p });
    const covers = p.customCover ? p.covers : [...new Set(p.tracks.map((t) => t.album.coverHash).filter(Boolean))];
    const total = p.tracks.reduce((s, t) => s + (t.durationMs || 0), 0);
    const accent = /^#[0-9a-f]{6}$/i.test(p.color || '') ? p.color : '';
    return `<div class="album-hero rt-tone${accent ? ' pl-accent' : ''}"${accent ? ` style="--pl-accent:${accent}"` : ''}>${mosaic(covers)}
        <div class="ah-body"><p class="kicker rt-tech">Playlist${p.collaborative ? ` · <span class="hot">${tr('Colaborativa')}</span>` : ''}</p>
          <h1>${esc(p.name)}</h1>
          <div class="by">${esc(p.owner.username)}${p.description ? ` · ${esc(/^Importada do (YouTube|link)$/.test(p.description) ? tr('Importada por link') : p.description)}` : ''}<span class="rt-tech dim"> · ${nTracks(p.tracks.length)} · ${Math.max(0, Math.round(total / 60000))} min</span></div>
          <div class="actions">${p.tracks.length ? `<button class="btn-primary" data-play-all="pl">${tr('▶ Tocar')}</button><button class="btn-ghost rt-tech" data-play-all="pl" data-mode="real">${tr('Aleatório')}</button><button class="btn-ghost rt-tech" data-play-all="pl" data-mode="smart">Smart</button><button class="ctl" data-share="pl" aria-label="${tr('Compartilhar')}" title="${tr('Compartilhar')}">${SHARE_ICON}</button>` : ''}
            ${p.mine ? `<button class="ctl" data-pl-edit="${p.id}" aria-label="${tr('Editar')}">${ICON.wrench}</button><button class="ctl" data-pl-delete="${p.id}" aria-label="${tr('Excluir')}">${ICON.trash}</button>` : ''}
            ${p.canEdit && p.tracks.length > 1 ? `<select class="pl-sort rt-tech" data-pl-sort="${p.id}" aria-label="${tr('Ordenar')}"><option value="">${tr('⇅ Ordenar…')}</option><option value="title">${tr('Por título')}</option><option value="artist">${tr('Por artista')}</option><option value="album">${tr('Por álbum')}</option><option value="added">${tr('Adicionadas recentemente')}</option><option value="duration">${tr('Por duração')}</option><option value="reverse">${tr('Inverter ordem')}</option><option value="shuffle">${tr('Embaralhar de vez')}</option></select>` : ''}</div></div>
      </div>
      ${imp ? importCard(imp) : ''}
      ${p.tracks.length ? `<div class="tracks">${p.tracks.map((t, i) => trackRow(t, i, 'pl', { addedBy: p.collaborative })).join('')}</div>` : imp ? '' : empty(tr('Playlist vazia. Use o menu ⋯ de qualquer faixa → “Adicionar à playlist”.'))}`;
  },

  async station() {
    if (LOCAL) return `${chapter({ title: 'Rize Recap', kicker: tr('Só neste aparelho'), sub: tr('O relatório do que você ouviu. Escolha o período.') })}
      <div class="chips">${[['week', tr('7 dias')], ['month', tr('30 dias')], ['year', tr('Ano')], ['all', tr('Tudo')]].map(([k, l]) => `<button class="chip" data-rewind="${k}" aria-pressed="${k === 'month'}">${l}</button>`).join('')}</div>
      <div id="rewind" class="rewind"></div>`;
    const [peers, blends] = await Promise.all([api('/api/chat/peers'), api('/api/blends')]);
    const busy = new Set(blends.map((b) => b.with?.id));
    const ava = (p, n = 40) => p?.avatarHash ? `<span class="avatar" style="width:${n}px;height:${n}px;background-image:url('/api/avatars/${p.avatarHash}')"></span>` : `<span class="avatar" style="width:${n}px;height:${n}px;font-size:${Math.round(n / 2.4)}px">${esc((p?.displayName || '?').slice(0, 1).toUpperCase())}</span>`;
    const blendList = blends.map((b) => b.status === 'active'
      ? `<a class="blend-tile" href="#/blend/${b.id}"><span class="pair">${ava({ displayName: S.user.username })}${ava(b.with)}</span><span class="meta"><span class="t1">${tr`Você + ${esc(b.with.displayName)}`}</span><span class="t2">${tr('mistura do dia pronta')}</span></span><span class="go">›</span></a>`
      : b.incoming
        ? `<div class="blend-invite">${ava(b.with, 44)}<span class="meta"><span class="t1">${tr`${esc(b.with.displayName)} quer fazer um Blend`}</span><span class="t2">${tr('uma mistura dos dois gostos, nova todo dia')}</span></span><button class="btn-primary" data-blend-accept="${b.id}">${tr('Aceitar')}</button><button class="btn-ghost" data-blend-decline="${b.id}">${tr('Agora não')}</button></div>`
        : `<div class="blend-invite out">${ava(b.with, 36)}<span class="meta"><span class="t1">${esc(b.with.displayName)}</span><span class="t2">${tr('convite enviado, esperando aceitar')}</span></span><button class="btn-ghost" data-blend-leave="${b.id}">${tr('Cancelar')}</button></div>`).join('');
    const candidates = peers.filter((p) => p.username !== 'admin' && !busy.has(p.id));
    return `${chapter({ title: 'Anteiku', sub: tr('Jam, Connect e Recap — onde todo mundo se encontra.') })}
      <div class="station-grid">
        <section class="panel-card jam-card" id="jamCard"></section>
        <section class="panel-card" id="connectCard"></section>
      </div>
      <div class="section-h"><h2>Blends</h2></div>
      ${blends.length ? `<div class="blend-list">${blendList}</div>` : `<p class="dim">${tr('Junte o seu gosto com o de alguém numa mistura que muda todo dia.')}</p>`}
      ${candidates.length ? `<p class="dim small" style="margin:16px 0 8px">${tr('Chamar pra um Blend')}</p><div class="chips">${candidates.map((p) => `<button class="chip magenta" data-blend-invite="${p.id}">+ ${esc(p.displayName)}</button>`).join('')}</div>` : ''}
      <div class="section-h"><h2>Rize Recap</h2></div>
      <div class="chips">${[['week', tr('7 dias')], ['month', tr('30 dias')], ['year', tr('Ano')], ['all', tr('Tudo')]].map(([k, l]) => `<button class="chip" data-rewind="${k}" aria-pressed="${k === 'month'}">${l}</button>`).join('')}</div>
      <div id="rewind" class="rewind"></div>`;
  },

  async settings() {
    if (LOCAL) return localSettings();
    const isAdmin = S.user.isAdmin;
    const [stats, jobs] = await Promise.all([isAdmin ? api('/api/admin/stats').catch(() => null) : null, api('/api/jobs').catch(() => [])]);
    return `${chapter({ title: tr('Ajustes'), kicker: tr('Sala de controle'), sub: tr('Aparência, perfil, senha e os seus pedidos.') })}
      ${stats ? `<div class="stat-row">${[[tr('Faixas'), stats.tracks], [tr('Álbuns'), stats.albums], [tr('Artistas'), stats.artists], [tr('Horas'), Math.round(stats.library_ms / 3600000)], ['GB', (stats.library_bytes / 1e9).toFixed(1)], ['Plays', stats.play_events]]
        .map(([k, v]) => `<div class="stat"><b>${v}</b><span class="rt-tech">${k}</span></div>`).join('')}</div>` : ''}
      <div class="station-grid">
        ${appearanceCard()}
        ${discordCard()}
        ${customizeCard()}
        <section class="panel-card"><h3>${tr('Trocar senha')}</h3>
          <form id="pwForm" class="form"><input type="password" name="current" placeholder="${tr('Senha atual')}" autocomplete="current-password" required>
          <input type="password" name="next" placeholder="${tr('Nova senha (mín. 8)')}" minlength="8" autocomplete="new-password" required><button class="btn-primary">${tr('Salvar')}</button></form></section>
        ${isAdmin ? `<section class="panel-card"><h3>${tr('Convidar amigo')}</h3>
          <form id="userForm" class="form"><input name="username" placeholder="${tr('usuário')}" pattern="[A-Za-z0-9_.\\-]{2,32}" required>
          <input type="password" name="password" placeholder="${tr('senha inicial (mín. 8)')}" minlength="8" autocomplete="new-password" required>
          <label class="check"><input type="checkbox" name="admin"> <span>${tr('Administrador')}</span></label><button class="btn-primary">${tr('Criar conta')}</button></form></section>` : ''}
      </div>
      <div data-ext-settings></div>
      ${isAdmin ? `<div class="actions" style="margin-top:18px"><button class="btn-ghost rt-tech" data-scan>${tr('Re-escanear biblioteca do HDD')}</button></div>` : ''}
      ${hunt() ? `<div class="section-h"><h2>${tr('Seus pedidos')}</h2><span class="rt-tech dim">${tr('Caçar')}</span></div>
      <div class="jobs">${jobs.length ? jobs.map((j) => `<div class="job ${j.status}"><span class="rt-tech">${j.status}</span>
        <span>${esc(j.payload.query || j.payload.url || (j.kind === 'override' ? `override #${j.payload.trackId}` : `deezer:${j.payload.deezerId}`))}</span>
        <span class="dim">${esc(trMsg(j.error || j.stage || ''))}</span>${j.trackId ? `<button class="btn-ghost rt-tech" data-play-track="${j.trackId}">▶</button>` : ''}</div>`).join('') : `<p class="dim">${tr('Nenhum pedido ainda.')}</p>`}</div>` : ''}`;
  },
};

// ---------------------------------------------------------------- grades: automatic playlists, one per grade
let gradeFilter = 0; // 0 = all
async function gradesBody() {
  const all = await api('/api/grades/tracks').catch(() => []);
  if (!all.length) return empty(tr('Nenhuma nota ainda. Toque em <b>Nota</b> em qualquer faixa, ou no Now Playing, para classificar.'));
  const counts = new Map(); all.forEach((t) => counts.set(t.grade, (counts.get(t.grade) ?? 0) + 1));
  const levels = [...counts.keys()].sort((a, b) => b - a);
  if (gradeFilter && !counts.has(gradeFilter)) gradeFilter = 0;
  const filter = `<div class="chips grade-filter" role="radiogroup" aria-label="${tr('Filtrar por nota')}">
    <button class="chip" role="radio" data-grade-filter="0" aria-checked="${!gradeFilter}">${tr('Todas')} <span class="dim">${all.length}</span></button>
    ${levels.map((g) => `<button class="chip" role="radio" data-grade-filter="${g}" aria-checked="${gradeFilter === g}">${gradeBadge(g)} <span class="dim">${counts.get(g)}</span></button>`).join('')}</div>`;
  const best = all.filter((t) => t.grade >= Math.min(MAX_GRADE, levels[0]) - 1);
  bindTracks('grade-best', best, tr('As melhores notas'));
  const sections = levels.filter((g) => !gradeFilter || g === gradeFilter).map((g) => {
    const list = all.filter((t) => t.grade === g), ctx = `grade-${g}`, info = gradeInfo(g);
    bindTracks(ctx, list, info.name);
    return `<section class="grade-sec">
      <div class="section-h"><h2 class="grade-h">${gradeBadge(g, ' big')} <span>${info.name}<small class="dim"> · ${info.hint}</small></span></h2>
        <span class="actions" style="margin:0"><button class="btn-ghost rt-tech" data-play-all="${ctx}">${tr`▶ Tocar ${list.length}`}</button><button class="btn-ghost rt-tech" data-play-all="${ctx}" data-mode="real">Shuffle</button></span></div>
      <div class="tracks">${list.map((t, i) => trackRow(t, i, ctx)).join('')}</div></section>`;
  }).join('');
  return `<div class="actions" style="margin:0 0 14px"><button class="btn-primary" data-play-all="grade-best">${tr('▶ Tocar as melhores')}</button><span class="rt-tech dim">${all.length === 1 ? tr('1 faixa com nota') : tr`${all.length} faixas com nota`}</span></div>
    ${filter}${sections}`;
}

// ---------------------------------------------------------------- router
let routeSeq = 0;
export async function route(opts = {}) {
  if (!S.token || location.hash === '#/mini') return;
  if (opts instanceof Event) opts = {};
  const [, name = 'home', arg] = (location.hash || '#/home').slice(1).split('/');
  const view = views[name] ? name : 'home';
  const tab = { album: 'library', artist: 'library', playlist: 'library', settings: 'settings', blend: 'station' }[view] ?? view;
  $$('.nav a, .tabbar a').forEach((a) => a.classList.toggle('active', a.dataset.tab === tab));
  const seq = ++routeSeq;
  const el = $('#view');
  const slow = setTimeout(() => { if (seq === routeSeq && !opts.keepScroll) el.innerHTML = `<div class="view-inner">${countdown(tr('Abrindo'))}</div>`; }, 240);
  let html;
  try { html = await views[view](arg); } catch (err) {
    const gone = err.status === 404 || /not found/i.test(err.message);
    html = empty(gone ? `${tr('Isto não está mais na biblioteca.')} <a href="#/library">${tr('Voltar à biblioteca')}</a>` : `<span class="err">${esc(trMsg(err.message))}</span>`);
  }
  clearTimeout(slow);
  if (seq !== routeSeq) return;
  contexts.forEach((_, k) => !html.includes(`data-ctx="${k}"`) && !html.includes(`data-play-all="${k}"`) && contexts.delete(k));
  const prevScroll = el.scrollTop;
  const swap = () => {
    el.innerHTML = `<div class="view-inner${view === 'chat' ? ' fill' : ''}">${html}</div>`;
    songObs?.disconnect(); warmSongRows(el);
    el.scrollTop = opts.keepScroll ? prevScroll : 0;
  };
  // page change: the old page slips out, the new one glides in with a short wipe (look.css, ::view-transition(page));
  // refreshes of the same page stay still
  const moving = !opts.keepScroll && !calm();
  if (moving && document.startViewTransition && !document.hidden) await transition(swap);
  else {
    swap();
    if (moving) el.firstElementChild.animate([{ opacity: 0, transform: 'translateX(16px)', clipPath: 'inset(0 55% 0 0)' }, { opacity: 1, transform: 'none', clipPath: 'inset(0 0 0 0)' }], { duration: 260, easing: 'cubic-bezier(.23,1,.32,1)' });
  }
  if (seq !== routeSeq) return;
  if (view === 'home' || view === 'search' || view === 'playlist') mountLoginNotice(el); // PC app: internet songs need the Google sign-in
  if (view === 'search') setupSearch();
  if (view === 'station') { renderJam(); renderConnect(); loadRewind('month'); }
  if (view === 'settings') { if (!LOCAL) setupSettings(); bindCustomize(() => route({ keepScroll: true })); bindAppearance(); bindDiscord(); bindYtDiag(); mountExtensions($('[data-ext-settings]', el)); }
  if (view === 'home') { renderWeather(); mountHome(el); mountHero(el); }
  if (view === 'people') setupPeople(() => route({ keepScroll: true }));
  if (view === 'chat') setupChat();
}
addEventListener('hashchange', route);
on('library-updated', () => { const h = location.hash; if (/^#\/(home|library)/.test(h) || h === '') { clearTimeout(route.t); route.t = setTimeout(() => route({ keepScroll: true }), 800); } });
// Live refresh while an import fills the playlist (debounced, keeps scroll position)
let plRefresh;
const refreshOpenPlaylist = (id) => {
  if (id && location.hash !== `#/playlist/${id}`) return;
  if (!location.hash.startsWith('#/playlist/')) return;
  clearTimeout(plRefresh);
  plRefresh = setTimeout(() => route({ keepScroll: true }), 1200);
};
on('playlist-updated', (m) => { refreshPlaylists(); refreshOpenPlaylist(m.playlistId); });
on('import-progress', (m) => refreshOpenPlaylist(m.playlistId));
on('queue', () => $$('#view .row').forEach((r) => r.classList.toggle('current', +r.dataset.id === current()?.id)));

// ---------------------------------------------------------------- discovery & ingestion ("Trazer para a Rádio")
const jobs = new Map(); // deezerId → { jobId, progress, stage, status, trackId }
const ingestBtn = (d) => {
  const j = jobs.get(d.deezerId);
  if (d.inLibrary || j?.status === 'done') return `<button class="ingest done" data-play-track="${d.inLibrary || j.trackId}" title="${tr('No servidor — tocar')}"><i class="rt-mark"></i></button>`;
  if (j) return `<button class="ingest busy" style="--p:${j.progress ?? 0}" title="${esc(trMsg(j.stage) || tr('na fila'))}"><svg viewBox="0 0 36 36"><circle cx="18" cy="18" r="15"/><circle cx="18" cy="18" r="15" class="arc"/></svg><span class="rt-tech">${Math.round((j.progress ?? 0) * 100)}</span></button>`;
  return `<button class="ingest" data-ingest="${d.deezerId}" title="${tr('Trazer para a rádio')}">${ICON.cloud}</button>`;
};
let discover = [];
function renderDiscover() {
  const box = $('#discover');
  if (!box) return;
  box.innerHTML = discover.length ? discover.map((d) => `
    <div class="row discover-row" data-deezer="${d.deezerId}">
      <span class="cover cover-sm" style="background-image:url('${esc(d.coverThumb)}')"></span>
      <span class="meta"><div class="t1">${esc(d.title)}${d.explicit ? ' <span class="tech-badge rt-tech">E</span>' : ''}</div><div class="t2">${esc(d.artist)} · ${esc(d.album)}</div></span>
      <span class="rt-tech dim ingest-stage">${esc(trMsg(jobs.get(d.deezerId)?.stage))}</span>
      <span class="dur">${fmt(d.durationMs)}</span>
      <button class="ingest listen" data-listen="${d.deezerId}" title="${tr('Tocar')}"><svg viewBox="0 0 24 24"><path d="M8 5v14l11-7z" class="fill"/></svg></button>${d.inLibrary ? `<i class="rt-mark" style="color:var(--accent)" title="${tr('No servidor')}"></i>` : '<span></span>'}
    </div>`).join('') : '';
}
on('ingest', (m) => {
  for (const [dz, j] of jobs) if (j.jobId === m.jobId) {
    if (m.type === 'ingest.progress') Object.assign(j, { progress: m.progress, stage: m.stage });
    if (m.type === 'track.ready') { Object.assign(j, { status: 'done', trackId: m.trackId, progress: 1, stage: m.stage }); toast(tr('Pronto na rádio')); }
    if (m.type === 'ingest.error') { jobs.delete(dz); toast(tr`Falha: ${trMsg(m.error)}`, 'error'); }
  }
  renderDiscover();
});

function setupSearch() {
  const q = $('#q');
  let t;
  const run = async () => {
    const v = q.value.trim();
    sessionStorage.setItem('rm_q', v);
    const out = $('#results');
    if (!v) { out.innerHTML = empty(LOCAL ? ((await onlineMod())?.ONLINE ? tr('Busque nas suas músicas — ou na internet, para ouvir na hora ou baixar no PC. Também dá para colar o link de uma playlist do Spotify, Deezer, Apple Music e outros.') : tr('Busque nas músicas deste aparelho: título, artista ou álbum.')) : tr('Busque no seu acervo — ou cole o link de uma playlist do Spotify ou de outro site para importar.')); return; }
    if (looksLikeCode(v)) { out.innerHTML = codeCard(v); return; }
    const OM = LOCAL ? await onlineMod() : null, ON = OM?.ONLINE;
    if (ON && (VIDEO_LINK.test(v) || PLAYLIST_LINK.test(v) || OM.IMPORT_LINK.test(v))) { onMod.__m = OM; out.innerHTML = onLinkCard(v); return; }
    if (LOCAL && (VIDEO_LINK.test(v) || PLAYLIST_LINK.test(v))) { out.innerHTML = empty(tr('Links de músicas e playlists funcionam no app de PC (RizeTune Local) — aqui, toque as músicas que estão no aparelho.')); return; }
    if (!LOCAL && !hunt() && (VIDEO_LINK.test(v) || PLAYLIST_LINK.test(v))) { out.innerHTML = empty(tr('Este servidor está com o Caçar desligado: links de vídeos e de playlists não são baixados.')); return; }
    if (VIDEO_LINK.test(v) && !PLAYLIST_LINK.test(v)) {
      out.innerHTML = `<div class="import-card"><div class="import-head"><span class="rt-tech"><i class="rt-mark"></i> ${tr('Link de vídeo')}</span></div>
        <p class="dim" style="margin:8px 0 0">${tr('Tocar este vídeo e guardar a música no servidor?')}</p>
        <div class="actions"><button class="btn-primary" data-yt-url="${esc(v)}">${tr('▶ Tocar este vídeo')}</button></div></div>`;
      return;
    }
    if (PLAYLIST_LINK.test(v)) {
      out.innerHTML = `<div class="import-card"><div class="import-head"><span class="rt-tech"><i class="rt-mark"></i> ${tr('Link de playlist')}</span></div>
        <p class="dim" style="margin:8px 0 0">${tr('Importar como playlist do RizeTune e baixar as músicas para o servidor?')}</p>
        <div class="actions"><button class="btn-primary" data-import-playlist="${esc(v)}">${tr('⇣ Importar playlist')}</button></div></div>`;
      return;
    }
    const r = await api('/api/search?q=' + encodeURIComponent(v));
    if (q.value.trim() !== v) return;
    bindTracks('search', r.tracks, tr`Busca • ${v}`);
    if (LOCAL) {
      out.innerHTML = r.tracks.length + r.albums.length + r.artists.length ? `
        ${r.tracks.length ? `<div class="section-h"><h2>${tr('Faixas')}</h2><span class="rt-tech dim">${r.tracks.length}</span></div><div class="tracks">${r.tracks.slice(0, 30).map((x, i) => trackRow(x, i, 'search')).join('')}</div>` : ''}
        ${r.albums.length ? `<div class="section-h"><h2>${tr('Álbuns')}</h2></div><div class="grid">${r.albums.slice(0, 12).map(albumCard).join('')}</div>` : ''}
        ${r.artists.length ? `<div class="section-h"><h2>${tr('Artistas')}</h2></div><div class="grid">${r.artists.slice(0, 12).map(artistCard).join('')}</div>` : ''}` : ON ? '' : empty(tr`Nada com “${esc(v)}” nas suas músicas.`);
      if (ON) { out.insertAdjacentHTML('beforeend', onShell()); renderOnline(v, () => q.value.trim() === v); }
      return;
    }
    out.innerHTML = `
      ${r.tracks.length ? `<div class="section-h"><h2>${tr('No acervo')}</h2><span class="rt-tech hot"><i class="rt-mark"></i> ${tr('Suas músicas')}</span></div>
        <div class="tracks">${r.tracks.slice(0, 10).map((x, i) => trackRow(x, i, 'search')).join('')}</div>` : ''}
      ${r.albums.length ? `<div class="section-h"><h2>${tr('Álbuns')}</h2></div><div class="grid">${r.albums.slice(0, 6).map(albumCard).join('')}</div>` : ''}
      ${r.artists.length ? `<div class="section-h"><h2>${tr('Artistas')}</h2></div><div class="grid">${r.artists.slice(0, 6).map(artistCard).join('')}</div>` : ''}
      ${hunt() ? `<div class="section-h"><h2>${tr('Tocar agora')}</h2><span class="rt-tech dim">${tr('Fica salva no servidor')}</span></div>
      <div class="tracks" id="discover">${countdown(tr('Sintonizando'))}</div>
      <div class="section-h"><h2>${tr('Vídeos e versões')}</h2><span class="rt-tech dim">${tr('Versões raras, covers, ao vivo')}</span></div>
      <div class="tracks" id="ytres">${countdown(tr('Procurando na internet'))}</div>
      <div id="ytpl"></div>
      <div class="actions"><button class="btn-ghost rt-tech" data-ingest-url>${tr('Colar link (vídeo / SoundCloud / Bandcamp)')}</button></div>` : ''}`;
    if (!hunt()) { if (!r.tracks.length && !r.albums.length && !r.artists.length) out.innerHTML = empty(tr`Nada com “${esc(v)}” no acervo.`); return; }
    api('/api/discover/youtube?q=' + encodeURIComponent(v)).then((list) => {
      if (q.value.trim() !== v) return;
      ytResults = list;
      $('#ytres').innerHTML = list.length ? list.map((y, i) => `<div class="row discover-row yt-row" data-yt="${i}">
        <span class="cover yt-thumb" style="background-image:url('${esc(y.thumb)}')"></span>
        <span class="meta"><div class="t1">${esc(y.rawTitle)}</div><div class="t2">${esc(y.channel)}${y.durationMs ? ' · ' + fmt(y.durationMs) : ''}</div></span>
        <span></span><span>${y.inLibrary ? '<i class="rt-mark" style="color:var(--accent)"></i>' : ''}</span>
        <button class="ingest listen" data-yt-play="${i}" title="${tr('Tocar')}"><svg viewBox="0 0 24 24"><path d="M8 5v14l11-7z" class="fill"/></svg></button><span></span></div>`).join('') : `<p class="dim small">${tr('Nada na internet.')}</p>`;
    }).catch(() => { const el = $('#ytres'); if (el) el.innerHTML = ''; });
    api('/api/discover/youtube-playlists?q=' + encodeURIComponent(v)).then((list) => {
      if (q.value.trim() !== v || !list.length) return;
      $('#ytpl').innerHTML = `<div class="section-h"><h2>${tr('Playlists da internet')}</h2><span class="rt-tech dim">${tr('Ouvir agora ou importar')}</span></div>
        <div class="tracks">${list.map((p) => `<div class="row discover-row yt-row">
          <span class="cover yt-thumb" style="background-image:url('${esc(p.thumb || '')}')"></span>
          <span class="meta"><div class="t1">${esc(p.title)}</div><div class="t2">Playlist · ${esc(p.channel)}${p.count ? ' · ' + nTracks(p.count) : ''}</div></span>
          <span></span><button class="btn-ghost rt-tech" data-import-playlist="${esc(p.url)}" title="${tr('Importar')}">⇣</button>
          <button class="ingest listen" data-yt-list="${esc(p.listId)}" data-yt-list-name="${esc(p.title)}" title="${tr('Ouvir agora')}"><svg viewBox="0 0 24 24"><path d="M8 5v14l11-7z" class="fill"/></svg></button><span></span></div>`).join('')}</div>`;
    }).catch(() => {});
    try { discover = await api('/api/discover?q=' + encodeURIComponent(v)); } catch (e) { discover = []; $('#discover').innerHTML = `<p class="err">${esc(trMsg(e.message))}</p>`; return; }
    if (q.value.trim() === v) renderDiscover();
  };
  q.addEventListener('input', () => { clearTimeout(t); t = setTimeout(run, 250); });
  q.focus();
  run();
}

async function ingest(payload, deezerId) {
  try {
    const r = await post('/api/ingest', payload);
    if (r.existing) { jobs.set(deezerId, { status: 'done', trackId: r.trackId }); toast(tr('Já estava na rádio')); }
    else { jobs.set(deezerId ?? `url-${r.jobId}`, { jobId: r.jobId, progress: 0, stage: tr('na fila'), status: 'queued' }); toast(tr('Pedido enviado ao servidor')); }
    renderDiscover();
  } catch (e) { toast(e.message, 'error'); }
}

// ---------------------------------------------------------------- station widgets
export function renderJam() {
  const box = $('#jamCard');
  if (!box) return;
  const j = L.jam;
  if (!j) {
    box.innerHTML = `<p class="rt-tech jam-kicker"><i class="rt-mark"></i> ${tr('Sessão compartilhada')}</p><h3>Jam</h3>
      <p class="dim">${tr('Ouçam juntos em sincronia (±40 ms) com fila colaborativa.')}</p>
      <div class="actions"><button class="btn-primary magenta" data-jam-create>${tr('Abrir sessão')}</button></div>
      <form id="jamJoin" class="inline-form"><input name="code" inputmode="numeric" pattern="\\d{6}" placeholder="${tr('código de 6 dígitos')}" required><button class="btn-ghost">${trc('jam', 'Entrar')}</button></form>`;
    $('#jamJoin', box).addEventListener('submit', (e) => { e.preventDefault(); joinJam(new FormData(e.target).get('code')); });
    return;
  }
  const online = new Set(j.online ?? []);
  box.innerHTML = `<p class="rt-tech jam-kicker on-air"><i class="rt-mark"></i> ${tr`On air · ${online.size} ouvindo`} <span class="sync" id="jamSync">±${Math.abs(L.drift)}ms</span></p>
    <h3>Jam <span class="jam-code rt-tech">${j.code}</span></h3>
    <div class="avatars">${j.members.map((m) => `<span class="avatar${online.has(m.userId) ? ' online' : ''}" title="${esc(m.username)}">${esc(m.username[0]?.toUpperCase())}</span>`).join('')}</div>
    ${j.lastAction ? `<p class="dim small">${esc(j.lastAction.by)} ${esc(trMsg(j.lastAction.what))}</p>` : ''}
    <div class="jam-queue" id="jamQueue">${j.queue.length ? '' : `<p class="dim small">${tr('Fila vazia — adicione pelo menu ⋯ das faixas.')}</p>`}</div>
    <div class="actions"><button class="btn-ghost rt-tech" data-copy="${j.code}">${tr('Copiar código')}</button><button class="btn-ghost rt-tech" data-jam-leave>${trc('jam', 'Sair')}</button></div>`;
  if (j.queue.length) Promise.all(j.queue.slice(0, 8).map((q) => getTrack(q.trackId).then((t) => ({ t, q })))).then((items) => {
    const qb = $('#jamQueue'); if (!qb) return;
    qb.innerHTML = items.map(({ t, q }) => `<div class="row compact"><span class="cover cover-sm${coverClass(t.album.coverHash)}" ${coverAttrs(t.album.coverHash, 128)}></span>
      <span class="meta"><div class="t1">${esc(t.title)}</div><div class="t2"><span class="added-by"><i class="rt-mark"></i> ${esc(q.addedBy)}</span> · ${esc(t.artist.name)}</div></span>
      <button class="ctl" data-jam-dequeue="${q.key}" aria-label="${tr('Remover')}">${ICON.trash}</button></div>`).join('');
  });
}
on('jam', () => { renderJam(); emit('onair'); });
on('drift', () => { const s = $('#jamSync'); if (s) s.textContent = `±${Math.abs(L.drift)}ms`; $$('[data-drift]').forEach((e) => (e.textContent = `±${Math.abs(L.drift)}ms`)); });

export function renderConnect() {
  const box = $('#connectCard');
  if (!box) return;
  const others = L.devices.filter((d) => d.deviceId !== L.self);
  const icon = (k) => ({ android: tr('CEL'), ios: tr('CEL'), desktop: 'PC', web: 'WEB' }[k] ?? 'WEB');
  box.innerHTML = `<p class="rt-tech jam-kicker"><i class="rt-mark"></i> Connect</p><h3>${tr('Dispositivos')}</h3>
    ${L.connected ? '' : `<p class="err small">${tr('Reconectando…')}</p>`}
    ${others.length ? others.map((d) => `<div class="device">
      <span class="dev-ico rt-tech">${icon(d.kind)}</span>
      <span class="meta"><div class="t1">${esc(d.name)}</div><div class="t2">${d.state?.title ? `${d.state.playing ? '▶' : '❚❚'} ${esc(d.state.title)} — ${esc(d.state.artist)}` : tr('Parado')}</div></span>
      <span class="dev-actions">
        <button class="ctl" data-remote="${d.deviceId}" data-cmd="prev" aria-label="${tr('Anterior')}"><svg viewBox="0 0 24 24"><path d="M6 5v14M19 5 9 12l10 7z" class="fill"/></svg></button>
        <button class="ctl" data-remote="${d.deviceId}" data-cmd="toggle" aria-label="${tr('Tocar/pausar')}">${d.state?.playing ? '<svg viewBox="0 0 24 24"><path d="M7 5h3.5v14H7zM13.5 5H17v14h-3.5z" class="fill"/></svg>' : '<svg viewBox="0 0 24 24"><path d="M8 5v14l11-7z" class="fill"/></svg>'}</button>
        <button class="ctl" data-remote="${d.deviceId}" data-cmd="next" aria-label="${tr('Próxima')}"><svg viewBox="0 0 24 24"><path d="M18 5v14M5 5l10 7-10 7z" class="fill"/></svg></button>
        <button class="btn-ghost rt-tech" data-transfer="${d.deviceId}" title="${tr('Transferir o que toca aqui')}">${tr('→ Transferir')}</button>
      </span></div>`).join('') : `<p class="dim">${tr('Abra o RizeTune no celular ou no PC — eles aparecem aqui para controle remoto e handoff.')}</p>`}`;
}
on('devices', renderConnect); on('live', renderConnect);

// Rize Recap = a CCG investigation report: file number, ledger of stats and a crimson RATE rubber stamp.
const PERIOD_LABEL = { week: tr('7 dias'), month: tr('30 dias'), year: tr('Ano'), all: tr('Tudo') };
const RATES = [[60, 'C'], [300, 'B'], [1000, 'A'], [3000, 'S'], [8000, 'SS'], [Infinity, 'SSS']];
export const rateOf = (minutes) => RATES.find(([lim]) => (minutes || 0) < lim)[1];
const fileNo = (period) => `${String(S.user?.id ?? 7).padStart(4, '0')}-${{ week: tr('S'), month: 'M', year: trc('ano', 'A'), all: trc('tudo', 'T') }[period] ?? 'X'}${String(new Date().getFullYear()).slice(2)}`;
const LISTENER = { madrugada: tr('Criatura da madrugada'), manha: tr('Ouvinte matinal'), tarde: tr('Trilha da tarde'), noite: tr('Alma noturna') };

async function loadRewind(period) {
  const box = $('#rewind');
  if (!box) return;
  $$('[data-rewind]').forEach((c) => c.setAttribute('aria-pressed', c.dataset.rewind === period));
  box.innerHTML = countdown(tr('Montando seu Recap'));
  const r = await api(`/api/rewind?period=${period}&tz=${encodeURIComponent(Intl.DateTimeFormat().resolvedOptions().timeZone)}`);
  bindTracks('rewind', r.topTracks, 'Rize Recap');
  const maxClock = Math.max(1, ...r.clock);
  const typeLabel = LISTENER[r.listenerType] ?? '—';
  const rate = rateOf(r.minutes);
  const who = S.profile?.displayName || S.user?.username || tr('Você');
  box.innerHTML = !r.plays ? empty(tr('Nada registrado neste período. Toque algo e volte aqui.')) : `
    <article class="ccg rt-tone" id="rewindCards" aria-label="${tr('Relatório Rize Recap')}">
      <header class="ccg-h">
        <p class="rt-tech">${tr`Relatório CCG · Arquivo Nº ${fileNo(period)}`}</p>
        <p class="rt-tech dim">${tr`Período · ${PERIOD_LABEL[period]} · Investigado: ${esc(who)}`}</p>
      </header>
      <div class="ccg-top">
        <div class="ccg-min"><span class="rt-tech dim">${tr('Minutos ouvidos')}</span><b>${r.minutes.toLocaleString(lang)}</b></div>
        <div class="ccg-stamp" role="img" aria-label="${tr`Classificação ${rate}`}"><span>Rate</span><b>${rate}</b></div>
      </div>
      <dl class="ledger">
        <div><dt class="rt-tech">Plays</dt><dd>${r.plays.toLocaleString(lang)}</dd></div>
        <div><dt class="rt-tech">${tr('Faixas únicas')}</dt><dd>${r.uniqueTracks.toLocaleString(lang)}</dd></div>
        <div><dt class="rt-tech">${tr('Artistas')}</dt><dd>${r.uniqueArtists.toLocaleString(lang)}</dd></div>
        <div><dt class="rt-tech">${tr('Artista Nº 1')}</dt><dd>${esc(r.topArtists[0]?.name ?? '—')} <small>${r.topArtists[0]?.minutes ?? 0} min</small></dd></div>
        <div><dt class="rt-tech">${tr('Perfil')}</dt><dd>${typeLabel}</dd></div>
        <div><dt class="rt-tech">${tr('Em dupla (Jam)')}</dt><dd>${r.jam.minutes} min <small>${r.jam.sessions === 1 ? tr('1 sessão') : tr`${r.jam.sessions} sessões`}</small></dd></div>
      </dl>
      <div class="ccg-clock"><p class="rt-tech dim">${tr('Atividade por hora')}</p>
        <div class="clock">${r.clock.map((m, h) => `<i style="--h:${(m / maxClock).toFixed(3)}" title="${h}h · ${m} min"></i>`).join('')}</div>
        <div class="clock-axis rt-tech dim" aria-hidden="true"><span>00</span><span>06</span><span>12</span><span>18</span><span>23</span></div></div>
    </article>
    <div class="rw-cols">
      <div><div class="section-h"><h2>${tr('Top artistas')}</h2></div><ol class="rank">${r.topArtists.slice(0, 5).map((a) => `<li><span class="cover cover-sm${coverClass(a.coverHash)}" ${coverAttrs(a.coverHash, 128)}></span><span class="t1">${esc(a.name)}</span><span class="rt-tech dim">${a.minutes} min</span></li>`).join('')}</ol></div>
      <div><div class="section-h"><h2>${tr('Top faixas')}</h2><button class="btn-ghost rt-tech" data-play-all="rewind">${tr('▶ Tocar')}</button></div><div class="tracks">${r.topTracks.slice(0, 5).map((t, i) => trackRow(t, i, 'rewind')).join('')}</div></div>
    </div>
    ${r.discoveredArtists.length ? `<div class="section-h"><h2>${tr('Descobertas')}</h2></div><div class="chips">${r.discoveredArtists.map((a) => `<a class="chip" href="#/artist/${a.id}">${esc(a.name)}</a>`).join('')}</div>` : ''}
    <div class="actions" style="margin-top:24px"><button class="btn-primary" data-export-rewind="${period}">${tr('Exportar relatório PNG')}</button></div>`;
  box._data = r;
}

/** Rize Recap story card (1080 × 1920 PNG): the same CCG report layout, drawn with the bundled fonts. */
async function exportRewind(r, period) {
  const KANJI = '"Yu Mincho", "Hiragino Mincho ProN", "Noto Serif CJK JP", "Noto Serif JP", "MS Mincho", serif';
  await Promise.all(['700 96px Rajdhani', '600 34px Rajdhani', '600 44px Inter', '400 36px Inter'].map((f) => document.fonts?.load(f).catch(() => {})));
  const INK = '#0b0a0a', BONE = '#ece4d8', BONE2 = '#a69e93', BONE3 = '#8a8279', RULE = 'rgba(236,228,216,0.16)', CRIMSON = '#e0142f';
  const c = document.createElement('canvas'); c.width = 1080; c.height = 1920;
  const g = c.getContext('2d');
  const ls = (px) => { if ('letterSpacing' in g) g.letterSpacing = `${px}px`; };
  g.fillStyle = INK; g.fillRect(0, 0, 1080, 1920);
  // screentone over the header area, thinning out downwards
  for (let y = 0; y < 760; y += 12) {
    g.fillStyle = `rgba(236,228,216,${(0.1 * (1 - y / 760)).toFixed(3)})`;
    for (let x = (y / 12) % 2 ? 6 : 0; x < 1080; x += 12) { g.beginPath(); g.arc(x, y, 1.7, 0, 7); g.fill(); }
  }
  // giant vertical 喰種 at the right edge
  g.save(); g.fillStyle = 'rgba(236,228,216,0.05)'; g.font = `600 380px ${KANJI}`; g.textBaseline = 'top';
  g.fillText('喰', 690, 760); g.fillText('種', 690, 1150); g.restore();
  const hair = (y) => { g.fillStyle = RULE; g.fillRect(90, y, 900, 2); };
  g.textBaseline = 'alphabetic';
  // header: file number
  g.fillStyle = CRIMSON; g.fillRect(90, 118, 8, 40);
  g.fillStyle = BONE2; g.font = '600 34px Rajdhani, sans-serif'; ls(5);
  g.fillText(tr`RELATÓRIO CCG · ARQUIVO Nº ${fileNo(period)}`, 118, 152);
  g.fillStyle = BONE3; g.fillText(tr`PERÍODO · ${PERIOD_LABEL[period].toUpperCase()}`, 118, 198); ls(0);
  hair(232);
  g.fillStyle = BONE; g.font = '700 96px Rajdhani, sans-serif'; ls(1);
  g.fillText((S.profile?.displayName || S.user?.username || tr('Você')).toUpperCase(), 90, 340, 900); ls(0);
  // minutes + RATE stamp
  g.fillStyle = BONE3; g.font = '600 34px Rajdhani, sans-serif'; ls(5); g.fillText(tr('MINUTOS OUVIDOS'), 90, 430); ls(0);
  g.fillStyle = BONE; g.font = '700 250px Rajdhani, sans-serif'; g.fillText(r.minutes.toLocaleString(lang), 80, 640, 620);
  const rate = rateOf(r.minutes);
  g.save(); g.translate(850, 540); g.rotate(-0.21); g.globalAlpha = 0.92;
  g.strokeStyle = CRIMSON; g.lineWidth = 8; g.strokeRect(-140, -120, 280, 240); g.lineWidth = 3; g.strokeRect(-126, -106, 252, 212);
  g.fillStyle = CRIMSON; g.textAlign = 'center'; g.font = '700 40px Rajdhani, sans-serif'; ls(10); g.fillText('RATE', 4, -54); ls(0);
  g.font = `700 ${rate.length > 2 ? 104 : rate.length > 1 ? 130 : 150}px Rajdhani, sans-serif`; g.fillText(rate, 0, 78);
  g.restore(); g.textAlign = 'left';
  // ledger
  const rows = [['PLAYS', r.plays.toLocaleString(lang)], [tr('FAIXAS ÚNICAS'), r.uniqueTracks.toLocaleString(lang)], [tr('ARTISTAS'), r.uniqueArtists.toLocaleString(lang)],
    [tr('PERFIL'), LISTENER[r.listenerType] ?? '—'], [tr('EM DUPLA (JAM)'), `${r.jam.minutes} min`]];
  let y = 720; hair(y);
  for (const [k, v] of rows) {
    g.fillStyle = BONE3; g.font = '600 32px Rajdhani, sans-serif'; ls(4); g.fillText(k, 90, y + 62); ls(0);
    g.fillStyle = BONE; g.font = '600 40px Inter, sans-serif'; g.textAlign = 'right'; g.fillText(v, 990, y + 62, 560); g.textAlign = 'left';
    y += 88; hair(y);
  }
  // top artists / tracks as numbered ledgers
  const section = (title, yy) => { g.fillStyle = CRIMSON; g.fillRect(90, yy - 34, 8, 40); g.fillStyle = BONE; g.font = '700 54px Rajdhani, sans-serif'; ls(2); g.fillText(title, 118, yy); ls(0); };
  section(tr('TOP ARTISTAS'), 1250);
  r.topArtists.slice(0, 5).forEach((a, i) => {
    const yy = 1330 + i * 66;
    g.fillStyle = i === 0 ? CRIMSON : BONE3; g.font = '600 32px Rajdhani, sans-serif'; ls(2); g.fillText(tr`Nº ${String(i + 1).padStart(2, '0')}`, 90, yy); ls(0);
    g.fillStyle = i === 0 ? BONE : BONE2; g.font = `${i === 0 ? 600 : 400} 40px Inter, sans-serif`; g.fillText(a.name.slice(0, 32), 220, yy, 600);
    g.fillStyle = BONE3; g.font = '600 30px Rajdhani, sans-serif'; g.textAlign = 'right'; g.fillText(`${a.minutes} MIN`, 990, yy); g.textAlign = 'left';
  });
  section(tr('TOP FAIXAS'), 1680);
  r.topTracks.slice(0, 2).forEach((t, i) => {
    const yy = 1752 + i * 62;
    g.fillStyle = i === 0 ? CRIMSON : BONE3; g.font = '600 32px Rajdhani, sans-serif'; ls(2); g.fillText(tr`Nº ${String(i + 1).padStart(2, '0')}`, 90, yy); ls(0);
    g.fillStyle = BONE; g.font = '600 38px Inter, sans-serif'; g.fillText(t.title.slice(0, 40), 220, yy, 500);
    g.fillStyle = BONE3; g.font = '600 30px Rajdhani, sans-serif'; g.textAlign = 'right'; g.fillText(t.artist.name.toUpperCase().slice(0, 28), 990, yy, 250); g.textAlign = 'left';
  });
  // wordmark
  g.font = '700 44px Rajdhani, sans-serif'; ls(3);
  g.fillStyle = BONE; g.fillText('RIZE', 90, 1880); const w = g.measureText('RIZE').width;
  g.fillStyle = CRIMSON; g.fillText('TUNE', 90 + w + 4, 1880); ls(0);
  g.fillStyle = BONE3; g.font = `600 36px ${KANJI}`; g.textAlign = 'right'; g.fillText('20区', 990, 1880); g.textAlign = 'left';
  c.toBlob((b) => { const a = document.createElement('a'); a.href = URL.createObjectURL(b); a.download = `rize-recap-${period}.png`; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 2000); });
}

function setupSettings() {
  $('#pwForm')?.addEventListener('submit', async (e) => {
    e.preventDefault(); const f = new FormData(e.target);
    try {
      const r = await post('/api/me/password', { current: f.get('current'), next: f.get('next') });
      // the change signs out every older session, this one included: keep going with the fresh token (older servers send none)
      if (typeof r?.token === 'string' && r.token) { S.token = r.token; localStorage.setItem('rm_token', r.token); }
      e.target.reset(); toast(tr('Senha alterada · seus outros aparelhos precisam entrar de novo'));
    } catch (err) { toast(err.message, 'error'); }
  });
  $('#userForm')?.addEventListener('submit', async (e) => {
    e.preventDefault(); const f = new FormData(e.target);
    try { await post('/api/admin/users', { username: f.get('username'), password: f.get('password'), isAdmin: f.get('admin') === 'on' }); e.target.reset(); toast(tr('Conta criada')); } catch (err) { toast(err.message, 'error'); }
  });
}

// ---------------------------------------------------------------- PC app (RizeTune Local): search, listen and download from the internet
let onMod = null;
const onlineMod = () => (onMod ??= LOCAL ? import('/local/online.js').catch(() => null) : Promise.resolve(null));
const onItems = new Map(); // key → want
const DL_ICON = '<svg viewBox="0 0 24 24"><path d="M12 4v11M7 10l5 5 5-5M5 19h14"/></svg>';
const PLAY_ICON = '<svg viewBox="0 0 24 24"><path d="M8 5v14l11-7z" class="fill"/></svg>';
const WAIT_ICON = '<svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="8"/><path d="M12 7.5V12l3 2"/></svg>';
/** A download the network is refused stays in line; asking for it again takes it out. */
const waitText = (w, min) => tr`O servidor de áudio está recusando esta internet agora, então “${w.title}” ficou na fila. O app tenta de novo sozinho em ${min} min`;
const unwait = (o, w) => { const had = o.forgetWaiting(w.key); if (had) toast(tr`“${w.title}” saiu da fila de downloads`); return had; };
let dlDone = {};
function onDlBtn(key) {
  const o = onMod && onMod.__m;
  const p = o?.progress.get(key);
  if (dlDone[key]) return `<button class="ingest done" title="${tr('Baixada no PC (Música › RizeTune)')}"><i class="rt-mark"></i></button>`;
  if (p != null) return `<button class="ingest busy" style="--p:${p}" title="${tr('Baixando…')}"><svg viewBox="0 0 36 36"><circle cx="18" cy="18" r="15"/><circle cx="18" cy="18" r="15" class="arc"/></svg><span class="rt-tech">${Math.round(p * 100)}</span></button>`;
  if (o?.waiting.has(key)) return `<button class="ingest wait" data-on-dl="${esc(key)}" title="${tr('Na fila: baixa quando o servidor de áudio aceitar. Toque para tirar da fila')}">${WAIT_ICON}</button>`;
  return `<button class="ingest" data-on-dl="${esc(key)}" title="${tr('Baixar no PC')}">${DL_ICON}</button>`;
}
function onRow(w, wide) {
  onItems.set(w.key, w);
  return `<div class="row discover-row${wide ? ' yt-row' : ''}" data-on-key="${esc(w.key)}">
    <span class="cover ${wide ? 'yt-thumb' : 'cover-sm'}" style="background-image:url('${esc(w.thumb || w.cover || '')}')"></span>
    <span class="meta"><div class="t1">${esc(wide ? w.raw || w.title : w.title)}${w.explicit ? ' <span class="tech-badge rt-tech">E</span>' : ''}</div><div class="t2">${esc(wide ? w.channel || w.artist : `${w.artist}${w.album ? ' · ' + w.album : ''}`)}${w.durationMs ? ' · ' + fmt(w.durationMs) : ''}</div></span>
    <button class="ingest listen" data-on-play="${esc(w.key)}" title="${tr('Ouvir agora')}">${PLAY_ICON}</button>
    <span data-on-dlbox="${esc(w.key)}">${onDlBtn(w.key)}</span><span></span></div>`;
}
const onShell = () => `<div class="section-h"><h2>${tr('Da internet')}</h2><span class="rt-tech dim">${tr('▶ Ouvir agora • ⇩ Baixar no PC')}</span></div>
  <div class="tracks" id="onDz">${countdown(tr('Sintonizando'))}</div>
  <div id="onPl"></div>
  <div class="section-h"><h2>${tr('Vídeos e versões')}</h2><span class="rt-tech dim">${tr('Versões raras, covers, ao vivo')}</span></div>
  <div class="tracks" id="onYt">${countdown(tr('Procurando na internet'))}</div>`;
async function renderOnline(v, still) {
  const o = await onlineMod(); if (!o) return;
  onMod.__m = o; o.cancelWarm?.(); dlDone = await o.downloaded();
  o.deezer(v).then((list) => { if (!still()) return; const el = $('#onDz'); if (el) el.innerHTML = list.length ? list.map((w) => onRow(w)).join('') : `<p class="dim small">${tr('Nada no catálogo.')}</p>`; watchRows(el); })
    .catch((e) => { const el = $('#onDz'); if (el) el.innerHTML = `<p class="err">${esc(trMsg(e.message))}</p>`; });
  o.youtubePlaylists(v).then((list) => {
    if (!still() || !list.length) return;
    const el = $('#onPl'); if (!el) return;
    el.innerHTML = `<div class="section-h"><h2>${tr('Playlists da internet')}</h2><span class="rt-tech dim">${tr('Ouvir agora ou importar')}</span></div>
      <div class="tracks">${list.slice(0, 8).map((p) => `<div class="row discover-row yt-row">
        <span class="cover yt-thumb" style="background-image:url('${esc(p.thumb || '')}')"></span>
        <span class="meta"><div class="t1">${esc(p.title)}</div><div class="t2">Playlist${p.channel ? ' · ' + esc(p.channel) : ''}${p.count ? ' · ' + nSongs(p.count) : ''}</div></span>
        <button class="ingest listen" data-on-pl="${esc(p.url)}" data-on-pl-name="${esc(p.title)}" title="${tr('Ouvir agora')}">${PLAY_ICON}</button>
        <button class="ingest" data-on-import="${esc(p.url)}" data-on-pl-name="${esc(p.title)}" title="${tr('Importar como playlist')}">⇣</button><span></span></div>`).join('')}</div>`;
  }).catch(() => {});
  o.youtube(v).then((list) => {
    if (!still()) return;
    const el = $('#onYt'); if (!el) return;
    el.innerHTML = list.length ? list.map((y) => onRow({ ...o.wantFromYt(y), raw: y.title, channel: y.channel }, true)).join('') : `<p class="dim small">${tr('Nada na internet.')}</p>`;
    watchRows(el);
  }).catch((e) => { const el = $('#onYt'); if (el) el.innerHTML = `<p class="err">${esc(trMsg(e.message))}</p>`; });
}
async function localImport(url, name, status) {
  const say = status ?? ((m) => toast(m));
  say(tr('Lendo a playlist…'));
  const prog = (e) => say(e.detail.total ? tr`Lendo a playlist… ${e.detail.n} de ${e.detail.total} músicas` : tr`Lendo a playlist… ${e.detail.n} músicas`);
  window.addEventListener('rm-import-progress', prog);
  try {
    const r = await post('/api/local/import-link', { url, name: name || undefined });
    await refreshPlaylists();
    toast([`“${r.name}” (${r.source}): ${nSongs(r.total)}`, r.existing && tr`${r.existing} já no PC`, tr('⇩ para baixar'),
      typeof r.truncated === 'number' ? tr`o Spotify só liberou ${r.total} de ${r.truncated}` : r.truncated && tr`o Spotify só liberou ${r.total}`].filter(Boolean).join(' • '));
    location.hash = `#/playlist/${r.playlistId}`;
    return r;
  } finally { window.removeEventListener('rm-import-progress', prog); }
}
window.addEventListener('rm-playlist', (e) => refreshOpenPlaylist(e.detail));
export const canImport = () => PC || (!LOCAL && hunt());
export function openImport(prefill = '') { (PC ? localImportModal : importModal)(prefill); }
function localImportModal(prefill = '') {
  modal(`<h2>${tr('Importar playlist')}</h2>
    <p class="dim">${tr('Cole o link de uma <b>playlist ou álbum</b> do <b>Spotify</b>, <b>Deezer</b>, <b>Apple Music</b> ou de outro link público. Não precisa de login nesses sites: a playlist só tem que ser pública. O que já está no PC toca do arquivo; o resto toca da internet e ⇩ baixa.')}</p>
    <form id="impForm" class="form">
      <textarea name="url" rows="3" placeholder="https://open.spotify.com/playlist/…  •  https://www.deezer.com/playlist/…  •  https://music.apple.com/…  •  https://…" required style="resize:vertical">${esc(prefill)}</textarea>
      <input name="name" placeholder="${tr('Nome (opcional — usa o nome original)')}" maxlength="100">
      <p class="err" id="impErr"></p>
      <div class="actions"><button type="button" class="btn-ghost" data-close>${tr('Cancelar')}</button><button class="btn-primary" id="impBtn">${tr('Importar')}</button></div>
    </form>`, {
    onMount: (el, close) => $('#impForm', el).addEventListener('submit', async (e) => {
      e.preventDefault();
      const f = new FormData(e.target), btn = $('#impBtn', el), url = f.get('url').trim();
      const o = await onlineMod();
      if (!o?.IMPORT_LINK.test(url)) { $('#impErr', el).textContent = tr('Link não reconhecido — use uma playlist ou álbum do Spotify, Deezer, Apple Music ou outra playlist pública.'); return; }
      btn.disabled = true; $('#impErr', el).textContent = '';
      try { await localImport(url, f.get('name'), (m) => { btn.textContent = m; }); close(); }
      catch (err) { $('#impErr', el).textContent = trMsg(err.message); btn.disabled = false; btn.textContent = tr('Importar'); }
    }),
  });
}
function onLinkCard(v) {
  const o = onMod.__m;
  if (o?.IMPORT_LINK.test(v) || PLAYLIST_LINK.test(v)) { const src = o?.sourceName(v) ?? 'link'; return `<div class="import-card"><div class="import-head"><span class="rt-tech"><i class="rt-mark"></i> ${/\/album\//.test(v) ? tr`Álbum do ${esc(src.toUpperCase())}` : tr`Playlist do ${esc(src.toUpperCase())}`}</span></div>
    <p class="dim" style="margin:8px 0 0">${tr('Ouvir agora, ou importar como uma playlist sua (o que já está no PC toca do arquivo; o resto toca da internet e ⇩ baixa).')}</p>
    <div class="actions"><button class="btn-ghost rt-tech" data-on-pl="${esc(v)}" data-on-pl-name="${esc(src)}">${tr('▶ Ouvir agora')}</button><button class="btn-primary" data-on-import="${esc(v)}">${tr('⇣ Importar playlist')}</button></div></div>`; }
  const id = /(?:v=|youtu\.be\/|shorts\/)([\w-]{11})/.exec(v)?.[1];
  const w = { key: 'yt:' + id, title: tr('Vídeo da internet'), artist: 'Internet', ytUrl: `https://www.youtube.com/watch?v=${id}`, thumb: `https://i.ytimg.com/vi/${id}/hqdefault.jpg`, cover: `https://i.ytimg.com/vi/${id}/hqdefault.jpg`, durationMs: 0 };
  return `<div class="section-h"><h2>${tr('Link de vídeo')}</h2></div><div class="tracks">${onRow(w, true)}</div>`;
}
// the top results get their stream ready in the background, so ▶ starts at once
let rowObs = null;
function watchRows(root) {
  if (!root || !('IntersectionObserver' in window)) return;
  rowObs ??= new IntersectionObserver((es) => es.forEach((e) => { if (e.isIntersecting) { rowObs.unobserve(e.target); onMod?.__m?.warm(onItems.get(e.target.dataset.onKey)); } }), { rootMargin: '0px 0px -10% 0px' });
  [...root.querySelectorAll('[data-on-key]')].slice(0, 3).forEach((r) => rowObs.observe(r)); // top results only: the rest warm on hover
}
// hovering a result warms its stream up, so the click plays at once
$('#view').addEventListener('pointerover', (e) => {
  const r = LOCAL && e.target.closest?.('[data-on-key]');
  if (r && onMod?.__m) onMod.__m.warm(onItems.get(r.dataset.onKey), true);
  const row = LOCAL && !r && e.target.closest?.('.row[data-id]');
  if (row && +row.dataset.id < 0) onlineMod().then((o) => { const w = o?.ONLINE && o.wantOf(+row.dataset.id); if (w) o.warm(w, true); });
});
// internet songs in any list (imported playlists, albums, library) get their stream ready while on screen
let songObs = null;
function warmSongRows(root) {
  if (!LOCAL || !root || !('IntersectionObserver' in window)) return;
  const rows = [...root.querySelectorAll('.row[data-id]')].filter((r) => +r.dataset.id < 0);
  if (!rows.length) return;
  onlineMod().then((o) => {
    if (!o?.ONLINE) return;
    songObs ??= new IntersectionObserver((es) => es.forEach((e) => {
      if (!e.isIntersecting) return;
      songObs.unobserve(e.target);
      const w = o.wantOf(+e.target.dataset.id); if (w) o.warm(w);
    }), { rootMargin: '0px 0px -10% 0px' });
    rows.forEach((r) => o.isOnline(+r.dataset.id) && songObs.observe(r));
  });
}
async function onClick(t) {
  if (t.closest('[data-on-dlopen]')) { (await onlineMod())?.openFolder().catch((e) => toast(e.message, 'error')); return true; }
  const b = t.closest('[data-on-play], [data-on-dl], [data-on-pl], [data-on-import]');
  const rowTap = !b && !t.closest('button') && t.closest('[data-on-key]');
  if (!b && !rowTap) return false;
  const o = await onlineMod(); if (!o) return true;
  const d = (b ?? rowTap).dataset;
  if (d.onPlay || rowTap) {
    const w = onItems.get(d.onPlay ?? d.onKey); if (!w) return true;
    const btn = b ?? rowTap.querySelector('[data-on-play]'); btn?.classList.add('busy-listen'); toast(tr('Preparando a música…'));
    try { await playWithRadio(o.dto(w)); toast(tr('Tocando • semelhantes a seguir')); } catch (e) { toast(tr`Não deu para tocar: ${trMsg(e.message)}`, 'error'); } finally { btn?.classList.remove('busy-listen'); }
  } else if (d.onDl) {
    const w = onItems.get(d.onDl); if (!w) return true;
    const box = () => document.querySelector(`[data-on-dlbox="${CSS.escape(w.key)}"]`);
    if (unwait(o, w)) { const el = box(); if (el) el.innerHTML = onDlBtn(w.key); return true; }
    toast(tr`Baixando “${w.title}”…`);
    const off = o.onProgress(() => { const el = box(); if (el) el.innerHTML = onDlBtn(w.key); });
    o.download(w, async (err) => {
      off(); dlDone = await o.downloaded(); const el = box(); if (el) el.innerHTML = onDlBtn(w.key);
      if (err) toast(tr`Falhou: ${w.title} — ${trMsg(err.message ?? err)}`, 'error'); else toast(tr`“${w.title}” salva no PC`); // the rescan after it refreshes the views (library onChange → library-updated)
    }, (min) => toast(waitText(w, min)));
    const el = box(); if (el) el.innerHTML = onDlBtn(w.key);
  } else if (d.onPl) {
    b.classList.add('busy-listen'); toast(tr('Carregando a playlist…'));
    try {
      const r = await o.readLink(d.onPl);
      if (!r.items.length) toast(tr('Playlist vazia ou privada'), 'error');
      else { await playContext(r.items.map((w) => o.dto(w)), 0, `${r.source} • ${r.title || d.onPlName || ''}`); toast(r.items.length === 1 ? tr('1 música na fila') : tr`${r.items.length} músicas na fila`); }
    } catch (e) { toast(tr`Não abriu a playlist: ${trMsg(e.message)}`, 'error'); } finally { b.classList.remove('busy-listen'); }
  } else if (d.onImport) {
    b.disabled = true;
    try { await localImport(d.onImport, d.onPlName); } catch (e) { toast(e.message, 'error'); b.disabled = false; }
  }
  return true;
}

// ---------------------------------------------------------------- delegated clicks inside the view
$('#view').addEventListener('click', async (e) => {
  const t = e.target;
  if (LOCAL && (await onClick(t))) return;
  if (LOCAL && (await localClick(t))) return;
  const likeB = t.closest('[data-like-id]');
  const row = t.closest('.row[data-ctx]');
  if (likeB && row) { const c = contexts.get(row.dataset.ctx); const trk = c?.tracks[+row.dataset.i]; if (trk) toggleLike(trk); return; }
  const gradeB = t.closest('[data-grade-id]');
  if (gradeB && row) { const trk = contexts.get(row.dataset.ctx)?.tracks[+row.dataset.i]; if (trk) gradePicker(gradeB, trk); return; }
  if (t.closest('[data-more]') && row) { const c = contexts.get(row.dataset.ctx); const trk = c?.tracks[+row.dataset.i]; if (trk) trackMenu(t.closest('[data-more]'), trk, row.dataset.ctx); return; }
  if (row && !t.closest('button')) { const c = contexts.get(row.dataset.ctx); if (c) { if (row.dataset.ctx === 'search') playWithRadio(c.tracks[+row.dataset.i]); else playContext(c.tracks, +row.dataset.i, c.source); } return; }

  // search results: tapping the cover/title plays, same as the ▶ button
  const disc = !t.closest('button') && t.closest('.discover-row');
  if (disc) { disc.querySelector('[data-listen], [data-yt-play], [data-yt-list], [data-play-track]')?.click(); return; }

  const b = t.closest('button, [data-new-playlist], [data-import-playlist]');
  if (!b) return;
  const d = b.dataset;
  if (d.gradeFilter !== undefined) { gradeFilter = +d.gradeFilter; route({ keepScroll: true }); return; }
  if (d.playAll) {
    const c = contexts.get(d.playAll);
    if (!c?.tracks.length) return;
    const prevMode = P.shuffle;
    if (d.mode) P.shuffle = d.mode;
    await playContext(c.tracks, -1, c.source);
    P.shuffle = d.mode ? d.mode : prevMode;
    emit('shuffle', P.shuffle);
  } else if (d.addAll !== undefined) { const c = contexts.get(d.addAll); if (c) playlistPicker(b, c.tracks); }
  else if (d.share) {
    const c = contexts.get(d.share);
    if (c?.album) shareList('album', { name: c.album.title, artist: c.album.artist.name, year: c.album.year, coverHash: c.album.coverHash }, c.tracks);
    else if (c?.playlist) shareList('playlist', { name: c.playlist.name, owner: c.playlist.owner?.username, covers: c.playlist.customCover ? c.playlist.covers : null }, c.tracks);
  }
  else if (d.radio !== undefined) { const t0 = current() ?? contexts.get('all')?.tracks[0]; if (t0) startRadio(t0); }
  else if (d.newPlaylist !== undefined) createPlaylistModal();
  else if (d.importPlaylist !== undefined) (PC ? localImportModal : importModal)(d.importPlaylist || '');
  else if (d.importSync) {
    b.disabled = true; b.textContent = tr('Sincronizando…');
    try { const r = await post(`/api/imports/${d.importSync}/sync`); toast(r.queued || r.existing ? tr`${r.queued} novas baixando • ${r.existing} já no acervo` : tr('Já está em dia')); route({ keepScroll: true }); }
    catch (err) { toast(err.message, 'error'); b.disabled = false; }
  } else if (d.importRetry) { const r = await post(`/api/imports/${d.importRetry}/retry`); toast(r.requeued === 1 ? tr('1 faixa de volta na fila') : tr`${r.requeued} faixas de volta na fila`); route({ keepScroll: true }); }
  else if (d.ingest) ingest({ deezerId: +d.ingest }, +d.ingest);
  else if (d.listen) {
    b.classList.add('busy-listen');
    try { const trk = await post('/api/remote', { deezerId: +d.listen }); await playWithRadio(trk); toast(tr('Tocando • semelhantes a seguir')); }
    catch (e) { toast(e.message, 'error'); } finally { b.classList.remove('busy-listen'); }
  }
  else if (d.ytPlay !== undefined || d.ytUrl) {
    const y = d.ytUrl ? { url: d.ytUrl } : ytResults[+d.ytPlay];
    b.classList.add('busy-listen'); toast(tr('Preparando a música…'));
    try { const trk = await post('/api/remote', { url: y.url, title: y.title, artist: y.artist, durationMs: y.durationMs || undefined }); await (d.ytUrl ? playContext([trk], 0, tr('DA INTERNET')) : playWithRadio(trk)); toast(tr('Tocando')); }
    catch (e) { toast(e.message, 'error'); } finally { b.classList.remove('busy-listen'); }
  }
  else if (d.ytList) {
    b.classList.add('busy-listen'); toast(tr('Carregando a playlist…'));
    try { const list = await api('/api/youtube/playlist?list=' + encodeURIComponent(d.ytList)); if (!list.length) toast(tr('Playlist vazia ou privada'), 'error'); else { await playContext(list, -1, `${tr('DA INTERNET')} • ${d.ytListName}`.toUpperCase()); toast(list.length === 1 ? tr('1 faixa na fila • streaming') : tr`${list.length} faixas na fila • streaming`); } }
    catch (e) { toast(e.message, 'error'); } finally { b.classList.remove('busy-listen'); }
  }
  else if (d.upload !== undefined) pickFiles(true);
  else if (d.localPlay !== undefined) pickFiles(false);
  else if (d.ingestUrl !== undefined) {
    modal(`<h2>${tr('Trazer por link')}</h2><form id="urlForm" class="form"><input type="url" name="url" placeholder="https://…" required>
      <div class="actions"><button type="button" class="btn-ghost" data-close>${tr('Cancelar')}</button><button class="btn-primary">${tr('Trazer')}</button></div></form>`, {
      onMount: (el, close) => $('#urlForm', el).addEventListener('submit', (ev) => { ev.preventDefault(); ingest({ url: new FormData(ev.target).get('url') }); close(); }),
    });
  } else if (d.playTrack) { const trk = await getTrack(+d.playTrack); playContext([trk], 0, tr('Caçar')); }
  else if (d.jamCreate !== undefined) createJam();
  else if (d.jamLeave !== undefined) leaveJam();
  else if (d.jamDequeue) send({ type: 'jam.dequeue', key: d.jamDequeue });
  else if (d.copy) { navigator.clipboard?.writeText(d.copy); toast(tr('Código copiado')); }
  else if (d.remote) remote(d.remote, { action: d.cmd });
  else if (d.transfer) transferTo(d.transfer);
  else if (d.blendInvite) { try { const r = await post('/api/blends', { userId: +d.blendInvite }); toast(r.status === 'active' ? tr('Blend criado') : tr('Convite de Blend enviado')); route({ keepScroll: true }); } catch (err) { toast(err.message, 'error'); } }
  else if (d.blendAccept) { await post(`/api/blends/${d.blendAccept}/accept`); toast(tr('Blend criado')); location.hash = `#/blend/${d.blendAccept}`; }
  else if (d.blendDecline) { await post(`/api/blends/${d.blendDecline}/decline`); route({ keepScroll: true }); }
  else if (d.blendLeave) { await api(`/api/blends/${d.blendLeave}`, { method: 'DELETE' }); toast(d.back ? tr('Blend desfeito') : tr('Convite cancelado')); if (d.back) location.hash = '#/station'; else route({ keepScroll: true }); }
  else if (d.blendSave) { const r = await post(`/api/blends/${d.blendSave}/save`); await refreshPlaylists(); toast(tr`Salvo: ${r.name}`); location.hash = `#/playlist/${r.playlistId}`; }
  else if (d.rewind) loadRewind(d.rewind);
  else if (d.exportRewind) exportRewind($('#rewind')._data, d.exportRewind);
  else if (d.scan !== undefined) { await post('/api/admin/scan'); toast(tr('Scan iniciado')); }
  else if (d.plDelete) { if (confirm(tr('Excluir esta playlist? Isso não pode ser desfeito.'))) { await api(`/api/playlists/${d.plDelete}`, { method: 'DELETE' }); await refreshPlaylists(); location.hash = '#/library/playlists'; } }
  else if (d.plEdit) {
    const p = contexts.get('pl')?.playlist;
    const SW = ['', '#E8B64C', '#E0457B', '#9B5DE5', '#3FA7D6', '#2EC4B6', '#59C36A', '#F2803A', '#E5484D', '#D9D9D9'];
    modal(`<h2>${tr('Editar playlist')}</h2><form id="plEdit" class="form">
      ${LOCAL ? '' : `<div class="pl-cover-edit"><span class="cover" id="plCov" style="${p.customCover ? `background-image:url('/api/covers/${p.covers[0]}/512')` : ''}"></span>
        <div><label class="btn-ghost rt-tech" style="cursor:pointer">${tr('Escolher capa')}<input type="file" accept="image/*" id="plCovIn" hidden></label>
        ${p.customCover ? `<button type="button" class="btn-ghost rt-tech" id="plCovRm">${tr('Usar capas das músicas')}</button>` : ''}</div></div>`}
      <input name="name" value="${esc(p.name)}" required maxlength="100" placeholder="${tr('Nome')}">
      <textarea name="description" maxlength="500" rows="3" placeholder="${tr('Descrição')}">${esc(p.description ?? '')}</textarea>
      <div class="pl-swatches">${SW.map((c) => `<label title="${c || tr('sem cor')}"><input type="radio" name="color" value="${c}" ${(p.color || '') === c ? 'checked' : ''}><span style="background:${c || 'var(--bg-surface)'}">${c ? '' : '∅'}</span></label>`).join('')}</div>
      ${LOCAL ? '' : `<label class="check"><input type="checkbox" name="collab" ${p.collaborative ? 'checked' : ''}> <span>${tr('Colaborativa')}</span></label>`}
      <p class="err" id="plErr"></p>
      <div class="actions"><button type="button" class="btn-ghost" data-close>${tr('Cancelar')}</button><button class="btn-primary">${tr('Salvar')}</button></div></form>`, {
      onMount: (el, close) => {
        $('#plCovIn', el)?.addEventListener('change', async (ev) => {
          const file = ev.target.files[0]; if (!file) return;
          const fd = new FormData(); fd.append('file', file);
          try {
            const r = await fetch(`/api/playlists/${p.id}/cover`, { method: 'POST', body: fd, headers: { Authorization: 'Bearer ' + S.token } });
            const j = await r.json(); if (!r.ok) throw new Error(j.error || r.statusText);
            $('#plCov', el).style.backgroundImage = `url('/api/covers/${j.coverHash}/512')`; toast(tr('Capa trocada')); refreshPlaylists(); route({ keepScroll: true });
          } catch (e) { $('#plErr', el).textContent = trMsg(e.message); }
        });
        $('#plCovRm', el)?.addEventListener('click', async () => { await api(`/api/playlists/${p.id}/cover`, { method: 'DELETE' }); $('#plCov', el).style.backgroundImage = ''; refreshPlaylists(); route({ keepScroll: true }); });
        $('#plEdit', el).addEventListener('submit', async (ev) => {
          ev.preventDefault(); const f = new FormData(ev.target);
          await api(`/api/playlists/${p.id}`, { method: 'PATCH', body: JSON.stringify({ name: f.get('name'), description: f.get('description'), ...(LOCAL ? {} : { collaborative: f.get('collab') === 'on' }), color: f.get('color') ?? '' }) });
          close(); refreshPlaylists(); route();
        });
      },
    });
  }
});
$('#view').addEventListener('change', async (e) => {
  const sel = e.target.closest('[data-pl-sort]');
  if (!sel || !sel.value) return;
  try { await post(`/api/playlists/${sel.dataset.plSort}/sort`, { by: sel.value }); toast(tr('Playlist reordenada')); route({ keepScroll: true }); }
  catch (err) { toast(err.message, 'error'); }
});
$('#view').addEventListener('contextmenu', (e) => {
  const row = e.target.closest('.row[data-ctx]');
  if (!row) return;
  const trk = contexts.get(row.dataset.ctx)?.tracks[+row.dataset.i];
  if (!trk) return;
  e.preventDefault();
  trackMenu(row.querySelector('[data-more]') ?? row, trk, row.dataset.ctx);
});
on('play-default', () => { const c = contexts.values().next().value; if (c?.tracks.length) playContext(c.tracks, 0, c.source); });

// ---------------------------------------------------------------- RizeTune Local (web): music from this device
const LIB = () => window.RM_LIB;
function localPickers(primary = true) {
  const folders = LIB().supportsFolders();
  return `<div class="actions">
      ${folders ? `<button class="${primary ? 'btn-primary' : 'btn-ghost rt-tech'}" data-local-folder>${tr('▣ Escolher pasta de músicas')}</button>` : ''}
      <label class="${folders || !primary ? 'btn-ghost rt-tech' : 'btn-primary'} file-btn">${tr('⇣ Importar arquivos')}<input type="file" multiple accept="audio/*,.mp3,.flac,.m4a,.aac,.ogg,.opus,.wav" data-local-files hidden></label>
      ${'webkitdirectory' in HTMLInputElement.prototype ? `<label class="btn-ghost rt-tech file-btn">${tr('⇣ Importar uma pasta')}<input type="file" webkitdirectory multiple data-local-files hidden></label>` : ''}
      <button class="btn-ghost rt-tech" data-local-install ${window.RM_INSTALL ? '' : 'hidden'}>${tr('⇩ Instalar como app')}</button>
    </div>`;
}
function localBanner() {
  const need = LIB().lib.needsPermission.map((id) => LIB().lib.sources.find((s) => s.id === id)).filter(Boolean);
  return need.length ? `<div class="import-card local-reconnect"><div class="import-head"><span class="rt-tech"><i class="rt-mark"></i> ${tr('Permissão da pasta')}</span></div>
    <p class="dim" style="margin:8px 0 0">${tr('O navegador pede para confirmar o acesso às suas músicas a cada sessão.')}</p>
    <div class="actions">${need.map((s) => `<button class="btn-primary" data-local-reconnect="${s.id}">${tr`▶ Permitir “${esc(LIB().sourceName(s))}”`}</button>`).join('')}</div></div>` : '';
}
function localWelcome(inline = false) {
  const folders = LIB().supportsFolders();
  return `${inline ? '' : chapter({ title: tr('Início'), kicker: PC ? tr('Edição local · sem servidor') : tr('Edição local · sem conta · sem servidor'), sub: tr('Sua rádio, suas músicas. Tudo fica neste aparelho.') })}
    <section class="panel-card local-welcome">
      <h3>${tr('Traga suas músicas')}</h3>
      <p class="dim">${folders
        ? tr('Escolha a pasta onde ficam suas músicas (MP3, FLAC, M4A, Opus, WAV). O RizeTune lê os arquivos direto dela — nada é copiado nem enviado para lugar nenhum.')
        : tr('Escolha os arquivos (ou uma pasta inteira). Eles ficam guardados só neste navegador, para tocar mesmo offline — nada é enviado para lugar nenhum.')}</p>
      ${localPickers()}
      <p class="rt-tech dim small"><i class="rt-mark"></i> ${tr('Capas, letras sincronizadas, ReplayGain, Smart Radio e Rize Recap, tudo no seu aparelho')}</p>
    </section>`;
}
async function localSettings() {
  const { lib, supportsFolders } = LIB();
  const prefs = (await api('/api/me/profile')).prefs || {};
  const n = (id) => lib.tracks.filter((t) => t.src === id).length;
  const est = await navigator.storage?.estimate?.().catch(() => null);
  const ear = await (await import('/local/listen.js')).state();
  const hours = Math.round(lib.tracks.reduce((s, t) => s + (t.durationMs || 0), 0) / 3600000);
  return `${chapter({ title: tr('Ajustes'), kicker: tr('Edição local'), sub: tr('Aparência, suas pastas, letras e backup.') })}
    <div class="stat-row">${[[tr('Faixas'), lib.tracks.length], [tr('Álbuns'), new Set(lib.tracks.map((t) => t.albumTitle + t.albumArtistName)).size], [tr('Artistas'), new Set(lib.tracks.map((t) => t.artistName)).size], [tr('Horas'), hours], ['Lossless', lib.tracks.filter((t) => t.lossless).length]]
      .map(([k, v]) => `<div class="stat"><b>${v}</b><span class="rt-tech">${k}</span></div>`).join('')}</div>
    <div class="station-grid">
      <section class="panel-card"><h3>${tr('Suas músicas')}</h3>
        ${lib.sources.length ? `<div class="local-sources">${lib.sources.map((s) => `<div class="local-src"><span class="meta"><span class="t1">${s.kind === 'folder' || s.kind === 'path' ? '▣' : s.kind === 'downloads' ? '⇩' : '⇣'} ${esc(LIB().sourceName(s))}</span>
          <span class="t2">${nTracks(n(s.id))}${lib.needsPermission.includes(s.id) ? ` · <b class="hot">${tr('precisa permitir')}</b>` : ''}</span></span>
          ${lib.needsPermission.includes(s.id) ? `<button class="btn-primary" data-local-reconnect="${s.id}">${tr('Permitir')}</button>` : ''}
          ${s.kind === 'downloads' ? `<button class="btn-ghost" data-on-dlopen>${tr('Abrir pasta')}</button>` : `<button class="btn-ghost" data-local-remove="${s.id}" aria-label="${tr`Remover ${esc(LIB().sourceName(s))}`}">${tr('Remover')}</button>`}</div>`).join('')}</div>` : `<p class="dim">${tr('Nenhuma pasta ainda.')}</p>`}
        ${localPickers(false)}
        ${lib.sources.length ? `<div class="actions"><button class="btn-ghost rt-tech" data-local-rescan>${tr('↻ Procurar músicas novas')}</button></div>` : ''}
        ${est ? `<p class="rt-tech dim small">${tr`Espaço do navegador: ${(est.usage / 1e9).toFixed(2)} GB usados`}${supportsFolders() ? ` ${tr('(pastas não ocupam espaço)')}` : ''}</p>` : ''}
      </section>
      ${customizeCard()}
      ${appearanceCard()}
      ${discordCard()}
      ${ytDiagCard()}
      <section class="panel-card"><h3>${tr('Letras')}</h3>
        <label class="check"><input type="checkbox" data-local-lyrics ${prefs.lyricsOff ? '' : 'checked'}> <span>${tr('Buscar letras sincronizadas na internet (LRCLIB)')}</span></label>
        <p class="dim small">${tr('Só o nome da música e do artista são enviados ao LRCLIB. Letras dentro dos arquivos sempre funcionam.')}</p>
        ${ear.able ? `<label class="check"><input type="checkbox" data-local-ear ${ear.on ? 'checked' : ''} ${ear.getting ? 'disabled' : ''}> <span>${tr('Ouvir as músicas para acertar a letra')}</span></label>
        <p class="dim small" data-ear-state>${ear.getting ? tr`Baixando o que falta para ouvir as músicas: ${ear.percent}%` : tr('Usado quando nada mais sabe o tempo da letra. Baixa 190 MB uma vez e leva cerca de um minuto por música, no próprio computador.')}</p>` : ''}</section>
      <section class="panel-card"><h3>Backup</h3>
        <p class="dim">${tr('Curtidas, playlists e histórico ficam neste navegador. Salve um backup para levar a outro aparelho.')}</p>
        <div class="actions"><button class="btn-ghost rt-tech" data-local-export>${tr('⇩ Salvar backup')}</button>
          <label class="btn-ghost rt-tech file-btn">${tr('⇧ Restaurar')}<input type="file" accept="application/json,.json" data-local-restore hidden></label></div></section>
    </div>
    <div data-ext-settings></div>
    <p class="rt-tech dim small" style="margin-top:22px"><i class="rt-mark"></i> ${tr('Funciona sem internet. Nada sai do seu aparelho.')}</p>`;
}
async function afterLibraryChange(msg) {
  await Promise.all([refreshLikes(), refreshPlaylists()]);
  if (msg) toast(msg);
  route({ keepScroll: true });
}
const inLibrary = (n) => (n === 1 ? tr('1 faixa no acervo') : tr`${n} faixas no acervo`);
async function localClick(t) {
  const L = LIB();
  try {
    if (t.closest('[data-local-install]') && window.RM_INSTALL) { window.RM_INSTALL.prompt(); return true; }
    if (t.closest('[data-local-folder]')) { const r = await L.addFolder(); await afterLibraryChange(inLibrary(r.total)); return true; }
    const rc = t.closest('[data-local-reconnect]');
    if (rc) { if (await L.reconnect(rc.dataset.localReconnect)) { await L.scan(); await afterLibraryChange(tr('Pasta liberada')); } return true; }
    if (t.closest('[data-local-rescan]')) { const r = await L.scan(); await afterLibraryChange(r.added ? (r.added === 1 ? tr('1 faixa nova ou alterada') : tr`${r.added} faixas novas ou alteradas`) : tr('Nada novo nas pastas')); return true; }
    const rm = t.closest('[data-local-remove]');
    if (rm) {
      const s = L.lib.sources.find((x) => x.id === rm.dataset.localRemove);
      if (!confirm(s.kind === 'import' ? tr('Apagar as músicas importadas deste navegador? (Os arquivos originais continuam onde estavam.)') : tr`Tirar a pasta “${s.name}” do RizeTune? (Os arquivos não são apagados.)`)) return true;
      await L.removeSource(s.id); await afterLibraryChange(tr('Removido')); return true;
    }
    if (t.closest('[data-local-export]')) {
      const a = document.createElement('a'); a.href = URL.createObjectURL(await L.exportBackup()); a.download = `rizetune-backup-${new Date().toISOString().slice(0, 10)}.json`; a.click();
      setTimeout(() => URL.revokeObjectURL(a.href), 2000); return true;
    }
  } catch (err) { if (err.name !== 'AbortError') toast(err.message, 'error'); return true; }
  return false;
}
$('#view').addEventListener('change', async (e) => {
  if (!LOCAL) return;
  const t = e.target;
  try {
    if (t.matches('[data-local-files]') && t.files.length) { const r = await LIB().importFiles(t.files); t.value = ''; await afterLibraryChange(inLibrary(r.total)); }
    if (t.matches('[data-local-restore]') && t.files[0]) {
      const text = await t.files[0].text(); t.value = '';
      try { await LIB().importBackup(text); }
      catch (err) {
        if (!err.partial || !confirm(`${trMsg(err.message)}\n\n${tr('Restaurar mesmo assim? Curtidas, notas e playlists das músicas que faltam serão perdidas.')}`)) throw err;
        await LIB().importBackup(text, { force: true });
      }
      await afterLibraryChange(tr('Backup restaurado'));
    }
    if (t.matches('[data-local-ear]')) {
      const L = await import('/local/listen.js');
      if (!t.checked) { await L.turnOff(); return; }
      t.disabled = true;
      const show = setInterval(async () => { const s = await L.state(), el = $('[data-ear-state]'); if (el && s.getting) el.textContent = tr`Baixando o que falta para ouvir as músicas: ${s.percent}%`; }, 1000);
      try { await L.turnOn(); toast(tr('Pronto: o app já pode ouvir as músicas')); } catch { t.checked = false; toast(tr('Não consegui baixar. Tente de novo em Ajustes › Letras.'), 'error'); }
      clearInterval(show); t.disabled = false; const el = $('[data-ear-state]'); if (el) el.textContent = tr('Usado quando nada mais sabe o tempo da letra. Baixa 190 MB uma vez e leva cerca de um minuto por música, no próprio computador.');
    }
    if (t.matches('[data-local-lyrics]')) await api('/api/me/profile', { method: 'PATCH', body: JSON.stringify({ prefs: { lyricsOff: !t.checked } }) });
  } catch (err) { toast(err.message, 'error'); }
});
if (LOCAL) {
  // scan progress pill
  const pill = document.createElement('div'); pill.className = 'local-scan rt-tech'; pill.hidden = true; document.body.append(pill);
  window.RM_READY.then(() => {
    LIB().onProgress((p) => {
      pill.hidden = !p;
      if (p) pill.textContent = p.total ? `${trMsg(p.phase)} ${p.done}/${p.total}${p.source ? ' • ' + p.source : ''}` : `${trMsg(p.phase)}…`;
    });
    // any scan (a finished download, a reconnected folder…) refreshes the open views and the Início signals
    LIB().onChange(() => emit('library-updated'));
  });
  // music dropped anywhere on the page
  addEventListener('dragover', (e) => { if (e.dataTransfer?.types?.includes('Files')) e.preventDefault(); });
  addEventListener('drop', async (e) => {
    if (!e.dataTransfer?.files?.length) return;
    e.preventDefault();
    // a dropped folder shows up in .files as one empty entry: walk it (the entries must be taken during the event)
    const entries = [...(e.dataTransfer.items ?? [])].filter((i) => i.kind === 'file').map((i) => i.webkitGetAsEntry?.()).filter(Boolean);
    const files = [...e.dataTransfer.files];
    try {
      const picked = entries.some((x) => x.isDirectory) ? await LIB().walkEntries(entries) : files;
      const r = await LIB().importFiles(picked); await afterLibraryChange(inLibrary(r.total));
    } catch (err) { toast(err.message, 'error'); }
  });
}

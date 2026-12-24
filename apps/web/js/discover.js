// Início (home) shelves and the Smart Shuffle strategy for the player. The ranking lives in recs.js / smartshuffle.js
// (pure, tested); this file fetches the signals, renders the shelves and wires clicks, keys and the online extras.
import { lang, tr } from './i18n.js';
import { $, $$, ICON, LOCAL, S, api, calm, coverAttrs, coverClass, emit, esc, menu, nTracks, on, toast } from './core.js';
import { P, addToQueue, current, playContext, playEndless, setOrderStrategy, setShuffle } from './player.js';
import { buildHome, buildTaste, shuffleWeight, savedArtists, suggestionsFor, topArtists } from './recs.js';
import { smartOrder, withSuggestions } from './smartshuffle.js';
import { gradeBadge, gradeInfo, gradeOf } from './grades.js';
import { createPlaylistModal, trackMenu } from './views.js';

// ---------------------------------------------------------------- signals (library + history), shared by home and shuffle
let sig = null;
async function signals(fresh = false) {
  if (!fresh && sig && Date.now() - sig.at < 30e3) return sig;
  const [tracks, hist] = await Promise.all([
    api(LOCAL ? '/api/tracks' : '/api/tracks?limit=5000').catch(() => []), // the server caps a page at 5000; the local edition has no cap
    api('/api/me/history?limit=5000').catch(() => null), // an older server without it: shelves fall back to /api/me/recent
  ]);
  sig = { at: Date.now(), tracks, events: hist?.events ?? [], hasHistory: !!hist };
  return sig;
}
on('library-updated', () => { sig = null; });
const taste = (s) => buildTaste({ tracks: s.tracks, events: s.events, likes: S.likes, grades: S.grades });

// ---------------------------------------------------------------- Smart Shuffle (player hook)
const SUGGEST_KEY = 'rt_smart_suggest';
export const suggestOn = () => localStorage.getItem(SUGGEST_KEY) !== '0';
const artistKey = (t) => t.artist?.id ?? t.artist?.name ?? '?';

setOrderStrategy(async (list, first) => {
  const s = await signals();
  const T = taste(s);
  // earlier suggestions stay out of a new order (unless one is playing right now)
  const own = [];
  list.forEach((t, i) => { if (!t.suggested || i === first) own.push(i); });
  const items = own.map((i) => { const t = list[i]; return { artist: artistKey(t), w: shuffleWeight(T.stats.get(t.id), S.likes.has(t.id), S.grades.get(t.id) ?? 0, T.now) }; });
  let order = smartOrder(items, { first: own.indexOf(first) });
  let add = [];
  if (suggestOn() && own.length >= 8 && !P.jam) {
    const mine = new Set(own.map((i) => list[i].id));
    const sugg = suggestionsFor(T, own.map((i) => list[i])).filter((t) => !mine.has(t.id));
    if (sugg.length) {
      const merged = withSuggestions(order, items, sugg.map((t) => ({ artist: artistKey(t) })), { every: 5, startAt: 3, max: 12 });
      const n = items.length, at = new Map();
      // a suggestion already in the list (from an earlier shuffle) is reused; new ones are appended
      const old = new Map(list.map((t, i) => [t.suggested ? t.id : null, i]));
      for (const i of merged) if (i >= n) {
        const t = sugg[i - n];
        if (old.has(t.id)) at.set(i, old.get(t.id));
        else { at.set(i, list.length + add.length); add.push({ ...t, suggested: true }); }
      }
      return { order: merged.map((i) => (i >= n ? at.get(i) : own[i])), add };
    }
  }
  return { order: order.map((i) => own[i]), add };
});

// "+ Sugestões" switch, shown in the queue panel while Smart Shuffle is on
function paintSuggestSwitch() {
  const meta = $('#queueMeta');
  if (!meta) return;
  let b = $('[data-sugg-toggle]');
  if (!b) {
    meta.insertAdjacentHTML('afterend', '<button type="button" class="sugg-toggle" data-sugg-toggle></button>');
    b = $('[data-sugg-toggle]');
    b.addEventListener('click', () => {
      localStorage.setItem(SUGGEST_KEY, suggestOn() ? '0' : '1');
      if (P.shuffle === 'smart' && P.list.length) setShuffle('smart', false);
      toast(suggestOn() ? tr('Smart Shuffle com sugestões') : tr('Smart Shuffle só com a lista'));
      paintSuggestSwitch();
    });
  }
  b.hidden = P.shuffle !== 'smart';
  b.setAttribute('aria-pressed', String(suggestOn()));
  b.textContent = suggestOn() ? tr('+ Sugestões') : tr('Sem sugestões');
  b.title = suggestOn() ? tr('Smart Shuffle mistura sugestões na fila. Toque para tocar só a lista') : tr('Toque para o Smart Shuffle misturar sugestões na fila');
}
on('shuffle', paintSuggestSwitch);
queueMicrotask(paintSuggestSwitch);

// ---------------------------------------------------------------- home data + markup
let lastHome = null;
const shelves = new Map(); // key → { kind, items, source }
const PLAY = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M8 5v14l11-7z" class="fill"/></svg>';

// PC app: Início also has discovery (songs from the internet the user doesn't have yet)
const NET = LOCAL && !!window.__TAURI__?.core?.invoke && (location.hostname === 'tauri.localhost' || location.protocol === 'tauri:');

export async function homeData() {
  const [s, net, saved, albums] = await Promise.all([
    signals(true),
    NET ? api('/api/local/net-history').catch(() => null) : null,
    NET ? api('/api/local/saved').catch(() => []) : [],
    api('/api/albums?limit=18').catch(() => []),
  ]);
  const recent = s.hasHistory ? [] : await api('/api/me/recent?limit=12').catch(() => []);
  // songs played from the internet count as listening too (they only join the taste, not the library)
  const home = buildHome({ tracks: net ? [...s.tracks, ...net.tracks] : s.tracks, events: net ? [...s.events, ...net.events] : s.events, likes: S.likes, grades: S.grades, saved });
  if (!s.hasHistory && recent.length) home.shelves.unshift({ key: 'continue', title: tr('Continue de onde parou'), kind: 'tracks', items: recent });
  return (lastHome = { tracks: s.tracks, albums, home: { ...home, saved } });
}

function trackCard(key, t, i) {
  const g = gradeOf(t.id);
  return `<div class="shelf-item" role="listitem">
    <button type="button" class="card dcard" data-dcard="${key}" data-i="${i}" aria-label="${tr`Tocar ${esc(t.title)}, de ${esc(t.artist.name)}`}">
      <span class="cover cover-md${coverClass(t.album.coverHash)}" ${coverAttrs(t.album.coverHash, 256)}>${g ? gradeBadge(g, ' on-cover') : ''}<i class="dcard-play">${PLAY}</i></span>
      <span class="cap"><span class="t1">${esc(t.title)}</span><span class="t2">${t.online ? `<span class="net-tag">Internet</span> ` : ''}${esc(t.artist.name)}</span></span>
    </button>
    <button type="button" class="dcard-more" data-dmore="${key}" data-i="${i}" aria-label="${tr`Mais opções para ${esc(t.title)}`}">${ICON.more}</button>
  </div>`;
}
function mixCover(tracks) {
  const covers = [...new Set(tracks.map((t) => t.album.coverHash).filter(Boolean))].slice(0, 4);
  return covers.length >= 4
    ? `<span class="cover cover-md mosaic">${covers.map((h) => `<i ${coverAttrs(h, 256)}></i>`).join('')}`
    : `<span class="cover cover-md${coverClass(covers[0])}" ${coverAttrs(covers[0], 256)}>`;
}
function mixCard(key, m, i) {
  return `<div class="shelf-item" role="listitem">
    <button type="button" class="card dcard mix" data-dcard="${key}" data-i="${i}" aria-label="${tr`Tocar ${esc(m.title)}: ${esc(m.sub)}`}">
      ${mixCover(m.tracks)}<span class="mix-tag">${m.daypart ? tr('Agora') : 'Mix'}</span><i class="dcard-play">${PLAY}</i></span>
      <span class="cap"><span class="t1">${esc(m.title)}</span><span class="t2">${esc(m.sub)} · ${nTracks(m.tracks.length)}</span></span>
    </button>
    <button type="button" class="dcard-more" data-dmore="${key}" data-i="${i}" aria-label="${tr`Mais opções para ${esc(m.title)}`}">${ICON.more}</button>
  </div>`;
}
function releaseCard(key, r, i) {
  const d = lang === 'en' ? new Date(`${r.date}T12:00`).toLocaleDateString(lang, { month: 'short', day: 'numeric' }) : r.date.split('-').reverse().slice(0, 2).join('/');
  return `<div class="shelf-item" role="listitem">
    <button type="button" class="card dcard" data-dcard="${key}" data-i="${i}" aria-label="${tr`Tocar ${esc(r.title)}, de ${esc(r.artist)}`}">
      <span class="cover cover-md${r.cover ? '' : ' empty'}" ${r.cover ? `style="background-image:url('${esc(r.cover)}')"` : ''}><i class="dcard-play">${PLAY}</i></span>
      <span class="cap"><span class="t1">${esc(r.title)}</span><span class="t2">${esc(r.artist)} · ${r.type === 'single' ? tr`single de ${d}` : r.type === 'ep' ? tr`EP de ${d}` : tr`álbum de ${d}`}</span></span>
    </button>
  </div>`;
}
const shelfHead = (key, title, sub, playable, extra = '') => `
  <div class="section-h shelf-h">
    <div class="shelf-title"><h2 id="sh-${key}">${esc(title)}</h2>${sub ? `<p class="shelf-sub">${esc(sub)}</p>` : ''}</div>
    <div class="shelf-tools">${extra}${playable ? `<button type="button" class="btn-ghost rt-tech shelf-play" data-dplay="${key}" aria-label="${tr`Tocar ${esc(title)}`}">${PLAY}${tr('Tocar')}</button>` : ''}
      <button type="button" class="ctl tiny shelf-nav" data-dscroll="-1" aria-label="${tr`Rolar ${esc(title)} para trás`}" disabled><svg viewBox="0 0 24 24"><path d="M15 5l-7 7 7 7"/></svg></button>
      <button type="button" class="ctl tiny shelf-nav" data-dscroll="1" aria-label="${tr`Rolar ${esc(title)} para a frente`}"><svg viewBox="0 0 24 24"><path d="M9 5l7 7-7 7"/></svg></button></div>
  </div>`;
const shelfHtml = (key, title, sub, cards, playable, extra) => `<section class="shelf" data-shelf="${key}" aria-labelledby="sh-${key}">
  ${shelfHead(key, title, sub, playable, extra)}<div class="shelf-row" role="list">${cards}</div></section>`;

function shelfMarkup(s) {
  const source = s.title;
  shelves.set(s.key, { kind: s.kind, items: s.items, source });
  if (s.kind === 'mixes') return shelfHtml(s.key, s.title, s.sub, s.items.map((m, i) => mixCard(s.key, m, i)).join(''), false);
  let sub = s.sub;
  if (s.key === 'grades') sub = tr`Suas notas ${gradeInfo(4).short} para cima`;
  return shelfHtml(s.key, s.title, sub, s.items.map((t, i) => trackCard(s.key, t, i)).join(''), true);
}

/** The shelves of Início (after the header). `cards` = the existing album / playlist renderers from views.js. */
export function homeShelves(d, { playlistCard, albumCard, playlists = [] }) {
  shelves.clear();
  const { home } = d;
  const pls = playlists.slice(0, 12), albums = d.albums;
  const libRows = `
    ${pls.length ? shelfHtml('playlists', tr('Suas playlists'), '', pls.map((p) => `<div class="shelf-item" role="listitem">${playlistCard(p)}</div>`).join(''), false, `<a href="#/library/playlists" class="rt-tech shelf-all">${tr('Ver tudo')}</a>`) : ''}
    ${albums.length ? shelfHtml('albums', tr('Adicionados recentemente'), '', albums.map((a) => `<div class="shelf-item" role="listitem">${albumCard(a)}</div>`).join(''), false, `<a href="#/library/albums" class="rt-tech shelf-all">${tr('Ver tudo')}</a>`) : ''}`;
  if (!d.tracks.length && !NET) {
    return `<div class="empty-state rt-tone"><p>${tr('Biblioteca vazia. Use <a href="#/search">Buscar</a> para trazer músicas para a rádio.')}</p></div>`;
  }
  const start = home.firstRun && d.tracks.length ? `<section class="panel-card home-start">
      <h3>${tr('Esta página aprende com você')}</h3>
      <p class="dim">${tr('Toque algumas músicas, curta as que gostar e dê notas. Depois de poucas faixas aparecem aqui seus mixes, as mais tocadas e o que vale redescobrir.')}</p>
      <div class="actions"><button class="btn-primary" data-play-all="all" data-mode="smart">${tr('Começar com Smart Shuffle')}</button><a class="btn-ghost rt-tech" href="#/search">${tr('Buscar uma música')}</a></div>
    </section>` : '';
  const parts = home.shelves.map(shelfMarkup);
  // online extras land in these slots once they arrive (PC app only)
  const simAt = home.shelves.findIndex((s) => s.key === 'similar');
  if (simAt < 0 && home.similarSeed) parts.splice(Math.min(parts.length, 3), 0, '<div data-online-slot="similar"></div>');
  parts.push('<div data-online-slot="releases"></div>');
  return `${NET ? discoverPanel() : ''}${start}${NET ? '<div data-online-slot="yt"></div>' : ''}${parts.join('')}${libRows}`;
}

// ---------------------------------------------------------------- discovery: play songs you don't have
const FAR = [tr('Bem perto'), tr('Um pouco mais longe'), tr('Qualquer estilo')];
const far = () => { try { return Math.min(2, Math.max(0, +localStorage.getItem('rt_far') || 0)); } catch { return 0; } };
// styles are kept by their key in STYLES (local/online.js); only the name on screen changes with the language
const styleName = (k) => (k === 'Eletrônica' ? tr('Eletrônica') : k);
/** P.source of a discovery queue: "Novidades" or "Novidades • Rock" (the dial finds its style by it). */
const newSource = (style) => (style ? tr`Novidades • ${styleName(style)}` : tr('Novidades'));
/** The first suggestion on screen (Kakugan's hero shows it while nothing plays). */
export const firstPick = () => disc?.items[0] ?? null;
/** Mark the style that is playing; in Sintonia the dial's needle goes to it. */
function paintDial(root = document) {
  const box = $('[data-dsc-genres]', root); if (!box?.children.length) return;
  const keys = $$('[data-dsc-genre]', box), at = current() ? keys.findIndex((b) => newSource(b.dataset.dscGenre) === P.source) : -1;
  keys.forEach((b, i) => b.setAttribute('aria-pressed', i === at));
  box.style.setProperty('--at', Math.max(0, at)); box.style.setProperty('--n', keys.length);
  const t = current();
  $('[data-dial-now]', root).textContent = styleName(keys[Math.max(0, at)].dataset.dscGenre) || tr('Seu gosto');
  $('[data-dial-sub]', root).textContent = at >= 0 && t ? tr`Tocando ${t.title}, de ${t.artist.name}` : tr('Escolha um estilo e a rádio começa');
}
on('queue', () => paintDial());
let disc = null; // { items, ctx: { seeds, genre, known, avoid } }; ctx is missing until the taste is worked out (ctxP)
let ctxP = null, waiting = null; // waiting: { far, items } found in the background, for the next opening or "Trocar sugestões"
const ctxOf = async (d = disc) => (d.ctx ??= await ctxP);
const skeleton = (n) => Array.from({ length: n }, () => '<div class="shelf-item dsc-wait" aria-hidden="true"><span class="card"><span class="cover cover-md"></span><span class="cap"><span class="t1">&nbsp;</span><span class="t2">&nbsp;</span></span></span></div>').join('');
function discoverPanel() {
  return `<section class="shelf dsc" data-shelf="discover" aria-labelledby="sh-discover">
    <div class="dsc-head">
      <div class="shelf-title"><h2 id="sh-discover">${tr('Conheça músicas novas')}</h2><p class="shelf-sub" data-dsc-why aria-live="polite">${tr('Procurando o que você ainda não ouviu')}</p></div>
      <div class="actions"><button type="button" class="btn-primary" data-dsc-play disabled>${tr('Tocar novidades')}</button><button type="button" class="btn-ghost rt-tech" data-dsc-more disabled>${tr('Trocar sugestões')}</button></div>
    </div>
    <div class="shelf-row" role="list" data-dsc-row>${skeleton(6)}</div>
    <div class="dsc-by"><p class="shelf-sub" id="dsc-by">${tr('Ou escolha um estilo para tocar')}</p>
      <p class="dial-now" aria-hidden="true"><b data-dial-now>${tr('Seu gosto')}</b><span data-dial-sub></span></p>
      <div class="chips dsc-genres" role="group" aria-labelledby="dsc-by" data-dsc-genres></div></div>
    <label class="dsc-far"><span>${tr('Distância do seu gosto')}</span><input type="range" min="0" max="2" step="1" value="${far()}" data-dsc-far aria-valuetext="${FAR[far()]}"><output data-dsc-far-out>${FAR[far()]}</output></label>
  </section>`;
}
const listNames = (l) => (l.length < 2 ? l.join('') : tr`${l.slice(0, -1).join(', ')} e ${l.at(-1)}`);
async function discoverContext(home, net) {
  const [known, yt] = await Promise.all([api('/api/local/known').catch(() => ({ keys: [] })), net.ytTaste()]);
  const T = home.taste;
  const { seedArtists } = await import('/local/taste.js');
  return {
    yt, known: new Set(known.keys), seeds: seedArtists(topArtists(T, 12).map((a) => a.name), yt?.artists ?? [], savedArtists(home.saved ?? [])),
    avoid: new Set([...T.artists.values()].filter((a) => a.plays >= 2 && a.skips / a.plays > 0.6).map((a) => net.artistKey(a.name))), // skipped every time: not again
  };
}
/** Put suggestions on the shelf, ready to play. */
function showPicks(box, net, items) {
  const row = $('[data-dsc-row]', box);
  shelves.set('discover', { kind: 'tracks', items, source: newSource() });
  row.innerHTML = items.map((t, i) => trackCard('discover', t, i)).join('');
  row.scrollLeft = 0;
  const via = [...new Set(items.map((t) => t.via).filter(Boolean))].slice(0, 3);
  emit('picks');
  $('[data-dsc-why]', box).textContent = far() === 2 ? tr('De estilos variados, fora do que você costuma ouvir') : via.length ? tr`Artistas próximos de ${listNames(via)}, sem repetir o que você já tem` : tr('O que está em alta agora. Ouça e curta algumas para as sugestões ficarem com a sua cara');
  $('[data-dsc-play]', box).disabled = $('[data-dsc-more]', box).disabled = false;
  bindDiscoverRow(box);
  net.warm(net.wantOf(items[0].id));
}
/** Looks for the next suggestions while these are on screen: the next opening starts with them. */
async function findNext(net, ctx) {
  const f = far();
  try {
    const shown = (disc?.items ?? []).map((t) => net.songKey(t.artist.name, t.title));
    const items = await net.discover({ ...ctx, far: f, n: 12, known: new Set([...ctx.known, ...shown]) });
    if (items.length < 6) return;
    waiting = { far: f, items }; await net.keepPicks(f, items);
  } catch (e) { console.warn('próximas novidades', e); }
}
async function fillDiscover(root, net, ctx) {
  const box = $('[data-shelf="discover"]', root), row = box && $('[data-dsc-row]', box);
  if (!box) return;
  const [more, why] = ['[data-dsc-more]', '[data-dsc-why]'].map((q) => $(q, box));
  if (waiting?.far === far()) { // already found
    const { items } = waiting; waiting = null;
    disc = { items, ctx }; showPicks(box, net, items); findNext(net, ctx);
    return;
  }
  more.disabled = true;
  try {
    const items = await net.discover({ ...ctx, far: far(), n: 12 });
    if (!box.isConnected) return;
    if (!items.length) throw new Error('nada novo por aqui agora');
    disc = { items, ctx };
    showPicks(box, net, items);
    findNext(net, ctx);
  } catch (e) {
    if (!box.isConnected) return;
    if (!disc || !row.querySelector('[data-dcard]')) row.innerHTML = '';
    console.warn('novidades', e);
    why.textContent = tr('Não consegui buscar novidades agora. Confira a internet e tente de novo'); // the last ones stay on screen
    more.disabled = false; more.textContent = tr('Tentar de novo');
    return;
  }
  more.textContent = tr('Trocar sugestões');
}
const bindDiscoverRow = (box) => { const r = $('.shelf-row', box); if (r) r.tabIndex = -1; };
/** From song i on, then more of the same kind for as long as the user listens. */
function playDiscover(i = 0, d = disc) {
  if (!d?.items.length) return;
  const heardNow = new Set();
  return playEndless(d.items.slice(i), newSource(d.genre), async (sofar) => {
    const net = await onlineMod(), ctx = await ctxOf(d);
    sofar.forEach((t) => heardNow.add(net.songKey(t.artist.name, t.title)));
    return net.discover({ ...ctx, far: d.genre ? 0 : far(), known: new Set([...ctx.known, ...heardNow]), n: 8 });
  });
}
async function playGenre(btn) {
  if (btn.getAttribute('aria-busy') === 'true' || !disc) return;
  if (!btn.dataset.dscGenre) return playDiscover(0); // Seu gosto
  btn.setAttribute('aria-busy', 'true');
  try {
    const net = await onlineMod(), base = await ctxOf(), ctx = { ...base, seeds: [], style: btn.dataset.dscGenre,
      avoid: new Set([...base.avoid, ...base.seeds.map((s) => net.artistKey(s.name))]) }; // a style's big names are often the user's own
    const items = await net.discover({ ...ctx, n: 12 });
    if (!items.length) throw new Error('nada novo nesse estilo agora');
    await playDiscover(0, { items, ctx, genre: btn.dataset.dscGenre });
  } catch (e) { console.warn('novidades', e); toast(tr`Não consegui buscar ${styleName(btn.dataset.dscGenre)} agora. Confira a internet e tente de novo`, 'error'); } finally { btn.removeAttribute('aria-busy'); }
}

// ---------------------------------------------------------------- interactions
async function playShelf(key, i = -1) {
  const s = shelves.get(key);
  if (!s) return;
  if (s.kind === 'mixes') { const m = s.items[i]; return playContext(m.tracks, -1, `Mix • ${m.title}`); }
  if (s.kind === 'releases') {
    const r = s.items[i];
    try { const tracks = await (await onlineMod()).albumTracks(r.id); if (tracks.length) playContext(tracks, 0, `${r.type === 'single' ? 'Single' : tr('Álbum')} • ${r.title}`); }
    catch (e) { toast(e.message, 'error'); }
    return;
  }
  if (key === 'discover') return playDiscover(Math.max(0, i));
  return playContext(s.items, i, s.source);
}
function moreMenu(btn) {
  const s = shelves.get(btn.dataset.dmore), i = +btn.dataset.i;
  if (!s) return;
  if (s.kind !== 'mixes') return trackMenu(btn, s.items[i], 'home');
  const m = s.items[i];
  menu(btn, [
    { label: tr('Tocar'), icon: ICON.radio, action: () => playShelf(btn.dataset.dmore, i) },
    { label: tr('Adicionar à fila'), icon: ICON.queue, action: () => addToQueue(m.tracks) },
    { label: tr('Salvar como playlist…'), icon: ICON.plus, action: () => createPlaylistModal(m.tracks.map((t) => t.id)) },
  ]);
}
document.addEventListener('click', (e) => {
  const t = e.target;
  if (!(t instanceof Element) || !t.closest('#view')) return;
  const card = t.closest('[data-dcard]');
  if (card) return void playShelf(card.dataset.dcard, +card.dataset.i);
  if (t.closest('[data-dsc-play]')) return void playDiscover(0);
  const genre = t.closest('[data-dsc-genre]');
  if (genre) return void playGenre(genre);
  if (t.closest('[data-dsc-more]')) return void onlineMod().then(async (net) => (disc ? fillDiscover($('#view'), net, await ctxOf()) : mountOnline($('#view'), lastHome.home)));
  const play = t.closest('[data-dplay]');
  if (play) return void playShelf(play.dataset.dplay, -1);
  const more = t.closest('[data-dmore]');
  if (more) return moreMenu(more);
  const nav = t.closest('[data-dscroll]');
  if (nav) {
    const row = nav.closest('.shelf')?.querySelector('.shelf-row');
    row?.scrollBy({ left: +nav.dataset.dscroll * row.clientWidth * 0.85, behavior: calm() ? 'auto' : 'smooth' });
  }
});
// a card under the mouse for a moment, or being pressed: its song gets ready, so the click plays at once
let hoverT;
const warmCard = (card) => { const s = shelves.get(card.dataset.dcard), t = s?.kind === 'tracks' && s.items[+card.dataset.i]; if (t?.online) onlineMod().then((net) => { const w = net.wantOf(t.id); if (w) net.warm(w, true); }); };
for (const [ev, wait] of [['pointerover', 140], ['pointerdown', 0]]) document.addEventListener(ev, (e) => {
  clearTimeout(hoverT);
  const card = NET && e.target instanceof Element && e.target.closest('#view [data-dcard]');
  if (card) hoverT = setTimeout(warmCard, wait, card);
}, { passive: true });
let farT;
document.addEventListener('input', (e) => {
  if (!e.target.matches?.('[data-dsc-far]')) return;
  const v = +e.target.value;
  try { localStorage.setItem('rt_far', v); } catch { /* private mode */ }
  e.target.setAttribute('aria-valuetext', FAR[v]); $('[data-dsc-far-out]').textContent = FAR[v];
  clearTimeout(farT); farT = setTimeout(() => { if (disc) onlineMod().then(async (net) => fillDiscover($('#view'), net, await ctxOf())); }, 400);
});
// right-click / long-press on a card = its menu
document.addEventListener('contextmenu', (e) => {
  const card = e.target instanceof Element && e.target.closest('#view [data-dcard]');
  const more = card?.parentElement.querySelector('[data-dmore]');
  if (!more) return;
  e.preventDefault(); moreMenu(more);
});
// arrow keys move along a shelf; Home / End jump to its ends
document.addEventListener('keydown', (e) => {
  const card = e.target instanceof Element && e.target.closest('#view .shelf-row .card');
  if (!card || !['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(e.key)) return;
  const cards = $$('.card', card.closest('.shelf-row'));
  const k = cards.indexOf(card);
  const next = cards[e.key === 'Home' ? 0 : e.key === 'End' ? cards.length - 1 : Math.max(0, Math.min(cards.length - 1, k + (e.key === 'ArrowRight' ? 1 : -1)))];
  if (!next || next === card) return;
  e.preventDefault();
  next.focus({ preventScroll: true });
  next.scrollIntoView({ block: 'nearest', inline: 'nearest', behavior: calm() ? 'auto' : 'smooth' });
});
function bindRow(sec) {
  const row = $('.shelf-row', sec), [back, fwd] = $$('[data-dscroll]', sec);
  if (!row || !back) return;
  const paint = () => {
    back.disabled = row.scrollLeft < 4;
    fwd.disabled = row.scrollLeft + row.clientWidth >= row.scrollWidth - 4;
    sec.classList.toggle('fits', back.disabled && fwd.disabled);
  };
  row.addEventListener('scroll', paint, { passive: true });
  requestAnimationFrame(paint);
}

// ---------------------------------------------------------------- online extras (PC app, connected): Deezer neighbours and new releases
let onMod;
const onlineMod = () => (onMod ??= import('/local/online.js'));
const memo = new Map(); // per session: the catalog is asked once
const once = (k, fn) => { if (!memo.has(k)) memo.set(k, fn().catch(() => { memo.delete(k); return []; })); return memo.get(k); };

async function mountOnline(root, home) {
  if (!NET) return;
  const net = await onlineMod().catch(() => null);
  if (!net?.ONLINE) return;
  const alive = () => root.isConnected;
  const genres = $('[data-dsc-genres]', root);
  if (genres) genres.innerHTML = ['', ...Object.keys(net.STYLES)].map((name) => `<button type="button" class="chip" data-dsc-genre="${esc(name)}">${esc(styleName(name) || tr('Seu gosto'))}</button>`).join('') + '<i class="dial-needle" aria-hidden="true"></i>';
  paintDial(root);
  ctxP = discoverContext(home, net);
  ctxP.catch(() => {});
  // the ones found last time are on screen at once; the account and the catalogue are asked behind them
  const box = $('[data-shelf="discover"]', root);
  const kept = waiting?.far === far() ? waiting.items : await api('/api/local/known').then((k) => net.keptPicks(far(), new Set(k.keys))).catch(() => []);
  if (!alive()) return;
  const quick = kept.length >= 6;
  if (quick) { waiting = null; disc = { items: kept, ctx: null }; showPicks(box, net, kept); }
  const ctx = await ctxP;
  if (!alive()) return;
  if (quick) { disc.ctx ??= ctx; findNext(net, ctx); } else disc = { items: [], ctx };
  const slotYt = $('[data-online-slot="yt"]', root);
  if (slotYt && ctx.yt?.songs.length >= 4) {
    const items = ctx.yt.songs.slice(0, 24).map((w) => net.dto(w));
    shelves.set('yt', { kind: 'tracks', items, source: tr('Da sua conta') });
    slotYt.outerHTML = shelfHtml('yt', tr('Da sua conta'), tr('As músicas que você mais ouve e curte por lá'), items.map((t, i) => trackCard('yt', t, i)).join(''), true);
    bindRow($('[data-shelf="yt"]', root));
  }
  if (!quick) await fillDiscover(root, net, ctx);
  const seed = home.similarSeed;
  if (seed) {
    const items = await once(`rel:${seed.name}`, () => net.relatedTop(seed.name));
    if (items.length && alive()) {
      const local = shelves.get('similar');
      if (local) { // add to the shelf from the library, marked "Internet"
        const base = local.items.length;
        local.items = [...local.items, ...items];
        $('[data-shelf="similar"] .shelf-row', root)?.insertAdjacentHTML('beforeend', items.map((t, k) => trackCard('similar', t, base + k)).join(''));
        bindRow($('[data-shelf="similar"]', root));
      } else {
        const slot = $('[data-online-slot="similar"]', root);
        if (slot) {
          shelves.set('similar', { kind: 'tracks', items, source: tr`Parecido com ${seed.name}` });
          slot.outerHTML = shelfHtml('similar', tr`Parecido com ${seed.name}`, tr('Da internet, perto do que você tem ouvido'), items.map((t, k) => trackCard('similar', t, k)).join(''), true);
          bindRow($('[data-shelf="similar"]', root));
        }
      }
    }
  }
  const favs = (home.favourites.length ? home.favourites : ctx.seeds.map((s) => s.name)).slice(0, 5);
  if (!favs.length || !alive()) return;
  const rel = await once(`new:${favs.join('|')}`, () => net.newReleases(favs));
  const slot = $('[data-online-slot="releases"]', root);
  if (!rel.length || !slot || !alive()) return;
  shelves.set('releases', { kind: 'releases', items: rel.slice(0, 16) });
  slot.outerHTML = shelfHtml('releases', tr('Novidades dos seus artistas'), tr('Lançamentos dos últimos meses, da internet'), rel.slice(0, 16).map((r, i) => releaseCard('releases', r, i)).join(''), false);
  bindRow($('[data-shelf="releases"]', root));
}

/** After Início is on screen: scroll buttons, then the online shelves in the background. */
export function mountHome(root, d = lastHome) {
  $$('.shelf', root).forEach(bindRow);
  if (d?.home) mountOnline(root, d.home).catch((e) => console.warn('início online', e));
}

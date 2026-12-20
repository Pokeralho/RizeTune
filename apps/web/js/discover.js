// Início (home) shelves and the Smart Shuffle strategy for the player. The ranking lives in recs.js / smartshuffle.js
// (pure, tested); this file fetches the signals, renders the shelves and wires clicks, keys and the online extras.
import { $, $$, ICON, LOCAL, S, api, calm, coverAttrs, coverClass, esc, menu, on, toast } from './core.js';
import { P, addToQueue, playContext, setOrderStrategy, setShuffle } from './player.js';
import { buildHome, buildTaste, shuffleWeight, suggestionsFor } from './recs.js';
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
      toast(suggestOn() ? 'Smart Shuffle com sugestões' : 'Smart Shuffle só com a lista');
      paintSuggestSwitch();
    });
  }
  b.hidden = P.shuffle !== 'smart';
  b.setAttribute('aria-pressed', String(suggestOn()));
  b.textContent = suggestOn() ? '+ Sugestões' : 'Sem sugestões';
  b.title = suggestOn() ? 'Smart Shuffle mistura sugestões na fila. Toque para tocar só a lista' : 'Toque para o Smart Shuffle misturar sugestões na fila';
}
on('shuffle', paintSuggestSwitch);
queueMicrotask(paintSuggestSwitch);

// ---------------------------------------------------------------- home data + markup
let lastHome = null;
const shelves = new Map(); // key → { kind, items, source }
const PLAY = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M8 5v14l11-7z" class="fill"/></svg>';

export async function homeData() {
  const s = await signals(true);
  const [albums, recent] = await Promise.all([
    api('/api/albums?limit=18').catch(() => []),
    s.hasHistory ? [] : api('/api/me/recent?limit=12').catch(() => []),
  ]);
  const home = buildHome({ tracks: s.tracks, events: s.events, likes: S.likes, grades: S.grades });
  if (!s.hasHistory && recent.length) home.shelves.unshift({ key: 'continue', title: 'Continue de onde parou', kind: 'tracks', items: recent });
  return (lastHome = { tracks: s.tracks, albums, home });
}

const plural = (n, one, many) => `${n} ${n === 1 ? one : many}`;
function trackCard(key, t, i) {
  const g = gradeOf(t.id);
  return `<div class="shelf-item" role="listitem">
    <button type="button" class="card dcard" data-dcard="${key}" data-i="${i}" aria-label="Tocar ${esc(t.title)}, de ${esc(t.artist.name)}">
      <span class="cover cover-md${coverClass(t.album.coverHash)}" ${coverAttrs(t.album.coverHash, 256)}>${g ? gradeBadge(g, ' on-cover') : ''}<i class="dcard-play">${PLAY}</i></span>
      <span class="cap"><span class="t1">${esc(t.title)}</span><span class="t2">${t.online ? '<span class="net-tag">Internet</span> ' : ''}${esc(t.artist.name)}</span></span>
    </button>
    <button type="button" class="dcard-more" data-dmore="${key}" data-i="${i}" aria-label="Mais opções para ${esc(t.title)}">${ICON.more}</button>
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
    <button type="button" class="card dcard mix" data-dcard="${key}" data-i="${i}" aria-label="Tocar ${esc(m.title)}: ${esc(m.sub)}">
      ${mixCover(m.tracks)}<span class="mix-tag">${m.daypart ? 'Agora' : 'Mix'}</span><i class="dcard-play">${PLAY}</i></span>
      <span class="cap"><span class="t1">${esc(m.title)}</span><span class="t2">${esc(m.sub)} · ${plural(m.tracks.length, 'faixa', 'faixas')}</span></span>
    </button>
    <button type="button" class="dcard-more" data-dmore="${key}" data-i="${i}" aria-label="Mais opções para ${esc(m.title)}">${ICON.more}</button>
  </div>`;
}
function releaseCard(key, r, i) {
  const d = r.date.split('-').reverse().slice(0, 2).join('/');
  return `<div class="shelf-item" role="listitem">
    <button type="button" class="card dcard" data-dcard="${key}" data-i="${i}" aria-label="Tocar ${esc(r.title)}, de ${esc(r.artist)}">
      <span class="cover cover-md${r.cover ? '' : ' empty'}" ${r.cover ? `style="background-image:url('${esc(r.cover)}')"` : ''}><i class="dcard-play">${PLAY}</i></span>
      <span class="cap"><span class="t1">${esc(r.title)}</span><span class="t2">${esc(r.artist)} · ${r.type === 'single' ? 'single' : r.type === 'ep' ? 'EP' : 'álbum'} de ${d}</span></span>
    </button>
  </div>`;
}
const shelfHead = (key, title, sub, playable, extra = '') => `
  <div class="section-h shelf-h">
    <div class="shelf-title"><h2 id="sh-${key}">${esc(title)}</h2>${sub ? `<p class="shelf-sub">${esc(sub)}</p>` : ''}</div>
    <div class="shelf-tools">${extra}${playable ? `<button type="button" class="btn-ghost rt-tech shelf-play" data-dplay="${key}" aria-label="Tocar ${esc(title)}">${PLAY}Tocar</button>` : ''}
      <button type="button" class="ctl tiny shelf-nav" data-dscroll="-1" aria-label="Rolar ${esc(title)} para trás" disabled><svg viewBox="0 0 24 24"><path d="M15 5l-7 7 7 7"/></svg></button>
      <button type="button" class="ctl tiny shelf-nav" data-dscroll="1" aria-label="Rolar ${esc(title)} para a frente"><svg viewBox="0 0 24 24"><path d="M9 5l7 7-7 7"/></svg></button></div>
  </div>`;
const shelfHtml = (key, title, sub, cards, playable, extra) => `<section class="shelf" data-shelf="${key}" aria-labelledby="sh-${key}">
  ${shelfHead(key, title, sub, playable, extra)}<div class="shelf-row" role="list">${cards}</div></section>`;

function shelfMarkup(s) {
  const source = s.title.toUpperCase();
  shelves.set(s.key, { kind: s.kind, items: s.items, source });
  if (s.kind === 'mixes') return shelfHtml(s.key, s.title, s.sub, s.items.map((m, i) => mixCard(s.key, m, i)).join(''), false);
  let sub = s.sub;
  if (s.key === 'grades') sub = `Suas notas ${gradeInfo(4).short} para cima`;
  return shelfHtml(s.key, s.title, sub, s.items.map((t, i) => trackCard(s.key, t, i)).join(''), true);
}

/** The shelves of Início (after the header). `cards` = the existing album / playlist renderers from views.js. */
export function homeShelves(d, { playlistCard, albumCard, playlists = [] }) {
  shelves.clear();
  const { home } = d;
  const pls = playlists.slice(0, 12), albums = d.albums;
  const libRows = `
    ${pls.length ? shelfHtml('playlists', 'Suas playlists', '', pls.map((p) => `<div class="shelf-item" role="listitem">${playlistCard(p)}</div>`).join(''), false, '<a href="#/library/playlists" class="rt-tech shelf-all">Ver tudo</a>') : ''}
    ${albums.length ? shelfHtml('albums', 'Adicionados recentemente', '', albums.map((a) => `<div class="shelf-item" role="listitem">${albumCard(a)}</div>`).join(''), false, '<a href="#/library/albums" class="rt-tech shelf-all">Ver tudo</a>') : ''}`;
  if (!d.tracks.length) {
    return `<div class="empty-state rt-tone"><p>Biblioteca vazia. Use <a href="#/search">Buscar</a> para trazer músicas para a rádio.</p></div>`;
  }
  const start = home.firstRun ? `<section class="panel-card home-start">
      <h3>Esta página aprende com você</h3>
      <p class="dim">Toque algumas músicas, curta as que gostar e dê notas. Depois de poucas faixas aparecem aqui seus mixes, as mais tocadas e o que vale redescobrir.</p>
      <div class="actions"><button class="btn-primary" data-play-all="all" data-mode="smart">Começar com Smart Shuffle</button><a class="btn-ghost rt-tech" href="#/search">Buscar uma música</a></div>
    </section>` : '';
  const parts = home.shelves.map(shelfMarkup);
  // online extras land in these slots once they arrive (PC app only)
  const simAt = home.shelves.findIndex((s) => s.key === 'similar');
  if (simAt < 0 && home.similarSeed) parts.splice(Math.min(parts.length, 3), 0, '<div data-online-slot="similar"></div>');
  parts.push('<div data-online-slot="releases"></div>');
  return `${start}${parts.join('')}${libRows}`;
}

// ---------------------------------------------------------------- interactions
async function playShelf(key, i = -1) {
  const s = shelves.get(key);
  if (!s) return;
  if (s.kind === 'mixes') { const m = s.items[i]; return playContext(m.tracks, -1, `MIX • ${m.title}`.toUpperCase()); }
  if (s.kind === 'releases') {
    const r = s.items[i];
    try { const tracks = await (await onlineMod()).albumTracks(r.id); if (tracks.length) playContext(tracks, 0, `${r.type === 'single' ? 'SINGLE' : 'ÁLBUM'} • ${r.title}`.toUpperCase()); }
    catch (e) { toast(e.message, 'error'); }
    return;
  }
  return playContext(s.items, i, s.source);
}
function moreMenu(btn) {
  const s = shelves.get(btn.dataset.dmore), i = +btn.dataset.i;
  if (!s) return;
  if (s.kind !== 'mixes') return trackMenu(btn, s.items[i], 'home');
  const m = s.items[i];
  menu(btn, [
    { label: 'Tocar', icon: ICON.radio, action: () => playShelf(btn.dataset.dmore, i) },
    { label: 'Adicionar à fila', icon: ICON.queue, action: () => addToQueue(m.tracks) },
    { label: 'Salvar como playlist…', icon: ICON.plus, action: () => createPlaylistModal(m.tracks.map((t) => t.id)) },
  ]);
}
document.addEventListener('click', (e) => {
  const t = e.target;
  if (!(t instanceof Element) || !t.closest('#view')) return;
  const card = t.closest('[data-dcard]');
  if (card) return void playShelf(card.dataset.dcard, +card.dataset.i);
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
  if (!LOCAL || !window.__TAURI__?.core || !navigator.onLine) return;
  const net = await onlineMod().catch(() => null);
  if (!net?.ONLINE) return;
  const alive = () => root.isConnected;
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
          shelves.set('similar', { kind: 'tracks', items, source: `PARECIDO COM ${seed.name}`.toUpperCase() });
          slot.outerHTML = shelfHtml('similar', `Parecido com ${seed.name}`, 'Da internet, perto do que você tem ouvido', items.map((t, k) => trackCard('similar', t, k)).join(''), true);
          bindRow($('[data-shelf="similar"]', root));
        }
      }
    }
  }
  const favs = home.favourites.slice(0, 5);
  if (!favs.length || !alive()) return;
  const rel = await once(`new:${favs.join('|')}`, () => net.newReleases(favs));
  const slot = $('[data-online-slot="releases"]', root);
  if (!rel.length || !slot || !alive()) return;
  shelves.set('releases', { kind: 'releases', items: rel.slice(0, 16) });
  slot.outerHTML = shelfHtml('releases', 'Novidades dos seus artistas', 'Lançamentos dos últimos meses, da internet', rel.slice(0, 16).map((r, i) => releaseCard('releases', r, i)).join(''), false);
  bindRow($('[data-shelf="releases"]', root));
}

/** After Início is on screen: scroll buttons, then the online shelves in the background. */
export function mountHome(root, d = lastHome) {
  $$('.shelf', root).forEach(bindRow);
  if (d?.home && d.tracks.length) mountOnline(root, d.home).catch((e) => console.warn('início online', e));
}

// RizeTune Local — PC app only: the internet half of the mobile edition, with no server.
//  • Deezer public catalog (clean title / artist / album / cover)  • YouTube search, playlists and Mix (yt-dlp in the app)
//  • ▶ listen now (streamed through the app's local proxy)  • ⇩ download into Music/RizeTune (shows up in the library as "Baixadas")
import { tr } from '../js/i18n.js';
import { keyedId, kv, lib, norm, onlineId, plainWant } from './library.js';
import { rank, friendly } from './match.js';
import { artistKey, artistsFrom, freshFrom, mix, pickWeighted, songKey, songsFrom } from './taste.js';

const T = window.__TAURI__;
export const ONLINE = !!T?.core?.invoke && (location.hostname === 'tauri.localhost' || location.protocol === 'tauri:');
const inv = (cmd, args) => T.core.invoke(cmd, args).catch((e) => { throw e instanceof Error ? e : new Error(String(e)); });

// ---------------------------------------------------------------- registry of songs that live on the internet
const reg = new Map(); // id (negative) → want { key, title, artist, album, durationMs, cover, thumb, deezerId, ytUrl }
export const isOnline = (id) => reg.has(id);
export function register(w) { const id = onlineId(w.key); reg.set(id, w); return id; }
export const wantOf = (id) => reg.get(id);
/** What gets saved with a like / grade / playlist entry: data only (IndexedDB can't clone promises). */
export const stored = (id) => (reg.has(id) ? plainWant(reg.get(id)) : null);
export { plainWant };
// per-song runtime state, kept off the want objects so they stay plain data: key → { r: candidates, s: { p, at } }
const rt = new Map();
const state = (w) => {
  let x = rt.get(w.key);
  if (!x) { x = { r: null, s: null }; rt.set(w.key, x); if (rt.size > 3000) rt.delete(rt.keys().next().value); }
  return x;
};
export function dto(w) {
  const id = register(w);
  return {
    id, title: w.title, trackNo: null, discNo: null, durationMs: w.durationMs || null,
    artist: { id: keyedId('ar', norm(w.artist)), name: w.artist }, album: { id: 0, title: w.album || tr('Da internet'), year: null, coverHash: w.cover ? 'url:' + w.cover : null },
    audio: { container: 'M4A', codec: 'AAC', lossless: false, bitrate: 128000, sampleRate: 44100, bitDepth: null, channels: 2 },
    replayGain: {}, genre: null, hasWaveform: false, lyrics: 'ok', remote: true, online: true, ytUrl: w.ytUrl ?? null,
  };
}

// ---------------------------------------------------------------- search
// Deezer's public API, fetched by the app (never as a <script> in the page). Deezer allows ~50 calls / 5 s: keep well under.
let dzNext = 0;
async function dz(path, tries = 3) {
  const wait = Math.max(0, dzNext - Date.now()); dzNext = Math.max(Date.now(), dzNext) + 130;
  if (wait) await new Promise((r) => setTimeout(r, wait));
  let j;
  try { j = await inv('dz_api', { path }); } catch (e) { if (tries > 1) { await new Promise((r) => setTimeout(r, 700)); return dz(path, tries - 1); } throw new Error(friendly(e).text); }
  if (j?.error) {
    if (j.error.code === 4 && tries > 1) { await new Promise((r) => setTimeout(r, 1500)); return dz(path, tries - 1); } // quota: wait and retry
    throw new Error(j.error.code === 4 ? 'o Deezer pediu uma pausa; tente de novo em instantes' : 'o catálogo do Deezer falhou');
  }
  return j;
}
export async function deezer(q) {
  const j = await dz(`search?limit=25&q=${encodeURIComponent(q)}`);
  return (j?.data ?? []).map((o) => ({
    key: 'dz:' + o.id, deezerId: o.id, title: o.title, artist: o.artist?.name ?? '', album: o.album?.title ?? '',
    durationMs: (o.duration || 0) * 1000, cover: o.album?.cover_xl || o.album?.cover_big || null, thumb: o.album?.cover_medium || null, explicit: !!o.explicit_lyrics,
  }));
}
const BAD_BITS = /\s*[([](official|oficial|clipe|video|vídeo|lyric|letra|audio|áudio|visualizer|hd|4k)[^)\]]*[)\]]/gi;
const KIND = /^(ac[uú]stico|acoustic|ao vivo|live)\s+|\s+(ac[uú]stico|acoustic|ao vivo|live)$/i;
/** "Acústico Fulano" on Fulano's channel → { name: "Fulano", kind: "Acústico" }; null when the name is the artist's. */
function ownName(artist, channel) {
  const kind = KIND.exec(artist)?.[0].trim(), name = artist.replace(KIND, '').trim(), glue = (s) => norm(s).replace(/[^\p{L}\p{N}]/gu, '');
  return kind && glue(name) && glue(String(channel || '').replace(/ - Topic$|VEVO$|\b(official|oficial|music|channel|canal)\b/gi, '')) === glue(name) ? { name, kind } : null;
}
/** "Artist - Title (Official Video)" → a clean want. */
export function wantFromYt(y) {
  const parts = y.title.split(/ [-–] /);
  const [artist, title] = parts.length >= 2 ? [parts[0].trim(), parts.slice(1).join(' - ').replace(BAD_BITS, '').trim()] : [String(y.channel || '').replace(/ - Topic$/, ''), y.title.replace(BAD_BITS, '').trim()];
  const own = ownName(artist, y.channel);
  if (own) return { ...wantFromYt({ ...y, title: `${own.name} - ${title} (${own.kind})` }) };
  return { key: 'yt:' + y.id, title: title || y.title, artist: artist || 'Internet', album: null, durationMs: y.durationMs || 0, cover: y.thumb, thumb: y.thumb, ytUrl: y.url };
}
export const youtube = (q) => inv('yt_search', { query: q, kind: 'videos' });
export const youtubePlaylists = (q) => inv('yt_search', { query: q, kind: 'playlists' });
export const playlistItems = (url, max = 200) => inv('yt_list', { url, max });

/** Uploads worth trying for a catalog song, best first (memoized per song: one search, shared by ▶, ⇩ and the radio). */
const candidates = (w) => (w.ytUrl ? Promise.resolve([w.ytUrl]) : uploads(w));
function uploads(w) {
  const st = state(w);
  if (st.r) return st.r;
  const r = youtube(`${w.artist} ${w.title}`).then((list) => {
    const urls = rank(w, list).map((y) => y.url);
    if (!urls.length) throw new Error('não achei uma versão confiável dessa música');
    return urls;
  });
  st.r = r;
  r.catch(() => { if (st.r === r) st.r = null; });
  return r;
}
const resolve = async (w) => w.ytUrl ?? (await candidates(w))[0];

// ---------------------------------------------------------------- playback
const urls = [];
const mime = (p) => (/\.m4a$/i.test(p) ? 'audio/mp4' : /\.(webm|opus)$/i.test(p) ? 'audio/webm' : /\.mp3$/i.test(p) ? 'audio/mpeg' : 'audio/*');
export async function readFile(path, name) {
  const buf = await inv('read_audio', { path });
  return new File([buf], name || path.split(/[\\/]/).pop(), { type: mime(path) });
}
/** fresh = the last link stopped working (expired / changed network): resolve it again instead of using the cache. */
export async function streamUrl(id, { fresh = false } = {}) {
  const w = reg.get(id);
  if (!w) throw new Error('faixa online expirou');
  const idx = await kv.get('dlIndex', {}), done = idx[w.key];
  if (done?.abs) { // already on the PC: play the file
    try { return await inv('file_url', { path: done.abs }); } catch {
      try { const u = URL.createObjectURL(await readFile(done.abs)); urls.push(u); while (urls.length > 4) URL.revokeObjectURL(urls.shift()); return u; }
      catch { delete idx[w.key]; await kv.set('dlIndex', idx); } // the file was deleted outside the app: stream it again
    }
  }
  if (fresh) state(w).s = null;
  direct++; // background warm-ups wait: the song being played gets the network and the CPU
  return prefetch(w, fresh).finally(() => { direct--; warmNext(); }); // streamed through the app's local proxy: starts after the first piece
}
const failed = new Map(); // key → time of a failed resolve (don't hammer YouTube for a dead video)
// YouTube challenged this network ("not a bot"): background warm-ups stop for a while, only what the user plays goes out
let botUntil = 0;
const BOT = /not a bot|sign in to confirm(?! your age)/i;
/** The app stopped asking for a while (online.rs): nothing in the background until it asks again. → yt_login_status */
async function rest() {
  const s = await inv('yt_login_status').catch(() => null);
  botUntil = Date.now() + Math.max(60, s ? s.rest ?? 0 : 600) * 1000;
  return s;
}
/** A song came through: the network is accepted again, and the downloads that waited go on. */
const accepted = () => { if (botUntil) { botUntil = 0; nextWait(); } };
/** Resolve a song's stream ahead of time (hover / first results), so ▶ starts at once. Shared with the real play. */
export function prefetch(w, fresh = false) {
  const st = state(w);
  if (st.s && Date.now() - st.s.at < 3 * 3600e3) return st.s.p;
  const p = (async () => {
    const list = await candidates(w);
    let last, acc = null;
    for (const url of list.slice(0, 3)) { // an age-restricted / removed upload: try the next best one
      try { const u = await inv('yt_stream', { url, fresh }); if (!w.ytUrl || w.ytUrl !== url) w.ytUrl = url; accepted(); return u; } catch (e) {
        last = e;
        if (BOT.test(String(e?.message ?? e))) { acc = await rest(); break; } // the network, not this upload
        if (!friendly(e).retry || w.key.startsWith('yt:')) break;
      }
    }
    throw new Error(friendly(last, acc?.ended ? 'ended' : acc?.loggedIn ? 'ok' : '').text);
  })();
  st.s = { p, at: Date.now() };
  p.catch(() => { if (st.s?.p === p) st.s = null; failed.set(w.key, Date.now()); });
  return p;
}
/** What YouTube's official player needs to play a song this network is refused (js/ytdeck.js): its page, the uploads to try, and where to find others. */
export async function embed(id) {
  const w = reg.get(id), { frame } = (w && await inv('yt_login_status')) || {};
  if (!frame) return null;
  const ids = (l) => l.map((u) => /[?&]v=([\w-]{11})/.exec(u)?.[1]).filter(Boolean).slice(0, 4);
  const first = ids(await candidates(w));
  return { frame, ids: first, more: w.ytUrl ? async () => ids(await uploads(w)).filter((v) => !first.includes(v)) : null };
}
let soft = 0, direct = 0; const softQ = [];
function warmNext() {
  while (soft < 2 && !direct && softQ.length) {
    const x = softQ.shift();
    if (rt.get(x.key)?.s) continue;
    soft++; prefetch(x).catch(() => {}).finally(() => { soft--; warmNext(); });
  }
}
/** What the video that plays says and when: { url, cap: { written, heard } } (cap null = no answer), or null when there is nothing to ask. */
export async function captions(id) {
  const url = reg.get(id)?.ytUrl;
  if (!ONLINE || !url || Date.now() < botUntil) return null;
  return { url, cap: await inv('yt_captions', { url }).catch(() => null) };
}
/** Whether the video that plays may have captions to ask for. */
export const canCaption = (id) => ONLINE && reg.has(id);
/** The user just signed in: what failed because of YouTube's block is worth trying again. */
export const unblock = () => { botUntil = waitUntil = 0; tasteFail = 0; failed.clear(); nextWait(); };
/** Background warm-up (2 at a time, never blocks a real ▶). hot = the mouse is on it. */
export function warm(w, hot = false) {
  if (!ONLINE || !w || rt.get(w.key)?.s || Date.now() - (failed.get(w.key) ?? 0) < 5 * 60e3) return;
  if (Date.now() < botUntil) return; // YouTube is challenging this network: no speculative requests (hover included)
  if (hot) { prefetch(w).catch(() => {}); return; }
  if (softQ.some((x) => x.key === w.key)) return;
  softQ.push(w);
  warmNext();
}
/** A new search: forget the old results' warm-ups. */
export const cancelWarm = () => { softQ.length = 0; };
/** YouTube's own Mix for a song (≈ the mobile app's "semelhantes"). */
export async function similar(seed) {
  const w = reg.get(seed.id) ?? { key: `seed:${norm(seed.artist?.name)}|${norm(seed.title)}`, title: seed.title, artist: seed.artist?.name ?? '', durationMs: seed.durationMs };
  const url = await resolve(w).catch(() => null);
  if (!url) return [];
  const vid = /[?&]v=([\w-]{11})/.exec(url)?.[1];
  if (!vid) return [];
  const r = await playlistItems(`https://www.youtube.com/watch?v=${vid}&list=RD${vid}`, 40);
  return r.items.filter((y) => y.id !== vid).map((y) => dto(wantFromYt(y)));
}

// ---------------------------------------------------------------- playlists from other platforms (no account, no key)
export const IMPORT_LINK = /(open\.spotify\.com\/(intl-[a-z-]+\/)?(playlist|album|track)\/|spotify:(playlist|album|track):|spotify\.(app\.)?link\/|deezer\.com\/([a-z]{2}\/)?(playlist|album)\/|link\.deezer\.com\/|deezer\.page\.link\/|music\.apple\.com\/[a-z]{2}\/(playlist|album)\/|youtube\.com\/\S*[?&]list=|youtu\.be\/\S*[?&]list=)/i;
export const sourceName = (u) => (/spotify/i.test(u) ? 'Spotify' : /deezer/i.test(u) ? 'Deezer' : /apple/i.test(u) ? 'Apple Music' : 'link');
const page = (url) => inv('web_page', { url });
const plain = (s) => String(s ?? '').replace(/ /g, ' ').replace(/\s+/g, ' ').trim();
const keyOf = (pfx, id, artist, title) => (id ? `${pfx}:${id}` : `q:${norm(artist)}|${norm(title)}`);
const want = (o) => ({ key: keyOf(o.pfx, o.id, o.artist, o.title), title: plain(o.title), artist: plain(o.artist) || '—', album: plain(o.album) || null, durationMs: o.durationMs || 0, cover: o.cover || null, thumb: o.thumb || o.cover || null, deezerId: o.deezerId ?? null });

const dzApi = (path) => dz(path);
const dzTrack = (t, al) => want({ pfx: 'dz', id: t.id, deezerId: t.id, title: t.title, artist: t.artist?.name, album: t.album?.title ?? al?.title, durationMs: (t.duration || 0) * 1000, cover: t.album?.cover_xl ?? al?.cover_xl, thumb: t.album?.cover_medium ?? al?.cover_medium });

async function fromDeezer(url, onProgress) {
  if (/link\.deezer\.com|deezer\.page\.link/i.test(url)) url = (await page(url)).url;
  const m = /deezer\.com\/(?:[a-z]{2}\/)?(playlist|album)\/(\d+)/i.exec(url);
  if (!m) throw new Error('link do Deezer não reconhecido');
  const [, kind, id] = m;
  const head = await dzApi(`${kind}/${id}`);
  const items = [];
  if (kind === 'album') items.push(...(head.tracks?.data ?? []).map((t) => dzTrack(t, head)));
  else for (let i = 0; i < 3000; i += 100) {
    const r = await dzApi(`playlist/${id}/tracks?index=${i}&limit=100`);
    items.push(...(r.data ?? []).map((t) => dzTrack(t)));
    onProgress?.(items.length, head.nb_tracks || 0);
    if (!r.next || !r.data?.length) break;
  }
  return { source: 'Deezer', title: head.title, cover: head.picture_xl ?? head.cover_xl ?? null, items };
}

async function spotifyEmbed(kind, id) {
  const { text } = await page(`https://open.spotify.com/embed/${kind}/${id}`);
  const m = /<script id="__NEXT_DATA__" type="application\/json">([\s\S]*?)<\/script>/.exec(text);
  const e = m && JSON.parse(m[1])?.props?.pageProps?.state?.data?.entity;
  if (!e) throw new Error('playlist do Spotify vazia ou privada');
  const list = e.trackList ?? (kind === 'track' ? [{ uri: e.uri, title: e.name ?? e.title, subtitle: (e.artists ?? []).map((a) => a.name).join(', '), duration: e.duration?.totalMilliseconds ?? e.duration }] : []);
  const cover = (e.coverArt?.sources ?? e.visualIdentity?.image ?? []).slice().sort((a, b) => (b.width ?? 0) - (a.width ?? 0))[0]?.url ?? null;
  return {
    source: 'Spotify', title: e.name ?? e.title ?? 'Spotify', cover,
    items: list.filter((t) => t.title).map((t) => want({ pfx: 'sp', id: t.uri?.split(':').pop(), title: t.title, artist: t.subtitle, album: kind === 'album' ? e.name : null, durationMs: typeof t.duration === 'number' ? t.duration : 0, cover: kind === 'album' ? cover : null })),
  };
}
async function fromSpotify(url, onProgress) {
  if (/spotify\.(app\.)?link\//i.test(url)) url = (await page(url)).url;
  const m = /open\.spotify\.com\/(?:intl-[a-z-]+\/)?(playlist|album|track)\/([A-Za-z0-9]+)|spotify:(playlist|album|track):([A-Za-z0-9]+)/.exec(url);
  if (!m) throw new Error('link do Spotify não reconhecido');
  const kind = m[1] ?? m[3], id = m[2] ?? m[4];
  const first = await spotifyEmbed(kind, id);
  if (kind !== 'playlist' || first.items.length < 100) return first;
  // the public embed stops at 100: read the whole playlist page in an off-screen window
  const off = await T.event.listen('sp-progress', (e) => onProgress?.(e.payload.n, e.payload.total));
  try {
    const r = JSON.parse(await inv('spotify_playlist', { id }));
    if (!r.items?.length || r.items.length <= first.items.length) return first;
    // fewer than the playlist has (the page stopped mid-way): import what was read and say so
    const truncated = r.total > r.items.length ? r.total : false;
    return { source: 'Spotify', title: r.name || first.title, cover: r.cover || first.cover, truncated, items: r.items.map((t) => want({ pfx: 'sp', id: t.id, title: t.title, artist: t.artist, album: t.album, durationMs: t.durationMs })) };
  } catch { return { ...first, truncated: true }; }
  finally { off(); }
}

async function fromApple(url) {
  const { text } = await page(url.split('?')[0]);
  const m = /<script type="application\/json" id="serialized-server-data">([\s\S]*?)<\/script>/.exec(text);
  const d = m && JSON.parse(m[1])?.data?.[0]?.data;
  if (!d?.sections) throw new Error('não consegui ler a página do Apple Music');
  const head = d.sections.find((s) => /Header/i.test(s.itemKind ?? ''))?.items?.[0] ?? {};
  const art = (a, n) => a?.dictionary?.url?.replace('{w}x{h}bb.{f}', `${n}x${n}bb.jpg`).replace('{w}', n).replace('{h}', n).replace('{f}', 'jpg') ?? null;
  const headArtist = (head.subtitleLinks ?? []).map((l) => l.title).join(', ');
  const isAlbum = /\/album\//.test(url);
  const items = d.sections.filter((s) => /track/i.test(s.itemKind ?? '') && !/Header|Footer/i.test(s.itemKind ?? '')).flatMap((s) => s.items ?? [])
    .filter((t) => t.title && t.contentDescriptor?.kind === 'song')
    .map((t) => want({ pfx: 'am', id: t.contentDescriptor?.identifiers?.storeAdamID, title: t.title, artist: (t.subtitleLinks ?? []).map((l) => l.title).join(', ') || (t.artistName ?? headArtist), album: isAlbum ? head.title : t.tertiaryLinks?.[0]?.title, durationMs: t.duration || 0, cover: art(t.artwork ?? head.artwork, 1000), thumb: art(t.artwork ?? head.artwork, 300) }));
  return { source: 'Apple Music', title: head.title || d.seoData?.ogTitle || 'Apple Music', cover: art(head.artwork, 1000), items };
}

/** Any supported playlist / album link → { source, title, cover, items: want[] }. */
export async function readLink(url, onProgress) {
  url = url.trim();
  if (/spotify/i.test(url)) return fromSpotify(url, onProgress);
  if (/deezer/i.test(url)) return fromDeezer(url, onProgress);
  if (/music\.apple\.com/i.test(url)) return fromApple(url);
  if (/youtu/i.test(url)) {
    const r = await playlistItems(url, 500);
    return { source: 'link', title: r.title, cover: r.items[0]?.thumb ?? null, items: r.items.map(wantFromYt) };
  }
  throw new Error('link não suportado — use Spotify, Deezer, Apple Music ou outra playlist pública');
}

/** Songs without a catalog cover (Spotify / YouTube): look them up on Deezer in the background for cover + album. */
export async function enrich(ws, onEach) {
  let i = 0;
  const one = async () => {
    while (i < ws.length) {
      const w = ws[i++];
      if (w.deezerId || (w.cover && !/ytimg/.test(w.cover))) continue;
      try {
        const nt = norm(w.title.replace(/\s*[([](feat|ft|with|com)\.?\s[^)\]]*[)\]]/gi, '')), na = norm(w.artist.split(',')[0]).split(' ')[0];
        const pick = (r) => (r.data ?? []).filter((t) => (norm(t.title).includes(nt) || nt.includes(norm(t.title))) && norm(t.artist?.name).includes(na) && (!w.durationMs || Math.abs(t.duration * 1000 - w.durationMs) < 25000)).sort((x, y) => Math.abs(x.duration * 1000 - w.durationMs) - Math.abs(y.duration * 1000 - w.durationMs))[0] ?? null;
        let hit = pick(await dzApi(`search?limit=8&q=${encodeURIComponent(`artist:"${w.artist.split(',')[0]}" track:"${w.title}"`)}`));
        if (!hit) hit = pick(await dzApi(`search?limit=8&q=${encodeURIComponent(`${w.artist.split(',')[0]} ${nt}`)}`));
        if (hit && (!w.durationMs || !hit.duration || Math.abs(hit.duration * 1000 - w.durationMs) < 25000)) {
          Object.assign(w, { cover: hit.album?.cover_xl ?? w.cover, thumb: hit.album?.cover_medium ?? w.thumb, album: w.album || hit.album?.title || null, deezerId: hit.id, durationMs: w.durationMs || hit.duration * 1000 });
          onEach?.(w);
        }
      } catch { /* keep going */ }
    }
  };
  await Promise.all([one(), one()]);
}

// ---------------------------------------------------------------- Início: neighbours and new releases of the artists you play
const artistIds = new Map(); // normalized name → Deezer artist id (or 0: not found)
async function dzArtist(name) {
  const k = norm(name);
  if (!artistIds.has(k)) {
    const hit = ((await dzApi(`search/artist?limit=3&q=${encodeURIComponent(name)}`))?.data ?? []).find((a) => norm(a.name) === k);
    artistIds.set(k, hit?.id ?? 0);
  }
  return artistIds.get(k);
}
/** Top songs of the artists Deezer relates to `name` (a few per artist). */
export async function relatedTop(name, { artists = 5, per = 2 } = {}) {
  const id = await dzArtist(name);
  if (!id) return [];
  const rel = ((await dzApi(`artist/${id}/related?limit=${artists}`))?.data ?? []).slice(0, artists);
  const out = [];
  for (const a of rel) out.push(...((await dzApi(`artist/${a.id}/top?limit=${per}`))?.data ?? []).slice(0, per).map((t) => dto(dzTrack(t))));
  return out;
}
// ---------------------------------------------------------------- discovery: songs the user doesn't have, from their own taste
export const useYtTaste = () => localStorage.getItem('rt_yt_taste') !== '0';
/** Forget what was read from the account (signed out, or switched off). */
export const forgetYtTaste = () => Promise.all([kv.set('ytTaste', null), kv.set('homePicks', null)]); // the suggestions came from it
const TASTE_TTL = 12 * 3600e3;
let tasteRun = null, tasteFail = 0;
/**
 * The user's music on YouTube: { at, artists: [{ name, w }], songs: want[] }, read from the signed-in account at most
 * twice a day and kept on this PC only. null = not signed in, switched off, or nothing read yet.
 */
export async function ytTaste() {
  if (!ONLINE || !useYtTaste()) return null;
  const kept = await kv.get('ytTaste', null);
  if ((kept && Date.now() - kept.at < TASTE_TTL) || Date.now() < botUntil || Date.now() - tasteFail < 30 * 60e3) return kept;
  tasteRun ??= (async () => {
    try {
      const acc = await inv('yt_login_status');
      if (!acc.loggedIn) return acc.ended ? kept : null; // the session ended: the suggestions stay as they were
      const r = await inv('yt_taste');
      const songs = songsFrom(r.history ?? [], r.liked ?? []);
      const t = { at: Date.now(), artists: artistsFrom(songs).slice(0, 60), songs: songs.sort((a, b) => b.w - a.w).slice(0, 80).map((s) => plainWant(wantFromYt(s.y))) };
      if (!useYtTaste()) return null; // switched off meanwhile
      await kv.set('ytTaste', t);
      return t;
    } catch (e) { tasteFail = Date.now(); console.warn('gosto do servidor de áudio', e); return kept; }
    finally { tasteRun = null; }
  })();
  return kept ?? tasteRun; // yesterday's answer does for now: Início never waits for the new one
}
/** Styles to start from without any history. Deezer answers every genre with the same artist list, so each style is a
 *  few artists that define it: discovery plays them and the ones the catalog relates to them. */
export const STYLES = {
  Pop: ['Dua Lipa', 'Harry Styles', 'Olivia Rodrigo', 'Bruno Mars', 'Lady Gaga', 'The Weeknd', 'Sabrina Carpenter'],
  Rock: ['Foo Fighters', 'Arctic Monkeys', 'Red Hot Chili Peppers', 'Queen', 'Nirvana', 'Royal Blood', 'The Strokes'],
  Rap: ['Kendrick Lamar', 'Tyler, The Creator', 'J. Cole', 'Eminem', 'Nas', 'Travis Scott', 'A$AP Rocky'],
  'Rap BR': ['Racionais MC\'s', 'Emicida', 'Djonga', 'BK\'', 'Matuê', 'Criolo', 'Baco Exu do Blues'],
  Eletrônica: ['Daft Punk', 'Justice', 'Fred again..', 'Deadmau5', 'Disclosure', 'The Chemical Brothers', 'Flume'],
  'R&B': ['SZA', 'Frank Ocean', 'Daniel Caesar', 'H.E.R.', 'Brent Faiyaz', 'Kali Uchis'],
  Sertanejo: ['Jorge & Mateus', 'Marília Mendonça', 'Henrique & Juliano', 'Ana Castela', 'Zé Neto & Cristiano'],
  Funk: ['Anitta', 'MC Hariel', 'MC Ryan SP', 'Ludmilla', 'Pedro Sampaio', 'MC Don Juan'],
  MPB: ['Djavan', 'Marisa Monte', 'Caetano Veloso', 'Gilberto Gil', 'Tim Bernardes', 'Liniker', 'Elis Regina'],
  Pagode: ['Ferrugem', 'Sorriso Maroto', 'Thiaguinho', 'Péricles', 'Grupo Menos É Mais', 'Exaltasamba'],
  Indie: ['Tame Impala', 'Mac DeMarco', 'The xx', 'Beach House', 'Phoebe Bridgers', 'Men I Trust'],
  Metal: ['Metallica', 'Slipknot', 'Gojira', 'Iron Maiden', 'System of a Down', 'Sepultura', 'Lamb Of God'],
  'J-pop e anime': ['YOASOBI', 'Ado', 'LiSA', 'Kenshi Yonezu', 'Aimer', 'King Gnu', 'RADWIMPS'],
  'K-pop': ['BTS', 'BLACKPINK', 'NewJeans', 'Stray Kids', 'TWICE', 'LE SSERAFIM'],
  Jazz: ['Miles Davis', 'John Coltrane', 'Chet Baker', 'Bill Evans', 'Robert Glasper', 'Kamasi Washington'],
};
const memoDz = new Map(); // the same artist comes up again as the queue grows
const dzList = async (path) => {
  if (!memoDz.has(path)) { memoDz.set(path, (await dzApi(path))?.data ?? []); if (memoDz.size > 400) memoDz.delete(memoDz.keys().next().value); }
  return memoDz.get(path);
};
/**
 * Songs that are new to the user. seeds = [{ name, w }] (their artists): the picks come from the artists close to them.
 * style = one of STYLES instead (its own artists are in too). With neither, what is popular now. known = Set of songKey; avoid = Set of artistKey.
 * far = 0 artists close to the seeds, 1 = the ones close to those, 2 = any style, whatever the seeds are.
 */
export async function discover({ seeds = [], style = '', known = new Set(), avoid = new Set(), far = 0, n = 12 } = {}) {
  let pool = [];
  if (far === 2 && !style) { // three styles at random, one well-known artist of each and who is around them
    const names = mix(Object.keys(STYLES).map((k) => ({ k }))).slice(0, 3).map((x) => x.k);
    seeds = names.map((k) => ({ name: mix(STYLES[k].map((name) => ({ name })))[0].name, w: 1 }));
  }
  const from = style ? STYLES[style].map((name) => ({ name, w: 1 })) : seeds;
  if (from.length) {
    const own = new Set(style ? [] : seeds.map((s) => artistKey(s.name)));
    pool.push(...(await Promise.all(pickWeighted(from, 3).map(async (s) => {
      const id = await dzArtist(s.name).catch(() => 0);
      if (!id) return [];
      const near = mix((await dzList(`artist/${id}/related?limit=20`).catch(() => [])).filter((a) => !own.has(artistKey(a.name)))).slice(0, n).map((a) => ({ ...a, via: s.name }));
      return style ? [{ id, name: s.name }, ...near] : near;
    }))).flat());
  }
  if (far === 1 && !style && pool.length) { // one step further: who is close to the artists close to yours
    const near = new Set([...seeds.map((s) => artistKey(s.name)), ...pool.map((a) => artistKey(a.name))]), next = [];
    for (const a of mix(pool).slice(0, 4)) {
      next.push(...mix((await dzList(`artist/${a.id}/related?limit=20`).catch(() => [])).filter((x) => !near.has(artistKey(x.name)))).slice(0, n).map((x) => ({ ...x, via: a.name })));
    }
    if (next.length >= 4) pool = next;
  }
  if (!pool.length) pool = await dzList('chart/0/artists?limit=100');
  const seen = new Set(avoid), artists = [];
  for (const a of mix(pool)) { const k = artistKey(a.name); if (!seen.has(k)) { seen.add(k); artists.push(a); } if (artists.length >= Math.ceil(n * 0.75)) break; }
  const tops = await Promise.all(artists.map((a) => dzList(`artist/${a.id}/top?limit=12`)
    .then((l) => l.map((t) => ({ ...dzTrack(t), via: a.via ?? null })), () => [])));
  if (artists.length && tops.every((t) => !t.length)) throw new Error('o catálogo do Deezer não respondeu');
  return freshFrom(tops, known, { per: 2, n }).map((w) => ({ ...dto(w), via: w.via }));
}
export { artistKey, songKey };
/** Início opens with the suggestions found last time (each opening looks for the next ones), without what was heard since. */
export async function keptPicks(far, known) {
  const k = await kv.get('homePicks', null);
  if (!k || k.far !== far || Date.now() - k.at > 14 * 86400e3) return [];
  return k.items.filter((w) => !known.has(songKey(w.artist, w.title))).map((w) => ({ ...dto(w), via: w.via }));
}
export const keepPicks = (far, items) => kv.set('homePicks', { at: Date.now(), far, items: items.map((t) => ({ ...plainWant(reg.get(t.id)), via: t.via ?? null })) });

/** Albums / singles the given artists released in the last `days` days, newest first. */
export async function newReleases(names, days = 120) {
  const since = Date.now() - days * 86400e3, out = [];
  for (const name of names) {
    const id = await dzArtist(name).catch(() => 0);
    if (!id) continue;
    for (const al of (await dzApi(`artist/${id}/albums?limit=12`).catch(() => null))?.data ?? []) {
      const at = Date.parse(al.release_date);
      if (at >= since && at <= Date.now() + 86400e3) out.push({ id: al.id, title: al.title, artist: name, date: al.release_date, type: al.record_type, cover: al.cover_xl || al.cover_big || null });
    }
  }
  return out.sort((a, b) => b.date.localeCompare(a.date));
}
/** The songs of a Deezer album, ready to play. */
export async function albumTracks(id) {
  const al = await dzApi(`album/${id}`);
  return (al?.tracks?.data ?? []).map((t) => dto(dzTrack(t, al)));
}

// ---------------------------------------------------------------- downloads → Music/RizeTune
export const progress = new Map(); // key → 0..1
const subs = new Set();
export const onProgress = (fn) => (subs.add(fn), () => subs.delete(fn));
const tell = () => subs.forEach((f) => { try { f(); } catch { /* view gone */ } });
if (ONLINE) T.event?.listen?.('yt-progress', (e) => { if (progress.has(e.payload.key)) { progress.set(e.payload.key, Math.min(0.97, e.payload.p)); tell(); } });

export async function downloaded() { return kv.get('dlIndex', {}); }
async function coverBlob(url) {
  if (!url) return null;
  try { return new Blob([await inv('fetch_image', { url })], { type: 'image/jpeg' }); } catch { return null; }
}
let dlRunning = 0, dlLast = 0, dlTimer = 0; const dlQueue = [];
const DL_GAP = 4000; // between one download and the next: a whole list at once is what gets a network refused
/** ⇩: queued (2 at a time, a few seconds apart), so a burst of clicks doesn't start dozens of downloads at once. `onWait(minutes)`:
 *  the network is refused now; the song stays in line and is tried again by itself. */
export function download(w, onDone, onWait) {
  if (progress.has(w.key)) return;
  const kept = waiting.delete(w.key); progress.set(w.key, 0); tell();
  dlQueue.push([w, onDone, onWait, kept]); asked.set(w.key, w); keepWaiting();
  pump();
}
function pump() {
  clearTimeout(dlTimer);
  while (dlRunning < 2 && dlQueue.length) {
    const gap = dlLast + DL_GAP - Date.now();
    if (gap > 0) { dlTimer = setTimeout(pump, gap); return; }
    const [w, onDone, onWait, kept] = dlQueue.shift();
    dlRunning++; dlLast = Date.now();
    fetchOne(w).then(() => { progress.delete(w.key); onDone?.(null, w); accepted(); }, async (e) => {
      const bot = BOT.test(String(e?.message ?? e));
      const away = !bot && kept && NO_ANSWER.test(friendly(e).text); // no internet right now doesn't take out of the line a song that was waiting
      if (bot) await rest();
      if (away) waitUntil = Date.now() + 15 * 60e3;
      if (bot || away) { waiting.set(w.key, [w, onDone]); progress.delete(w.key); if (bot) onWait?.(Math.ceil((botUntil - Date.now()) / 60e3)); }
      else { progress.delete(w.key); onDone?.(new Error(friendly(e).text), w); }
    }).finally(() => { dlRunning--; dlLast = Date.now(); progress.delete(w.key); asked.delete(w.key); tell(); keepWaiting(); nextWait(); pump(); });
  }
}
/** Downloads this network was refused: key → [want, onDone]. One of them is asked for when the rest ends; if it comes, the others follow. */
export const waiting = new Map();
let waitTimer = 0, waitUntil = 0;
const NO_ANSWER = /^sem internet|demorou/; // as `friendly` says it
const asked = new Map(); // key → want: queued or on the way. Closing the app now must not lose them either
const keepWaiting = () => kv.set('dlWait', [...asked.values(), ...[...waiting.values()].map(([w]) => w)].map(plainWant)).catch(() => {});
function nextWait() {
  clearTimeout(waitTimer);
  if (!waiting.size) return;
  const until = Math.max(botUntil, waitUntil) - Date.now();
  waitTimer = setTimeout(async () => {
    if (Date.now() < botUntil && (await inv('yt_login_status').catch(() => null))?.rest === 0) botUntil = 0; // another network meanwhile: the app would ask again
    if (Date.now() < Math.max(botUntil, waitUntil) || dlRunning || dlQueue.length || !waiting.size) return nextWait();
    const [w, onDone] = waiting.values().next().value;
    download(w, onDone);
  }, Math.max(DL_GAP, Math.min(until, 60e3)));
}
/** Take a song out of the line. */
export function forgetWaiting(key) { const had = waiting.delete(key); if (had) { tell(); keepWaiting(); } return had; }
if (ONLINE) kv.get('dlWait', []).then(async (list) => { // the line survives a restart
  for (const w of list) if (w?.key && !waiting.has(w.key) && !progress.has(w.key)) waiting.set(w.key, [w]);
  if (!waiting.size) return;
  const s = await inv('yt_login_status').catch(() => null);
  botUntil = Math.max(botUntil, Date.now() + Math.max(15, s?.rest ?? 0) * 1000); // the app opens first
  tell(); keepWaiting(); nextWait();
}).catch(() => {});
async function fetchOne(w) {
  let path, last;
  for (const url of (await candidates(w)).slice(0, 3)) {
    try { path = await inv('yt_audio', { url, save: true, name: `${w.artist} - ${w.title}`, key: w.key }); break; }
    catch (e) { last = e; if (BOT.test(String(e?.message ?? e)) || !friendly(e).retry || w.key.startsWith('yt:')) break; }
  }
  if (!path) throw last ?? new Error('não consegui baixar');
  const name = path.split(/[\\/]/).pop();
  const idx = await kv.get('dlIndex', {}); idx[w.key] = { abs: path, name }; await kv.set('dlIndex', idx);
  const meta = await kv.get('dlMeta', {});
  meta[name] = { key: w.key, title: w.title, artist: w.artist, album: w.album || null, durationMs: w.durationMs || null, deezerId: w.deezerId ?? null, cover: null };
  await kv.set('dlMeta', meta);
  const pic = await Promise.race([coverBlob(w.cover), new Promise((r) => setTimeout(() => r(null), 8000))]);
  if (pic) { const m2 = await kv.get('dlMeta', {}); if (m2[name]) { m2[name].cover = pic; await kv.set('dlMeta', m2); } }
  const { scan } = await import('./library.js');
  await scan();
}
export const openFolder = () => inv('dl_open');
export async function listDownloads() { return inv('dl_list'); }
export { lib };

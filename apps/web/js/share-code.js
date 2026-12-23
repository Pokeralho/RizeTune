// Código RizeTune: a short text that names a song, an album or a playlist, so another RizeTune can open it.
// Pure (no DOM): unit-tested with `node --test "infra/tests/*.test.mjs"`.
//
//   rize:t:<payload>   one track      payload = base64url(JSON)                 (raw)
//   rize:a:<payload>   an album       payload = "z." + base64url(deflate(JSON)) (compressed, when shorter)
//   rize:p:<payload>   a playlist
//
// Track JSON: { a: artist, t: title, al?: album, d?: seconds, yt?: YouTube id, dz?: Deezer id, i?: ISRC }
// List JSON:  { n: name, a?: album artist, y?: year, e: [[title, artist?, seconds?, yt?, dz?], …] }
//             (an entry's artist is "" when it is the album artist)
// Universal link (server / web editions): <origin>/#/r/<kind>/<payload>. A .rize file is the long, readable form
// of a list: { "rizetune": 1, "kind": "playlist", "name": …, "tracks": [{ artist, title, album, seconds, yt, dz }] }.

import { tr } from './i18n.js';

export const KINDS = { t: 'track', a: 'album', p: 'playlist' };
const LETTER = { track: 't', album: 'a', playlist: 'p' };
/** A track code stays under this (fits a QR with a logo at ECC H, version ≤ 11). */
export const TRACK_MAX = 150;
/** Lists longer than this don't go in a QR (dense codes are hard to scan from a phone): use a .rize file. */
export const QR_MAX = 900;

// ---------------------------------------------------------------- bytes ⇄ text
export function b64url(bytes) {
  let s = '';
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}
export function unb64url(s) {
  const t = atob(s.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (s.length % 4)) % 4));
  return Uint8Array.from(t, (c) => c.charCodeAt(0));
}
async function pipe(bytes, stream) {
  const out = new Response(new Blob([bytes]).stream().pipeThrough(stream));
  return new Uint8Array(await out.arrayBuffer());
}
const deflate = (b) => pipe(b, new CompressionStream('deflate-raw'));
const inflate = (b) => pipe(b, new DecompressionStream('deflate-raw'));
const utf8 = (s) => new TextEncoder().encode(s);
const text = (b) => new TextDecoder().decode(b);

// ---------------------------------------------------------------- what a code carries
const clip = (s, n) => { s = String(s ?? '').replace(/\s+/g, ' ').trim(); return s.length > n ? s.slice(0, n - 1).trimEnd() + '…' : s; };
const ytId = (x) => { const m = /(?:^|[?&]v=|youtu\.be\/|shorts\/|\/vi\/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])/.exec(String(x ?? '')); return m ? m[1] : null; };
const secs = (ms) => (ms > 0 ? Math.round(ms / 1000) : 0);

/** A track as the app knows it (DTO, or { title, artist, … } plain) → the fields a code needs. */
export function trackInfo(t, extra = {}) {
  const o = {
    artist: clip(typeof t.artist === 'object' ? t.artist?.name : t.artist, 80),
    title: clip(t.title, 100),
    album: clip(typeof t.album === 'object' ? t.album?.title : t.album, 80) || null,
    seconds: secs(t.durationMs ?? (t.seconds ? t.seconds * 1000 : 0)) || null,
    yt: ytId(extra.yt ?? extra.ytUrl ?? t.yt ?? t.ytUrl ?? t.sourceUrl) ?? null,
    dz: +(extra.dz ?? extra.deezerId ?? t.dz ?? t.deezerId) || null,
    isrc: /^[A-Z]{2}[A-Z0-9]{3}\d{7}$/i.test(extra.isrc ?? t.isrc ?? '') ? String(extra.isrc ?? t.isrc).toUpperCase() : null,
  };
  if (o.album === tr('Da internet') || o.album === tr('Sem álbum')) o.album = null; // placeholder albums (internet songs, untagged files)
  return o;
}

const trackJson = (o, drop = 0) => {
  const j = { a: o.artist, t: o.title };
  if (o.album && drop < 3) j.al = o.album;
  if (o.seconds) j.d = o.seconds;
  if (o.yt) j.yt = o.yt;
  if (o.dz && drop < 2) j.dz = o.dz;
  if (o.isrc && drop < 1) j.i = o.isrc;
  return j;
};
/** Track code: always under TRACK_MAX (drops ISRC, then Deezer, then the album, then shortens the names). */
export function trackCode(info) {
  for (let drop = 0; drop <= 3; drop++) {
    const c = 'rize:t:' + b64url(utf8(JSON.stringify(trackJson(info, drop))));
    if (c.length <= TRACK_MAX) return c;
  }
  for (let n = 60; n >= 12; n -= 8) {
    const c = 'rize:t:' + b64url(utf8(JSON.stringify(trackJson({ ...info, artist: clip(info.artist, Math.ceil(n * 0.6)), title: clip(info.title, n) }, 3))));
    if (c.length <= TRACK_MAX) return c;
  }
  return 'rize:t:' + b64url(utf8(JSON.stringify({ a: clip(info.artist, 10), t: clip(info.title, 20) })));
}

/** Album / playlist code. list = { name, artist?, year? }, tracks = [trackInfo…]. Compressed when that is shorter. */
export async function listCode(kind, list, tracks) {
  const by = list.artist || '';
  const e = tracks.map((o) => {
    const row = [o.title, o.artist === by ? '' : o.artist, o.seconds || 0, o.yt || '', o.dz || 0];
    while (row.length > 1 && !row.at(-1)) row.pop();
    return row;
  });
  const j = { n: clip(list.name, 100), ...(by ? { a: by } : {}), ...(list.year ? { y: +list.year } : {}), e };
  const raw = utf8(JSON.stringify(j));
  const z = await deflate(raw);
  return `rize:${LETTER[kind]}:` + (z.length + 2 < raw.length ? 'z.' + b64url(z) : b64url(raw));
}

/** The readable long form of a list (.rize file). */
export function listFile(kind, list, tracks) {
  return JSON.stringify({ rizetune: 1, kind, name: list.name, ...(list.artist ? { artist: list.artist } : {}), ...(list.year ? { year: +list.year } : {}),
    tracks: tracks.map((o) => Object.fromEntries(Object.entries({ artist: o.artist, title: o.title, album: o.album, seconds: o.seconds, yt: o.yt, dz: o.dz, isrc: o.isrc }).filter(([, v]) => v))) }, null, 2) + '\n';
}

// ---------------------------------------------------------------- reading a code back
const CODE_RE = /rize:([tap]):((?:z\.)?[A-Za-z0-9_-]{8,})/;
const LINK_RE = /#\/r\/([tap])\/((?:z\.)?[A-Za-z0-9_-]{8,})/;
/** Find a code in any text: the bare code, a link to one, a .rize file. Spaces / line breaks inside are forgiven. */
function candidates(input) {
  const s = String(input ?? ''), out = [];
  for (const src of [s, s.replace(/\s+/g, '')]) {
    const m = CODE_RE.exec(src) ?? LINK_RE.exec(src);
    if (m && !out.some((c) => c.payload === m[2])) out.push({ kind: KINDS[m[1]], letter: m[1], payload: m[2] });
  }
  return out;
}
export const findCode = (input) => candidates(input)[0] ?? null;
export const looksLikeCode = (s) => !!findCode(s) || /^\s*\{\s*"rizetune"\s*:/.test(String(s ?? ''));

const fromTrackJson = (j) => ({ artist: String(j.a ?? ''), title: String(j.t ?? ''), album: j.al ? String(j.al) : null, seconds: +j.d || null, yt: ytId(j.yt), dz: +j.dz || null, isrc: j.i ? String(j.i) : null });
/**
 * Read a code, a link or a .rize file. → { kind: 'track', track } | { kind: 'album'|'playlist', name, artist, year, tracks }
 * Throws a short Portuguese message when the text has a code that can't be read.
 */
export async function parseCode(input) {
  const s = String(input ?? '').trim();
  if (/^\{/.test(s)) {
    let j; try { j = JSON.parse(s); } catch { throw new Error('arquivo .rize danificado'); }
    if (!j || j.rizetune !== 1 || !Array.isArray(j.tracks)) throw new Error('este arquivo não é do RizeTune');
    const tracks = j.tracks.filter((x) => x && x.title).map((x) => ({ artist: String(x.artist ?? j.artist ?? ''), title: String(x.title), album: x.album ?? null, seconds: +x.seconds || null, yt: ytId(x.yt), dz: +x.dz || null, isrc: x.isrc ?? null }));
    if (j.kind === 'track' && tracks.length) return { kind: 'track', track: tracks[0] };
    return { kind: j.kind === 'album' ? 'album' : 'playlist', name: String(j.name ?? 'Playlist'), artist: j.artist ?? null, year: j.year ?? null, tracks };
  }
  const list = candidates(s);
  if (!list.length) return null;
  let c, j;
  for (const cand of list) { // a code broken over two lines reads whole only with the spaces taken out
    try {
      const z = cand.payload.startsWith('z.');
      const bytes = unb64url(z ? cand.payload.slice(2) : cand.payload);
      j = JSON.parse(text(z ? await inflate(bytes) : bytes)); c = cand; break;
    } catch { /* try the next reading */ }
  }
  if (!c) throw new Error('código incompleto ou danificado');
  if (c.kind === 'track') {
    if (!j?.t) throw new Error('código sem música');
    return { kind: 'track', track: fromTrackJson(j) };
  }
  if (!Array.isArray(j?.e)) throw new Error('código sem músicas');
  const by = String(j.a ?? '');
  const tracks = j.e.filter((r) => Array.isArray(r) && r[0]).map(([title, artist, d, yt, dz]) => ({ title: String(title), artist: String(artist || by), album: c.kind === 'album' ? String(j.n ?? '') : null, seconds: +d || null, yt: ytId(yt), dz: +dz || null, isrc: null }));
  return { kind: c.kind, name: String(j.n ?? ''), artist: by || null, year: j.y ?? null, tracks };
}

// ---------------------------------------------------------------- the forms people can use without RizeTune
export const linkFor = (code, base) => { const c = findCode(code); return c && base ? `${base.replace(/#.*$/, '')}#/r/${c.letter}/${c.payload}` : null; };
export const human = (o) => `${o.artist ? o.artist + ' — ' : ''}${o.title ?? o.name ?? ''}`;
export const youtubeLink = (o) => (o.yt ? `https://www.youtube.com/watch?v=${o.yt}` : `https://www.youtube.com/results?search_query=${encodeURIComponent(`${o.artist ?? ''} ${o.title ?? o.name ?? ''}`.trim())}`);

// ---------------------------------------------------------------- finding the song in a library
export const fold = (s) => String(s ?? '').normalize('NFKD').replace(/\p{M}+/gu, '').toLowerCase();
const STOP = new Set(['the', 'a', 'o', 'os', 'as', 'el', 'la', 'de', 'do', 'da', 'and', 'e', 'y', 'feat', 'ft', 'featuring', 'with', 'com']);
const core = (title) => String(title ?? '').replace(/\s*[([](feat|ft|with|com)\.?\s[^)\]]*[)\]]/gi, '').replace(/\s+-\s+.*(remaster|version|versão|edit|mix|mono|stereo).*$/i, '');
export const tokens = (s) => { const w = fold(s).split(/[^\p{L}\p{N}]+/u).filter(Boolean); const k = w.filter((x) => !STOP.has(x)); return k.length ? k : w; };
const mainArtist = (a) => String(a ?? '').split(/,|&| x | feat\.? | ft\.? /i)[0];
function overlap(a, b) {
  const A = new Set(a), B = new Set(b);
  if (!A.size || !B.size) return 0;
  let n = 0; for (const x of A) if (B.has(x)) n++;
  return (2 * n) / (A.size + B.size);
}
/**
 * How well a library track matches a code's song, 0–1 (0 = not the song). Title words must agree, the main artist
 * must share a word, and the length must be within 3 s when both are known.
 * want: { artist, title, seconds }  cand: { artist, title, seconds } (or a DTO: artist.name, durationMs)
 */
export function matchScore(want, cand) {
  const ca = typeof cand.artist === 'object' ? cand.artist?.name : cand.artist;
  const cs = cand.seconds ?? (cand.durationMs ? cand.durationMs / 1000 : null);
  const t = overlap(tokens(core(want.title)), tokens(core(cand.title)));
  if (t < 0.75) return 0;
  const a = Math.max(overlap(tokens(mainArtist(want.artist)), tokens(mainArtist(ca))), overlap(tokens(want.artist), tokens(ca)));
  if (a < 0.5) return 0;
  let s = 0.6 * t + 0.3 * a;
  if (want.seconds && cs) {
    const d = Math.abs(want.seconds - cs);
    if (d > 3) return 0;
    s += 0.1 * (1 - d / 4);
  } else s += 0.02;
  return Math.min(1, s);
}
/** The best match in a list, or null. */
export function bestMatch(want, list) {
  let best = null, top = 0;
  for (const c of list ?? []) { const s = matchScore(want, c); if (s > top) { top = s; best = c; } }
  return best;
}

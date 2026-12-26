// Lyrics helpers for RizeTune Local (pure, unit-tested with `node --test`).
import { fold, words } from './match.js';

const STAMP = /\[(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)\]/g;
const LEAD = /^(?:\s*\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?\])+/;
const WORD = /<(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)>/g;
const ms = (m, s) => Math.round((+m * 60 + parseFloat(String(s).replace(':', '.'))) * 1000);

/**
 * LRC / enhanced LRC / plain text → { synced, lines: [{ t, text, words?, sub? }], status }.
 * Handles BOM, CRLF, [offset:], several stamps per line, <mm:ss.xx> word timings, and a second line with the same
 * stamp (a translation) — that one becomes `sub` instead of hiding the original.
 */
export function parseLrc(text) {
  if (!text || !String(text).trim()) return { synced: false, lines: [], status: 'none' };
  const src = String(text).replace(/^﻿/, '');
  const offset = +(/^\s*\[offset:\s*([+-]?\d+)\s*\]/im.exec(src)?.[1] ?? 0);
  const timed = [], plain = [];
  for (const raw of src.split(/\r?\n/)) {
    const lead = LEAD.exec(raw);
    if (lead) {
      let body = raw.slice(lead[0].length);
      let wordsT = null;
      if (/<\d{1,3}:\d/.test(body)) {
        wordsT = [];
        const parts = body.split(WORD); // [pre, m, s, text, m, s, text, …]
        for (let i = 1; i < parts.length; i += 3) {
          const txt = parts[i + 2] ?? '';
          if (txt.trim()) wordsT.push({ t: Math.max(0, ms(parts[i], parts[i + 1]) - offset), text: txt.trim(), sp: /\s$/.test(txt) });
        }
        body = body.replace(WORD, '');
        if (!wordsT.length) wordsT = null;
      }
      body = body.replace(/\s+/g, ' ').trim();
      for (const m of lead[0].matchAll(STAMP)) timed.push({ t: Math.max(0, ms(m[1], m[2]) - offset), text: body, ...(wordsT ? { words: wordsT } : {}) });
    } else if (!/^\s*\[[a-z#]+\s*:.*\]\s*$/i.test(raw)) plain.push(raw.trim());
  }
  if (timed.length) {
    timed.sort((a, b) => a.t - b.t); // stable: file order kept for equal stamps
    const lines = [];
    for (const l of timed) {
      const prev = lines.at(-1);
      if (prev && prev.t === l.t && l.text && prev.text && !prev.sub) prev.sub = l.text; // translation under the original
      else if (!(prev && prev.t === l.t && !l.text)) lines.push(l);
    }
    return { synced: true, lines, status: 'ok' };
  }
  while (plain.length && !plain.at(-1)) plain.pop();
  while (plain.length && !plain[0]) plain.shift();
  const lines = plain.filter((x, i, a) => x || (i && a[i - 1])).map((x) => ({ t: 0, text: x }));
  return lines.length ? { synced: false, lines, status: 'ok' } : { synced: false, lines: [], status: 'none' };
}

// ---------------------------------------------------------------- which lyrics belong to a song
// Titles come from uploads as often as from catalogues: "VMZ - Redento (Ichigo) [Prod. X] | Clipe Oficial". The Android
// app has the same rules in data/LyricMatch.kt; change both.
const JUNK = /\b(official|oficial|clipe|video ?clipe|video|vídeo|audio|áudio|lyrics?|lyric video|letra|legendado|tradução|visuali[sz]er|hd|hq|4k|mv|m\/v|amv|remaster(ed|izado)?|ao vivo|live|explicit|prod|beat|feat|ft|com|with|participação)\b|\bpart\.(?!\s*\d)/i;
const TAIL = /\s*(?:[([]\s*)?(?:\b(?:feat|ft|part|prod|c\/)\.(?!\s*\d)|\b(?:feat|ft|featuring|participação|prod by|produced by)\s).*$/i;
const CHANNEL = /\s*(- topic|vevo|\b(oficial|official|channel|canal|music|tv)\b)\s*$/i;
const tidy = (s) => s.replace(/#[\p{L}\p{N}_]+/gu, ' ').replace(/["“”„«»]/g, '').replace(/\s+/g, ' ').replace(/^[\s\-–—|:•.,]+|[\s\-–—|:•,]+$/g, '').trim();
/** "Song (Official Video) [HD] feat. X" → "Song"; other brackets ("(Interlude)") stay. */
export const cleanTitle = (s) => tidy(String(s ?? '').replace(/\s*[([][^()[\]]*[)\]]/g, (b) => (JUNK.test(b) ? '' : b)).replace(TAIL, '')) || String(s ?? '').trim();
const bare = (s) => tidy(s.replace(/\s*[([][^()[\]]*[)\]]/g, '')) || s;
const joined = (s) => words(s).join('');
/** "k o d a" → "koda": names written with their letters apart. */
const close = (s) => s.replace(/(?<![\p{L}\p{N}])\p{L}(?: \p{L}){2,}(?![\p{L}\p{N}])/gu, (m) => m.replace(/ /g, ''));
const mainArtist = (a) => close(tidy(String(a ?? '').split(/,|&|;|\/| x | feat\.? | ft\.? | part\. | e (?=[A-ZÀ-Ú])/i)[0].replace(CHANNEL, '')));
/** Whether two artist names share someone: the same main artist, or one named whole inside the other. */
function sameArtist(a, b) {
  const x = joined(mainArtist(a)), y = joined(mainArtist(b));
  if (!x || !y) return false;
  const inside = (small, big) => ` ${words(big).join(' ')} `.includes(` ${words(mainArtist(small)).join(' ')} `);
  return x === y || inside(a, b) || inside(b, a);
}

/** The same artist under a slightly longer name ("Fula", "FulaB"). Only worth something when the title and the length are the same too. */
function akin(a, b) {
  const x = words(mainArtist(a)), y = words(mainArtist(b)), n = Math.min(x.length, y.length), p = x.slice(0, n).join(''), q = y.slice(0, n).join('');
  return Math.min(p.length, q.length) >= 4 && Math.abs(p.length - q.length) <= 2 && (p.startsWith(q) || q.startsWith(p));
}

/** What the song may be called, likeliest first: [{ title, artist }]. An upload's title often carries the artist, in either order. */
export function lyricNames(title, artist) {
  const out = [], add = (t, a) => {
    t = tidy(t ?? ''); a = a ? mainArtist(a) : null;
    if (t && !out.some((o) => joined(o.title) === joined(t) && joined(o.artist) === joined(a))) out.push({ title: t, artist: a || null });
  };
  const full = cleanTitle(title);
  // "a - b | c": the parts, without the ones that only say what kind of upload it is
  const parts = full.split(/\s+[-–—|｜•]+\s+|\s*[|｜]\s*|\s*\/\/\s*/).map((x) => tidy(x.replace(TAIL, ''))).filter((x) => x && !(JUNK.test(x) && words(x).every((w) => /^\d+$/.test(w) || JUNK.test(w))));
  const own = parts.filter((x) => !(artist && sameArtist(x, artist)));
  if (parts.length > 1 && own.length && own.length < parts.length) { for (const x of own.slice(0, 2)) { add(x, artist); add(bare(x), artist); } } // the artist was in the title
  else if (parts.length > 1) { // someone else's channel: "Artist - Song", then "Song - Artist"
    add(full, artist);
    add(bare(parts[1]), parts[0]); add(bare(parts[0]), parts[1]); add(bare(parts[0]), artist);
  } else { add(parts[0] ?? full, artist); add(bare(parts[0] ?? full), artist); }
  add(full, artist);
  return out;
}

/** The words to look a song up with by hand: its shortest name, without what an upload adds. */
export function searchWords(title, artist) {
  const first = lyricNames(title, artist)[0]; if (!first) return '';
  return [first.artist, shortTitle(title, artist)].filter(Boolean).join(' ');
}
const shortTitle = (title, artist) => {
  const [first, ...rest] = lyricNames(title, artist); if (!first) return '';
  return rest.filter((n) => n.artist === first.artist).reduce((a, n) => (n.title.length < a.length ? n.title : a), first.title);
};

export const lyricText = (h) => h?.syncedLyrics || h?.plainLyrics || (h?.instrumental ? '[00:00.00]♪ (instrumental)' : null);
/** Timed lyrics without their times: the words of another edit of the song, whose times would be wrong here. */
export const untimed = (lrc) => parseLrc(lrc).lines.map((l) => l.text).join('\n');
export const SAME_CUT = 8; // seconds: up to here the times still fit

/**
 * The best LRCLIB answer for a song, or null: { text, synced, cost }. The title and the artist must match. When the length
 * doesn't (a video with an intro, a sped-up edit) the words are still right, so they come without the times.
 */
export function pickLyrics(hits, { title, artist, secs }) {
  const want = words(title).join(' '), core = words(bare(title));
  const rated = (hits ?? []).map((h) => {
    const text = lyricText(h); if (!text) return null;
    const name = cleanTitle(h.trackName ?? h.name), hw = words(name), hc = words(bare(name));
    const known = new Set([...words(title), ...words(artist), ...words(h.artistName)]);
    const found = core.filter((w) => hw.includes(w)).length / Math.max(1, core.length);
    const extra = hc.filter((w) => !known.has(w)).length / Math.max(1, hc.length);
    const same = joined(name) === joined(title) || joined(bare(name)) === joined(bare(title));
    if (!same && (found < 0.75 || extra > 0.34)) return null;
    const off = secs && h.duration ? Math.abs(h.duration - secs) : null;
    if (artist ? !(sameArtist(artist, h.artistName) || ` ${words(h.trackName).join(' ')} `.includes(` ${words(artist).join(' ')} `) || (same && off != null && off <= 3 && akin(artist, h.artistName))) : !same) return null;
    if (!artist && (off == null || off > SAME_CUT)) return null; // a title alone says little: the length has to agree
    const fits = off == null || off <= SAME_CUT;
    if (h.instrumental && !h.plainLyrics && !fits) return null;
    const synced = !!h.syncedLyrics && fits;
    return { text: synced || h.plainLyrics || !h.syncedLyrics ? (synced ? h.syncedLyrics : h.plainLyrics || text) : untimed(h.syncedLyrics), synced, secs: h.duration || 0,
      cost: (synced ? 0 : 20) + (off == null ? 4 : Math.min(off, 60) / (fits ? 1 : 6)) + (words(name).join(' ') === want ? 0 : same ? 1 : 6) };
  }).filter(Boolean);
  return rated.sort((a, b) => a.cost - b.cost)[0] ?? null;
}

/** Every timed version of a song in LRCLIB's answers, whatever its length, the likeliest first: { text, secs }. */
export function timedVersions(hits, { title, artist, secs }, most = 6) {
  const out = new Map(), names = lyricNames(title, artist).slice(0, 4);
  for (const h of hits ?? []) {
    const p = h.syncedLyrics && names.map((n) => pickLyrics([{ ...h, plainLyrics: null }], { ...n, secs: h.duration || null })).find((x) => x?.synced); if (!p) continue;
    const key = parseLrc(p.text).lines.slice(0, 12).map((l) => Math.round(l.t / 200)).join(); // the same times are filed many times over
    const off = secs && h.duration ? Math.abs(h.duration - secs) : 30;
    if (!out.has(key) || out.get(key).off > off) out.set(key, { text: p.text, secs: h.duration || 0, off });
  }
  return [...out.values()].sort((a, b) => a.off - b.off).slice(0, most);
}

/** Looks a song up with `get(path, query)` (LRCLIB's API), one name after the other. Stops at timed lyrics; settles for plain ones. */
export async function findLyrics(get, { title, artist, album, secs }) {
  const names = lyricNames(title, artist).slice(0, 4), first = names[0];
  let best = null;
  if (first?.artist && secs) { // exact: LRCLIB also asks its own sources for these
    const q = { track_name: first.title, artist_name: first.artist, duration: secs };
    const hits = (await Promise.all([album ? get('get', { ...q, album_name: album }) : null, get('get', q)])).filter(Boolean);
    best = pickLyrics(hits, { ...first, secs });
    if (best?.synced) return best;
  }
  for (const n of names) {
    const lists = await Promise.all([n.artist ? get('search', { track_name: n.title, artist_name: n.artist }) : null, get('search', { q: [n.artist, n.title].filter(Boolean).join(' ') })]);
    const hit = pickLyrics(lists.flat().filter(Boolean), { ...n, secs });
    if (hit && (!best || hit.cost < best.cost)) best = hit;
    if (best) return best;
  }
  // the artist's name may carry more than the name ("Acústico Fulano"), which finds nothing: by the title alone, then the artist is compared
  const t = first?.artist && shortTitle(title, artist), hits = t ? await get('search', { track_name: t }) : null;
  return hits ? names.map((n) => (n.artist ? pickLyrics(hits, { ...n, secs }) : null)).filter(Boolean).sort((a, b) => a.cost - b.cost)[0] ?? null : best;
}

/** The timed versions LRCLIB has of a song: by artist and title, then by the title alone. */
export async function findTimed(get, name) {
  const found = timedVersions(await get('search', { q: searchWords(name.title, name.artist) }), name);
  const t = !found.length && name.artist && shortTitle(name.title, name.artist);
  return t ? timedVersions(await get('search', { track_name: t }), name) : found;
}

/** The answers for words typed by hand. An artist LRCLIB writes in another way hides the song: when nothing comes, the title of the song playing is asked alone. */
export async function searchTyped(get, q, { title, artist }) {
  const hits = await get('search', { q: close(q) }); if (hits?.length) return hits;
  const t = shortTitle(title, artist), has = new Set(words(close(q)));
  return t && words(t).every((w) => has.has(w)) ? (await get('search', { track_name: t })) ?? hits : hits;
}

/** Search answers as a list to pick from: timed ones of the right length first. Times that don't fit this cut are dropped. */
export function choices(hits, secs) {
  return (hits ?? []).filter((h) => h.syncedLyrics || h.plainLyrics).map((h) => {
    const off = secs && h.duration ? Math.abs(h.duration - secs) : 0, synced = !!h.syncedLyrics && off <= SAME_CUT;
    return { title: h.trackName ?? h.name, artist: h.artistName, album: h.albumName, secs: h.duration || 0, synced, off, text: synced ? h.syncedLyrics : h.plainLyrics || untimed(h.syncedLyrics) };
  }).sort((a, b) => b.synced - a.synced || a.off - b.off).slice(0, 20);
}
export { fold };

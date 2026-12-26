// The "server" of the local edition: answers the web UI's /api/* calls from this browser's library.
import { tr } from '../js/i18n.js';
import { lib, kv, norm, hashId, keyedId, playUrl, fileOf, get, unplayableHere, aiffToWav, validAvatar, shownName } from './library.js';
import * as on from './online.js';
import { parseLrc, findLyrics, choices, findTimed, searchTyped } from './lrc.js';
import { againOf, applyCut, captionCues, capOf, captionLrc, cutOf, fitOf, followOf, timesOf, toLrc, worth } from './cut.js';
import { hearSong } from './ear.js';
import { listening, wordsOf } from './listen.js';
import { placeLyrics } from './hear.js';
export { parseLrc };

// ---------------------------------------------------------------- Waveseek: peaks computed on this device after a song first plays
const wfReady = new Set();
kv.get('wfIndex', []).then((ids) => ids.forEach((id) => wfReady.add(id)));
let wfBusy = false;
async function buildWaveform(t) {
  if (wfBusy || wfReady.has(t.id) || t.size > 40e6 || unplayableHere(t)) return;
  wfBusy = true;
  try {
    let file = await fileOf(t);
    if (/\.(aiff?|aifc)$/i.test(t.path)) file = await aiffToWav(file).catch(() => file); // the PC app already serves it as WAV
    const buf = await file.arrayBuffer();
    const ctx = new OfflineAudioContext(1, 1, 44100);
    const audio = await ctx.decodeAudioData(buf);
    const bins = 600, ch = audio.getChannelData(0), step = Math.max(1, Math.floor(ch.length / bins));
    const peaks = new Array(bins).fill(0); let max = 1e-6;
    for (let b = 0; b < bins; b++) { let m = 0; for (let i = b * step, e = Math.min(ch.length, i + step); i < e; i += 4) { const v = Math.abs(ch[i]); if (v > m) m = v; } peaks[b] = m; if (m > max) max = m; }
    await kv.set(`wf:${t.id}`, { v: 1, bins, peaks: peaks.map((p) => Math.round(Math.pow(p / max, 0.7) * 100) / 100) });
    wfReady.add(t.id); await kv.set('wfIndex', [...wfReady]);
  } catch (e) { console.warn('waveform', e); } finally { wfBusy = false; }
}

// ---------------------------------------------------------------- DTOs (same shape as the real server)
const artistId = (name) => keyedId('ar', norm(name));
const albumId = (t) => keyedId('al', norm(t.albumArtistName) + '|' + norm(t.albumTitle));
export function dto(t) {
  return {
    id: t.id, title: t.title, trackNo: t.trackNo, discNo: t.discNo, durationMs: t.durationMs,
    artist: { id: artistId(t.artistName), name: shownName(t.artistName) },
    album: { id: albumId(t), title: shownName(t.albumTitle), year: t.year, coverHash: t.coverHash },
    audio: { container: t.codec, codec: t.codec, lossless: t.lossless, bitrate: t.bitrate, sampleRate: t.sampleRate, bitDepth: t.bitDepth, channels: t.channels, sizeBytes: t.size },
    replayGain: { trackDb: t.rgTrackDb, albumDb: t.rgAlbumDb }, genre: t.genre, hasWaveform: wfReady.has(t.id), lyrics: 'ok', remote: false,
  };
}
function albums(list = lib.tracks) {
  const m = new Map();
  for (const t of list) {
    const id = albumId(t);
    const a = m.get(id) ?? m.set(id, { id, title: shownName(t.albumTitle), year: t.year, coverHash: t.coverHash, artist: { id: artistId(t.albumArtistName), name: shownName(t.albumArtistName) }, trackCount: 0, addedAt: 0, tracks: [] }).get(id);
    a.trackCount++; a.tracks.push(t); a.coverHash ??= t.coverHash; a.year ??= t.year; a.addedAt = Math.max(a.addedAt, t.addedAt);
  }
  return [...m.values()];
}
const albumDto = ({ tracks, addedAt, ...a }) => a;

// ---------------------------------------------------------------- user data
const likes = () => kv.get('likes', []);              // [{ id, at }]
const playlists = () => kv.get('playlists', []);      // [{ id, name, description, color, createdAt, updatedAt, entries: [{ e, t, at }] }]
const plays = () => kv.get('plays', []);              // [{ t, at, ms, done, skip }]

// a track record (library) or an internet song (want) → the fields the DTOs / radio need
const asT = (e) => lib.byId.get(e.t) ?? (e.o ? { _o: on.dto(e.o) } : null);
const tDto = (t) => (t._o ? t._o : dto(t));
function plDto(p, withTracks) {
  const ts = p.entries.map((e) => [e, asT(e)]).filter(([, t]) => t);
  const base = {
    id: p.id, name: p.name, description: p.description ?? null, collaborative: false, color: p.color ?? null,
    owner: { id: 1, username: tr('você') }, mine: true, canEdit: true, customCover: false,
    trackCount: ts.length, durationMs: ts.reduce((s, [, t]) => s + ((t._o ?? t).durationMs || 0), 0),
    covers: [...new Set(ts.map(([, t]) => t._o?.album.coverHash ?? t.coverHash).filter(Boolean))].slice(0, 4),
  };
  return withTracks ? { ...base, tracks: ts.map(([e, t]) => ({ ...tDto(t), entryId: e.e, addedBy: tr('você'), addedAt: new Date(e.at).toISOString() })) } : base;
}

// ---------------------------------------------------------------- Smart Radio / Smart Shuffle (same ideas as the Android local edition)
function similarity(a, b) {
  let s = 0;
  if (norm(a.artistName) === norm(b.artistName)) s += 0.35;
  if (albumId(a) === albumId(b)) s += 0.1;
  if (a.genre && b.genre && norm(a.genre) === norm(b.genre)) s += 0.3;
  if (a.year && b.year) s += Math.max(0, 0.15 - Math.abs(a.year - b.year) * 0.015);
  return s;
}
async function radio(seed, limit = 50) {
  const s = lib.byId.get(seed) ?? lib.tracks[Math.floor(Math.random() * lib.tracks.length)];
  if (!s) return [];
  const liked = new Set((await likes()).map((l) => l.id));
  const counts = new Map(); for (const p of await plays()) counts.set(p.t, (counts.get(p.t) ?? 0) + 1);
  const scored = lib.tracks.filter((t) => t.id !== s.id).map((t) => [t, similarity(s, t) + (liked.has(t.id) ? 0.15 : 0) + Math.min(0.1, (counts.get(t.id) ?? 0) * 0.02) + Math.random() * 0.25]).sort((a, b) => b[1] - a[1]);
  const out = [s]; const per = new Map([[norm(s.artistName), 1]]);
  for (const [t] of scored) {
    if (out.length >= limit) break;
    const k = norm(t.artistName), n = per.get(k) ?? 0;
    if (n >= 3 || norm(out.at(-1).artistName) === k) continue;
    per.set(k, n + 1); out.push(t);
  }
  // small or single-artist libraries: fill up with the closest leftovers
  for (const [t] of scored) { if (out.length >= Math.min(limit, lib.tracks.length)) break; if (!out.includes(t)) out.push(t); }
  return out.map(dto);
}
async function smartShuffle(ids) {
  const liked = new Set((await likes()).map((l) => l.id));
  const rest = ids.map((i) => lib.byId.get(i)).filter(Boolean);
  if (!rest.length) return ids;
  const out = [rest.splice(Math.floor(Math.random() * rest.length), 1)[0]];
  while (rest.length) {
    const prev = out.at(-1);
    const pool = rest.length > 400 ? rest.slice().sort(() => Math.random() - 0.5).slice(0, 400) : rest;
    let best = pool[0], bs = -Infinity;
    for (const t of pool) { const sc = (norm(t.artistName) === norm(prev.artistName) ? -1 : 0) + similarity(prev, t) + (liked.has(t.id) ? 0.1 : 0) + Math.random() * 0.35; if (sc > bs) { bs = sc; best = t; } }
    rest.splice(rest.indexOf(best), 1); out.push(best);
  }
  return out.map((t) => t.id);
}

// ---------------------------------------------------------------- Rewind
async function rewind(period) {
  const days = { week: 7, month: 30, year: 365 }[period];
  const since = days ? Date.now() - days * 86400e3 : 0;
  const ps = await plays();
  const firstByArtist = new Map();
  for (const p of ps) { const t = lib.byId.get(p.t); if (t && !firstByArtist.has(norm(t.artistName))) firstByArtist.set(norm(t.artistName), p.at); }
  const inP = ps.filter((p) => p.at >= since && lib.byId.has(p.t));
  const clock = Array(24).fill(0), art = new Map(), trk = new Map(), alb = new Map();
  let ms = 0, skips = 0;
  for (const p of inP) {
    const t = lib.byId.get(p.t); ms += p.ms; if (p.skip) skips++;
    clock[new Date(p.at).getHours()] += p.ms;
    const ak = norm(t.artistName), a = art.get(ak) ?? art.set(ak, { id: artistId(t.artistName), name: t.artistName, ms: 0, plays: 0, coverHash: t.coverHash }).get(ak); a.ms += p.ms; a.plays++; a.coverHash ??= t.coverHash;
    const x = trk.get(t.id) ?? trk.set(t.id, { plays: 0, ms: 0 }).get(t.id); x.plays++; x.ms += p.ms;
    const bk = albumId(t), b = alb.get(bk) ?? alb.set(bk, { id: bk, title: t.albumTitle, artist: t.albumArtistName, coverHash: t.coverHash, ms: 0, plays: 0 }).get(bk); b.ms += p.ms; b.plays++;
  }
  const min = (x) => Math.round(x / 60000);
  const parts = { madrugada: [0, 6], manha: [6, 12], tarde: [12, 18], noite: [18, 24] };
  const type = Object.entries(parts).map(([k, [a, b]]) => [k, clock.slice(a, b).reduce((s, x) => s + x, 0)]).sort((a, b) => b[1] - a[1])[0];
  const recent = new Map(); for (const p of ps) if (p.at > Date.now() - 14 * 86400e3) recent.set(p.t, (recent.get(p.t) ?? 0) + 1);
  return {
    period, minutes: min(ms), plays: inP.length, uniqueTracks: trk.size, uniqueArtists: art.size, skips,
    topArtists: [...art.values()].sort((a, b) => b.ms - a.ms).slice(0, 10).map((a) => ({ id: a.id, name: shownName(a.name), minutes: min(a.ms), plays: a.plays, coverHash: a.coverHash })),
    topTracks: [...trk.entries()].sort((a, b) => b[1].plays - a[1].plays || b[1].ms - a[1].ms).slice(0, 10).map(([id, x]) => ({ ...dto(lib.byId.get(id)), plays: x.plays })),
    topAlbums: [...alb.values()].sort((a, b) => b.ms - a.ms).slice(0, 6).map((a) => ({ id: a.id, title: shownName(a.title), artist: shownName(a.artist), coverHash: a.coverHash, minutes: min(a.ms), plays: a.plays })),
    clock: clock.map(min), listenerType: inP.length && type[1] > 0 ? type[0] : null,
    discoveredArtists: since ? [...art.values()].filter((a) => (firstByArtist.get(norm(a.name)) ?? 0) >= since).slice(0, 12).map((a) => ({ id: a.id, name: shownName(a.name) })) : [],
    // songs since removed from the library (or internet songs) are left out before building their DTOs
    onRepeat: [...recent.entries()].filter(([id, n]) => n >= 3 && lib.byId.has(id)).sort((a, b) => b[1] - a[1]).slice(0, 8).map(([id]) => dto(lib.byId.get(id))),
    jam: { minutes: 0, sessions: 0 },
  };
}

// ---------------------------------------------------------------- lyrics: embedded / cache → LRCLIB
/** One LRCLIB client per lookup: `failed` tells "no answer" (network, too many requests) from "no such lyrics". */
let lrcTurn = Promise.resolve(); // LRCLIB refuses who asks too much at once: one question at a time, and a refused one waits and asks again
function lrclib() {
  const c = { failed: false };
  const ask = async (path, q) => {
    for (let n = 0; ; n++) {
      try {
        const r = await fetch(`https://lrclib.net/api/${path}?${new URLSearchParams(q)}`, { signal: AbortSignal.timeout(9000) });
        if (r.ok) return await r.json();
        if (r.status === 429 && n < 3) { await new Promise((ok) => setTimeout(ok, Math.min(10, +r.headers.get('retry-after') || 2 * (n + 1)) * 1000)); continue; }
        if (r.status !== 404) c.failed = true;
      } catch { c.failed = true; }
      return null;
    }
  };
  c.get = (path, q) => { const r = lrcTurn.then(() => ask(path, q)); lrcTurn = r.catch(() => {}); return r; };
  return c;
}
const LYR = 4, DAY = 86400e3; // LYR: how songs are matched to lyrics; older "not found" answers are asked again
/** Timed lyrics and the ones the user picked stay; plain ones may get their times later, missing ones may appear. */
const lyricsFresh = (c, secs, catalogue) => c && (c.picked || ((c.v === LYR || (c.v >= 2 && c.text)) && !(secs && Math.abs((c.secs || catalogue || secs) - secs) > 2) && Date.now() - c.at < (c.text ? (parseLrc(c.text).synced && !c.cap ? Infinity : 7 * DAY) : DAY)));
const songOf = (id) => {
  const w = on.wantOf(id);
  const t = lib.byId.get(id) ?? (w && { artistName: w.artist, title: w.title, durationMs: w.durationMs, albumTitle: w.album || 'Sem álbum' });
  if (!t) throw err(404, 'not found');
  return t;
};
/** `real`: how long the audio that plays is, when known (an internet song may be another cut than the catalogue's). */
async function lyrics(id, real = 0) {
  const t = songOf(id);
  const cached = await kv.get(`lyr:${id}`, null);
  const emb = !cached?.picked && await kv.get(`emb:${id}`, null); // lyrics inside the file win, unless the user picked others
  if (emb) return { ...parseLrc(emb), source: tr('arquivo') };
  const old = () => { const l = parseLrc(cached.text); return { ...l, lines: applyCut(l.lines, cached.cut), source: cached.cap === 'ear' ? tr('ouvida pelo app') : cached.cap ? tr('legenda do vídeo') : 'LRCLIB', ...(cached.cap === 'heard' || cached.cap === 'ear' ? { heard: true } : {}), ...(l.lines.length ? {} : wait()) }; };
  // not in LRCLIB: the video may say it itself (lyricsOnCut), once it plays
  const canEar = !cached?.noEar && await listening(), wait = () => ((on.canCaption(id) && !cached?.noCap) || canEar ? { status: 'video' } : {});
  const catalogue = t.durationMs ? Math.round(t.durationMs / 1000) : null, secs = real || cached?.secs || catalogue;
  if (lyricsFresh(cached, real, catalogue)) return old();
  if ((await kv.get('profile', {})).prefs?.lyricsOff) return cached?.text ? old() : { synced: false, lines: [], status: 'off' };
  const c = lrclib();
  const names = {
    title: t.title, artist: t.artistName === 'Artista desconhecido' ? null : t.artistName,
    album: t.albumTitle === 'Sem álbum' ? null : t.albumTitle,
  };
  let hit = await findLyrics(c.get, { ...names, secs });
  // nothing timed for this very cut: the catalogue's times are the closest there is, and the user can shift them
  if (real && catalogue && !hit?.synced && Math.abs(real - catalogue) > 2) {
    const timed = !cached?.cap && parseLrc(cached?.text).synced ? cached : await findLyrics(c.get, { ...names, secs: catalogue });
    if (timed && parseLrc(timed.text).synced) hit = timed;
  }
  if (!hit && c.failed) return cached?.text ? old() : { synced: false, lines: [], status: 'error' };
  const other = !!(real && cached?.secs && Math.abs(real - cached.secs) > 2); // another video plays now: the first one's captions don't count
  const text = hit?.text ?? (other && cached?.cap ? null : cached?.text) ?? null; // never lose lyrics that were already here
  const kept = !hit && cached?.text && !other ? { ...cached, at: Date.now(), v: LYR, secs } : null; // asked again, nothing new: what was here stays as it was
  await kv.set(`lyr:${id}`, kept ?? { text, at: Date.now(), v: LYR, ...(real || cached?.secs ? { secs } : {}), ...(hit?.secs ? { made: hit.secs } : {}) });
  if (kept) return old();
  return { ...parseLrc(text), source: 'LRCLIB', ...(!text && (on.canCaption(id) || canEar) ? { status: 'video' } : {}) };
}
/**
 * The same lyrics on the time of the audio that plays. Two witnesses: the video's captions know the words (cut.js: scenes and
 * intros), the sound itself knows the moment (hear.js). `moved`: they were off. Done once per song and audio; when neither
 * can tell, the lyrics stay as they are. `src`: where the player gets the audio.
 * The third witness is slow (listen.js, a minute): the first answer comes without it and says `ear: true` when it is worth
 * asking again with `ear`: 'now' (the song that plays) or 'next'. `ear: 'offer'`: it would be, but the user didn't turn it on.
 */
const SURE = 14; // the sound alone, this far ahead of any other place, was right in every song measured
const PLACED = 2; // raise it when the rules get better: every song is placed again
async function lyricsOnCut(id, src, ear = null) {
  const key = `lyr:${id}`, c = await kv.get(key, null), now = () => lyrics(id, c?.secs ?? 0);
  if (!c || await kv.get(`emb:${id}`, null)) return now();
  if (!c.text) { // nobody has these lyrics: the video's captions are the words, on their own time
    const video = on.wantOf(id)?.ytUrl ?? '', none = async () => ({ ...(await now()), status: 'none' });
    const save = async (text, cap, not) => {
      const cur = await kv.get(key, null); if (cur?.text) return now();
      await kv.set(key, text ? { ...cur, text, at: Date.now(), cap, cut: [], placed: `${PLACED} ${video || 'file'}` } : { ...cur, ...not });
      return text ? { ...(await now()), moved: true } : null;
    };
    if (ear) {
      const words = !c.noEar && await wordsOf(`${id} ${video}`, src, ear === 'now'); if (!words) return none();
      return await save(captionLrc(capOf(words)), 'ear', { noEar: true }) ?? none();
    }
    const cap = !c.noCap && on.canCaption(id) ? (await on.captions(id))?.cap : null;
    if (cap) { const r = await save(captionLrc(cap), cap.written.length ? 'written' : 'heard', { noCap: true }); if (r) return r; }
    return c.noEar ? none() : await listening() ? { ...(await now()), status: 'ear', ear: true } : { ...(await none()), ear: 'offer' };
  }
  const t = songOf(id), video = on.wantOf(id)?.ytUrl ?? '', mark = `${PLACED} ${video || 'file'}`, secs = c.secs || Math.round((t.durationMs || 0) / 1000);
  if (c.placed === mark && !c.weak) return now();
  if (c.placed === mark && !ear) return { ...(await now()), ear: await listening() || 'offer' };
  const [cap, heard, words] = await Promise.all([ear ? null : on.captions(id), hearSong(`${id} ${video}`, src, secs), ear && wordsOf(`${id} ${video}`, src, ear === 'now')]);
  if (ear && !words) return now(); // another song took its place: tried again when this one plays
  const cues = words || (cap?.cap ? captionCues(cap.cap) : null);
  if (!cues && !heard) return now(); // no answer: asked again another time
  const place = (text, own) => { // with what the video sings twice
    const p = placeOnce(text, own), more = p && cues?.length ? againOf(applyCut(parseLrc(p.text ?? text).lines, p.segs), cues) : null;
    return more ? { segs: [], lead: p.lead, text: toLrc(more) } : p;
  };
  const placeOnce = (text, own) => {
    const l = parseLrc(text);
    if (!l.synced) { const each = cues?.length ? timesOf(l.lines, cues) : null; return each && { segs: [], lead: 98, text: toLrc(each) }; }
    const said = cues?.length ? cutOf(l.lines, cues) : null, p = heard && placeLyrics(heard, l.lines, { secs: heard.secs, own });
    if (!cues?.length) return p;
    if (said?.length !== 0 && said?.length !== 1) { // in stretches, or sung at another pace: line by line
      const segs = said && ((heard && placeLyrics(heard, l.lines, { segs: said })?.segs) || said), each = said ? null : followOf(l.lines, cues) ?? timesOf(l.lines, cues);
      if (!segs && !each) return p;
      const now = fitOf(applyCut(l.lines, p?.segs ?? []), cues);
      if (!worth(now, fitOf(each ?? applyCut(l.lines, segs), cues), !!each)) return { segs: p?.segs ?? [], lead: 99 };
      return each ? { segs: [], lead: 99, text: toLrc(each) } : { segs, lead: 99 };
    }
    return p && Math.abs((p.segs[0]?.[1] ?? 0) - (said[0]?.[1] ?? 0)) < 1500 ? { ...p, lead: 99 } : { segs: said, lead: 99 };
  };
  let text = c.text, made = c.made, best = place(text, made);
  if (best?.text) text = best.text;
  if ((!best || best.lead === 98) && !c.picked) { // these don't fit, or have no times: another timed version may
    const client = lrclib(), name = { title: t.title, artist: t.artistName === 'Artista desconhecido' ? null : t.artistName, secs };
    for (const v of await findTimed(client.get, name)) {
      const p = place(v.text, v.secs); if (p && p.lead > (best?.lead ?? 0)) { best = p; text = p.text ?? v.text; made = v.secs; }
    }
    if (client.failed && !best) return now();
  }
  const cur = await kv.get(key, null);
  if (cur?.text !== c.text) return now(); // the user picked others meanwhile
  const cut = best?.segs ?? [], moved = text !== c.text || JSON.stringify(cut) !== JSON.stringify(c.cut ?? []);
  const weak = !cues?.length && !(best?.lead >= SURE) && !c.noEar; // only the sound spoke, and not loudly
  await kv.set(key, { ...c, text, made, cut, weak, placed: !video || (heard && cues) ? mark : '' }); // a song that couldn't be heard, or whose captions didn't come, is tried again
  return { ...(await now()), moved, ...(weak ? { ear: await listening() || 'offer' } : {}) };
}
/** What LRCLIB has for the words the user typed, for picking by hand. */
async function searchLyrics(id, q) {
  const secs = (await kv.get(`lyr:${id}`, null))?.secs ?? Math.round((songOf(id).durationMs || 0) / 1000), c = lrclib();
  const t = songOf(id), list = await searchTyped(c.get, q, { title: t.title, artist: t.artistName });
  if (!list && c.failed) throw err(503, tr('Não consegui buscar a letra. Tente de novo em instantes.'));
  return choices(list, secs);
}
async function pickedLyrics(id, text) {
  songOf(id);
  await kv.set(`lyr:${id}`, { text: String(text || '').slice(0, 200000), at: Date.now(), v: LYR, picked: true });
  return lyrics(id);
}

// ---------------------------------------------------------------- router
const err = (status, message) => Object.assign(new Error(message), { status });
const search = (q) => {
  const words = norm(q).split(/\s+/).filter(Boolean);
  const hit = (s) => { const n = norm(s); return words.every((w) => n.includes(w)); };
  const tracks = lib.tracks.filter((t) => hit(`${t.title} ${t.artistName} ${t.albumTitle}`)).sort((a, b) => +hit(b.title) - +hit(a.title)).slice(0, 50).map(dto);
  const al = albums().filter((a) => hit(`${a.title} ${a.artist.name}`)).slice(0, 12).map(albumDto);
  const ar = [...new Map(lib.tracks.filter((t) => hit(t.artistName)).map((t) => [artistId(t.artistName), { id: artistId(t.artistName), name: shownName(t.artistName) }])).values()].slice(0, 12);
  return { tracks, albums: al, artists: ar };
};

export async function handle(method, url, body) {
  const u = new URL(url, location.origin), p = u.pathname, q = u.searchParams;
  const limit = +(q.get('limit') || 0) || Infinity;
  let m;
  // identity
  if (p === '/api/me') return { id: 1, username: (await kv.get('profile', {})).displayName || tr('ouvinte'), isAdmin: false, local: true };
  if (p === '/api/me/profile') {
    const prof = await kv.get('profile', {});
    if (method === 'PATCH' || method === 'POST') {
      // the photo is a small JPEG data: URL (resized in the page), kept with the profile on this device
      const photo = body.avatar === null ? { avatar: null } : validAvatar(body.avatar) ? { avatar: body.avatar } : {};
      const next = { ...prof, ...(body.displayName ? { displayName: String(body.displayName).trim().slice(0, 40) } : {}), ...photo, prefs: { ...(prof.prefs ?? {}), ...(body.prefs ?? {}) } };
      await kv.set('profile', next); return { ok: true };
    }
    return { id: 1, username: tr('ouvinte'), isAdmin: false, displayName: prof.displayName || tr('ouvinte'), avatarHash: validAvatar(prof.avatar) ? prof.avatar : null, prefs: prof.prefs ?? {} };
  }
  if (p === '/api/me/recent') {
    const seen = []; const ps = await plays();
    for (let i = ps.length - 1; i >= 0 && seen.length < (limit === Infinity ? 12 : limit); i--) if (lib.byId.has(ps[i].t) && !seen.includes(ps[i].t)) seen.push(ps[i].t);
    return seen.map((id) => dto(lib.byId.get(id)));
  }
  if (p === '/api/me/history') { // Início + Smart Shuffle: [trackId, startedAt, playedMs, completed, skipped], oldest first
    const ps = await plays();
    return { events: ps.slice(-(limit === Infinity ? 5000 : limit)).map((x) => [x.t, x.at, x.ms, x.done ? 1 : 0, x.skip ? 1 : 0]) };
  }
  // PC app: what was played from the internet, kept apart from the library's plays (the songs aren't in the library)
  if (p === '/api/local/net-history') {
    const [ps, songs] = await Promise.all([kv.get('netPlays', []), kv.get('netSongs', {})]);
    return { events: ps.map((x) => [x.t, x.at, x.ms, x.done ? 1 : 0, x.skip ? 1 : 0]), tracks: Object.values(songs).map(on.dto) };
  }
  // PC app: the songs of the playlists and the likes, each once, most recently added first (Início starts from them)
  if (p === '/api/local/saved') {
    const all = [...(await playlists()).flatMap((pl) => pl.entries), ...(await likes()).map((l) => ({ t: l.id, at: l.at, o: l.o }))].sort((a, b) => b.at - a.at);
    const out = new Map();
    for (const e of all) if (!out.has(e.t)) { const t = lib.byId.has(e.t) ? dto(lib.byId.get(e.t)) : e.o ? on.dto(e.o) : null; if (t) out.set(e.t, t); }
    return [...out.values()];
  }
  // the queue as it was left, so that the next start goes on from there: [{ t, o? }] in the order it plays
  if (p === '/api/local/queue') {
    if (method === 'PUT') {
      const q0 = (body.ids ?? []).slice(0, 400).map((t) => ({ t, ...(on.isOnline(t) ? { o: on.stored(t) } : {}) }));
      await kv.set('lastQueue', { q: q0, pos: body.pos ?? 0, source: String(body.source ?? '').slice(0, 200) }); return { ok: true };
    }
    const k = await kv.get('lastQueue', null), at = k?.q[k.pos]?.t;
    const tracks = (k?.q ?? []).map((e) => (lib.byId.has(e.t) ? dto(lib.byId.get(e.t)) : e.o ? on.dto(e.o) : null)).filter(Boolean);
    return { tracks, pos: Math.max(0, tracks.findIndex((t) => t.id === at)), source: k?.source ?? '', id: at ?? null };
  }
  // every song the user already has, saved or heard here: discovery leaves them out
  if (p === '/api/local/known') {
    const out = new Set([...lib.byId.values()].map((t) => on.songKey(t.artistName, t.title)));
    const add = (o) => { if (o) out.add(on.songKey(o.artist, o.title)); };
    Object.values(await kv.get('netSongs', {})).forEach(add);
    (await likes()).forEach((l) => add(l.o));
    (await playlists()).forEach((pl) => pl.entries.forEach((e) => add(e.o)));
    (await kv.get('ytTaste', null))?.songs.forEach(add);
    return { keys: [...out] };
  }
  if (p === '/api/play-events') {
    const net = (body.events ?? []).filter((e) => on.isOnline(e.trackId) && e.playedMs >= 1000);
    if (net.length) {
      const songs = await kv.get('netSongs', {});
      const ps = [...await kv.get('netPlays', []), ...net.map((e) => ({ t: e.trackId, at: Date.parse(e.startedAt) || Date.now(), ms: e.playedMs, done: !!e.completed, skip: !!e.skipped }))].slice(-4000);
      for (const e of net) songs[e.trackId] = on.stored(e.trackId);
      const live = new Set(ps.map((x) => x.t));
      for (const id of Object.keys(songs)) if (!live.has(+id)) delete songs[id];
      await kv.set('netSongs', songs); await kv.set('netPlays', ps);
    }
    const ps = await plays();
    for (const e of body.events ?? []) if (lib.byId.has(e.trackId) && e.playedMs >= 1000) ps.push({ t: e.trackId, at: Date.parse(e.startedAt) || Date.now(), ms: e.playedMs, done: !!e.completed, skip: !!e.skipped });
    await kv.set('plays', ps.slice(-20000));
    return { accepted: (body.events ?? []).length };
  }
  // catalog
  if (p === '/api/tracks') return lib.tracks.slice(0, limit).map(dto);
  if ((m = /^\/api\/tracks\/(-?\d+)$/.exec(p)) && on.isOnline(+m[1])) return on.dto(on.wantOf(+m[1]));
  if ((m = /^\/api\/tracks\/(-?\d+)\/stream-url$/.exec(p)) && on.isOnline(+m[1])) return { url: await on.streamUrl(+m[1], { fresh: q.get('fresh') === '1' }), expiresInSec: 3 * 3600 };
  if ((m = /^\/api\/tracks\/(-?\d+)$/.exec(p))) { const t = lib.byId.get(+m[1]); if (!t) throw err(404, 'not found'); return dto(t); }
  if ((m = /^\/api\/tracks\/(-?\d+)\/stream-url$/.exec(p))) { const t = lib.byId.get(+m[1]); if (!t) throw err(404, 'not found'); const url = await playUrl(t); setTimeout(() => buildWaveform(t), 4000); return { url, expiresInSec: 86400 }; }
  if ((m = /^\/api\/tracks\/(-?\d+)\/lyrics$/.exec(p))) return method === 'PUT' ? pickedLyrics(+m[1], body?.text) : q.has('cut') ? lyricsOnCut(+m[1], q.get('src'), q.get('ear')) : lyrics(+m[1], Math.round(+q.get('secs')) || 0);
  if ((m = /^\/api\/tracks\/(-?\d+)\/lyrics\/search$/.exec(p))) return searchLyrics(+m[1], q.get('q') || '');
  if ((m = /^\/api\/tracks\/(\d+)\/waveform$/.exec(p))) { const w = await kv.get(`wf:${+m[1]}`, null); if (!w) throw err(404, 'sem waveform'); return w; }
  if (p === '/api/albums') {
    const list = albums();
    // the home page asks for a short list: show the most recently added first there
    if (limit <= 50) return list.sort((a, b) => b.addedAt - a.addedAt).slice(0, limit).map(albumDto);
    return list.sort((a, b) => norm(a.artist.name).localeCompare(norm(b.artist.name)) || (a.year ?? 0) - (b.year ?? 0)).slice(0, limit).map(albumDto);
  }
  if ((m = /^\/api\/albums\/(\d+)$/.exec(p))) {
    const a = albums().find((x) => x.id === +m[1]); if (!a) throw err(404, 'not found');
    return { ...albumDto(a), tracks: a.tracks.map(dto) };
  }
  if (p === '/api/artists') {
    const m2 = new Map();
    for (const t of lib.tracks) { const id = artistId(t.artistName); const a = m2.get(id) ?? m2.set(id, { id, name: t.artistName, albums: new Set(), trackCount: 0 }).get(id); a.albums.add(albumId(t)); a.trackCount++; }
    return [...m2.values()].sort((a, b) => norm(a.name).localeCompare(norm(b.name))).slice(0, limit).map((a) => ({ id: a.id, name: shownName(a.name), albumCount: a.albums.size, trackCount: a.trackCount }));
  }
  if ((m = /^\/api\/artists\/(\d+)$/.exec(p))) {
    const id = +m[1]; const ts = lib.tracks.filter((t) => artistId(t.artistName) === id || artistId(t.albumArtistName) === id);
    if (!ts.length) throw err(404, 'not found');
    return { id, name: shownName(ts.find((t) => artistId(t.artistName) === id)?.artistName ?? ts[0].albumArtistName), albums: albums(ts).sort((a, b) => (a.year ?? 0) - (b.year ?? 0)).map(albumDto) };
  }
  if (p === '/api/search') return search(q.get('q') || '');
  // grades: 1..6 per track ({ [id]: { g, at, o? } }); the theme decides how they are named
  if (p === '/api/grades') return Object.fromEntries(Object.entries(await kv.get('grades', {})).map(([k, v]) => [k, v.g]));
  if (p === '/api/grades/tracks') {
    return Object.entries(await kv.get('grades', {})).map(([k, v]) => {
      const id = +k, d = lib.byId.has(id) ? dto(lib.byId.get(id)) : v.o ? on.dto(v.o) : null;
      return d && { ...d, grade: v.g, gradedAt: v.at };
    }).filter(Boolean).sort((a, b) => b.grade - a.grade || b.gradedAt - a.gradedAt);
  }
  if ((m = /^\/api\/grades\/(-?\d+)$/.exec(p))) {
    const id = +m[1], gs = await kv.get('grades', {});
    if (method === 'PUT') {
      const g = Math.round(+body?.grade);
      if (!(g >= 1 && g <= 6)) throw err(400, 'nota inválida');
      gs[id] = { g, at: Date.now(), ...(on.isOnline(id) ? { o: on.stored(id) } : {}) };
    } else delete gs[id];
    await kv.set('grades', gs); return { grade: gs[id]?.g ?? 0 };
  }
  // likes
  if (p === '/api/likes/ids') return (await likes()).map((l) => l.id);
  if (p === '/api/likes') return (await likes()).slice().sort((a, b) => b.at - a.at).map((l) => (lib.byId.has(l.id) ? dto(lib.byId.get(l.id)) : l.o ? on.dto(l.o) : null)).filter(Boolean);
  if ((m = /^\/api\/likes\/(-?\d+)$/.exec(p))) {
    const id = +m[1], ls = (await likes()).filter((l) => l.id !== id);
    if (method === 'PUT') ls.push({ id, at: Date.now(), ...(on.isOnline(id) ? { o: on.stored(id) } : {}) });
    await kv.set('likes', ls); return { liked: method === 'PUT' };
  }
  // playlists
  if (p === '/api/playlists') {
    const pls = await playlists();
    if (method === 'POST') {
      const id = hashId('pl:' + Date.now() + Math.random());
      pls.push({ id, name: String(body.name).slice(0, 100), description: body.description ?? null, createdAt: Date.now(), updatedAt: Date.now(), entries: (body.trackIds ?? []).map((t, i) => ({ e: Date.now() * 1000 + i, t, at: Date.now(), ...(on.isOnline(t) ? { o: on.stored(t) } : {}) })) });
      await kv.set('playlists', pls); return { id };
    }
    return pls.slice().sort((a, b) => b.updatedAt - a.updatedAt).map((x) => plDto(x, false));
  }
  if ((m = /^\/api\/playlists\/(\d+)(\/.*)?$/.exec(p))) {
    const id = +m[1], rest = m[2] || '', pls = await playlists(), pl = pls.find((x) => x.id === id);
    if (!pl) throw err(404, 'not found');
    const save = async () => { pl.updatedAt = Date.now(); await kv.set('playlists', pls); return { ok: true }; };
    if (!rest && method === 'GET') return plDto(pl, true);
    if (!rest && method === 'PATCH') { if (body.name) pl.name = String(body.name).slice(0, 100); if (body.description !== undefined) pl.description = body.description; if (body.color !== undefined) pl.color = body.color || null; return save(); }
    if (!rest && method === 'DELETE') { await kv.set('playlists', pls.filter((x) => x.id !== id)); return { ok: true }; }
    if (rest === '/import') return null;
    if (rest === '/tracks' && method === 'POST') { pl.entries.push(...body.trackIds.filter((t) => lib.byId.has(t) || on.isOnline(t)).map((t, i) => ({ e: Date.now() * 1000 + i, t, at: Date.now(), ...(on.isOnline(t) ? { o: on.stored(t) } : {}) }))); return save(); }
    if ((m = /^\/tracks\/(\d+)$/.exec(rest)) && method === 'DELETE') { pl.entries = pl.entries.filter((e) => e.e !== +m[1]); return save(); }
    if (rest === '/sort') {
      const T = (e) => lib.byId.get(e.t) ?? {};
      const by = { title: (a, b) => norm(T(a).title).localeCompare(norm(T(b).title)), artist: (a, b) => norm(T(a).artistName).localeCompare(norm(T(b).artistName)) || norm(T(a).albumTitle).localeCompare(norm(T(b).albumTitle)) || (T(a).trackNo ?? 0) - (T(b).trackNo ?? 0),
        album: (a, b) => norm(T(a).albumTitle).localeCompare(norm(T(b).albumTitle)) || (T(a).trackNo ?? 0) - (T(b).trackNo ?? 0), added: (a, b) => b.at - a.at, duration: (a, b) => (T(a).durationMs ?? 0) - (T(b).durationMs ?? 0) }[body.by];
      if (by) pl.entries.sort(by); else if (body.by === 'reverse') pl.entries.reverse(); else if (body.by === 'shuffle') pl.entries.sort(() => Math.random() - 0.5);
      return save();
    }
    if (rest === '/shift') { const i = pl.entries.findIndex((e) => e.e === body.entryId), j = i + body.delta; if (i >= 0 && j >= 0 && j < pl.entries.length) [pl.entries[i], pl.entries[j]] = [pl.entries[j], pl.entries[i]]; return save(); }
    throw err(400, 'indisponível na edição local');
  }
  // radio / shuffle / rewind
  if (p === '/api/radio' && on.isOnline(+q.get('seed'))) { const s = +q.get('seed'); return [on.dto(on.wantOf(s)), ...(await on.similar({ id: s }).catch(() => []))]; }
  if (p === '/api/radio/similar' && on.isOnline(body.trackId ?? body.seed)) { const s = body.trackId ?? body.seed; return (await on.similar({ id: s }).catch(() => [])).filter((x) => !(body.exclude ?? []).includes(x.id)).slice(0, body.count ?? 8); }
  if (p === '/api/radio') return radio(+q.get('seed'), Math.min(200, limit === Infinity ? 50 : limit));
  if (p === '/api/radio/similar') return radio(body.trackId ?? body.seed, 50);
  // PC app: import a playlist / album from YouTube, Spotify, Deezer or Apple Music as a local playlist
  // (songs already on the PC link to the file; the rest stream on demand and ⇩ keeps them)
  if ((p === '/api/local/import-yt' || p === '/api/local/import-link') && on.ONLINE) {
    const r = await on.readLink(body.url, (n, total) => window.dispatchEvent(new CustomEvent('rm-import-progress', { detail: { n, total } })));
    if (!r.items.length) throw err(400, 'playlist vazia ou privada');
    const mine = new Map();
    for (const t of lib.byId.values()) mine.set(`${norm(t.artistName).split(' ')[0]}|${norm(t.title)}`, t.id);
    const pls = await playlists(), id = hashId('pl:' + Date.now() + Math.random()), now = Date.now();
    let existing = 0;
    const entries = r.items.map((w, i) => {
      const hit = mine.get(`${norm(w.artist).split(' ')[0]}|${norm(w.title)}`);
      if (hit) { existing++; return { e: now * 1000 + i, t: hit, at: now }; }
      return { e: now * 1000 + i, t: on.register(w), at: now, o: on.plainWant(w) };
    });
    pls.push({ id, name: String(body.name || r.title || tr`Playlist do ${r.source}`).slice(0, 100), description: tr`Importada do ${r.source}`, createdAt: now, updatedAt: now, cover: r.cover ?? null, entries });
    await kv.set('playlists', pls);
    // covers / albums for Spotify and YouTube songs come from the Deezer catalog, in the background
    // enrich() updates the registered (live) want objects; the saved entries get plain copies of them
    const need = entries.filter((e) => e.o && !e.o.deezerId).map((e) => on.wantOf(e.t)).filter(Boolean);
    if (need.length) {
      let dirty = 0;
      const flush = async () => {
        const all = await playlists(), pl = all.find((x) => x.id === id); if (!pl) return;
        const by = new Map(need.map((w) => [w.key, w]));
        pl.entries.forEach((e) => { if (e.o && by.has(e.o.key)) e.o = { ...e.o, ...on.plainWant(by.get(e.o.key)) }; });
        await kv.set('playlists', all); dirty = 0;
        window.dispatchEvent(new CustomEvent('rm-playlist', { detail: id }));
      };
      on.enrich(need, () => { if (++dirty >= 15) flush(); }).then(() => dirty && flush()).catch(() => {});
    }
    return { playlistId: id, total: r.items.length, existing, name: r.title, source: r.source, truncated: r.truncated || false };
  }
  if (p === '/api/smart-shuffle') return { order: await smartShuffle(body.trackIds ?? []) };
  if (p === '/api/rewind') return rewind(q.get('period') || 'month');
  // features that need the shared server: answered empty, the UI hides them in the local edition
  if (/^\/api\/(chat|blends|invites|uploads|jobs|discover|youtube|imports|remote|users|admin)/.test(p)) return method === 'GET' ? [] : {};
  if (p === '/api/ws-ticket') throw err(503, 'sem servidor');
  throw err(404, `indisponível na edição local (${p})`);
}

export const coverOf = (hash) => lib.covers.get(hash) ?? null;
export { get };

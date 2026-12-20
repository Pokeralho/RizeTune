// Streaming-only ("remote") tracks: the catalog entry lives in Postgres, the audio is proxied on demand
// from its source and never written to the server's disk.
import { createHash } from 'node:crypto';
import { pool } from './db.ts';
import { storeCover } from './covers.ts';
import { type CatalogTrack } from './worker/metadata.ts';
import { UA, runOk } from './worker/proc.ts';

async function upsertArtist(name: string): Promise<number> {
  const { rows } = await pool.query<{ id: number }>(
    `INSERT INTO artists(name) VALUES ($1) ON CONFLICT (name) DO UPDATE SET name = EXCLUDED.name RETURNING id`, [name]);
  return rows[0]!.id;
}

export async function createRemoteTrack(meta: CatalogTrack, sourceUrl: string | undefined, userId: number | null): Promise<number> {
  if (!meta.deezerId && sourceUrl) {
    // rows made before entries were keyed by their video (remote/<sha1 of title|artist>): reuse them, don't duplicate
    const { rows } = await pool.query<{ id: number }>(
      `UPDATE tracks SET missing = false WHERE id = (SELECT id FROM tracks WHERE remote AND source_url = $1 ORDER BY id LIMIT 1) RETURNING id`, [sourceUrl]);
    if (rows[0]) return rows[0].id;
  }
  let coverHash: string | null = null;
  if (meta.coverUrl) {
    const r = await fetch(meta.coverUrl, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(15_000) }).catch(() => null);
    if (r?.ok) coverHash = await storeCover(new Uint8Array(await r.arrayBuffer()));
  }
  const albumArtist = await upsertArtist(meta.albumArtist || meta.artist);
  const trackArtist = meta.artist === meta.albumArtist ? albumArtist : await upsertArtist(meta.artist);
  const al = await pool.query<{ id: number }>(
    `INSERT INTO albums(artist_id, title, year, cover_hash) VALUES ($1, $2, $3, $4)
     ON CONFLICT (artist_id, title) DO UPDATE SET year = COALESCE(EXCLUDED.year, albums.year), cover_hash = COALESCE(albums.cover_hash, EXCLUDED.cover_hash)
     RETURNING id`, [albumArtist, meta.album || 'Singles', meta.year, coverHash]);
  // without a catalog id, the source video tells entries apart: two uploads both cleaned to "Intro" by one channel are
  // different songs, and keying on title|artist alone would merge them into the first one's row
  const key = meta.deezerId ? `dz${meta.deezerId}`
    : sourceUrl ? `v${videoKey(sourceUrl)}`
    : createHash('sha1').update(`${meta.title}|${meta.artist}`.toLowerCase()).digest('hex').slice(0, 16);
  const { rows } = await pool.query<{ id: number }>(
    `INSERT INTO tracks (album_id, artist_id, title, track_no, disc_no, duration_ms, isrc, path, size_bytes, mtime_ms, container, codec, lossless,
       search_text, genre, source_url, added_by, remote, analyzed_at)
     VALUES ($1,$2,$3,$4,$5,$6,$7,$8,0,0,'stream','STREAM',false,$9,$10,$11,$12,true,now())
     ON CONFLICT (path) DO UPDATE SET missing = false, source_url = COALESCE(tracks.source_url, EXCLUDED.source_url)
     RETURNING id`,
    [al.rows[0]!.id, trackArtist, meta.title, meta.trackNo, meta.discNo, meta.durationMs || null, meta.isrc, `remote/${key}`,
      `${meta.title} ${meta.artist} ${meta.albumArtist} ${meta.album}`.toLowerCase(), meta.genre, sourceUrl ?? null, userId]);
  return rows[0]!.id;
}

// ---------------------------------------------------------------- transient stream cache
// yt-dlp fetches the audio into a short-lived temp file (outside the library, auto-deleted) and we serve it
// progressively while it downloads — robust against YouTube's direct-URL 403s, and seeking works.
import { spawn } from 'node:child_process';
import { existsSync, linkSync, mkdirSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { config } from './config.ts';
import { join } from 'node:path';
import { tmpdir } from 'node:os';

export const STREAM_DIR = join(config.assetsDir, 'stream-cache'); // shared by api + worker (SSD)
const MAX_CACHE_BYTES = 2 * 1024 ** 3;   // keep at most ~2 GB of transient audio
const MAX_AGE_MS = 6 * 3600_000;         // and nothing older than 6 h
mkdirSync(STREAM_DIR, { recursive: true });

export interface StreamFile { path: string; type: string; done: boolean; error?: string; started: number; finished: Promise<boolean> }
/** One download per source video, shared by every track/request/prefetch that points at it. */
const byVideo = new Map<string, StreamFile>();
const streams = new Map<number, StreamFile>();

export const videoKey = (url: string) =>
  /(?:[?&]v=|youtu\.be\/|shorts\/)([A-Za-z0-9_-]{11})/.exec(url)?.[1] ?? createHash('sha1').update(url).digest('hex').slice(0, 16);

function sweep() {
  try {
    const files = readdirSync(STREAM_DIR).map((f) => { const p = join(STREAM_DIR, f); const s = statSync(p); return { p, size: s.size, t: s.mtimeMs }; })
      .sort((a, b) => b.t - a.t);
    let total = 0;
    const active = [...byVideo.values()].filter((s) => !s.done).map((s) => s.path);
    for (const f of files) {
      total += f.size;
      if (active.some((a) => f.p.startsWith(a))) continue;
      if (total > MAX_CACHE_BYTES || Date.now() - f.t > MAX_AGE_MS) {
        rmSync(f.p, { force: true });
        for (const [k, s] of byVideo) if (s.path === f.p) byVideo.delete(k);
        for (const [id, s] of streams) if (s.path === f.p) streams.delete(id);
      }
    }
  } catch { /* ignore */ }
}
setInterval(sweep, 10 * 60_000).unref();

/** Start (or join) the yt-dlp fetch of one source page into the shared stream cache. */
export function fetchAudio(page: string): StreamFile {
  const key = videoKey(page);
  const cur = byVideo.get(key);
  if (cur && !cur.error) { try { statSync(cur.path); return cur; } catch { byVideo.delete(key); } }
  const path = join(STREAM_DIR, `v-${key}.m4a`);
  if (existsSync(`${path}.done`) && existsSync(path)) {           // fetched earlier (survives restarts)
    const e: StreamFile = { path, type: 'audio/mp4', done: true, started: Date.now(), finished: Promise.resolve(true) };
    byVideo.set(key, e); return e;
  }
  sweep();
  rmSync(path, { force: true });
  let resolve!: (ok: boolean) => void;
  const entry: StreamFile = { path, type: 'audio/mp4', done: false, started: Date.now(), finished: new Promise((r) => { resolve = r; }) };
  byVideo.set(key, entry);
  // m4a plays everywhere (ExoPlayer, Chrome, Safari, WebView2); --fixup never → the bytes we serve are the final bytes
  const p = spawn('yt-dlp', ['--no-warnings', '--no-playlist', '--no-part', '--no-continue', '--fixup', 'never', '-f', 'bestaudio[ext=m4a]/bestaudio[acodec^=mp4a]/bestaudio',
    '--js-runtimes', 'node', '-o', path, page], { stdio: ['ignore', 'ignore', 'pipe'] });
  let err = '';
  p.stderr.on('data', (d) => { err = (err + d).slice(-400); });
  // without this listener a missing yt-dlp (image built with WITH_YTDLP=false) is an uncaught 'error' event → crash
  p.on('error', (e) => {
    if (entry.done) return;
    entry.done = true; entry.error = `yt-dlp: ${e.message}`; byVideo.delete(key); resolve(false);
  });
  p.on('close', (code) => {
    if (entry.done) return;
    entry.done = true;
    if (code !== 0) { entry.error = err.trim().split('\n').pop() || `yt-dlp ${code}`; byVideo.delete(key); resolve(false); return; }
    try { writeFileSync(`${path}.done`, ''); } catch { /* ignore */ }
    resolve(true);
  });
  return entry;
}

// ---------------------------------------------------------------- speculative prefetch (search results → audio already arriving before the tap)
const sourceMemo = new Map<string, Promise<string>>();
const memoKey = (title: string, artist: string) => `${artist}|${title}`.toLowerCase();
/** findSource, memoised by title/artist so prefetch and the real play share one YouTube search. */
export function cachedSource(meta: CatalogTrack, findSource: (m: CatalogTrack) => Promise<{ url: string }>): Promise<string> {
  const k = memoKey(meta.title, meta.artist);
  let p = sourceMemo.get(k);
  if (!p) {
    p = findSource(meta).then((r) => r.url);
    p.catch(() => sourceMemo.delete(k));
    sourceMemo.set(k, p);
    if (sourceMemo.size > 500) sourceMemo.delete(sourceMemo.keys().next().value!);
  }
  return p;
}
const PREFETCH_SLOTS = 3;
let running = 0;
let queue: Array<() => Promise<unknown>> = [];
function pump() {
  while (running < PREFETCH_SLOTS && queue.length) {
    const job = queue.shift()!;
    running++;
    job().catch(() => {}).finally(() => { running--; pump(); });
  }
}
/** Replace pending prefetches with these (latest search wins); running ones finish and stay cached. */
export function prefetch(jobs: Array<() => Promise<unknown>>) { queue = jobs; pump(); }
export const prefetchPage = (page: string) => () => fetchAudio(page).finished;
export const prefetchCatalog = (meta: CatalogTrack, findSource: (m: CatalogTrack) => Promise<{ url: string }>) =>
  () => cachedSource(meta, findSource).then((u) => fetchAudio(u).finished);

/** Audio for a track: joins the shared per-video fetch and, when complete, leaves `<trackId>.m4a(.done)` for the worker. */
export async function streamFile(trackId: number, findSource: (m: CatalogTrack) => Promise<{ url: string }>): Promise<StreamFile> {
  const s = streams.get(trackId);
  if (s && !s.error) { try { statSync(s.path); return s; } catch { streams.delete(trackId); } }
  const { rows } = await pool.query(
    `SELECT t.title, t.duration_ms, t.isrc, t.source_url, ar.name AS artist, al.title AS album
     FROM tracks t JOIN artists ar ON ar.id = t.artist_id JOIN albums al ON al.id = t.album_id WHERE t.id = $1`, [trackId]);
  const t = rows[0];
  if (!t) throw new Error('not found');
  let page: string = t.source_url;
  if (!page) {
    page = await cachedSource({ deezerId: 0, title: t.title, artist: t.artist, albumArtist: t.artist, album: t.album, durationMs: t.duration_ms ?? 0,
      isrc: t.isrc, trackNo: null, discNo: null, year: null, genre: null, coverUrl: null, coverThumb: null, explicit: false }, findSource);
    await pool.query('UPDATE tracks SET source_url = $2 WHERE id = $1', [trackId, page]);
  }
  const entry = fetchAudio(page);
  streams.set(trackId, entry);
  const own = join(STREAM_DIR, `${trackId}.m4a`);
  // marker for the worker: "being fetched for playback, wait for it instead of downloading again"
  try { writeFileSync(`${own}.pending`, entry.path); } catch { /* ignore */ }
  void entry.finished.then((ok) => {
    try {
      if (ok) { rmSync(own, { force: true }); linkSync(entry.path, own); writeFileSync(`${own}.done`, ''); }
    } catch { /* ignore */ } finally { rmSync(`${own}.pending`, { force: true }); }
    if (!ok) streams.delete(trackId);
  });
  return entry;
}

// ---------------------------------------------------------------- on-demand stream resolution (direct URL; kept for reference/tools)
interface Resolved { url: string; type: string; exp: number; headers: Record<string, string> }
const cache = new Map<number, Resolved>();
const inflight = new Map<number, Promise<Resolved>>();

export function invalidate(trackId: number) { cache.delete(trackId); }

/** Find (once) the source page for a remote track, then ask yt-dlp for a fresh direct media URL (cached until it expires). */
export function resolveRemote(trackId: number, findSource: (m: CatalogTrack) => Promise<{ url: string }>): Promise<Resolved> {
  const c = cache.get(trackId);
  if (c && c.exp > Date.now() + 60_000) return Promise.resolve(c);
  let p = inflight.get(trackId);
  if (p) return p;
  p = (async () => {
    const { rows } = await pool.query(
      `SELECT t.title, t.duration_ms, t.isrc, t.source_url, ar.name AS artist, al.title AS album
       FROM tracks t JOIN artists ar ON ar.id = t.artist_id JOIN albums al ON al.id = t.album_id WHERE t.id = $1`, [trackId]);
    const t = rows[0];
    if (!t) throw new Error('not found');
    let page: string = t.source_url;
    if (!page) {
      page = (await findSource({ deezerId: 0, title: t.title, artist: t.artist, albumArtist: t.artist, album: t.album, durationMs: t.duration_ms ?? 0,
        isrc: t.isrc, trackNo: null, discNo: null, year: null, genre: null, coverUrl: null, coverThumb: null, explicit: false })).url;
      await pool.query('UPDATE tracks SET source_url = $2 WHERE id = $1', [trackId, page]);
    }
    // m4a first: plays everywhere (ExoPlayer, Chrome, Safari, WebView2)
    // the media host only accepts the exact request headers yt-dlp extracted with (User-Agent etc.)
    const r = await runOk('yt-dlp', ['--no-warnings', '--no-playlist', '--skip-download', '-f', 'bestaudio[ext=m4a]/bestaudio', '--js-runtimes', 'node',
      '--print', '%(url)s', '--print', '%(http_headers)j', page], { timeoutMs: 45_000 });
    const [url, hdrs] = r.stdout.toString().trim().split('\n');
    const u = new URL(url!);
    const mime = u.searchParams.get('mime') ?? 'audio/mp4';
    const exp = Number(u.searchParams.get('expire') ?? 0) * 1000 || Date.now() + 3 * 3600_000;
    let headers: Record<string, string> = {};
    try { headers = JSON.parse(hdrs ?? '{}'); } catch { /* none */ }
    const res: Resolved = { url: url!, type: decodeURIComponent(mime), exp, headers };
    cache.set(trackId, res);
    return res;
  })().finally(() => inflight.delete(trackId));
  inflight.set(trackId, p);
  return p;
}

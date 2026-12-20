// "Caçar" web ingestion pipeline (optional, INGEST_ENABLED=true): catalog metadata → deterministic source match → yt-dlp → FFmpeg tags → HDD library.
import { existsSync } from 'node:fs';
import { copyFile, mkdir, readdir, rename, rm, stat, writeFile } from 'node:fs/promises';
import { dirname, extname, join, relative, sep } from 'node:path';
import { config } from '../config.ts';
import { pool } from '../db.ts';
import { publish } from '../bus.ts';
import { libraryPath, safeName } from '../paths.ts';
import { indexFile } from '../scanner.ts';
import { analyzeTrack } from './analyze.ts';
import { fetchLyrics } from './lyrics.ts';
import { type CatalogTrack, findByIsrc, getCatalogTrack, matchCatalog, searchCatalog } from './metadata.ts';
import type { ImportItem } from '../importer.ts';
import { createRemoteTrack, STREAM_DIR } from '../remote.ts';

/** Queue the background download of a streaming track to the server library (deduped). */
export async function enqueueMaterialize(trackId: number, userId: number | null) {
  await pool.query(
    `INSERT INTO ingest_jobs (user_id, kind, payload, track_id)
     SELECT $1, 'override', $2, $3 WHERE NOT EXISTS (SELECT 1 FROM ingest_jobs WHERE kind = 'override' AND track_id = $3 AND status IN ('queued','running'))`,
    [userId, { trackId, auto: true }, trackId]);
}
import { UA, run, runOk } from './proc.ts';

export interface Job {
  id: number; user_id: number | null; kind: 'ingest' | 'override' | 'remote'; payload: IngestPayload; track_id: number | null;
  import_id?: number | null; position?: number | null;
}
export interface IngestPayload { deezerId?: number; query?: string; url?: string; trackId?: number; item?: ImportItem }

/** Sites yt-dlp may be pointed at. Every URL a job downloads from passes this, wherever it came from (body, import, DB). */
export const SOURCE_URL = /^https:\/\/([a-z0-9-]+\.)*(youtube\.com|youtu\.be|soundcloud\.com|bandcamp\.com)\//;
export const allowedSource = (url: unknown): string | undefined => typeof url === 'string' && url.length <= 2000 && SOURCE_URL.test(url) ? url : undefined;

/** Imported item → clean catalog metadata when possible; otherwise keep what the source gave us. */
async function resolveItem(it: ImportItem): Promise<{ meta: CatalogTrack; sourceUrl?: string }> {
  const id = (it.isrc ? await findByIsrc(it.isrc) : null) ?? await matchCatalog(it.title, it.artist, it.durationMs);
  if (id) return { meta: await getCatalogTrack(id) }; // studio version via deterministic source match
  const meta: CatalogTrack = { deezerId: 0, title: it.title, artist: it.artist.split(/,| & /)[0]!.trim() || 'Unknown Artist', albumArtist: it.artist.split(/,| & /)[0]!.trim() || 'Unknown Artist',
    album: it.album || 'Singles', durationMs: it.durationMs ?? 0, isrc: it.isrc ?? null, trackNo: null, discNo: null, year: null, genre: null, coverUrl: null, coverThumb: null, explicit: false };
  return { meta, sourceUrl: allowedSource(it.url) }; // no catalog match: use the exact video the user imported (or search)
}

const stagingDir = () => config.stagingDir ?? join(config.assetsDir, '..', 'staging');

async function progress(job: Job, stage: string, p: number) {
  await pool.query(`UPDATE ingest_jobs SET stage = $2, progress = $3, updated_at = now() WHERE id = $1`, [job.id, stage, p]);
  await publish({ type: 'ingest.progress', userId: job.user_id, jobId: job.id, stage, progress: p });
}

interface YtCandidate { id: string; title: string; channel?: string; duration?: number; url?: string; view_count?: number }

const BAD = /\b(live|ao vivo|en vivo|cover|karaoke|instrumental|remix|sped ?up|slowed|nightcore|8d|reverb|lyrics? video|1 hour|extended|teaser|reaction)\b/i;

/** Meld-style deterministic matching: duration distance + penalties; official/topic sources preferred. */
export function scoreCandidate(c: YtCandidate, want: CatalogTrack): number {
  const title = `${c.title} ${c.channel ?? ''}`.toLowerCase();
  const wantTitle = want.title.toLowerCase();
  let s = 0;
  if (c.duration) s += Math.min(60, Math.abs(c.duration - want.durationMs / 1000)) * 2;
  else s += 40;
  const bad = title.match(BAD);
  if (bad && !wantTitle.includes(bad[0])) s += 50;
  if (/ - topic$/i.test(c.channel ?? '')) s -= 15;
  if (/official (audio|music video)|audio oficial|\(audio\)/i.test(c.title)) s -= 6;
  if (!title.includes(wantTitle.slice(0, Math.min(12, wantTitle.length)))) s += 20;
  if (!title.includes(want.artist.toLowerCase().split(/[,&]/)[0]!.trim())) s += 8;
  return s;
}

export async function findSource(meta: CatalogTrack, exclude: string[] = []): Promise<{ url: string; title: string }> {
  const q = `${meta.artist} - ${meta.title}`;
  const r = await runOk('yt-dlp', ['--no-warnings', '--flat-playlist', '--dump-json', '--user-agent', UA, `ytsearch8:${q}`], { timeoutMs: 60_000 });
  const cands = r.stdout.toString().split('\n').filter(Boolean).map((l) => JSON.parse(l) as YtCandidate);
  if (!cands.length) throw new Error('nenhuma fonte encontrada');
  cands.sort((a, b) => scoreCandidate(a, meta) - scoreCandidate(b, meta));
  const best = cands.find((c) => !exclude.some((x) => x.includes(c.id))) ?? cands[0]!;
  return { url: best.url ?? `https://www.youtube.com/watch?v=${best.id}`, title: best.title };
}

async function download(job: Job, url: string, workDir: string): Promise<string> {
  // YouTube intermittently answers 403 on media URLs; a fresh extraction usually works
  for (let attempt = 1; ; attempt++) {
    try { return await downloadOnce(job, url, workDir); }
    catch (e) {
      if (attempt >= 3 || !/403|429|timed out|Connection reset|unable to download/i.test((e as Error).message)) throw e;
      await progress(job, `nova tentativa ${attempt + 1}/3`, 0.15);
      await new Promise((r) => setTimeout(r, 3000 * attempt));
    }
  }
}

async function downloadOnce(job: Job, url: string, workDir: string): Promise<string> {
  await mkdir(workDir, { recursive: true });
  let lastTick = 0;
  await runOk('yt-dlp', ['--no-warnings', '--no-playlist', '--newline', '-f', 'bestaudio/best', '-x', '--audio-format', 'opus', '--audio-quality', '0',
    '--js-runtimes', 'node', '-o', join(workDir, 'src.%(ext)s'), url], {
    timeoutMs: 15 * 60_000,
    onStdout: (l) => {
      const m = /\[download\]\s+([\d.]+)%/.exec(l);
      if (!m) return;
      // yt-dlp prints ~10 lines a second: report at most once a second (and never let a DB hiccup crash the worker)
      const now = Date.now();
      if (now - lastTick < 1000 && Number(m[1]) < 100) return;
      lastTick = now;
      progress(job, 'baixando', 0.15 + Number(m[1]) / 100 * 0.5).catch(() => {});
    },
  });
  const f = (await readdir(workDir)).find((x) => x.startsWith('src.') && !x.endsWith('.part'));
  if (!f) throw new Error('download não gerou arquivo');
  return join(workDir, f);
}

async function catalogFromUrl(url: string): Promise<CatalogTrack> {
  const r = await runOk('yt-dlp', ['--no-warnings', '--no-playlist', '--dump-json', '--skip-download', '--js-runtimes', 'node', url], { timeoutMs: 60_000 });
  const j = JSON.parse(r.stdout.toString());
  let artist = j.artist ?? j.creator ?? (j.channel ?? j.uploader ?? 'Unknown Artist').replace(/ - Topic$/, '');
  let title = j.track ?? j.title ?? 'Unknown';
  const m = !j.track && /^(.+?)\s+[-–—]\s+(.+)$/.exec(title);
  if (m) { artist = m[1]; title = m[2].replace(/\s*[([](official|audio|video|lyrics?)[^)\]]*[)\]]/gi, '').trim(); }
  // Try to upgrade to clean catalog metadata
  const hits = await searchCatalog(`${artist} ${title}`, 5).catch(() => []);
  const match = hits.find((h) => !j.duration || Math.abs(h.durationMs / 1000 - j.duration) <= 4);
  if (match) return getCatalogTrack(match.deezerId);
  return { deezerId: 0, title, artist, albumArtist: artist, album: j.album ?? 'Singles', durationMs: (j.duration ?? 0) * 1000, isrc: null,
    trackNo: null, discNo: null, year: j.release_year ?? null, genre: null, coverUrl: j.thumbnail ?? null, coverThumb: j.thumbnail ?? null, explicit: false };
}

/** Dedup: ISRC first, then normalised title + artist. */
export async function findExisting(meta: { isrc: string | null; title: string; artist: string }): Promise<number | null> {
  if (meta.isrc) {
    const r = await pool.query<{ id: number }>('SELECT id FROM tracks WHERE isrc = $1 AND NOT missing LIMIT 1', [meta.isrc]);
    if (r.rows[0]) return r.rows[0].id;
  }
  const r = await pool.query<{ id: number }>(
    `SELECT t.id FROM tracks t JOIN artists ar ON ar.id = t.artist_id
     WHERE lower(t.title) = lower($1) AND lower(ar.name) = lower($2) AND NOT t.missing LIMIT 1`, [meta.title, meta.artist]);
  return r.rows[0]?.id ?? null;
}

export async function processJob(job: Job): Promise<number> {
  const workDir = join(stagingDir(), `job-${job.id}`);
  try {
    await progress(job, 'metadados', 0.03);
    let meta: CatalogTrack;
    let itemSource: string | undefined;
    let override: { id: number; path: string } | null = null;
    if (job.kind === 'override') {
      const { rows } = await pool.query(
        `SELECT t.id, t.path, t.remote, t.source_url, t.title, t.isrc, t.track_no, t.disc_no, t.duration_ms, t.genre, ar.name AS artist, aa.name AS album_artist, al.title AS album, al.year
         FROM tracks t JOIN artists ar ON ar.id = t.artist_id JOIN albums al ON al.id = t.album_id JOIN artists aa ON aa.id = al.artist_id WHERE t.id = $1`,
        [job.payload.trackId]);
      const t = rows[0];
      if (!t) throw new Error('faixa não encontrada');
      override = { id: t.id, path: t.path };
      if (t.remote && t.source_url) itemSource = t.source_url; // "Baixar para o servidor": keep the audio the user was already streaming
      meta = { deezerId: 0, title: t.title, artist: t.artist, albumArtist: t.album_artist, album: t.album, durationMs: t.duration_ms ?? 0,
        isrc: t.isrc, trackNo: t.track_no, discNo: t.disc_no, year: t.year, genre: t.genre, coverUrl: null, coverThumb: null, explicit: false };
    } else if (job.payload.item) {
      // fast path: already in the library?
      const pre = await findExisting({ isrc: job.payload.item.isrc ?? null, title: job.payload.item.title, artist: job.payload.item.artist.split(/,| & /)[0]!.trim() });
      if (pre) { await finish(job, pre, 'já estava no acervo'); return pre; }
      ({ meta, sourceUrl: itemSource } = await resolveItem(job.payload.item));
    } else if (job.payload.deezerId) {
      meta = await getCatalogTrack(job.payload.deezerId);
    } else if (job.payload.url) {
      if (!allowedSource(job.payload.url)) throw new Error('fonte não permitida');
      meta = await catalogFromUrl(job.payload.url);
    } else if (job.payload.query) {
      const hits = await searchCatalog(job.payload.query, 1);
      if (!hits[0]) throw new Error('nada encontrado no catálogo');
      meta = await getCatalogTrack(hits[0].deezerId);
    } else throw new Error('payload inválido');

    if (!override) {
      const existing = await findExisting(meta);
      if (existing) { await finish(job, existing, 'já estava no acervo'); return existing; }
    }

    // Streaming-only import: register the track (metadata + cover), no audio download
    if (job.kind === 'remote') {
      // resolve the audio source now, so the first play doesn't pay for the search
      const source = itemSource ?? (await findSource(meta).catch(() => null))?.url;
      const id = await createRemoteTrack(meta, source, job.user_id);
      await finish(job, id, 'pronto (streaming)');
      await enqueueMaterialize(id, job.user_id);
      return id;
    }

    await progress(job, 'procurando fonte', 0.08);
    const direct = job.payload.url ?? itemSource;
    if (direct && !allowedSource(direct)) throw new Error('fonte não permitida');
    const src = direct ? { url: direct, title: '' } : await findSource(meta);

    await progress(job, 'baixando', 0.15);
    // already fully fetched for playback? reuse it instead of downloading again
    const cached = override ? join(STREAM_DIR, `${override.id}.m4a`) : null;
    let downloaded = "";
    // being fetched right now for playback? wait for it rather than pulling the same audio twice
    if (cached) for (let w = 0; w < 180 && existsSync(`${cached}.pending`) && !existsSync(`${cached}.done`); w++) await new Promise((r) => setTimeout(r, 1000));
    if (cached && existsSync(`${cached}.done`)) { await mkdir(workDir, { recursive: true }); downloaded = join(workDir, 'src.m4a'); await copyFile(cached, downloaded); }
    else {
      try { downloaded = await download(job, src.url, workDir); }
      catch (e) {
        // age-restricted / members-only / removed source → try the next best candidate (twice at most)
        if (!/sign in|age|confirm your age|members|unavailable|private video/i.test((e as Error).message)) throw e;
        const tried = [src.url];
        let last = e;
        for (let k = 0; k < 2; k++) {
          const alt = await findSource(meta, tried).catch(() => null);
          if (!alt || tried.includes(alt.url)) break;
          tried.push(alt.url);
          try { downloaded = await download(job, alt.url, workDir); src.url = alt.url; last = null; break; } catch (e2) { last = e2; }
        }
        if (last) throw last;
      }
    }

    await progress(job, 'padronizando', 0.7);
    const ext = extname(downloaded) || '.opus';
    const tagged = join(workDir, `tagged${ext}`);
    const md: Record<string, string | number | null> = {
      title: meta.title, artist: meta.artist, album_artist: meta.albumArtist, album: meta.album,
      track: meta.trackNo, disc: meta.discNo, date: meta.year, genre: meta.genre, ISRC: meta.isrc,
      comment: `RizeTune • ${src.url}`,
    };
    const args = ['-hide_banner', '-y', '-i', downloaded, '-map', '0:a', '-c', 'copy', '-map_metadata', '-1'];
    for (const [k, v] of Object.entries(md)) if (v !== null && v !== undefined && v !== '') args.push('-metadata', `${k}=${v}`);
    await runOk('ffmpeg', [...args, tagged], { timeoutMs: 120_000 });

    const albumDir = join(config.libraryDir, safeName(meta.albumArtist), safeName(meta.album));
    await mkdir(albumDir, { recursive: true });
    if (meta.coverUrl && !(await readdir(albumDir)).some((f) => /^cover\.(jpe?g|png|webp)$/i.test(f))) {
      const r = await fetch(meta.coverUrl, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(15_000) }).catch(() => null);
      if (r?.ok) await writeFile(join(albumDir, 'cover.jpg'), Buffer.from(await r.arrayBuffer()));
    }
    const prefix = meta.trackNo ? `${meta.discNo && meta.discNo > 1 ? `${meta.discNo}-` : ''}${String(meta.trackNo).padStart(2, '0')} - ` : '';
    let dest = join(albumDir, `${prefix}${safeName(meta.title)}${ext}`);
    if (override && existsSync(dest) && libraryPath(override.path) !== dest) dest = dest.replace(ext, ` [${job.id}]${ext}`);
    if (!override && existsSync(dest)) dest = dest.replace(ext, ` [${job.id}]${ext}`);

    await progress(job, 'catalogando', 0.82);
    if (override) {
      const oldAbs = libraryPath(override.path);
      const rel = relative(config.libraryDir, dest).split(sep).join('/');
      await moveFile(tagged, dest);
      if (oldAbs !== dest) await rm(oldAbs, { force: true });
      await pool.query('UPDATE tracks SET path = $2, remote = false WHERE id = $1', [override.id, rel]);
    } else {
      await moveFile(tagged, dest);
    }
    const st = await stat(dest);
    const rel = relative(config.libraryDir, dest).split(sep).join('/');
    const trackId = await indexFile(dest, rel, st.size, st.mtimeMs);
    await pool.query(
      `UPDATE tracks SET source_url = $2, isrc = COALESCE($3, isrc), genre = COALESCE($4, genre), added_by = COALESCE(added_by, $5),
         lyrics_status = NULL WHERE id = $1`,
      [trackId, src.url, meta.isrc, meta.genre, job.user_id]);

    await progress(job, 'analisando', 0.9);
    await analyzeTrack(trackId).catch(() => {});
    await progress(job, 'letras', 0.96);
    await fetchLyrics(trackId).catch(() => {});
    await finish(job, trackId, override ? 'fonte substituída' : 'pronto');
    return trackId;
  } finally {
    await rm(workDir, { recursive: true, force: true }).catch(() => {});
  }
}

async function moveFile(from: string, to: string) {
  await mkdir(dirname(to), { recursive: true });
  try { await rename(from, to); } catch { await copyFile(from, to); await rm(from, { force: true }); } // cross-device (SSD → HDD)
}

async function finish(job: Job, trackId: number, stage: string) {
  await pool.query(`UPDATE ingest_jobs SET status = 'done', stage = $2, progress = 1, track_id = $3, updated_at = now() WHERE id = $1`, [job.id, stage, trackId]);
  await publish({ type: 'track.ready', userId: job.user_id, jobId: job.id, trackId, stage });
  if (job.import_id) await addImportedTrack(job.import_id, trackId, job.position ?? 1e9, job.user_id);
  await publish({ type: 'library.updated', userId: null });
}

/** Place a finished import track into its playlist at its original position (idempotent). */
export async function addImportedTrack(importId: number, trackId: number, position: number, userId: number | null) {
  const { rows } = await pool.query<{ playlist_id: number; user_id: number }>('SELECT playlist_id, user_id FROM playlist_imports WHERE id = $1', [importId]);
  const imp = rows[0];
  if (!imp) return;
  await pool.query(
    `INSERT INTO playlist_tracks (playlist_id, track_id, position, added_by)
     SELECT $1, $2, $3, $4 WHERE NOT EXISTS (SELECT 1 FROM playlist_tracks WHERE playlist_id = $1 AND track_id = $2)`,
    [imp.playlist_id, trackId, position, userId ?? imp.user_id]);
  await pool.query('UPDATE playlists SET updated_at = now() WHERE id = $1', [imp.playlist_id]);
  await pool.query('UPDATE playlist_imports SET updated_at = now() WHERE id = $1', [importId]);
  await publish({ type: 'playlist.updated', userId: null, playlistId: imp.playlist_id });
  await publish({ type: 'import.progress', userId: imp.user_id, importId, playlistId: imp.playlist_id });
}

export async function failJob(job: Job, err: unknown) {
  const msg = err instanceof Error ? err.message : String(err);
  await pool.query(`UPDATE ingest_jobs SET status = 'error', error = $2, updated_at = now() WHERE id = $1`, [job.id, msg.slice(0, 500)]);
  await publish({ type: 'ingest.error', userId: job.user_id, jobId: job.id, error: msg.slice(0, 200) });
  if (job.import_id) await publish({ type: 'import.progress', userId: job.user_id, importId: job.import_id });
}

// Kept for tooling / tests
export const _internal = { run };

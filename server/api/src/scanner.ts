import { readdir, stat } from 'node:fs/promises';
import { basename, dirname, extname, join, relative, sep } from 'node:path';
import { parseFile } from 'music-metadata';
import { config } from './config.ts';
import { pool } from './db.ts';
import { findFolderArt, resetFolderArtCache, storeCover } from './covers.ts';

export const AUDIO_EXT = new Set(['.flac', '.mp3', '.m4a', '.mp4', '.aac', '.alac', '.opus', '.ogg', '.oga', '.wav', '.aif', '.aiff', '.wv', '.ape', '.dsf']);

export interface ScanState {
  running: boolean;
  startedAt: string | null;
  finishedAt: string | null;
  seen: number;
  added: number;
  updated: number;
  unchanged: number;
  missing: number;
  errors: { path: string; error: string }[];
}

export const scanState: ScanState = {
  running: false, startedAt: null, finishedAt: null,
  seen: 0, added: 0, updated: 0, unchanged: 0, missing: 0, errors: [],
};

async function* walk(dir: string): AsyncGenerator<string> {
  let entries;
  try {
    entries = await readdir(dir, { withFileTypes: true });
  } catch (e) {
    scanState.errors.push({ path: dir, error: String(e) });
    return;
  }
  for (const e of entries) {
    if (e.name.startsWith('.')) continue;
    const p = join(dir, e.name);
    if (e.isDirectory()) yield* walk(p);
    else if (e.isFile() && AUDIO_EXT.has(extname(e.name).toLowerCase())) yield p;
  }
}

const toPosix = (p: string) => p.split(sep).join('/');

/** "/Artist/Album/03 - Title.flac" → fallbacks when tags are missing. */
function pathFallback(rel: string) {
  const parts = rel.split('/');
  const file = basename(rel, extname(rel));
  const m = file.match(/^(?:(\d{1,2})[-.])?(\d{1,3})\s*[-._ ]\s*(.+)$/);
  return {
    title: (m ? m[3]! : file).trim(),
    trackNo: m ? Number(m[2]) : null,
    discNo: m?.[1] ? Number(m[1]) : null,
    album: parts.length >= 2 ? parts.at(-2)! : 'Unknown Album',
    artist: parts.length >= 3 ? parts.at(-3)! : 'Unknown Artist',
  };
}

function gainDb(v: unknown): number | null {
  if (v && typeof v === 'object' && 'dB' in v && typeof (v as { dB: unknown }).dB === 'number') return (v as { dB: number }).dB;
  return null;
}

const artistIds = new Map<string, number>();
const albumIds = new Map<string, number>();

async function artistId(name: string): Promise<number> {
  let id = artistIds.get(name);
  if (id === undefined) {
    const { rows } = await pool.query<{ id: number }>(
      `INSERT INTO artists(name) VALUES ($1) ON CONFLICT (name) DO UPDATE SET name = EXCLUDED.name RETURNING id`, [name]);
    id = rows[0]!.id;
    artistIds.set(name, id);
  }
  return id;
}

async function albumId(artist: number, title: string, year: number | null, coverHash: string | null): Promise<number> {
  const key = `${artist}\u0000${title}`;
  const cached = albumIds.get(key);
  if (cached !== undefined && !coverHash) return cached;
  const { rows } = await pool.query<{ id: number }>(
    `INSERT INTO albums(artist_id, title, year, cover_hash) VALUES ($1, $2, $3, $4)
     ON CONFLICT (artist_id, title) DO UPDATE
       SET year = COALESCE(EXCLUDED.year, albums.year),
           cover_hash = COALESCE(EXCLUDED.cover_hash, albums.cover_hash)
     RETURNING id`, [artist, title, year, coverHash]);
  albumIds.set(key, rows[0]!.id);
  return rows[0]!.id;
}

export async function indexFile(abs: string, rel: string, size: number, mtimeMs: number): Promise<number> {
  const meta = await parseFile(abs, { duration: true, skipCovers: false });
  const { common: c, format: f } = meta;
  const fb = pathFallback(rel);

  const artistName = (c.albumartist || c.artist || fb.artist).trim();
  const trackArtistName = (c.artist || artistName).trim();
  const albumTitle = (c.album || fb.album).trim();
  const title = (c.title || fb.title).trim();

  let coverHash: string | null = null;
  const pic = c.picture?.find((p) => /front|cover/i.test(p.type ?? '')) ?? c.picture?.[0];
  if (pic) coverHash = await storeCover(pic.data);
  if (!coverHash) {
    const art = await findFolderArt(dirname(abs));
    if (art) coverHash = await storeCover(art);
  }

  const albumArtist = await artistId(artistName);
  const trackArtist = trackArtistName === artistName ? albumArtist : await artistId(trackArtistName);
  const album = await albumId(albumArtist, albumTitle, c.year ?? null, coverHash);

  const { rows } = await pool.query<{ id: number; inserted: boolean }>(
    `INSERT INTO tracks (album_id, artist_id, title, track_no, disc_no, duration_ms, isrc, path, size_bytes, mtime_ms,
       container, codec, lossless, bitrate, sample_rate, bit_depth, channels, replaygain_track_db, replaygain_album_db, search_text, genre)
     VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15,$16,$17,$18,$19,$20,$21)
     ON CONFLICT (path) DO UPDATE SET
       album_id = EXCLUDED.album_id, artist_id = EXCLUDED.artist_id, title = EXCLUDED.title,
       track_no = EXCLUDED.track_no, disc_no = EXCLUDED.disc_no, duration_ms = EXCLUDED.duration_ms,
       isrc = EXCLUDED.isrc, size_bytes = EXCLUDED.size_bytes, mtime_ms = EXCLUDED.mtime_ms,
       container = EXCLUDED.container, codec = EXCLUDED.codec, lossless = EXCLUDED.lossless,
       bitrate = EXCLUDED.bitrate, sample_rate = EXCLUDED.sample_rate, bit_depth = EXCLUDED.bit_depth,
       channels = EXCLUDED.channels, replaygain_track_db = EXCLUDED.replaygain_track_db,
       replaygain_album_db = EXCLUDED.replaygain_album_db, search_text = EXCLUDED.search_text,
       genre = COALESCE(EXCLUDED.genre, tracks.genre),
       missing = false, analyzed_at = NULL, has_waveform = false, updated_at = now()
     RETURNING id, (xmax = 0) AS inserted`,
    [
      album, trackArtist, title,
      c.track?.no ?? fb.trackNo, c.disk?.no ?? fb.discNo,
      f.duration != null ? Math.round(f.duration * 1000) : null,
      c.isrc?.[0] ?? null, rel, size, Math.round(mtimeMs),
      f.container ?? null, f.codec ?? null, f.lossless ?? null,
      f.bitrate != null ? Math.round(f.bitrate) : null, f.sampleRate ?? null, f.bitsPerSample ?? null, f.numberOfChannels ?? null,
      gainDb(c.replaygain_track_gain), gainDb(c.replaygain_album_gain),
      `${title} ${trackArtistName} ${artistName} ${albumTitle}`.toLowerCase(),
      c.genre?.[0] ?? null,
    ]);
  if (rows[0]!.inserted) scanState.added++; else scanState.updated++;
  return rows[0]!.id;
}

/**
 * Incremental scan of LIBRARY_DIR: only files whose size/mtime changed are re-parsed.
 * Files that disappeared are flagged `missing` (not deleted, so playlists/history stay intact).
 */
export async function scanLibrary(log: (m: string) => void = console.log): Promise<ScanState> {
  if (scanState.running) return scanState;
  Object.assign(scanState, {
    running: true, startedAt: new Date().toISOString(), finishedAt: null,
    seen: 0, added: 0, updated: 0, unchanged: 0, missing: 0, errors: [],
  });
  artistIds.clear(); albumIds.clear(); resetFolderArtCache();
  try {
    // rows uploaded/ingested while the walk runs are not in the snapshot and must not be flagged missing at the end
    const t0 = (await pool.query<{ t0: string }>('SELECT now()::text AS t0')).rows[0]!.t0;
    const known = new Map<string, { id: number; size: number; mtime: number }>();
    for (const r of (await pool.query<{ id: number; path: string; size_bytes: number; mtime_ms: number }>(
      'SELECT id, path, size_bytes, mtime_ms FROM tracks WHERE NOT remote')).rows) {
      known.set(r.path, { id: r.id, size: r.size_bytes, mtime: r.mtime_ms });
    }
    const seenPaths: string[] = [];
    for await (const abs of walk(config.libraryDir)) {
      const rel = toPosix(relative(config.libraryDir, abs));
      scanState.seen++;
      seenPaths.push(rel);
      try {
        const st = await stat(abs);
        const k = known.get(rel);
        if (k && k.size === st.size && k.mtime === Math.round(st.mtimeMs)) {
          scanState.unchanged++;
          continue;
        }
        await indexFile(abs, rel, st.size, st.mtimeMs);
      } catch (e) {
        scanState.errors.push({ path: rel, error: e instanceof Error ? e.message : String(e) });
      }
      if (scanState.seen % 500 === 0) log(`scan: ${scanState.seen} files…`);
    }
    // restore anything seen; flag missing only rows from the snapshot that nobody touched since (an ingest override
    // may have moved a row to a path the walk had already passed)
    const res = await pool.query(
      `UPDATE tracks SET missing = NOT (path = ANY($1::text[])), updated_at = now()
       WHERE NOT remote AND missing IS DISTINCT FROM NOT (path = ANY($1::text[]))
         AND (path = ANY($1::text[]) OR (id = ANY($2::int[]) AND updated_at < $3::timestamptz))`,
      [seenPaths, [...known.values()].map((k) => k.id), t0]);
    const { rows } = await pool.query<{ n: number }>('SELECT count(*)::int AS n FROM tracks WHERE missing');
    scanState.missing = rows[0]!.n;
    log(`scan done: seen=${scanState.seen} added=${scanState.added} updated=${scanState.updated} ` +
      `unchanged=${scanState.unchanged} missing=${scanState.missing} flagsChanged=${res.rowCount} errors=${scanState.errors.length}`);
  } finally {
    scanState.running = false;
    scanState.finishedAt = new Date().toISOString();
  }
  return scanState;
}

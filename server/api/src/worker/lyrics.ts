// Lyrics from LRCLIB (synced LRC preferred), cached on the SSD as files.
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { config } from '../config.ts';
import { pool } from '../db.ts';
import { fetchJson } from './proc.ts';

interface LrcLibHit { id: number; trackName: string; artistName: string; albumName: string; duration: number; instrumental: boolean; plainLyrics: string | null; syncedLyrics: string | null }

const dir = () => join(config.assetsDir, 'lyrics');
export const lyricsFile = (id: number, synced: boolean) => join(dir(), `${id}.${synced ? 'lrc' : 'txt'}`);

export async function fetchLyrics(trackId: number): Promise<string> {
  const { rows } = await pool.query<{ title: string; artist: string; album: string; duration_ms: number | null }>(
    `SELECT t.title, ar.name AS artist, al.title AS album, t.duration_ms
     FROM tracks t JOIN artists ar ON ar.id = t.artist_id JOIN albums al ON al.id = t.album_id WHERE t.id = $1`, [trackId]);
  const t = rows[0];
  if (!t) return 'none';
  const dur = t.duration_ms ? Math.round(t.duration_ms / 1000) : null;
  const title = t.title.replace(/\s*[([](feat\.?|ft\.?|with)\b[^)\]]*[)\]]/gi, '').trim();

  let hit: LrcLibHit | null = null;
  try {
    const q = new URLSearchParams({ artist_name: t.artist, track_name: title, album_name: t.album });
    if (dur) q.set('duration', String(dur));
    hit = await fetchJson<LrcLibHit>(`https://lrclib.net/api/get?${q}`);
  } catch (e) {
    if ((e as { status?: number }).status !== 404) throw e;
  }
  if (!hit || (!hit.syncedLyrics && !hit.plainLyrics)) {
    const q = new URLSearchParams({ track_name: title, artist_name: t.artist });
    const list = await fetchJson<LrcLibHit[]>(`https://lrclib.net/api/search?${q}`).catch(() => []);
    const ok = list.filter((h) => !dur || Math.abs(h.duration - dur) <= 3);
    hit = ok.find((h) => h.syncedLyrics) ?? ok.find((h) => h.plainLyrics) ?? null;
  }

  let status = 'none';
  await mkdir(dir(), { recursive: true });
  if (hit?.syncedLyrics) { await writeFile(lyricsFile(trackId, true), hit.syncedLyrics); status = 'synced'; }
  else if (hit?.plainLyrics) { await writeFile(lyricsFile(trackId, false), hit.plainLyrics); status = 'plain'; }
  else if (hit?.instrumental) status = 'none';
  await pool.query('UPDATE tracks SET lyrics_status = $2 WHERE id = $1', [trackId, status]);
  return status;
}

export interface LyricLine { t: number; text: string; words?: { t: number; text: string }[] }

const TS = /\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?\]/g;
const toMs = (m: string, s: string, f?: string) => Number(m) * 60000 + Number(s) * 1000 + (f ? Number(f.padEnd(3, '0')) : 0);

/** Parses LRC and Enhanced LRC (<mm:ss.xx> word timings). */
export function parseLrc(src: string): LyricLine[] {
  const out: LyricLine[] = [];
  for (const raw of src.split(/\r?\n/)) {
    const stamps = [...raw.matchAll(TS)];
    if (!stamps.length) continue;
    let text = raw.replace(TS, '').trim();
    let words: LyricLine['words'];
    if (/<\d{1,2}:\d{2}[.:]\d{1,3}>/.test(text)) {
      words = [...text.matchAll(/<(\d{1,2}):(\d{2})[.:](\d{1,3})>\s*([^<]*)/g)]
        .map((w) => ({ t: toMs(w[1]!, w[2]!, w[3]), text: w[4]!.trim() })).filter((w) => w.text);
      text = words.map((w) => w.text).join(' ');
    }
    for (const s of stamps) out.push({ t: toMs(s[1]!, s[2]!, s[3]), text, ...(words ? { words } : {}) });
  }
  return out.sort((a, b) => a.t - b.t);
}

export async function readLyrics(trackId: number, status: string | null) {
  if (status === 'synced') return { synced: true, lines: parseLrc(await readFile(lyricsFile(trackId, true), 'utf8')) };
  if (status === 'plain') return { synced: false, lines: (await readFile(lyricsFile(trackId, false), 'utf8')).split(/\r?\n/).map((text) => ({ t: -1, text })) };
  return null;
}

// Clean catalog metadata (title/artist/album/ISRC/cover) from Deezer's public API — no key needed.
import { fetchJson } from './proc.ts';

export interface CatalogTrack {
  deezerId: number;
  title: string;
  artist: string;
  albumArtist: string;
  album: string;
  durationMs: number;
  isrc: string | null;
  trackNo: number | null;
  discNo: number | null;
  year: number | null;
  genre: string | null;
  coverUrl: string | null;
  coverThumb: string | null;
  explicit: boolean;
}

interface DzSearchItem {
  id: number; title: string; duration: number; explicit_lyrics?: boolean;
  artist: { name: string }; album: { id: number; title: string; cover_medium?: string; cover_xl?: string };
}

export async function searchCatalog(q: string, limit = 20): Promise<CatalogTrack[]> {
  let r = await fetchJson<{ data?: DzSearchItem[]; error?: { code?: number; message?: string } }>(`https://api.deezer.com/search?limit=${limit}&q=${encodeURIComponent(q)}`);
  if (r.error?.code === 4) { // over Deezer's quota (HTTP 200 + error body): wait and try once more instead of reading it as "no match"
    await new Promise((res) => setTimeout(res, 2000));
    r = await fetchJson(`https://api.deezer.com/search?limit=${limit}&q=${encodeURIComponent(q)}`);
  }
  if (r.error) throw new Error(`Deezer: ${r.error.message ?? r.error.code}`);
  return (r.data ?? []).map((d) => ({
    deezerId: d.id, title: d.title, artist: d.artist.name, albumArtist: d.artist.name, album: d.album.title,
    durationMs: d.duration * 1000, isrc: null, trackNo: null, discNo: null, year: null, genre: null,
    coverUrl: d.album.cover_xl ?? null, coverThumb: d.album.cover_medium ?? null, explicit: !!d.explicit_lyrics,
  }));
}

export async function findByIsrc(isrc: string): Promise<number | null> {
  const t = await fetchJson<any>(`https://api.deezer.com/track/isrc:${encodeURIComponent(isrc)}`).catch(() => null);
  return t && !t.error && t.id ? t.id : null;
}

/** " - 2011 Remaster", " - Radio Edit"…: cut from the first spaced dash when a version word follows it (linear time). */
function dropVersionSuffix(s: string): string {
  const dash = /(?<=\s)-(?=\s)/.exec(s);
  if (!dash || !/remaster|version|edit|mix/i.test(s.slice(dash.index + 1))) return s;
  return s.slice(0, dash.index).trimEnd();
}

/** Comparable form of a title/artist. Input is capped: real titles are short, and the regexes stay fast on hostile text. */
export const norm = (s: string) => dropVersionSuffix(s.slice(0, 300).normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase()
  .replace(/\s*[([].*?[)\]]/g, '')).replace(/[^\p{L}\p{N} ]/gu, ' ').replace(/\s+/g, ' ').trim();

/** Best catalog match for an imported (title, artist, duration) — tolerant to "feat.", remaster tags, accents. */
export async function matchCatalog(title: string, artist: string, durationMs?: number): Promise<number | null> {
  const firstArtist = artist.split(/,|&| x | feat\.? /i)[0]!.trim();
  const hits = await searchCatalog(`${firstArtist} ${title}`, 10).catch(() => []);
  const nt = norm(title), na = norm(firstArtist);
  if (!nt) return null; // nothing comparable left: never accept "any song of the right length"
  let best: { id: number; s: number } | null = null;
  for (const h of hits) {
    const ht = norm(h.title), ha = norm(h.artist);
    const titleOk = ht === nt || ht.startsWith(nt) || nt.startsWith(ht);
    const artistOk = !!ha && !!na && (ha.includes(na) || na.includes(ha));
    if (!titleOk || !artistOk) continue;
    const dd = durationMs ? Math.abs(h.durationMs - durationMs) / 1000 : 0;
    if (durationMs && dd > 10) continue;
    const s = dd + (ht === nt ? 0 : 3);
    if (!best || s < best.s) best = { id: h.deezerId, s };
  }
  return best?.id ?? null;
}

export async function getCatalogTrack(deezerId: number): Promise<CatalogTrack> {
  const t = await fetchJson<any>(`https://api.deezer.com/track/${deezerId}`);
  if (t.error) throw new Error(`deezer: ${t.error.message ?? 'track not found'}`);
  let albumArtist = t.artist?.name ?? 'Unknown Artist';
  let genre: string | null = null;
  try {
    const al = await fetchJson<any>(`https://api.deezer.com/album/${t.album.id}`);
    albumArtist = al.artist?.name ?? albumArtist;
    genre = al.genres?.data?.[0]?.name ?? null;
  } catch { /* optional */ }
  return {
    deezerId, title: t.title, artist: t.artist?.name ?? 'Unknown Artist', albumArtist, album: t.album?.title ?? 'Singles',
    durationMs: (t.duration ?? 0) * 1000, isrc: t.isrc ?? null, trackNo: t.track_position ?? null, discNo: t.disk_number ?? null,
    year: t.release_date ? Number(String(t.release_date).slice(0, 4)) || null : null, genre,
    coverUrl: t.album?.cover_xl ?? null, coverThumb: t.album?.cover_medium ?? null, explicit: !!t.explicit_lyrics,
  };
}

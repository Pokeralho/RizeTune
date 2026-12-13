// Read playlists/albums from Spotify and YouTube (YouTube Music) into a normalized track list.
import { runOk, UA } from './worker/proc.ts';

export interface ImportItem { title: string; artist: string; album?: string; durationMs?: number; isrc?: string; url?: string }
export interface ImportSource { source: 'spotify' | 'youtube'; title: string; cover?: string; items: ImportItem[]; truncated?: boolean }

const MAX_ITEMS = 5000;

export function detectSource(url: string): { source: 'spotify' | 'youtube'; kind: string; id: string } | null {
  const sp = /^(?:https?:\/\/open\.spotify\.com\/(?:intl-[a-z-]+\/)?(playlist|album|track)\/([A-Za-z0-9]+)|spotify:(playlist|album|track):([A-Za-z0-9]+))/.exec(url.trim());
  if (sp) return { source: 'spotify', kind: sp[1] ?? sp[3]!, id: sp[2] ?? sp[4]! };
  const u = (() => { try { return new URL(url.trim()); } catch { return null; } })();
  if (u && /(^|\.)youtube\.com$|(^|\.)youtu\.be$/.test(u.hostname)) {
    const list = u.searchParams.get('list');
    if (list) return { source: 'youtube', kind: 'playlist', id: list };
  }
  return null;
}

// ---------------------------------------------------------------- Spotify
async function spotifyToken(): Promise<string | null> {
  const id = process.env.SPOTIFY_CLIENT_ID, secret = process.env.SPOTIFY_CLIENT_SECRET;
  if (!id || !secret) return null;
  const r = await fetch('https://accounts.spotify.com/api/token', {
    method: 'POST', signal: AbortSignal.timeout(10_000),
    headers: { Authorization: 'Basic ' + Buffer.from(`${id}:${secret}`).toString('base64'), 'Content-Type': 'application/x-www-form-urlencoded' },
    body: 'grant_type=client_credentials',
  });
  return r.ok ? ((await r.json()) as { access_token: string }).access_token : null;
}

/** Official Web API (optional, needs SPOTIFY_CLIENT_ID/SECRET): full pagination + ISRC + album. */
async function spotifyApi(kind: string, id: string, token: string): Promise<ImportSource> {
  const auth = async (u: string) => {
    const r = await fetch(u, { headers: { Authorization: `Bearer ${token}` }, signal: AbortSignal.timeout(15_000) });
    if (!r.ok) throw new Error(`Spotify API HTTP ${r.status}`);
    return r.json() as Promise<any>;
  };
  const mapTrack = (t: any, albumName?: string): ImportItem | null => t && t.name ? ({
    title: t.name, artist: (t.artists ?? []).map((a: any) => a.name).join(', '), album: t.album?.name ?? albumName,
    durationMs: t.duration_ms, isrc: t.external_ids?.isrc,
  }) : null;
  if (kind === 'track') { const t = await auth(`https://api.spotify.com/v1/tracks/${id}`); return { source: 'spotify', title: t.name, cover: t.album?.images?.[0]?.url, items: [mapTrack(t)!] }; }
  const head = await auth(`https://api.spotify.com/v1/${kind}s/${id}`);
  const items: ImportItem[] = [];
  let next: string | null = kind === 'playlist'
    ? `https://api.spotify.com/v1/playlists/${id}/tracks?limit=100&fields=next,items(track(name,duration_ms,external_ids,artists(name),album(name)))`
    : `https://api.spotify.com/v1/albums/${id}/tracks?limit=50`;
  while (next && items.length < MAX_ITEMS) {
    const page = await auth(next);
    for (const it of page.items ?? []) { const m = mapTrack(kind === 'playlist' ? it.track : it, head.name); if (m) items.push(m); }
    next = page.next;
  }
  return { source: 'spotify', title: head.name, cover: head.images?.[0]?.url, items };
}

/** No-key fallback: the public embed page carries the track list (title, artists, duration). */
export async function spotifyEmbed(kind: string, id: string): Promise<ImportSource> {
  const r = await fetch(`https://open.spotify.com/embed/${kind}/${id}`, { headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36' }, signal: AbortSignal.timeout(15_000) });
  if (!r.ok) throw new Error(`Spotify respondeu HTTP ${r.status} (playlist privada?)`);
  const html = await r.text();
  const m = /<script id="__NEXT_DATA__" type="application\/json">([\s\S]*?)<\/script>/.exec(html);
  if (!m) throw new Error('não consegui ler a playlist do Spotify');
  const e = JSON.parse(m[1]!)?.props?.pageProps?.state?.data?.entity;
  if (!e) throw new Error('playlist do Spotify vazia ou privada');
  const list: any[] = e.trackList ?? (kind === 'track' ? [{ title: e.name ?? e.title, subtitle: (e.artists ?? []).map((a: any) => a.name).join(', '), duration: e.duration?.totalMilliseconds ?? e.duration }] : []);
  const cover = (e.coverArt?.sources ?? e.visualIdentity?.image ?? []).sort((a: any, b: any) => (b.width ?? 0) - (a.width ?? 0))[0]?.url;
  return {
    source: 'spotify', title: e.name ?? e.title ?? 'Spotify', cover,
    // the public embed lists at most 100 tracks; full lists need SPOTIFY_CLIENT_ID/SECRET
    truncated: kind === 'playlist' && list.length >= 100,
    items: list.filter((t) => t.title).slice(0, MAX_ITEMS).map((t) => ({
      title: t.title, artist: String(t.subtitle ?? '').replace(/ /g, ' '), album: kind === 'album' ? (e.name ?? undefined) : undefined,
      durationMs: typeof t.duration === 'number' ? t.duration : undefined,
    })),
  };
}

/** Track ids in pasted text — Spotify desktop/web: open a playlist, Ctrl+A, Ctrl+C gives one link per track. */
export function spotifyTrackIds(text: string): string[] {
  const ids = new Set<string>();
  for (const m of text.matchAll(/(?:open\.spotify\.com\/(?:intl-[a-z-]+\/)?track\/|spotify:track:)([A-Za-z0-9]{22})/g)) ids.add(m[1]!);
  return [...ids].slice(0, MAX_ITEMS);
}

/** Resolve pasted track ids one by one through the public track embed (no key, no 100 cap — just slower). */
export async function resolveSpotifyTracks(ids: string[], onChunk: (items: ImportItem[], offset: number) => Promise<void>, chunk = 20) {
  const one = async (id: string): Promise<ImportItem | null> => {
    for (let a = 0; a < 3; a++) {
      try { return (await spotifyEmbed('track', id)).items[0] ?? null; }
      catch { await new Promise((r) => setTimeout(r, 1000 * (a + 1))); }
    }
    return null;
  };
  for (let i = 0; i < ids.length; i += chunk) {
    const part = ids.slice(i, i + chunk), out: (ImportItem | null)[] = new Array(part.length).fill(null);
    let next = 0;
    await Promise.all(Array.from({ length: 4 }, async () => { while (next < part.length) { const k = next++; out[k] = await one(part[k]!); } }));
    await onChunk(out.filter((x): x is ImportItem => !!x), i);
  }
}

// ---------------------------------------------------------------- YouTube
const NOISE = /\s*[([【]\s*(?:official|oficial|video|vídeo|audio|áudio|lyric|lyrics|letra|visualizer|hd|4k|mv|m\/v|clipe|performance video|music video)[^)\]】]*[)\]】]/gi;
export function cleanYtTitle(raw: string, channel: string): { title: string; artist: string } {
  let title = raw.replace(NOISE, '').replace(/\s*\|.*$/, '').trim();
  let artist = channel.replace(/ - Topic$/i, '').replace(/VEVO$/i, '').trim();
  const m = /^(.+?)\s+[-–—]\s+(.+)$/.exec(title);
  if (m && !/ - Topic$/i.test(channel)) {
    // "Artist - Title" (or "Title - Artist" on some channels: prefer the side that matches the channel)
    const [a, b] = [m[1]!.trim(), m[2]!.trim()];
    if (b.toLowerCase().includes(artist.toLowerCase()) && !a.toLowerCase().includes(artist.toLowerCase())) { title = a; artist = b; }
    else { artist = a; title = b; }
  }
  title = title.replace(/\s+(ft\.?|feat\.?)\s+.*$/i, '').trim();
  return { title: title || raw, artist: artist || 'Unknown Artist' };
}

async function youtube(listId: string): Promise<ImportSource> {
  const r = await runOk('yt-dlp', ['--no-warnings', '--flat-playlist', '--dump-single-json', '--user-agent', UA, '--playlist-end', String(MAX_ITEMS),
    `https://www.youtube.com/playlist?list=${listId}`], { timeoutMs: 180_000 });
  const j = JSON.parse(r.stdout.toString());
  const items: ImportItem[] = (j.entries ?? []).filter((e: any) => e && e.id && e.title && !/^\[(private|deleted)/i.test(e.title)).map((e: any) => {
    const { title, artist } = cleanYtTitle(e.title, e.channel ?? e.uploader ?? '');
    return { title, artist, durationMs: e.duration ? Math.round(e.duration * 1000) : undefined, url: `https://www.youtube.com/watch?v=${e.id}` };
  });
  return { source: 'youtube', title: (j.title ?? 'YouTube').replace(/^Album - /, ''), cover: j.thumbnails?.at(-1)?.url, items };
}

export async function readSource(url: string): Promise<ImportSource> {
  const s = detectSource(url);
  if (!s) throw new Error('link não reconhecido — use uma playlist/álbum do Spotify ou uma playlist do YouTube/YouTube Music');
  if (s.source === 'youtube') return youtube(s.id);
  const token = await spotifyToken().catch(() => null);
  if (token) { try { return await spotifyApi(s.kind, s.id, token); } catch { /* fall back to embed */ } }
  return spotifyEmbed(s.kind, s.id);
}

// Playlist import (Spotify / YouTube / YouTube Music) → RizeTune playlist filled as tracks become ready.
import type { FastifyInstance } from 'fastify';
import { requireUser } from '../auth.ts';
import { pool } from '../db.ts';
import { publish } from '../bus.ts';
import { detectSource, type ImportItem, readSource, resolveSpotifyTracks, spotifyEmbed, spotifyTrackIds } from '../importer.ts';
import { findExisting, addImportedTrack } from '../worker/ingest.ts';

const key = (it: ImportItem) => `${it.title}|${it.artist}`.toLowerCase();

/** Queue every item that isn't in the playlist yet; items already in the library are added immediately. */
async function enqueueItems(importId: number, playlistId: number, userId: number, items: ImportItem[], mode: 'download' | 'stream' = 'download', offset = 0) {
  const inPlaylist = new Set((await pool.query<{ track_id: number }>('SELECT track_id FROM playlist_tracks WHERE playlist_id = $1', [playlistId])).rows.map((r) => r.track_id));
  const pending = new Set((await pool.query<{ k: string }>(
    `SELECT lower(payload->'item'->>'title') || '|' || lower(payload->'item'->>'artist') AS k FROM ingest_jobs
     WHERE import_id = $1 AND status IN ('queued','running')`, [importId])).rows.map((r) => r.k));
  const seen = new Set<string>();
  let existing = 0, queued = 0;
  for (const [i, it] of items.entries()) {
    const k = key(it);
    if (seen.has(k) || pending.has(k)) continue;
    seen.add(k);
    const trackId = await findExisting({ isrc: it.isrc ?? null, title: it.title, artist: it.artist.split(/,| & /)[0]!.trim() });
    if (trackId) {
      if (!inPlaylist.has(trackId)) { await addImportedTrack(importId, trackId, offset + i + 1, userId); inPlaylist.add(trackId); }
      existing++;
      continue;
    }
    await pool.query(`INSERT INTO ingest_jobs (user_id, kind, payload, import_id, position) VALUES ($1, $5, $2, $3, $4)`,
      [userId, { item: it }, importId, offset + i + 1, 'remote']); // appears instantly, then downloads to the server in the background
    queued++;
  }
  return { existing, queued };
}

async function progress(importId: number) {
  const { rows } = await pool.query(
    `SELECT i.id, i.playlist_id, i.source, i.url, i.title, i.total, i.mode, i.created_at,
            (SELECT count(*)::int FROM playlist_tracks pt WHERE pt.playlist_id = i.playlist_id) AS in_playlist,
            count(j.id) FILTER (WHERE j.status IN ('queued','running'))::int AS pending,
            count(j.id) FILTER (WHERE j.status = 'error')::int AS failed,
            count(j.id) FILTER (WHERE j.status = 'running')::int AS running
     FROM playlist_imports i LEFT JOIN ingest_jobs j ON j.import_id = i.id
     WHERE i.id = $1 GROUP BY i.id`, [importId]);
  const r = rows[0];
  if (!r) return null;
  const failedItems = r.failed ? (await pool.query(
    `SELECT payload->'item'->>'title' AS title, payload->'item'->>'artist' AS artist, error FROM ingest_jobs WHERE import_id = $1 AND status = 'error' ORDER BY position LIMIT 50`, [importId])).rows : [];
  return { id: r.id, playlistId: r.playlist_id, source: r.source, mode: r.mode, url: r.url, title: r.title, total: r.total,
    ready: r.in_playlist, pending: r.pending, running: r.running, failed: r.failed, failedItems, done: r.pending === 0, createdAt: r.created_at };
}

/** Pasted track list: resolve in the background, chunk by chunk, so tracks show up while the rest is read. */
function runTrackList(importId: number, playlistId: number, userId: number, ids: string[], mode: 'download' | 'stream') {
  let existing = 0;
  void resolveSpotifyTracks(ids, async (items, offset) => {
    const r = await enqueueItems(importId, playlistId, userId, items, mode, offset);
    existing += r.existing;
    await pool.query('UPDATE playlist_imports SET existing_count = $2, updated_at = now() WHERE id = $1', [importId, existing]);
    await publish({ type: 'playlist.updated', userId: null, playlistId });
  }).catch((e) => console.error('track list import', importId, e));
}

/** Track list read by the client (the app scrolls the public Spotify page in a WebView) — no 100 cap. */
const ITEMS = { type: 'array', maxItems: 5000, items: { type: 'object', required: ['title', 'artist'], properties: {
  title: { type: 'string', maxLength: 300 }, artist: { type: 'string', maxLength: 300 }, durationMs: { type: 'integer' }, id: { type: 'string', maxLength: 40 } } } } as const;
type ClientItem = { title: string; artist: string; durationMs?: number };
const toItems = (xs: ClientItem[]): ImportItem[] => xs.filter((x) => x.title.trim()).map((x) => ({ title: x.title.trim(), artist: x.artist.trim(), durationMs: x.durationMs || undefined }));

function runItems(importId: number, playlistId: number, userId: number, items: ImportItem[], mode: 'download' | 'stream') {
  void (async () => {
    let existing = 0;
    for (let i = 0; i < items.length; i += 100) {
      const r = await enqueueItems(importId, playlistId, userId, items.slice(i, i + 100), mode, i);
      existing += r.existing;
      await pool.query('UPDATE playlist_imports SET existing_count = $2, updated_at = now() WHERE id = $1', [importId, existing]);
      await publish({ type: 'playlist.updated', userId: null, playlistId });
    }
  })().catch((e) => console.error('items import', importId, e));
}

/** Sync/retry write into the import's playlist: its creator, anyone who can edit that playlist, or an admin. */
async function canManageImport(importId: number, userId: number, admin: boolean): Promise<boolean> {
  if (admin) return true;
  const { rowCount } = await pool.query(
    `SELECT 1 FROM playlist_imports i LEFT JOIN playlists p ON p.id = i.playlist_id
     WHERE i.id = $1 AND (i.user_id = $2 OR p.owner_id = $2 OR p.collaborative)`, [importId, userId]);
  return !!rowCount;
}

export async function importRoutes(app: FastifyInstance) {
  app.addHook('preHandler', requireUser);

  app.post<{ Body: { url: string; name?: string; collaborative?: boolean; mode?: 'download' | 'stream'; items?: ClientItem[] } }>('/api/playlists/import', {
    schema: { body: { type: 'object', required: ['url'], properties: {
      url: { type: 'string', minLength: 10, maxLength: 200_000 }, name: { type: 'string', maxLength: 100 }, collaborative: { type: 'boolean' }, mode: { type: 'string', enum: ['download', 'stream'] }, items: ITEMS } } },
  }, async (req, reply) => {
    if (req.body.items?.length) {
      const mode = req.body.mode ?? 'download', items = toItems(req.body.items);
      const name = (req.body.name?.trim() || 'Playlist do Spotify').slice(0, 100);
      const pl = await pool.query<{ id: number }>(
        `INSERT INTO playlists (owner_id, name, description, collaborative, source_url) VALUES ($1, $2, 'Importada do Spotify', $3, $4) RETURNING id`,
        [req.user.sub, name, req.body.collaborative ?? false, req.body.url.trim()]);
      const playlistId = pl.rows[0]!.id;
      const imp = await pool.query<{ id: number }>(
        `INSERT INTO playlist_imports (user_id, playlist_id, source, url, title, total, mode) VALUES ($1, $2, 'spotify', $3, $4, $5, $6) RETURNING id`,
        [req.user.sub, playlistId, req.body.url.trim(), name, items.length, mode]);
      runItems(imp.rows[0]!.id, playlistId, req.user.sub, items, mode);
      await publish({ type: 'playlist.updated', userId: null, playlistId });
      return reply.code(201).send({ playlistId, importId: imp.rows[0]!.id, name, source: 'spotify', mode, total: items.length, existing: 0, queued: items.length, resolving: true });
    }
    const ids = spotifyTrackIds(req.body.url);
    if (ids.length >= 2) {
      const mode = req.body.mode ?? 'download';
      const head = detectSource(req.body.url.trim().split(/\s+/)[0]!);
      const meta = head?.source === 'spotify' && head.kind !== 'track' ? await spotifyEmbed(head.kind, head.id).catch(() => null) : null;
      const name = (req.body.name?.trim() || meta?.title || 'Playlist do Spotify').slice(0, 100);
      const pl = await pool.query<{ id: number }>(
        `INSERT INTO playlists (owner_id, name, description, collaborative) VALUES ($1, $2, 'Importada do Spotify', $3) RETURNING id`,
        [req.user.sub, name, req.body.collaborative ?? false]);
      const playlistId = pl.rows[0]!.id;
      const imp = await pool.query<{ id: number }>(
        `INSERT INTO playlist_imports (user_id, playlist_id, source, url, title, total, mode) VALUES ($1, $2, 'spotify', $3, $4, $5, $6) RETURNING id`,
        [req.user.sub, playlistId, req.body.url, name, ids.length, mode]);
      runTrackList(imp.rows[0]!.id, playlistId, req.user.sub, ids, mode);
      await publish({ type: 'playlist.updated', userId: null, playlistId });
      return reply.code(201).send({ playlistId, importId: imp.rows[0]!.id, name, source: 'spotify', mode, total: ids.length, existing: 0, queued: ids.length, resolving: true });
    }
    if (!detectSource(req.body.url)) return reply.code(400).send({ error: 'link não reconhecido — use uma playlist/álbum do Spotify ou uma playlist do YouTube / YouTube Music' });
    let src;
    try { src = await readSource(req.body.url); } catch (e) { return reply.code(422).send({ error: (e as Error).message }); }
    if (!src.items.length) return reply.code(422).send({ error: 'a playlist está vazia (ou é privada)' });
    const name = (req.body.name?.trim() || src.title || 'Playlist importada').slice(0, 100);
    const pl = await pool.query<{ id: number }>(
      `INSERT INTO playlists (owner_id, name, description, collaborative, source_url) VALUES ($1, $2, $3, $4, $5) RETURNING id`,
      [req.user.sub, name, `Importada do ${src.source === 'spotify' ? 'Spotify' : 'YouTube'}`, req.body.collaborative ?? false, req.body.url]);
    const playlistId = pl.rows[0]!.id;
    const imp = await pool.query<{ id: number }>(
      `INSERT INTO playlist_imports (user_id, playlist_id, source, url, title, total, mode) VALUES ($1, $2, $3, $4, $5, $6, $7) RETURNING id`,
      [req.user.sub, playlistId, src.source, req.body.url, src.title, src.items.length, req.body.mode ?? 'download']);
    const importId = imp.rows[0]!.id;
    const r = await enqueueItems(importId, playlistId, req.user.sub, src.items, req.body.mode ?? 'download');
    await pool.query('UPDATE playlist_imports SET existing_count = $2 WHERE id = $1', [importId, r.existing]);
    await publish({ type: 'playlist.updated', userId: null, playlistId });
    return reply.code(201).send({ playlistId, importId, name, source: src.source, mode: req.body.mode ?? 'download', total: src.items.length, truncated: !!src.truncated, ...r });
  });

  app.get('/api/imports', async (req) => {
    const { rows } = await pool.query<{ id: number }>('SELECT id FROM playlist_imports WHERE user_id = $1 ORDER BY id DESC LIMIT 20', [req.user.sub]);
    return Promise.all(rows.map((r) => progress(r.id)));
  });

  app.get<{ Params: { id: number } }>('/api/playlists/:id/import', {
    schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } },
  }, async (req) => {
    const { rows } = await pool.query<{ id: number }>('SELECT id FROM playlist_imports WHERE playlist_id = $1 ORDER BY id DESC LIMIT 1', [req.params.id]);
    return rows[0] ? progress(rows[0].id) : null;
  });

  // Re-read the source and bring in tracks added there since the last import
  app.post<{ Params: { id: number }; Body: { items?: ClientItem[] } | undefined }>('/api/imports/:id/sync', {
    schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } },
  }, async (req, reply) => {
    const { rows } = await pool.query<{ playlist_id: number; url: string; user_id: number; mode: 'download' | 'stream' }>('SELECT playlist_id, url, user_id, mode FROM playlist_imports WHERE id = $1', [req.params.id]);
    const imp = rows[0];
    if (!imp) return reply.code(404).send({ error: 'not found' });
    if (!await canManageImport(req.params.id, req.user.sub, req.user.admin)) return reply.code(403).send({ error: 'forbidden' });
    const raw = Array.isArray(req.body?.items) ? req.body.items.slice(0, 5000).filter((x) => typeof x?.title === 'string' && typeof x?.artist === 'string') : [];
    if (raw.length) {
      const items = toItems(raw.map((x) => ({ title: x.title.slice(0, 300), artist: x.artist.slice(0, 300), durationMs: Number.isInteger(x.durationMs) ? x.durationMs : undefined })));
      await pool.query('UPDATE playlist_imports SET total = $2, updated_at = now() WHERE id = $1', [req.params.id, items.length]);
      runItems(req.params.id, imp.playlist_id, req.user.sub, items, imp.mode);
      return { total: items.length, existing: 0, queued: 0, resolving: true };
    }
    const ids = spotifyTrackIds(imp.url);
    if (ids.length >= 2) { runTrackList(req.params.id, imp.playlist_id, req.user.sub, ids, imp.mode); return { total: ids.length, existing: 0, queued: 0, resolving: true }; }
    let src;
    try { src = await readSource(imp.url); } catch (e) { return reply.code(422).send({ error: (e as Error).message }); }
    await pool.query('UPDATE playlist_imports SET total = $2, updated_at = now() WHERE id = $1', [req.params.id, src.items.length]);
    const r = await enqueueItems(req.params.id, imp.playlist_id, req.user.sub, src.items, imp.mode);
    return { total: src.items.length, ...r };
  });

  // Retry the tracks that failed (e.g. YouTube hiccups)
  app.post<{ Params: { id: number } }>('/api/imports/:id/retry', {
    schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } },
  }, async (req, reply) => {
    if (!await canManageImport(req.params.id, req.user.sub, req.user.admin)) return reply.code(403).send({ error: 'forbidden' });
    const r = await pool.query(`UPDATE ingest_jobs SET status = 'queued', error = NULL, progress = 0, updated_at = now() WHERE import_id = $1 AND status = 'error'`, [req.params.id]);
    return { requeued: r.rowCount };
  });
}

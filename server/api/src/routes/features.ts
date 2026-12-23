// Likes, playlists (collaborative), discovery + ingestion, users.
import type { FastifyInstance, FastifyReply } from 'fastify';
import { createUser, requireAdmin, requireUser, setPassword, signToken, verifyPassword } from '../auth.ts';
import { pool, tx } from '../db.ts';
import { publish } from '../bus.ts';
import { getCatalogTrack, searchCatalog } from '../worker/metadata.ts';
import { cachedSource, createRemoteTrack, fetchAudio, prefetch, prefetchCatalog, prefetchPage, streamFile } from '../remote.ts';
import { cleanYtTitle } from '../importer.ts';
import { runOk } from '../worker/proc.ts';
import { matchCatalog, type CatalogTrack } from '../worker/metadata.ts';

/** Metadata for a YouTube video: clean catalog data when the song exists there, otherwise from the video itself. Audio = that exact video. */
async function metaFromYoutube(url: string, hint: { title?: string; artist?: string; durationMs?: number }): Promise<{ meta: CatalogTrack; source: string }> {
  const id = /(?:v=|youtu\.be\/|shorts\/)([A-Za-z0-9_-]{11})/.exec(url)?.[1];
  if (!id) throw new Error('link de vídeo inválido');
  const source = `https://www.youtube.com/watch?v=${id}`;
  let title = hint.title, artist = hint.artist, durationMs = hint.durationMs;
  if (!title || !artist) {
    const r = await runOk('yt-dlp', ['--no-warnings', '--no-playlist', '--skip-download', '--print', '%(title)s\t%(channel)s\t%(duration)s', '--js-runtimes', 'node', source], { timeoutMs: 45_000 });
    const [t, ch, d] = r.stdout.toString().trim().split('\t');
    ({ title, artist } = cleanYtTitle(t ?? 'Internet', ch ?? ''));
    durationMs = Number(d) ? Math.round(Number(d) * 1000) : undefined;
  }
  const dz = await matchCatalog(title!, artist!, durationMs).catch(() => null);
  if (dz) return { meta: await getCatalogTrack(dz), source };
  return { source, meta: { deezerId: 0, title: title!, artist: artist!, albumArtist: artist!, album: 'Internet', durationMs: durationMs ?? 0, isrc: null, trackNo: null, discNo: null,
    year: null, genre: null, coverUrl: `https://i.ytimg.com/vi/${id}/hqdefault.jpg`, coverThumb: null, explicit: false } };
}
// ------------------------------------------------------------ YouTube lists → streaming tracks (no download, no catalog lookups: fast)
interface YtEntry { id: string; title: string; channel: string; duration: number | null }
const ytListCache = new Map<string, { at: number; items: YtEntry[] }>();
async function ytFlatList(url: string, max = 200): Promise<YtEntry[]> {
  const c = ytListCache.get(url);
  if (c && Date.now() - c.at < 30 * 60_000) return c.items;
  const r = await runOk('yt-dlp', ['--no-warnings', '--flat-playlist', '--playlist-items', `1:${max}`, '--print', '%(id)s\t%(title)s\t%(channel,uploader)s\t%(duration)s', url], { timeoutMs: 90_000 });
  const items = r.stdout.toString().split('\n').map((l) => l.split('\t')).filter((p) => /^[A-Za-z0-9_-]{11}$/.test(p[0] ?? '') && p[1] && !/^\[(deleted|private)/i.test(p[1]))
    .map(([id, title, channel, d]) => ({ id: id!, title: title!, channel: channel && channel !== 'NA' ? channel : '', duration: Number(d) || null }));
  ytListCache.set(url, { at: Date.now(), items });
  return items;
}
/** Each entry becomes (or reuses) a streaming-only track; the audio is pulled only when it is actually played. */
async function ytEntriesToTracks(entries: YtEntry[], userId: number): Promise<number[]> {
  const urls = entries.map((e) => `https://www.youtube.com/watch?v=${e.id}`);
  const known = await pool.query<{ id: number; source_url: string }>('SELECT DISTINCT ON (source_url) id, source_url FROM tracks WHERE source_url = ANY($1::text[]) AND NOT missing ORDER BY source_url, remote, id', [urls]);
  const byUrl = new Map(known.rows.map((k) => [k.source_url, k.id]));
  const ids: (number | null)[] = urls.map((u) => byUrl.get(u) ?? null);
  let next = 0;
  await Promise.all(Array.from({ length: 6 }, async () => {
    while (next < entries.length) {
      const i = next++;
      if (ids[i]) continue;
      const e = entries[i]!;
      const { title, artist } = cleanYtTitle(e.title, e.channel);
      ids[i] = await createRemoteTrack({ deezerId: 0, title, artist, albumArtist: artist, album: 'Internet', durationMs: e.duration ? Math.round(e.duration * 1000) : 0, isrc: null,
        trackNo: null, discNo: null, year: null, genre: null, coverUrl: `https://i.ytimg.com/vi/${e.id}/hqdefault.jpg`, coverThumb: null, explicit: false }, urls[i], userId).catch(() => null);
    }
  }));
  return ids.filter((x): x is number => !!x);
}
async function tracksInOrder(ids: number[]) {
  if (!ids.length) return [];
  const { rows } = await pool.query(`${TRACK_SELECT} WHERE t.id = ANY($1::int[])`, [ids]);
  const by = new Map(rows.map((r: any) => [r.id, r]));
  return ids.map((i) => by.get(i)).filter(Boolean).map(trackDto);
}
const ytSeedCache = new Map<string, string>();
import { enqueueMaterialize, findSource, SOURCE_URL } from '../worker/ingest.ts';
import { findExisting } from '../worker/ingest.ts';
import { TRACK_SELECT, trackDto } from './catalog.ts';
import multipart from '@fastify/multipart';
import { storeCover } from '../covers.ts';

const idParam = { type: 'object', required: ['id'], properties: { id: { type: 'integer' } } } as const;

async function playlistAccess(id: number, userId: number, write: boolean) {
  const { rows } = await pool.query<{ owner_id: number; collaborative: boolean }>('SELECT owner_id, collaborative FROM playlists WHERE id = $1', [id]);
  const p = rows[0];
  if (!p) return 'missing';
  if (p.owner_id === userId) return 'owner';
  if (write) return p.collaborative ? 'collab' : 'forbidden';
  return 'reader'; // private server among friends: everyone can view every playlist
}
/** Owner-only actions: 404 when the playlist doesn't exist, 403 when it isn't yours. */
async function denyUnlessOwner(id: number, userId: number, reply: FastifyReply, error = 'forbidden') {
  const a = await playlistAccess(id, userId, true);
  return a === 'owner' ? null : reply.code(a === 'missing' ? 404 : 403).send({ error: a === 'missing' ? 'not found' : error });
}

export async function featureRoutes(app: FastifyInstance) {
  app.addHook('preHandler', requireUser);

  // ------------------------------------------------------------ grades (1..6 per track and user)
  app.get('/api/grades', async (req) => {
    const { rows } = await pool.query<{ track_id: number; grade: number }>('SELECT track_id, grade FROM track_grades WHERE user_id = $1', [req.user.sub]);
    return Object.fromEntries(rows.map((r) => [r.track_id, r.grade]));
  });
  app.get('/api/grades/tracks', async (req) => {
    const { rows } = await pool.query(`${TRACK_SELECT} JOIN track_grades g ON g.track_id = t.id AND g.user_id = $1 WHERE NOT t.missing ORDER BY g.grade DESC, g.updated_at DESC`, [req.user.sub]);
    const grades = new Map((await pool.query<{ track_id: number; grade: number }>('SELECT track_id, grade FROM track_grades WHERE user_id = $1', [req.user.sub])).rows.map((r) => [r.track_id, r.grade]));
    return rows.map((r) => { const d = trackDto(r); return { ...d, grade: grades.get(d.id) }; });
  });
  app.put<{ Params: { id: number }; Body: { grade: number } }>('/api/grades/:id', {
    schema: { params: idParam, body: { type: 'object', required: ['grade'], properties: { grade: { type: 'integer', minimum: 1, maximum: 6 } } } },
  }, async (req) => {
    await pool.query(`INSERT INTO track_grades(user_id, track_id, grade) VALUES ($1, $2, $3)
      ON CONFLICT (user_id, track_id) DO UPDATE SET grade = EXCLUDED.grade, updated_at = now()`, [req.user.sub, req.params.id, req.body.grade]);
    return { grade: req.body.grade };
  });
  app.delete<{ Params: { id: number } }>('/api/grades/:id', { schema: { params: idParam } }, async (req) => {
    await pool.query('DELETE FROM track_grades WHERE user_id = $1 AND track_id = $2', [req.user.sub, req.params.id]);
    return { grade: 0 };
  });

  // ------------------------------------------------------------ likes
  app.get('/api/likes', async (req) => {
    const { rows } = await pool.query(`${TRACK_SELECT} JOIN likes l ON l.track_id = t.id AND l.user_id = $1 WHERE NOT t.missing ORDER BY l.created_at DESC`, [req.user.sub]);
    return rows.map(trackDto);
  });
  app.get('/api/likes/ids', async (req) => (await pool.query<{ track_id: number }>('SELECT track_id FROM likes WHERE user_id = $1', [req.user.sub])).rows.map((r) => r.track_id));
  app.put<{ Params: { id: number } }>('/api/likes/:id', { schema: { params: idParam } }, async (req) => {
    await pool.query('INSERT INTO likes(user_id, track_id) VALUES ($1, $2) ON CONFLICT DO NOTHING', [req.user.sub, req.params.id]);
    return { liked: true };
  });
  app.delete<{ Params: { id: number } }>('/api/likes/:id', { schema: { params: idParam } }, async (req) => {
    await pool.query('DELETE FROM likes WHERE user_id = $1 AND track_id = $2', [req.user.sub, req.params.id]);
    return { liked: false };
  });

  // ------------------------------------------------------------ playlists
  app.get('/api/playlists', async (req) => {
    const { rows } = await pool.query(
      `SELECT p.id, p.name, p.description, p.collaborative, p.owner_id, u.username AS owner, p.updated_at, p.cover_hash, p.color,
              count(pt.id)::int AS track_count, coalesce(sum(t.duration_ms), 0)::bigint AS duration_ms,
              (array_agg(al.cover_hash ORDER BY pt.position) FILTER (WHERE al.cover_hash IS NOT NULL))[1:4] AS covers
       FROM playlists p JOIN users u ON u.id = p.owner_id
       LEFT JOIN playlist_tracks pt ON pt.playlist_id = p.id
       LEFT JOIN tracks t ON t.id = pt.track_id LEFT JOIN albums al ON al.id = t.album_id
       WHERE p.owner_id = $1 OR p.collaborative
       GROUP BY p.id, u.username ORDER BY p.updated_at DESC`, [req.user.sub]);
    return rows.map((r) => ({ id: r.id, name: r.name, description: r.description, collaborative: r.collaborative,
      owner: { id: r.owner_id, username: r.owner }, trackCount: r.track_count, durationMs: r.duration_ms, covers: r.cover_hash ? [r.cover_hash] : (r.covers ?? []), customCover: !!r.cover_hash, color: r.color, mine: r.owner_id === req.user.sub }));
  });

  app.post<{ Body: { name: string; description?: string; collaborative?: boolean; trackIds?: number[] } }>('/api/playlists', {
    schema: { body: { type: 'object', required: ['name'], properties: {
      name: { type: 'string', minLength: 1, maxLength: 100 }, description: { type: 'string', maxLength: 500 },
      collaborative: { type: 'boolean' }, trackIds: { type: 'array', items: { type: 'integer' }, maxItems: 1000 } } } },
  }, async (req, reply) => {
    const id = await tx(async (c) => {
      const { rows } = await c.query<{ id: number }>('INSERT INTO playlists(owner_id, name, description, collaborative) VALUES ($1,$2,$3,$4) RETURNING id',
        [req.user.sub, req.body.name, req.body.description ?? null, req.body.collaborative ?? false]);
      const pid = rows[0]!.id;
      if (req.body.trackIds?.length) {
        await c.query(`INSERT INTO playlist_tracks(playlist_id, track_id, position, added_by)
          SELECT $1, tid, ord, $2 FROM unnest($3::int[]) WITH ORDINALITY AS x(tid, ord)`, [pid, req.user.sub, req.body.trackIds]);
      }
      return pid;
    });
    await publish({ type: 'playlist.updated', userId: null, playlistId: id });
    return reply.code(201).send({ id });
  });

  app.get<{ Params: { id: number } }>('/api/playlists/:id', { schema: { params: idParam } }, async (req, reply) => {
    const p = await pool.query(`SELECT p.*, u.username AS owner FROM playlists p JOIN users u ON u.id = p.owner_id WHERE p.id = $1`, [req.params.id]);
    if (!p.rowCount) return reply.code(404).send({ error: 'not found' });
    const t = await pool.query(`${TRACK_SELECT.replace('SELECT', 'SELECT pt.id AS entry_id, pt.added_at, ub.username AS added_by_name,')}
       JOIN playlist_tracks pt ON pt.track_id = t.id JOIN users ub ON ub.id = pt.added_by
       WHERE pt.playlist_id = $1 AND NOT t.missing ORDER BY pt.position`, [req.params.id]);
    const r = p.rows[0];
    return {
      id: r.id, name: r.name, description: r.description, collaborative: r.collaborative,
      covers: r.cover_hash ? [r.cover_hash] : [...new Set(t.rows.map((x) => x.cover_hash).filter(Boolean))].slice(0, 4), customCover: !!r.cover_hash, color: r.color,
      owner: { id: r.owner_id, username: r.owner }, mine: r.owner_id === req.user.sub, canEdit: r.owner_id === req.user.sub || r.collaborative,
      tracks: t.rows.map((x) => ({ ...trackDto(x), entryId: Number(x.entry_id), addedBy: x.added_by_name, addedAt: x.added_at })),
    };
  });

  app.patch<{ Params: { id: number }; Body: { name?: string; description?: string; collaborative?: boolean; color?: string } }>('/api/playlists/:id', {
    schema: { params: idParam, body: { type: 'object', properties: { name: { type: 'string', minLength: 1, maxLength: 100 }, description: { type: 'string', maxLength: 500 }, collaborative: { type: 'boolean' }, color: { type: 'string', pattern: '^(#[0-9a-fA-F]{6})?$' } } } },
  }, async (req, reply) => {
    const denied = await denyUnlessOwner(req.params.id, req.user.sub, reply, 'only the owner can edit details');
    if (denied) return denied;
    await pool.query(`UPDATE playlists SET name = COALESCE($2, name), description = COALESCE($3, description),
      collaborative = COALESCE($4, collaborative), color = CASE WHEN $5::text IS NULL THEN color ELSE nullif($5, '') END, updated_at = now() WHERE id = $1`,
      [req.params.id, req.body.name ?? null, req.body.description ?? null, req.body.collaborative ?? null, req.body.color ?? null]);
    await publish({ type: 'playlist.updated', userId: null, playlistId: req.params.id });
    return { ok: true };
  });

  app.delete<{ Params: { id: number } }>('/api/playlists/:id', { schema: { params: idParam } }, async (req, reply) => {
    const denied = await denyUnlessOwner(req.params.id, req.user.sub, reply);
    if (denied) return denied;
    await pool.query('DELETE FROM playlists WHERE id = $1', [req.params.id]);
    return { ok: true };
  });

  app.post<{ Params: { id: number }; Body: { trackIds: number[] } }>('/api/playlists/:id/tracks', {
    schema: { params: idParam, body: { type: 'object', required: ['trackIds'], properties: { trackIds: { type: 'array', minItems: 1, maxItems: 1000, items: { type: 'integer' } } } } },
  }, async (req, reply) => {
    const a = await playlistAccess(req.params.id, req.user.sub, true);
    if (a === 'missing') return reply.code(404).send({ error: 'not found' });
    if (a === 'forbidden') return reply.code(403).send({ error: 'playlist não é colaborativa' });
    await pool.query(`INSERT INTO playlist_tracks(playlist_id, track_id, position, added_by)
      SELECT $1, tid, coalesce((SELECT max(position) FROM playlist_tracks WHERE playlist_id = $1), 0) + ord, $2
      FROM unnest($3::int[]) WITH ORDINALITY AS x(tid, ord) WHERE EXISTS (SELECT 1 FROM tracks WHERE id = tid)`,
      [req.params.id, req.user.sub, req.body.trackIds]);
    await pool.query('UPDATE playlists SET updated_at = now() WHERE id = $1', [req.params.id]);
    await publish({ type: 'playlist.updated', userId: null, playlistId: req.params.id, by: req.user.username });
    return { ok: true };
  });

  app.delete<{ Params: { id: number; entryId: number } }>('/api/playlists/:id/tracks/:entryId', {
    schema: { params: { type: 'object', properties: { id: { type: 'integer' }, entryId: { type: 'integer' } } } },
  }, async (req, reply) => {
    const a = await playlistAccess(req.params.id, req.user.sub, true);
    if (a === 'missing' || a === 'forbidden') return reply.code(a === 'missing' ? 404 : 403).send({ error: a });
    await pool.query('DELETE FROM playlist_tracks WHERE playlist_id = $1 AND id = $2', [req.params.id, req.params.entryId]);
    await publish({ type: 'playlist.updated', userId: null, playlistId: req.params.id });
    return { ok: true };
  });

  // Move an entry before another entry (or to the end) — fractional positions, O(1) writes
  // ---- customization: own cover, sort, nudge a track up/down
  await app.register(async (r) => {
    await r.register(multipart, { limits: { fileSize: 20 * 1024 * 1024, files: 1 } });
    r.post<{ Params: { id: number } }>('/api/playlists/:id/cover', { schema: { params: idParam } }, async (req, reply) => {
      const denied = await denyUnlessOwner(req.params.id, req.user.sub, reply, 'só quem criou pode trocar a capa');
      if (denied) return denied;
      const f = await req.file();
      if (!f) return reply.code(400).send({ error: 'envie uma imagem' });
      const hash = await storeCover(await f.toBuffer());
      if (!hash) return reply.code(422).send({ error: 'imagem inválida' });
      await pool.query('UPDATE playlists SET cover_hash = $2, updated_at = now() WHERE id = $1', [req.params.id, hash]);
      await publish({ type: 'playlist.updated', userId: null, playlistId: req.params.id });
      return { coverHash: hash };
    });
  });
  app.delete<{ Params: { id: number } }>('/api/playlists/:id/cover', { schema: { params: idParam } }, async (req, reply) => {
    const denied = await denyUnlessOwner(req.params.id, req.user.sub, reply);
    if (denied) return denied;
    await pool.query('UPDATE playlists SET cover_hash = NULL, updated_at = now() WHERE id = $1', [req.params.id]);
    await publish({ type: 'playlist.updated', userId: null, playlistId: req.params.id });
    return { ok: true };
  });

  const SORTS: Record<string, string> = {
    title: 'lower(t.title), lower(ar.name)', artist: 'lower(ar.name), lower(al.title), t.disc_no, t.track_no',
    album: 'lower(al.title), t.disc_no, t.track_no', added: 'pt.added_at DESC, pt.position', duration: 't.duration_ms NULLS LAST',
    reverse: 'pt.position DESC', shuffle: 'random()',
  };
  app.post<{ Params: { id: number }; Body: { by: string } }>('/api/playlists/:id/sort', {
    schema: { params: idParam, body: { type: 'object', required: ['by'], properties: { by: { type: 'string', enum: Object.keys(SORTS) } } } },
  }, async (req, reply) => {
    const a = await playlistAccess(req.params.id, req.user.sub, true);
    if (a === 'missing' || a === 'forbidden') return reply.code(a === 'missing' ? 404 : 403).send({ error: a });
    await tx(async (c) => {
      // two steps because (playlist_id, position) is the primary key
      await c.query(`WITH o AS (SELECT pt.id, row_number() OVER (ORDER BY ${SORTS[req.body.by]}) AS rn
          FROM playlist_tracks pt JOIN tracks t ON t.id = pt.track_id JOIN artists ar ON ar.id = t.artist_id JOIN albums al ON al.id = t.album_id
          WHERE pt.playlist_id = $1)
        UPDATE playlist_tracks pt SET position = -o.rn FROM o WHERE pt.id = o.id`, [req.params.id]);
      await c.query('UPDATE playlist_tracks SET position = -position WHERE playlist_id = $1 AND position < 0', [req.params.id]);
    });
    await pool.query('UPDATE playlists SET updated_at = now() WHERE id = $1', [req.params.id]);
    await publish({ type: 'playlist.updated', userId: null, playlistId: req.params.id });
    return { ok: true };
  });

  app.post<{ Params: { id: number }; Body: { entryId: number; delta: number } }>('/api/playlists/:id/shift', {
    schema: { params: idParam, body: { type: 'object', required: ['entryId', 'delta'], properties: { entryId: { type: 'integer' }, delta: { type: 'integer', enum: [-1, 1] } } } },
  }, async (req, reply) => {
    const a = await playlistAccess(req.params.id, req.user.sub, true);
    if (a === 'missing' || a === 'forbidden') return reply.code(a === 'missing' ? 404 : 403).send({ error: a });
    const pid = req.params.id;
    await tx(async (c) => {
      const me = (await c.query<{ position: number }>('SELECT position FROM playlist_tracks WHERE playlist_id = $1 AND id = $2', [pid, req.body.entryId])).rows[0];
      if (!me) return;
      const nb = (await c.query<{ id: number; position: number }>(
        req.body.delta < 0 ? 'SELECT id, position FROM playlist_tracks WHERE playlist_id = $1 AND position < $2 ORDER BY position DESC LIMIT 1'
          : 'SELECT id, position FROM playlist_tracks WHERE playlist_id = $1 AND position > $2 ORDER BY position LIMIT 1', [pid, me.position])).rows[0];
      if (!nb) return;
      await c.query('UPDATE playlist_tracks SET position = -1 WHERE playlist_id = $1 AND id = $2', [pid, req.body.entryId]);
      await c.query('UPDATE playlist_tracks SET position = $3 WHERE playlist_id = $1 AND id = $2', [pid, nb.id, me.position]);
      await c.query('UPDATE playlist_tracks SET position = $3 WHERE playlist_id = $1 AND id = $2', [pid, req.body.entryId, nb.position]);
    });
    await publish({ type: 'playlist.updated', userId: null, playlistId: pid });
    return { ok: true };
  });

  app.post<{ Params: { id: number }; Body: { entryId: number; beforeEntryId: number | null } }>('/api/playlists/:id/move', {
    schema: { params: idParam, body: { type: 'object', required: ['entryId'], properties: { entryId: { type: 'integer' }, beforeEntryId: { type: ['integer', 'null'] } } } },
  }, async (req, reply) => {
    const a = await playlistAccess(req.params.id, req.user.sub, true);
    if (a === 'missing' || a === 'forbidden') return reply.code(a === 'missing' ? 404 : 403).send({ error: a });
    const pid = req.params.id, before = req.body.beforeEntryId;
    await pool.query(
      before == null
        ? `UPDATE playlist_tracks SET position = (SELECT max(position) + 1 FROM playlist_tracks WHERE playlist_id = $1) WHERE playlist_id = $1 AND id = $2`
        : `UPDATE playlist_tracks SET position = (
             SELECT (b.position + coalesce((SELECT max(position) FROM playlist_tracks p2 WHERE p2.playlist_id = $1 AND p2.position < b.position AND p2.id <> $2), b.position - 1)) / 2
             FROM playlist_tracks b WHERE b.id = $3 AND b.playlist_id = $1) WHERE playlist_id = $1 AND id = $2`,
      before == null ? [pid, req.body.entryId] : [pid, req.body.entryId, before]);
    await publish({ type: 'playlist.updated', userId: null, playlistId: pid });
    return { ok: true };
  });

  // ------------------------------------------------------------ discovery & ingestion
  app.get<{ Querystring: { q: string } }>('/api/discover', {
    schema: { querystring: { type: 'object', required: ['q'], properties: { q: { type: 'string', minLength: 1, maxLength: 200 } } } },
  }, async (req, reply) => {
    let hits;
    try { hits = await searchCatalog(req.query.q, 20); } catch (e) { return reply.code(502).send({ error: `catálogo indisponível: ${(e as Error).message}` }); }
    const out = await Promise.all(hits.map(async (h) => ({ ...h, inLibrary: await findExisting({ isrc: null, title: h.title, artist: h.artist }) })));
    // the top hits start arriving on the server now, so ▶ plays almost instantly
    prefetch(out.filter((h) => !h.inLibrary).slice(0, 2).map((h) => prefetchCatalog(h, findSource)));
    return out;
  });

  app.post<{ Body: { deezerId?: number; query?: string; url?: string } }>('/api/ingest', {
    schema: { body: { type: 'object', additionalProperties: false, properties: {
      deezerId: { type: 'integer' }, query: { type: 'string', minLength: 1, maxLength: 200 },
      url: { type: 'string', maxLength: 2000, pattern: SOURCE_URL.source } } } },
  }, async (req, reply) => {
    // only these fields reach the worker: an `item`/`trackId` smuggled in the body would steer what yt-dlp fetches
    const b = { deezerId: req.body.deezerId || undefined, query: req.body.query, url: req.body.url };
    if (!b.deezerId && !b.query && !b.url) return reply.code(400).send({ error: 'deezerId, query or url required' });
    const dup = b.deezerId ? await pool.query<{ id: number; track_id: number | null; status: string }>(
      `SELECT id, track_id, status FROM ingest_jobs WHERE payload->>'deezerId' = $1 AND status IN ('queued','running','done') ORDER BY id DESC LIMIT 1`, [String(b.deezerId)]) : null;
    if (dup?.rows[0]) {
      const j = dup.rows[0];
      if (j.status === 'done' && j.track_id) return reply.code(200).send({ existing: true, trackId: j.track_id, jobId: j.id });
      if (j.status !== 'done') return reply.code(202).send({ jobId: j.id, deduped: true });
    }
    const { rows } = await pool.query<{ id: number }>(`INSERT INTO ingest_jobs(user_id, kind, payload) VALUES ($1, 'ingest', $2) RETURNING id`, [req.user.sub, b]);
    await publish({ type: 'ingest.progress', userId: req.user.sub, jobId: rows[0]!.id, stage: 'na fila', progress: 0 });
    return reply.code(202).send({ jobId: rows[0]!.id });
  });

  // Listen without downloading: register a streaming-only track and return it ready to play
  // ▶ Play now (catalog result, YouTube result or a pasted YouTube link) — instant entry, fetched + saved on the server automatically
  app.post<{ Body: { deezerId?: number; url?: string; title?: string; artist?: string; durationMs?: number } }>('/api/remote', {
    schema: { body: { type: 'object', properties: {
      deezerId: { type: 'integer' }, url: { type: 'string', pattern: '^https://([a-z0-9-]+\\.)*(youtube\\.com|youtu\\.be)/', maxLength: 300 },
      title: { type: 'string', maxLength: 300 }, artist: { type: 'string', maxLength: 200 }, durationMs: { type: 'integer' } } } },
  }, async (req, reply) => {
    let meta, source: string | undefined;
    // start pulling the audio right away — catalog matching below runs in parallel
    if (req.body.url) fetchAudio(req.body.url);
    try {
      if (req.body.deezerId) { meta = await getCatalogTrack(req.body.deezerId); void cachedSource(meta, findSource).then(fetchAudio).catch(() => {}); }
      else if (req.body.url) ({ meta, source } = await metaFromYoutube(req.body.url, req.body));
      else return reply.code(400).send({ error: 'deezerId ou url' });
    } catch (e) { return reply.code(502).send({ error: (e as Error).message }); }
    const existing = source ? await pool.query<{ id: number }>('SELECT id FROM tracks WHERE source_url = $1 AND NOT missing LIMIT 1', [source]).then((r) => r.rows[0]?.id ?? null)
      : await findExisting(meta);
    const id = existing ?? await createRemoteTrack(meta, source, req.user.sub);
    if (!existing) {
      void streamFile(id, findSource).catch(() => {});   // start fetching before the player even asks
      await enqueueMaterialize(id, req.user.sub);        // and keep it on the server automatically
    }
    const { rows } = await pool.query(`${TRACK_SELECT} WHERE t.id = $1`, [id]);
    await publish({ type: 'library.updated', userId: null });
    return trackDto(rows[0]);
  });

  // Turn a streaming-only track into a real file on the server (same audio source)
  app.post<{ Params: { id: number } }>('/api/tracks/:id/materialize', { schema: { params: idParam } }, async (req, reply) => {
    const t = await pool.query<{ remote: boolean }>('SELECT remote FROM tracks WHERE id = $1', [req.params.id]);
    if (!t.rowCount) return reply.code(404).send({ error: 'not found' });
    if (!t.rows[0]!.remote) return { already: true };
    const { rows } = await pool.query<{ id: number }>(`INSERT INTO ingest_jobs(user_id, kind, payload, track_id) VALUES ($1, 'override', $2, $3) RETURNING id`,
      [req.user.sub, { trackId: req.params.id }, req.params.id]);
    return reply.code(202).send({ jobId: rows[0]!.id });
  });

  // Search YouTube directly — finds rare songs, covers, versions the catalog doesn't have
  const ytCache = new Map<string, { at: number; data: unknown }>();
  app.get<{ Querystring: { q: string } }>('/api/discover/youtube', {
    schema: { querystring: { type: 'object', required: ['q'], properties: { q: { type: 'string', minLength: 1, maxLength: 200 } } } },
  }, async (req, reply) => {
    const key = req.query.q.trim().toLowerCase();
    const c = ytCache.get(key);
    if (c && Date.now() - c.at < 10 * 60_000) {
      prefetch((c.data as any[]).filter((i) => !i.inLibrary).slice(0, 3).map((i) => prefetchPage(i.url)));
      return c.data;
    }
    let r;
    try { r = await runOk('yt-dlp', ['--no-warnings', '--flat-playlist', '--dump-json', `ytsearch12:${req.query.q}`], { timeoutMs: 30_000 }); }
    catch (e) { return reply.code(502).send({ error: (e as Error).message }); }
    const items = r.stdout.toString().split('\n').filter(Boolean).map((l) => JSON.parse(l))
      .filter((e: any) => e.id && e.title && (!e.duration || e.duration < 1200))
      .map((e: any) => {
        const url = `https://www.youtube.com/watch?v=${e.id}`;
        const { title, artist } = cleanYtTitle(e.title, e.channel ?? e.uploader ?? '');
        return { videoId: e.id, url, rawTitle: e.title, title, artist, channel: e.channel ?? e.uploader ?? '', durationMs: e.duration ? Math.round(e.duration * 1000) : null,
          thumb: `https://i.ytimg.com/vi/${e.id}/mqdefault.jpg` };
      });
    const known = await pool.query<{ id: number; source_url: string }>('SELECT id, source_url FROM tracks WHERE source_url = ANY($1::text[]) AND NOT missing', [items.map((i: any) => i.url)]);
    const byUrl = new Map(known.rows.map((k) => [k.source_url, k.id]));
    const data = items.map((i: any) => ({ ...i, inLibrary: byUrl.get(i.url) ?? null }));
    ytCache.set(key, { at: Date.now(), data });
    prefetch(data.filter((i: any) => !i.inLibrary).slice(0, 3).map((i: any) => prefetchPage(i.url)));
    return data;
  });

  // YouTube playlists matching a search (shown apart from the songs)
  const ytPlCache = new Map<string, { at: number; data: unknown }>();
  app.get<{ Querystring: { q: string } }>('/api/discover/youtube-playlists', {
    schema: { querystring: { type: 'object', required: ['q'], properties: { q: { type: 'string', minLength: 1, maxLength: 200 } } } },
  }, async (req, reply) => {
    const key = req.query.q.trim().toLowerCase();
    const c = ytPlCache.get(key);
    if (c && Date.now() - c.at < 10 * 60_000) return c.data;
    let r;
    try {
      r = await runOk('yt-dlp', ['--no-warnings', '--flat-playlist', '--dump-json', '--playlist-items', '1:10',
        `https://www.youtube.com/results?search_query=${encodeURIComponent(req.query.q)}&sp=EgIQAw%3D%3D`], { timeoutMs: 30_000 });
    } catch (e) { return reply.code(502).send({ error: (e as Error).message }); }
    const data = r.stdout.toString().split('\n').filter(Boolean).map((l) => JSON.parse(l))
      .filter((e: any) => typeof e.id === 'string' && /^(PL|OL|RD|UU|FL)[A-Za-z0-9_-]+$/.test(e.id) && e.title)
      .map((e: any) => ({ listId: e.id, url: `https://www.youtube.com/playlist?list=${e.id}`, title: e.title, channel: e.channel ?? e.uploader ?? '',
        count: e.playlist_count ?? null, thumb: (e.thumbnails?.at(-1)?.url ?? '').split('?')[0] || null }));
    ytPlCache.set(key, { at: Date.now(), data });
    return data;
  });

  // Play a YouTube playlist right away (no import): its videos become streaming tracks
  app.get<{ Querystring: { list: string } }>('/api/youtube/playlist', {
    schema: { querystring: { type: 'object', required: ['list'], properties: { list: { type: 'string', pattern: '^[A-Za-z0-9_-]{10,64}$' } } } },
  }, async (req, reply) => {
    let entries;
    try { entries = await ytFlatList(`https://www.youtube.com/playlist?list=${req.query.list}`, 150); }
    catch (e) { return reply.code(502).send({ error: (e as Error).message }); }
    entries = entries.filter((e) => !e.duration || e.duration < 1200);
    const ids = await ytEntriesToTracks(entries, req.user.sub);
    await publish({ type: 'library.updated', userId: null });
    return tracksInOrder(ids);
  });

  // Search radio: songs similar to a track (YouTube's own Mix for that song), shuffled, never repeating what is already queued
  app.post<{ Body: { trackId: number; exclude?: number[]; count?: number } }>('/api/radio/similar', {
    schema: { body: { type: 'object', required: ['trackId'], properties: { trackId: { type: 'integer' },
      exclude: { type: 'array', items: { type: 'integer' }, maxItems: 2000 }, count: { type: 'integer', minimum: 1, maximum: 25, default: 8 } } } },
  }, async (req, reply) => {
    const t = await pool.query<{ source_url: string | null; title: string; artist: string }>(
      'SELECT t.source_url, t.title, ar.name AS artist FROM tracks t JOIN artists ar ON ar.id = t.artist_id WHERE t.id = $1', [req.body.trackId]);
    const s = t.rows[0];
    if (!s) return reply.code(404).send({ error: 'not found' });
    let vid = s.source_url ? /(?:[?&]v=|youtu\.be\/)([A-Za-z0-9_-]{11})/.exec(s.source_url)?.[1] : undefined;
    try {
      if (!vid) {
        const q = `${s.artist} ${s.title}`;
        vid = ytSeedCache.get(q);
        if (!vid) {
          const r = await runOk('yt-dlp', ['--no-warnings', '--flat-playlist', '--print', 'id', `ytsearch1:${q}`], { timeoutMs: 30_000 });
          vid = r.stdout.toString().trim().split('\n')[0];
          if (vid) ytSeedCache.set(q, vid);
        }
      }
      if (!vid) return [];
      const mix = (await ytFlatList(`https://www.youtube.com/watch?v=${vid}&list=RD${vid}`, 60)).filter((e) => e.id !== vid && (!e.duration || e.duration < 900));
      const ex = new Set(req.body.exclude ?? []);
      const exUrls = new Set(ex.size ? (await pool.query<{ source_url: string }>('SELECT source_url FROM tracks WHERE id = ANY($1::int[]) AND source_url IS NOT NULL', [[...ex]])).rows.map((r) => r.source_url) : []);
      const seen = new Set<string>([`${s.artist}|${s.title}`.toLowerCase()]);
      const pool2 = mix.filter((e) => !exUrls.has(`https://www.youtube.com/watch?v=${e.id}`)).sort(() => Math.random() - 0.5)
        .filter((e) => { const k = `${e.channel}|${e.title}`.toLowerCase(); if (seen.has(k)) return false; seen.add(k); return true; });
      const ids = (await ytEntriesToTracks(pool2.slice(0, req.body.count! + 4), req.user.sub)).filter((i) => !ex.has(i) && i !== req.body.trackId).slice(0, req.body.count);
      if (ids.length) await publish({ type: 'library.updated', userId: null });
      return tracksInOrder(ids);
    } catch (e) { return reply.code(502).send({ error: (e as Error).message }); }
  });

  // Manual Match Override (Meld): replace the audio source of an existing track for everyone
  app.post<{ Params: { id: number }; Body: { url: string } }>('/api/tracks/:id/override', {
    schema: { params: idParam, body: { type: 'object', required: ['url'], properties: { url: { type: 'string', maxLength: 2000, pattern: SOURCE_URL.source } } } },
  }, async (req, reply) => {
    const t = await pool.query('SELECT 1 FROM tracks WHERE id = $1', [req.params.id]);
    if (!t.rowCount) return reply.code(404).send({ error: 'not found' });
    const { rows } = await pool.query<{ id: number }>(`INSERT INTO ingest_jobs(user_id, kind, payload, track_id) VALUES ($1, 'override', $2, $3) RETURNING id`,
      [req.user.sub, { trackId: req.params.id, url: req.body.url }, req.params.id]);
    return reply.code(202).send({ jobId: rows[0]!.id });
  });

  app.get('/api/jobs', async (req) => {
    const { rows } = await pool.query(
      `SELECT id, kind, status, stage, progress, payload, track_id, error, created_at, updated_at FROM ingest_jobs
       WHERE user_id = $1 ORDER BY id DESC LIMIT 30`, [req.user.sub]);
    return rows.map((r) => ({ id: r.id, kind: r.kind, status: r.status, stage: r.stage, progress: r.progress, payload: r.payload,
      trackId: r.track_id, error: r.error, createdAt: r.created_at, updatedAt: r.updated_at }));
  });

  // ------------------------------------------------------------ users
  app.get('/api/users', async () => (await pool.query('SELECT id, username FROM users ORDER BY lower(username)')).rows);

  app.post<{ Body: { current: string; next: string } }>('/api/me/password', {
    schema: { body: { type: 'object', required: ['current', 'next'], properties: { current: { type: 'string' }, next: { type: 'string', minLength: 8, maxLength: 256 } } } },
  }, async (req, reply) => {
    const { rows } = await pool.query<{ password_hash: string }>('SELECT password_hash FROM users WHERE id = $1', [req.user.sub]);
    if (!rows[0] || !(await verifyPassword(req.body.current, rows[0].password_hash))) return reply.code(403).send({ error: 'senha atual incorreta' });
    // signs out every other session; this one carries on with the fresh token (clients that ignore it log in again)
    const tv = await setPassword(req.user.sub, req.body.next);
    const token = signToken(app, { id: req.user.sub, username: req.user.username, is_admin: req.user.admin, token_version: tv });
    return { ok: true, token };
  });

  app.post<{ Body: { username: string; password: string; isAdmin?: boolean } }>('/api/admin/users', {
    preHandler: requireAdmin,
    schema: { body: { type: 'object', required: ['username', 'password'], properties: {
      username: { type: 'string', pattern: '^[A-Za-z0-9_.-]{2,32}$' }, password: { type: 'string', minLength: 8, maxLength: 256 }, isAdmin: { type: 'boolean' } } } },
  }, async (req, reply) => {
    try {
      return reply.code(201).send({ id: await createUser(req.body.username, req.body.password, req.body.isAdmin ?? false) });
    } catch (e) {
      if ((e as { code?: string }).code === '23505') return reply.code(409).send({ error: 'usuário já existe' });
      throw e;
    }
  });
}

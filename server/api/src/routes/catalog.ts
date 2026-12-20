import type { FastifyInstance } from 'fastify';
import { requireUser } from '../auth.ts';
import { pool } from '../db.ts';

export const TRACK_SELECT = `
  SELECT t.id, t.title, t.track_no, t.disc_no, t.duration_ms, t.isrc, t.container, t.codec, t.lossless,
         t.bitrate, t.sample_rate, t.bit_depth, t.channels, t.size_bytes,
         t.replaygain_track_db, t.replaygain_album_db, t.bpm, t.energy, t.genre, t.has_waveform, t.lyrics_status, t.sha256, t.remote,
         ar.id AS artist_id, ar.name AS artist_name,
         al.id AS album_id, al.title AS album_title, al.year AS album_year, al.cover_hash
  FROM tracks t
  JOIN artists ar ON ar.id = t.artist_id
  JOIN albums al ON al.id = t.album_id`;

type Row = Record<string, any>;

export function trackDto(r: Row) {
  return {
    id: r.id,
    title: r.title,
    trackNo: r.track_no,
    discNo: r.disc_no,
    durationMs: r.duration_ms,
    isrc: r.isrc,
    artist: { id: r.artist_id, name: r.artist_name },
    album: { id: r.album_id, title: r.album_title, year: r.album_year, coverHash: r.cover_hash },
    audio: {
      container: r.container, codec: r.codec, lossless: r.lossless, bitrate: r.bitrate,
      sampleRate: r.sample_rate, bitDepth: r.bit_depth, channels: r.channels, sizeBytes: r.size_bytes,
    },
    replayGain: { trackDb: r.replaygain_track_db, albumDb: r.replaygain_album_db },
    bpm: r.bpm, energy: r.energy, genre: r.genre,
    hasWaveform: r.has_waveform, lyrics: r.lyrics_status, sha256: r.sha256, remote: !!r.remote,
  };
}

const albumDto = (r: Row) => ({
  id: r.id, title: r.title, year: r.year, coverHash: r.cover_hash,
  artist: { id: r.artist_id, name: r.artist_name }, trackCount: r.track_count,
});

const page = {
  type: 'object',
  properties: {
    limit: { type: 'integer', minimum: 1, maximum: 5000, default: 100 },
    offset: { type: 'integer', minimum: 0, default: 0 },
  },
} as const;
const idParam = { type: 'object', required: ['id'], properties: { id: { type: 'integer' } } } as const;

const ALBUM_SELECT = `
  SELECT al.id, al.title, al.year, al.cover_hash, ar.id AS artist_id, ar.name AS artist_name,
         count(t.id)::int AS track_count
  FROM albums al JOIN artists ar ON ar.id = al.artist_id
  JOIN tracks t ON t.album_id = al.id AND NOT t.missing`;

export async function catalogRoutes(app: FastifyInstance) {
  app.addHook('preHandler', requireUser);

  app.get<{ Querystring: { limit: number; offset: number } }>('/api/artists', { schema: { querystring: page } }, async (req) => {
    const { rows } = await pool.query(
      `SELECT ar.id, ar.name, count(DISTINCT al.id)::int AS album_count, count(t.id)::int AS track_count
       FROM artists ar
       JOIN tracks t ON t.artist_id = ar.id AND NOT t.missing
       LEFT JOIN albums al ON al.id = t.album_id
       GROUP BY ar.id ORDER BY lower(ar.name), ar.id LIMIT $1 OFFSET $2`, [req.query.limit, req.query.offset]);
    return rows.map((r) => ({ id: r.id, name: r.name, albumCount: r.album_count, trackCount: r.track_count }));
  });

  app.get<{ Params: { id: number } }>('/api/artists/:id', { schema: { params: idParam } }, async (req, reply) => {
    const a = await pool.query('SELECT id, name FROM artists WHERE id = $1', [req.params.id]);
    if (!a.rowCount) return reply.code(404).send({ error: 'not found' });
    const albums = await pool.query(`${ALBUM_SELECT} WHERE al.artist_id = $1 GROUP BY al.id, ar.id ORDER BY al.year NULLS LAST, lower(al.title), al.id`, [req.params.id]);
    return { ...a.rows[0], albums: albums.rows.map(albumDto) };
  });

  app.get<{ Querystring: { limit: number; offset: number } }>('/api/albums', { schema: { querystring: page } }, async (req) => {
    const { rows } = await pool.query(`${ALBUM_SELECT} GROUP BY al.id, ar.id ORDER BY lower(ar.name), al.year NULLS LAST, al.id LIMIT $1 OFFSET $2`,
      [req.query.limit, req.query.offset]);
    return rows.map(albumDto);
  });

  app.get<{ Params: { id: number } }>('/api/albums/:id', { schema: { params: idParam } }, async (req, reply) => {
    const a = await pool.query(`${ALBUM_SELECT} WHERE al.id = $1 GROUP BY al.id, ar.id`, [req.params.id]);
    if (!a.rowCount) return reply.code(404).send({ error: 'not found' });
    const t = await pool.query(`${TRACK_SELECT} WHERE t.album_id = $1 AND NOT t.missing ORDER BY t.disc_no NULLS FIRST, t.track_no NULLS LAST, t.title, t.id`, [req.params.id]);
    return { ...albumDto(a.rows[0]), tracks: t.rows.map(trackDto) };
  });

  app.get<{ Querystring: { limit: number; offset: number } }>('/api/tracks', { schema: { querystring: page } }, async (req) => {
    const { rows } = await pool.query(`${TRACK_SELECT} WHERE NOT t.missing ORDER BY lower(ar.name), lower(al.title), t.disc_no NULLS FIRST, t.track_no NULLS LAST, t.id LIMIT $1 OFFSET $2`,
      [req.query.limit, req.query.offset]);
    return rows.map(trackDto);
  });

  app.get<{ Params: { id: number } }>('/api/tracks/:id', { schema: { params: idParam } }, async (req, reply) => {
    const { rows } = await pool.query(`${TRACK_SELECT} WHERE t.id = $1`, [req.params.id]);
    if (!rows.length) return reply.code(404).send({ error: 'not found' });
    return trackDto(rows[0]);
  });

  app.get<{ Querystring: { q: string; limit: number } }>('/api/search', {
    schema: {
      querystring: {
        type: 'object', required: ['q'],
        properties: { q: { type: 'string', minLength: 1, maxLength: 200 }, limit: { type: 'integer', minimum: 1, maximum: 100, default: 30 } },
      },
    },
  }, async (req) => {
    const q = req.query.q.trim().toLowerCase();
    const like = `%${q.replace(/[\\%_]/g, (m) => '\\' + m)}%`;
    const lim = req.query.limit;
    const [tracks, albums, artists] = await Promise.all([
      pool.query(`${TRACK_SELECT} WHERE NOT t.missing AND (t.search_text LIKE $1 OR t.search_text % $2)
                  ORDER BY (t.search_text LIKE $1) DESC, similarity(t.search_text, $2) DESC LIMIT $3`, [like, q, lim]),
      pool.query(`${ALBUM_SELECT} WHERE lower(al.title) LIKE $1 OR lower(al.title) % $2 GROUP BY al.id, ar.id
                  ORDER BY similarity(lower(al.title), $2) DESC LIMIT $3`, [like, q, lim]),
      pool.query(`SELECT id, name FROM artists WHERE (lower(name) LIKE $1 OR lower(name) % $2)
                    AND EXISTS (SELECT 1 FROM tracks t WHERE t.artist_id = artists.id AND NOT t.missing)
                  ORDER BY similarity(lower(name), $2) DESC LIMIT $3`, [like, q, lim]),
    ]);
    return { tracks: tracks.rows.map(trackDto), albums: albums.rows.map(albumDto), artists: artists.rows };
  });

  // "Continuar ouvindo": most recent distinct tracks for the current user.
  app.get<{ Querystring: { limit: number } }>('/api/me/recent', {
    schema: { querystring: { type: 'object', properties: { limit: { type: 'integer', minimum: 1, maximum: 50, default: 12 } } } },
  }, async (req) => {
    const { rows } = await pool.query(
      `${TRACK_SELECT}
       JOIN (SELECT track_id, max(started_at) AS last FROM play_events WHERE user_id = $1 GROUP BY track_id) r ON r.track_id = t.id
       WHERE NOT t.missing ORDER BY r.last DESC LIMIT $2`, [req.user.sub, req.query.limit]);
    return rows.map(trackDto);
  });

  // Listening history for Início's recommendations and Smart Shuffle (computed on the client, same code as the Local
  // edition): compact rows [trackId, startedAtMs, playedMs, completed, skipped], oldest first.
  app.get<{ Querystring: { limit: number } }>('/api/me/history', {
    schema: { querystring: { type: 'object', properties: { limit: { type: 'integer', minimum: 1, maximum: 20000, default: 5000 } } } },
  }, async (req) => {
    const { rows } = await pool.query<{ track_id: number; at: string; played_ms: number; completed: boolean; skipped: boolean }>(
      `SELECT track_id, (extract(epoch FROM started_at) * 1000)::bigint AS at, played_ms, completed, skipped
       FROM play_events WHERE user_id = $1 ORDER BY started_at DESC LIMIT $2`, [req.user.sub, req.query.limit]);
    return { events: rows.reverse().map((r) => [r.track_id, Number(r.at), r.played_ms, r.completed ? 1 : 0, r.skipped ? 1 : 0]) };
  });

  // Offline-first scrobbling: clients queue events locally and flush in batches; client_event_id makes retries idempotent.
  app.post<{ Body: { events: { clientEventId: string; trackId: number; startedAt: string; playedMs: number; completed?: boolean; skipped?: boolean; device?: string; source?: string; jamId?: string }[] } }>(
    '/api/play-events', {
      schema: {
        body: {
          type: 'object', required: ['events'],
          properties: {
            events: {
              type: 'array', maxItems: 500,
              items: {
                type: 'object', required: ['clientEventId', 'trackId', 'startedAt', 'playedMs'],
                properties: {
                  clientEventId: { type: 'string', minLength: 1, maxLength: 64 },
                  trackId: { type: 'integer' },
                  startedAt: { type: 'string', format: 'date-time' },
                  playedMs: { type: 'integer', minimum: 0 },
                  completed: { type: 'boolean' }, skipped: { type: 'boolean' },
                  device: { type: 'string', maxLength: 64 }, source: { type: 'string', maxLength: 32 }, jamId: { type: 'string', maxLength: 16 },
                },
              },
            },
          },
        },
      },
    }, async (req) => {
      const ev = req.body.events;
      if (!ev.length) return { accepted: 0 };
      const res = await pool.query(
        `INSERT INTO play_events (user_id, track_id, client_event_id, started_at, played_ms, completed, skipped, device, source, jam_id)
         SELECT $1, e.track_id, e.cid, e.started_at, e.played_ms, e.completed, e.skipped, e.device, e.source, e.jam_id
         FROM unnest($2::int[], $3::text[], $4::timestamptz[], $5::int[], $6::bool[], $7::bool[], $8::text[], $9::text[], $10::text[])
              AS e(track_id, cid, started_at, played_ms, completed, skipped, device, source, jam_id)
         WHERE EXISTS (SELECT 1 FROM tracks WHERE id = e.track_id)
         ON CONFLICT (user_id, client_event_id) DO NOTHING`,
        [req.user.sub, ev.map((e) => e.trackId), ev.map((e) => e.clientEventId), ev.map((e) => e.startedAt),
          ev.map((e) => e.playedMs), ev.map((e) => e.completed ?? false), ev.map((e) => e.skipped ?? false),
          ev.map((e) => e.device ?? null), ev.map((e) => e.source ?? null), ev.map((e) => e.jamId ?? null)]);
      return { accepted: res.rowCount };
    });
}

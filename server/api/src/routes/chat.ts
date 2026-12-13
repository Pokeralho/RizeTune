// Private chat: direct conversations with text, photos, videos, voice notes, stickers, shared tracks and playlists.
// Media lives content-addressed in assets/chat and is served through HMAC-signed URLs (never public).
// View-once media: only the recipient can open it, once; the file is purged shortly after.
import { createHash, createHmac, timingSafeEqual } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { mkdir, rename, rm, stat, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { extname, join } from 'node:path';
import type { FastifyInstance, FastifyReply, FastifyRequest } from 'fastify';
import multipart from '@fastify/multipart';
import sharp from 'sharp';
import { requireUser } from '../auth.ts';
import { publish } from '../bus.ts';
import { config } from '../config.ts';
import { pool } from '../db.ts';
import { runOk } from '../worker/proc.ts';
import { TRACK_SELECT, trackDto } from './catalog.ts';
import { parseRange } from './media.ts';

const chatDir = () => join(config.assetsDir, 'chat');
const MEDIA_TTL = 7 * 86400;          // normal media URLs
const ONCE_TTL = 10 * 60;             // a view-once URL works for 10 minutes after opening
const ONCE_PURGE_MS = 15 * 60_000;    // …then the file is deleted

function sig(file: string, userId: number, exp: number) {
  return createHmac('sha256', config.jwtSecret).update(`chat:${file}:${userId}:${exp}`).digest('base64url');
}
function mediaUrl(file: string | null, userId: number, ttl = MEDIA_TTL): string | null {
  if (!file) return null;
  const exp = Math.floor(Date.now() / 1000) + ttl;
  return `/api/chat/media/${file}?u=${userId}&exp=${exp}&sig=${sig(file, userId, exp)}`;
}
function verify(file: string, q: { u?: string; exp?: string; sig?: string }): boolean {
  const u = Number(q.u), exp = Number(q.exp);
  if (!q.sig || !Number.isInteger(u) || !Number.isInteger(exp) || exp < Date.now() / 1000) return false;
  const a = Buffer.from(q.sig), b = Buffer.from(sig(file, u, exp));
  return a.length === b.length && timingSafeEqual(a, b);
}

const MIME: Record<string, string> = {
  '.webp': 'image/webp', '.jpg': 'image/jpeg', '.png': 'image/png', '.gif': 'image/gif',
  '.mp4': 'video/mp4', '.webm': 'video/webm', '.mov': 'video/quicktime', '.3gp': 'video/3gpp',
  '.m4a': 'audio/mp4', '.aac': 'audio/aac', '.ogg': 'audio/ogg', '.opus': 'audio/ogg', '.mp3': 'audio/mpeg', '.weba': 'audio/webm',
};
const extFor = (mime: string, name: string) => {
  const e = extname(name).toLowerCase();
  if (MIME[e]) return e;
  return Object.entries(MIME).find(([, m]) => m === mime)?.[0] ?? '.bin';
};

/** Store a buffer content-addressed; returns the file name. */
async function store(buf: Buffer, ext: string): Promise<string> {
  const file = createHash('sha1').update(buf).digest('hex') + ext;
  await mkdir(chatDir(), { recursive: true });
  const dst = join(chatDir(), file);
  try { await stat(dst); } catch { const tmp = join(tmpdir(), `${file}.${process.pid}`); await writeFile(tmp, buf); await rename(tmp, dst).catch(async () => { await writeFile(dst, buf); await rm(tmp, { force: true }); }); }
  return file;
}

interface Media { file: string; mime: string; w?: number | null; h?: number | null; durationMs?: number | null; poster?: string | null }

async function processImage(buf: Buffer, sticker: boolean): Promise<Media> {
  const meta = await sharp(buf, { failOn: 'none', animated: true }).metadata();
  const animated = (meta.pages ?? 1) > 1;
  if (animated && (meta.format === 'webp' || meta.format === 'gif')) {      // keep animations as they are
    const ext = meta.format === 'gif' ? '.gif' : '.webp';
    return { file: await store(buf, ext), mime: MIME[ext]!, w: meta.width, h: meta.pageHeight ?? meta.height };
  }
  const max = sticker ? 512 : 2048;
  const img = sharp(buf, { failOn: 'none' }).rotate().resize(max, max, { fit: 'inside', withoutEnlargement: true });
  const out = await img.webp({ quality: sticker ? 90 : 84 }).toBuffer({ resolveWithObject: true });
  return { file: await store(out.data, '.webp'), mime: 'image/webp', w: out.info.width, h: out.info.height };
}

async function processVideo(buf: Buffer, name: string, mime: string): Promise<Media> {
  const ext = extFor(mime, name);
  const file = await store(buf, ext === '.bin' ? '.mp4' : ext);
  const abs = join(chatDir(), file);
  let w: number | null = null, h: number | null = null, durationMs: number | null = null, poster: string | null = null;
  try {
    const r = await runOk('ffprobe', ['-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=width,height:format=duration', '-of', 'json', abs], { timeoutMs: 30_000 });
    const j = JSON.parse(r.stdout.toString());
    w = j.streams?.[0]?.width ?? null; h = j.streams?.[0]?.height ?? null; durationMs = j.format?.duration ? Math.round(Number(j.format.duration) * 1000) : null;
  } catch { /* ignore */ }
  try {
    const tmp = join(tmpdir(), `${file}.jpg`);
    await runOk('ffmpeg', ['-hide_banner', '-y', '-ss', '0.4', '-i', abs, '-frames:v', '1', '-vf', 'scale=640:-2', tmp], { timeoutMs: 30_000 });
    const { readFile } = await import('node:fs/promises');
    poster = await store(await sharp(await readFile(tmp)).webp({ quality: 80 }).toBuffer(), '.webp');
    await rm(tmp, { force: true });
  } catch { /* poster is optional */ }
  return { file, mime: MIME[extname(file)] ?? 'video/mp4', w, h, durationMs, poster };
}

async function serveFile(req: FastifyRequest, reply: FastifyReply, abs: string, mime: string, cache: string) {
  let st; try { st = await stat(abs); } catch { return reply.code(404).send({ error: 'not found' }); }
  reply.header('Accept-Ranges', 'bytes').header('Content-Type', mime).header('Cache-Control', cache);
  // shared RFC 7233 parser: a reversed or empty range ("bytes=9-2", "bytes=-") must not reach createReadStream
  const range = parseRange(req.headers.range, st.size);
  if (range === 'unsatisfiable') return reply.code(416).header('Content-Range', `bytes */${st.size}`).send();
  if (range) {
    const { start, end } = range;
    reply.code(206).header('Content-Range', `bytes ${start}-${end}/${st.size}`).header('Content-Length', end - start + 1);
    return reply.send(createReadStream(abs, { start, end }));
  }
  reply.header('Content-Length', st.size);
  return reply.send(createReadStream(abs));
}

// ---------------------------------------------------------------- DTOs
const MSG_SELECT = `SELECT m.*, u.username AS sender_name, COALESCE(u.display_name, u.username) AS sender_display FROM messages m JOIN users u ON u.id = m.sender_id`;

async function playlistCard(id: number) {
  const p = await pool.query(`SELECT p.id, p.name, u.username AS owner, COALESCE(u.display_name, u.username) AS owner_display,
      (SELECT count(*) FROM playlist_tracks pt WHERE pt.playlist_id = p.id)::int AS n,
      (SELECT array_agg(c) FROM (SELECT DISTINCT al.cover_hash AS c FROM playlist_tracks pt JOIN tracks t ON t.id = pt.track_id JOIN albums al ON al.id = t.album_id
         WHERE pt.playlist_id = p.id AND al.cover_hash IS NOT NULL LIMIT 4) x) AS covers
    FROM playlists p JOIN users u ON u.id = p.owner_id WHERE p.id = $1`, [id]);
  const r = p.rows[0];
  return r ? { id: r.id, name: r.name, owner: r.owner_display, trackCount: r.n, covers: r.covers ?? [] } : null;
}

async function toDto(r: any, viewer: number) {
  const deleted = !!r.deleted_at;
  const once = r.view_once as boolean;
  const showMedia = !deleted && !r.media_purged && !once;
  let track = null, playlist = null;
  if (!deleted && r.track_id) { const t = await pool.query(`${TRACK_SELECT} WHERE t.id = $1`, [r.track_id]); if (t.rows[0]) track = trackDto(t.rows[0]); }
  if (!deleted && r.playlist_id) playlist = await playlistCard(r.playlist_id);
  return {
    id: Number(r.id), conversationId: r.conversation_id, senderId: r.sender_id, sender: r.sender_display, mine: r.sender_id === viewer,
    kind: r.kind, body: deleted ? null : r.body, createdAt: r.created_at, deleted,
    viewOnce: once, opened: !!r.opened_at, canOpen: once && !r.opened_at && r.sender_id !== viewer && !deleted && !r.media_purged,
    media: showMedia && r.media_file ? { url: mediaUrl(r.media_file, viewer), mime: r.media_mime, w: r.media_w, h: r.media_h, durationMs: r.duration_ms, posterUrl: mediaUrl(r.poster_file, viewer) } : null,
    // view-once: dimensions/duration only (no URL until opened)
    mediaInfo: once ? { mime: r.media_mime, durationMs: r.duration_ms } : null,
    track, playlist,
  };
}

async function members(convId: number): Promise<number[]> {
  const { rows } = await pool.query<{ user_id: number }>('SELECT user_id FROM conversation_members WHERE conversation_id = $1', [convId]);
  return rows.map((r) => r.user_id);
}
async function isMember(convId: number, userId: number) {
  return (await pool.query('SELECT 1 FROM conversation_members WHERE conversation_id = $1 AND user_id = $2', [convId, userId])).rowCount! > 0;
}
async function broadcast(convId: number, type: 'chat.message' | 'chat.updated', id: number | bigint) {
  const { rows } = await pool.query(`${MSG_SELECT} WHERE m.id = $1`, [id]);
  if (!rows[0]) return;
  for (const u of await members(convId)) await publish({ type, userId: u, message: await toDto(rows[0], u) });
}

export async function directWith(me: number, other: number): Promise<number> {
  const ex = await pool.query<{ conversation_id: number }>(`SELECT a.conversation_id FROM conversation_members a JOIN conversation_members b ON b.conversation_id = a.conversation_id
     WHERE a.user_id = $1 AND b.user_id = $2 AND (SELECT count(*) FROM conversation_members c WHERE c.conversation_id = a.conversation_id) = 2 LIMIT 1`, [me, other]);
  if (ex.rows[0]) return ex.rows[0].conversation_id;
  const c = await pool.query<{ id: number }>('INSERT INTO conversations DEFAULT VALUES RETURNING id');
  const id = c.rows[0]!.id;
  await pool.query('INSERT INTO conversation_members(conversation_id, user_id) VALUES ($1, $2), ($1, $3)', [id, me, other]);
  return id;
}

async function exists(table: 'tracks' | 'playlists', id: number | null | undefined) {
  return !!id && (await pool.query(`SELECT 1 FROM ${table} WHERE id = $1`, [id])).rowCount! > 0;
}

export async function insertMessage(convId: number, sender: number, f: Partial<{ kind: string; body: string | null; media: Media | null; trackId: number | null; playlistId: number | null; viewOnce: boolean }>) {
  const m = f.media;
  const { rows } = await pool.query<{ id: string }>(
    `INSERT INTO messages (conversation_id, sender_id, kind, body, media_file, media_mime, media_w, media_h, duration_ms, poster_file, track_id, playlist_id, view_once)
     VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13) RETURNING id`,
    [convId, sender, f.kind, f.body ?? null, m?.file ?? null, m?.mime ?? null, m?.w ?? null, m?.h ?? null, m?.durationMs ?? null, m?.poster ?? null,
      f.trackId ?? null, f.playlistId ?? null, f.viewOnce ?? false]);
  const id = Number(rows[0]!.id);
  await pool.query('UPDATE conversations SET last_at = now() WHERE id = $1', [convId]);
  await pool.query('UPDATE conversation_members SET last_read_id = GREATEST(last_read_id, $3) WHERE conversation_id = $1 AND user_id = $2', [convId, sender, id]);
  await broadcast(convId, 'chat.message', id);
  const { rows: r2 } = await pool.query(`${MSG_SELECT} WHERE m.id = $1`, [id]);
  return toDto(r2[0], sender);
}

/** Delete a media file unless another live message/sticker still uses it. */
async function purgeFile(file: string | null) {
  if (!file) return;
  const used = await pool.query(`SELECT 1 FROM messages WHERE (media_file = $1 OR poster_file = $1) AND NOT media_purged AND deleted_at IS NULL AND NOT (view_once AND opened_at IS NOT NULL)
     UNION ALL SELECT 1 FROM stickers WHERE media_file = $1 LIMIT 1`, [file]);
  if (!used.rowCount) await rm(join(chatDir(), file), { force: true });
}
async function purgeOpened() {
  const { rows } = await pool.query(`UPDATE messages SET media_purged = true WHERE view_once AND opened_at < now() - ($1 || ' milliseconds')::interval AND NOT media_purged
     RETURNING media_file, poster_file`, [String(ONCE_PURGE_MS)]);
  for (const r of rows) { await purgeFile(r.media_file); await purgeFile(r.poster_file); }
}

// ---------------------------------------------------------------- routes
export async function chatRoutes(app: FastifyInstance) {
  await app.register(multipart, { limits: { fileSize: 95 * 1024 * 1024, files: 1 } });   // Cloudflare caps requests at 100 MB
  setInterval(() => { purgeOpened().catch(() => {}); }, 60_000).unref();

  // signed, private media (img/video/audio tags can't send Authorization)
  app.get<{ Params: { file: string }; Querystring: { u?: string; exp?: string; sig?: string } }>('/api/chat/media/:file', {
    schema: { params: { type: 'object', properties: { file: { type: 'string', pattern: '^[a-f0-9]{40}\\.[a-z0-9]{2,5}$' } } } },
  }, async (req, reply) => {
    if (!verify(req.params.file, req.query)) return reply.code(403).send({ error: 'link expirado' });
    return serveFile(req, reply, join(chatDir(), req.params.file), MIME[extname(req.params.file)] ?? 'application/octet-stream', 'private, max-age=86400');
  });

  app.register(async (r) => {
    r.addHook('preHandler', requireUser);

    r.get('/api/chat/peers', async (req) => {
      const { rows } = await pool.query(`SELECT id, username, COALESCE(display_name, username) AS display, avatar_hash FROM users WHERE id <> $1 ORDER BY username`, [req.user.sub]);
      return rows.map((u) => ({ id: u.id, username: u.username, displayName: u.display, avatarHash: u.avatar_hash }));
    });

    r.get('/api/chat/conversations', async (req) => {
      const me = req.user.sub;
      const { rows } = await pool.query(`SELECT c.id, c.last_at, cm.last_read_id,
          (SELECT json_agg(json_build_object('id', u.id, 'username', u.username, 'displayName', COALESCE(u.display_name, u.username), 'avatarHash', u.avatar_hash))
             FROM conversation_members o JOIN users u ON u.id = o.user_id WHERE o.conversation_id = c.id AND o.user_id <> $1) AS peers,
          (SELECT count(*) FROM messages m WHERE m.conversation_id = c.id AND m.id > cm.last_read_id AND m.sender_id <> $1 AND m.deleted_at IS NULL)::int AS unread,
          (SELECT m.id FROM messages m WHERE m.conversation_id = c.id ORDER BY m.id DESC LIMIT 1) AS last_id,
          (SELECT max(o.last_read_id) FROM conversation_members o WHERE o.conversation_id = c.id AND o.user_id <> $1) AS peer_read
        FROM conversations c JOIN conversation_members cm ON cm.conversation_id = c.id AND cm.user_id = $1 ORDER BY c.last_at DESC`, [me]);
      return Promise.all(rows.map(async (c) => {
        let last = null;
        if (c.last_id) { const m = await pool.query(`${MSG_SELECT} WHERE m.id = $1`, [c.last_id]); last = await toDto(m.rows[0], me); }
        return { id: c.id, peers: c.peers ?? [], unread: c.unread, lastAt: c.last_at, peerRead: Number(c.peer_read ?? 0), last };
      }));
    });

    r.post<{ Params: { userId: number } }>('/api/chat/with/:userId', { schema: { params: { type: 'object', properties: { userId: { type: 'integer' } } } } }, async (req, reply) => {
      if (req.params.userId === req.user.sub) return reply.code(400).send({ error: 'escolha outra pessoa' });
      const u = await pool.query('SELECT 1 FROM users WHERE id = $1', [req.params.userId]);
      if (!u.rowCount) return reply.code(404).send({ error: 'usuário não encontrado' });
      return { id: await directWith(req.user.sub, req.params.userId) };
    });

    r.get<{ Params: { id: number }; Querystring: { before?: number; limit?: number } }>('/api/chat/conversations/:id/messages', {
      schema: { params: { type: 'object', properties: { id: { type: 'integer' } } }, querystring: { type: 'object', properties: { before: { type: 'integer' }, limit: { type: 'integer', minimum: 1, maximum: 100 } } } },
    }, async (req, reply) => {
      if (!await isMember(req.params.id, req.user.sub)) return reply.code(403).send({ error: 'forbidden' });
      const { rows } = await pool.query(`${MSG_SELECT} WHERE m.conversation_id = $1 AND ($2::bigint IS NULL OR m.id < $2) ORDER BY m.id DESC LIMIT $3`,
        [req.params.id, req.query.before ?? null, req.query.limit ?? 50]);
      return Promise.all(rows.map((m) => toDto(m, req.user.sub)));
    });

    r.post<{ Params: { id: number }; Body: { kind: string; body?: string; trackId?: number; playlistId?: number; stickerId?: number } }>('/api/chat/conversations/:id/messages', {
      schema: { params: { type: 'object', properties: { id: { type: 'integer' } } }, body: { type: 'object', required: ['kind'], properties: {
        kind: { type: 'string', enum: ['text', 'track', 'playlist', 'sticker'] }, body: { type: 'string', maxLength: 4000 },
        trackId: { type: 'integer' }, playlistId: { type: 'integer' }, stickerId: { type: 'integer' } } } },
    }, async (req, reply) => {
      const me = req.user.sub, b = req.body;
      if (!await isMember(req.params.id, me)) return reply.code(403).send({ error: 'forbidden' });
      if (b.kind === 'text') { if (!b.body?.trim()) return reply.code(400).send({ error: 'mensagem vazia' }); return insertMessage(req.params.id, me, { kind: 'text', body: b.body.trim() }); }
      if (b.kind === 'track' && !await exists('tracks', b.trackId)) return reply.code(404).send({ error: 'música não encontrada' });
      if (b.kind === 'playlist' && !await exists('playlists', b.playlistId)) return reply.code(404).send({ error: 'playlist não encontrada' });
      if (b.kind === 'track') { if (!b.trackId) return reply.code(400).send({ error: 'trackId' }); return insertMessage(req.params.id, me, { kind: 'track', trackId: b.trackId, body: b.body ?? null }); }
      if (b.kind === 'playlist') { if (!b.playlistId) return reply.code(400).send({ error: 'playlistId' }); return insertMessage(req.params.id, me, { kind: 'playlist', playlistId: b.playlistId, body: b.body ?? null }); }
      const s = await pool.query('SELECT media_file, mime, w, h FROM stickers WHERE id = $1 AND user_id = $2', [b.stickerId ?? 0, me]);
      if (!s.rows[0]) return reply.code(404).send({ error: 'figurinha não encontrada' });
      const st = s.rows[0];
      return insertMessage(req.params.id, me, { kind: 'sticker', media: { file: st.media_file, mime: st.mime, w: st.w, h: st.h } });
    });

    // photo / video / voice note (multipart "file"); ?kind=image|video|audio&viewOnce=1&durationMs=…
    r.post<{ Params: { id: number }; Querystring: { kind: string; viewOnce?: string; durationMs?: number; body?: string } }>('/api/chat/conversations/:id/upload', {
      schema: { params: { type: 'object', properties: { id: { type: 'integer' } } }, querystring: { type: 'object', required: ['kind'], properties: {
        kind: { type: 'string', enum: ['image', 'video', 'audio'] }, viewOnce: { type: 'string' }, durationMs: { type: 'integer' }, body: { type: 'string', maxLength: 1000 } } } },
    }, async (req, reply) => {
      const me = req.user.sub, q = req.query;
      if (!await isMember(req.params.id, me)) return reply.code(403).send({ error: 'forbidden' });
      const f = await req.file();
      if (!f) return reply.code(400).send({ error: 'arquivo ausente' });
      const buf = await f.toBuffer();
      let media: Media;
      try {
        if (q.kind === 'image') media = await processImage(buf, false);
        else if (q.kind === 'video') media = await processVideo(buf, f.filename, f.mimetype);
        else { const ext = extFor(f.mimetype, f.filename); media = { file: await store(buf, ext === '.bin' ? '.m4a' : ext), mime: MIME[ext] ?? 'audio/mp4', durationMs: q.durationMs ?? null }; }
      } catch (e) { return reply.code(400).send({ error: `arquivo inválido: ${(e as Error).message}` }); }
      const viewOnce = q.viewOnce === '1' && q.kind !== 'audio';
      return insertMessage(req.params.id, me, { kind: q.kind, media, viewOnce, body: q.body?.trim() || null });
    });

    // view-once: the recipient gets a short-lived URL exactly once
    r.post<{ Params: { id: number } }>('/api/chat/messages/:id/open', { schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } } }, async (req, reply) => {
      const me = req.user.sub;
      const { rows } = await pool.query(`UPDATE messages m SET opened_at = now() WHERE m.id = $1 AND m.view_once AND m.opened_at IS NULL AND m.sender_id <> $2 AND NOT m.media_purged
          AND m.deleted_at IS NULL AND EXISTS (SELECT 1 FROM conversation_members cm WHERE cm.conversation_id = m.conversation_id AND cm.user_id = $2)
        RETURNING m.conversation_id, m.media_file, m.media_mime, m.media_w, m.media_h, m.duration_ms`, [req.params.id, me]);
      const r0 = rows[0];
      if (!r0) return reply.code(410).send({ error: 'essa mídia já foi aberta' });
      await broadcast(r0.conversation_id, 'chat.updated', req.params.id);
      return { url: mediaUrl(r0.media_file, me, ONCE_TTL), mime: r0.media_mime, w: r0.media_w, h: r0.media_h, durationMs: r0.duration_ms };
    });

    r.delete<{ Params: { id: number } }>('/api/chat/messages/:id', { schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } } }, async (req, reply) => {
      const { rows } = await pool.query(`UPDATE messages SET deleted_at = now() WHERE id = $1 AND sender_id = $2 AND deleted_at IS NULL RETURNING conversation_id, media_file, poster_file`, [req.params.id, req.user.sub]);
      if (!rows[0]) return reply.code(404).send({ error: 'not found' });
      await purgeFile(rows[0].media_file); await purgeFile(rows[0].poster_file);
      await broadcast(rows[0].conversation_id, 'chat.updated', req.params.id);
      return { ok: true };
    });

    r.post<{ Params: { id: number }; Body: { lastId: number } }>('/api/chat/conversations/:id/read', {
      schema: { params: { type: 'object', properties: { id: { type: 'integer' } } }, body: { type: 'object', required: ['lastId'], properties: { lastId: { type: 'integer' } } } },
    }, async (req, reply) => {
      // non-members must not push read receipts into someone else's conversation
      if (!await isMember(req.params.id, req.user.sub)) return reply.code(403).send({ error: 'forbidden' });
      await pool.query('UPDATE conversation_members SET last_read_id = GREATEST(last_read_id, $3) WHERE conversation_id = $1 AND user_id = $2', [req.params.id, req.user.sub, req.body.lastId]);
      for (const u of await members(req.params.id)) await publish({ type: 'chat.read', userId: u, conversationId: req.params.id, readerId: req.user.sub, lastId: req.body.lastId });
      return { ok: true };
    });

    r.post<{ Params: { id: number } }>('/api/chat/conversations/:id/typing', { schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } } }, async (req, reply) => {
      if (!await isMember(req.params.id, req.user.sub)) return reply.code(403).send({ error: 'forbidden' });
      for (const u of await members(req.params.id)) if (u !== req.user.sub) await publish({ type: 'chat.typing', userId: u, conversationId: req.params.id, from: req.user.sub });
      return { ok: true };
    });

    // the L gesture: share what I'm listening to (or a playlist) with my partner — the most recent conversation, else the other user
    r.post<{ Body: { trackId?: number; playlistId?: number; conversationId?: number; toUserId?: number } }>('/api/chat/share', {
      schema: { body: { type: 'object', properties: { trackId: { type: 'integer' }, playlistId: { type: 'integer' }, conversationId: { type: 'integer' }, toUserId: { type: 'integer' } } } },
    }, async (req, reply) => {
      const me = req.user.sub, b = req.body;
      if (!b.trackId && !b.playlistId) return reply.code(400).send({ error: 'nada para compartilhar' });
      if (b.trackId ? !await exists('tracks', b.trackId) : !await exists('playlists', b.playlistId)) return reply.code(404).send({ error: 'não encontrado' });
      let conv = b.conversationId && await isMember(b.conversationId, me) ? b.conversationId : null;
      if (b.toUserId && b.toUserId !== me) {   // a gesture bound to a person: straight to our direct chat
        if (!(await pool.query('SELECT 1 FROM users WHERE id = $1', [b.toUserId])).rowCount) return reply.code(404).send({ error: 'pessoa não encontrada' });
        conv = await directWith(me, b.toUserId);
      }
      if (!conv) {
        const last = await pool.query<{ id: number }>(`SELECT c.id FROM conversations c JOIN conversation_members cm ON cm.conversation_id = c.id AND cm.user_id = $1 ORDER BY c.last_at DESC LIMIT 1`, [me]);
        conv = last.rows[0]?.id ?? null;
      }
      if (!conv) {
        const other = await pool.query<{ id: number }>(`SELECT id FROM users WHERE id <> $1 ORDER BY (username = 'admin')::int, id LIMIT 1`, [me]);
        if (!other.rows[0]) return reply.code(404).send({ error: 'ninguém para compartilhar' });
        conv = await directWith(me, other.rows[0].id);
      }
      const msg = await insertMessage(conv, me, b.trackId ? { kind: 'track', trackId: b.trackId } : { kind: 'playlist', playlistId: b.playlistId! });
      const to = await pool.query(`SELECT COALESCE(u.display_name, u.username) AS n FROM conversation_members cm JOIN users u ON u.id = cm.user_id WHERE cm.conversation_id = $1 AND cm.user_id <> $2 LIMIT 1`, [conv, me]);
      return { conversationId: conv, to: to.rows[0]?.n ?? '', message: msg };
    });

    // ---- stickers (my collection, kept on the server)
    r.get('/api/stickers', async (req) => {
      const { rows } = await pool.query('SELECT id, media_file, mime, w, h FROM stickers WHERE user_id = $1 ORDER BY id DESC', [req.user.sub]);
      return rows.map((s) => ({ id: s.id, url: mediaUrl(s.media_file, req.user.sub), mime: s.mime, w: s.w, h: s.h }));
    });
    r.post('/api/stickers', async (req, reply) => {
      const f = await req.file();
      if (!f) return reply.code(400).send({ error: 'arquivo ausente' });
      let m: Media;
      try { m = await processImage(await f.toBuffer(), true); } catch { return reply.code(400).send({ error: 'imagem inválida' }); }
      const { rows } = await pool.query(`INSERT INTO stickers(user_id, media_file, mime, w, h) VALUES ($1,$2,$3,$4,$5)
        ON CONFLICT (user_id, media_file) DO UPDATE SET created_at = now() RETURNING id`, [req.user.sub, m.file, m.mime, m.w ?? null, m.h ?? null]);
      return { id: rows[0].id, url: mediaUrl(m.file, req.user.sub), mime: m.mime, w: m.w, h: m.h };
    });
    r.post<{ Params: { id: number } }>('/api/stickers/from-message/:id', { schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } } }, async (req, reply) => {
      const m = await pool.query(`SELECT m.media_file, m.media_mime, m.media_w, m.media_h FROM messages m JOIN conversation_members cm ON cm.conversation_id = m.conversation_id AND cm.user_id = $2
        WHERE m.id = $1 AND m.kind IN ('sticker','image') AND NOT m.view_once AND m.deleted_at IS NULL AND NOT m.media_purged`, [req.params.id, req.user.sub]);
      const s = m.rows[0];
      if (!s) return reply.code(404).send({ error: 'not found' });
      const { rows } = await pool.query(`INSERT INTO stickers(user_id, media_file, mime, w, h) VALUES ($1,$2,$3,$4,$5)
        ON CONFLICT (user_id, media_file) DO UPDATE SET created_at = now() RETURNING id`, [req.user.sub, s.media_file, s.media_mime, s.media_w, s.media_h]);
      return { id: rows[0].id };
    });
    r.delete<{ Params: { id: number } }>('/api/stickers/:id', { schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } } }, async (req) => {
      const { rows } = await pool.query('DELETE FROM stickers WHERE id = $1 AND user_id = $2 RETURNING media_file', [req.params.id, req.user.sub]);
      if (rows[0]) await purgeFile(rows[0].media_file);
      return { ok: true };
    });

    // ---- shared playlist → save my own copy
    r.post<{ Params: { id: number } }>('/api/playlists/:id/copy', { schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } } }, async (req, reply) => {
      const p = await pool.query('SELECT name, description FROM playlists WHERE id = $1', [req.params.id]);
      if (!p.rows[0]) return reply.code(404).send({ error: 'not found' });
      const n = await pool.query<{ id: number }>('INSERT INTO playlists(owner_id, name, description) VALUES ($1, $2, $3) RETURNING id', [req.user.sub, p.rows[0].name, p.rows[0].description]);
      const id = n.rows[0]!.id;
      await pool.query(`INSERT INTO playlist_tracks(playlist_id, track_id, position, added_by) SELECT $2, track_id, position, $3 FROM playlist_tracks WHERE playlist_id = $1`, [req.params.id, id, req.user.sub]);
      await publish({ type: 'playlist.updated', userId: req.user.sub, playlistId: id });
      return { id };
    });
  });
}

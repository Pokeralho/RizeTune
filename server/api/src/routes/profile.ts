// Profile customization: display name, photo, UI preferences (accent colors, weather city…).
import { createHash } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import sharp from 'sharp';
import multipart from '@fastify/multipart';
import { requireUser } from '../auth.ts';
import { config } from '../config.ts';
import { pool } from '../db.ts';

const avatarDir = () => join(config.assetsDir, 'avatars');

export async function profileRoutes(app: FastifyInstance) {
  await app.register(multipart, { limits: { fileSize: 12 * 1024 * 1024, files: 1 } });
  // public, content-addressed (like covers)
  app.get<{ Params: { hash: string } }>('/api/avatars/:hash', {
    schema: { params: { type: 'object', properties: { hash: { type: 'string', pattern: '^[a-f0-9]{40}$' } } } },
  }, async (req, reply) => {
    try { return reply.header('Content-Type', 'image/webp').header('Cache-Control', 'public, max-age=31536000, immutable').send(await readFile(join(avatarDir(), `${req.params.hash}.webp`))); }
    catch { return reply.code(404).send({ error: 'not found' }); }
  });

  app.get('/api/me/profile', { preHandler: requireUser }, async (req) => {
    const { rows } = await pool.query('SELECT id, username, is_admin, display_name, avatar_hash, prefs FROM users WHERE id = $1', [req.user.sub]);
    const u = rows[0];
    return { id: u.id, username: u.username, isAdmin: u.is_admin, displayName: u.display_name ?? u.username, avatarHash: u.avatar_hash, prefs: u.prefs ?? {} };
  });

  app.patch<{ Body: { displayName?: string; prefs?: Record<string, unknown> } }>('/api/me/profile', {
    preHandler: requireUser,
    schema: { body: { type: 'object', properties: { displayName: { type: 'string', maxLength: 40 }, prefs: { type: 'object' } } } },
  }, async (req) => {
    const prefs = req.body.prefs ? JSON.stringify(req.body.prefs).length < 4000 ? req.body.prefs : {} : null;
    await pool.query(`UPDATE users SET display_name = COALESCE(NULLIF($2, ''), display_name), prefs = CASE WHEN $3::jsonb IS NULL THEN prefs ELSE prefs || $3::jsonb END WHERE id = $1`,
      [req.user.sub, req.body.displayName?.trim() ?? null, prefs ? JSON.stringify(prefs) : null]);
    return { ok: true };
  });

  app.post('/api/me/avatar', { preHandler: requireUser }, async (req, reply) => {
    const file = await req.file();
    if (!file) return reply.code(400).send({ error: 'envie uma imagem' });
    const buf = await file.toBuffer();
    let out: Buffer;
    try { out = await sharp(buf, { failOn: 'none' }).rotate().resize(320, 320, { fit: 'cover' }).webp({ quality: 85 }).toBuffer(); }
    catch { return reply.code(400).send({ error: 'imagem inválida' }); }
    const hash = createHash('sha1').update(out).digest('hex');
    await mkdir(avatarDir(), { recursive: true });
    await writeFile(join(avatarDir(), `${hash}.webp`), out);
    await pool.query('UPDATE users SET avatar_hash = $2 WHERE id = $1', [req.user.sub, hash]);
    return { avatarHash: hash };
  });
}

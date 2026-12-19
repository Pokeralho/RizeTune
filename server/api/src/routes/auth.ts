import type { FastifyInstance } from 'fastify';
import { requireAdmin, requireUser, verifyPassword } from '../auth.ts';
import { config } from '../config.ts';
import { pool } from '../db.ts';
import { LIMITS } from '../limits.ts';
import { scanLibrary, scanState } from '../scanner.ts';

// Naive in-memory brute-force guard (single instance, small user base).
const failures = new Map<string, { n: number; until: number }>();

export async function authRoutes(app: FastifyInstance) {
  app.post<{ Body: { username: string; password: string } }>('/api/auth/login', {
    config: { rateLimit: LIMITS.login },
    schema: {
      body: {
        type: 'object', required: ['username', 'password'],
        properties: { username: { type: 'string', minLength: 1, maxLength: 64 }, password: { type: 'string', minLength: 1, maxLength: 256 } },
      },
    },
  }, async (req, reply) => {
    const key = `${req.ip}|${req.body.username.toLowerCase()}`;
    const ukey = `*|${req.body.username.toLowerCase()}`;   // per account, whatever the IP: invite passwords are short (6 digits)
    const f = failures.get(key), fu = failures.get(ukey);
    if ((f && f.until > Date.now()) || (fu && fu.until > Date.now())) return reply.code(429).send({ error: 'too many attempts, try later' });

    const { rows } = await pool.query<{ id: number; username: string; password_hash: string; is_admin: boolean }>(
      'SELECT id, username, password_hash, is_admin FROM users WHERE lower(username) = lower($1)', [req.body.username]);
    const u = rows[0];
    if (!u || !(await verifyPassword(req.body.password, u.password_hash))) {
      const n = (f?.n ?? 0) + 1;
      failures.set(key, { n, until: n >= 5 ? Date.now() + 60_000 * Math.min(2 ** (n - 5), 60) : 0 });
      const nu = (fu?.n ?? 0) + 1;   // 10 misses on one account from anywhere → 15 min, doubling up to a day
      failures.set(ukey, { n: nu, until: nu >= 10 ? Date.now() + 15 * 60_000 * Math.min(2 ** (nu - 10), 96) : 0 });
      return reply.code(401).send({ error: 'invalid credentials' });
    }
    failures.delete(key); failures.delete(ukey);
    pool.query('UPDATE users SET last_login_at = now() WHERE id = $1', [u.id]).catch(() => {});
    const token = app.jwt.sign({ sub: u.id, username: u.username, admin: u.is_admin }, { expiresIn: config.tokenTtl });
    return { token, user: { id: u.id, username: u.username, isAdmin: u.is_admin } };
  });

  app.get('/api/me', { preHandler: requireUser }, async (req) => ({
    id: req.user.sub, username: req.user.username, isAdmin: req.user.admin,
    features: { ingest: config.ingestEnabled },
  }));

  app.post('/api/admin/scan', { preHandler: requireAdmin }, async (req, reply) => {
    if (scanState.running) return reply.code(409).send({ error: 'scan already running', state: scanState });
    scanLibrary((m) => req.log.info(m)).catch((e) => req.log.error(e, 'scan failed'));
    return reply.code(202).send({ started: true });
  });

  app.get('/api/admin/scan', { preHandler: requireAdmin }, async () => scanState);

  app.get('/api/admin/stats', { preHandler: requireAdmin }, async () => {
    const { rows } = await pool.query(`SELECT
      (SELECT count(*)::int FROM tracks WHERE NOT missing) AS tracks,
      (SELECT count(*)::int FROM tracks WHERE missing) AS missing_tracks,
      (SELECT count(*)::int FROM albums) AS albums,
      (SELECT count(*)::int FROM artists) AS artists,
      (SELECT coalesce(sum(size_bytes), 0)::bigint FROM tracks WHERE NOT missing) AS library_bytes,
      (SELECT coalesce(sum(duration_ms), 0)::bigint FROM tracks WHERE NOT missing) AS library_ms,
      (SELECT count(*)::int FROM play_events) AS play_events`);
    return rows[0];
  });
}

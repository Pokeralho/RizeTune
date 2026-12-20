import type { FastifyInstance } from 'fastify';
import { requireAdmin, requireUser, signToken, verifyPassword } from '../auth.ts';
import { config } from '../config.ts';
import { pool } from '../db.ts';
import { scanLibrary, scanState } from '../scanner.ts';

// Naive in-memory brute-force guard (single instance, small user base).
// Hard lock per IP + account, plus an account-wide one (invite passwords are 6 digits, so guesses spread over many
// IPs must add up): 10 misses from anywhere lock the account for 15 min for every IP except those that signed in to
// it successfully before. Attackers get ~10 guesses per 15 min in total; the owner's usual devices are never locked out.
const failures = new Map<string, { n: number; until: number; last: number }>();
const ACCOUNT_LOCK_MS = 15 * 60_000;
const KNOWN_MS = 30 * 24 * 3600_000;
const known = new Map<string, number>(); // `${ip}|${user}` → last successful login

export async function authRoutes(app: FastifyInstance) {
  app.post<{ Body: { username: string; password: string } }>('/api/auth/login', {
    schema: {
      body: {
        type: 'object', required: ['username', 'password'],
        properties: { username: { type: 'string', minLength: 1, maxLength: 64 }, password: { type: 'string', minLength: 1, maxLength: 256 } },
      },
    },
  }, async (req, reply) => {
    const now = Date.now();
    const key = `${req.ip}|${req.body.username.toLowerCase()}`;
    const ukey = `*|${req.body.username.toLowerCase()}`;
    const f = failures.get(key);
    let fu = failures.get(ukey);
    if (fu && now - fu.last > ACCOUNT_LOCK_MS) { failures.delete(ukey); fu = undefined; } // a quiet window resets the account count
    const k = known.get(key);
    const trusted = k !== undefined && now - k < KNOWN_MS;
    if ((f && f.until > now) || (fu && fu.until > now && !trusted)) return reply.code(429).send({ error: 'too many attempts, try later' });

    const { rows } = await pool.query<{ id: number; username: string; password_hash: string; is_admin: boolean; token_version: number }>(
      'SELECT id, username, password_hash, is_admin, token_version FROM users WHERE lower(username) = lower($1)', [req.body.username]);
    const u = rows[0];
    if (!u || !(await verifyPassword(req.body.password, u.password_hash))) {
      const n = (f?.n ?? 0) + 1;   // this IP: 5 misses → 1 min, doubling up to an hour
      failures.set(key, { n, last: now, until: n >= 5 ? now + 60_000 * Math.min(2 ** (n - 5), 60) : 0 });
      const nu = (fu?.n ?? 0) + 1; // this account from anywhere: 10 misses → 15 min for the failing IPs, never longer
      failures.set(ukey, { n: nu, last: now, until: nu >= 10 ? now + ACCOUNT_LOCK_MS : 0 });
      if (failures.size > 10_000) for (const [k, v] of failures) if (v.until < now && now - v.last > ACCOUNT_LOCK_MS) failures.delete(k);
      return reply.code(401).send({ error: 'invalid credentials' });
    }
    failures.delete(key); // the account counter stays: a success from one IP must not wipe an attack running from others
    known.set(key, now);
    if (known.size > 10_000) for (const [kk, at] of known) if (now - at > KNOWN_MS) known.delete(kk);
    pool.query('UPDATE users SET last_login_at = now() WHERE id = $1', [u.id]).catch(() => {});
    const token = signToken(app, u);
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

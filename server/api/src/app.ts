import { readFile } from 'node:fs/promises';
import { extname, join, normalize, resolve, sep } from 'node:path';
import Fastify from 'fastify';
import pg from 'pg';
import jwt from '@fastify/jwt';
import rateLimit from '@fastify/rate-limit';
import { config } from './config.ts';
import { pool } from './db.ts';
import { authRoutes } from './routes/auth.ts';
import { catalogRoutes } from './routes/catalog.ts';
import { mediaRoutes } from './routes/media.ts';
import { featureRoutes } from './routes/features.ts';
import { blendRoutes, insightRoutes } from './routes/insights.ts';
import { importRoutes } from './routes/imports.ts';
import { uploadRoutes } from './routes/uploads.ts';
import { chatRoutes } from './routes/chat.ts';
import { profileRoutes } from './routes/profile.ts';
import { inviteRoutes } from './routes/invites.ts';
import { wsRoutes } from './ws.ts';
import { ingestGate } from './ingest-gate.ts';

/**
 * Postgres errors caused by request input that passed schema validation (an id beyond int4, a track id that does not
 * exist, an unknown time zone…) are client errors, not 500s.
 */
export function dbErrorStatus(err: unknown): { status: number; error: string } | null {
  if (!(err instanceof pg.DatabaseError) || !err.code) return null;
  if (err.code.startsWith('22')) return { status: 400, error: 'invalid input' };          // data exception
  if (err.code === '23503') return { status: 404, error: 'referenced item not found' };   // foreign_key_violation
  if (err.code === '23502') return { status: 400, error: 'missing or invalid reference' }; // not_null_violation
  if (err.code === '23505') return { status: 409, error: 'already exists' };              // unique_violation
  return null;
}

export async function buildApp() {
  const app = Fastify({
    logger: { level: process.env.LOG_LEVEL ?? 'info', redact: ['req.headers.authorization', 'req.query.sig'] },
    trustProxy: true, // behind Caddy
    ajv: { customOptions: { coerceTypes: true, removeAdditional: true } },
  });

  await app.register(jwt, { secret: config.jwtSecret });
  // Opt-in per route (`config.rateLimit`, see LIMITS): login, password change, invites. Keyed by client IP (Caddy sets it).
  await app.register(rateLimit, {
    global: false,
    errorResponseBuilder: (_req, ctx) => Object.assign(new Error(`too many attempts, try again in ${ctx.after}`), { statusCode: ctx.statusCode }),
  });
  app.addHook('onRequest', ingestGate);
  // Set before the route plugins so every encapsulated context inherits it.
  app.setErrorHandler((err, req, reply) => {
    const mapped = dbErrorStatus(err);
    if (mapped) {
      req.log.info({ code: (err as { code?: string }).code, msg: (err as Error).message }, 'database rejected request input');
      return reply.code(mapped.status).send({ error: mapped.error });
    }
    const status = (err as { statusCode?: number }).statusCode ?? 500;
    if (status === 429) return reply.code(429).send({ error: (err as Error).message }); // same shape as every other API error
    if (status >= 500) {
      // never echo internal messages (SQL, file paths) to clients
      req.log.error(err);
      return reply.code(status).send({ error: 'internal server error' });
    }
    throw err; // 4xx from Fastify (validation, body/file limits…): the default handler formats them
  });

  app.get('/api/health', async () => {
    await pool.query('SELECT 1');
    return { ok: true };
  });

  // Public, unauthenticated: lets clients adapt their UI before login (e.g. hide "Caçar" when ingestion is off).
  app.get('/api/server-info', async () => ({ name: 'RizeTune', features: { ingest: config.ingestEnabled } }));

  await app.register(authRoutes);
  await app.register(mediaRoutes);
  await app.register(catalogRoutes);
  await app.register(featureRoutes);
  await app.register(insightRoutes);
  await app.register(importRoutes);
  await app.register(uploadRoutes);
  await app.register(profileRoutes);
  await app.register(chatRoutes);
  await app.register(inviteRoutes);
  await app.register(blendRoutes);
  await app.register(wsRoutes);

  // Dev convenience only — in production Caddy serves apps/web from the SSD.
  if (config.webDir) {
    const roots = [config.webDir, resolve(config.webDir, '../../packages/design-tokens')];
    const types: Record<string, string> = { '.html': 'text/html', '.css': 'text/css', '.js': 'text/javascript', '.png': 'image/png', '.webp': 'image/webp', '.svg': 'image/svg+xml', '.webmanifest': 'application/manifest+json',
      '.ttf': 'font/ttf', '.woff2': 'font/woff2', '.json': 'application/json', '.txt': 'text/plain; charset=utf-8' };
    app.get('/*', async (req, reply) => {
      if (req.url.startsWith('/api/')) return reply.code(404).send({ error: 'not found' });
      let decoded: string;
      try { decoded = decodeURIComponent(req.url.split('?')[0]!); } catch { return reply.code(400).send({ error: 'bad path' }); }
      const rel = normalize(decoded).replace(/^([/\\])+/, '') || 'index.html';
      for (const root of roots) {
        const abs = resolve(root, rel);
        if (abs !== root && !abs.startsWith(root + sep)) continue;
        try { return reply.type(types[extname(abs)] ?? 'application/octet-stream').send(await readFile(abs)); } catch { /* next */ }
      }
      return reply.type('text/html').send(await readFile(join(config.webDir!, 'index.html'))); // SPA fallback
    });
  }

  return app;
}

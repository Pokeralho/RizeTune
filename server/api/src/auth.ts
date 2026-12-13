import { createHmac, randomBytes, scrypt, timingSafeEqual } from 'node:crypto';
import { promisify } from 'node:util';
import type { FastifyReply, FastifyRequest } from 'fastify';
import { config } from './config.ts';
import { pool } from './db.ts';

const scryptAsync = promisify(scrypt) as (pw: string, salt: Buffer, keylen: number) => Promise<Buffer>;

export async function hashPassword(pw: string): Promise<string> {
  const salt = randomBytes(16);
  const key = await scryptAsync(pw, salt, 64);
  return `scrypt$${salt.toString('base64')}$${key.toString('base64')}`;
}

export async function verifyPassword(pw: string, stored: string): Promise<boolean> {
  const [alg, saltB64, keyB64] = stored.split('$');
  if (alg !== 'scrypt' || !saltB64 || !keyB64) return false;
  const expected = Buffer.from(keyB64, 'base64');
  const key = await scryptAsync(pw, Buffer.from(saltB64, 'base64'), expected.length);
  return timingSafeEqual(key, expected);
}

export async function createUser(username: string, password: string, isAdmin = false, minLength = 8): Promise<number> {
  if (password.length < minLength) throw new Error(`password must be at least ${minLength} characters`);
  const { rows } = await pool.query<{ id: number }>(
    'INSERT INTO users(username, password_hash, is_admin) VALUES ($1, $2, $3) RETURNING id',
    [username, await hashPassword(password), isAdmin],
  );
  return rows[0]!.id;
}

export interface JwtUser { sub: number; username: string; admin: boolean }

declare module '@fastify/jwt' {
  interface FastifyJWT { payload: JwtUser; user: JwtUser }
}

export async function requireUser(req: FastifyRequest, reply: FastifyReply): Promise<void> {
  try {
    await req.jwtVerify();
  } catch {
    return reply.code(401).send({ error: 'unauthorized' });
  }
}

export async function requireAdmin(req: FastifyRequest, reply: FastifyReply): Promise<void> {
  await requireUser(req, reply);
  if (reply.sent) return;
  if (!req.user.admin) return reply.code(403).send({ error: 'forbidden' });
}

// ---- Signed media URLs: <audio>/<img> can't send Authorization headers, so the
// client asks for a short-lived HMAC-signed URL instead of putting the JWT in the query string.
function sign(trackId: number, userId: number, exp: number): string {
  return createHmac('sha256', config.jwtSecret).update(`stream:${trackId}:${userId}:${exp}`).digest('base64url');
}

export function signedStreamQuery(trackId: number, userId: number): string {
  const exp = Math.floor(Date.now() / 1000) + config.streamUrlTtlSec;
  return `u=${userId}&exp=${exp}&sig=${sign(trackId, userId, exp)}`;
}

export function verifyStreamSig(trackId: number, q: { u?: string; exp?: string; sig?: string }): number | null {
  const userId = Number(q.u), exp = Number(q.exp);
  if (!q.sig || !Number.isInteger(userId) || !Number.isInteger(exp)) return null;
  if (exp < Date.now() / 1000) return null;
  const a = Buffer.from(q.sig), b = Buffer.from(sign(trackId, userId, exp));
  return a.length === b.length && timingSafeEqual(a, b) ? userId : null;
}

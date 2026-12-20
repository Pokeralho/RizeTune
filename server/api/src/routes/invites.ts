// Invites: a member creates an account for a friend, gets a one-time readable password to send (WhatsApp),
// and a direct conversation between the two is opened right away.
import { randomInt } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { createUser, requireUser, setPassword } from '../auth.ts';
import { pool } from '../db.ts';
import { directWith } from './chat.ts';

const MAX_INVITES = 20;                       // per member (admins unlimited)
/** Six digits: easy to type on a phone and to read out. Brute force is stopped by the per-account login lockout (auth.ts). */
export function friendlyPassword(): string {
  return String(randomInt(0, 1_000_000)).padStart(6, '0');
}

/** "Pom Pom!" → "pompom"; keeps the allowed charset of usernames. */
export function slugUsername(name: string): string {
  return name.normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase().replace(/[^a-z0-9_.-]+/g, '').slice(0, 24);
}

export async function inviteRoutes(app: FastifyInstance) {
  app.register(async (r) => {
    r.addHook('preHandler', requireUser);

    r.get('/api/invites', async (req) => {
      const { rows } = await pool.query(`SELECT id, username, COALESCE(display_name, username) AS display, avatar_hash, created_at, last_login_at
        FROM users WHERE invited_by = $1 ORDER BY created_at DESC`, [req.user.sub]);
      return rows.map((u) => ({ id: u.id, username: u.username, displayName: u.display, avatarHash: u.avatar_hash,
        createdAt: u.created_at, lastLoginAt: u.last_login_at, joined: !!u.last_login_at }));
    });

    r.post<{ Body: { name: string; username?: string } }>('/api/invites', {
      schema: { body: { type: 'object', required: ['name'], properties: {
        name: { type: 'string', minLength: 1, maxLength: 40 }, username: { type: 'string', pattern: '^[A-Za-z0-9_.-]{2,32}$' } } } },
    }, async (req, reply) => {
      const me = req.user.sub;
      if (!req.user.admin) {
        const n = (await pool.query<{ n: number }>('SELECT count(*)::int AS n FROM users WHERE invited_by = $1', [me])).rows[0]!.n;
        if (n >= MAX_INVITES) return reply.code(429).send({ error: `limite de ${MAX_INVITES} convites atingido` });
      }
      // no control/invisible/bidi characters in a name that ends up in chats and WhatsApp messages
      const display = req.body.name.replace(/[\p{Cc}\p{Cf}\u2028\u2029]/gu, '').replace(/\s+/g, ' ').trim().slice(0, 40);
      if (!display) return reply.code(400).send({ error: 'digite um nome' });
      let base = req.body.username?.toLowerCase() ?? slugUsername(display);
      if (base.length < 2) base = `amigo${randomInt(100, 999)}`;
      const password = friendlyPassword();
      // pick a free username: pom, pom2, pom3…
      let id: number | null = null, username = base;
      for (let i = 1; i <= 50 && id == null; i++) {
        username = i === 1 ? base : `${base}${i}`;
        try { id = await createUser(username, password, false, 6); }
        catch (e) { if ((e as { code?: string }).code !== '23505') throw e; if (req.body.username) return reply.code(409).send({ error: 'esse usuário já existe' }); }
      }
      if (id == null) return reply.code(409).send({ error: 'não achei um nome de usuário livre' });
      await pool.query('UPDATE users SET display_name = $2, invited_by = $3 WHERE id = $1', [id, display, me]);
      const conversationId = await directWith(me, id);
      return reply.code(201).send({ id, username, displayName: display, password, conversationId });
    });

    // a new password for someone I invited who hasn't logged in yet (lost the message, typo…); afterwards only an admin
    // can, or the inviter would hold a permanent key to the friend's account
    r.post<{ Params: { id: number } }>('/api/invites/:id/reset', {
      schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } },
    }, async (req, reply) => {
      const u = (await pool.query<{ username: string; display: string; invited_by: number | null; is_admin: boolean; joined: boolean }>(
        `SELECT username, COALESCE(display_name, username) AS display, invited_by, is_admin, last_login_at IS NOT NULL AS joined
         FROM users WHERE id = $1`, [req.params.id])).rows[0];
      if (!u) return reply.code(404).send({ error: 'usuário não encontrado' });
      if (u.is_admin || (u.invited_by !== req.user.sub && !req.user.admin)) return reply.code(403).send({ error: 'só quem convidou pode gerar outra senha' });
      if (u.joined && !req.user.admin) return reply.code(403).send({ error: 'essa pessoa já entrou; ela troca a senha no perfil' });
      const password = friendlyPassword();
      await setPassword(req.params.id, password);
      return { id: req.params.id, username: u.username, displayName: u.display, password };
    });
  });
}

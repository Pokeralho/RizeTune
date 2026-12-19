// Request limits for the routes that check or hand out passwords (@fastify/rate-limit, registered in app.ts).
// They sit on top of the per-account lockout in routes/auth.ts: that one stops guessing one account's password,
// these stop one client from trying many accounts (password spraying) or burning CPU on scrypt.
import type { RateLimitOptions } from '@fastify/rate-limit';

export const LIMITS = {
  /** POST /api/auth/login, per client IP. A person typing a password never gets near it. */
  login: { max: 10, timeWindow: '1 minute' },
  /** POST /api/me/password, per client IP: a stolen session must not be able to guess the current password. */
  password: { max: 5, timeWindow: '15 minutes' },
  /** POST /api/invites and POST /api/invites/:id/reset, per client IP, each route counted on its own (both hash a new password). */
  invites: { max: 10, timeWindow: '10 minutes' },
} satisfies Record<string, RateLimitOptions>;

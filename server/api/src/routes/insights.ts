// Rize Recap (on-demand Wrapped), Blends between friends, Smart Radio (local recommendation).
import type { FastifyInstance } from 'fastify';
import { requireUser } from '../auth.ts';
import { pool } from '../db.ts';
import { TRACK_SELECT, trackDto } from './catalog.ts';

const PERIODS: Record<string, string | null> = { week: '7 days', month: '30 days', year: '365 days', all: null };
const TZ_RE = /^[A-Za-z_]+(\/[A-Za-z0-9_+-]+){0,2}$/;

interface Feat { id: number; artist_id: number; bpm: number | null; energy: number | null; genre: string | null }
interface Aff { plays: number; completed: number; skips: number; last: Date | null; liked: boolean }

async function features(): Promise<Map<number, Feat>> {
  const { rows } = await pool.query<Feat>('SELECT id, artist_id, bpm, energy, genre FROM tracks WHERE NOT missing');
  return new Map(rows.map((r) => [r.id, r]));
}

async function affinity(userId: number, days = 365): Promise<Map<number, Aff>> {
  const { rows } = await pool.query<{ track_id: number; plays: number; completed: number; skips: number; last: Date; liked: boolean }>(
    `SELECT coalesce(e.track_id, l.track_id) AS track_id, coalesce(e.plays, 0) AS plays, coalesce(e.completed, 0) AS completed,
            coalesce(e.skips, 0) AS skips, e.last, l.track_id IS NOT NULL AS liked
     FROM (SELECT track_id, count(*)::int AS plays, count(*) FILTER (WHERE completed)::int AS completed,
                  count(*) FILTER (WHERE skipped)::int AS skips, max(started_at) AS last
           FROM play_events WHERE user_id = $1 AND started_at > now() - make_interval(days => $2) GROUP BY track_id) e
     FULL JOIN (SELECT track_id FROM likes WHERE user_id = $1) l ON l.track_id = e.track_id`, [userId, days]);
  return new Map(rows.map((r) => [r.track_id, { plays: r.plays, completed: r.completed, skips: r.skips, last: r.last, liked: r.liked }]));
}

const affScore = (a?: Aff) => (a ? a.completed + 0.3 * (a.plays - a.completed - a.skips) - 0.8 * a.skips + (a.liked ? 3 : 0) : 0);

function acousticDist(a: Feat, b: Feat): number {
  const db = a.bpm && b.bpm ? Math.min(Math.abs(a.bpm - b.bpm), Math.abs(a.bpm - 2 * b.bpm), Math.abs(2 * a.bpm - b.bpm)) / 40 : 0.5;
  const de = a.energy != null && b.energy != null ? Math.abs(a.energy - b.energy) : 0.4;
  return db + de * 1.5 + (a.genre && b.genre && a.genre === b.genre ? 0 : 0.25);
}

/** Greedy nearest-neighbour ordering for smooth BPM/energy transitions, avoiding same artist back-to-back. */
function smoothOrder(ids: number[], f: Map<number, Feat>, first?: number): number[] {
  const left = new Set(ids);
  const out: number[] = [];
  let cur = first ?? ids[0];
  if (cur === undefined) return out;
  left.delete(cur); out.push(cur);
  while (left.size) {
    const c = f.get(cur)!;
    let best = -1, bestD = Infinity;
    for (const id of left) {
      const o = f.get(id)!;
      const d = acousticDist(c, o) + (o.artist_id === c.artist_id ? 0.6 : 0) + Math.random() * 0.15;
      if (d < bestD) { bestD = d; best = id; }
    }
    left.delete(best); out.push(best); cur = best;
  }
  return out;
}

async function tracksByIds(ids: number[]) {
  if (!ids.length) return [];
  const { rows } = await pool.query(`${TRACK_SELECT} WHERE t.id = ANY($1::int[])`, [ids]);
  const m = new Map(rows.map((r) => [r.id as number, trackDto(r)]));
  return ids.map((i) => m.get(i)).filter(Boolean);
}

export async function insightRoutes(app: FastifyInstance) {
  app.addHook('preHandler', requireUser);

  // ------------------------------------------------------------ Rize Recap
  app.get<{ Querystring: { period: string; tz?: string } }>('/api/rewind', {
    schema: { querystring: { type: 'object', properties: { period: { type: 'string', enum: Object.keys(PERIODS), default: 'month' }, tz: { type: 'string', maxLength: 64 } } } },
  }, async (req) => {
    const u = req.user.sub;
    const interval = PERIODS[req.query.period] ?? null;
    const tz = req.query.tz && TZ_RE.test(req.query.tz) ? req.query.tz : 'America/Sao_Paulo';
    const where = `e.user_id = $1 ${interval ? `AND e.started_at > now() - interval '${interval}'` : ''}`;
    const q = (sql: string, extra: unknown[] = []) => pool.query(sql, [u, ...extra]);

    const [tot, artists, tracks, albums, clock, discovered, jam, repeat] = await Promise.all([
      q(`SELECT coalesce(sum(played_ms), 0)::bigint AS ms, count(*)::int AS plays, count(DISTINCT track_id)::int AS tracks,
                count(DISTINCT t.artist_id)::int AS artists, count(*) FILTER (WHERE skipped)::int AS skips
         FROM play_events e JOIN tracks t ON t.id = e.track_id WHERE ${where}`),
      q(`SELECT ar.id, ar.name, sum(e.played_ms)::bigint AS ms, count(*)::int AS plays,
                (array_agg(al.cover_hash) FILTER (WHERE al.cover_hash IS NOT NULL))[1] AS cover_hash
         FROM play_events e JOIN tracks t ON t.id = e.track_id JOIN artists ar ON ar.id = t.artist_id JOIN albums al ON al.id = t.album_id
         WHERE ${where} GROUP BY ar.id ORDER BY ms DESC LIMIT 10`),
      q(`SELECT e.track_id, count(*)::int AS plays, sum(e.played_ms)::bigint AS ms FROM play_events e WHERE ${where}
         GROUP BY e.track_id ORDER BY plays DESC, ms DESC LIMIT 10`),
      q(`SELECT al.id, al.title, al.cover_hash, ar.name AS artist, sum(e.played_ms)::bigint AS ms, count(*)::int AS plays
         FROM play_events e JOIN tracks t ON t.id = e.track_id JOIN albums al ON al.id = t.album_id JOIN artists ar ON ar.id = al.artist_id
         WHERE ${where} GROUP BY al.id, ar.name ORDER BY ms DESC LIMIT 6`),
      q(`SELECT extract(hour FROM e.started_at AT TIME ZONE $2)::int AS h, sum(e.played_ms)::bigint AS ms
         FROM play_events e WHERE ${where} GROUP BY h ORDER BY h`, [tz]),
      q(`SELECT ar.id, ar.name, min(e.started_at) AS first FROM play_events e JOIN tracks t ON t.id = e.track_id JOIN artists ar ON ar.id = t.artist_id
         WHERE e.user_id = $1 GROUP BY ar.id
         HAVING ${interval ? `min(e.started_at) > now() - interval '${interval}'` : 'true'} ORDER BY first DESC LIMIT 12`),
      q(`SELECT coalesce(sum(played_ms), 0)::bigint AS ms, count(DISTINCT jam_id)::int AS sessions FROM play_events e WHERE ${where} AND jam_id IS NOT NULL`),
      q(`SELECT e.track_id, count(*)::int AS plays FROM play_events e WHERE e.user_id = $1 AND e.started_at > now() - interval '14 days'
         GROUP BY e.track_id HAVING count(*) >= 3 ORDER BY plays DESC LIMIT 8`),
    ]);
    const hours = Array.from({ length: 24 }, (_, h) => Number(clock.rows.find((r) => r.h === h)?.ms ?? 0));
    const part = (a: number, b: number) => hours.slice(a, b).reduce((s, x) => s + x, 0);
    const parts = { madrugada: part(0, 6), manha: part(6, 12), tarde: part(12, 18), noite: part(18, 24) };
    const topTracks = await tracksByIds(tracks.rows.map((r) => r.track_id));
    return {
      period: req.query.period,
      minutes: Math.round(Number(tot.rows[0].ms) / 60000), plays: tot.rows[0].plays, uniqueTracks: tot.rows[0].tracks,
      uniqueArtists: tot.rows[0].artists, skips: tot.rows[0].skips,
      topArtists: artists.rows.map((r) => ({ id: r.id, name: r.name, minutes: Math.round(Number(r.ms) / 60000), plays: r.plays, coverHash: r.cover_hash })),
      topTracks: topTracks.map((t, i) => ({ ...t!, plays: tracks.rows[i]?.plays })),
      topAlbums: albums.rows.map((r) => ({ id: r.id, title: r.title, artist: r.artist, coverHash: r.cover_hash, minutes: Math.round(Number(r.ms) / 60000), plays: r.plays })),
      clock: hours.map((ms) => Math.round(ms / 60000)),
      listenerType: (Object.entries(parts).sort((a, b) => b[1] - a[1])[0]?.[1] ?? 0) > 0 ? Object.entries(parts).sort((a, b) => b[1] - a[1])[0]![0] : null,
      discoveredArtists: discovered.rows.map((r) => ({ id: r.id, name: r.name })),
      onRepeat: await tracksByIds(repeat.rows.map((r) => r.track_id)),
      jam: { minutes: Math.round(Number(jam.rows[0].ms) / 60000), sessions: jam.rows[0].sessions },
    };
  });

  // ------------------------------------------------------------ Blend
  app.get<{ Params: { userId: number } }>('/api/blend/:userId', {
    schema: { params: { type: 'object', properties: { userId: { type: 'integer' } } } },
  }, async (req, reply) => {
    const a = req.user.sub, b = req.params.userId;
    const other = await pool.query<{ username: string }>('SELECT username FROM users WHERE id = $1', [b]);
    if (!other.rowCount || a === b) return reply.code(400).send({ error: 'escolha outro usuário' });
    const ok = await pool.query(`SELECT 1 FROM blends WHERE status = 'active' AND LEAST(inviter_id, invitee_id) = LEAST($1::int, $2::int) AND GREATEST(inviter_id, invitee_id) = GREATEST($1::int, $2::int)`, [a, b]);
    if (!ok.rowCount) return reply.code(403).send({ error: 'convide essa pessoa pra um Blend primeiro (Anteiku → Blends)' });
    const [f, affA, affB] = await Promise.all([features(), affinity(a, 180), affinity(b, 180)]);

    const artistVec = (aff: Map<number, Aff>) => {
      const v = new Map<number, number>();
      for (const [tid, x] of aff) { const t = f.get(tid); if (t) v.set(t.artist_id, (v.get(t.artist_id) ?? 0) + Math.max(0, affScore(x))); }
      return v;
    };
    const va = artistVec(affA), vb = artistVec(affB);
    let dot = 0, na = 0, nb = 0;
    for (const [k, x] of va) { na += x * x; dot += x * (vb.get(k) ?? 0); }
    for (const x of vb.values()) nb += x * x;
    const cosine = na && nb ? dot / Math.sqrt(na * nb) : 0;
    const compatibility = Math.round(Math.min(99, 30 + 70 * Math.sqrt(cosine)));

    const sa = (id: number) => affScore(affA.get(id)), sb = (id: number) => affScore(affB.get(id));
    const shared = [...f.keys()].filter((id) => sa(id) > 0 && sb(id) > 0).sort((x, y) => sa(y) + sb(y) - sa(x) - sb(x)).slice(0, 12);
    const discover = (from: (id: number) => number, toAff: Map<number, Aff>, toVec: Map<number, number>) =>
      [...f.keys()].filter((id) => from(id) > 0.5 && !toAff.has(id)).sort((x, y) =>
        (from(y) + (toVec.get(f.get(y)!.artist_id) ?? 0) * 0.2) - (from(x) + (toVec.get(f.get(x)!.artist_id) ?? 0) * 0.2)).slice(0, 9);
    const fromA = discover(sa, affB, vb), fromB = discover(sb, affA, va);
    const picked = [...new Set([...shared, ...fromA.flatMap((x, i) => [x, fromB[i]]).filter((x): x is number => x !== undefined), ...fromB])].slice(0, 30);
    const ordered = smoothOrder(picked, f);
    const names = await pool.query<{ id: number; name: string }>('SELECT id, name FROM artists WHERE id = ANY($1::int[])',
      [[...va.keys()].filter((k) => vb.has(k))]);
    return {
      with: { id: b, username: other.rows[0]!.username }, compatibility,
      sharedArtists: names.rows.map((r) => r.name).slice(0, 10),
      tracks: (await tracksByIds(ordered)).map((t) => ({ ...t!, from: shared.includes(t!.id) ? 'ambos' : fromA.includes(t!.id) ? 'você' : other.rows[0]!.username })),
      enoughData: affA.size >= 3 && affB.size >= 3,
    };
  });

  // ------------------------------------------------------------ Smart Radio / Smart Shuffle
  app.get<{ Querystring: { seed?: number; limit: number; exclude?: string } }>('/api/radio', {
    schema: { querystring: { type: 'object', properties: { seed: { type: 'integer' }, limit: { type: 'integer', minimum: 1, maximum: 200, default: 50 }, exclude: { type: 'string', maxLength: 4000 } } } },
  }, async (req) => {
    const [f, aff] = await Promise.all([features(), affinity(req.user.sub)]);
    let seed = req.query.seed && f.has(req.query.seed) ? req.query.seed : undefined;
    if (!seed) seed = [...aff.entries()].filter(([id]) => f.has(id)).sort((a, b) => +(b[1].last ?? 0) - +(a[1].last ?? 0))[0]?.[0] ?? [...f.keys()][Math.floor(Math.random() * f.size)];
    if (!seed) return [];
    const exclude = new Set((req.query.exclude ?? '').split(',').map(Number).filter(Boolean));
    const co = await pool.query<{ track_id: number; n: number }>(
      `SELECT b.track_id, count(*)::int AS n FROM playlist_tracks a JOIN playlist_tracks b ON b.playlist_id = a.playlist_id AND b.track_id <> a.track_id
       WHERE a.track_id = $1 GROUP BY b.track_id`, [seed]);
    const coMap = new Map(co.rows.map((r) => [r.track_id, r.n]));
    const s = f.get(seed)!;
    const now = Date.now();
    const scored = [...f.values()].filter((t) => t.id !== seed && !exclude.has(t.id)).map((t) => {
      const a = aff.get(t.id);
      const recency = a?.last ? Math.max(0, 1 - (now - +a.last) / (3 * 86400_000)) : 0; // played in the last 3 days → penalty
      const score = -acousticDist(s, t) * 1.2 + Math.tanh(affScore(a) / 4) * 1.0 + Math.min(3, coMap.get(t.id) ?? 0) * 0.35
        + (t.artist_id === s.artist_id ? 0.2 : 0) - recency * 0.9 - (a && a.skips > a.completed ? 0.6 : 0) + Math.random() * 0.35;
      return { id: t.id, score };
    }).sort((x, y) => y.score - x.score).slice(0, req.query.limit);
    return tracksByIds(smoothOrder([seed, ...scored.map((x) => x.id)], f, seed));
  });

  // Smart Shuffle of an explicit context (playlist/album/library): affinity-weighted, recency-aware, smooth transitions
  app.post<{ Body: { trackIds: number[] } }>('/api/smart-shuffle', {
    schema: { body: { type: 'object', required: ['trackIds'], properties: { trackIds: { type: 'array', items: { type: 'integer' }, maxItems: 5000 } } } },
  }, async (req) => {
    const [f, aff] = await Promise.all([features(), affinity(req.user.sub)]);
    const ids = req.body.trackIds.filter((i) => f.has(i));
    const now = Date.now();
    const weight = (id: number) => {
      const a = aff.get(id);
      const recency = a?.last ? Math.max(0, 1 - (now - +a.last) / (2 * 86400_000)) : 0;
      return Math.exp(Math.tanh(affScore(a) / 4) - recency) * Math.random();
    };
    const ranked = ids.map((id) => ({ id, w: weight(id) })).sort((a, b) => b.w - a.w).map((x) => x.id);
    // keep the affinity ranking in blocks of 8 but smooth transitions inside each block
    const out: number[] = [];
    for (let i = 0; i < ranked.length; i += 8) out.push(...smoothOrder(ranked.slice(i, i + 8), f, out.length ? undefined : ranked[0]));
    return { order: out };
  });
}

// ============================================================================ Blends v2: by invitation
// One asks, the other accepts; the pair then gets a living mix that reshuffles every day, a compatibility breakdown,
// "ponto de encontro" (songs you both love), discoveries each way, a bridge song, a vibe, and a one-tap save as playlist.

interface BlendRow { id: number; inviter_id: number; invitee_id: number; status: string; created_at: Date; accepted_at: Date | null }
const userCard = async (id: number) => {
  const r = (await pool.query('SELECT id, username, COALESCE(display_name, username) AS display, avatar_hash FROM users WHERE id = $1', [id])).rows[0];
  return r ? { id: r.id, username: r.username, displayName: r.display, avatarHash: r.avatar_hash } : null;
};
/** Small seeded PRNG so the daily mix is stable within a day and different the next. */
function rng(seed: string) {
  let h = 2166136261; for (const c of seed) { h ^= c.charCodeAt(0); h = Math.imul(h, 16777619); }
  return () => { h ^= h << 13; h ^= h >>> 17; h ^= h << 5; return ((h >>> 0) % 1_000_000) / 1_000_000; };
}
/** Pick n from a ranked list, biased to the top but varied by the day's seed. */
function sampleRanked<T>(ranked: T[], n: number, r: () => number): T[] {
  const pool_ = ranked.slice(0, Math.max(n * 3, n)); const out: T[] = [];
  while (out.length < n && pool_.length) { const i = Math.floor((r() ** 1.8) * pool_.length); out.push(pool_.splice(i, 1)[0]!); }
  return out;
}
function vibeOf(ids: number[], f: Map<number, Feat>) {
  const fs = ids.map((i) => f.get(i)).filter(Boolean) as Feat[];
  const en = fs.filter((x) => x.energy != null).map((x) => x.energy!), bp = fs.filter((x) => x.bpm).map((x) => x.bpm!);
  const e = en.length ? en.reduce((a, b) => a + b, 0) / en.length : null, b = bp.length ? bp.reduce((a, c) => a + c, 0) / bp.length : null;
  if (e != null && e > 0.72) return { label: 'Alta voltagem', detail: 'vocês dois gostam de som no talo' };
  if (e != null && e < 0.38) return { label: 'Meia-luz', detail: 'clima calmo, de fone e madrugada' };
  if (b != null && b >= 92 && b <= 118) return { label: 'Groove', detail: 'balanço no meio do caminho, bom pra andar' };
  if (b != null && b > 135) return { label: 'Acelerado', detail: 'BPM alto nos dois lados' };
  return { label: 'Misturado', detail: 'cada um puxa pra um lado, e a mistura fica boa' };
}

export async function blendRoutes(app: FastifyInstance) {
  const { insertMessage, directWith } = await import('./chat.ts');
  const { publish } = await import('../bus.ts');
  app.register(async (r) => {
    r.addHook('preHandler', requireUser);
    const get = async (id: number, me: number) => {
      const b = (await pool.query<BlendRow>('SELECT * FROM blends WHERE id = $1', [id])).rows[0];
      return b && (b.inviter_id === me || b.invitee_id === me) ? b : null;
    };
    const notify = async (b: BlendRow, from: number, text: string | null) => {
      const other = b.inviter_id === from ? b.invitee_id : b.inviter_id;
      if (text) { const conv = await directWith(from, other); await insertMessage(conv, from, { kind: 'text', body: text }); }
      for (const u of [b.inviter_id, b.invitee_id]) await publish({ type: 'blend.updated', userId: u, blendId: b.id });
    };

    r.get('/api/blends', async (req) => {
      const me = req.user.sub;
      const { rows } = await pool.query<BlendRow>(`SELECT * FROM blends WHERE (inviter_id = $1 OR invitee_id = $1) AND status <> 'declined' ORDER BY coalesce(accepted_at, created_at) DESC`, [me]);
      return Promise.all(rows.map(async (b) => ({ id: b.id, status: b.status, incoming: b.status === 'pending' && b.invitee_id === me,
        with: await userCard(b.inviter_id === me ? b.invitee_id : b.inviter_id), createdAt: b.created_at, acceptedAt: b.accepted_at })));
    });

    r.post<{ Body: { userId: number } }>('/api/blends', { schema: { body: { type: 'object', required: ['userId'], properties: { userId: { type: 'integer' } } } } }, async (req, reply) => {
      const me = req.user.sub, other = req.body.userId;
      if (other === me || !(await userCard(other))) return reply.code(400).send({ error: 'escolha outra pessoa' });
      const ex = (await pool.query<BlendRow>('SELECT * FROM blends WHERE LEAST(inviter_id, invitee_id) = LEAST($1::int, $2::int) AND GREATEST(inviter_id, invitee_id) = GREATEST($1::int, $2::int)', [me, other])).rows[0];
      if (ex?.status === 'active') return { id: ex.id, status: 'active' };
      if (ex?.status === 'pending' && ex.invitee_id === me) {   // they already asked me: asking back = accepting
        const b = (await pool.query<BlendRow>(`UPDATE blends SET status = 'active', accepted_at = now() WHERE id = $1 RETURNING *`, [ex.id])).rows[0]!;
        await notify(b, me, 'Blend aceito. Nossa mistura já está em Anteiku → Blends.');
        return { id: b.id, status: 'active' };
      }
      if (ex?.status === 'pending') return { id: ex.id, status: 'pending' };
      const b = ex
        ? (await pool.query<BlendRow>(`UPDATE blends SET inviter_id = $2, invitee_id = $3, status = 'pending', created_at = now(), accepted_at = NULL WHERE id = $1 RETURNING *`, [ex.id, me, other])).rows[0]!
        : (await pool.query<BlendRow>('INSERT INTO blends(inviter_id, invitee_id) VALUES ($1, $2) RETURNING *', [me, other])).rows[0]!;
      await notify(b, me, 'Bora fazer um Blend? Junta o meu gosto com o seu numa mistura que muda todo dia. Aceita em Anteiku → Blends.');
      return reply.code(201).send({ id: b.id, status: 'pending' });
    });

    r.post<{ Params: { id: number } }>('/api/blends/:id/accept', { schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } } }, async (req, reply) => {
      const b = await get(req.params.id, req.user.sub);
      if (!b || b.invitee_id !== req.user.sub || b.status !== 'pending') return reply.code(404).send({ error: 'convite não encontrado' });
      const nb = (await pool.query<BlendRow>(`UPDATE blends SET status = 'active', accepted_at = now() WHERE id = $1 RETURNING *`, [b.id])).rows[0]!;
      await notify(nb, req.user.sub, 'Blend aceito. Nossa mistura já está em Anteiku → Blends.');
      return { id: b.id, status: 'active' };
    });
    r.post<{ Params: { id: number } }>('/api/blends/:id/decline', { schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } } }, async (req, reply) => {
      const b = await get(req.params.id, req.user.sub);
      if (!b || b.invitee_id !== req.user.sub || b.status !== 'pending') return reply.code(404).send({ error: 'convite não encontrado' });
      await pool.query(`UPDATE blends SET status = 'declined' WHERE id = $1`, [b.id]);
      await notify(b, req.user.sub, null);
      return { ok: true };
    });
    r.delete<{ Params: { id: number } }>('/api/blends/:id', { schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } } }, async (req, reply) => {
      const b = await get(req.params.id, req.user.sub);
      if (!b) return reply.code(404).send({ error: 'blend não encontrado' });
      await pool.query('DELETE FROM blends WHERE id = $1', [b.id]);
      await notify(b, req.user.sub, null);
      return { ok: true };
    });

    const detail = async (b: BlendRow, me: number) => {
      const other = b.inviter_id === me ? b.invitee_id : b.inviter_id;
      const [f, affA, affB, meCard, otherCard] = await Promise.all([features(), affinity(me, 180), affinity(other, 180), userCard(me), userCard(other)]);
      const sa = (id: number) => affScore(affA.get(id)), sb = (id: number) => affScore(affB.get(id));
      const vec = (aff: Map<number, Aff>, key: (t: Feat) => number | string | null) => {
        const v = new Map<number | string, number>();
        for (const [tid, x] of aff) { const t = f.get(tid); const k = t && key(t); if (k != null && k !== '') v.set(k, (v.get(k) ?? 0) + Math.max(0, affScore(x))); }
        return v;
      };
      const cos = (a: Map<number | string, number>, c: Map<number | string, number>) => {
        let dot = 0, na = 0, nb = 0;
        for (const [k, x] of a) { na += x * x; dot += x * (c.get(k) ?? 0); }
        for (const x of c.values()) nb += x * x;
        return na && nb ? dot / Math.sqrt(na * nb) : 0;
      };
      const va = vec(affA, (t) => t.artist_id), vb = vec(affB, (t) => t.artist_id);
      const ga = vec(affA, (t) => t.genre), gb = vec(affB, (t) => t.genre);
      const mean = (aff: Map<number, Aff>, k: 'energy' | 'bpm') => { let s = 0, w = 0; for (const [tid, x] of aff) { const v = f.get(tid)?.[k]; const wt = Math.max(0, affScore(x)); if (v != null && wt) { s += v * wt; w += wt; } } return w ? s / w : null; };
      const [ea, eb, ba, bb] = [mean(affA, 'energy'), mean(affB, 'energy'), mean(affA, 'bpm'), mean(affB, 'bpm')];
      const artistSim = cos(va, vb), genreSim = cos(ga, gb);
      const energySim = ea != null && eb != null ? 1 - Math.min(1, Math.abs(ea - eb) * 2) : 0.5;
      const tempoSim = ba && bb ? 1 - Math.min(1, Math.abs(ba - bb) / 50) : 0.5;
      const compatibility = Math.round(Math.min(99, 25 + 74 * (0.5 * Math.sqrt(artistSim) + 0.2 * genreSim + 0.15 * energySim + 0.15 * tempoSim)));
      const day = new Date().toISOString().slice(0, 10);
      const rand = rng(`${b.id}:${day}`);
      const shared = [...f.keys()].filter((id) => sa(id) > 0 && sb(id) > 0).sort((x, y) => sb(y) + sa(y) - sa(x) - sb(x));
      const discover = (from: (id: number) => number, toAff: Map<number, Aff>, toVec: Map<number | string, number>) =>
        [...f.keys()].filter((id) => from(id) > 0.5 && !toAff.has(id)).sort((x, y) =>
          (from(y) + (toVec.get(f.get(y)!.artist_id) ?? 0) * 0.2) - (from(x) + (toVec.get(f.get(x)!.artist_id) ?? 0) * 0.2));
      const forThemAll = discover(sa, affB, vb), forYouAll = discover(sb, affA, va);
      const meet = sampleRanked(shared, 10, rand), forYou = sampleRanked(forYouAll, 10, rand), forThem = sampleRanked(forThemAll, 10, rand);
      const mixIds = [...new Set([...meet.slice(0, 8), ...forYou.flatMap((x, i) => [x, forThem[i]]).filter((x): x is number => x !== undefined)])].slice(0, 30);
      const mix = smoothOrder(mixIds, f);
      // bridge: the song closest to both people's average sound, among things at least one of them loves
      const centroid = (aff: Map<number, Aff>) => ({ e: mean(aff, 'energy'), b: mean(aff, 'bpm') });
      const ca = centroid(affA), cb = centroid(affB);
      const target = { energy: ca.e != null && cb.e != null ? (ca.e + cb.e) / 2 : null, bpm: ca.b && cb.b ? (ca.b + cb.b) / 2 : null };
      const bridgeId = [...new Set([...shared.slice(0, 40), ...forYouAll.slice(0, 20), ...forThemAll.slice(0, 20)])]
        .map((id) => ({ id, d: acousticDist(f.get(id)!, { id: 0, artist_id: -1, genre: null, energy: target.energy, bpm: target.bpm }) - (sa(id) > 0 && sb(id) > 0 ? 0.3 : 0) }))
        .sort((x, y) => x.d - y.d)[0]?.id;
      const top = async (v: Map<number | string, number>) => { const k = [...v.entries()].sort((x, y) => y[1] - x[1])[0]?.[0]; return k == null ? null : (await pool.query('SELECT name FROM artists WHERE id = $1', [k])).rows[0]?.name ?? null; };
      const sharedArtistIds = [...va.keys()].filter((k) => vb.has(k)).sort((x, y) => (va.get(y)! + vb.get(y)!) - (va.get(x)! + vb.get(x)!)).slice(0, 12);
      const names = sharedArtistIds.length ? (await pool.query<{ id: number; name: string }>('SELECT id, name FROM artists WHERE id = ANY($1::int[])', [sharedArtistIds])).rows : [];
      const nameOf = new Map(names.map((n) => [n.id, n.name]));
      const tag = (id: number) => (shared.includes(id) ? 'ambos' : forThemAll.includes(id) ? meCard!.displayName : otherCard!.displayName);
      const withFrom = async (ids: number[]) => (await tracksByIds(ids)).map((t) => ({ ...t!, from: tag(t!.id) }));
      return {
        id: b.id, status: b.status, since: b.accepted_at, me: meCard, with: otherCard, compatibility,
        breakdown: { artists: Math.round(100 * Math.sqrt(artistSim)), genres: Math.round(100 * genreSim), energy: Math.round(100 * energySim), tempo: Math.round(100 * tempoSim) },
        vibe: vibeOf(mix, f),
        topArtists: { me: await top(va), them: await top(vb) },
        sharedArtists: sharedArtistIds.map((k) => nameOf.get(k as number)).filter(Boolean),
        bridge: bridgeId ? (await withFrom([bridgeId]))[0] : null,
        meetingPoint: await withFrom(meet), forYou: await withFrom(forYou), forThem: await withFrom(forThem), mix: await withFrom(mix),
        refreshedFor: day, enoughData: affA.size >= 3 && affB.size >= 3,
      };
    };

    r.get<{ Params: { id: number } }>('/api/blends/:id', { schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } } }, async (req, reply) => {
      const b = await get(req.params.id, req.user.sub);
      if (!b || b.status !== 'active') return reply.code(404).send({ error: 'blend não encontrado' });
      return detail(b, req.user.sub);
    });

    r.post<{ Params: { id: number } }>('/api/blends/:id/save', { schema: { params: { type: 'object', properties: { id: { type: 'integer' } } } } }, async (req, reply) => {
      const b = await get(req.params.id, req.user.sub);
      if (!b || b.status !== 'active') return reply.code(404).send({ error: 'blend não encontrado' });
      const d = await detail(b, req.user.sub);
      const name = `Blend · ${d.me!.displayName} + ${d.with!.displayName}`.slice(0, 80);
      const { rows } = await pool.query<{ id: number }>('INSERT INTO playlists(owner_id, name, description) VALUES ($1, $2, $3) RETURNING id',
        [req.user.sub, name, `${d.compatibility}% de compatibilidade · ${d.vibe.label} · mistura de ${d.refreshedFor}`]);
      const pid = rows[0]!.id;
      await pool.query(`INSERT INTO playlist_tracks(playlist_id, track_id, position, added_by) SELECT $1, tid, ord, $2 FROM unnest($3::int[]) WITH ORDINALITY AS x(tid, ord)`,
        [pid, req.user.sub, d.mix.map((t) => t.id)]);
      await publish({ type: 'playlist.updated', userId: req.user.sub, playlistId: pid });
      return reply.code(201).send({ playlistId: pid, name });
    });
  });
}

// API regression tests against an in-memory Postgres (PGlite): no Docker, no Redis, no network.
//   cd server/api && npm test
import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash, createHmac } from 'node:crypto';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { PGlite } from '@electric-sql/pglite';
import { pg_trgm } from '@electric-sql/pglite/contrib/pg_trgm';
import { PGLiteSocketServer } from '@electric-sql/pglite-socket';
import type { FastifyInstance } from 'fastify';

const dir = mkdtempSync(join(tmpdir(), 'rizetune-test-'));
const SECRET = 'test-secret-'.padEnd(48, 'x');
const port = 20000 + Math.floor(Math.random() * 20000);
Object.assign(process.env, {
  DATABASE_URL: `postgres://postgres@127.0.0.1:${port}/postgres`, PG_POOL_MAX: '1', LOG_LEVEL: 'silent',
  ASSETS_DIR: join(dir, 'assets'), LIBRARY_DIR: join(dir, 'library'), JWT_SECRET: SECRET, INGEST_ENABLED: 'true',
});
delete process.env.REDIS_URL;
delete process.env.WEB_DIR;

let db: PGlite, server: PGLiteSocketServer, app: FastifyInstance;
let pool: import('pg').Pool;
const ids: Record<string, number> = {};
const tokens: Record<string, string> = {};
const auth = (who: string) => ({ authorization: `Bearer ${tokens[who]}` });

before(async () => {
  db = await PGlite.create({ extensions: { pg_trgm } });
  server = new PGLiteSocketServer({ db, port, host: '127.0.0.1' });
  await server.start();
  const dbm = await import('../src/db.ts');
  pool = dbm.pool;
  await dbm.migrate(() => {});
  const { createUser } = await import('../src/auth.ts');
  app = await (await import('../src/app.ts')).buildApp();
  await app.ready();
  for (const u of ['alice', 'bob', 'carol']) {
    ids[u] = await createUser(u, 'password123');
    tokens[u] = app.jwt.sign({ sub: ids[u]!, username: u, admin: false });
  }
});

after(async () => {
  await app?.close();
  await pool?.end().catch(() => {});
  await server?.stop();
  await db?.close();
  rmSync(dir, { recursive: true, force: true });
});

async function newTrack(title: string): Promise<number> {
  const { createRemoteTrack } = await import('../src/remote.ts');
  return createRemoteTrack({ deezerId: 0, title, artist: 'A', albumArtist: 'A', album: 'Al', durationMs: 1000, isrc: null, trackNo: null,
    discNo: null, year: null, genre: null, coverUrl: null, coverThumb: null, explicit: false }, undefined, ids.alice!);
}

test('ids beyond int4 and unknown time zones are 400, not 500', async () => {
  const r1 = await app.inject({ url: '/api/tracks/99999999999', headers: auth('alice') });
  assert.equal(r1.statusCode, 400);
  const played = await app.inject({ method: 'POST', url: '/api/play-events', headers: auth('alice'), payload: { events: [
    { clientEventId: 'e1', trackId: await newTrack('Played'), startedAt: new Date().toISOString(), playedMs: 5000 }] } });
  assert.deepEqual(played.json(), { accepted: 1 });
  const r2 = await app.inject({ url: '/api/rewind?period=week&tz=Nowhere/Atlantis', headers: auth('alice') });
  assert.equal(r2.statusCode, 400);
  assert.equal((await app.inject({ url: '/api/rewind?period=week&tz=Europe/Lisbon', headers: auth('alice') })).statusCode, 200);
});

test('liking a track that does not exist is 404 and leaks no SQL', async () => {
  const r = await app.inject({ method: 'PUT', url: '/api/likes/424242', headers: auth('alice') });
  assert.equal(r.statusCode, 404);
  assert.doesNotMatch(r.body, /violates|constraint|likes_/i);
});

test('only the creator / an editor of the playlist can sync or retry an import', async () => {
  const pl = await pool.query<{ id: number }>(`INSERT INTO playlists(owner_id, name) VALUES ($1, 'mine') RETURNING id`, [ids.alice]);
  const imp = await pool.query<{ id: number }>(
    `INSERT INTO playlist_imports(user_id, playlist_id, source, url) VALUES ($1, $2, 'youtube', 'https://www.youtube.com/playlist?list=PLx') RETURNING id`,
    [ids.alice, pl.rows[0]!.id]);
  const id = imp.rows[0]!.id;
  const sync = await app.inject({ method: 'POST', url: `/api/imports/${id}/sync`, headers: auth('bob'),
    payload: { items: [{ title: 'Injected', artist: 'Mallory' }] } });
  assert.equal(sync.statusCode, 403);
  assert.equal(sync.json().error, 'forbidden');
  const retryBob = await app.inject({ method: 'POST', url: `/api/imports/${id}/retry`, headers: auth('bob') });
  assert.equal(retryBob.statusCode, 403);
  const retryAlice = await app.inject({ method: 'POST', url: `/api/imports/${id}/retry`, headers: auth('alice') });
  assert.equal(retryAlice.statusCode, 200);
  assert.deepEqual(retryAlice.json(), { requeued: 0 });
});

test('read receipts only from conversation members', async () => {
  const { directWith } = await import('../src/routes/chat.ts');
  const conv = await directWith(ids.alice!, ids.carol!);
  const outsider = await app.inject({ method: 'POST', url: `/api/chat/conversations/${conv}/read`, headers: auth('bob'), payload: { lastId: 1 } });
  assert.equal(outsider.statusCode, 403);
  const member = await app.inject({ method: 'POST', url: `/api/chat/conversations/${conv}/read`, headers: auth('carol'), payload: { lastId: 1 } });
  assert.equal(member.statusCode, 200);
});

test('chat media: a reversed Range is 416, not a 500 from createReadStream', async () => {
  const body = Buffer.from('fake image bytes, long enough for ranges');
  const file = createHash('sha1').update(body).digest('hex') + '.webp';
  mkdirSync(join(dir, 'assets', 'chat'), { recursive: true });
  writeFileSync(join(dir, 'assets', 'chat', file), body);
  const exp = Math.floor(Date.now() / 1000) + 600;
  const sig = createHmac('sha256', SECRET).update(`chat:${file}:${ids.alice}:${exp}`).digest('base64url');
  const url = `/api/chat/media/${file}?u=${ids.alice}&exp=${exp}&sig=${sig}`;
  assert.equal((await app.inject({ url, headers: { range: 'bytes=9-2' } })).statusCode, 416);
  const ok = await app.inject({ url, headers: { range: 'bytes=0-3' } });
  assert.equal(ok.statusCode, 206);
  assert.equal(ok.body, 'fake');
});

test('moving a playlist entry before an entry of another playlist is refused', async () => {
  const tid = await newTrack('T');
  const mk = async () => (await app.inject({ method: 'POST', url: '/api/playlists', headers: auth('alice'), payload: { name: 'p', trackIds: [tid] } })).json().id as number;
  const [p1, p2] = [await mk(), await mk()];
  const entry = async (p: number) => (await app.inject({ url: `/api/playlists/${p}`, headers: auth('alice') })).json().tracks[0].entryId as number;
  const r = await app.inject({ method: 'POST', url: `/api/playlists/${p1}/move`, headers: auth('alice'),
    payload: { entryId: await entry(p1), beforeEntryId: await entry(p2) } });
  assert.equal(r.statusCode, 400);
});

test('a missing yt-dlp binary fails the fetch instead of crashing the process', async () => {
  const { fetchAudio } = await import('../src/remote.ts');
  const path = process.env.PATH, Path = process.env.Path;
  process.env.PATH = ''; process.env.Path = '';
  try {
    const s = fetchAudio('https://www.youtube.com/watch?v=aaaaaaaaaaa');
    assert.equal(await s.finished, false);
    assert.match(s.error ?? '', /yt-dlp/);
  } finally {
    process.env.PATH = path; if (Path !== undefined) process.env.Path = Path;
  }
});

test('login is rate limited per client IP (password spraying across accounts)', async () => {
  const login = (ip: string, i: number) => app.inject({ method: 'POST', url: '/api/auth/login', remoteAddress: ip,
    payload: { username: `nobody${i}`, password: 'guess' } });
  for (let i = 0; i < 10; i++) assert.equal((await login('10.0.0.9', i)).statusCode, 401);
  const blocked = await login('10.0.0.9', 99);
  assert.equal(blocked.statusCode, 429);
  assert.ok(Number(blocked.headers['retry-after']) > 0);
  assert.match(blocked.json().error, /too many attempts/);
  assert.equal((await login('10.0.0.10', 0)).statusCode, 401); // another client is not affected
});

test('password change and invites are rate limited too', async () => {
  const change = () => app.inject({ method: 'POST', url: '/api/me/password', remoteAddress: '10.0.1.1', headers: auth('carol'),
    payload: { current: 'wrong-guess', next: 'whatever-123' } });
  for (let i = 0; i < 5; i++) assert.equal((await change()).statusCode, 403);
  assert.equal((await change()).statusCode, 429);

  const reset = () => app.inject({ method: 'POST', url: '/api/invites/987654/reset', remoteAddress: '10.0.1.2', headers: auth('bob') });
  for (let i = 0; i < 10; i++) assert.equal((await reset()).statusCode, 404);
  assert.equal((await reset()).statusCode, 429);
  const create = (i: number) => app.inject({ method: 'POST', url: '/api/invites', remoteAddress: '10.0.1.3', headers: auth('bob'), payload: { name: `Friend ${i}` } });
  for (let i = 0; i < 10; i++) assert.equal((await create(i)).statusCode, 201);
  assert.equal((await create(10)).statusCode, 429);
});

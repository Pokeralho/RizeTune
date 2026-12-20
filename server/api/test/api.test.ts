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

async function localTrack(path: string): Promise<number> {
  const ar = await pool.query<{ id: number }>(`INSERT INTO artists(name) VALUES ('Local') ON CONFLICT (name) DO UPDATE SET name = EXCLUDED.name RETURNING id`);
  const al = await pool.query<{ id: number }>(`INSERT INTO albums(artist_id, title) VALUES ($1, 'Local') ON CONFLICT (artist_id, title) DO UPDATE SET title = EXCLUDED.title RETURNING id`, [ar.rows[0]!.id]);
  const t = await pool.query<{ id: number }>(`INSERT INTO tracks(album_id, artist_id, title, path, size_bytes, mtime_ms, search_text) VALUES ($1, $2, $3, $3, 1, 1, $3) RETURNING id`,
    [al.rows[0]!.id, ar.rows[0]!.id, path]);
  return t.rows[0]!.id;
}

test('ingest gate: a percent-encoded path cannot slip past INGEST_ENABLED=false', async () => {
  const { config } = await import('../src/config.ts');
  config.ingestEnabled = false;
  try {
    for (const [method, url] of [['POST', '/api/%69ngest'], ['POST', '/api/re%6dote'], ['GET', '/api/discover/youtub%65?q=x'],
      ['GET', '/api/youtube/p%6caylist?list=PLxxxxxxxxxx'], ['POST', '/api/radio/simil%61r'], ['POST', '/api/tracks/1/m%61terialize']] as const) {
      const r = await app.inject({ method, url, headers: auth('alice'), payload: method === 'POST' ? { query: 'x', trackId: 1 } : undefined });
      assert.equal(r.statusCode, 403, url);
      assert.equal(r.json().code, 'INGEST_DISABLED');
    }
  } finally { config.ingestEnabled = true; }
});

test('ingest: only known fields are queued, and imported item URLs off the allowlist are dropped', async () => {
  const r = await app.inject({ method: 'POST', url: '/api/ingest', headers: auth('alice'),
    payload: { query: 'some song', trackId: 1, item: { title: 'x', artist: 'y', url: 'http://169.254.169.254/latest/meta-data' } } });
  assert.equal(r.statusCode, 202);
  const { rows } = await pool.query('SELECT payload FROM ingest_jobs WHERE id = $1', [r.json().jobId]);
  assert.deepEqual(rows[0].payload, { query: 'some song' });
  const bad = await app.inject({ method: 'POST', url: '/api/ingest', headers: auth('alice'), payload: { url: 'https://evil.example/youtube.com/' } });
  assert.equal(bad.statusCode, 400);
  const { allowedSource } = await import('../src/worker/ingest.ts');
  assert.equal(allowedSource('http://169.254.169.254/'), undefined);
  assert.equal(allowedSource('https://youtube.com.evil.example/'), undefined);
  assert.equal(allowedSource('https://www.youtube.com/watch?v=aaaaaaaaaaa'), 'https://www.youtube.com/watch?v=aaaaaaaaaaa');
});

test('login: guesses from many IPs lock the account, but not for devices that signed in before', async () => {
  const { createUser } = await import('../src/auth.ts');
  await createUser('dave', 'password123');
  const login = (ip: string, password: string) => app.inject({ method: 'POST', url: '/api/auth/login', remoteAddress: ip, payload: { username: 'dave', password } });
  assert.equal((await login('10.0.0.200', 'password123')).statusCode, 200); // the owner's phone, before the attack
  for (let i = 1; i <= 10; i++) assert.equal((await login(`10.0.0.${i}`, 'wrong')).statusCode, 401);
  assert.equal((await login('10.0.0.1', 'password123')).statusCode, 429);   // an attacking IP: refused even with the right password
  assert.equal((await login('10.0.0.99', 'password123')).statusCode, 429);  // a fresh IP gets no free guess while the account is locked
  assert.equal((await login('10.0.0.200', 'password123')).statusCode, 200); // the owner's known device still gets in
  for (let i = 0; i < 5; i++) await login('10.0.1.1', 'wrong');
  assert.equal((await login('10.0.1.1', 'password123')).statusCode, 429);   // per-IP lock still applies
});

test('password change and invite reset revoke older tokens; inviters cannot reset after the first login', async () => {
  const { createUser } = await import('../src/auth.ts');
  await createUser('frank', 'password123');
  const login = async (username: string, password: string) =>
    (await app.inject({ method: 'POST', url: '/api/auth/login', remoteAddress: '10.9.9.9', payload: { username, password } })).json().token as string;
  const me = (t: string) => app.inject({ url: '/api/me', headers: { authorization: `Bearer ${t}` } });
  const t1 = await login('frank', 'password123');
  assert.equal((await me(t1)).statusCode, 200);
  const ch = await app.inject({ method: 'POST', url: '/api/me/password', headers: { authorization: `Bearer ${t1}` }, payload: { current: 'password123', next: 'password456' } });
  assert.equal(ch.statusCode, 200);
  assert.equal((await me(t1)).statusCode, 401);
  assert.equal((await me(ch.json().token)).statusCode, 200);

  const inv = (await app.inject({ method: 'POST', url: '/api/invites', headers: auth('alice'), payload: { name: 'Gina' } })).json();
  assert.equal((await app.inject({ method: 'POST', url: `/api/invites/${inv.id}/reset`, headers: auth('alice') })).statusCode, 200);
  const reset = (await app.inject({ method: 'POST', url: `/api/invites/${inv.id}/reset`, headers: auth('alice') })).json();
  const tg = await login(inv.username, reset.password);
  assert.equal((await me(tg)).statusCode, 200);
  assert.equal((await app.inject({ method: 'POST', url: `/api/invites/${inv.id}/reset`, headers: auth('alice') })).statusCode, 403);
  const adminId = await createUser('root', 'password123', true);
  const admin = { authorization: `Bearer ${app.jwt.sign({ sub: adminId, username: 'root', admin: true })}` };
  assert.equal((await app.inject({ method: 'POST', url: `/api/invites/${inv.id}/reset`, headers: admin })).statusCode, 200);
  assert.equal((await me(tg)).statusCode, 401);
});

test('scan: rows added while the walk runs are not flagged missing', async () => {
  const { scanLibrary } = await import('../src/scanner.ts');
  const gone = await localTrack('gone/old.flac');
  let fresh = 0;
  const orig = pool.query.bind(pool) as (...a: unknown[]) => Promise<unknown>;
  (pool as any).query = async (...a: unknown[]) => {
    const r = await orig(...a);
    if (!fresh && typeof a[0] === 'string' && a[0].startsWith('SELECT id, path, size_bytes, mtime_ms FROM tracks')) {
      (pool as any).query = orig;
      fresh = await localTrack('fresh/uploaded-mid-scan.flac'); // e.g. an upload landing right after the snapshot
    }
    return r;
  };
  try { await scanLibrary(() => {}); } finally { (pool as any).query = orig; }
  assert.ok(fresh);
  const { rows } = await pool.query<{ id: number; missing: boolean }>('SELECT id, missing FROM tracks WHERE id = ANY($1::int[])', [[gone, fresh]]);
  const missing = new Map(rows.map((r) => [r.id, r.missing]));
  assert.equal(missing.get(gone), true);
  assert.equal(missing.get(fresh), false);
});

test('streamed track: suffix and reversed ranges on a finished download', async () => {
  const { createRemoteTrack, STREAM_DIR } = await import('../src/remote.ts');
  const id = await createRemoteTrack({ deezerId: 0, title: 'Ranged', artist: 'R', albumArtist: 'R', album: 'YouTube', durationMs: 1000, isrc: null, trackNo: null,
    discNo: null, year: null, genre: null, coverUrl: null, coverThumb: null, explicit: false }, 'https://www.youtube.com/watch?v=rangeTest01', ids.alice!);
  const body = '0123456789abcdefghij';
  writeFileSync(join(STREAM_DIR, 'v-rangeTest01.m4a'), body);
  writeFileSync(join(STREAM_DIR, 'v-rangeTest01.m4a.done'), '');
  const get = (range?: string) => app.inject({ url: `/api/tracks/${id}/stream`, headers: { ...auth('alice'), ...(range ? { range } : {}) } });
  const suffix = await get('bytes=-5');
  assert.equal(suffix.statusCode, 206);
  assert.equal(suffix.body, 'fghij');
  assert.equal(suffix.headers['content-range'], `bytes 15-19/${body.length}`);
  assert.equal((await get('bytes=9-2')).statusCode, 416);
  const all = await get();
  assert.equal(all.statusCode, 200);
  assert.equal(all.body, body);
});

test('a track whose file is gone is 404 for plain and transcoded streams', async () => {
  for (const path of ['nope/missing.flac', '../../outside.flac']) {
    const id = await localTrack(path);
    for (const q of ['', '?profile=opus160']) assert.equal((await app.inject({ url: `/api/tracks/${id}/stream${q}`, headers: auth('alice') })).statusCode, 404, path + q);
  }
});

test('owner-only playlist actions on a playlist that does not exist are 404', async () => {
  const h = auth('alice');
  assert.equal((await app.inject({ method: 'PATCH', url: '/api/playlists/987654', headers: h, payload: { name: 'x' } })).statusCode, 404);
  assert.equal((await app.inject({ method: 'DELETE', url: '/api/playlists/987654', headers: h })).statusCode, 404);
  assert.equal((await app.inject({ method: 'POST', url: '/api/playlists/987654/sort', headers: h, payload: { by: 'title' } })).statusCode, 404);
  assert.equal((await app.inject({ method: 'POST', url: '/api/playlists/987654/shift', headers: h, payload: { entryId: 1, delta: 1 } })).statusCode, 404);
  assert.equal((await app.inject({ method: 'POST', url: '/api/playlists/987654/move', headers: h, payload: { entryId: 1 } })).statusCode, 404);
});

test('a tag-less upload is not swapped for another user\'s track with the same file name', async () => {
  const { createRemoteTrack } = await import('../src/remote.ts');
  const theirs = await createRemoteTrack({ deezerId: 0, title: 'Tagless Song', artist: 'Desconhecido', albumArtist: 'Desconhecido', album: 'X', durationMs: 1000,
    isrc: null, trackNo: null, discNo: null, year: null, genre: null, coverUrl: null, coverThumb: null, explicit: false }, undefined, ids.bob!);
  // minimal PCM WAV, no tags: 8 kHz mono 16-bit, 800 samples
  const pcm = Buffer.alloc(1600);
  const wav = Buffer.alloc(44);
  wav.write('RIFF', 0); wav.writeUInt32LE(36 + pcm.length, 4); wav.write('WAVE', 8); wav.write('fmt ', 12); wav.writeUInt32LE(16, 16);
  wav.writeUInt16LE(1, 20); wav.writeUInt16LE(1, 22); wav.writeUInt32LE(8000, 24); wav.writeUInt32LE(16000, 28); wav.writeUInt16LE(2, 32);
  wav.writeUInt16LE(16, 34); wav.write('data', 36); wav.writeUInt32LE(pcm.length, 40);
  const boundary = 'rtboundary';
  const payload = Buffer.concat([Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="Tagless Song.wav"\r\nContent-Type: audio/wav\r\n\r\n`),
    wav, pcm, Buffer.from(`\r\n--${boundary}--\r\n`)]);
  const r = await app.inject({ method: 'POST', url: '/api/upload', headers: { ...auth('alice'), 'content-type': `multipart/form-data; boundary=${boundary}` }, payload });
  assert.equal(r.statusCode, 200);
  const res = r.json().results[0];
  assert.equal(res.error, undefined);
  assert.ok(res.trackId && res.trackId !== theirs);
  assert.equal(res.existing, undefined);
});

test('streaming tracks without a catalog id are keyed by their source video', async () => {
  const { createRemoteTrack } = await import('../src/remote.ts');
  const meta = { deezerId: 0, title: 'Intro', artist: 'Channel', albumArtist: 'Channel', album: 'YouTube', durationMs: 1000, isrc: null, trackNo: null,
    discNo: null, year: null, genre: null, coverUrl: null, coverThumb: null, explicit: false };
  const a = await createRemoteTrack(meta, 'https://www.youtube.com/watch?v=introVideoA', ids.alice!);
  const b = await createRemoteTrack(meta, 'https://www.youtube.com/watch?v=introVideoB', ids.alice!);
  const a2 = await createRemoteTrack(meta, 'https://youtu.be/introVideoA', ids.alice!);
  assert.notEqual(a, b);
  assert.equal(a, a2);
});

test('jam: concurrent actions are serialised, track ids validated, join attempts throttled', async () => {
  const { jamHandle } = await import('../src/ws.ts');
  const { kvGet } = await import('../src/bus.ts');
  const sent: any[] = [];
  const client = (userId: number, username: string): any => ({ ws: { readyState: 1, send: (s: string) => sent.push(JSON.parse(s)) }, userId, username,
    deviceId: username, name: username, kind: 'web', state: null, jam: null });
  const host = client(ids.alice!, 'alice');
  await jamHandle(host, { type: 'jam.create' });
  const [t1, t2] = [await newTrack('J1'), await newTrack('J2')];
  await Promise.all([jamHandle(host, { type: 'jam.enqueue', trackId: t1 }), jamHandle(host, { type: 'jam.enqueue', trackId: t2 })]);
  assert.equal((await kvGet<any>(`rm:jam:${host.jam}`))!.queue.length, 2);
  for (const bad of [0, -1, 1.5, 'x', 99999999]) await jamHandle(host, { type: 'jam.enqueue', trackId: bad });
  assert.equal((await kvGet<any>(`rm:jam:${host.jam}`))!.queue.length, 2);
  assert.equal(sent.filter((m) => m.type === 'jam.error' && m.error === 'faixa inválida').length, 5);
  const guesser = client(ids.carol!, 'carol');
  for (let i = 0; i < 11; i++) await jamHandle(guesser, { type: 'jam.join', code: String(100000 + i) });
  assert.equal(sent.at(-1).error, 'muitas tentativas, espere um minuto');
});

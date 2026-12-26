// Synthetic tests for RizeTune Local's stored data: ids, internet songs saved with likes / playlists, backups,
// imports and the profile photo. `node --test "infra/tests/*.test.mjs"`
import test from 'node:test';
import assert from 'node:assert/strict';
import { stillQueued } from '../../apps/web/js/play-math.js';

// library.js / online.js / extras.js expect a browser: just enough of one for their pure helpers
globalThis.window ??= { RM_LOCAL: true };
globalThis.location ??= { hostname: 'localhost', protocol: 'http:', origin: 'http://localhost' };
globalThis.document ??= { querySelector: () => null, querySelectorAll: () => [], documentElement: { dataset: {}, style: { setProperty() {} } }, body: { classList: { toggle() {}, contains: () => false } }, addEventListener() {} };
Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: { m: new Map(), getItem(k) { return this.m.get(k) ?? null; }, setItem(k, v) { this.m.set(k, String(v)); }, removeItem(k) { this.m.delete(k); } } });
localStorage.setItem('rt_lang', 'pt-BR'); // not the language of the machine that runs the tests
const L = await import('../../apps/web/local/library.js');
const on = await import('../../apps/web/local/online.js');

/** Two different strings `prefix + x` with the same 31-bit hashId (birthday search, ~2^16 tries). */
function collision(prefix, make = (i) => `${i}`) {
  const seen = new Map();
  for (let i = 0; ; i++) {
    const k = make(i), h = L.hashId(prefix + k);
    if (seen.has(h)) return [seen.get(h), k];
    seen.set(h, k);
  }
}

// ------------------------------------------------------------------ internet songs in IndexedDB
test('a played internet song is still plain data (no promises on the want), so likes / grades can store it', async () => {
  const w = { key: 'dz:1', title: 'Song', artist: 'Band', album: null, durationMs: 200000, cover: null, thumb: null, deezerId: 1 };
  const id = on.register(w);
  assert.ok(id < 0);
  await on.prefetch(w).catch(() => {}); // no app here: resolving fails, but the attempt used to leave _r / _s on w
  assert.deepEqual(Object.keys(w).filter((k) => k.startsWith('_')), []);
  const saved = on.stored(id);
  assert.deepEqual(structuredClone(saved), saved);
  assert.equal(on.stored(12345), null);
});

test('plainWant keeps only data fields', () => {
  const w = { key: 'yt:x', title: 'T', artist: 'A', ytUrl: 'https://y', explicit: false, _r: Promise.resolve(), _s: { p: null }, nested: { a: 1 }, fn() {} };
  assert.deepEqual(L.plainWant(w), { key: 'yt:x', title: 'T', artist: 'A', ytUrl: 'https://y', explicit: false });
  assert.equal(L.plainWant(null), null);
  assert.equal(L.plainWant({ title: 'no key' }), null);
});

test('an internet song id depends only on its key (same id on any device)', () => {
  assert.equal(L.onlineId('dz:42'), L.onlineId('dz:42'));
  assert.notEqual(L.onlineId('dz:42'), L.onlineId('dz:43'));
  assert.ok(L.onlineId('dz:42') <= -1_000_000_000);
  assert.equal(on.register({ key: 'dz:42', title: 'x', artist: 'y' }), L.onlineId('dz:42'));
});

// ------------------------------------------------------------------ ids that collide
test('scan ids: a hash collision gets a salted id instead of overwriting a track', () => {
  const [a, b] = collision('f1:', (i) => `Music/${i}.mp3`);
  const ka = `f1:${a}`, kb = `f1:${b}`;
  assert.equal(L.hashId(ka), L.hashId(kb));
  const ids = L.assignIds([kb, ka, 'f1:other.mp3']);
  assert.equal(new Set(ids.values()).size, 3);
  assert.equal(ids.get('f1:other.mp3'), L.hashId('f1:other.mp3')); // no collision: plain hash, as before
  // listing order doesn't matter
  assert.deepEqual([...L.assignIds([ka, 'f1:other.mp3', kb]).entries()].sort(), [...ids.entries()].sort());
});

test('scan ids: a track already in the library keeps its id when a newcomer collides with it', () => {
  const [a, b] = collision('f1:', (i) => `Music/${i}.flac`);
  const ka = `f1:${a}`, kb = `f1:${b}`;
  const [first, second] = [ka, kb].sort();
  // the one sorted second was imported first: it must keep the plain hash
  const ids = L.assignIds([first, second], new Map([[second, L.hashId(second)]]));
  assert.equal(ids.get(second), L.hashId(second));
  assert.notEqual(ids.get(first), ids.get(second));
  assert.equal(L.assignIds([first, second], new Map([[second, 777]])).get(second), 777);
});

test('artist / album ids: colliding names stay apart, and keep their ids for the session', () => {
  const [a, b] = collision('ar:');
  const ia = L.keyedId('ar', a), ib = L.keyedId('ar', b);
  assert.notEqual(ia, ib);
  assert.equal(ia, L.hashId('ar:' + a));
  assert.equal(L.keyedId('ar', b), ib);
  assert.equal(L.keyedId('al', a), L.hashId('al:' + a)); // namespaces don't claim each other's ids
});

// ------------------------------------------------------------------ backup
const tracks = [{ id: 11, artistName: 'Band', title: 'One' }, { id: 12, artistName: 'Band', title: 'Two' }];
test('restore: library songs are matched by artist + title, internet songs come back with their data', () => {
  const o = { key: 'dz:9', title: 'Net', artist: 'Web', durationMs: 1000 };
  const r = L.restoreData({
    app: 'rizetune-local',
    index: { 501: 'band|one', 502: 'gone|song' },
    likes: [{ id: 501, at: 1 }, { id: 502, at: 2 }, { id: -5, at: 3, o }],
    grades: { 501: { g: 5, at: 1 }, '-5': { g: 6, at: 2, o }, 502: { g: 1, at: 3 } },
    playlists: [{ id: 1, name: 'P', entries: [{ e: 1, t: 501, at: 1 }, { e: 2, t: -5, at: 2, o }, { e: 3, t: 502, at: 3 }] }],
    plays: [{ t: 501, at: 1, ms: 5000 }, { t: 502, at: 2, ms: 5000 }],
  }, tracks);
  const oid = L.onlineId('dz:9');
  assert.deepEqual(r.likes, [{ id: 11, at: 1 }, { id: oid, at: 3, o }]);
  assert.deepEqual(r.grades, { 11: { g: 5, at: 1 }, [oid]: { g: 6, at: 2, o } });
  assert.deepEqual(r.playlists[0].entries, [{ e: 1, t: 11, at: 1 }, { e: 2, at: 2, t: oid, o }]);
  assert.deepEqual(r.plays, [{ t: 11, at: 1, ms: 5000 }]);
  assert.equal('profile' in r, false);
});

test('restore: an Android backup maps only through its index (its MediaStore ids mean nothing here)', () => {
  const r = L.restoreData({
    app: 'rizetune-local-android',
    index: { 7: 'band|two' },
    likes: [{ id: 7, at: 1 }, { id: 11, at: 2 }],   // 11 is a track id here, but on the phone it was another song
  }, tracks);
  assert.deepEqual(r.likes, [{ id: 12, at: 1 }]);
  // a backup made here keeps its raw ids when it has no index entry for them
  assert.deepEqual(L.restoreData({ app: 'rizetune-local', likes: [{ id: 11, at: 2 }] }, tracks).likes, [{ id: 11, at: 2 }]);
});

test('restore: a backup photo that is not a clean image data: URL is dropped', () => {
  const ok = 'data:image/png;base64,iVBORw0KGgo=';
  assert.deepEqual(L.restoreData({ profile: { displayName: '  Ana  ', avatar: ok, prefs: { lyricsOff: true } } }, []).profile, { displayName: 'Ana', avatar: ok, prefs: { lyricsOff: true } });
  for (const bad of ['data:image/png;base64,AAAA" onerror="alert(1)', 'javascript:alert(1)', 'data:image/svg+xml;base64,PHN2Zz4=', 'x'.repeat(10), 42]) {
    assert.equal(L.restoreData({ profile: { avatar: bad } }, []).profile.avatar, undefined, String(bad));
  }
  assert.deepEqual(L.restoreData({ profile: 'junk' }, []).profile, {});
});

test('profile photo in the page: only clean data: URLs or server hashes reach the src attribute', async () => {
  const { avatarUrl } = await import('../../apps/web/js/extras.js');
  assert.equal(avatarUrl('data:image/jpeg;base64,/9j/4AAQ'), 'data:image/jpeg;base64,/9j/4AAQ');
  assert.equal(avatarUrl('0123456789abcdef0123456789abcdef01234567'), '/api/avatars/0123456789abcdef0123456789abcdef01234567');
  assert.equal(avatarUrl('data:image/png;base64,AA" onerror="x'), null);
  assert.equal(avatarUrl('../../etc"x'), null);
  assert.equal(avatarUrl(null), null);
});

// ------------------------------------------------------------------ importing files
const file = (name, size, lastModified) => ({ name, size, lastModified, type: 'audio/mpeg' });
test('import keys: same-named loose files no longer overwrite each other; re-importing finds the same key', async () => {
  const stored = new Map([['import/song.mp3', file('song.mp3', 100, 5)]]);
  const lookup = async (k) => stored.get(k);
  assert.equal(await L.importKey(file('song.mp3', 100, 5), '', lookup), 'import/song.mp3'); // the same file again
  const other = await L.importKey(file('song.mp3', 200, 9), '', lookup);
  assert.notEqual(other, 'import/song.mp3');
  assert.match(other, /^import\/~[0-9a-z]+-[0-9a-z]+~song\.mp3$/);
  assert.equal(await L.importKey(file('new.mp3', 1, 1), '', lookup), 'import/new.mp3');
  assert.equal(await L.importKey(file('song.mp3', 200, 9), 'Album/song.mp3', lookup), 'import/Album/song.mp3'); // folders keep their path
});

test('a dropped folder is walked (nested folders, batches, hidden files skipped)', async () => {
  const f = (name, full) => ({ isFile: true, isDirectory: false, name, fullPath: full, file: (ok) => ok({ name, size: 1, lastModified: 1 }) });
  const dir = (name, full, kids) => ({ isFile: false, isDirectory: true, name, fullPath: full, createReader: () => {
    const batches = [kids.slice(0, 2), kids.slice(2), []]; // readEntries hands out batches until an empty one
    return { readEntries: (ok) => ok(batches.shift() ?? []) };
  } });
  const tree = dir('Album', '/Album', [f('01.mp3', '/Album/01.mp3'), f('.DS_Store', '/Album/.DS_Store'), f('cover.jpg', '/Album/cover.jpg'),
    dir('CD2', '/Album/CD2', [f('02.flac', '/Album/CD2/02.flac')])]);
  const out = await L.walkEntries([tree, f('loose.mp3', '/loose.mp3')]);
  assert.deepEqual(out.map((x) => x.path), ['Album/01.mp3', 'Album/cover.jpg', 'Album/CD2/02.flac', 'loose.mp3']);
  assert.equal(out[0].file.name, '01.mp3');
});

// ------------------------------------------------------------------ queue
test('reshuffling keeps songs removed from the queue out', () => {
  assert.deepEqual(stillQueued(5, [3, 0, 4]), [0, 3, 4]);
  assert.deepEqual(stillQueued(3, []), [0, 1, 2]);
  assert.deepEqual(stillQueued(2, [1, 1, 7]), [1]);
});

test('restore coverage: counts the backup songs found here, internet songs aside', () => {
  const o = { key: 'dz:9', title: 'Net', artist: 'Web', durationMs: 1000 };
  const b = {
    app: 'rizetune-local-android',
    index: { 7: 'band|two', 8: 'gone|song', 9: 'also|gone' },
    likes: [{ id: 7, at: 1 }, { id: -5, at: 2, o }],
    grades: { 8: { g: 3, at: 1 } },
    playlists: [{ id: 1, name: 'P', entries: [{ e: 1, t: 9, at: 1 }, { e: 2, t: 7, at: 2 }] }],
  };
  assert.deepEqual(L.restoreCoverage(b, tracks), { found: 1, total: 3 });
  assert.deepEqual(L.restoreCoverage(b, []), { found: 0, total: 3 });
  assert.deepEqual(L.restoreCoverage({ app: 'rizetune-local', likes: [{ id: -5, o }] }, []), { found: 0, total: 0 });
});

test('an upload called after a kind of recording keeps the artist of its channel', () => {
  const w = (title, channel) => { const r = on.wantFromYt({ id: 'x', title, channel }); return `${r.artist} / ${r.title}`; };
  assert.equal(w('Acústico Fulano - Botas de Vidro', 'F u l a n o'), 'Fulano / Botas de Vidro (Acústico)');
  assert.equal(w('Fulano Ao Vivo - Botas de Vidro (Clipe Oficial)', 'Fulano Oficial'), 'Fulano / Botas de Vidro (Ao Vivo)');
  assert.equal(w('Live Band - Song', 'Live Band'), 'Live Band / Song'); // the word is part of the name
  assert.equal(w('Acoustic Band - Song', 'Some Label'), 'Acoustic Band / Song');
});

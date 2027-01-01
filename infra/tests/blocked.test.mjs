// A network that YouTube refuses: songs go to the official player, nothing is asked twice, downloads wait in line.
import test from 'node:test';
import assert from 'node:assert/strict';

// the PC app: a fake Tauri, and as much IndexedDB as kv needs
const calls = []; let answer = {};
const stores = {}, later = (r, v) => { r.result = v; queueMicrotask(() => r.onsuccess?.()); return r; };
globalThis.indexedDB = { open: () => later({}, { transaction: (name) => {
  const m = stores[name] ??= new Map(), t = { objectStore: () => ({
    get: (k) => later({}, m.get(k)), getAll: () => later({}, [...m.values()]), getAllKeys: () => later({}, [...m.keys()]), clear: () => m.clear(), delete: (k) => m.delete(k),
    put: (v, k) => { m.set(k ?? v.id, structuredClone(v)); },
  }) };
  setImmediate(() => t.oncomplete?.()); return t;
} }) };
globalThis.window = { RM_LOCAL: true, __TAURI__: { event: { listen: async () => () => {} }, core: { invoke: async (cmd, args) => { calls.push([cmd, args]); const a = answer[cmd]; if (a === undefined) throw new Error(`no ${cmd} here`); return typeof a === 'function' ? a(args) : a; } } } };
globalThis.location = { hostname: 'tauri.localhost', protocol: 'http:', origin: 'http://tauri.localhost' };
globalThis.document = { querySelector: () => null, querySelectorAll: () => [], documentElement: { dataset: {}, style: { setProperty() {} } }, body: { classList: { toggle() {}, contains: () => false } }, addEventListener() {} };
Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: { m: new Map(), getItem(k) { return this.m.get(k) ?? null; }, setItem(k, v) { this.m.set(k, String(v)); }, removeItem(k) { this.m.delete(k); } } });
localStorage.setItem('rt_lang', 'pt-BR');
const { EmbedError, YtDeck } = await import('../../apps/web/js/ytdeck.js');
const on = await import('../../apps/web/local/online.js');

const settle = async () => { for (let i = 0; i < 40; i++) await new Promise((r) => setImmediate(r)); };
const BOT = () => { throw new Error("[youtube] x: Sign in to confirm you're not a bot"); };
const count = (cmd) => calls.filter((c) => c[0] === cmd).length;

// ------------------------------------------------------------------ the official player as a deck
function deck() {
  const sent = [], heard = []; let say, look, seen = true, closed = 0;
  const d = new YtDeck({ make: (url, fn) => { say = fn; return { post: (m) => sent.push(m), close: () => closed++ }; }, isSeen: () => seen, sight: (fn) => { look = fn; } });
  for (const t of ['play', 'pause', 'playing', 'ended', 'seeking', 'seeked', 'error', 'loadedmetadata']) d.addEventListener(t, () => heard.push(t));
  return { d, sent, heard, say: (m) => say(m), show: (v) => { seen = v; look(); }, closed: () => closed, last: () => sent.at(-1) };
}
const A = 'aaaaaaaaaaa', B = 'bbbbbbbbbbb', C = 'ccccccccccc', at = (id, state, t = 0) => ({ ytdeck: 'state', id, state, t, dur: 200 });

test('a song plays, is sought, paused and ends like any other', async () => {
  const x = deck(), { d } = x;
  d.open({ frame: 'http://127.0.0.1:1/yt', ids: [A] });
  d.volume = 0.25; d.currentTime = 30;
  assert.ok(d.paused && d.src && !x.sent.some((m) => m.do === 'load'), 'nothing loads before ▶');
  const p = d.play();
  assert.deepEqual(x.last(), { do: 'load', id: A, at: 30, volume: 25, rate: 1 });
  assert.equal(d.paused, false);
  x.say(at(A, 3)); x.say(at(A, 1, 30)); await p;
  assert.ok(d.currentTime >= 30 && d.currentTime < 31 && d.duration === 200);
  d.currentTime = 100;
  assert.deepEqual([x.last(), d.seeking], [{ do: 'seek', t: 100 }, true]);
  x.say({ ytdeck: 'time', id: A, t: 100.1, dur: 200 });
  assert.equal(d.seeking, false);
  x.say(at(A, 2, 101)); // paused with the player's own button
  assert.deepEqual([d.paused, d.currentTime], [true, 101]);
  await d.play(); x.say(at(A, 1, 101));
  x.say(at(A, 0, 200));
  assert.ok(d.ended && d.paused);
  assert.deepEqual(x.heard, ['play', 'loadedmetadata', 'playing', 'seeking', 'seeked', 'pause', 'play', 'playing', 'pause', 'ended']);
  // the next song uses the same frame; what the old video still says doesn't count
  d.open({ frame: 'http://127.0.0.1:1/yt', ids: [B] });
  const q = d.play(); x.say(at(A, 0, 200)); x.say(at(B, 1)); await q;
  assert.ok(!d.ended && !d.paused && x.closed() === 0);
  d.close(); assert.ok(x.closed() === 1 && d.paused && !d.src);
});

test('a video whose owner refuses gives its place to another upload, and then to the next song', async () => {
  const x = deck(), { d } = x; let asked = 0;
  d.open({ frame: 'http://127.0.0.1:1/yt', ids: [A, B], more: async () => { asked++; return [C]; } });
  const p = d.play();
  x.say({ ytdeck: 'error', id: A, code: 150 }); assert.equal(x.last().id, B);
  assert.equal(asked, 0, 'no search while there is something to try');
  x.say({ ytdeck: 'error', id: B, code: 101 }); await settle();
  assert.deepEqual([asked, x.last().id], [1, C]);
  x.say({ ytdeck: 'error', id: C, code: 150 });
  await assert.rejects(p, (e) => e instanceof EmbedError && /dono do vídeo/.test(e.message));
  assert.ok(d.paused);
});

test('a player that asks for a sign-in is not waited for forever', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const x = deck(); x.d.open({ frame: 'http://127.0.0.1:1/yt', ids: [A] });
  const p = x.d.play(); x.say(at(A, -1));
  t.mock.timers.tick(45_000);
  await assert.rejects(p, { name: 'EmbedError' });
});

test('it never plays out of sight, and goes on when the window is back', async () => {
  const x = deck(), { d } = x;
  d.open({ frame: 'http://127.0.0.1:1/yt', ids: [A] });
  const p = d.play(); x.say(at(A, 1)); await p;
  x.show(false); assert.deepEqual([d.paused, x.last()], [true, { do: 'pause' }]);
  x.show(true); assert.deepEqual([d.paused, x.last()], [false, { do: 'play' }]);
  x.show(false); d.pause(); x.show(true); assert.equal(d.paused, true, 'paused by the user meanwhile');
  // a song that starts meanwhile waits
  x.show(false); d.open({ frame: 'http://127.0.0.1:1/yt', ids: [B] });
  const n = x.sent.length, q = d.play(); assert.equal(x.sent.length, n);
  x.show(true); assert.equal(x.last().id, B); x.say(at(B, 1)); await q;
  // and another song takes its place without an error of its own
  d.open({ frame: 'http://127.0.0.1:1/yt', ids: [A] }); const r = d.play(); d.open({ frame: 'http://127.0.0.1:1/yt', ids: [B] });
  await assert.rejects(r, { name: 'AbortError' });
});

// ------------------------------------------------------------------ one question is enough
const yt = (id) => ({ id, url: `https://www.youtube.com/watch?v=${id}`, title: 'Banda - Canção', channel: 'Banda', durationMs: 200_000 });
const want = (n) => ({ key: `dz:${n}`, title: 'Canção', artist: 'Banda', album: null, durationMs: 200_000, cover: null });
test('a refused network is asked once, and the official player gets the uploads', async () => {
  answer = { yt_search: [yt(A), yt(B)], yt_stream: BOT, yt_login_status: { loggedIn: false, rest: 900, frame: 'http://127.0.0.1:1/yt' } };
  const w = want(1), id = on.register(w);
  await assert.rejects(on.streamUrl(id), /bloqueando esta rede/); // the words the player looks for
  assert.equal(count('yt_stream'), 1);
  on.warm(want(2), true); await settle();
  assert.equal(count('yt_stream'), 1, 'nothing in the background while resting');
  const e = await on.embed(id);
  assert.deepEqual([e.frame, [...e.ids].sort()], ['http://127.0.0.1:1/yt', [A, B]]);
  assert.equal(count('yt_search'), 1);
  const one = { ...want(3), ytUrl: yt(A).url }, m = await on.embed(on.register(one)); // it played before, from one upload
  assert.deepEqual([m.ids, await m.more()], [[A], [B]]);
});

test('a refused download waits in line, survives a restart and is tried again by itself', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'], now: Date.now() });
  calls.length = 0;
  answer = { yt_search: [yt(A)], yt_audio: BOT, yt_login_status: { rest: 900, frame: 'x' }, dl_list: { files: [] } };
  const said = [], go = (n) => on.download(want(n), (e) => said.push([n, e?.message ?? 'ok']), (min) => said.push([n, min]));
  go(10); go(11); await settle();
  assert.deepEqual([count('yt_audio'), said], [1, [[10, 15]]], 'the second one is not asked at once');
  t.mock.timers.tick(4000); await settle();
  assert.deepEqual([[...on.waiting.keys()], on.progress.size], [['dz:10', 'dz:11'], 0]);
  assert.deepEqual(stores.kv.get('dlWait').map((w) => w.key), ['dz:10', 'dz:11']);
  t.mock.timers.tick(800_000); await settle();
  assert.equal(count('yt_audio'), 2, 'it rests');
  t.mock.timers.tick(120_000); await settle();
  assert.equal(count('yt_audio'), 3, 'then one of them asks');
  assert.deepEqual([...on.waiting.keys()], ['dz:11', 'dz:10'], 'still refused: to the end of the line');
  assert.equal(said.length, 2, 'said once per song');
  assert.ok(on.forgetWaiting('dz:10') && !on.forgetWaiting('dz:10'));
  answer.yt_audio = ({ name }) => `C:\\Music\\RizeTune\\${name}.webm`;
  t.mock.timers.tick(960_000); await settle();
  assert.equal(on.waiting.size, 0);
  assert.equal(said.at(-1)[0], 11);
  await settle(); assert.deepEqual(stores.kv.get('dlWait'), []);
});

test('a waiting download outlives no internet, another network and a closed app; an age limit is not a refusal', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout', 'Date'], now: Date.now() + 3600_000 });
  answer = { yt_search: [yt(A)], yt_audio: BOT, yt_login_status: { rest: 7200, frame: 'x' }, dl_list: { files: [] } };
  const said = [], go = (n) => on.download(want(n), (e) => said.push([n, e?.message ?? 'ok']), () => {}), saved = () => stores.kv.get('dlWait').map((w) => w.key);
  go(20); go(21);
  await settle(); assert.deepEqual(saved().sort(), ['dz:20', 'dz:21'], 'the one still in the queue is saved too');
  t.mock.timers.tick(4000); await settle(); assert.equal(on.waiting.size, 2);
  // the VPN goes off: the app no longer rests, so the line doesn't wait the two hours; but there is no internet yet
  answer.yt_login_status = { rest: 0, frame: 'x' }; answer.yt_audio = () => { throw new Error('failed to resolve host'); };
  calls.length = 0; t.mock.timers.tick(60_000); await settle();
  assert.deepEqual([count('yt_audio'), on.waiting.size, said], [1, 2, []], 'asked once, and nobody left the line');
  t.mock.timers.tick(60_000); await settle(); assert.equal(count('yt_audio'), 1);
  // an age limit is about the video: it leaves, and the others go on
  answer.yt_audio = () => { throw new Error('Sign in to confirm your age. This video may be inappropriate for some users.'); };
  for (let i = 0; i < 20 && on.waiting.size; i++) { t.mock.timers.tick(60_000); await settle(); }
  assert.deepEqual([on.waiting.size, said.map((s) => s[1])], [0, ['vídeo com restrição de idade', 'vídeo com restrição de idade']]);
});

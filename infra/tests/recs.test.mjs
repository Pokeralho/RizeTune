// Synthetic tests for Início's recommendations and Smart Shuffle (pure modules): `node --test "infra/tests/*.test.mjs"`
import test from 'node:test';
import assert from 'node:assert/strict';
import { mulberry32, smartOrder, arrange, withSuggestions } from '../../apps/web/js/smartshuffle.js';
import { DAY, buildHome, buildTaste, shuffleWeight, affinity, trackStats, suggestionsFor, daypartOf, savedArtists } from '../../apps/web/js/recs.js';

const NOW = Date.UTC(2026, 11, 12, 21, 0, 0);
let nextId = 1;
const tr = (artist, title, extra = {}) => ({
  id: nextId++, title, durationMs: 200000, genre: extra.genre ?? null,
  artist: { id: artist.toLowerCase().replace(/\W+/g, '-'), name: artist },
  album: { id: `${artist}|${extra.album ?? 'LP'}`, title: extra.album ?? 'LP', coverHash: null },
});
const adjacent = (order, artistOf) => order.slice(1).filter((x, k) => artistOf(x) === artistOf(order[k])).length;

// ------------------------------------------------------------------ Smart Shuffle: properties
test('smart shuffle is a permutation and is deterministic with a seed', () => {
  const items = Array.from({ length: 50 }, (_, i) => ({ artist: `a${i % 7}`, w: 1 + (i % 3) }));
  const a = smartOrder(items, { rng: mulberry32(42) });
  const b = smartOrder(items, { rng: mulberry32(42) });
  assert.deepEqual(a, b);
  assert.deepEqual([...a].sort((x, y) => x - y), items.map((_, i) => i));
  assert.notDeepEqual(a, smartOrder(items, { rng: mulberry32(7) }));
});

test('no same artist back-to-back whenever the list allows it (random property check)', () => {
  const rng = mulberry32(1234);
  for (let round = 0; round < 300; round++) {
    const n = 2 + Math.floor(rng() * 60), k = 1 + Math.floor(rng() * 8);
    // skewed artist sizes, then keep only lists that can be arranged without repeats
    const items = Array.from({ length: n }, () => ({ artist: `a${Math.floor(Math.pow(rng(), 2) * k)}`, w: 0.2 + rng() * 2.5 }));
    const counts = new Map(); items.forEach((it) => counts.set(it.artist, (counts.get(it.artist) ?? 0) + 1));
    const max = Math.max(...counts.values());
    const order = smartOrder(items, { rng: mulberry32(round) });
    assert.equal(new Set(order).size, n);
    const reps = adjacent(order, (i) => items[i].artist);
    if (max <= Math.ceil(n / 2)) assert.equal(reps, 0, `round ${round}: ${order.map((i) => items[i].artist).join(' ')}`);
    else assert.equal(reps, max - 1 - (n - max), `round ${round}: repeats are spread as evenly as possible`);
  }
});

test('a fixed first song opens the list and the rest still avoids repeats', () => {
  const items = [...'AAABBBCCD'].map((artist) => ({ artist }));
  for (let s = 0; s < 50; s++) {
    const order = smartOrder(items, { rng: mulberry32(s), first: 4 });
    assert.equal(order[0], 4);
    assert.equal(adjacent(order, (i) => items[i].artist), 0);
  }
});

test('one dominant artist: repeats come in even runs, not one clump at the end', () => {
  const art = [...'AAAAAAAABB'];
  const order = arrange(art.map((_, i) => i), art);
  assert.equal(order.map((i) => art[i]).join(''), 'AAABAAABAA');
});

test('taste weighting skews high-graded songs toward the start', () => {
  // 20 artists × 5 songs; one song per artist is "loved" (weight 2.05 ≈ grade 6), one is "disliked" (0.3)
  const items = [];
  for (let a = 0; a < 20; a++) for (let s = 0; s < 5; s++) items.push({ artist: `a${a}`, w: s === 0 ? 2.05 : s === 1 ? 0.3 : 1, tag: s });
  let loved = 0, disliked = 0;
  for (let seed = 0; seed < 200; seed++) {
    const order = smartOrder(items, { rng: mulberry32(seed) });
    order.forEach((i, pos) => { if (items[i].tag === 0) loved += pos; if (items[i].tag === 1) disliked += pos; });
  }
  assert.ok(loved < disliked * 0.7, `loved avg ${loved / 4000} vs disliked avg ${disliked / 4000}`);
});

test('artists are spread out: a 40 % artist never clusters in the first half', () => {
  const items = Array.from({ length: 50 }, (_, i) => ({ artist: i < 20 ? 'big' : `small${i % 10}` }));
  const order = smartOrder(items, { rng: mulberry32(9) });
  const firstHalf = order.slice(0, 25).filter((i) => items[i].artist === 'big').length;
  assert.ok(firstHalf >= 7 && firstHalf <= 13, `big artist in first half: ${firstHalf}`);
});

test('suggestions are slipped in every few songs, each once, never next to the same artist', () => {
  const items = Array.from({ length: 20 }, (_, i) => ({ artist: `a${i % 5}` }));
  const order = smartOrder(items, { rng: mulberry32(3) });
  const sugg = [{ artist: 'a0' }, { artist: 'x' }, { artist: 'y' }, { artist: 'a1' }, { artist: 'z' }];
  const out = withSuggestions(order, items, sugg, { every: 5, startAt: 3 });
  const all = [...items, ...sugg];
  assert.equal(out.filter((i) => i < 20).length, 20);
  assert.equal(new Set(out).size, out.length);
  const added = out.filter((i) => i >= 20);
  assert.ok(added.length >= 3 && added.length <= 5);
  assert.equal(out.indexOf(added[0]), 3);
  assert.equal(adjacent(out, (i) => all[i].artist), 0);
});

// ------------------------------------------------------------------ taste signals
test('stats: completion, skips and time of day come from the history', () => {
  const s = trackStats([[1, NOW - DAY, 200000, 1, 0], [1, NOW - 2 * DAY, 10000, 0, 1]], () => 200000, { now: NOW, hourOf: () => 22 }).get(1);
  assert.equal(s.n, 2); assert.equal(s.skip, 1); assert.equal(s.parts[daypartOf(22)], 2);
  assert.ok(s.comp > 1 && s.comp < 1.1);
});

test('weights: grades and likes raise, skips and recent plays lower', () => {
  const clean = { n: 4, comp: 4, skip: 0, last: NOW - 30 * DAY, n7: 0 };
  assert.ok(shuffleWeight(null, false, 6, NOW) > shuffleWeight(null, false, 0, NOW));
  assert.ok(shuffleWeight(null, false, 0, NOW) > shuffleWeight(null, false, 1, NOW));
  assert.ok(shuffleWeight(null, true, 0, NOW) > 1);
  assert.ok(shuffleWeight({ ...clean, skip: 4, comp: 0.2 }, false, 0, NOW) < shuffleWeight(clean, false, 0, NOW) * 0.5);
  assert.ok(shuffleWeight({ ...clean, last: NOW - 3600e3 }, false, 0, NOW) < shuffleWeight(clean, false, 0, NOW) * 0.5);
  assert.ok(affinity(clean, true, 6) > affinity(clean) && affinity(clean) > affinity({ ...clean, skip: 4, comp: 0.2 }));
});

// ------------------------------------------------------------------ home shelves
function library() {
  nextId = 1;
  const t = [];
  for (const [artist, genre] of [['Ling Tosite Sigure', 'rock'], ['Tk', 'rock'], ['Yorushika', 'pop'], ['Zutomayo', 'pop'], ['Mono', 'post-rock'], ['Toe', 'post-rock']]) {
    for (let i = 1; i <= 8; i++) t.push(tr(artist, `${artist} ${i}`, { genre }));
  }
  return t;
}

test('first run: no history means no invented shelves', () => {
  const h = buildHome({ tracks: library(), events: [], now: NOW }, { hour: 21, day: '2026-12-12' });
  assert.equal(h.firstRun, true);
  assert.deepEqual(h.shelves, []);
});

test('home shelves come from real signals', () => {
  const tracks = library();
  const byName = (n) => tracks.find((x) => x.title === n);
  const events = [];
  // rock at night, almost daily for two weeks
  for (let d = 0; d < 14; d++) for (const n of ['Ling Tosite Sigure 1', 'Tk 2', 'Ling Tosite Sigure 3', 'Tk 4']) {
    events.push([byName(n).id, NOW - d * DAY - 3 * 3600e3 + events.length * 1000, 200000, 1, 0]);
  }
  // skipped pop
  for (let d = 0; d < 5; d++) events.push([byName('Zutomayo 1').id, NOW - d * DAY - 5 * 3600e3, 8000, 0, 1]);
  // an old favourite (60 days ago), liked
  for (let k = 0; k < 4; k++) events.push([byName('Mono 5').id, NOW - 60 * DAY + k * 3600e3, 200000, 1, 0]);
  const likes = new Set([byName('Mono 5').id, byName('Toe 2').id]);
  const grades = new Map([[byName('Yorushika 3').id, 6], [byName('Tk 2').id, 5], [byName('Mono 5').id, 4], [byName('Zutomayo 1').id, 1]]);
  const h = buildHome({ tracks, events, likes, grades, now: NOW }, { hour: 21, day: '2026-12-12' });
  const shelf = (k) => h.shelves.find((s) => s.key === k);
  assert.equal(h.firstRun, false);
  assert.equal(shelf('continue').items[0].title, 'Tk 4');
  assert.ok(shelf('top').items.slice(0, 4).every((t) => /Ling|Tk/.test(t.artist.name)));
  assert.ok(!shelf('top').items.some((t) => t.title === 'Zutomayo 1'), 'skipped songs are not favourites');
  assert.ok(shelf('rediscover').items.some((t) => t.title === 'Mono 5'));
  assert.deepEqual(shelf('grades').items.map((t) => t.title), ['Yorushika 3', 'Tk 2', 'Mono 5']);
  const mixes = shelf('mixes').items;
  assert.ok(mixes.some((m) => /^Mix de (Ling Tosite Sigure|Tk)$/.test(m.title)));
  for (const m of mixes) assert.ok(!m.tracks.some((t) => t.title === 'Zutomayo 1'));
  // same genre + same sessions → the other rock artist is "parecido"
  const sim = shelf('similar');
  assert.ok(sim && /Ling Tosite Sigure|Tk/.test(sim.title));
  assert.ok(sim.items.every((t) => t.genre === 'rock'));
  // determinism for the day
  const again = buildHome({ tracks, events, likes, grades, now: NOW }, { hour: 21, day: '2026-12-12' });
  const ids = (x) => x.shelves.map((s) => s.items.map((i) => (i.tracks ?? [i]).map((t) => t.id)));
  assert.deepEqual(ids(again), ids(h));
});

test('suggestions for a context stay outside it and near its artists', () => {
  const tracks = library();
  const T = buildTaste({ tracks, events: [], now: NOW });
  const ctx = tracks.filter((t) => t.artist.name === 'Mono').slice(0, 5);
  const s = suggestionsFor(T, ctx, mulberry32(1));
  assert.ok(s.length > 0);
  assert.ok(s.every((t) => !ctx.includes(t) && t.genre === 'post-rock'));
});

test('a big playlist and no plays: Início starts from what was saved', () => {
  const saved = [];
  for (let i = 0; i < 40; i++) saved.push(tr(i % 4 === 3 ? 'Mono, Lena' : i % 2 ? 'Toe' : 'Mono', `s${i}`));
  saved.push(tr('Lana', 'one'));
  const l = savedArtists(saved);
  assert.deepEqual(l.map((a) => [a.name, a.tracks.length]), [['Mono', 30], ['Toe', 10], ['Lana', 1]]);
  assert.ok(l[0].w === 1 && l[1].w > 0.5 && l[1].w < 0.6);
  const day = { hour: 21, day: '2026-12-12' };
  const h = buildHome({ tracks: [], events: [], now: NOW, saved }, day);
  assert.equal(h.firstRun, false);
  const mixes = h.shelves.find((s) => s.key === 'saved').items;
  assert.deepEqual(mixes.map((m) => m.title), ['Mono', 'Toe']);
  for (const m of mixes) {
    assert.ok(m.tracks.length > 3 && m.tracks.length <= 30);
    assert.equal(new Set(m.tracks.map((t) => t.id)).size, m.tracks.length, 'no song twice');
    assert.ok(m.tracks.every((t) => t?.id));
  }
  assert.deepEqual(buildHome({ tracks: [], events: [], now: NOW, saved }, day).shelves[0].items[0].tracks.map((t) => t.id), mixes[0].tracks.map((t) => t.id));
  assert.deepEqual(buildHome({ tracks: [], events: [], now: NOW }, day).shelves, []);
});

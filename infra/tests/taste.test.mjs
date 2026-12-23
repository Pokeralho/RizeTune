// Discovery (RizeTune Local for PC): reading songs out of a YouTube history and picking songs the user doesn't know.
import test from 'node:test';
import assert from 'node:assert/strict';
import { mulberry32 } from '../../apps/web/js/smartshuffle.js';
import { artistsFrom, freshFrom, mainArtist, pickWeighted, seedArtists, songKey, songOf, songsFrom } from '../../apps/web/local/taste.js';

const v = (title, channel, min = 3.5, id = title) => ({ id, title, channel, durationMs: min * 60e3 });

test('songs in a watch history are told apart from other videos', () => {
  assert.deepEqual(songOf(v('Unravel', 'TK from Ling tosite sigure - Topic')), { artist: 'TK from Ling tosite sigure', sure: 1 });
  assert.equal(songOf(v('Anitta - Envolver (Official Music Video)', 'Anitta')).artist, 'Anitta');
  assert.equal(songOf(v('Linkin Park - Numb', 'Linkin Park')).artist, 'Linkin Park');
  assert.equal(songOf(v('The Weeknd - Blinding Lights', 'TheWeekndVEVO')).artist, 'The Weeknd');
  assert.equal(songOf(v('Artista X - Canção (Clipe Oficial)', 'Selo Qualquer')).artist, 'Artista X');
  for (const x of [v('Minecraft - Part 3', 'Gamer', 9), v('Como fazer pão', 'Cozinha'), v('Fulano - Podcast #20 (Official Audio)', 'Fulano', 8), v('Linkin Park - Full Concert', 'Linkin Park', 90),
    v('Notas - uma conversa', 'Canal do Zé'), { id: 'x' }, null]) assert.equal(songOf(x).sure, 0, x?.title);
});

test('artists rank by how often, how recently and whether the song was liked', () => {
  const songs = songsFrom([v('A - 1', 'A'), v('B - 1', 'B'), v('A - 2', 'A')], [v('C - 1', 'C'), v('A - 1', 'A')]);
  assert.equal(songs.length, 4); // "A - 1" is in both lists: one song, more weight
  assert.deepEqual(artistsFrom(songs).map((a) => a.name), ['A', 'C', 'B']);
  assert.equal(songsFrom([v('Linkin Park - Numb (Official Music Video)', 'Linkin Park'), v('Numb', 'Linkin Park - Topic')]).length, 1); // two uploads
  assert.deepEqual(artistsFrom(songsFrom()), []);
});

test('app and YouTube tastes merge: an artist in both comes first', () => {
  const s = seedArtists(['Queen', 'Muse'], [{ name: 'Rush', w: 9 }, { name: 'muse', w: 6 }]);
  assert.equal(s[0].name, 'Muse');
  assert.equal(s.length, 3);
  assert.deepEqual(seedArtists(), []);
  // nothing played yet: the artists saved in playlists are enough to start from
  assert.deepEqual(seedArtists([], [], [{ name: 'Mono', w: 1 }, { name: 'Toe', w: 0.5 }]).map((a) => a.name), ['Mono', 'Toe']);
  assert.equal(seedArtists(['Queen', 'Muse'], [], [{ name: 'muse', w: 1 }])[0].name, 'Muse');
});

test('the same song from two catalogs has one key', () => {
  assert.equal(songKey('Beyoncé, JAY-Z', 'Crazy In Love (feat. JAY-Z)'), songKey('beyonce', 'Crazy in Love - Remastered 2011'));
  assert.notEqual(songKey('A', 'x'), songKey('B', 'x'));
  assert.equal(mainArtist('Marília Mendonça feat. Maiara'), 'Marília Mendonça');
  assert.notEqual(songKey('A', '(I Can\'t Get No)'), songKey('A', '(Outra)')); // a title that is all parentheses keeps its words
});

test('discovery never offers a known song, spreads artists and survives small pools (random property check)', () => {
  const rng = mulberry32(9);
  for (let round = 0; round < 200; round++) {
    const A = 1 + Math.floor(rng() * 9);
    const tops = Array.from({ length: A }, (_, a) => Array.from({ length: Math.floor(rng() * 8) }, (_, i) => ({ artist: `Art ${a}`, title: `Song ${i}` })));
    const known = new Set(tops.flat().filter(() => rng() < 0.4).map((t) => songKey(t.artist, t.title)));
    const out = freshFrom(tops, known, { per: 2, n: 10, rng });
    const keys = out.map((t) => songKey(t.artist, t.title));
    assert.equal(new Set(keys).size, keys.length);
    assert.ok(keys.every((k) => !known.has(k)) && out.length <= 10);
    const count = {}; out.forEach((t) => { count[t.artist] = (count[t.artist] ?? 0) + 1; });
    assert.ok(Object.values(count).every((c) => c <= 2));
    if (new Set(out.map((t) => t.artist)).size > 1 && tops.every((l) => l.length > 6)) assert.ok(out.slice(1).every((t, i) => t.artist !== out[i].artist));
  }
});

test('weighted picks are distinct and favour the heavy ones', () => {
  const rng = mulberry32(3), list = [{ k: 'a', w: 10 }, { k: 'b', w: 1 }, { k: 'c', w: 1 }];
  let first = 0;
  for (let i = 0; i < 300; i++) { const p = pickWeighted(list, 2, rng); assert.notEqual(p[0], p[1]); if (p[0].k === 'a') first++; }
  assert.ok(first > 200);
  assert.equal(pickWeighted(list, 9, rng).length, 3);
});

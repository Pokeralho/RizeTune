// Lyrics moved to the video's own time with its captions.
import test from 'node:test';
import assert from 'node:assert/strict';
import { applyCut, cutOf } from '../../apps/web/local/cut.js';

const WORDS = 'river window copper lantern morning engine paper silver harbor winter signal garden mirror thunder velvet candle meadow anchor cinder marble'.split(' ');
const verse = (i) => [0, 1, 2, 3].map((k) => WORDS[(i * 7 + k * 3) % 20]).join(' ');
const song = Array.from({ length: 24 }, (_, i) => ({ t: 4000 + i * 5000, text: verse(i) }));
song[16].text = song[4].text; song[17].text = song[5].text; // a chorus that comes back
const jitter = (i) => ((i * 37) % 7) * 90 - 270;
const caps = (by) => song.map((l, i) => [l.t + by(i) + jitter(i), l.text]);

test('a video with an intro moves every line by the same amount', () => {
  const segs = cutOf(song, caps(() => 21000));
  assert.equal(segs.length, 1); assert.ok(Math.abs(segs[0][1] - 21000) < 300, String(segs));
  const moved = applyCut(song, segs);
  assert.ok(moved.every((l, i) => Math.abs(l.t - song[i].t - 21000) < 300));
});
test('a scene in the middle moves only what comes after it', () => {
  const segs = cutOf(song, caps((i) => (i < 10 ? 0 : 30000)));
  assert.equal(segs.length, 2); assert.equal(segs[0][1], 0); assert.equal(segs[1][0], song[10].t); assert.ok(Math.abs(segs[1][1] - 30000) < 300);
});
test('lyrics that are on time keep their own times', () => assert.deepEqual(cutOf(song, caps(() => 0)), []));
test('word by word captions with mistakes and missing lines still tell', () => {
  const cues = caps(() => -8000 + 20000).filter((_, i) => i % 4 !== 1).flatMap(([t, s], i) => s.split(' ').map((w, k) => [t + k * 350, i % 5 === 2 && k === 1 ? 'uh' : w]));
  const segs = cutOf(song, cues); assert.equal(segs.length, 1); assert.ok(Math.abs(segs[0][1] - 12000) < 400);
});
test('captions with other words, or none, change nothing', () => {
  assert.equal(cutOf(song, song.map((l, i) => [l.t, `completely different sentence ${i}`])), null);
  assert.equal(cutOf(song, []), null); assert.equal(cutOf(song, null), null); assert.equal(cutOf([], caps(() => 0)), null);
});
test('word timings move with their line, blank lines too, and nothing goes back in time', () => {
  const lines = [{ t: 1000, text: 'a', words: [{ t: 1000, text: 'a' }] }, { t: 2000, text: '' }, { t: 9000, text: 'b' }];
  const m = applyCut(lines, [[0, 5000], [9000, -4000]]);
  assert.deepEqual(m.map((l) => l.t), [6000, 7000, 7000]); assert.equal(m[0].words[0].t, 6000);
  assert.equal(applyCut(lines, []), lines);
});
test('Japanese lines match by character', () => {
  const ja = ['夜の川を渡る', '窓に銀の光', '紙の船が行く', '冬の庭で待つ', '遠い灯を見る'].map((text, i) => ({ t: i * 6000, text }));
  const segs = cutOf(ja, ja.map((l) => [l.t + 15000, l.text])); assert.equal(segs[0][1], 15000);
});

// Lyrics moved to the video's own time with its captions.
import test from 'node:test';
import assert from 'node:assert/strict';
import { againOf, applyCut, captionCues, captionLines, captionLrc, capOf, cutOf, fitOf, followOf, timesOf, toLrc, worth } from '../../apps/web/local/cut.js';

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
test('a chorus taken for its repetition does not pull a few lines away and back', () => {
  const twice = song.map((l, i) => ({ t: l.t, text: verse(i >= 13 && i < 16 ? i - 3 : i) })); // 10-12 come back as 13-15, and the captions missed them the first time
  assert.deepEqual(cutOf(twice, twice.filter((_, i) => i < 10 || i > 12).map((l) => [l.t + 3000, l.text])), [[0, 3000]]);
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

const each = (l) => l.text.split(' ').map((w, k) => [k * 350, (k ? ' ' : '') + w]);
const heard = song.map((l) => [l.t, 4000, each(l)]); // as a machine hears it: a time for each word
test('lyrics without times get them from the captions, line by line', () => {
  const plain = song.map((l) => ({ t: 0, text: l.text })), cues = captionCues({ written: null, heard: heard.filter((_, i) => i % 4 !== 1) });
  const t = timesOf(plain, cues);
  assert.equal(t.length, song.length); assert.ok(t.every((l, i) => Math.abs(l.t - song[i].t) < (i % 4 === 1 ? 4000 : 400)), t.map((l, i) => l.t - song[i].t).join());
  assert.ok(t.every((l, i) => !i || l.t >= t[i - 1].t));
  assert.equal(timesOf(plain, captionCues({ written: null, heard: heard.slice(0, 5) })), null); // too little to tell
  assert.equal(timesOf(plain, null), null);
});
test('a recording sung at another pace is no whole stretch, but each line still finds its time', () => {
  const slow = song.map((l) => ({ t: Math.round(l.t * 1.3), text: l.text })), t = timesOf(song, slow.map((l) => [l.t, l.text]));
  assert.ok(t.every((l, i) => Math.abs(l.t - slow[i].t) < 400));
});
test('lines are only moved in pieces when that puts many of them in place', () => {
  assert.equal(fitOf(song, caps(() => 0)), 1); assert.equal(fitOf(song, caps(() => 9000)), 0); assert.equal(fitOf(song, null), 0);
  assert.ok(worth(0.6, 0.95, false)); assert.ok(!worth(0.9, 0.95, false)); assert.ok(!worth(0.6, 0.8, false)); // a scene in the middle, a detail, a guess
  assert.ok(worth(0.2, 0.7, true)); assert.ok(!worth(0.65, 1, true)); // most lines out of place, most of them fine
});
test('a part the video sings again is shown again, and a song that has everything stays as it is', () => {
  const cues = [...song.slice(0, 16).map((l) => [l.t, l.text]), ...song.slice(8, 16).map((l) => [l.t + 40000, l.text]), ...song.slice(16).map((l) => [l.t + 40000, l.text])];
  const all = againOf(applyCut(song, cutOf(song, cues)), cues); assert.equal(all.length, 32);
  assert.ok(all.every((l, i) => l.text === cues[i][1] && Math.abs(l.t - cues[i][0]) < 700), all.map((l, i) => l.t - cues[i][0]).join());
  assert.equal(againOf(song, caps(() => 0)), null); assert.equal(againOf(song, null), null); assert.equal(againOf([], cues), null);
});
test('lines the captions missed, or matched in the wrong place, move as their neighbours do', () => {
  const live = song.map((l, i) => ({ t: Math.round(l.t * 1.12) + (i < 14 ? 9000 : 24000), text: l.text })); // slower, with a scene in the middle
  const cues = live.filter((_, i) => i % 5 !== 2).map((l) => [l.t, l.text]); assert.equal(cutOf(song, cues), null);
  const f = followOf(song, cues); assert.equal(f.length, song.length);
  assert.ok(f.every((l, i) => Math.abs(l.t - live[i].t) < 700), f.map((l, i) => l.t - live[i].t).join());
  assert.equal(followOf(song, cues.slice(0, 5)), null); assert.equal(followOf(song, null), null);
});
test('automatic captions become lyrics with a time for each word', () => {
  const cap = { written: null, heard: [[0, 3000, [[0, '[Music]']]], ...heard.flatMap((e) => [e, [e[0] + 3900, 10, [[0, '\n']]]])] }, l = captionLines(cap);
  assert.deepEqual(l.map((x) => x.text), song.map((x) => x.text)); assert.equal(l[0].t, 4000); assert.equal(l[0].words[1].t, 4350);
  const lrc = captionLrc(cap); assert.match(lrc, /^\[00:04\.00\]<00:04\.00>river <00:04\.35>/);
  assert.equal(captionLrc({ written: null, heard: heard.map((e) => [e[0] * 4, e[1], e[2].slice(0, 2)]) }), null); // a word here and there
  assert.equal(captionLrc({ written: [], heard: [] }), null); assert.equal(captionLrc(null), null);
});
test('written captions: two lines at once are told apart, by the heard ones when there are any', () => {
  const written = Array.from({ length: 12 }, (_, i) => [song[i * 2].t, 10000, [[0, `${song[i * 2].text}\n- ${song[i * 2 + 1].text}\u00a0`]]]);
  const alone = captionLines({ written, heard: null }), both = captionLines({ written, heard: heard.map(([t, d, s], i) => [t + (i % 2 ? 1500 : 0), d, s]) });
  assert.deepEqual(alone.map((x) => x.text), song.map((x) => x.text)); assert.ok(alone[1].t > alone[0].t && alone[1].t < alone[2].t);
  assert.ok(both.every((l, i) => Math.abs(l.t - song[i].t - (i % 2 ? 1500 : 0)) < 400), both.map((l, i) => l.t - song[i].t).join());
});
test('animated captions: the same line again for every frame is one line', () => {
  const written = song.flatMap((l) => Array.from({ length: 40 }, (_, k) => [l.t + k * 60, 60, [[0, '\u200b' + l.text.slice(0, 4 + k * 2) + '\u200b']]]).flatMap((e) => [e, e]));
  const l = captionLines({ written, heard: null });
  assert.deepEqual(l.map((x) => [x.t, x.text]), song.map((x) => [x.t, x.text])); assert.equal(l[0].end, 4000 + 40 * 60);
});
test('a long silence empties the screen', () => assert.equal(toLrc([{ t: 1000, end: 3000, text: 'a' }, { t: 61000, end: 62000, text: 'b' }]), '[00:01.00]a\n[00:03.00]\n[01:01.00]b'));

test('words heard one by one become lines: a pause or a new sentence starts another', () => {
  const words = 'Hoje eu vou cantar bem alto Amanhã eu vou dormir'.split(' ').map((w, i) => [1000 + i * 300 + (i > 7 ? 4000 : 0), w]);
  const l = captionLines(capOf(words));
  assert.deepEqual(l.map((x) => [x.t, x.text]), [[1000, 'Hoje eu vou cantar bem alto'], [2800, 'Amanhã eu'], [7400, 'vou dormir']]);
  assert.equal(l[0].words[2].t, 1600);
  assert.deepEqual(captionCues(capOf(words)), words.map(([t, w]) => [t, w])); // nothing lost, every word on its time
  assert.deepEqual(capOf([]), { written: [], heard: [] });
});

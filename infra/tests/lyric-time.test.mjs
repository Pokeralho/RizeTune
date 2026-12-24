// Lyrics on time: the player's clock minus the sound still on its way, plus the user's correction. And the queue kept between starts.
import test from 'node:test';
import assert from 'node:assert/strict';
import { stretch } from '../../apps/web/js/play-math.js';
import { CAP, MAX_MS, heardMs, ownTime, readTimes, shiftOf, showTime, tapTime, withTime } from '../../apps/web/js/lyric-time.js';

test('the sound still on its way to the speakers is taken off', () => {
  assert.equal(heardMs(41000, 0.25), 40750);
  assert.equal(heardMs(41000, 0.25, 2), 40500); // at double speed the same delay is twice as much song
  assert.equal(heardMs(41000, 0), 41000);
  assert.equal(heardMs(41000, undefined), 41000);
  assert.equal(heardMs(41000, 60), 39500); // a nonsense reading can't throw the lyrics away
});
test('one song and every song add up, and each is changed on its own', () => {
  let t = readTimes(null);
  assert.equal(shiftOf(t, 7), 0);
  t = withTime(t, null, -250); t = withTime(t, 7, 1000);
  assert.equal(shiftOf(t, 7), 750); assert.equal(shiftOf(t, 8), -250);
  t = withTime(t, 7, 0);
  assert.deepEqual(t, { all: -250, by: [] });
});
test('what is stored survives a round trip; broken values read as none', () => {
  const t = withTime(withTime(readTimes(''), null, 500), -12, 9e9);
  assert.equal(ownTime(t, -12), MAX_MS);
  assert.deepEqual(readTimes(JSON.stringify(t)), t);
  for (const bad of ['x', 'null', '[]', '{"all":"a","by":[[1],["b",2],[3,null],5]}']) assert.deepEqual(readTimes(bad), { all: 0, by: [] });
});
test('the list of songs does not grow for ever', () => {
  let t = readTimes('');
  for (let i = 0; i < CAP + 20; i++) t = withTime(t, i, 250);
  assert.equal(t.by.length, CAP); assert.equal(ownTime(t, 0), 0); assert.equal(ownTime(t, CAP + 19), 250);
});
test('marking the line being sung puts it on the clock, whatever was corrected before', () => {
  let t = withTime(withTime(readTimes(''), null, 250), 7, 1000);
  const song = 61000; // where the song is; the marked line has 40450 in the lyrics
  t = tapTime(t, 7, 40450, song + shiftOf(t, 7));
  assert.equal(song + shiftOf(t, 7), 40450); assert.equal(t.all, 250);
});
test('the correction as it is shown', () => {
  assert.equal(showTime(0), '0 s'); assert.equal(showTime(1250), '+1,25 s'); assert.equal(showTime(-500, 'en'), '−0.5 s');
});
test('the queue kept for the next start: whole when short, around the song when long', () => {
  assert.deepEqual(stretch([3, 1, 2], 1), { ids: [3, 1, 2], pos: 1 });
  const long = Array.from({ length: 1000 }, (_, i) => i);
  for (const pos of [0, 5, 500, 999]) { const s = stretch(long, pos); assert.equal(s.ids.length, 400); assert.equal(s.ids[s.pos], pos); }
});

// Synthetic tests for the player's pure helpers (loading ahead, A-B loop math): `node --test "infra/tests/*.test.mjs"`
import test from 'node:test';
import assert from 'node:assert/strict';
import {
  AB_CAP, LOOP_LEAD_S, LOOP_MIN_S, PREP_AFTER_S, PREP_LATE_S, clock, frac, loopJump, makeLoop, msToJump, parseClock,
  isTrackId, readSaved, savedLoop, shouldPrepare, upcoming, withLoop,
} from '../../apps/web/js/play-math.js';

// ------------------------------------------------------------------ which songs to get ready
test('upcoming follows the play order (shuffle included), from the current position', () => {
  assert.deepEqual(upcoming([0, 1, 2, 3], 0, 2), [1, 2]);
  assert.deepEqual(upcoming([3, 0, 2, 1], 1, 2), [2, 1]); // shuffled order: list indices in play order
  assert.deepEqual(upcoming([0, 1, 2], -1, 2), [0, 1]);   // nothing playing yet
});

test('upcoming stops at the end of the queue and never returns the current song', () => {
  assert.deepEqual(upcoming([0, 1, 2], 2, 2), []);
  assert.deepEqual(upcoming([0, 1, 2], 1, 5), [2]);
  assert.deepEqual(upcoming([4, 7, 4, 7, 9], 0, 2), [7, 9]); // a list entry queued twice is warmed once
  assert.deepEqual(upcoming([0, 1], 0, 0), []);
  assert.deepEqual(upcoming(null, 0, 2), []);
});

test('the next song is buffered a couple of seconds in, or only near the end on data saving', () => {
  assert.equal(shouldPrepare({ t: 0.5, rem: 200 }), false); // just started: let the current song have the bandwidth
  assert.equal(shouldPrepare({ t: PREP_AFTER_S, rem: 200 }), true);
  assert.equal(shouldPrepare({ t: 60, rem: 200, saveData: true }), false);
  assert.equal(shouldPrepare({ t: 60, rem: PREP_LATE_S - 1, saveData: true }), true);
  assert.equal(shouldPrepare({ t: 0.2, rem: 5 }), true); // a short song (or a seek near the end)
});

test('nothing is buffered while an A-B loop repeats, a song loads, or the length is unknown', () => {
  assert.equal(shouldPrepare({ t: 60, rem: 5, looping: true }), false);
  assert.equal(shouldPrepare({ t: 60, rem: 100, hold: true }), false);
  assert.equal(shouldPrepare({ t: 60, rem: NaN }), false);
  assert.equal(shouldPrepare({ t: NaN, rem: 100 }), false);
});

// ------------------------------------------------------------------ typed times
test('parseClock reads minutes:seconds, hours, fractions and plain seconds', () => {
  assert.equal(parseClock('1:20'), 80);
  assert.equal(parseClock(' 01:40 '), 100);
  assert.equal(parseClock('1:20.5'), 80.5);
  assert.equal(parseClock('1:20,5'), 80.5);
  assert.equal(parseClock('0:07'), 7);
  assert.equal(parseClock('1:02:03'), 3723);
  assert.equal(parseClock('80'), 80);
  assert.equal(parseClock('95.25'), 95.25);
  assert.equal(parseClock('120:00'), 7200); // a long mix in minutes is fine
});

test('parseClock refuses anything that is not a time', () => {
  for (const bad of ['', '   ', 'abc', '1:60', '1:2:3:4', '-1:20', '1::20', ':20', '1:20s', '1:75:00', null, undefined]) {
    assert.ok(Number.isNaN(parseClock(bad)), `${bad} should be NaN`);
  }
});

test('clock writes m:ss (tenths only when asked and present), h:mm:ss past an hour', () => {
  assert.equal(clock(80), '1:20');
  assert.equal(clock(80.94), '1:20');
  assert.equal(clock(80.5, true), '1:20.5');
  assert.equal(clock(80, true), '1:20');
  assert.equal(clock(59.96, true), '1:00');
  assert.equal(clock(3723), '1:02:03');
  assert.equal(clock(0), '0:00');
  assert.equal(clock(-3), '0:00');
  assert.equal(clock(NaN), '0:00');
  for (const s of [0, 7, 80, 80.5, 599.9, 3723.4]) assert.equal(parseClock(clock(s, true)), Math.round(s * 10) / 10);
});

// ------------------------------------------------------------------ the loop itself
test('makeLoop keeps a good stretch, swaps reversed marks and clamps to the song', () => {
  assert.deepEqual(makeLoop(80, 100, 240), { a: 80, b: 100 });
  assert.deepEqual(makeLoop(100, 80, 240), { a: 80, b: 100 });
  assert.deepEqual(makeLoop(-5, 30, 240), { a: 0, b: 30 });
  assert.deepEqual(makeLoop(200, 300, 240), { a: 200, b: 240 });
  assert.deepEqual(makeLoop(80, 100, NaN), { a: 80, b: 100 }); // length not known yet (a stream still loading)
});

test('makeLoop stretches a too-short loop to the minimum, inside the song', () => {
  assert.deepEqual(makeLoop(80, 80, 240), { a: 80, b: 80 + LOOP_MIN_S });
  assert.deepEqual(makeLoop(239.9, 240, 240), { a: 240 - LOOP_MIN_S, b: 240 });
  assert.equal(makeLoop(0, 0.1, 0.2), null); // a song shorter than the minimum loop
  assert.equal(makeLoop(NaN, 10, 240), null);
  assert.equal(makeLoop(5, Infinity, 240), null);
});

test('loopJump goes back to A just before B (the lead hides the seek), and from past B', () => {
  const L = { a: 80, b: 100 };
  assert.equal(loopJump(90, L), -1);
  assert.equal(loopJump(100 - LOOP_LEAD_S - 0.001, L), -1);
  assert.equal(loopJump(100 - LOOP_LEAD_S, L), 80);
  assert.equal(loopJump(100, L), 80);
  assert.equal(loopJump(150, L), 80); // seeked beyond B: the stretch wins
  assert.equal(loopJump(10, L), -1);  // before A: play on until B, then loop
  assert.equal(loopJump(99.9, L, 0.2), 80);
  assert.equal(loopJump(90, null), -1);
  assert.equal(loopJump(NaN, L), -1);
});

test('msToJump is wall time to the jump at the playback rate', () => {
  const L = { a: 80, b: 100 };
  assert.equal(msToJump(90, L, 1, 0), 10_000);
  assert.equal(msToJump(90, L, 2, 0), 5_000);
  assert.equal(Math.round(msToJump(99, L, 1, LOOP_LEAD_S)), 970);
  assert.equal(msToJump(120, L), 0); // already past B: now
  assert.equal(msToJump(90, L, 0, 0), 10_000); // a broken rate counts as 1
  assert.equal(msToJump(90, null), Infinity);
});

test('frac places marks on the bar', () => {
  assert.equal(frac(60, 240), 0.25);
  assert.equal(frac(300, 240), 1);
  assert.equal(frac(null, 240), 0);
  assert.equal(frac(60, 0), 0);
});

// ------------------------------------------------------------------ "Lembrar este trecho"
test('remembered loops round-trip and replace the old loop of the same song', () => {
  let list = readSaved(null);
  assert.deepEqual(list, []);
  list = withLoop(list, 42, { a: 80, b: 100 });
  list = withLoop(list, -1_234_567_890, { a: 5, b: 9.5 }); // internet songs have negative ids
  list = withLoop(list, 42, { a: 81, b: 99 });
  const back = readSaved(JSON.stringify(list));
  assert.deepEqual(savedLoop(back, 42), { a: 81, b: 99 });
  assert.deepEqual(savedLoop(back, -1_234_567_890), { a: 5, b: 9.5 });
  assert.equal(savedLoop(back, 7), null);
  assert.equal(back.filter((e) => e[0] === 42).length, 1);
});

test('forgetting a loop removes it, and the list keeps only the most recent songs', () => {
  let list = withLoop([], 1, { a: 1, b: 2 });
  list = withLoop(list, 1, null);
  assert.equal(savedLoop(list, 1), null);
  for (let i = 0; i < AB_CAP + 25; i++) list = withLoop(list, i + 100, { a: 1, b: 2 });
  assert.equal(list.length, AB_CAP);
  assert.equal(savedLoop(list, 100), null); // the oldest went first
  assert.ok(savedLoop(list, AB_CAP + 124));
});

test('broken storage reads as nothing remembered', () => {
  assert.deepEqual(readSaved('{not json'), []);
  assert.deepEqual(readSaved('{"a":1}'), []);
  assert.deepEqual(readSaved('[[1,5,2],[2,"x",3],[3,1,2],"junk"]'), [[3, 1, 2]]);
});

// ------------------------------------------------------------------ ids from other devices / Jam members
test('only real track ids can become part of an API path', () => {
  assert.equal(isTrackId(7), true);
  assert.equal(isTrackId('2147483647'), true);
  for (const bad of ['../auth/x', '1?x=1', '1/../me', '', '01', '-1', '1.5', 0, 1.5, 2 ** 31, NaN, null, undefined, true, [7], { id: 1 }])
    assert.equal(isTrackId(bad), false, String(bad));
});

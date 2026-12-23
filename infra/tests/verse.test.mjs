// The Verso visualizer's rules: node --test "infra/tests/*.test.mjs". Same cases as VerseLogicTest.kt on Android.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { fit, pieces, stageAt } from '../../apps/web/js/verse-logic.js';

const L = [{ t: 10000, text: 'um dois três' }, { t: 13000, text: '' }, { t: 13500, text: 'quatro' }, { t: 40000, text: 'cinco' }];

test('verse: breaks before, between and after, short blanks keep the verse', () => {
  assert.deepEqual(stageAt(L, 0), { kind: 'break', next: 0 });
  assert.deepEqual(stageAt(L, 9900), { kind: 'verse', i: 0 }); // comes in a little early
  assert.deepEqual(stageAt(L, 13200), { kind: 'verse', i: 0 });
  assert.deepEqual(stageAt(L, 14000), { kind: 'verse', i: 2 });
  assert.deepEqual(stageAt(L, 25000), { kind: 'break', next: 3 });
  assert.deepEqual(stageAt(L, 41000), { kind: 'verse', i: 3 });
  assert.deepEqual(stageAt(L, 60000), { kind: 'break', next: -1 });
  assert.deepEqual(stageAt([{ t: 0, text: '' }], 500), { kind: 'break', next: -1 });
});
test('verse: words share the line by length, in order, inside its time', () => {
  const p = pieces(L[0], L[1].t);
  assert.deepEqual(p.map((x) => x.text), ['um', 'dois', 'três']);
  assert.equal(p[0].t0, 10000); assert.ok(p.at(-1).t1 <= 13000);
  p.forEach((x, i) => { assert.ok(x.t1 > x.t0); if (i) assert.equal(x.t0, p[i - 1].t1); });
  const w = pieces({ t: 1000, text: 'a b', words: [{ t: 1000, text: 'a' }, { t: 1800, text: 'b' }] }, 5000);
  assert.deepEqual(w.map((x) => x.t0), [1000, 1800]); assert.equal(w[0].t1, 1800);
  assert.deepEqual(pieces({ t: 0, text: '東京 love' }, 4000).map((x) => [x.text, x.sp]), [['東', false], ['京', true], ['love', false]]);
});
test('verse: fits the box, keeps the order and uses the room', () => {
  const widths = [2, 1, 3, 2, 1.5, 2.5], spaces = widths.map(() => 0.25);
  for (const [w, h] of [[300, 900], [900, 300], [1600, 700]]) {
    const f = fit(widths, spaces, w, h, { lead: 1 });
    assert.deepEqual(f.rows.flat(), [0, 1, 2, 3, 4, 5]);
    assert.ok(f.width <= w + 0.5 && f.rows.length * f.size <= h + 0.5);
  }
  assert.ok(fit(widths, spaces, 300, 900).rows.length > fit(widths, spaces, 900, 300).rows.length);
  assert.equal(fit([1], [0], 1000, 1000, { max: 50 }).size, 50);
  assert.equal(fit([], [], 10, 10).size, 0);
});

// The styles must stay readable: the colours taken from covers (Capa) and the fixed palettes in skins.css.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { contrast, coverPaint, hexRgb } from '../../apps/web/js/play-math.js';

const ratio = (a, b) => contrast(hexRgb(a), hexRgb(b));

test('any cover colour gives a readable player and readable buttons on white', () => {
  for (let h = 0; h < 1; h += 1 / 36) for (const s of [0, 0.08, 0.3, 0.7, 1]) for (const l of [0.02, 0.2, 0.45, 0.6, 0.98]) {
    const { bg, on, ink, dim, lit } = coverPaint(h, s, l), at = `h${h.toFixed(2)} s${s} l${l}`;
    assert.ok(ratio(bg, on) >= 4.5, `${at}: ${on} on ${bg}`);
    assert.ok(ratio(ink, '#ffffff') >= 4.5, `${at}: white on ${ink}`);
    assert.ok(ratio(ink, '#f3f3f5') >= 4.5, `${at}: ${ink} on a card`);
    // the dark page: white on the player, the hue as text on black, dark text on a button
    assert.ok(ratio(dim, '#ffffff') >= 4.5, `${at}: white on ${dim}`);
    for (const p of ['#0d0d0f', '#222226']) assert.ok(ratio(lit, p) >= 4.5, `${at}: ${lit} on ${p}`);
  }
});

test('the palettes of Sintonia and Capa (light and dark) keep 4.5:1 for text', () => {
  const css = readFileSync(new URL('../../apps/web/skins.css', import.meta.url), 'utf8');
  for (const skin of ['sintonia', 'capa', 'capa"][data-side="ghoul']) {
    const rule = css.split(/\r?\n/).filter((l) => l.startsWith(`[data-skin="${skin}"] {`)).join(' ') || assert.fail(skin);
    const v = Object.fromEntries([...rule.matchAll(/--([\w-]+): (#[0-9a-f]{6})/g)].map((m) => [m[1], m[2]]));
    for (const ink of ['ink', 'ink-2', 'ink-3']) for (const bg of ['page', 'sheet', 'sheet-2'])
      assert.ok(ratio(v[ink], v[bg]) >= 4.5, `${skin}: --${ink} on --${bg} is ${ratio(v[ink], v[bg]).toFixed(2)}`);
  }
});

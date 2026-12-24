// The Kagune's body on made-up songs: it stays finite and in the picture, and it moves with the music. `node --test infra/tests/kagune.test.mjs`
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { ARMS, Body, SEG } from '../../apps/web/js/kagune-body.js';
import { Rhythm } from '../../apps/web/js/rhythm.js';
import { SR, song } from './songs.mjs';

const run = (s, each, fps = 60, aspect = 16 / 9) => {
  const r = new Rhythm(SR), b = new Body(); let a = 0;
  for (let i = 1; i <= Math.floor((s.sec - 0.7) * fps); i++) { const now = i / fps, e = Math.round(now * SR); r.push(s.x.subarray(a, e), now); a = e; r.tick(now - 0.05); b.step(r, 1 / fps, aspect); each?.(now, r, b); }
  return b;
};
const S = song({ bpm: 126, bars: 8 });

test('every point stays finite, in front of the camera and with a skin, on wide and tall screens', () => {
  for (const aspect of [16 / 9, 9 / 19.5]) run(S, (t, r, b) => { for (let i = 0; i < ARMS.length; i++) for (let k = 0; k <= SEG; k++) { const [x, y, z, w] = b.p[i].subarray(k * 4, k * 4 + 4); assert.ok(Number.isFinite(x + y + z + w) && w > 0 && z < 2.5, `${t} ${i} ${k}: ${x} ${y} ${z} ${w}`); } }, 60, aspect);
});

test('a kick sends light and flesh down the arms, and there is one for each', () => {
  let kicks = 0, waves = 0;
  run(S, (t, r, b) => { const n = b.waves.filter((w) => w.at < 0.06 && !w.snare).length; if (r.kicks > kicks) { kicks = r.kicks; if (n) waves++; } });
  assert.ok(kicks > 8, `${kicks} kicks`); assert.equal(waves, kicks);
});

test('it reaches further with music than in silence', () => {
  const reach = (b) => b.p.reduce((m, p) => m + Math.hypot(p[SEG * 4], p[SEG * 4 + 1]), 0) / ARMS.length;
  const loud = run(S), quiet = new Body(); for (let i = 0; i < 300; i++) quiet.step(new Rhythm(SR), 1 / 60, 16 / 9);
  assert.ok(reach(loud) > reach(quiet) * 1.15, `${reach(loud)} ${reach(quiet)}`);
});

test('the offline list has every file of the Kagune', () => {
  const sw = fs.readFileSync(new URL('../../apps/web/sw.js', import.meta.url), 'utf8');
  for (const f of ['kagune', 'kagune-body', 'kagune-glsl', 'kagune2d', 'rhythm']) assert.ok(sw.includes(`'/js/${f}.js'`), f);
});

test('the Android apps draw the same Kagune: shaders and arms', async () => {
  const G = await import('../../apps/web/js/kagune-glsl.js');
  for (const app of ['mobile', 'mobile-local']) {
    const read = (f) => fs.readFileSync(new URL(`../../apps/${app}/app/src/main/java/com/rizetune/app/${f}`, import.meta.url), 'utf8').replace(/\r\n/g, '\n');
    const kt = Object.fromEntries([...read('ui/KaguneGlsl.kt').matchAll(/const val (\w+) = """([\s\S]*?)"""/g)].map((m) => [m[1], m[2]]));
    assert.deepEqual(kt, { ...G }, app);
    const arms = [...read('ui/KaguneBody.kt').matchAll(/Arm\((-?\d+), ([\d.]+)f, ([\d.]+)f, (-?[\d.]+)f, (\d+), (\d+), ([\d.]+)f\)/g)].map((m) => m.slice(1).map(Number));
    assert.deepEqual(arms, ARMS.map((a) => [a.a, a.l, a.r, a.z, ...a.b, a.ph]), app);
  }
});
test('the two Android apps have the same visualizers', () => {
  for (const f of ['main/java/com/rizetune/app/playback/Rhythm.kt', 'main/java/com/rizetune/app/playback/Spectrum.kt', 'main/java/com/rizetune/app/ui/Visualizers.kt', 'main/java/com/rizetune/app/ui/Verse.kt', 'main/java/com/rizetune/app/ui/LyricTime.kt', 'test/java/com/rizetune/app/ui/LyricTimeTest.kt', 'main/java/com/rizetune/app/ui/theme/Look.kt', 'main/java/com/rizetune/app/ui/theme/Theme.kt', 'main/java/com/rizetune/app/ui/theme/Skins.kt', 'main/java/com/rizetune/app/ui/Skins.kt', 'main/java/com/rizetune/app/ui/VerseLogic.kt', 'test/java/com/rizetune/app/ui/VerseLogicTest.kt', 'main/java/com/rizetune/app/ui/KaguneBody.kt', 'main/java/com/rizetune/app/ui/KaguneGl.kt', 'test/java/com/rizetune/app/playback/RhythmTest.kt']) {
    const [a, b] = ['mobile', 'mobile-local'].map((d) => fs.readFileSync(new URL(`../../apps/${d}/app/src/${f}`, import.meta.url), 'utf8').replace(/\r\n/g, '\n'));
    assert.ok(a === b, f);
  }
});

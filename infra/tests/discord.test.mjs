// Synthetic tests for the Discord Rich Presence card builder: `node --test "infra/tests/*.test.mjs"`
import test from 'node:test';
import assert from 'node:assert/strict';
import { buildActivity, clip, LOGO, sameActivity, trackInfo } from '../../apps/web/js/discord-activity.js';

const NOW = 1_800_000_000_000;
const online = {
  id: -1_234_567_890, title: 'Unravel', durationMs: 238_000, online: true, remote: true,
  artist: { id: 1, name: 'TK from Ling tosite sigure' },
  album: { id: 0, title: 'Fantastic Magic', coverHash: 'url:https://cdn-images.dzcdn.net/images/cover/abc/1000x1000-000000-80-0-0.jpg' },
  ytUrl: 'https://www.youtube.com/watch?v=7aMOurgDB-o',
};
const local = { id: 42, title: 'Glassy Sky', durationMs: 300_000, artist: { name: 'Donna Burke' }, album: { title: 'Tokyo Ghoul OST', coverHash: 'a1b2c3' }, abs: 'C:\\Users\\someone\\Music\\glassy.flac' };

test('clip: Discord limits (2..128), ellipsis, no split emoji, control chars', () => {
  assert.equal(clip('  Unravel  '), 'Unravel');
  assert.equal(clip('A').length, 2);
  assert.equal(clip(''), null);
  assert.equal(clip(null), null);
  assert.equal(clip('a\u0000b\nc'), 'abc');
  const c = clip('x'.repeat(400));
  assert.equal(c.length, 128);
  assert.ok(c.endsWith('…'));
  const e = clip('\u{1F3B5}'.repeat(100));
  assert.ok(e.length <= 128);
  assert.ok(!/[\uD800-\uDBFF]…$/.test(e), 'a surrogate pair was cut in half');
});

test('trackInfo: only public data leaves the app', () => {
  const o = trackInfo(online);
  assert.equal(o.cover, 'https://cdn-images.dzcdn.net/images/cover/abc/1000x1000-000000-80-0-0.jpg');
  assert.equal(o.url, online.ytUrl);
  assert.equal(o.artist, 'TK from Ling tosite sigure');
  const l = trackInfo(local);
  assert.equal(l.cover, null, 'a local cover hash is not a public image');
  assert.equal(l.url, null);
  assert.ok(!JSON.stringify(l).includes('Users'), 'file path leaked');
  assert.equal(trackInfo({ ...online, album: { title: 'Da internet', coverHash: null } }).album, null);
  assert.equal(trackInfo({ ...online, ytUrl: 'http://www.youtube.com/watch?v=x' }).url, null);
  assert.equal(trackInfo({ ...online, album: { coverHash: 'url:http://insecure.example/c.jpg' } }).cover, null);
  assert.equal(trackInfo({ title: 'Solo', artistName: 'Flat', albumTitle: 'Lib' }).album, 'Lib');
  assert.equal(trackInfo(null), null);
});

test('playing: Listening card with progress bar, cover, album and YouTube button', () => {
  const a = buildActivity(trackInfo(online), { playing: true, positionMs: 60_000, now: NOW });
  assert.equal(a.type, 2);
  assert.equal(a.details, 'Unravel');
  assert.equal(a.state, 'por TK from Ling tosite sigure');
  assert.deepEqual(a.timestamps, { start: NOW - 60_000, end: NOW - 60_000 + 238_000 });
  assert.equal(a.assets.large_image, trackInfo(online).cover);
  assert.equal(a.assets.large_text, 'Fantastic Magic');
  assert.equal(a.assets.small_image, LOGO);
  assert.deepEqual(a.buttons, [{ label: 'Ouvir no YouTube', url: online.ytUrl }]);
});

test('local song: app logo, no button, no path', () => {
  const a = buildActivity(trackInfo(local), { playing: true, positionMs: 0, now: NOW });
  assert.deepEqual(a.assets, { large_image: LOGO, large_text: 'Tokyo Ghoul OST' });
  assert.equal(a.buttons, undefined);
  assert.ok(!JSON.stringify(a).includes('glassy.flac'));
});

test('playback speed scales the bar; unknown length shows elapsed only', () => {
  const a = buildActivity({ title: 'x y', durationMs: 200_000 }, { playing: true, positionMs: 50_000, rate: 1.25, now: NOW });
  assert.equal(a.timestamps.start, NOW - 40_000);
  assert.equal(a.timestamps.end, NOW - 40_000 + 160_000);
  const live = buildActivity({ title: 'Rádio', durationMs: 0 }, { playing: true, positionMs: 5_000, now: NOW });
  assert.deepEqual(live.timestamps, { start: NOW - 5_000 });
});

test('paused: no timestamps and "Pausado", or nothing when hidden', () => {
  const p = buildActivity(trackInfo(local), { playing: false, positionMs: 90_000, now: NOW });
  assert.equal(p.timestamps, undefined);
  assert.equal(p.state, 'Pausado · por Donna Burke');
  assert.equal(buildActivity(trackInfo(local), { playing: false }, { hidePaused: true }), null);
  assert.ok(buildActivity(trackInfo(local), { playing: true, now: NOW }, { hidePaused: true }));
  assert.equal(buildActivity({ title: 'Só título' }, { playing: false }).state, 'Pausado');
});

test('no title, no card; long strings are truncated', () => {
  assert.equal(buildActivity(null, { playing: true }), null);
  assert.equal(buildActivity({ title: '   ' }, { playing: true }), null);
  const a = buildActivity({ title: 'T'.repeat(300), artist: 'A'.repeat(300), album: 'B'.repeat(300) }, { playing: true, now: NOW });
  for (const s of [a.details, a.state, a.assets.large_text]) assert.ok(s.length <= 128);
});

test('sameActivity ignores timing jitter but not real changes', () => {
  const a = buildActivity(trackInfo(online), { playing: true, positionMs: 60_000, now: NOW });
  const b = buildActivity(trackInfo(online), { playing: true, positionMs: 60_400, now: NOW + 1000 });
  assert.ok(sameActivity(a, b));
  const seek = buildActivity(trackInfo(online), { playing: true, positionMs: 120_000, now: NOW });
  assert.ok(!sameActivity(a, seek));
  const paused = buildActivity(trackInfo(online), { playing: false, now: NOW });
  assert.ok(!sameActivity(a, paused));
  assert.ok(sameActivity(null, null));
  assert.ok(!sameActivity(a, null));
});

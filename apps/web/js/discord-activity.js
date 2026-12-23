// Discord Rich Presence: the "Ouvindo" card built from the current song. Pure functions (no DOM, no Tauri),
// tested by infra/tests/discord.test.mjs. The desktop app re-checks everything in src-tauri/src/discord.rs.
// Only the title, artist, album, a public https cover, a public YouTube link and the timing ever leave here:
// never a file path or a server address.

import { tr } from './i18n.js';

export const LIMIT = 128; // details / state / large_text (UTF-16 units, like Discord)
export const LOGO = 'rizetune'; // Rich Presence art asset of the Discord application (packages/brand/icon-1024.png)
const IMAGE_MAX = 256;
const PLACEHOLDER_ALBUM = tr('Da internet'); // album name local/online.js gives songs that have none

/** Discord's text limits: 2..max chars. Long text ends in "…" (never splitting an emoji); 1 char gets padded. */
export function clip(s, max = LIMIT) {
  // eslint-disable-next-line no-control-regex
  const t = String(s ?? '').replace(/[\u0000-\u001f\u007f]/g, '').trim();
  if (!t) return null;
  let out = t;
  if (t.length > max) {
    out = '';
    for (const ch of t) { if (out.length + ch.length > max - 1) break; out += ch; }
    out = out.trimEnd() + '…';
  }
  while (out.length < 2) out += '​';
  return out;
}

export const isHttps = (u, max = 512) => typeof u === 'string' && u.length <= max && /^https:\/\/[^\s/]+\.[^\s]+$/.test(u);
const YT = /^https:\/\/(?:(?:www|m|music)\.)?(?:youtube\.com\/watch\?|youtu\.be\/)/;

/** Track object of either edition (server DTO, local library, online song) → what may be shown on Discord. */
export function trackInfo(t) {
  if (!t?.title) return null;
  const album = t.album?.title ?? t.albumTitle ?? null;
  const hash = t.album?.coverHash ?? '';
  // only online songs carry a public cover ('url:https://…'); local and server covers stay private
  const cover = typeof hash === 'string' && hash.startsWith('url:') && isHttps(hash.slice(4), IMAGE_MAX) ? hash.slice(4) : null;
  return {
    title: t.title,
    artist: t.artist?.name ?? t.artistName ?? null,
    album: t.online && album === PLACEHOLDER_ALBUM ? null : album,
    cover,
    url: t.online && YT.test(t.ytUrl ?? '') ? t.ytUrl : null,
    durationMs: t.durationMs || 0,
  };
}

/**
 * The Discord activity for a song, or null (= clear it).
 * @param info  trackInfo() + { durationMs } (the real length, when the player knows it)
 * @param play  { playing, positionMs, rate, now }  rate: playback speed (the bar runs faster at 1.25x)
 * @param opts  { hidePaused }
 */
export function buildActivity(info, { playing = false, positionMs = 0, rate = 1, now = Date.now() } = {}, { hidePaused = false } = {}) {
  const details = clip(info?.title);
  if (!details) return null;
  if (!playing && hidePaused) return null;
  const who = info.artist && info.artist !== '—' ? tr`por ${info.artist}` : info.album || '';
  const a = { type: 2, details };
  const state = clip(playing ? who : who ? tr`Pausado · ${who}` : tr('Pausado'));
  if (state) a.state = state;
  if (playing) {
    const r = rate > 0 && isFinite(rate) ? rate : 1;
    const start = Math.round(now - Math.max(0, positionMs) / r);
    a.timestamps = { start };
    if (info.durationMs > 0 && info.durationMs >= positionMs) a.timestamps.end = Math.round(start + info.durationMs / r);
  }
  const album = clip(info.album);
  a.assets = info.cover && isHttps(info.cover, IMAGE_MAX)
    ? { large_image: info.cover, ...(album && { large_text: album }), small_image: LOGO, small_text: 'RizeTune' }
    : { large_image: LOGO, ...(album && { large_text: album }) };
  if (info.url && isHttps(info.url) && YT.test(info.url)) a.buttons = [{ label: tr('Ouvir no YouTube'), url: info.url }];
  return a;
}

/** Same card as before, give or take a timing jitter: no need to bother Discord again. */
export function sameActivity(a, b, slackMs = 1500) {
  if (!a || !b) return a === b;
  const ta = a.timestamps ?? {}, tb = b.timestamps ?? {};
  const near = (x, y) => (x == null && y == null) || (x != null && y != null && Math.abs(x - y) <= slackMs);
  if (!near(ta.start, tb.start) || !near(ta.end, tb.end)) return false;
  const strip = (o) => JSON.stringify({ ...o, timestamps: undefined });
  return strip(a) === strip(b);
}

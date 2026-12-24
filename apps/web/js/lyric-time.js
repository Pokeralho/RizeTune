// When a lyric line lights up: the clock of what is heard, plus the user's own correction (pure, unit-tested in
// infra/tests/lyric-time.test.mjs). A correction is for every song (headphones that play late) or for one (lyrics timed
// for another edit); the two add up. Above 0 = the lyrics come earlier.
export const TIME_KEY = 'rt_lyric_time';
export const STEP_MS = 250, MAX_MS = 300000, CAP = 500;
const clean = (v) => (Number.isFinite(v) ? Math.max(-MAX_MS, Math.min(MAX_MS, Math.round(v))) : 0);

/** The stored corrections from their JSON: { all: ms, by: [[trackId, ms], …] }, oldest first; anything broken reads as none. */
export function readTimes(raw) {
  try {
    const j = JSON.parse(raw || '{}');
    return { all: clean(j?.all), by: (Array.isArray(j?.by) ? j.by : []).filter((e) => Array.isArray(e) && Number.isFinite(e[0]) && clean(e[1])).map(([id, v]) => [id, clean(v)]) };
  } catch { return { all: 0, by: [] }; }
}
export const ownTime = (times, id) => times.by.find((e) => e[0] === id)?.[1] ?? 0;
/** What to add to the clock of the song `id`. */
export const shiftOf = (times, id) => times.all + ownTime(times, id);
/** A copy with a new correction: for every song (`id` null) or for one. The latest CAP songs are kept. */
export function withTime(times, id, value) {
  const v = clean(value);
  if (id == null) return { all: v, by: times.by };
  const by = times.by.filter((e) => e[0] !== id);
  if (v) by.push([id, v]);
  return { all: times.all, by: by.slice(-CAP) };
}
/** A copy where the line that starts at `lineMs` is the one being sung now, with the lyrics' clock at `nowMs`. */
export const tapTime = (times, id, lineMs, nowMs) => withTime(times, id, Math.round((ownTime(times, id) + lineMs - nowMs) / 50) * 50);
/** Song position (ms) that is reaching the ears: what the player reads minus the sound still on its way (`late`, seconds). */
export const heardMs = (ms, late, rate = 1) => ms - Math.max(0, Math.min(1.5, late || 0)) * 1000 * (rate > 0 ? rate : 1);
/** "+0,5 s", "0 s", "−1,25 s". */
export const showTime = (v, lang = 'pt-BR') => `${v > 0 ? '+' : v < 0 ? '−' : ''}${(Math.abs(v) / 1000).toLocaleString(lang, { maximumFractionDigits: 2 })} s`;

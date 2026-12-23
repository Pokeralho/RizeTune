// Início: personal recommendations from real listening signals. Pure (no DOM, no network): the same code runs in the
// Local edition, the server edition and `node --test`.
//
// Inputs (both editions expose them):
//   tracks  — library DTOs { id, title, durationMs, genre, artist: { id, name }, album: { id, title, coverHash } }
//   events  — play history [trackId, startedAtMs, playedMs, completed 0|1, skipped 0|1] (/api/me/history)
//   likes   — Set of liked track ids;  grades — Map id → 1..6
// Every shelf is built from those signals only; a shelf without enough real data is left out, never padded.
import { tr } from './i18n.js';
import { mulberry32, seedOf, smartOrder } from './smartshuffle.js';

export const DAY = 86400e3;
export const DAYPARTS = [
  { key: 'madrugada', from: 0, to: 6, title: tr('Sua madrugada'), sub: tr('O que você costuma ouvir de madrugada') },
  { key: 'manha', from: 6, to: 12, title: tr('Sua manhã'), sub: tr('O que você costuma ouvir de manhã') },
  { key: 'tarde', from: 12, to: 18, title: tr('Sua tarde'), sub: tr('O que você costuma ouvir à tarde') },
  { key: 'noite', from: 18, to: 24, title: tr('Sua noite'), sub: tr('O que você costuma ouvir à noite') },
];
export const daypartOf = (hour) => DAYPARTS.findIndex((p) => hour >= p.from && hour < p.to);
const SESSION_GAP = 45 * 60e3;

/** How much of a play counted: finished = 1, otherwise the share of the song that was heard. */
function heard(ms, done, durMs) {
  if (done) return 1;
  if (durMs > 0) return Math.max(0, Math.min(1, ms / durMs));
  return ms >= 120e3 ? 0.8 : ms / 150e3;
}

/** Per-track listening stats from the raw history. */
export function trackStats(events, durOf = () => 0, { now = Date.now(), hourOf = (at) => new Date(at).getHours() } = {}) {
  const m = new Map();
  for (const [id, at, ms, done, skip] of events) {
    let s = m.get(id);
    if (!s) m.set(id, (s = { n: 0, comp: 0, skip: 0, ms: 0, first: at, last: at, n7: 0, n30: 0, hot: 0, parts: [0, 0, 0, 0] }));
    const c = heard(ms, done, durOf(id));
    s.n++; s.comp += c; s.ms += ms;
    if (skip) s.skip++;
    if (at < s.first) s.first = at;
    if (at > s.last) s.last = at;
    const age = now - at;
    if (age < 7 * DAY) s.n7++;
    if (age < 30 * DAY) s.n30++;
    if (age < 90 * DAY && !skip) s.hot += c * Math.pow(0.5, age / (30 * DAY)); // decayed "really listened" score
    s.parts[daypartOf(hourOf(at))]++;
  }
  return m;
}

/** Long-term taste for one song (roughly -2..6): plays that were heard through, likes and grades; skips count against. */
export function affinity(s, liked = false, grade = 0) {
  let a = 0;
  if (s?.n) {
    const compl = (s.comp + 1) / (s.n + 2), skipR = s.skip / s.n;
    a += Math.log1p(s.n) * (0.4 + compl) - 1.2 * skipR * Math.min(1, s.n / 3);
  }
  if (liked) a += 1.5;
  if (grade) a += (grade - 2.5) * 0.6;
  return a;
}

/**
 * Weight for Smart Shuffle (1 = neutral): grades, likes and completion pull a song forward; skips and "you just heard
 * this" (recency fatigue) push it back, so a session doesn't replay yesterday's.
 */
export function shuffleWeight(s, liked = false, grade = 0, now = Date.now()) {
  let w = 1;
  if (grade) w *= 0.55 + 0.25 * grade; // 1 → 0.8 … 6 → 2.05
  if (liked) w *= 1.4;
  if (s?.n) {
    const compl = (s.comp + 1) / (s.n + 2), skipR = s.skip / s.n;
    w *= 0.7 + 0.6 * compl;
    w *= 1 - 0.65 * skipR * Math.min(1, s.n / 2);
    w *= 1 - 0.7 * Math.exp(-Math.max(0, now - s.last) / (0.75 * DAY)); // heard an hour ago → about a third
    if (s.n7 >= 6) w *= 0.75; // on heavy rotation this week
  }
  return Math.max(0.05, w);
}

const genresOf = (g) => String(g ?? '').toLowerCase().split(/\s*[/;,|]\s*/).map((x) => x.trim()).filter(Boolean);

/** Everything the shelves need, computed once. */
export function buildTaste({ tracks, events = [], likes = new Set(), grades = new Map(), now = Date.now(), hourOf } = {}) {
  const byId = new Map(tracks.map((t) => [t.id, t]));
  const ev = events.filter((e) => byId.has(e[0])).sort((a, b) => a[1] - b[1]);
  const stats = trackStats(ev, (id) => byId.get(id)?.durationMs || 0, { now, hourOf });
  const aff = new Map(tracks.map((t) => [t.id, affinity(stats.get(t.id), likes.has(t.id), grades.get(t.id) ?? 0)]));
  // artists: taste, songs, genres
  const artists = new Map();
  for (const t of tracks) {
    const k = t.artist.id;
    const a = artists.get(k) ?? artists.set(k, { id: k, name: t.artist.name, tracks: [], genres: new Set(), aff: 0, n14: 0, plays: 0, skips: 0 }).get(k);
    a.tracks.push(t);
    genresOf(t.genre).forEach((g) => a.genres.add(g));
    const x = aff.get(t.id);
    if (x > 0) a.aff += x;
    const s = stats.get(t.id);
    if (s) { a.plays += s.n; a.skips += s.skip; }
  }
  for (const [id, at] of ev) if (now - at < 14 * DAY) artists.get(byId.get(id).artist.id).n14++;
  // co-listening: two artists heard one after the other in the same session
  const co = new Map();
  for (let i = 1; i < ev.length; i++) {
    if (ev[i][1] - ev[i - 1][1] > SESSION_GAP) continue;
    const a = byId.get(ev[i - 1][0]).artist.id, b = byId.get(ev[i][0]).artist.id;
    if (a === b) continue;
    const k = a < b ? `${a}|${b}` : `${b}|${a}`;
    co.set(k, (co.get(k) ?? 0) + 1);
  }
  const sim = (a, b) => {
    if (a === b) return 1;
    const A = artists.get(a), B = artists.get(b);
    if (!A || !B) return 0;
    let inter = 0;
    for (const g of A.genres) if (B.genres.has(g)) inter++;
    const uni = A.genres.size + B.genres.size - inter;
    const c = co.get(a < b ? `${a}|${b}` : `${b}|${a}`) ?? 0;
    return 0.55 * (uni ? inter / uni : 0) + 0.45 * Math.min(1, c / 3);
  };
  return { tracks, byId, events: ev, stats, aff, artists, sim, likes, grades, now };
}

// ------------------------------------------------------------------------------------------------ shelves
const skipsALot = (s) => s && s.n >= 3 && s.skip / s.n > 0.6;
const skippedArtist = (a) => a.plays >= 3 && a.skips / a.plays > 0.6;
/** Keep at most `per` songs per artist, in order. */
function capPerArtist(list, per) {
  const c = new Map();
  return list.filter((t) => { const n = c.get(t.artist.id) ?? 0; c.set(t.artist.id, n + 1); return n < per; });
}
const names = (list) => (list.length <= 1 ? list.join('') : tr`${list.slice(0, -1).join(', ')} e ${list.at(-1)}`);

/** "Continue de onde parou": the songs you played in the last two weeks, newest first (a song you just skipped is left out). */
export function continueListening(T, n = 12) {
  const seen = new Set(), out = [];
  for (let i = T.events.length - 1; i >= 0 && out.length < n; i--) {
    const [id, at, , , skip] = T.events[i];
    if (T.now - at > 14 * DAY) break;
    if (!seen.has(id)) { seen.add(id); if (!skip) out.push(T.byId.get(id)); }
  }
  return out;
}

/** "Suas mais tocadas": the last 90 days, weighted by how much was really heard and how recently. */
export function mostPlayed(T, n = 20) {
  return [...T.stats.entries()].filter(([, s]) => s.n >= 2 && s.hot > 0 && !skipsALot(s))
    .sort((a, b) => b[1].hot - a[1].hot).slice(0, n).map(([id]) => T.byId.get(id));
}

/** "Redescubra": songs you loved (liked, graded high or played through many times) that you haven't heard in a month. */
export function rediscover(T, rng, n = 16, exclude = new Set()) {
  const out = [];
  for (const t of T.tracks) {
    if (exclude.has(t.id)) continue;
    const s = T.stats.get(t.id), g = T.grades.get(t.id) ?? 0;
    const loved = T.likes.has(t.id) || g >= 4 || (s && s.n >= 3 && s.comp / s.n >= 0.6 && s.skip / s.n < 0.3);
    if (!loved || (s && T.now - s.last < 30 * DAY) || g === 1 || g === 2) continue;
    out.push([t, T.aff.get(t.id) + rng() * 0.6]);
  }
  return capPerArtist(out.sort((a, b) => b[1] - a[1]).map((x) => x[0]), 3).slice(0, n);
}

/** "Notas altas": your best-graded songs, the ones heard least recently first. */
export function highGrades(T, n = 20) {
  return T.tracks.filter((t) => (T.grades.get(t.id) ?? 0) >= 4)
    .sort((a, b) => T.grades.get(b.id) - T.grades.get(a.id) || (T.stats.get(a.id)?.last ?? 0) - (T.stats.get(b.id)?.last ?? 0))
    .slice(0, n);
}

/** Artists by taste (affinity of their songs). */
export const topArtists = (T, n = 8) => [...T.artists.values()].filter((a) => a.aff > 0).sort((a, b) => b.aff - a.aff).slice(0, n);

/** Artists most like `id` among the library (genre tags + heard in the same sessions). */
export function similarArtists(T, id, min = 0.12) {
  return [...T.artists.values()].filter((a) => a.id !== id).map((a) => [a, T.sim(id, a.id)]).filter(([, s]) => s >= min).sort((a, b) => b[1] - a[1]);
}

/** Order a list of songs with Smart Shuffle (taste weights, artists spread out). */
function shuffled(T, list, rng) {
  const items = list.map((t) => ({ artist: t.artist.id, w: shuffleWeight(T.stats.get(t.id), T.likes.has(t.id), T.grades.get(t.id) ?? 0, T.now) }));
  return smartOrder(items, { rng }).map((i) => list[i]);
}

/** "Feito para você": daily mixes, each around one of your favourite artists and the ones that sound like them. */
export function dailyMixes(T, rng, { max = 4, size = 30 } = {}) {
  const mixes = [], used = new Set();
  for (const seed of topArtists(T, 12)) {
    if (mixes.length >= max) break;
    if (used.has(seed.id)) continue;
    if (skippedArtist(seed)) continue;
    const near = similarArtists(T, seed.id, 0.15).filter(([a]) => !skippedArtist(a)).slice(0, 5);
    const members = [seed, ...near.map(([a]) => a)];
    const simOf = new Map([[seed.id, 1], ...near.map(([a, s]) => [a.id, s])]);
    const pool = members.flatMap((a) => a.tracks).filter((t) => !skipsALot(T.stats.get(t.id)) && (T.grades.get(t.id) ?? 0) !== 1)
      .map((t) => [t, simOf.get(t.artist.id) + 0.35 * Math.tanh(T.aff.get(t.id) / 3) + (T.stats.has(t.id) ? 0 : 0.2) + rng() * 0.4])
      .sort((a, b) => b[1] - a[1]).map((x) => x[0]);
    const list = capPerArtist(pool, Math.max(4, Math.ceil(size * 0.4))).slice(0, size);
    if (list.length < 6) continue;
    members.slice(0, 3).forEach((a) => used.add(a.id));
    const shown = members.filter((a) => list.some((t) => t.artist.id === a.id)).slice(0, 3).map((a) => a.name);
    mixes.push({ key: `mix-${seed.id}`, title: tr`Mix de ${seed.name}`, sub: names(shown), tracks: shuffled(T, list, rng) });
  }
  return mixes;
}

/** Time-of-day mix: what you usually play at this hour. */
export function daypartMix(T, hour, rng, size = 25) {
  const p = daypartOf(hour), part = DAYPARTS[p];
  const list = [...T.stats.entries()].filter(([, s]) => !skipsALot(s) && (s.parts[p] >= 2 || (s.parts[p] >= 1 && s.parts[p] / s.n >= 0.5)))
    .map(([id, s]) => [T.byId.get(id), s.parts[p] + 0.5 * T.aff.get(id) + rng() * 0.5]).sort((a, b) => b[1] - a[1]).map((x) => x[0]).slice(0, size);
  if (list.length < 5) return null;
  return { key: `part-${part.key}`, title: part.title, sub: part.sub, tracks: shuffled(T, list, rng), daypart: part.key };
}

/** "Parecido com <artista>": a recent favourite (rotates daily) and songs of the artists closest to it. */
export function similarTo(T, rng, n = 16) {
  const recent = [...T.artists.values()].filter((a) => a.n14 > 0 && a.aff > 0 && !skippedArtist(a)).sort((a, b) => b.n14 - a.n14).slice(0, 3);
  if (!recent.length) return null;
  const seed = recent[Math.floor(rng() * recent.length)];
  const near = similarArtists(T, seed.id, 0.1);
  const items = capPerArtist(near.flatMap(([a, s]) => a.tracks.map((t) => [t, s + 0.3 * Math.tanh(T.aff.get(t.id) / 3) + (T.stats.has(t.id) ? 0 : 0.25) + rng() * 0.2]))
    .filter(([t]) => !skipsALot(T.stats.get(t.id))).sort((a, b) => b[1] - a[1]).map((x) => x[0]), 4).slice(0, n);
  return { artist: { id: seed.id, name: seed.name }, items };
}

/** "Ainda sem play": songs in your library you never played, from artists you like or that sound like them. */
export function unheard(T, rng, n = 16) {
  if (T.events.length < 10) return [];
  const fav = topArtists(T, 5);
  if (!fav.length) return [];
  const score = (t) => {
    const a = T.artists.get(t.artist.id);
    return Math.tanh(a.aff / 4) + Math.max(...fav.map((f) => T.sim(f.id, t.artist.id))) * 0.8 + rng() * 0.3;
  };
  const list = T.tracks.filter((t) => !T.stats.has(t.id) && !T.likes.has(t.id) && !T.grades.has(t.id) && !skippedArtist(T.artists.get(t.artist.id))).map((t) => [t, score(t)]).filter(([, s]) => s > 0.35).sort((a, b) => b[1] - a[1]).map((x) => x[0]);
  return capPerArtist(list, 2).slice(0, n);
}

// ------------------------------------------------------------------------------------------------ what the user saved
const mainName = (s) => String(s ?? '').split(/\s*,\s*|\s+(?:feat\.?|ft\.?)\s+/i)[0].trim();
/** Artists of the saved songs (playlists, likes), most saved first: [{ name, w: 0..1, tracks }]. */
export function savedArtists(saved) {
  const m = new Map();
  for (const t of saved) {
    const name = mainName(t.artist?.name), k = name.toLowerCase();
    if (!k || k === '—') continue;
    (m.get(k) ?? m.set(k, { name, tracks: [] }).get(k)).tracks.push(t);
  }
  const l = [...m.values()].sort((a, b) => b.tracks.length - a.tracks.length), top = l[0]?.tracks.length || 1;
  return l.map((a) => ({ ...a, w: Math.sqrt(a.tracks.length / top) })); // softened: one artist with a hundred songs isn't the only one
}
/** Mixes out of a big playlist, before there are enough plays for the real ones: each starts from one artist and goes on
 *  with the ones saved around it (people save by mood, so neighbours in a playlist belong together). */
export function savedMixes(saved, rng, n = 6, size = 30) {
  const at = new Map(saved.map((t, i) => [t.id, i]));
  return savedArtists(saved).filter((a) => a.tracks.length >= 3).slice(0, n).map((a) => {
    const own = new Set(a.tracks.map((t) => t.id)), near = new Map();
    for (const t of a.tracks) for (let d = -4; d <= 4; d++) { const x = saved[at.get(t.id) + d]; if (x && !own.has(x.id)) near.set(x.id, x); }
    const pick = (l, k) => l.map((t) => [rng(), t]).sort((x, y) => x[0] - y[0]).slice(0, k).map((x) => x[1]);
    const mine = pick(a.tracks, Math.ceil(size / 2)), others = pick(capPerArtist([...near.values()], 3), size - mine.length);
    const tracks = [];
    while (mine.length || others.length) { if (mine.length) tracks.push(mine.shift()); if (others.length) tracks.push(others.shift()); }
    const with_ = [...new Set(tracks.map((t) => mainName(t.artist.name)))].filter((x) => x.toLowerCase() !== a.name.toLowerCase()).slice(0, 2);
    return { title: a.name, sub: with_.length ? tr`Com ${names(with_)}` : tr('Do que você salvou'), tracks };
  });
}

/**
 * The whole home page: an ordered list of shelves (only the ones with enough real data).
 * @returns {{ firstRun: boolean, taste, shelves: { key, title, sub?, kind: 'tracks'|'mixes', items }[], similarSeed?, favourites }}
 */
export function buildHome({ saved = [], ...input }, { hour = new Date().getHours(), day = new Date().toISOString().slice(0, 10) } = {}) {
  const T = buildTaste(input);
  const rng = mulberry32(seedOf(`${day}|${T.tracks.length}`)); // stable for the day, new mixes tomorrow
  const shelves = [];
  const firstRun = T.events.length < 3 && !T.likes.size && !T.grades.size && saved.length < 10;
  const cont = continueListening(T);
  if (cont.length) shelves.push({ key: 'continue', title: tr('Continue de onde parou'), kind: 'tracks', items: cont });
  const mixes = [daypartMix(T, hour, rng), ...dailyMixes(T, rng)].filter(Boolean);
  if (mixes.length) shelves.push({ key: 'mixes', title: tr('Feito para você'), sub: tr('Mixes do seu gosto, renovados todo dia'), kind: 'mixes', items: mixes });
  const fromSaved = mixes.length < 3 ? savedMixes(saved, rng) : [];
  if (fromSaved.length) shelves.push({ key: 'saved', title: tr('Das suas playlists'), sub: tr('Mixes dos artistas que você mais salvou'), kind: 'mixes', items: fromSaved });
  const top = mostPlayed(T);
  if (top.length >= 3) shelves.push({ key: 'top', title: tr('Suas mais tocadas'), sub: tr('Últimos 90 dias'), kind: 'tracks', items: top });
  const sim = similarTo(T, rng);
  if (sim && sim.items.length >= 4) shelves.push({ key: 'similar', title: tr`Parecido com ${sim.artist.name}`, sub: tr('Do seu acervo, perto do que você tem ouvido'), kind: 'tracks', items: sim.items });
  const redis = rediscover(T, rng, 16, new Set(cont.map((t) => t.id)));
  if (redis.length >= 3) shelves.push({ key: 'rediscover', title: tr('Redescubra'), sub: tr('Você amava, faz um mês que não toca'), kind: 'tracks', items: redis });
  const high = highGrades(T);
  if (high.length >= 3) shelves.push({ key: 'grades', title: tr('Notas altas'), kind: 'tracks', items: high });
  const fresh = unheard(T, rng);
  if (fresh.length >= 4) shelves.push({ key: 'unheard', title: tr('Ainda sem play'), sub: tr('Do seu acervo, com a sua cara'), kind: 'tracks', items: fresh });
  return { firstRun, taste: T, shelves, similarSeed: sim?.artist ?? null, favourites: topArtists(T, 6).map((a) => a.name) };
}

/**
 * Songs to slip into a Smart Shuffle of `context` (the "+ sugestões"): library songs that are not in the context, close to
 * its artists, weighted by taste, never the ones you skip or just heard.
 */
export function suggestionsFor(T, context, rng = Math.random, n = 12) {
  const inCtx = new Set(context.map((t) => t.id));
  const ctxArtists = [...new Set(context.map((t) => t.artist.id))].slice(0, 60);
  if (!ctxArtists.length) return [];
  const near = new Map();
  for (const a of T.artists.values()) {
    if (skippedArtist(a)) continue;
    let best = 0;
    for (const c of ctxArtists) { const s = c === a.id ? 0.6 : T.sim(c, a.id); if (s > best) best = s; }
    if (best >= 0.15) near.set(a.id, best);
  }
  const list = [];
  for (const [id, s] of near) for (const t of T.artists.get(id).tracks) {
    if (inCtx.has(t.id)) continue;
    const st = T.stats.get(t.id), g = T.grades.get(t.id) ?? 0;
    if (skipsALot(st) || g === 1 || (st && T.now - st.last < 2 * DAY)) continue;
    list.push([t, s + 0.3 * Math.tanh(T.aff.get(t.id) / 3) + rng() * 0.3]);
  }
  return capPerArtist(list.sort((a, b) => b[1] - a[1]).map((x) => x[0]), 2).slice(0, n);
}

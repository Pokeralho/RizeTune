// Smart Shuffle: a taste-weighted, artist-spreading shuffle. Pure (no DOM, no network) so it runs the same in both
// editions and in `node --test`.
//
//  1. Balanced spread: each artist's songs are laid out evenly across the list with a random offset and a little
//     jitter (a "merge" shuffle), so a big artist doesn't come in clumps the way it can with Fisher–Yates.
//  2. Taste pull: heavier songs (grades, likes, completion; light on skips and on what you just heard) move forward,
//     so the start of a session leans on what you love without ever dropping anything.
//  3. Spacing pass: never the same artist twice in a row when the list allows it, and when it doesn't (one artist
//     dominates), the unavoidable repeats are spread into even runs.

/** Small seeded PRNG (mulberry32): deterministic shuffles for tests and a stable daily home. */
export function mulberry32(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
/** FNV-1a hash of a string → 32-bit seed. */
export function seedOf(s) {
  let h = 0x811c9dc5;
  for (let i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 0x01000193); }
  return h >>> 0;
}

const LOOKAHEAD = 40; // how far down the taste ranking the spacing pass may reach for variety

/**
 * Order a list of songs.
 * @param {{ artist: string|number, w?: number }[]} items  artist key and taste weight (> 0, 1 = neutral)
 * @param {{ rng?: () => number, first?: number, pull?: number }} opts  first = index that must open the list (-1: free)
 * @returns {number[]} a permutation of the item indices
 */
export function smartOrder(items, { rng = Math.random, first = -1, pull = 0.35 } = {}) {
  const n = items.length;
  if (!n) return [];
  if (!(first >= 0 && first < n)) first = -1;
  const w = items.map((it) => (it.w > 0 && isFinite(it.w) ? it.w : 1));

  // 1. balanced spread per artist; inside an artist, heavier songs take the earlier slots (Efraimidis–Spirakis keys)
  const groups = new Map();
  items.forEach((it, i) => { if (i !== first) (groups.get(it.artist) ?? groups.set(it.artist, []).get(it.artist)).push(i); });
  const key = new Float64Array(n);
  for (const idx of groups.values()) {
    const ord = idx.map((i) => [i, Math.log(Math.max(rng(), 1e-12)) / w[i]]).sort((a, b) => b[1] - a[1]).map((x) => x[0]);
    const gap = 1 / ord.length, off = rng() * gap;
    ord.forEach((i, j) => { key[i] = off + j * gap + (rng() - 0.5) * gap * 0.2; });
  }
  // 2. taste pull: log-weight, capped, shifts a song by up to `pull` of the list
  const LOG4 = Math.log(4);
  for (let i = 0; i < n; i++) key[i] -= pull * Math.max(-1, Math.min(1, Math.log(w[i]) / LOG4));
  const prio = [...groups.values()].flat().sort((a, b) => key[a] - key[b]);

  // 3. spacing pass
  return arrange(prio, items.map((it) => it.artist), first);
}

/** Greedy arrangement of a priority list: keeps the ranking, but never puts an artist next to itself when avoidable. */
export function arrange(prio, artistOf, first = -1) {
  const counts = new Map();
  for (const i of prio) counts.set(artistOf[i], (counts.get(artistOf[i]) ?? 0) + 1);
  const distinct = counts.size + (first >= 0 && !counts.has(artistOf[first]) ? 1 : 0);
  const window = Math.max(0, Math.min(3, distinct - 1)); // also avoid the last few artists, not just the last one
  const out = first >= 0 ? [first] : [];
  const recent = first >= 0 ? [artistOf[first]] : [];
  let prev = first >= 0 ? artistOf[first] : undefined, run = prev === undefined ? 0 : 1;
  const rem = prio.slice();
  while (rem.length) {
    // the two biggest artists left decide what is still possible
    let top1, c1 = 0, c2 = 0;
    for (const [a, c] of counts) { if (c > c1) { c2 = c1; c1 = c; top1 = a; } else if (c > c2) c2 = c; }
    const R = rem.length, left = R - 1;
    // after taking one song of artist a (which then can't open the rest): a fits in floor(left/2), others in ceil(left/2)
    const fits = (a) => (counts.get(a) - 1 <= Math.floor(left / 2)) && ((a === top1 ? c2 : c1) <= Math.ceil(left / 2));
    const cPrev = counts.get(prev) ?? 0;
    const dom = cPrev > Math.floor(R / 2) ? prev : c1 > Math.ceil(R / 2) ? top1 : undefined;
    let pick = -1, fallback = -1;
    if (dom !== undefined) {
      // not solvable without repeats any more: spread the dominant artist in even runs between the others
      // the current run (if it is the dominant artist's) is the first of the (others + 1) runs it still gets
      const cd = counts.get(dom), cur = prev === dom ? run : 0;
      const wantDom = cur < Math.ceil((cd + cur) / (R - cd + 1));
      pick = rem.findIndex((i) => (artistOf[i] === dom) === wantDom);
      if (pick < 0) pick = 0;
    } else {
      for (let k = 0; k < rem.length; k++) {
        const a = artistOf[rem[k]];
        if (a === prev || !fits(a)) continue;
        if (fallback < 0) fallback = k;
        if (!recent.includes(a)) { pick = k; break; }
        if (k >= LOOKAHEAD) break;
      }
      if (pick < 0) pick = fallback >= 0 ? fallback : Math.max(0, rem.findIndex((i) => artistOf[i] !== prev));
    }
    const i = rem.splice(pick, 1)[0], a = artistOf[i];
    out.push(i);
    counts.set(a, counts.get(a) - 1); if (!counts.get(a)) counts.delete(a);
    run = a === prev ? run + 1 : 1; prev = a;
    recent.push(a); if (recent.length > window) recent.shift();
  }
  return out;
}

/**
 * Smart Shuffle with "+ sugestões": orders the context, then slips recommended songs in every few tracks.
 * Suggestions keep their given order (best first) but never land next to the same artist.
 * @returns {number[]} indices into [...items, ...suggestions]
 */
export function withSuggestions(order, items, suggestions, { every = 5, startAt = 3, max = Infinity } = {}) {
  const n = items.length;
  const cap = Math.min(suggestions.length, max, Math.floor(n / every) + (n >= startAt ? 1 : 0));
  if (!cap) return order.slice();
  const left = suggestions.map((_, k) => k);
  const out = [];
  let used = 0;
  order.forEach((i, pos) => {
    out.push(i);
    const slot = pos + 1 >= startAt && (pos + 1 - startAt) % every === 0;
    if (!slot || used >= cap || pos === order.length - 1) return;
    const before = items[i].artist, after = items[order[pos + 1]]?.artist;
    let k = left.findIndex((s) => suggestions[s].artist !== before && suggestions[s].artist !== after);
    if (k < 0) return; // no suggestion fits here without an artist repeat: skip this slot
    out.push(n + left.splice(k, 1)[0]); used++;
  });
  return out;
}

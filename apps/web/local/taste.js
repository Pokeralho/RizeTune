// Pure helpers for discovery (RizeTune Local for PC): which entries of the user's YouTube history are songs, which
// artists they point to, and which catalog songs are new to the user. No DOM, no network: `node --test` covers it.
import { fold, words } from './match.js';

const TAG = /[([][^)\]]*\b(official|oficial|clipe|music video|lyrics?|letra|legendado|audio|áudio|visualizer|mv|m\/v)\b[^)\]]*[)\]]|\b(official (music )?video|clipe oficial|official audio|lyric video)\b/i;
const NOT_MUSIC = /\b(podcast|gameplay|trailer|teaser|review|react(ion)?|reagindo|tutorial|episod(e|io)|ep\.?\s?\d+|highlights|melhores momentos|ao vivo agora|notícias|news|vlog|como fazer|how to|unboxing|part[e]? \d+)\b/i;
const DASH = /\s[-–—]\s/;
const plain = (s) => words(s).join(' ');

/** "Artist, Other & Third (feat. X)" → "Artist" (what a catalog knows it by). */
export const mainArtist = (s) => String(s ?? '').split(/\s*,\s*|\s+(?:feat\.?|ft\.?|featuring|part\.?|x)\s+/i)[0].trim();

/** One history entry { title, channel, durationMs } → { artist, sure: 0..1 } (0 = not a song). */
export function songOf(y) {
  const title = String(y?.title ?? ''), channel = String(y?.channel ?? ''), ms = y?.durationMs || 0;
  if (!title || (ms && (ms < 60e3 || ms > 11 * 60e3))) return { artist: '', sure: 0 };
  if (/ - Topic$/.test(channel)) return { artist: mainArtist(channel.replace(/ - Topic$/, '')), sure: 1 }; // YouTube Music's own uploads
  if (NOT_MUSIC.test(title)) return { artist: '', sure: 0 };
  const left = DASH.test(title) ? mainArtist(title.split(DASH)[0]) : '';
  const ch = plain(channel.replace(/VEVO$/, ' ').replace(/\b(official|oficial|music|records|tv|channel|canal)\b/gi, ' ')).replace(/ /g, '');
  const l = plain(left).replace(/ /g, '');
  if (/VEVO$/.test(channel)) return { artist: left || channel.replace(/VEVO$/, '').replace(/([a-z])([A-Z])/g, '$1 $2'), sure: 1 };
  if (l && ch && (ch.includes(l) || l.includes(ch))) return { artist: left, sure: 0.9 }; // the artist's own channel
  if (left && TAG.test(title)) return { artist: left, sure: 0.8 };
  return { artist: '', sure: 0 };
}

/** Songs of the lists, each once, newest first: [{ y, artist, w }]. Recent plays and likes weigh more. */
export function songsFrom(history = [], liked = []) {
  const m = new Map();
  const add = (list, base) => list.forEach((y, i) => {
    const s = songOf(y);
    if (!s.sure || !y.id) return;
    const w = base * s.sure * (0.35 + 0.65 * Math.pow(0.5, i / 60)); // both lists come newest first
    const t = DASH.test(y.title) ? y.title.split(DASH).slice(1).join(' - ') : y.title, k = songKey(s.artist, t); // two uploads of a song count as one
    const o = m.get(k);
    if (o) o.w += w; else m.set(k, { y, artist: s.artist, w });
  });
  add(history, 1);
  add(liked, 1.3);
  return [...m.values()];
}
/** The artists behind those songs, strongest first: [{ name, w }]. */
export function artistsFrom(songs) {
  const m = new Map();
  for (const s of songs) {
    const k = plain(s.artist);
    if (!k) continue;
    const a = m.get(k) ?? m.set(k, { name: s.artist, w: 0 }).get(k);
    a.w += s.w;
  }
  return [...m.values()].sort((a, b) => b.w - a.w);
}

/** App favourites (ordered names) + YouTube artists + artists saved in playlists and likes → one weighted seed list; an
 *  artist in more than one counts more. */
export function seedArtists(appNames = [], yt = [], saved = [], max = 32) {
  const m = new Map();
  const add = (name, w) => { const k = plain(name); if (!k) return; const a = m.get(k); if (a) a.w += w; else m.set(k, { name, w }); };
  appNames.forEach((n, i) => add(n, 1 / (1 + i * 0.25)));
  const top = yt[0]?.w || 1;
  yt.slice(0, max).forEach((a) => add(a.name, a.w / top));
  saved.slice(0, max).forEach((a) => add(a.name, a.w * 0.8));
  return [...m.values()].sort((a, b) => b.w - a.w).slice(0, max);
}

/** Identity of a song across catalogs: main artist | title without "(feat. …)", "- Remastered" and the like. */
export function songKey(artist, title) {
  const t = String(title ?? '').replace(/\s*[([][^)\]]*[)\]]/g, '').replace(/\s+-\s+.*$/, '');
  return `${plain(mainArtist(artist))}|${plain(t) || plain(title)}`;
}

/** n different entries, the likely ones weighted by w. */
export function pickWeighted(list, n, rng = Math.random) {
  const pool = [...list], out = [];
  while (out.length < n && pool.length) {
    let r = rng() * pool.reduce((s, x) => s + x.w, 0), i = 0;
    while (i < pool.length - 1 && (r -= pool[i].w) > 0) i++;
    out.push(pool.splice(i, 1)[0]);
  }
  return out;
}
export function mix(list, rng = Math.random) {
  const a = [...list];
  for (let i = a.length - 1; i > 0; i--) { const j = Math.floor(rng() * (i + 1)); [a[i], a[j]] = [a[j], a[i]]; }
  return a;
}

/**
 * New songs only, out of each artist's top list: never a known song, at most `per` per artist, round-robin so two in a row
 * are never the same artist. tops = [[{ artist, title, … }]] one list per artist.
 */
export function freshFrom(tops, known, { per = 2, n = 20, rng = Math.random } = {}) {
  const seen = new Set(known);
  const rows = tops.map((list) => {
    const out = [];
    for (const t of mix(list, rng)) {
      const k = songKey(t.artist, t.title);
      if (seen.has(k)) continue;
      seen.add(k); out.push(t);
      if (out.length >= per) break;
    }
    return out;
  });
  const out = [];
  for (let r = 0; r < per && out.length < n; r++) for (const row of rows) if (row[r] && out.length < n) out.push(row[r]);
  return out;
}
export const sameArtist = (a, b) => fold(mainArtist(a)) === fold(mainArtist(b));
export const artistKey = (s) => plain(mainArtist(s));

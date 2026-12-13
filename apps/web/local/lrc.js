// Lyrics helpers for RizeTune Local (pure, unit-tested with `node --test`).
import { fold, titleWords, artistWords, words } from './match.js';

const STAMP = /\[(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)\]/g;
const LEAD = /^(?:\s*\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?\])+/;
const WORD = /<(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)>/g;
const ms = (m, s) => Math.round((+m * 60 + parseFloat(String(s).replace(':', '.'))) * 1000);

/**
 * LRC / enhanced LRC / plain text → { synced, lines: [{ t, text, words?, sub? }], status }.
 * Handles BOM, CRLF, [offset:], several stamps per line, <mm:ss.xx> word timings, and a second line with the same
 * stamp (a translation) — that one becomes `sub` instead of hiding the original.
 */
export function parseLrc(text) {
  if (!text || !String(text).trim()) return { synced: false, lines: [], status: 'none' };
  const src = String(text).replace(/^﻿/, '');
  const offset = +(/^\s*\[offset:\s*([+-]?\d+)\s*\]/im.exec(src)?.[1] ?? 0);
  const timed = [], plain = [];
  for (const raw of src.split(/\r?\n/)) {
    const lead = LEAD.exec(raw);
    if (lead) {
      let body = raw.slice(lead[0].length);
      let wordsT = null;
      if (/<\d{1,3}:\d/.test(body)) {
        wordsT = [];
        const parts = body.split(WORD); // [pre, m, s, text, m, s, text, …]
        for (let i = 1; i < parts.length; i += 3) {
          const txt = parts[i + 2] ?? '';
          if (txt.trim()) wordsT.push({ t: Math.max(0, ms(parts[i], parts[i + 1]) - offset), text: txt.trim(), sp: /\s$/.test(txt) });
        }
        body = body.replace(WORD, '');
        if (!wordsT.length) wordsT = null;
      }
      body = body.replace(/\s+/g, ' ').trim();
      for (const m of lead[0].matchAll(STAMP)) timed.push({ t: Math.max(0, ms(m[1], m[2]) - offset), text: body, ...(wordsT ? { words: wordsT } : {}) });
    } else if (!/^\s*\[[a-z#]+\s*:.*\]\s*$/i.test(raw)) plain.push(raw.trim());
  }
  if (timed.length) {
    timed.sort((a, b) => a.t - b.t); // stable: file order kept for equal stamps
    const lines = [];
    for (const l of timed) {
      const prev = lines.at(-1);
      if (prev && prev.t === l.t && l.text && prev.text && !prev.sub) prev.sub = l.text; // translation under the original
      else if (!(prev && prev.t === l.t && !l.text)) lines.push(l);
    }
    return { synced: true, lines, status: 'ok' };
  }
  while (plain.length && !plain.at(-1)) plain.pop();
  while (plain.length && !plain[0]) plain.shift();
  const lines = plain.filter((x, i, a) => x || (i && a[i - 1])).map((x) => ({ t: 0, text: x }));
  return lines.length ? { synced: false, lines, status: 'ok' } : { synced: false, lines: [], status: 'none' };
}

/** "Song (Official Video) [HD] feat. X" → "Song". */
export const cleanTitle = (s) => String(s ?? '').replace(/\s*[([][^)\]]*(official|video|vídeo|audio|áudio|lyric|letra|clipe|visualizer|hd|4k|remaster|ao vivo|live)[^)\]]*[)\]]/gi, '')
  .replace(/\s*[([]?\s*(feat\.?|ft\.?|featuring)\s.*$/i, '').trim() || String(s ?? '');

export const lyricText = (h) => h?.syncedLyrics || h?.plainLyrics || (h?.instrumental ? '[00:00.00]♪ (instrumental)' : null);

/** Best LRCLIB search hit for a song, or null: same title and artist, length within 8 s, synced preferred. */
export function pickHit(hits, { title, artist, secs }) {
  const tw = titleWords(title), aw = artist ? artistWords(artist) : [];
  const ok = (h) => {
    if (!lyricText(h)) return false;
    const ht = ` ${words(h.trackName ?? h.name).join(' ')} `, ha = ` ${words(h.artistName).join(' ')} `;
    const tHit = tw.filter((w) => ht.includes(` ${w} `)).length / Math.max(1, tw.length);
    if (tHit < 0.6) return false;
    if (aw.length && !aw.some((w) => ha.includes(` ${w} `) || ht.includes(` ${w} `))) return false;
    return !secs || !h.duration || Math.abs(h.duration - secs) <= 8;
  };
  const cost = (h) => (secs && h.duration ? Math.abs(h.duration - secs) : 4) + (h.syncedLyrics ? 0 : 6);
  return (hits ?? []).filter(ok).sort((a, b) => cost(a) - cost(b))[0] ?? null;
}
export { fold };

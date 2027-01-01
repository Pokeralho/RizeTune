// Pure helpers for the internet half of RizeTune Local: which YouTube upload is the song the user asked for, and how to
// say what went wrong in plain Portuguese. No DOM, no Tauri — unit-tested with `node --test` (infra/tests).

/** Lowercase, accents folded, split on anything that isn't a letter or digit (works for any script). */
export const fold = (s) => String(s ?? '').normalize('NFKD').replace(/\p{M}+/gu, '').toLowerCase();
export const words = (s) => fold(s).split(/[^\p{L}\p{N}]+/u).filter(Boolean);
const padded = (s) => ` ${words(s).join(' ')} `;
const has = (hay, phrase) => hay.includes(` ${words(phrase).join(' ')} `);

// a different recording of the song: only accepted when the wanted title asks for it
const VARIANTS = ['live', 'ao vivo', 'en vivo', 'live at', 'concert', 'show', 'cover', 'remix', 'karaoke', 'instrumental', 'sped up',
  'slowed', 'reverb', 'nightcore', '8d', 'reaction', 'react', 'tutorial', 'lesson', 'piano version', 'acoustic', 'acustico',
  'mashup', 'bass boosted', 'full album', '1 hour', '10 hours', 'hour loop', 'extended', 'teaser', 'trailer', 'shorts'];
// a concert goes by any of these names: "(Ao Vivo)" in the catalogue is "Live DVD" in the upload
const LIVE = ['live', 'ao vivo', 'en vivo', 'live at', 'concert', 'show', 'dvd'];
const NOISE = new Set(['the', 'a', 'o', 'os', 'as', 'el', 'la', 'los', 'las', 'le', 'les', 'de', 'do', 'da', 'and', 'e', 'y', 'feat', 'ft', 'featuring', 'with', 'com', 'mc', 'dj']);

/** The parts of a catalog title that must show up in the upload's title ("(feat. X)" / "- Remastered 2011" don't). */
export function titleWords(title) {
  const core = String(title ?? '').replace(/\s*[([](feat|ft|with|com)\.?\s[^)\]]*[)\]]/gi, '').replace(/\s*[([][^)\]]*\b(ao vivo|en vivo|live)\b[^)\]]*[)\]]/gi, '').replace(/\s+-\s+.*(remaster|version|versão|edit|mix|mono|stereo).*$/i, '');
  const w = words(core).filter((x) => !NOISE.has(x));
  return w.length ? w : words(core);
}
/** Main artist's distinctive words ("The Weeknd" → weeknd; "Anitta, Cardi B" → anitta). */
export function artistWords(artist) {
  const main = String(artist ?? '').split(/,|&| x | feat\.? | ft\.? | e (?=[A-ZÀ-Ú])/i)[0];
  const w = words(main).filter((x) => !NOISE.has(x));
  return w.length ? w : words(main);
}

/**
 * How far a YouTube result is from the wanted song (lower is better).
 * want: { title, artist, durationMs }   cand: { title, channel, durationMs }
 */
export function score(want, cand) {
  const t = padded(cand.title), ch = padded(cand.channel), both = `${t}${ch}`;
  const wantT = padded(want.title);
  let s = 0;
  // length: the strongest signal for "same recording" (music videos with intros stay acceptable)
  if (want.durationMs && cand.durationMs) {
    const d = Math.abs(cand.durationMs - want.durationMs) / 1000;
    s += Math.min(d, 30) + (d > 30 ? 10 : 0) + (d > 120 ? 40 : 0);
  } else s += 8;
  // a different version of the song
  const live = LIVE.some((v) => v !== 'dvd' && has(wantT, v));
  if (VARIANTS.some((v) => has(t, v) && !has(wantT, v) && !(live && LIVE.includes(v)))) s += 60;
  if (live && !LIVE.some((v) => has(t, v))) s += 6; // may be the studio one
  // the title has to be there
  const tw = titleWords(want.title);
  const hit = tw.filter((w) => both.includes(` ${w} `)).length / Math.max(1, tw.length);
  s += hit < 0.5 ? 50 : (1 - hit) * 20;
  // and the artist (in the title or as the channel)
  const aw = artistWords(want.artist);
  if (aw.length && !aw.some((w) => both.includes(` ${w} `))) s += 20;
  // official audio uploads are the cleanest source
  if (/ - topic$/i.test(cand.channel || '') || /provided to youtube/i.test(cand.description || '')) s -= 8;
  else if (/vevo$/i.test(cand.channel || '') || (aw.length && aw.every((w) => ch.includes(` ${w} `)))) s -= 4;
  return s;
}

/** Results worth trying, best first; empty when nothing is a believable match. */
export const MAX_SCORE = 48;
export function rank(want, list) {
  return (list ?? []).filter((c) => c && c.url && !(c.durationMs != null && c.durationMs <= 0))
    .map((c) => ({ c, s: score(want, c) })).filter((x) => x.s <= MAX_SCORE)
    .sort((a, b) => a.s - b.s).map((x) => x.c);
}

/** yt-dlp / network errors → one short Portuguese sentence. `retry` = worth trying another upload of the same song. */
export function friendly(err, account = '') { // account: 'ok' = signed in, 'ended' = YouTube closed the session
  const m = String(err?.message ?? err ?? '');
  const say = (text, retry = false) => ({ text, retry });
  if (/confirm your age|age.?restricted|inappropriate for some users/i.test(m)) return say('vídeo com restrição de idade', true);
  // the app already retried with other YouTube clients; one more upload is worth a try, then it's the network
  if (/not a bot|sign in to confirm/i.test(m) && account === 'ended') return say('o servidor de áudio está bloqueando esta rede, e a sessão da sua conta terminou. Entre de novo com o Google', true);
  if (/not a bot|sign in to confirm/i.test(m) && account === 'ok') return say('o servidor de áudio está bloqueando esta rede, mesmo com sua conta. Desligue a VPN ou tente outra internet', true);
  if (/not a bot|sign in to confirm/i.test(m)) return say('o servidor de áudio está bloqueando esta rede. Entre com sua conta do Google em Ajustes → Diagnóstico da internet, ou desligue a VPN', true);
  if (/private video|vídeo privado/i.test(m)) return say('vídeo privado', true);
  if (/not available in your country|blocked it in your country|geo.?restrict/i.test(m)) return say('vídeo bloqueado no Brasil', true);
  if (/unavailable|has been removed|terminated|no longer available|does not exist|indisponível/i.test(m)) return say('vídeo indisponível', true);
  if (/premiere|live event|is live|upcoming/i.test(m)) return say('é uma transmissão ao vivo', true);
  if (/requested format is not available|sem áudio/i.test(m)) return say('este vídeo não tem áudio disponível', true);
  if (/timed? ?out|demorou/i.test(m)) return say('o servidor de áudio demorou para responder');
  if (/getaddrinfo|dns|network|connection|resolve host|sem internet|offline|failed to fetch|os error 10/i.test(m)) return say('sem internet');
  if (/não achei|nenhuma versão/i.test(m)) return say(m);
  if (/[ãçõéáíú]/i.test(m) && m.length < 120) return say(m);
  return say('não consegui tocar esta música');
}

// Playback engine: queue, shuffle modes, WebAudio DSP, Waveseek, lyrics, mood, Now Playing, mini player, visualizer.
import { lang, tr } from './i18n.js';
import { $, $$, LOCAL, S, api, calm, countdown, coverClass, modal, coverUrl, emit, esc, fmt, on, post, techBadge, toast } from './core.js';
import { hasCJK, isJapanese, jaMode, needsRomaji, romanizeTokens, singMs, uniqueJaLines } from './ja.js';
import { STEP_MS, TIME_KEY, heardMs, ownTime, readTimes, shiftOf, showTime, tapTime, withTime } from './lyric-time.js';
import { Listener } from './rhythm.js';
import { YtDeck } from './ytdeck.js';
import { AB_KEY, LOOP_LEAD_S, WARM_AHEAD, clock, coverPaint, loopJump, makeLoop, msToJump, readSaved, savedLoop, shouldPrepare, stillQueued, upcoming, withLoop } from './play-math.js';

// Two decks: the next song is preloaded on the idle one, so changes are gapless (or crossfaded) and skips never cut abruptly.
const deckA = $('#audio');
const deckB = deckA.cloneNode(); deckB.removeAttribute('id'); deckA.after(deckB);
const decks = [deckA, deckB];
// PC app: YouTube's official player takes the song when this network is refused its audio (js/ytdeck.js). Never mixed: it has no next song and no effects.
const yt = LOCAL ? new YtDeck() : null;
export let audio = deckA;
// diagnostics (PC app RM_DEBUG heartbeat) — read-only view. timings: the last song starts ({ via, ms, ready });
// loops: the last A-B seams ({ mode: 'twin' | 'seek', startMs, overshootMs }).
window.RM_PLAYER = { get audio() { return audio; }, decks, yt, loads: 0, timings: [], loops: [] };
const note = (list, x) => { list.push(x); if (list.length > 20) list.shift(); };
const idle = () => (audio === deckA ? deckB : deckA);
/** Listen to the live deck only (events from the deck that is fading out are ignored). */
export function onAudio(type, fn) { [...decks, ...(yt ? [yt] : [])].forEach((d) => d.addEventListener(type, (e) => { if (d === audio) fn(e); })); }
export const P = {
  list: [], order: [], pos: -1,
  shuffle: localStorage.getItem('rm_shuffle') || 'off', // off | real | smart
  source: '', started: null, urlCache: new Map(),
  jam: null,           // set by live.js while in a Jam: { send(action, data) }
};
export const current = () => P.list[P.order[P.pos]];

// ---------------------------------------------------------------- "só reprodutor": files from this computer, played via blob URLs (nothing uploaded)
const localFiles = new Map();
let localSeq = 0;
export function localTracks(files) {
  return [...files].filter((f) => /^audio\//.test(f.type) || /\.(mp3|flac|m4a|aac|ogg|opus|wav|wma|aiff?)$/i.test(f.name)).map((f) => {
    const id = -(++localSeq);
    localFiles.set(id, URL.createObjectURL(f));
    const base = f.name.replace(/\.[^.]+$/, '');
    const m = /^(?:\d{1,3}[\s.-]+)?(.+?)\s+-\s+(.+)$/.exec(base);
    return { id, title: m ? m[2] : base, trackNo: null, durationMs: null, artist: { id: 0, name: m ? m[1] : tr('Arquivo local') },
      album: { id: 0, title: tr('No computador'), coverHash: null }, audio: { codec: f.name.split('.').pop().toUpperCase(), lossless: /flac|wav|aiff?/i.test(f.name) },
      replayGain: {}, local: true };
  });
}
export const isPlaying = () => !audio.paused && !audio._pausing;
/** Where a song that is still being fetched will start (ms); null once its audio is on the live deck. Meanwhile that
 *  deck is empty, the clock shows this, and a seek or ▶/❚❚ changes how the song will start. */
let holdMs = null;
const fetching = () => holdMs != null;
/** A queue brought back from the last time: its song isn't loaded until ▶, which starts here (ms). */
let parkedMs = null;
const posSec = () => (fetching() ? holdMs / 1000 : parkedMs != null ? parkedMs / 1000 : audio.currentTime || 0);
/** Song length in seconds. A song still being fetched by the server streams from a growing file, so the browser's
 *  duration is only "what arrived so far": trust the catalog length unless the file says something close to it. */
export function durSec(d = audio) {
  const meta = (d._track ?? current())?.durationMs / 1000 || 0, real = d.duration;
  if (!isFinite(real) || !(real > 0)) return meta;
  if (!LOCAL && meta && real < meta - 2) return meta; // here nothing grows: another cut of the song is as long as it is
  return real;
}
/** The play/pause button follows what the audio is really doing (a skip, a failed play() or a stall can't leave it stuck). */
let loadPending = 0, ariaOn = null;
export function syncPlayingClass() {
  const on = isPlaying() || loadPending > 0;
  if (document.body.classList.contains('playing') !== on) document.body.classList.toggle('playing', on);
  if (document.body.classList.contains('fetching') !== fetching()) document.body.classList.toggle('fetching', fetching());
  if (ariaOn !== on) { ariaOn = on; $$('[data-act="toggle"]').forEach((b) => b.setAttribute('aria-label', on ? tr('Pausar') : tr('Tocar'))); } // screen readers match the icon
}

export const positionMs = () => Math.round(posSec() * 1000);

// ---------------------------------------------------------------- DSP (WebAudio)
export const EQ_FREQS = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];
export const EQ_PRESETS = {
  Flat: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
  'Anteiku Warm': [3, 2.5, 1.5, 0.5, 0, -0.5, 0, 1, 1.5, 2],
  'Bass Boost': [6, 5, 3.5, 1.5, 0, 0, 0, 0, 0, 0],
  Vocal: [-2, -1.5, -0.5, 1, 2.5, 3, 2.5, 1, 0, -0.5],
  Treble: [0, 0, 0, 0, 0, 0.5, 1.5, 3, 4.5, 5.5],
  Loudness: [4.5, 3.5, 1, 0, -1, -1, 0, 1, 3, 4],
};
export const dsp = Object.assign({ enabled: true, bands: [...EQ_PRESETS.Flat], preamp: 0, replayGain: true, rate: 1, keepPitch: true, crossfade: 0 },
  JSON.parse(localStorage.getItem('rm_dsp') || '{}'));
let ctx, filters = [], preamp, rgGain, limiter, analyser, tap, volGain;
// Player volume: its own gain AFTER the analyser, so visualizers keep full scale at any volume. Perceptual (squared) curve.
const num = (k, d) => { try { const v = parseFloat(localStorage.getItem(k)); return Number.isFinite(v) ? v : d; } catch { return d; } };
export const vol = { level: Math.max(0, Math.min(1, num('rm_vol', 1))), muted: num('rm_mute', 0) === 1 };
function applyVolume(save = true) {
  const g = vol.muted ? 0 : vol.level ** 2;
  if (volGain) { decks.forEach((d) => (d.volume = 1)); volGain.gain.setTargetAtTime(g, ctx.currentTime, 0.012); }
  else decks.forEach((d) => (d.volume = g));
  if (yt) yt.volume = g;
  if (save) try { localStorage.setItem('rm_vol', vol.level.toFixed(3)); localStorage.setItem('rm_mute', vol.muted ? '1' : '0'); } catch {}
  emit('volume', vol);
}
export function setVolume(level, muted = level <= 0 ? vol.muted : false) {
  vol.level = Math.max(0, Math.min(1, level)); vol.muted = muted; applyVolume();
}
const APP_NAME = LOCAL ? 'RizeTune Local' : 'RizeTune';
export const toggleMute = () => { if (vol.level <= 0) { vol.level = 0.5; vol.muted = false; } else vol.muted = !vol.muted; applyVolume(); };
applyVolume(false);
const node = new Map(); // deck → { rg: ReplayGain of the song on it, fade: click-free fades / crossfades }

function ensureGraph() {
  if (ctx) return ctx.state === 'suspended' ? ctx.resume() : null;
  try {
    ctx = new AudioContext({ latencyHint: 'playback' });
    preamp = ctx.createGain();
    filters = EQ_FREQS.map((f, i) => {
      const b = ctx.createBiquadFilter();
      b.type = i === 0 ? 'lowshelf' : i === EQ_FREQS.length - 1 ? 'highshelf' : 'peaking';
      b.frequency.value = f; b.Q.value = 1.1;
      return b;
    });
    rgGain = ctx.createGain(); // master bus (post-EQ) — the visualizers tap here
    // brick-wall safety limiter: ReplayGain boosts + EQ never clip (transparent below -1 dBFS)
    limiter = ctx.createDynamicsCompressor();
    limiter.threshold.value = -1; limiter.knee.value = 0; limiter.ratio.value = 20; limiter.attack.value = 0.002; limiter.release.value = 0.12;
    analyser = ctx.createAnalyser();
    analyser.fftSize = 2048; analyser.smoothingTimeConstant = 0.6;
    tap = ctx.createAnalyser(); tap.fftSize = 8192; // raw samples for the rhythm: room for a few slow frames
    for (const d of decks) {
      const rg = ctx.createGain(), fade = ctx.createGain();
      fade.gain.value = d === audio ? 1 : 0;
      ctx.createMediaElementSource(d).connect(rg); rg.connect(fade); fade.connect(preamp);
      node.set(d, { rg, fade });
    }
    let n = preamp;
    for (const x of [...filters, rgGain, limiter]) { n.connect(x); n = x; }
    volGain = ctx.createGain();
    n.connect(analyser); n.connect(tap); analyser.connect(volGain); volGain.connect(ctx.destination);
    applyDsp(); applyVolume(false);
  } catch (e) { console.warn('WebAudio unavailable', e); }
}
export function getAnalyser() { return analyser; }
/** The rhythm at the moment the speakers play now (rhythm.js), or null before the first play. Runs only while asked every frame. */
let listener, heardAt = 0;
export function rhythm() {
  if (!tap) return null;
  listener ??= new Listener(tap);
  const now = performance.now();
  if (now - heardAt > 3) { heardAt = now; listener.frame(isPlaying()); } // several visuals may ask in the same frame
  return listener.r;
}
on('track', () => listener?.r.reset());
onAudio('seeked', () => listener?.r.reset(true));
export function getAudioGraph() { return { ctx, node: rgGain }; }

/** Ramp a deck's fade gain (equal-power curve when crossfading). */
function fade(d, to, sec, curve = false) {
  const g = node.get(d)?.fade.gain; if (!g) return;
  const t = ctx.currentTime;
  if (g.cancelAndHoldAtTime) g.cancelAndHoldAtTime(t); else { g.cancelScheduledValues(t); g.setValueAtTime(g.value, t); }
  if (sec <= 0) { g.setValueAtTime(to, t); return; }
  if (curve) {
    const from = g.value, n = 64, c = new Float32Array(n);
    for (let i = 0; i < n; i++) { const x = i / (n - 1); c[i] = to > from ? Math.sin(x * Math.PI / 2) * to : Math.cos(x * Math.PI / 2) * from; }
    try { g.setValueCurveAtTime(c, t + 0.001, sec); return; } catch { /* fall back to linear */ }
  }
  g.linearRampToValueAtTime(to, t + sec);
}
const live = () => ctx && ctx.state === 'running' && node.size;

export function applyDsp(save = true) {
  if (save) localStorage.setItem('rm_dsp', JSON.stringify(dsp));
  for (const d of decks) { d.playbackRate = dsp.rate; d.preservesPitch = dsp.keepPitch; }
  if (yt) yt.playbackRate = dsp.rate;
  if (!ctx) return;
  const t = ctx.currentTime;
  filters.forEach((f, i) => f.gain.setTargetAtTime(dsp.enabled ? dsp.bands[i] : 0, t, 0.03));
  // Preamp + automatic headroom so boosts don't clip
  const maxBoost = dsp.enabled ? Math.max(0, ...dsp.bands) : 0;
  preamp.gain.setTargetAtTime(Math.pow(10, ((dsp.enabled ? dsp.preamp : 0) - maxBoost * 0.6) / 20), t, 0.03);
  for (const d of decks) {
    const tr = d === audio ? current() : d._track;
    const g = dsp.replayGain ? (tr?.replayGain?.trackDb ?? 0) : 0;
    node.get(d)?.rg.gain.setTargetAtTime(Math.min(2, Math.pow(10, g / 20)), t, 0.05);
  }
  emit('dsp');
}

// ---------------------------------------------------------------- queue & shuffle
function fisherYates(arr) {
  const a = [...arr];
  for (let i = a.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [a[i], a[j]] = [a[j], a[i]]; }
  return a;
}
/** Shuffle Real: one full permutation, no repeats until everything played, avoids same artist back-to-back. */
function realShuffle(indices, first, list = P.list) {
  const rest = fisherYates(indices.filter((i) => i !== first));
  const out = first != null && first >= 0 ? [first] : [];
  while (rest.length) {
    const prev = out.length ? list[out.at(-1)].artist?.id : null;
    const k = rest.findIndex((i) => list[i].artist?.id !== prev);
    out.push(rest.splice(k === -1 ? 0 : k, 1)[0]);
  }
  return out;
}
// ---- Smart Shuffle hook (js/discover.js): taste-weighted order; may append suggested songs to the list
let orderStrategy = null;
export const setOrderStrategy = (fn) => { orderStrategy = fn; };
/** Taste-weighted order of `list` → { list (maybe with suggestions appended), order }. Pure: never touches P,
 *  so a result that arrives after the queue changed can simply be dropped by the caller. */
async function smartOrder(list, first) {
  if (orderStrategy) try {
    const r = await orderStrategy(list, first);
    if (r?.order?.length) return { list: r.add?.length ? [...list, ...r.add] : list, order: r.order };
  } catch (e) { console.warn('smart shuffle', e); }
  // ---- end Smart Shuffle hook
  const ids = list.map((t) => t.id);
  try {
    const { order } = await post('/api/smart-shuffle', { trackIds: ids });
    const idx = new Map(ids.map((id, i) => [id, i]));
    const o = order.map((id) => idx.get(id)).filter((i) => i !== undefined);
    // songs the endpoint left out (e.g. internet songs in the local edition) still play, at random places at the end
    const seen = new Set(o);
    o.push(...fisherYates(list.map((_, i) => i).filter((i) => !seen.has(i))));
    if (first != null && first >= 0) return { list, order: [first, ...o.filter((i) => i !== first)] };
    return { list, order: o };
  } catch { return { list, order: realShuffle(list.map((_, i) => i), first, list) }; }
}
// bumped on every change to P.list / P.order: an async reorder started before a change must not overwrite it
let queueVer = 0, ctxSeq = 0;

export async function playContext(tracks, index, source) {
  if (P.jam) { // in a Jam: picking a track replaces the shared track, the rest goes to the shared queue
    const i = index >= 0 ? index : 0;
    P.jam.send('jam.load', { trackId: tracks[i].id, positionMs: 0 });
    return;
  }
  const seq = ++ctxSeq, mode = P.shuffle;
  let list = [...tracks]; // our own copy: the queue grows (add to queue, radio) without touching the view's array
  const all = list.map((_, i) => i);
  const first = index >= 0 ? index : (mode === 'off' ? 0 : Math.floor(Math.random() * list.length));
  let order;
  if (mode === 'smart') {
    ({ list, order } = await smartOrder(list, index >= 0 ? index : -1));
    if (seq !== ctxSeq) return; // something else was picked while the order was being worked out
  } else order = mode === 'real' ? realShuffle(all, first, list) : all;
  flushEvent(false);
  P.radio = false; radioSource = null;
  P.list = list; P.source = source; P.order = order; queueVer++;
  P.pos = mode === 'off' ? first : 0;
  return load({ via: 'start' });
}

export function addToQueue(tracks, next = false) {
  if (P.jam) { tracks.forEach((t) => P.jam.send('jam.enqueue', { trackId: t.id })); toast(tr('Adicionado à fila do Jam')); return; }
  if (!current()) return playContext(tracks, 0, tr('Fila'));
  const base = P.list.length;
  P.list.push(...tracks);
  const idx = tracks.map((_, i) => base + i);
  if (next) P.order.splice(P.pos + 1, 0, ...idx); else P.order.push(...idx);
  queueVer++;
  emit('queue');
  toast(next ? tr('Toca a seguir') : tracks.length > 1 ? tr`${tracks.length} faixas adicionadas à fila` : tr('Adicionada à fila'));
}

export function removeFromQueue(orderPos) {
  if (orderPos <= P.pos) return;
  P.order.splice(orderPos, 1);
  queueVer++;
  emit('queue');
}

export function setShuffle(mode, announce = true) {
  P.shuffle = mode; localStorage.setItem('rm_shuffle', mode);
  emit('shuffle', mode);
  if (P.list.length && !P.jam) {
    const cur = P.order[P.pos], list = P.list, ver = queueVer;
    // only what is still queued (or already played): songs removed from the queue stay out of the new order
    const n = list.length, queued = stillQueued(n, P.order);
    const apply = (o) => { P.order = o; P.pos = Math.max(0, P.order.indexOf(cur)); queueVer++; emit('queue'); };
    if (mode === 'real') apply(realShuffle(queued, cur));
    else if (mode === 'smart') {
      smartOrder(list, cur).then((r) => {
        // the queue or the playing song changed meanwhile, or shuffle was switched again: this order is stale
        if (ver !== queueVer || P.list !== list || P.order[P.pos] !== cur || P.shuffle !== 'smart') return;
        P.list = r.list;
        const keep = new Set(queued);
        apply(r.order.filter((i) => i >= n || keep.has(i)));
      });
    } else apply(queued);
  }
  if (announce) toast(mode === 'real' ? tr('Shuffle ligado') : mode === 'smart' ? tr('Smart Shuffle: do seu gosto, artistas espalhados') : tr('Shuffle desligado'));
}
export const cycleShuffle = () => setShuffle(P.shuffle === 'off' ? 'real' : P.shuffle === 'real' ? 'smart' : 'off');

// ---------------------------------------------------------------- search radio: the song, then similar ones (random), refilled as it plays
let radioLoading = false, radioSource = null;
/** Play a list that keeps growing: `more(tracks so far)` brings the next songs when it is about to end. */
export async function playEndless(tracks, source, more) {
  if (P.jam) return playContext(tracks, 0, source);
  const prev = P.shuffle; P.shuffle = 'off'; // the list already comes mixed
  const p = playContext(tracks, 0, source);
  P.shuffle = prev; P.radio = true; radioSource = more;
  return p;
}
export async function playWithRadio(t) {
  if (P.jam) return playContext([t], 0, tr('Busca'));
  const prev = P.shuffle; P.shuffle = 'off';
  const p = playContext([t], 0, tr`Rádio • ${t.title}`);
  P.shuffle = prev; P.radio = true;
  p.then(() => topUpRadio(true), () => {}); // after the song starts: the radio search never competes with the first play
  return p;
}
async function topUpRadio(force = false) {
  if (!P.radio || radioLoading || P.jam) return;
  if (!force && P.order.length - 1 - P.pos > 2) return;
  const seed = P.list[P.order.at(-1)], source = radioSource;
  if (!seed || (seed.id < 0 && !seed.online)) return; // internet songs (PC app) keep growing through YouTube's Mix
  radioLoading = true;
  try {
    const more = source ? await source(P.list) : await post('/api/radio/similar', { trackId: seed.id, exclude: P.list.map((x) => x.id).filter((i) => i > 0).slice(-1500), count: 8 });
    const have = new Set(P.list.map((x) => x.id));
    const fresh = more.filter((x) => !have.has(x.id));
    if (P.radio && source === radioSource && fresh.length) { const base = P.list.length; P.list.push(...fresh); P.order.push(...fresh.map((_, i) => base + i)); queueVer++; emit('queue'); }
  } catch { /* the radio just stops growing */ }
  radioLoading = false;
}

export async function startRadio(seedTrack) {
  const tracks = await api(`/api/radio?seed=${seedTrack.id}&limit=50`);
  if (!tracks.length) return toast(tr('Sem faixas suficientes para a rádio'));
  const prev = P.shuffle; P.shuffle = 'off';
  await playContext(tracks, 0, tr`Rádio • ${seedTrack.title}`);
  P.shuffle = prev;
  toast(tr('Smart Radio iniciada'));
}

// ---------------------------------------------------------------- playback
async function signedUrl(id, fresh = false) {
  if (id < 0 && localFiles.has(id)) return localFiles.get(id); // file opened from this computer (never uploaded)
  if (LOCAL) return (await api(`/api/tracks/${id}/stream-url${fresh ? '?fresh=1' : ''}`)).url;
  const c = !fresh && P.urlCache.get(id);
  if (c && c.exp > Date.now() + 60_000) return c.url;
  const r = await api(`/api/tracks/${id}/stream-url`);
  P.urlCache.set(id, { url: r.url, exp: Date.now() + r.expiresInSec * 1000 });
  return r.url;
}

// ---------------------------------------------------------------- loading ahead
// The next song is buffered on the idle deck a couple of seconds into the current one (Next and the natural change are
// then instant), and the stream links of the next WARM_AHEAD songs are resolved early (server: signed URL; PC app: the
// slow yt-dlp step). Data-saving connections keep the old behaviour: only the next song, only near the end.
const saveData = () => !!navigator.connection?.saveData;
let onMod = null;
const onlineMod = () => (onMod ??= LOCAL ? import('/local/online.js').catch(() => null) : Promise.resolve(null));
const warmed = new Map(); // track id → when its link was last warmed (server edition)
/** Get a song's stream link ready before it is played (hot: right now, e.g. the very next song or a pressed row). */
function warmTrack(t, hot = false) {
  if (!t || (t.id < 0 && localFiles.has(t.id))) return;
  if (LOCAL) { // library files open in a few ms; internet songs need yt-dlp (failed ones are skipped for 5 min by warm())
    if (t.online) onlineMod().then(async (o) => { const w = o?.ONLINE && o.wantOf(t.id); if (w && !(await o.downloaded())[w.key]) o.warm(w, hot); }).catch(() => {});
    return;
  }
  if (t.id <= 0 || Date.now() - (warmed.get(t.id) ?? 0) < 10 * 60_000) return;
  warmed.set(t.id, Date.now());
  signedUrl(t.id).then((u) => { if (t.remote) fetch(u, { method: 'HEAD' }).catch(() => {}); }).catch(() => warmed.delete(t.id));
}
function warmAhead() {
  if (P.jam || looping()) return;
  upcoming(P.order, P.pos, saveData() ? 1 : WARM_AHEAD).forEach((k, i) => warmTrack(P.list[k], i === 0));
}
/** Queue edited, shuffle changed, a song started: warm the links and (when it's time) buffer the new next song. */
function ahead() {
  if (loading || P.jam || !current() || looping() || parkedMs != null) return; // brought back and not playing yet: its own link is enough
  warmAhead();
  const nxt = P.list[P.order[P.pos + 1]];
  if (nxt && !audio.paused && !audio._xfade && shouldPrepare({ t: audio.currentTime, rem: durSec() - audio.currentTime, saveData: saveData() })) prepare(nxt);
}
on('queue', () => { clearTimeout(ahead.t); ahead.t = setTimeout(ahead, 250); });
// a row being pressed: its link starts resolving before the click lands (server edition; the PC app warms on hover)
document.addEventListener('pointerdown', (e) => {
  const id = !LOCAL && +e.target.closest?.('.row[data-id]')?.dataset.id;
  if (id > 0) warmTrack({ id });
}, { capture: true, passive: true });

let loadSeq = 0, loading = 0;
/** A prepared deck older than this re-resolves its link (server links last 6 h, the PC proxy keeps tokens 6 h). */
const STALE_MS = 30 * 60_000;
/** Songs that could not be prepared, and when: asking again on every timeupdate would be a request every quarter of a second. */
const unready = new Map();
/** Put a song on the idle deck ahead of time (gapless / crossfade / instant Next). */
async function prepare(t) {
  const d = idle();
  if ((d._track?.id === t.id && !d.error) || d._preparing === t.id || !d.paused || Date.now() - (unready.get(t.id) ?? 0) < 5 * 60_000) return; // still fading out the previous song: try again later
  d._preparing = t.id;
  try {
    const url = await signedUrl(t.id);
    if (d === audio || d._preparing !== t.id || !d.paused) return;
    d.preload = 'auto'; d.src = url; d._track = t; d._at = Date.now(); d.load(); lyricsAhead(t, d);
  } catch { if (LOCAL) unready.set(t.id, Date.now()); /* the regular load path will retry */ } finally { if (d._preparing === t.id) d._preparing = null; }
}
function retire(d, sec) {
  clearTimeout(d._retire);
  if (!live() || d.paused || d === yt) { d.pause(); return; }
  fade(d, 0, sec, sec > 0.5);
  d._retire = setTimeout(() => { if (d !== audio) d.pause(); }, sec * 1000 + 40);
}
let failStreak = 0, embedTold = false;
const BLOCKED = /bloqueando esta rede|blocking this network/;
/** This network is refused the song's audio: what the official player needs to play it instead, or null. */
const embedFor = async (t, err) => (yt && t.online && !P.jam && BLOCKED.test(err.message) ? (await onlineMod())?.embed?.(t.id).catch(() => null) ?? null : null);
export async function load({ startMs = 0, autoplay = true, crossfade = 0, fresh = false, via = 'load' } = {}) {
  const t = current();
  if (!t) return;
  parkedMs = null;
  const seq = ++loadSeq, t0 = performance.now();
  loading = seq;
  ensureGraph();
  let d = idle();
  clearTimeout(d._retire);
  // already buffered on the idle deck (prepared ahead): no link to resolve, play() starts from memory
  const ready = !fresh && d._track?.id === t.id && !!d.src && !d.error && Date.now() - (d._at || 0) < STALE_MS;
  const urlP = ready ? null : signedUrl(t.id, fresh); // the link request goes out before anything else this song needs
  urlP?.catch(() => {}); // awaited below
  if (abForTrack(t) && !startMs) startMs = ab.a * 1000; // a remembered A-B loop: start right at A
  const old = audio;
  // Not buffered: the new song takes the (emptied) idle deck now and the previous one stops. Left as the live deck, the
  // old one would keep running under the new title: muted if it was itself just starting, then back to 0:00.
  const early = !ready && !(crossfade > 0);
  holdMs = early ? startMs : null;
  if (early) {
    if (d.src) { d.pause(); d.removeAttribute('src'); d.load(); }
    d._track = null;
    audio = d; d._xfade = false;
    retire(old, 0.14);
    warmAhead(); // a quick skip finds the next link ready, or at least on its way
  }
  paintNowPlaying(t); // optimistic: the UI changes on the first frame (lyrics / waveform wait for the audio, see gate)
  if (autoplay) document.body.classList.add('playing');
  loadPending = autoplay ? seq : 0; // the button stays on "pause" while the next song is being fetched
  syncPlayingClass(); startLoop();
  let go = autoplay;
  try {
    if (!ready) {
      let embed = null;
      const url = await urlP.catch(async (e) => { embed = await embedFor(t, e); if (!embed) throw e; });
      if (seq !== loadSeq) return;
      if (embed) { d = yt; d.open(embed); } else d.src = url;
      d.preload = 'auto'; d._track = t; d._at = Date.now();
    }
    if (seq !== loadSeq) return;
    if (early) { startMs = holdMs; go = loadPending === seq; holdMs = null; } // sought or paused while it was being fetched
    audio = d; d._xfade = false;
    if (startMs) d.currentTime = startMs / 1000; else if (d.currentTime) d.currentTime = 0;
    applyDsp(false);
    if (ctx) fade(d, 0, 0);
    if (go) {
      await d.play();
      if (seq !== loadSeq) return;
      if (ctx) fade(d, 1, crossfade || (old.paused ? 0.03 : 0.08), crossfade > 0);
    } else if (ctx) fade(d, 1, 0);
    if (!early) retire(old, crossfade || 0.14);
    if (d !== yt) yt?.close();
    if (d === yt && !embedTold) { embedTold = true; toast(tr('O servidor de áudio recusou esta internet: tocando pelo player oficial, sem equalizador nem visualizers')); }
    note(window.RM_PLAYER.timings, { via, ready, ...(d === yt ? { embed: true } : {}), ms: Math.round(performance.now() - t0) });
  } catch (err) {
    // the buffered copy or a remembered link went bad (expired, other network, revoked file): fetch it again, once
    if (!fresh && (ready || err.name === 'NotSupportedError') && seq === loadSeq && err.name !== 'AbortError' && err.name !== 'NotAllowedError') {
      d.removeAttribute('src'); d._track = null;
      return load({ startMs, autoplay: go, crossfade, fresh: true, via });
    }
    if (seq === loadSeq) holdMs = null;
    if (seq === loadSeq && err.name !== 'AbortError') yt?.close();
    if (seq === loadSeq && err.name !== 'AbortError') {
      document.body.classList.remove('playing');
      // a dead song in the middle of a queue (removed video, no version found): say so and keep the music going
      const blocked = BLOCKED.test(err.message); // the network, not this song: the next ones would fail too
      const own = err.name === 'EmbedError', tries = own ? 6 : 2; // this song may not play in the official player; the next one often does
      const more = !blocked && P.pos < P.order.length - 1 && !P.jam && autoplay;
      const why = err.status === 404 || /not found/i.test(err.message) ? tr('não está mais disponível') : err.message;
      if (blocked || (own && !(more && failStreak < tries))) emit('yt-blocked'); // PC app: offers the Google sign-in (js/ytlogin.js)
      toast(more && failStreak < tries ? tr`Não deu para tocar “${t.title}”: ${why}. Indo para a próxima` : tr`Não deu para tocar “${t.title}”: ${why}`, 'error');
      if (more && failStreak++ < tries) setTimeout(() => { if (seq === loadSeq) { flushEvent(false); P.pos++; load(); } }, 900);
    }
    console.warn('play failed:', err?.name, err?.message);
    return;
  } finally {
    if (loadPending === seq) { loadPending = 0; syncPlayingClass(); }
    if (loading === seq) { loading = 0; openGate(); }
  }
  P.started = { track: t, at: new Date().toISOString() };
  failStreak = 0;
  warmAhead(); // the next songs' links, right as this one starts (the next one is buffered ~2 s in, see timeupdate)
  emit('track', t);
  emit('state');
  topUpRadio();
}

/** Puts the last session's queue back, silent: ▶ goes on from `ms`. Its link is fetched now, so that ▶ is instant. */
export function restoreQueue(list, { pos = 0, ms = 0, source = '' } = {}) {
  if (current() || P.jam || !list[pos]) return;
  ctxSeq++; queueVer++;
  P.list = [...list]; P.order = P.list.map((_, i) => i); P.pos = pos; P.source = source;
  parkedMs = Math.max(0, ms);
  paintNowPlaying(current()); syncPlayingClass(); startLoop();
  warmTrack(current(), true);
}

/** Load a single track outside of the local queue (used by Jam / Connect). */
export async function loadExternal(track, { positionMs = 0, play = true, list, index = 0, source } = {}) {
  flushEvent(false);
  ctxSeq++; queueVer++; // a smart order still being worked out for an earlier pick is dropped
  P.list = list ? [...list] : [track]; P.order = P.list.map((_, i) => i); P.pos = list ? index : 0;
  P.source = source ?? P.source;
  await load({ startMs: positionMs, autoplay: play });
}

export function toggle() {
  if (P.jam) return P.jam.send(audio.paused ? 'jam.play' : 'jam.pause');
  if (!current()) { emit('play-default'); return; }
  ensureGraph();
  const d = audio;
  if (fetching()) { loadPending = loadPending ? 0 : loading; syncPlayingClass(); startLoop(); emit('state'); return; } // starts (or not) when it arrives
  if (!d.src) { load({ startMs: parkedMs ?? 0 }); return; } // brought back from the last time, or the last try failed
  if (d.paused || d._pausing) {
    document.body.classList.add('playing');
    if (d._pausing) { clearTimeout(d._pausing); d._pausing = 0; fade(d, 1, 0.12); emit('state'); return; }
    if (ctx) fade(d, 0, 0);
    d.play().then(() => ctx && fade(d, 1, 0.16)).catch(() => document.body.classList.remove('playing'));
  } else {
    document.body.classList.remove('playing');
    if (!live()) { d.pause(); return; }
    fade(d, 0, 0.11); // a short fade instead of a hard cut (no click)
    d._pausing = setTimeout(() => { d._pausing = 0; d.pause(); }, 130);
    emit('state');
  }
}
const willPlay = () => (fetching() ? loadPending > 0 : isPlaying());
export function play() { if (!willPlay()) toggle(); }
export function pause() { if (willPlay()) toggle(); }
export function next() {
  if (P.jam) return P.jam.send('jam.next', { fromTrackId: current()?.id });
  if (P.pos < P.order.length - 1) { flushEvent(false); P.pos++; load({ via: 'next' }); }
  else if (P.shuffle === 'smart' && current()) { startRadio(current()); }
  else toast(tr('Fim da fila'));
}
export function prev() {
  if (P.jam) return P.jam.send('jam.prev');
  if (posSec() > 3 || P.pos === 0) { seekMs(0); return; }
  flushEvent(false); P.pos--; load({ via: 'prev' });
}
export function seekMs(ms) {
  if (P.jam) return P.jam.send('jam.seek', { positionMs: ms });
  if (fetching()) { holdMs = Math.max(0, ms); startLoop(); } else if (parkedMs != null) { parkedMs = Math.max(0, ms); startLoop(); } else audio.currentTime = Math.max(0, ms / 1000);
  emit('seek');
}
export function jumpTo(orderPos) { flushEvent(false); P.pos = orderPos; load({ via: 'jump' }); }

onAudio('play', () => { document.body.classList.add('playing'); emit('state'); });
onAudio('pause', () => { syncPlayingClass(); emit('state'); });
// ---------------------------------------------------------------- sleep timer
/** `at`: when the music fades out (ms epoch), or 0. `endOfTrack`: stop when the current song ends. */
export const sleep = { at: 0, endOfTrack: false, timer: 0 };
export function setSleep(min) {
  clearTimeout(sleep.timer); sleep.timer = 0;
  sleep.endOfTrack = min === 'track';
  sleep.at = typeof min === 'number' && min > 0 ? Date.now() + min * 60_000 : 0;
  if (sleep.at) sleep.timer = setTimeout(sleepNow, min * 60_000);
  emit('sleep');
}
function sleepNow() {
  sleep.at = 0; sleep.timer = 0; emit('sleep');
  if (!isPlaying()) return;
  fade(audio, 0, 8, true); // a slow 8 s fade, then pause (the next ▶ fades back in as usual)
  setTimeout(() => { if (isPlaying()) pause(); toast(tr('Timer: boa noite')); }, 8100);
}
const autoAdvance = (crossfade = 0) => {
  flushEvent(true);
  if (sleep.endOfTrack) { sleep.endOfTrack = false; emit('sleep'); document.body.classList.remove('playing'); toast(tr('Timer: fim da faixa')); return; }
  if (P.jam) { P.jam.send('jam.next', { fromTrackId: current()?.id }); return; }
  if (P.pos < P.order.length - 1) { P.pos++; load({ crossfade, via: 'auto' }); }
  else if (P.shuffle === 'smart' && current()) startRadio(current());
  else document.body.classList.remove('playing');
};
onAudio('ended', () => { if (looping()) loopBack(ab.a); else if (!audio._xfade) autoAdvance(); });
// a couple of seconds in: buffer the next song on the idle deck (instant Next); with crossfade on, start it early
onAudio('timeupdate', () => {
  if (looping()) { armLoop(); primeLoop(); return; } // a stretch on repeat: no next-song preload, no crossfade
  if (P.jam || audio._xfade || sleep.endOfTrack) return; // "stop at the end of this song": no early crossfade
  const rem = durSec() - audio.currentTime;
  if (!isFinite(rem)) return;
  const nxt = P.list[P.order[P.pos + 1]];
  if (!nxt) return;
  if (shouldPrepare({ t: audio.currentTime, rem, saveData: saveData(), hold: !!loading })) prepare(nxt);
  const xf = Math.min(dsp.crossfade || 0, durSec() / 3);
  if (xf > 0 && rem <= xf && audio !== yt && /* the official player is never mixed: its song ends */ idle()._track?.id === nxt.id && idle().readyState >= 3 && live()) { audio._xfade = true; autoAdvance(rem); }
});
// seeks: dip and fade back in, so jumps never click (the A-B jump back fades in faster: it is part of the music)
onAudio('seeking', () => { if (live() && !audio._pausing && !audio.paused) fade(audio, 0, audio._abSeek ? 0.006 : 0.012); });
onAudio('seeked', () => { if (live() && !audio._pausing) fade(audio, 1, audio._abSeek ? 0.02 : 0.07); audio._abSeek = false; armLoop(); });
onAudio('play', () => armLoop());
onAudio('pause', () => { clearTimeout(abTimer); abTimer = 0; });
const paintDur = () => $$('[data-dur]').forEach((el) => (el.textContent = fmt(durSec() * 1000)));
onAudio('loadedmetadata', paintDur);
onAudio('durationchange', paintDur);
['playing', 'ended', 'error', 'emptied', 'abort'].forEach((ev) => onAudio(ev, syncPlayingClass));
// a stream that dies mid-song (expired link, Wi-Fi/VPN change): get a fresh link once and continue from the same second
let rescue = { id: null, n: 0, ok: 0 };
// it played again for a while after the last rescue: a later failure (another network change) gets its own retry,
// while a link that dies right away still gives up after one
onAudio('playing', () => { if (rescue.id === current()?.id) rescue.ok = Date.now(); });
onAudio('error', () => {
  const t = current(), e = audio.error;
  if (!t || audio._track?.id !== t.id || !e || e.code === 1 || P.jam) return; // 1 = aborted by us (song change)
  if (rescue.id !== t.id || (rescue.ok && Date.now() - rescue.ok > 20_000)) rescue = { id: t.id, n: 0, ok: 0 };
  if (rescue.n++ < 1 && !(t.id < 0 && localFiles.has(t.id))) { load({ startMs: (audio.currentTime || 0) * 1000, fresh: true }); return; }
  toast(tr`Não deu para continuar “${t.title}”`, 'error');
  if (P.pos < P.order.length - 1) next();
});

// ---------------------------------------------------------------- A-B loop: repeat a stretch of the current song until turned off
// While a loop is on no next song is buffered, so the idle deck is free: it waits at A with the same song and, just
// before B, starts and takes over with a 12 ms crossfade (no gap at the seam). Without WebAudio: a plain seek to A.
/** Marks in seconds (or null), loop on/off and "Lembrar este trecho". They belong to the song `id`. */
export const ab = { id: null, a: null, b: null, on: false, keep: false };
let abList = (() => { try { return readSaved(localStorage.getItem(AB_KEY)); } catch { return []; } })();
let abTimer = 0, abBusy = false, abLead = LOOP_LEAD_S; // lead: how early the twin starts (learned from its start-up time)
const abRange = () => (ab.a != null && ab.b != null ? { a: ab.a, b: ab.b } : null);
/** True while the current song repeats its A-B stretch. */
export const looping = () => ab.on && !P.jam && ab.a != null && ab.b != null && ab.id != null && ab.id === current()?.id;
const rememberable = (t) => !!t && !(t.id < 0 && localFiles.has(t.id)); // files opened for this session only have no lasting id
export const abRemember = () => rememberable(current());
const leadS = () => abLead * (audio.playbackRate || 1);
function abStore(loop) {
  abList = withLoop(abList, ab.id, loop);
  try { localStorage.setItem(AB_KEY, JSON.stringify(abList)); } catch { /* private mode / storage full */ }
}
function abChanged() {
  if (ab.keep) abStore(abRange());
  emit('ab', ab);
  if (looping()) { primeLoop(); loopCheck(); armLoop(); } else { clearTimeout(abTimer); abTimer = 0; ahead(); }
}
/** A new song: its remembered loop comes back (true), otherwise the marks are cleared. */
function abForTrack(t) {
  if (ab.id === t.id) return false; // the same song again (a reload after a network error): keep everything
  const s = rememberable(t) && !P.jam ? savedLoop(abList, t.id) : null; // a Jam keeps everyone at the same second
  Object.assign(ab, { id: t.id, a: s?.a ?? null, b: s?.b ?? null, on: !!s, keep: !!s });
  clearTimeout(abTimer); abTimer = 0;
  emit('ab', ab);
  if (s) toast(tr`Loop A-B lembrado: ${clock(s.a)} a ${clock(s.b)}`);
  return !!s;
}
const noJam = () => { if (!P.jam) return true; toast(tr('O loop A-B fica desligado durante um Jam')); return false; };
/** Mark A or B at `sec` (default: now). With both marks the loop starts; marking B at the playhead goes back to A. */
export function abMark(which, sec = audio.currentTime) {
  const t = current();
  if (!t || !noJam()) return;
  if (ab.id !== t.id) Object.assign(ab, { id: t.id, a: null, b: null, on: false, keep: false });
  const dur = durSec();
  ab[which] = Math.max(0, dur ? Math.min(sec, dur) : sec);
  const L = abRange() && makeLoop(ab.a, ab.b, dur);
  if (L) Object.assign(ab, { a: L.a, b: L.b, on: true });
  abChanged();
  toast(L ? tr`Repetindo ${clock(L.a)} a ${clock(L.b)} · Shift+L liga e desliga`
    : which === 'a' ? tr`Início marcado em ${clock(ab.a)} · agora marque o fim (B)` : tr`Fim marcado em ${clock(ab.b)} · agora marque o início (A)`);
}
/** Set both marks (typed times, dragged markers). Returns the loop used, or null when it doesn't fit the song. */
export function abSet(a, b, { on = true } = {}) {
  const t = current();
  if (!t || !noJam()) return null;
  const L = makeLoop(a, b, durSec());
  if (!L) return null;
  if (ab.id !== t.id) ab.keep = false;
  Object.assign(ab, { id: t.id, a: L.a, b: L.b, on });
  abChanged();
  return L;
}
/** Shift+L and the menu: loop on or off (off = the song carries on normally from where it is). */
export function abToggle() {
  if (!noJam()) return;
  if (!abRange() || ab.id !== current()?.id) { toast(tr('Marque o início (A) e o fim (B) no botão de loop')); return; }
  ab.on = !ab.on;
  abChanged();
  toast(ab.on ? tr`Loop ligado · ${clock(ab.a)} a ${clock(ab.b)}` : tr('Loop desligado'));
}
/** Forget this song's marks (and its remembered loop). */
export function abClear() {
  if (ab.keep) abStore(null);
  Object.assign(ab, { a: null, b: null, on: false, keep: false });
  abChanged();
}
/** "Lembrar este trecho": the loop comes back, starting at A, whenever this song plays again. */
export function abKeep(keep) {
  if (!rememberable(current()) || ab.id !== current()?.id) return;
  ab.keep = !!keep && !!abRange();
  abStore(ab.keep ? abRange() : null);
  emit('ab', ab);
}

/** Park the idle deck at A with the same song, ready to take over at B. */
function primeLoop() {
  const L = looping() ? abRange() : null, d = idle(), cur = audio;
  if (!L || !live() || abBusy || fetching() || !cur.currentSrc || !d.paused) return; // the twin may still be fading out: next timeupdate
  if (d.src !== cur.currentSrc) { clearTimeout(d._retire); d.preload = 'auto'; d.src = cur.currentSrc; d._track = cur._track; d._at = Date.now(); }
  if (!d.seeking && Math.abs(d.currentTime - L.a) > 0.01) d.currentTime = L.a;
}
/** A timer for the jump, so the loop keeps its timing in a background tab (rAF stops there, timeupdate is ~4 Hz). */
function armLoop() {
  clearTimeout(abTimer); abTimer = 0;
  if (!looping() || audio.paused) return;
  const ms = msToJump(audio.currentTime, abRange(), audio.playbackRate, leadS());
  abTimer = setTimeout(() => { abTimer = 0; loopCheck(); armLoop(); }, Math.max(0, ms - 4));
}
/** Every frame and from the timer: time to go back to A? */
function loopCheck() {
  if (!looping() || abBusy || audio.paused || audio._pausing || audio.seeking) return;
  const to = loopJump(audio.currentTime, abRange(), leadS());
  if (to >= 0) loopBack(to);
}
function loopBack(a) {
  const old = audio, d = idle(), b = ab.b;
  const twin = live() && d.paused && !d.error && d.src === old.currentSrc && d.readyState >= 3 && !d.seeking && Math.abs(d.currentTime - a) < 0.05;
  if (!twin) { // plain jump: a 6 ms dip hides the seek
    const at = old.ended ? durSec(old) : old.currentTime;
    old._abSeek = true; old.currentTime = a;
    if (old.paused) old.play().catch(() => {});
    note(window.RM_PLAYER.loops, { mode: 'seek', overshootMs: Math.round((at - b) * 1000) });
    return;
  }
  abBusy = true;
  const t0 = performance.now();
  clearTimeout(d._retire);
  fade(d, 0, 0);
  audio = d; d._xfade = false;
  d.play().then(() => {
    if (audio !== d) return; // a song change got in between
    const started = (performance.now() - t0) / 1000;
    fade(d, 1, 0.012); retire(old, 0.012); // the twin is audible now: a 12 ms crossfade from B to A
    note(window.RM_PLAYER.loops, { mode: 'twin', startMs: Math.round(started * 1000), overshootMs: Math.round(((old.ended ? durSec(old) : old.currentTime) - b) * 1000) });
    abLead = Math.min(0.12, Math.max(0.015, abLead * 0.6 + started * 0.4)); // learn this device's start-up time
    setTimeout(primeLoop, 90); // the old deck rests, then waits at A for the next pass
  }).catch(() => { if (audio === d) { audio = old; old._abSeek = true; old.currentTime = a; } })
    .finally(() => { abBusy = false; armLoop(); });
}

// Listening history (append-only, idempotent) — feeds Rewind, Blends and Smart Radio.
export function flushEvent(completed) {
  if (!P.started) return;
  if (P.started.track.id < 0 && !(LOCAL && P.started.track.online)) { P.started = null; return; } // files opened from disk aren't in any catalog
  const playedMs = Math.round((audio.currentTime || 0) * 1000);
  const ev = { clientEventId: crypto.randomUUID(), trackId: P.started.track.id, startedAt: P.started.at, playedMs,
    completed, skipped: !completed && playedMs < 15000, device: 'web',
    source: P.jam ? 'jam' : /^r[áa]dio /i.test(P.source) ? 'smart' : P.shuffle !== 'off' ? 'shuffle' : 'library',
    ...(P.jam ? { jamId: P.jam.code } : {}) };
  P.started = null;
  if (playedMs < 1000) return;
  fetch('/api/play-events', { method: 'POST', keepalive: true, headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + S.token }, body: JSON.stringify({ events: [ev] }) }).catch(() => {});
}
addEventListener('pagehide', () => flushEvent(false));

// ---------------------------------------------------------------- Mini player (may live inside the Document PiP window)
export const miniEl = () => document.getElementById('mini') || window.__pipDoc?.getElementById('mini');
function paintMini(t) {
  const m = miniEl(); if (!m || !t || !m.querySelector('[data-mp-title]')) return; // stale cached HTML: skip
  const q = (sel) => m.querySelector(sel);
  q('[data-mp-title]').textContent = t.title;
  q('[data-mp-artist]').textContent = t.artist.name;
  const b = techBadge(t); q('[data-mp-badge]').textContent = (b.text || '').replace(/\s*•\s*(Local|Internet)$/, '');
  q('[data-mp-dur]').textContent = fmt(t.durationMs);
  const c = q('.mp-cover');
  c.classList.toggle('empty', !t.album.coverHash);
  c.style.backgroundImage = t.album.coverHash ? `url('${coverUrl(t.album.coverHash, 256)}')` : '';
  m.querySelector('[data-like]')?.classList.toggle('on', S.likes.has(t.id));
}
function miniLyric(idx) {
  npVerse(idx);
  const m = miniEl(); if (!m) return;
  const L = lyrics?.lines || [];
  const has = !!(lyrics?.synced && L.length);
  m.dataset.haslyr = has ? 'yes' : 'no';
  if (!has) return;
  const ro = (i) => (jaOn() && JA.mode === 'roma' && JA.roma[i]) || '';
  const line = (i) => (i < 0 ? '' : L[i] ? (ro(i) || L[i].text.trim() || '♪') : '');
  const box = m.querySelector('[data-mp-lyric]'); if (!box) return;
  box.querySelector('.ml-cur').textContent = idx < 0 ? '• • •' : line(idx);
  box.querySelector('.ml-next').textContent = line(idx + 1);
  box.classList.remove('roll'); void box.offsetWidth; box.classList.add('roll');
}

/** The verse over the visualizers: the one being sung, nothing in the breaks. */
function npVerse(idx) {
  const box = $('[data-np-verse]'); if (!box) return;
  const L = lyrics?.synced ? lyrics.lines : [], text = (jaOn() && JA.mode === 'roma' && JA.roma[idx]) || L[idx]?.text.trim() || '';
  box.hidden = !text; box.firstElementChild.textContent = text; box.firstElementChild.style.setProperty('--f', '0%');
  box.parentElement.classList.toggle('has-verse', !!text);
}
/** The lyrics as they are read now (romaji when that is the chosen reading), for the Verso visualizer; null while they are looked up. */
let shownLyr = null;
export function lyricsShown() {
  if (!lyrics) return null;
  const roma = jaOn() && JA.mode === 'roma' && JA.roma.length;
  if (!roma) return lyrics;
  if (shownLyr?.of !== lyrics || shownLyr.roma !== JA.roma) shownLyr = { of: lyrics, roma: JA.roma, l: { ...lyrics, lines: lyrics.lines.map((x, i) => (JA.roma[i] ? { t: x.t, text: JA.roma[i] } : x)) } };
  return shownLyr.l;
}

// ---------------------------------------------------------------- Now Playing paint + adaptive mood
// lyrics and the waveform are fetched once the audio is under way (or after 400 ms): the song's own link goes first
let gateOpen = null;
const openGate = () => { gateOpen?.(); gateOpen = null; };
function paintNowPlaying(t) {
  openGate();
  const gate = new Promise((r) => { gateOpen = r; setTimeout(r, 400); });
  const badge = techBadge(t);
  for (const el of $$('[data-cover]')) {
    const size = +el.dataset.cover;
    el.classList.toggle('empty', !t.album.coverHash);
    el.style.backgroundImage = t.album.coverHash ? `url('${coverUrl(t.album.coverHash, size)}')` : '';
  }
  $$('[data-np-title]').forEach((el) => (el.textContent = t.title));
  $$('[data-np-sub]').forEach((el) => (el.textContent = `${t.artist.name} · ${t.album.title}`));
  $$('[data-np-artist]').forEach((el) => (el.textContent = t.artist.name));
  $$('[data-np-source]').forEach((el) => (el.textContent = P.source));
  $$('[data-badge]').forEach((el) => { el.innerHTML = badge.text ? `${badge.lossless ? '<i class="rt-mark"></i>' : ''}${esc(badge.text)}` : ''; el.classList.toggle('lossless', badge.lossless); });
  $$('[data-dur]').forEach((el) => (el.textContent = fmt(t.durationMs)));
  $$('[data-like]').forEach((el) => el.classList.toggle('on', S.likes.has(t.id)));
  // PC app: keep the window/process title as just the app name (Task Manager shows "WebView2: <title>")
  document.title = window.__TAURI_INTERNALS__ || window.__TAURI__ ? APP_NAME : `${t.title} — ${APP_NAME}`;
  paintMini(t);
  applyMood(t.album.coverHash);
  loadWaveform(t, gate);
  loadLyrics(t, gate);
  if ('mediaSession' in navigator) {
    navigator.mediaSession.metadata = new MediaMetadata({
      title: t.title, artist: t.artist.name, album: t.album.title,
      artwork: t.album.coverHash ? [512, 1024].map((s) => ({ src: coverUrl(t.album.coverHash, s), sizes: `${s}x${s}`, type: 'image/webp' })) : [{ src: '/assets/icon-512-maskable.png', sizes: '512x512', type: 'image/png' }],
    });
  }
  emit('queue');
}
on('likes', () => { const t = current(); if (t) { $$('[data-like]').forEach((el) => el.classList.toggle('on', S.likes.has(t.id))); paintMini(t); } });
export const repaintMini = () => { paintMini(current()); miniLyric(lyricIdx); };

const moodCache = new Map();
function applyMood(hash) {
  const root = document.documentElement.style;
  const names = ['--dyn-1', '--dyn-2', '--cap', '--on-cap', '--cap-ink', '--cap-dim', '--cap-lit']; // from the third on: the Capa style (skins.css)
  const set = (vals) => names.forEach((n, i) => root.setProperty(n, vals[i]));
  if (!hash) { names.forEach((n) => root.removeProperty(n)); return; } // the theme's own mood (tokens.css / look.css)
  if (moodCache.has(hash)) return set(moodCache.get(hash));
  const img = new Image();
  img.onload = () => {
    try {
      const c = document.createElement('canvas'); c.width = c.height = 24;
      const g = c.getContext('2d', { willReadFrequently: true }); g.drawImage(img, 0, 0, 24, 24);
      const d = g.getImageData(0, 0, 24, 24).data, buckets = new Map();
      for (let i = 0; i < d.length; i += 4) {
        const [h, s, l] = rgbToHsl(d[i], d[i + 1], d[i + 2]);
        if (l < 0.08 || l > 0.95) continue;
        const key = Math.round(h * 12) % 12;
        const b = buckets.get(key) || { n: 0, h: 0, s: 0, l: 0 };
        const w = 0.3 + s; b.n += w; b.h += h * w; b.s += s * w; b.l += l * w; buckets.set(key, b);
      }
      const main = [...buckets.values()].sort((x, y) => y.n - x.n).slice(0, 2);
      const cap = coverPaint(...(main[0] ? [main[0].h / main[0].n, main[0].s / main[0].n, main[0].l / main[0].n] : [0, 0, 0.16]));
      const top = main.map((b) => hsl(b.h / b.n, Math.min(0.7, Math.max(0.4, b.s / b.n)), Math.min(0.45, Math.max(0.3, b.l / b.n))));
      const pair = [top[0] || '#5c0915', top[1] || top[0] || '#1c1919', cap.bg, cap.on, cap.ink, cap.dim, cap.lit];
      moodCache.set(hash, pair); set(pair);
    } catch { /* ignore */ }
  };
  img.crossOrigin = 'anonymous'; // internet covers: without it their pixels can't be read
  img.src = coverUrl(hash, 128);
}
function rgbToHsl(r, g, b) {
  r /= 255; g /= 255; b /= 255;
  const max = Math.max(r, g, b), min = Math.min(r, g, b), l = (max + min) / 2;
  if (max === min) return [0, 0, l];
  const d = max - min, s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
  const h = max === r ? (g - b) / d + (g < b ? 6 : 0) : max === g ? (b - r) / d + 2 : (r - g) / d + 4;
  return [h / 6, s, l];
}
const hsl = (h, s, l) => `hsl(${Math.round(h * 360)} ${Math.round(s * 100)}% ${Math.round(l * 100)}%)`;

// ---------------------------------------------------------------- Waveseek (Poweramp-style)
let peaks = null;
async function loadWaveform(t, gate) {
  peaks = null;
  $$('.seek').forEach((s) => s.classList.remove('has-wf'));
  if (t.id < 0) return;
  if (!t.hasWaveform) return;
  await gate;
  if (current()?.id !== t.id) return;
  try {
    const w = await api(`/api/tracks/${t.id}/waveform`);
    if (current()?.id !== t.id) return;
    peaks = w.peaks; drawWaveforms();
  } catch { /* plain bar fallback */ }
}
export function drawWaveforms() {
  if (!peaks) return;
  for (const seek of $$('.seek')) {
    const track = $('.seek-track', seek);
    let base = $('canvas.wf-base', track), played = $('canvas.wf-played', track);
    if (!base) {
      base = document.createElement('canvas'); base.className = 'wf wf-base';
      played = document.createElement('canvas'); played.className = 'wf wf-played';
      track.prepend(base, played);
    }
    const w = track.clientWidth, h = track.clientHeight, dpr = devicePixelRatio || 1;
    if (!w) continue;
    // zipper teeth: 2 px bars every 6 px (3 / 6 on the big seek), square ends; colours come from the seek's own scope
    const bar = seek.classList.contains('seek-lg') ? 3 : 2, step = 6;
    const n = Math.floor(w / step);
    const css = getComputedStyle(seek), tooth = css.getPropertyValue('--wf-tooth').trim() || 'rgba(236,228,216,0.3)', hot = css.getPropertyValue('--kakugan').trim() || '#e0142f';
    for (const [cv, color] of [[base, tooth], [played, hot]]) {
      cv.width = w * dpr; cv.height = h * dpr;
      const g = cv.getContext('2d'); g.scale(dpr, dpr);
      g.fillStyle = color;
      for (let i = 0; i < n; i++) {
        const a = Math.floor(i / n * peaks.length), b = Math.max(a + 1, Math.floor((i + 1) / n * peaks.length));
        let m = 0; for (let j = a; j < b; j++) m = Math.max(m, peaks[j]);
        const bh = Math.max(4, Math.round(m * (h - 2)));
        g.fillRect(i * step + (step - bar) / 2, Math.round((h - bh) / 2), bar, bh);
      }
    }
    seek.classList.add('has-wf');
  }
}
on('side', drawWaveforms); // the teeth are drawn in the theme's colours
addEventListener('resize', () => { clearTimeout(drawWaveforms.t); drawWaveforms.t = setTimeout(drawWaveforms, 120); });

// ---------------------------------------------------------------- Lyrics (SpiceLyrics-style)
let lyrics = null, lyricIdx = -2, userScrollUntil = 0;
// Japanese songs (see romanize below): chosen mode, romaji per line, loading state, tokenizer worker, text → romaji cache
const JA = { mode: jaMode((() => { try { return localStorage.getItem('rt_ja_mode'); } catch { return null; } })()), roma: [], state: 'none', worker: null, seq: 0, wait: new Map(), cache: new Map() };
const jaOn = () => JA.state === 'ready' || JA.state === 'loading';
/** Length (s) of the audio on the live deck, once known: an internet song may be another cut than the catalogue's. */
const cutSecs = (t) => (LOCAL && audio._track?.id === t.id && audio.duration > 0 && isFinite(audio.duration) ? Math.round(audio.duration) : 0);
let lyricSecs = 0; // the length the lyrics on screen were looked up with
let cutAsked = false; // the lyrics on screen were already compared with the video that plays
/** Timed lyrics were made for somebody else's copy of the song: once the audio is here, its sound (and a video's captions) put them in place. */
function followCut(t) {
  const secs = cutSecs(t);
  if (audio === yt) { if (secs && lyrics?.status === 'video') loadLyrics(t, null, true); return; } // its sound can't be heard: the lyrics keep the times they came with
  if (cutAsked || !LOCAL || !secs || !(lyrics?.lines.length || lyrics?.status === 'video') || Math.abs(secs - lyricSecs) > 2) return;
  cutAsked = true; settled(audio, () => { if (current()?.id === t.id) loadLyrics(t, null, 'cut'); });
}
/** The song plays without hurry for data before anything else asks for it. */
const settled = (d, fn) => (d.readyState >= 4 ? fn() : d.addEventListener('canplaythrough', fn, { once: true }));
const cutUrl = (t, d, ear = '') => `/api/tracks/${t.id}/lyrics?cut=1${ear && `&ear=${ear}`}&src=${encodeURIComponent(d.currentSrc || d.src)}`;
/** Under the lyrics: the app is hearing the song to put them in place, or could (local/listen.js). '' = nothing to say. */
async function paintEar(what) {
  if (!LOCAL) return;
  clearTimeout(paintEar.t);
  const id = current()?.id, turn = paintEar.n = (paintEar.n ?? 0) + 1, L = what && await import('/local/listen.js').catch(() => null), s = L ? await L.state() : null;
  if (current()?.id !== id || turn !== paintEar.n) return;
  const html = !s?.able ? '' : s.getting ? `<span>${tr`Baixando o que falta para ouvir as músicas: ${s.percent}%`}</span>`
    : what === 'busy' ? `<span>${tr('Ouvindo a música para acertar a letra…')}</span>`
      : what === 'offer' && !s.asked ? `<span>${tr('A letra pode estar fora do tempo. O app pode ouvir a música e acertar (baixa 190 MB uma vez).')}</span><button type="button" class="btn-ghost" data-ear-on>${tr('Ativar')}</button><button type="button" class="btn-ghost" data-ear-no>${tr('Agora não')}</button>` : '';
  for (const box of $$('[data-lyrics]')) {
    const bar = timeBar(box); let el = bar.nextElementSibling;
    if (!el?.classList.contains('ly-ear')) {
      el = document.createElement('div'); el.className = 'ly-ear'; el.setAttribute('role', 'status');
      for (const k of ['pane', 'ppane']) if (box.dataset[k]) el.dataset[k] = box.dataset[k]; // shown and hidden with its box
      el.hidden = box.hidden; bar.after(el);
    }
    if (el.innerHTML !== html) el.innerHTML = html;
  }
  if (s?.getting) paintEar.t = setTimeout(() => paintEar(what), 1000);
}
document.addEventListener('click', async (e) => {
  const on = e.target.closest('[data-ear-on]'); if (!on && !e.target.closest('[data-ear-no]')) return;
  const L = await import('/local/listen.js');
  if (!on) { L.notNow(); paintEar(''); return; }
  on.disabled = true; paintEar.t = setTimeout(() => paintEar('offer'), 300);
  try { await L.turnOn(); } catch { toast(tr('Não consegui baixar. Tente de novo em Ajustes › Letras.'), 'error'); paintEar(''); return; }
  const t = current(); if (t) { paintEar('busy'); loadLyrics(t, null, 'ear'); }
});
/** The next song's lyrics are found and put on its time while this one plays. */
function lyricsAhead(t, d) {
  if (!LOCAL || saveData()) return;
  settled(d, async () => { if (d._track?.id !== t.id || !(d.duration > 0)) return; try { await api(`/api/tracks/${t.id}/lyrics?secs=${Math.round(d.duration)}`); if (d._track?.id === t.id && (await api(cutUrl(t, d))).ear === true && d._track?.id === t.id) await api(cutUrl(t, d, 'next')); } catch { /* asked again when it plays */ } });
}
async function loadLyrics(t, gate, again = false) { // again: the same song, looked up with its real length ('cut': placed by its video, 'ear': by its words, which takes a minute); what is on screen stays until then
  const boxes = $$('[data-lyrics]'), clear = () => { lyrics = null; tapping = false; paintLyricTime(); lyricIdx = -2; JA.roma = []; miniLyric(-1); jaPaint(false); };
  const placing = again === 'cut' || again === 'ear';
  if (!again) { clear(); paintEar(''); }
  if (!placing) cutAsked = false;
  if (t.id < 0 && !t.online) { boxes.forEach((b) => (b.innerHTML = `<p class="lyric-empty rt-tech"><i class="rt-mark"></i> ${tr('Arquivo local')}</p>`)); return; }
  if (!again) boxes.forEach((b) => (b.innerHTML = countdown(tr('Buscando letra'))));
  await gate;
  if (current()?.id !== t.id) return;
  let l;
  const secs = cutSecs(t); if (!placing) lyricSecs = secs || Math.round((t.durationMs || 0) / 1000);
  try { l = await api(placing ? cutUrl(t, audio, again === 'ear' ? 'now' : '') : `/api/tracks/${t.id}/lyrics${secs ? `?secs=${secs}` : ''}`); } catch { l = { lines: [] }; }
  if (current()?.id !== t.id) return;
  if (audio === yt && l.status === 'video') l = { ...l, status: 'none' };
  if (placing) { paintEar(again === 'ear' || !l.ear ? '' : l.ear === true ? 'busy' : 'offer'); if (again === 'cut' && l.ear === true) loadLyrics(t, null, 'ear'); }
  if (l.moved && ownTime(times, t.id)) keepTimes(withTime(times, t.id, 0)); // corrected by hand before: that was for the old times
  if (again) { if ((l.status === 'error' && lyrics?.lines.length) || (JSON.stringify(l.lines) === JSON.stringify(lyrics?.lines) && l.status === lyrics?.status)) { followCut(t); return; } clear(); }
  lyrics = l; paintLyricTime();
  const ja = isJapanese(l.lines);
  const empty = { pending: tr('Ainda procurando a letra (LRCLIB)'), video: tr('Procurando a letra no vídeo…'), ear: tr('Ouvindo a música para achar a letra…'), error: tr('Não consegui buscar a letra. Toque para tentar de novo.'), off: tr('A busca de letras está desligada nos Ajustes') }[l.status] ?? tr('Sem letra para esta faixa');
  const html = !l.lines.length
    ? `<p class="lyric-empty rt-tech"${l.status === 'error' ? ' data-lyric-retry' : ''}><i class="rt-mark"></i> ${empty}</p>${LOCAL && l.status !== 'off' ? `<p class="lyric-find"><button class="btn-ghost" data-lyric-find>${tr('Procurar letra')}</button></p>` : ''}`
    : l.lines.map((x, i) => {
      const nextT = l.lines[i + 1]?.t ?? x.t + 5000;
      const gap = l.synced && !x.text.trim() && nextT - x.t > 4000;
      const cjk = ja || hasCJK(x.text); // a Japanese song keeps one size for all its lines, Latin ones included
      const main = x.words
        ? x.words.map((w, k) => `<span class="w" data-wt="${w.t}">${esc(w.text)}</span>${k < x.words.length - 1 && w.sp !== false ? ' ' : ''}`).join('')
        : `<span class="lt">${gap ? '• • •' : esc(x.text) || '♪'}</span>`;
      // Japanese songs: the original sits in .lo so "Romaji" can swap it for the reading (.lro) added later
      return `<p class="lyric${l.synced ? '' : ' plain'}${gap ? ' gap' : ''}${cjk ? ' cjk' : ''}" data-li="${i}">${ja ? `<span class="lo"${needsRomaji(x.text) ? ' lang="ja"' : ''}>${main}</span>` : main}${x.sub ? `<span class="lsub">${esc(x.sub)}</span>` : ''}</p>`;
    }).join('') + (LOCAL ? `${l.heard ? `<p class="lyric-note">${tr('Letra ouvida automaticamente: pode ter palavras erradas.')}</p>` : ''}<p class="lyric-find"><button class="btn-ghost" data-lyric-find>${tr('Letra errada? Procurar outra')}</button></p>` : '');
  boxes.forEach((b) => { b.innerHTML = html; b.classList.toggle('synced', !!l.synced); });
  startLoop(); // paused on a new song: paint the first line anyway
  miniLyric(-1);
  if (ja) romanize(l);
  followCut(t);
}

// the audio arrived and it is another cut of the song: its lyrics have other times
onAudio('loadedmetadata', () => {
  const t = current(), secs = t && cutSecs(t);
  if (secs && lyricSecs && Math.abs(secs - lyricSecs) > 2) loadLyrics(t, null, true); else if (secs) followCut(t);
});

// ---------------------------------------------------------------- lyrics on time (js/lyric-time.js)
let times = readTimes((() => { try { return localStorage.getItem(TIME_KEY); } catch { return null; } })()), timeAll = false, tapping = false, late = 0;
function keepTimes(v) { times = v; try { localStorage.setItem(TIME_KEY, JSON.stringify(v)); } catch { /* private mode: until the app closes */ } }
const songShift = () => shiftOf(times, current()?.id);
/** The song position the lyrics follow: what is heard now (the output, a Bluetooth headphone above all, plays late) plus the user's correction. */
export function lyricMs() {
  const now = live() && isPlaying() ? ctx.outputLatency || ctx.baseLatency || 0 : late;
  late = Math.abs(now - late) > 0.12 ? now : late + (now - late) * 0.08; // the reading trembles by a few ms: follow it slowly
  return heardMs(posSec() * 1000, isPlaying() ? late : 0, dsp.rate) + songShift();
}
/** Under each lyrics box: later / earlier, for this song or for all of them. */
function timeBar(box) {
  if (box.nextElementSibling?.classList.contains('ly-time')) return box.nextElementSibling;
  const bar = document.createElement('div');
  bar.className = 'ly-time'; bar.setAttribute('role', 'group'); bar.setAttribute('aria-label', tr('Tempo da letra'));
  for (const k of ['pane', 'ppane']) if (box.dataset[k]) bar.dataset[k] = box.dataset[k]; // shown and hidden with its box
  bar.hidden = box.hidden;
  bar.innerHTML = `<button type="button" data-lt="-1">${tr('Atrasar')}</button><output aria-live="polite"></output><button type="button" data-lt="1">${tr('Adiantar')}</button><button type="button" data-lt-tap aria-pressed="false" title="${tr('Clique no verso que está tocando agora')}">${tr('Marcar verso')}</button><button type="button" class="lt-all" data-lt-all aria-pressed="false" title="${tr('Para fones que tocam com atraso')}">${tr('Em todas')}</button>`;
  bar.addEventListener('click', (e) => {
    const b = e.target.closest('[data-lt]');
    if (b) {
      const id = timeAll ? null : current()?.id;
      if (id === undefined) return;
      keepTimes(withTime(times, id, (id == null ? times.all : ownTime(times, id)) + +b.dataset.lt * STEP_MS));
      startLoop();
    } else if (e.target.closest('[data-lt-tap]')) tapping = !tapping;
    else if (e.target.closest('[data-lt-all]')) timeAll = !timeAll; else return;
    paintLyricTime();
  });
  box.after(bar);
  return bar;
}
function paintLyricTime() {
  for (const box of $$('[data-lyrics]')) {
    const bar = timeBar(box); bar.classList.toggle('on', !!lyrics?.synced);
    bar.querySelector('output').textContent = showTime(timeAll ? times.all : ownTime(times, current()?.id), lang);
    bar.querySelector('[data-lt-tap]').setAttribute('aria-pressed', String(tapping)); bar.classList.toggle('tapping', tapping);
    if (tapping) bar.querySelector('output').textContent = tr('Clique no verso que está tocando agora');
    bar.querySelector('.lt-all').setAttribute('aria-pressed', String(timeAll));
  }
}

// ---------------------------------------------------------------- Japanese: romaji under the original
// kuromoji (+ its ~18 MB dictionary) runs in a worker started only for songs with kana, so nobody else pays for it;
// the lyrics show at once and the readings are added when ready. Mode: Original · Romaji · Os dois (default).
const whenIdle = () => new Promise((r) => (window.requestIdleCallback ? requestIdleCallback(r, { timeout: 400 }) : setTimeout(r, 16)));
function jaTokenize(lines) {
  if (!JA.worker) {
    const w = JA.worker = new Worker('/js/ja-worker.js');
    const fail = (msg) => { for (const x of JA.wait.values()) x.reject(new Error(msg)); JA.wait.clear(); w.terminate(); if (JA.worker === w) JA.worker = null; };
    w.onmessage = ({ data }) => {
      const x = JA.wait.get(data.id); JA.wait.delete(data.id);
      if (data.error) { x?.reject(new Error(data.error)); fail(data.error); } else x?.resolve(data.tokens); // a broken dictionary load is retried next song
    };
    w.onerror = (e) => { e.preventDefault(); fail('worker'); };
  }
  const id = ++JA.seq;
  return new Promise((resolve, reject) => { JA.wait.set(id, { resolve, reject }); JA.worker.postMessage({ id, lines }); });
}
async function romanize(l) {
  jaPaint(true, 'loading');
  try {
    const todo = uniqueJaLines(l.lines.map((x) => x.text)).filter((s) => !JA.cache.has(s));
    if (todo.length) {
      const tokens = await jaTokenize(todo);
      if (JA.cache.size > 3000) JA.cache.clear();
      for (let i = 0; i < todo.length; i += 24) { // a few lines per idle slice: playback never stutters
        await whenIdle();
        for (let k = i; k < Math.min(todo.length, i + 24); k++) JA.cache.set(todo[k], romanizeTokens(tokens[k]));
      }
    }
  } catch { if (lyrics === l) jaPaint(false); return; } // no dictionary (offline, blocked): original only, no toggle
  if (lyrics !== l) return;
  JA.roma = l.lines.map((x) => (needsRomaji(x.text) && JA.cache.get(x.text)) || '');
  await whenIdle();
  if (lyrics !== l) return;
  for (const box of $$('[data-lyrics]')) {
    for (const p of box.querySelectorAll('.lyric[data-li]')) {
      const ro = JA.roma[+p.dataset.li];
      if (!ro || p.querySelector('.lro')) continue;
      const s = document.createElement('span'); s.className = 'lro'; s.lang = 'ja-Latn';
      const r = document.createElement('span'); r.className = 'lr'; r.textContent = ro; s.append(r); // inline: the wipe flows line by line
      p.insertBefore(s, p.querySelector('.lsub')); p.classList.add('has-ro');
    }
  }
  jaPaint(true, 'ready');
  recenter();
}
/** Lines changed height (romaji added, mode switched): scroll the active line back to its place and repaint the mini line. */
function recenter() { miniLyric(lyricIdx); lyricIdx = -2; startLoop(); }
/** The Original · Romaji · Os dois switch above each lyrics box (shown for Japanese songs only). */
function jaBar(box) {
  if (box.previousElementSibling?.classList.contains('ja-bar')) return box.previousElementSibling;
  const bar = document.createElement('div');
  bar.className = 'ja-bar'; bar.setAttribute('role', 'radiogroup'); bar.setAttribute('aria-label', tr('Letra em japonês'));
  for (const k of ['pane', 'ppane']) if (box.dataset[k]) bar.dataset[k] = box.dataset[k]; // shown and hidden with its box
  bar.hidden = box.hidden;
  bar.innerHTML = `<span class="ja-k rt-kanji" aria-hidden="true">あ</span>${[['orig', 'Original'], ['roma', 'Romaji'], ['both', tr('Os dois')]]
    .map(([m, label]) => `<button type="button" role="radio" data-ja-mode="${m}" aria-checked="false">${label}</button>`).join('')}<span class="ja-st" aria-live="polite"></span>`;
  bar.addEventListener('click', (e) => {
    const b = e.target.closest('[data-ja-mode]'); if (!b) return;
    JA.mode = b.dataset.jaMode; try { localStorage.setItem('rt_ja_mode', JA.mode); } catch { /* private mode */ }
    jaPaint(true, JA.state); recenter();
  });
  box.before(bar);
  return bar;
}
function jaPaint(on, state = 'none') {
  JA.state = on ? state : 'none';
  for (const box of $$('[data-lyrics]')) {
    if (on) box.dataset.ja = JA.mode; else delete box.dataset.ja;
    const bar = on ? jaBar(box) : box.previousElementSibling?.classList.contains('ja-bar') ? box.previousElementSibling : null;
    if (!bar) continue;
    bar.classList.toggle('on', on);
    for (const b of bar.querySelectorAll('[data-ja-mode]')) b.setAttribute('aria-checked', String(b.dataset.jaMode === JA.mode));
    bar.querySelector('.ja-st').textContent = state === 'loading' ? tr('Preparando romaji') : '';
  }
}
/** Brings the line being sung to its place in a lyrics box, unless the user is reading around. */
function centerLine(box, smooth) {
  const act = box.children[Math.max(0, lyricIdx)];
  if (act && Date.now() > userScrollUntil && box.offsetParent) box.scrollTo({ top: box.scrollTop + act.getBoundingClientRect().top - box.getBoundingClientRect().top - box.clientHeight * 0.38, behavior: smooth && !calm() ? 'smooth' : 'auto' });
}
// a lyrics box that has just been opened (or resized) starts at the line being sung, not at the top
const boxSizes = new ResizeObserver((es) => { for (const { target } of es) if (lyrics?.synced && lyricIdx >= 0) centerLine(target, false); });
$$('[data-lyrics]').forEach((b) => boxSizes.observe(b));
function syncLyrics(ms) {
  if (!lyrics?.synced || !lyrics.lines.length) return;
  const L = lyrics.lines;
  let lo = 0, hi = L.length - 1, idx = -1;
  while (lo <= hi) { const m = (lo + hi) >> 1; if (L[m].t <= ms + 150) { idx = m; lo = m + 1; } else hi = m - 1; }
  if (idx !== lyricIdx) {
    lyricIdx = idx;
    emit('lyric', idx);
    miniLyric(idx);
    for (const box of $$('[data-lyrics]')) {
      for (const p of box.children) {
        const d = Math.abs(+p.dataset.li - idx);
        p.classList.toggle('active', d === 0);
        p.classList.toggle('dist-1', d === 1);
        p.classList.toggle('dist-2', d >= 2);
        p.classList.toggle('past', +p.dataset.li < idx);
      }
      centerLine(box, true);
    }
  }
  const mc = miniEl()?.querySelector('.ml-cur'), vc = $('#np.mode-milkdrop [data-np-verse] span');
  if ((mc || vc) && L[idx]) { // karaoke fill of the mini player's line (word timings when present)
    const x = L[idx], nT = L[idx + 1]?.t ?? x.t + 5000;
    const end = x.words?.length ? x.words[x.words.length - 1].t + 400 : x.t + Math.min(nT - x.t, Math.max(2500, singMs(x.text)));
    const f = `${(Math.min(1, Math.max(0, (ms - x.t) / Math.max(1, end - x.t))) * 100).toFixed(1)}%`;
    mc?.style.setProperty('--f', f); vc?.style.setProperty('--f', f);
  }
  const words = $$('[data-lyrics] .lyric.active .w');
  for (const w of words) w.classList.toggle('sung', +w.dataset.wt <= ms + 80);
  // line-level karaoke when there are no word timings: the inline span's background flows line by line, in reading order.
  // The romaji line (.lro) always wipes this way, timed by the words when there are any.
  const cur = L[idx];
  if (cur && (!cur.words || JA.roma[idx])) {
    const nextT = L[idx + 1]?.t ?? cur.t + 5000;
    const gap = !cur.text.trim() && nextT - cur.t > 4000;
    const span = Math.max(1, cur.words?.length ? cur.words[cur.words.length - 1].t + 400 - cur.t
      : gap ? nextT - cur.t - 400 : Math.min(nextT - cur.t, Math.max(2500, singMs(cur.text))));
    const f = `${(Math.min(1, Math.max(0, (ms - cur.t) / span)) * 100).toFixed(2)}%`;
    for (const el of $$(cur.words ? '[data-lyrics] .lyric.active .lro' : '[data-lyrics] .lyric.active .lt, [data-lyrics] .lyric.active .lro')) el.style.setProperty('--f', f);
  }
}
/** Text of the synced lyrics line being sung now ('' when there is none). Read-only hook for extensions. */
export const lyricLine = () => (lyrics?.synced && lyrics.lines[lyricIdx]?.text?.trim()) || '';
export function lyricBoxEvents(box) {
  const mark = () => { userScrollUntil = Date.now() + 4000; box.classList.add('reading'); clearTimeout(box._rt); box._rt = setTimeout(() => box.classList.remove('reading'), 4000); };
  box.addEventListener('wheel', mark, { passive: true });
  box.addEventListener('touchmove', mark, { passive: true });
  box.addEventListener('click', (e) => {
    if (e.target.closest('[data-lyric-find]')) { findLyric(); return; }
    if (e.target.closest('[data-lyric-retry]')) { const t = current(); if (t) loadLyrics(t); return; }
    const p = e.target.closest('.lyric');
    if (!p || !lyrics?.synced) return;
    userScrollUntil = 0; box.classList.remove('reading');
    if (tapping) { // "this is the line playing now": the lyrics move, the song doesn't
      const t = current(); tapping = false;
      if (t) keepTimes(tapTime(times, t.id, lyrics.lines[+p.dataset.li].t, lyricMs()));
      paintLyricTime(); recenter(); return;
    }
    seekMs(Math.max(0, lyrics.lines[+p.dataset.li].t - songShift()));
  });
}

/** Pick the lyrics by hand: the search words are the user's, the choice stays with the song. */
async function findLyric() {
  const t = current(); if (!t) return;
  const { searchWords } = await import('/local/lrc.js');
  modal(`<h2>${tr('Procurar letra')}</h2>
    <form class="inline-form lf-form"><input class="input" name="q" value="${esc(searchWords(t.title, t.artist?.name))}" aria-label="${tr('Artista e música')}" autocomplete="off"><button class="btn-primary">${tr('Buscar')}</button></form>
    <div class="lf-list" aria-live="polite"></div>`, { onMount: (el, close) => {
    const list = $('.lf-list', el), form = $('form', el); let found = [], turn = 0;
    const go = async () => {
      const q = form.q.value.trim(), mine = ++turn; if (!q) return;
      list.innerHTML = countdown(tr('Buscando letra'));
      try { found = await api(`/api/tracks/${t.id}/lyrics/search?q=${encodeURIComponent(q)}`); } catch (e) { if (mine === turn) list.innerHTML = `<p class="dim">${esc(e.message)}</p>`; return; }
      if (mine !== turn) return;
      list.innerHTML = found.length ? found.map((x, i) => `<button class="lf-hit" data-i="${i}"><b>${esc(x.title)}</b><span>${esc(x.artist)}</span><small class="rt-tech">${fmt(x.secs * 1000)} · ${x.synced ? tr('no tempo da música') : tr('só o texto')}</small></button>`).join('') : `<p class="dim">${tr('Nada encontrado. Tente só o nome da música.')}</p>`;
    };
    form.addEventListener('submit', (e) => { e.preventDefault(); go(); });
    list.addEventListener('click', async (e) => {
      const b = e.target.closest('[data-i]'); if (!b) return;
      await post(`/api/tracks/${t.id}/lyrics`, { text: found[+b.dataset.i].text }, 'PUT');
      close(); if (current()?.id === t.id) loadLyrics(t);
    });
    go();
  } });
}

// ---------------------------------------------------------------- progress loop + seek (transform/clip only)
let raf = 0;
function paintProgress(d, ms, p, mm) {
  // read every width first, then write (a read after a write forces a layout per bar, every frame)
  const bars = $$('.seek-track').filter((tr) => !tr.closest('.seek').classList.contains('dragging')).map((tr) => [tr, tr.clientWidth]);
  for (const [tr, w] of bars) { tr.style.setProperty('--p', p); tr.style.setProperty('--px', `${(p * w).toFixed(1)}px`); }
  $('.mini-progress')?.style.setProperty('--p', p);
  $('.eye')?.style.setProperty('--p', p); // Kakugan's Início (js/skins.js)
  const cur = fmt(ms);
  if (mm && !mm.hidden) { mm.querySelector('[data-mp-seek]')?.style.setProperty('--p', p); const mc = mm.querySelector('[data-mp-cur]'); if (mc && mc.textContent !== cur) mc.textContent = cur; }
  if (!$('.seek.dragging')) $$('[data-cur]').forEach((el) => { if (el.textContent !== cur) el.textContent = cur; });
}
function tick() {
  const d = durSec(), ms = posSec() * 1000, p = d ? Math.min(1, posSec() / d) : 0;
  syncPlayingClass();
  const mm = miniEl(), mini = mm && !mm.hidden, np = $('#np');
  if (mini || audio.paused || !np?.classList.contains('mode-milkdrop') || !np.classList.contains('open') || np.classList.contains('ui-on')) paintProgress(d, ms, p, mm); // nothing of it shows over a visualizer
  if (ab.on) loopCheck();
  syncLyrics(lyricMs());
  if (mini) drawLiveWave();
  if (audio.paused && !loadPending && performance.now() - wokeAt > 600) { raf = 0; return; } // paused: a last paint, then sleep
  raf = requestAnimationFrame(tick);
}
let wokeAt = 0;
const startLoop = () => { wokeAt = performance.now(); if (!raf && !document.hidden) raf = requestAnimationFrame(tick); };
['play', 'playing', 'seeked', 'loadedmetadata', 'emptied'].forEach((ev) => onAudio(ev, startLoop));
const stopLoop = () => { cancelAnimationFrame(raf); raf = 0; };
document.addEventListener('visibilitychange', () => {
  document.body.classList.toggle('bg-paused', document.hidden); // zero GPU in background
  document.hidden ? stopLoop() : startLoop();
});
startLoop();

export function bindSeek(seek) {
  const track = $('.seek-track', seek);
  const at = (e) => { const r = track.getBoundingClientRect(); return Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)); };
  const dur = () => durSec();
  const show = (p) => {
    track.style.setProperty('--p', p);
    track.style.setProperty('--px', `${p * track.clientWidth}px`);
    $('[data-cur]', seek).textContent = fmt(p * dur() * 1000);
    seek.style.setProperty('--hover', p);
  };
  track.addEventListener('pointerdown', (e) => { if (!dur()) return; track.setPointerCapture(e.pointerId); seek.classList.add('dragging'); show(at(e)); });
  track.addEventListener('pointermove', (e) => { if (seek.classList.contains('dragging')) show(at(e)); });
  track.addEventListener('pointerup', (e) => {
    if (!seek.classList.contains('dragging')) return;
    seek.classList.remove('dragging');
    seekMs(at(e) * dur() * 1000);
  });
  track.addEventListener('pointercancel', () => seek.classList.remove('dragging'));
}

// ---------------------------------------------------------------- live wave (mini player)
const waveBars = new Float32Array(40);
let freq;
function drawLiveWave() {
  const cv = document.querySelector('#miniWave') || window.__pipDoc?.querySelector('#miniWave');
  if (!cv || !analyser || !cv.offsetParent && !window.__pipDoc) return;
  freq ??= new Uint8Array(analyser.frequencyBinCount);
  analyser.getByteFrequencyData(freq);
  const w = cv.clientWidth, h = cv.clientHeight, dpr = devicePixelRatio || 1;
  if (!w) return;
  if (cv.width !== w * dpr) { cv.width = w * dpr; cv.height = h * dpr; }
  const g = cv.getContext('2d');
  g.setTransform(dpr, 0, 0, dpr, 0, 0);
  g.clearRect(0, 0, w, h);
  const n = waveBars.length, bw = w / n;
  for (let i = 0; i < n; i++) {
    const bin = Math.floor(Math.pow(i / n, 1.8) * freq.length * 0.7) + 1;
    const v = audio.paused ? 0 : freq[bin] / 255;
    waveBars[i] += (v - waveBars[i]) * (v > waveBars[i] ? 0.35 : 0.12); // fast attack, soft decay
    const bh = Math.max(2, waveBars[i] * h);
    g.globalAlpha = 0.4 + waveBars[i] * 0.6;
    g.fillStyle = waveBars[i] > 0.62 ? '#e0142f' : '#ece4d8';
    g.fillRect(Math.round(i * bw + bw * 0.3), Math.round(h - bh), Math.max(2, Math.round(bw * 0.4)), Math.round(bh));
  }
  g.globalAlpha = 1;
}

// ---------------------------------------------------------------- MilkDrop (butterchurn, lazy)
let viz = null, vizCanvas = null, vizRaf = 0, vizPresets = null, vizKeys = [], vizGen = 0;
const loadScript = (src) => new Promise((res, rej) => { const s = document.createElement('script'); s.src = src; s.onload = res; s.onerror = rej; document.head.append(s); });
/** MilkDrop draws at most ~1.3 MP (a 4K / 150 % window would otherwise render 4–8× the pixels and stutter); CSS scales it up. */
function vizSize(canvas) {
  const r = canvas.getBoundingClientRect(), dpr = Math.min(devicePixelRatio || 1, 1.5);
  let w = Math.max(2, Math.round(r.width * dpr)), h = Math.max(2, Math.round(r.height * dpr));
  const k = Math.min(1, Math.sqrt(1_300_000 / (w * h)));
  return [Math.round(w * k), Math.round(h * k)];
}
let vizRO = null;
const breath = () => new Promise((r) => setTimeout(r, 30));
export async function startVisualizer(canvas) {
  ensureGraph();
  if (!ctx) return toast(tr('Visualizador indisponível neste navegador'));
  const gen = ++vizGen;
  cancelAnimationFrame(vizRaf); vizRaf = 0; // never two render loops at once
  try {
    if (!window.butterchurn) {
      await loadScript('https://cdn.jsdelivr.net/npm/butterchurn@2.6.7/lib/butterchurn.min.js');
      await loadScript('https://cdn.jsdelivr.net/npm/butterchurn-presets@2.4.7/lib/butterchurnPresets.min.js');
    }
    if (gen !== vizGen) return; // closed / switched while the scripts were loading
    if (!viz) { await breath(); if (gen !== vizGen) return; }
    const bc = window.butterchurn.default ?? window.butterchurn;
    const presetsLib = window.butterchurnPresets.default ?? window.butterchurnPresets;
    if (!vizPresets) { vizPresets = presetsLib.getPresets(); vizKeys = Object.keys(vizPresets); }
    const [w, h] = vizSize(canvas);
    if (!viz || vizCanvas !== canvas) { // one visualizer (one WebGL context) for the life of the page
      canvas.width = w; canvas.height = h;
      viz = bc.createVisualizer(ctx, canvas, { width: w, height: h, pixelRatio: 1, textureRatio: 1 });
      viz.connectAudio(rgGain);
      vizCanvas = canvas;
      await breath(); if (gen !== vizGen) return; // building it and its first picture take a while: not in the same frame
      nextPreset(0);
    } else { resizeVisualizer(canvas); if (!vizLast) nextPreset(0); }
    // follow the real canvas size (fullscreen, window resize, the panel animating in)
    vizRO ??= new ResizeObserver(() => resizeVisualizer(vizCanvas));
    vizRO.observe(canvas);
    vizSwitchAt = performance.now();
    const loop = (now) => {
      if (gen !== vizGen) return;
      if (!document.hidden) { viz.render(); if (now - vizSwitchAt > 30_000 && isPlaying()) { const r = rhythm(); if (!r?.locked || (r.bar === 0 && r.beat > 0.8)) nextPreset(4, false); } /* on the first beat of a bar */ }
      vizRaf = requestAnimationFrame(loop);
    };
    vizRaf = requestAnimationFrame(loop);
  } catch (e) { toast(tr`Falha ao carregar MilkDrop: ${e.message}`, 'error'); }
}
let vizLast = '', vizSwitchAt = 0;
/** New random preset (never the same one twice in a row). Manual switches announce the name; automatic ones stay quiet. */
export function nextPreset(blend = 2.5, announce = true) {
  if (!viz || !vizKeys.length) return;
  let k = vizLast;
  for (let i = 0; i < 6 && k === vizLast; i++) k = vizKeys[Math.floor(Math.random() * vizKeys.length)];
  vizLast = k; vizSwitchAt = performance.now();
  viz.loadPreset(vizPresets[k], blend);
  if (announce) emit('preset', k);
}
// the show keeps moving: a new preset on every new song and every ~30 s (a slow 4 s blend)
on('track', () => { if (vizRaf) nextPreset(4, false); });
export function stopVisualizer() { vizGen++; cancelAnimationFrame(vizRaf); vizRaf = 0; vizRO?.disconnect(); }
export function resizeVisualizer(canvas) {
  if (!viz || !canvas || canvas !== vizCanvas) return;
  const [w, h] = vizSize(canvas);
  if (canvas.width === w && canvas.height === h) return;
  canvas.width = w; canvas.height = h;
  viz.setRendererSize(w, h);
}

// ---------------------------------------------------------------- media session + keyboard
if ('mediaSession' in navigator) {
  const ms = navigator.mediaSession;
  const safe = (fn) => { try { ms.setActionHandler(...fn); } catch { /* action not supported here */ } };
  safe(['play', () => play()]); safe(['pause', () => pause()]); safe(['stop', () => pause()]);
  safe(['nexttrack', () => next()]); safe(['previoustrack', () => prev()]);
  safe(['seekto', (d) => seekMs(d.seekTime * 1000)]);
  safe(['seekforward', (d) => seekMs(positionMs() + (d.seekOffset || 10) * 1000)]);
  safe(['seekbackward', (d) => seekMs(Math.max(0, positionMs() - (d.seekOffset || 10) * 1000))]);
}
// keyboard: works wherever the focus is, except while typing (inputs, editable text, the volume slider's own arrows)
const typing = (t) => t?.closest?.('input, textarea, select, [contenteditable=""], [contenteditable="true"]');
document.addEventListener('keydown', (e) => {
  if (e.defaultPrevented || e.isComposing || typing(e.target) || e.ctrlKey || e.metaKey || e.altKey) return;
  if (document.querySelector('.modal-wrap')) return; // a dialog is open: its own keys win
  const k = e.key.length === 1 ? e.key.toLowerCase() : e.key;
  const slider = e.target.closest?.('[role="slider"], .vol-track');
  if (e.code === 'Space' || k === 'MediaPlayPause') {
    e.preventDefault(); // also stops a focused button from "clicking" a second time
    if (!e.repeat) toggle();
  } else if (k === 'ArrowRight' && !slider) { e.preventDefault(); seekMs(positionMs() + (e.shiftKey ? 15000 : 5000)); }
  else if (k === 'ArrowLeft' && !slider) { e.preventDefault(); seekMs(Math.max(0, positionMs() - (e.shiftKey ? 15000 : 5000))); }
  else if (e.repeat) return;
  else if (k === 's') cycleShuffle();
  else if (k === 'n' || k === 'MediaTrackNext') next();
  else if (k === 'p' || k === 'MediaTrackPrevious') prev();
  else if (k === 'l' && e.shiftKey) abToggle(); // Shift+L: A-B loop on / off
  else if (k === 'l') { const t = current(); if (t) emit('toggle-like', t); }
});

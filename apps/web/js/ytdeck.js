// PC app: YouTube's official player as one more deck of the player, for when this network is refused the song itself.
// It behaves like the media element the rest of the app expects (paused, currentTime, 'playing', 'ended'…), so the queue,
// the keys and the clock go on working. What YouTube asks of an embedded player holds here: it stays visible, at a size of
// its own, with its branding and ads and nothing over it; it stops while the window can't be seen; and its sound is not
// touched, so equalizer, crossfade and visualizers don't apply. The page inside the frame is src-tauri/src/ytframe.html.
import { tr } from './i18n.js';

const START_MS = 45_000;  // no sound by then (ads included): it asked for a sign-in, or didn't open
const REFUSED_MS = 4_000; // the player itself says that the video can't be played
/** Neither the network nor the official player can play this song. */
export class EmbedError extends Error { constructor(m) { super(m); this.name = 'EmbedError'; } }
const aborted = () => new DOMException('another song', 'AbortError');

/** The card with the frame in it → { post(message), close() }. */
function card(url, onMessage) {
  const el = document.createElement('section'), from = new URL(url).origin;
  el.className = 'yt-card'; el.setAttribute('aria-label', tr('Player oficial'));
  el.innerHTML = `<iframe allow="autoplay; encrypted-media; fullscreen; picture-in-picture" allowfullscreen></iframe>
    <p>${tr('O servidor de áudio recusou esta internet, então a música toca pelo player oficial. Ele para quando a janela some.')}</p>`;
  const frame = el.firstElementChild; frame.title = tr('Player oficial'); frame.src = url;
  let open = false; const early = [];
  const post = (m) => (open ? frame.contentWindow?.postMessage(m, from) : early.push(m));
  const hear = (e) => { if (e.source === frame.contentWindow && e.origin === from && e.data?.ytdeck) onMessage(e.data); };
  frame.addEventListener('load', () => { open = true; early.splice(0).forEach(post); });
  addEventListener('message', hear);
  document.body.append(el); document.body.classList.add('yt-on');
  const watch = setInterval(outOfSight, 700); outOfSight();
  return { post, close() { clearInterval(watch); removeEventListener('message', hear); el.remove(); document.body.classList.remove('yt-on'); } };
}
// minimized or closed to the tray: the webview doesn't know (document.hidden stays false there), the window does
let away = false; const looks = [];
async function outOfSight() {
  const w = window.__TAURI__?.window?.getCurrentWindow?.(); if (!w) return;
  const now = await Promise.all([w.isMinimized(), w.isVisible()]).then(([min, vis]) => min || !vis, () => false);
  if (now !== away) { away = now; looks.forEach((fn) => fn()); }
}
const seen = () => !away && !document.hidden && !document.body.classList.contains('mini-mode');
/** Calls `fn` whenever the window may have gone out of sight or come back. */
function onSight(fn) {
  looks.push(fn);
  document.addEventListener('visibilitychange', fn);
  new MutationObserver(fn).observe(document.body, { attributeFilter: ['class'] });
}

export class YtDeck extends EventTarget {
  embed = true; src = ''; currentSrc = ''; preload = 'auto'; error = null; readyState = 0; duration = NaN;
  paused = true; ended = false; seeking = false;
  #view = null; #make; #seen; #ids = []; #more = null; #id = null; #why = 0;
  #started = false; #away = false; #wait = null; #timer = 0; #since = 0;
  #at = 0; #clock = 0; #moving = false; #vol = 1; #rate = 1;
  constructor({ make = card, isSeen = seen, sight = onSight } = {}) { super(); this.#make = make; this.#seen = isSeen; sight(() => this.#look()); }

  /** What plays next: `ids` are uploads of the song, best first; `more()` finds others when none of them may be embedded. */
  open({ frame, ids, more = null }) {
    this.#reset();
    this.#ids = [...ids]; this.#more = more; this.src = `yt:${ids[0] ?? ''}`;
    this.#view ??= this.#make(frame, (m) => this.#hear(m));
  }
  close() { this.#reset(); this.#view?.close(); this.#view = null; }
  #reset() {
    clearTimeout(this.#timer); this.#wait?.no(aborted()); this.#wait = null;
    if (!this.paused) this.#view?.post({ do: 'pause' });
    Object.assign(this, { src: '', error: null, readyState: 0, duration: NaN, paused: true, ended: false, seeking: false });
    this.#id = null; this.#why = 0; this.#more = null; this.#started = this.#away = this.#moving = false; this.#at = 0;
  }
  #tell(...types) { for (const t of types) this.dispatchEvent(new Event(t)); }

  // ---- the media element's side
  load() {} // the frame loads by itself
  removeAttribute(k) { if (k === 'src') this.close(); }
  get currentTime() {
    if (!this.#moving) return this.#at;
    const t = this.#at + (performance.now() - this.#clock) / 1000 * this.#rate;
    return this.duration > 0 ? Math.min(t, this.duration) : t;
  }
  set currentTime(s) {
    this.#set(Math.max(0, s), this.#moving);
    if (!this.#id) return; // the song starts there
    this.ended = false; this.seeking = true; this.#since = performance.now();
    this.#tell('seeking'); this.#view.post({ do: 'seek', t: this.#at });
  }
  #set(t, moving) { this.#at = t; this.#clock = performance.now(); this.#moving = moving; }
  get volume() { return this.#vol; }
  set volume(v) { if (v === this.#vol) return; this.#vol = v; this.#view?.post({ do: 'volume', volume: Math.round(v * 100) }); }
  get playbackRate() { return this.#rate; }
  set playbackRate(r) { if (r === this.#rate) return; this.#set(this.currentTime, this.#moving); this.#rate = r; this.#view?.post({ do: 'rate', rate: r }); }
  play() {
    if (!this.src) return Promise.reject(new DOMException('no video', 'NotSupportedError'));
    if (!this.#seen()) { this.#away = true; this.#tell('pause'); return this.#started ? Promise.resolve() : this.#promise(); } // it starts when the window is back
    if (this.paused) { this.paused = false; this.#tell('play'); }
    if (this.#started) { this.#view.post({ do: 'play' }); return Promise.resolve(); }
    const p = this.#promise();
    if (this.#id) { this.#view.post({ do: 'play' }); this.#patience(); } else this.#next();
    return p;
  }
  pause() {
    this.#away = false; clearTimeout(this.#timer);
    if (!this.paused) { this.#set(this.currentTime, false); this.paused = true; this.#view?.post({ do: 'pause' }); this.#tell('pause'); }
    this.#wait?.no(aborted()); this.#wait = null;
  }
  #promise() {
    if (!this.#wait) { const w = {}; w.p = new Promise((ok, no) => Object.assign(w, { ok, no })); w.p.catch(() => {}); this.#wait = w; }
    return this.#wait.p;
  }

  // ---- the window went out of sight, or came back
  #look() {
    if (this.#seen()) { if (this.#away) { this.#away = false; this.play().catch(() => {}); } return; }
    if (this.paused) return;
    const w = this.#wait; this.#wait = null; // a song that was starting still counts as starting
    this.pause(); this.#wait = w; this.#away = true;
  }

  // ---- the video
  #patience() { clearTimeout(this.#timer); this.#since = performance.now(); this.#timer = setTimeout(() => this.#refused(0), START_MS); }
  async #next() {
    if (!this.#ids.length && this.#more) {
      const more = this.#more, src = this.src; this.#more = null;
      const ids = await more().catch(() => []);
      if (src !== this.src || this.#id) return; // another song meanwhile
      this.#ids.push(...ids);
      if (this.paused) return; // ▶ goes on from here
    }
    const id = this.#ids.shift();
    if (!id) {
      const w = this.#wait, why = this.#why; this.#wait = null; this.#set(this.#at, false); this.paused = true;
      w?.no(new EmbedError(why === 'net' ? tr('sem internet') : why === 101 || why === 150 ? tr('o servidor de áudio está recusando esta internet, e o dono do vídeo não deixa tocar no player oficial')
        : tr('o servidor de áudio está recusando esta internet, e o player oficial também não abriu a música')));
      return;
    }
    this.#id = id;
    this.#view.post({ do: 'load', id, at: this.#at, volume: Math.round(this.#vol * 100), rate: this.#rate });
    this.#patience();
  }
  #refused(why) { clearTimeout(this.#timer); this.#why ||= why; this.#id = null; if (!this.paused) this.#next(); }
  #hear(m) {
    if (m.ytdeck === 'error' && m.code === 'net') { this.#ids = []; this.#more = null; this.#why = 'net'; this.#refused('net'); return; }
    if (!this.#id || m.id !== this.#id) return;
    if (m.ytdeck === 'error') { if (this.#started) { this.error = { code: 4 }; this.#tell('error'); } else this.#refused(m.code); return; }
    if (m.dur > 0 && Math.abs(m.dur - (this.duration || 0)) > 0.5) { const first = !(this.duration > 0); this.duration = m.dur; this.#tell(...(first ? ['loadedmetadata'] : []), 'durationchange'); }
    if (m.ytdeck === 'time') return this.#tick(m);
    if (m.state === 1) { // playing
      clearTimeout(this.#timer);
      this.#started = true; this.ended = false; this.readyState = 4; this.#set(m.t, true);
      if (this.paused) { this.paused = false; this.#tell('play'); }
      this.#arrived(); this.#tell('playing');
      this.#wait?.ok(); this.#wait = null;
      if (!this.#seen()) this.#look();
    } else if (m.state === 2 && this.#started) { // paused in the player itself
      this.#set(m.t, false);
      if (!this.paused) { this.paused = true; this.#tell('pause'); }
      this.#arrived();
    } else if (m.state === 3) this.#set(this.currentTime, false); // buffering
    else if (m.state === 0 && this.#started && !this.ended) {
      this.#set(this.duration || m.t, false); this.ended = this.paused = true;
      this.#tell('pause', 'ended');
    }
  }
  #arrived() { if (this.seeking) { this.seeking = false; this.#tell('seeked'); } }
  #tick(m) {
    if (!this.#started) { if (m.refused && !this.paused && performance.now() - this.#since > REFUSED_MS) this.#refused(0); return; }
    if (this.seeking) { if (Math.abs(m.t - this.#at) < 1.5 || performance.now() - this.#since > 1500) { this.#set(m.t, this.#moving); this.#arrived(); } return; }
    if (Math.abs(m.t - this.currentTime) > 0.15) this.#set(m.t, this.#moving); // small steps would make the lyrics tremble
    if (!this.paused) this.#tell('timeupdate');
  }
}

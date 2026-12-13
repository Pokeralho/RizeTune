// RizeTune Local (web): runs before the app modules. Same UI as the server edition, but every /api/* call is
// answered inside this browser by /local/api.js, from music on this device. Nothing leaves the device
// (the only outside call is optional: song lyrics from LRCLIB).
window.RM_LOCAL = true;
// PC app diagnostics: start the app with RM_DEBUG=1 and JS errors, media events and a UI heartbeat go to its terminal.
// Off by default: one IPC call at startup asks whether debugging is on, nothing else runs otherwise.
if (window.__TAURI__?.core?.invoke) {
  const inv = (msg) => window.__TAURI__.core.invoke('debug_log', { msg });
  inv('').then((on) => {
    if (!on) return;
    const send = (lvl, args) => inv(`${lvl} ${[...args].map((a) => (a instanceof Error ? a.stack || a.message : typeof a === 'object' ? JSON.stringify(a) : String(a))).join(' ').slice(0, 2000)}`).catch(() => {});
    for (const lvl of ['error', 'warn']) { const orig = console[lvl].bind(console); console[lvl] = (...a) => { send(lvl.toUpperCase(), a); orig(...a); }; }
    addEventListener('error', (e) => { const m = e.target; if (m instanceof HTMLMediaElement) send('MEDIA', ['error', m.error?.code, m.error?.message, m.currentSrc?.slice(0, 60)]); else send('ERROR', [e.message, `${e.filename}:${e.lineno}`]); }, true);
    addEventListener('unhandledrejection', (e) => send('REJECT', [e.reason]));
    for (const ev of ['loadstart', 'loadedmetadata', 'canplay', 'play', 'playing', 'waiting', 'stalled', 'pause', 'ended', 'abort', 'emptied']) {
      addEventListener(ev, (e) => { const m = e.target; if (m instanceof HTMLMediaElement) send('MEDIA', [ev, m.id || 'deck2', `t=${m.currentTime.toFixed(2)}`, `rs=${m.readyState}`, `ns=${m.networkState}`, m.currentSrc?.slice(0, 48)]); }, true);
    }
    let frames = 0; const count = () => { frames++; requestAnimationFrame(count); }; requestAnimationFrame(count);
    setInterval(() => {
      const a = [...document.querySelectorAll('audio')].find((x) => !x.paused);
      const els = [...document.querySelectorAll('audio')], P = window.RM_PLAYER;
      send('BEAT', [`audios=${els.length}`, `liveIdx=${P ? els.indexOf(P.audio) : 'nomod'}`, `livePaused=${P?.audio?.paused}`, `playingIdx=${els.findIndex((x) => !x.paused)}`, `frames=${frames}`, `hidden=${document.hidden}`, `vis=${document.visibilityState}`, `playingClass=${document.body.classList.contains('playing')}`, `t=${a ? a.currentTime.toFixed(1) : '-'}`, `cur=${document.querySelector('[data-cur]')?.textContent}`]);
      frames = 0;
    }, 2000);
    send('INFO', ['diagnostics on', navigator.userAgent]);
  }).catch(() => {});
}
// keep the browser's install offer for the "Instalar como app" button
addEventListener('beforeinstallprompt', (e) => { e.preventDefault(); window.RM_INSTALL = e; document.querySelectorAll('[data-local-install]').forEach((b) => (b.hidden = false)); });
addEventListener('appinstalled', () => { window.RM_INSTALL = null; document.querySelectorAll('[data-local-install]').forEach((b) => (b.hidden = true)); });
(() => {
  const realFetch = window.fetch.bind(window);
  let lib = null;
  const ready = (async () => {
    lib = await import('/local/library.js');
    await lib.load();
    window.RM_LIB = lib;
    return import('/local/api.js');
  })();
  window.RM_READY = ready;
  window.RM_COVER = (h) => (!h ? null : h.startsWith('url:') ? h.slice(4) : lib ? lib.lib.covers.get(h) ?? null : null); // url: = internet cover (Deezer / YouTube)
  const json = (obj, status = 200) => new Response(obj == null ? null : JSON.stringify(obj), { status: obj == null && status === 200 ? 204 : status, headers: { 'Content-Type': 'application/json' } });
  window.fetch = async (input, init = {}) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    const u = new URL(url, location.href);
    if (u.origin !== location.origin || !u.pathname.startsWith('/api/')) return realFetch(input, init);
    const api = await ready;
    let body = {};
    if (typeof init.body === 'string') { try { body = JSON.parse(init.body); } catch { /* not json */ } }
    try { return json(await api.handle((init.method || 'GET').toUpperCase(), u.href, body)); }
    catch (e) { return json({ error: e.message }, e.status || 500); }
  };
})();

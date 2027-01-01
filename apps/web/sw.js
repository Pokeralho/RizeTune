// App-shell cache only (audio streams and API calls always go to the network).
const CACHE = 'rt-shell-v43';
const SHELL = ['/', '/tokens.css', '/app.css', '/js/app.js', '/js/core.js', '/js/player.js', '/js/live.js', '/js/views.js', '/js/extras.js', '/js/kagune.js', '/js/kagune-body.js', '/js/kagune-glsl.js', '/js/kagune2d.js', '/js/verse.js', '/js/verse-logic.js', '/js/lyric-time.js', '/js/resume.js', '/js/rhythm.js', '/js/i18n.js', '/js/lang/en.js', '/js/social.js', '/js/look.js', '/js/grades.js', '/look.css', '/js/qr-scan.js', '/js/qr.js', '/js/share-code.js', '/js/share.js', '/share.css', '/discover.css', '/skins.css', '/js/skins.js', '/js/discover.js', '/js/recs.js', '/js/smartshuffle.js', '/js/ja.js', '/js/ja-worker.js', '/local/', '/local/shim.js', '/local/api.js', '/local/library.js', '/local/tags.js', '/local/lrc.js', '/local/match.js', '/local/taste.js', '/local/online.js',
  '/js/extensions.js', '/js/ext-core.js', '/js/abloop.js', '/js/play-math.js', '/js/discord.js', '/js/ytdiag.js', '/js/ytdeck.js', '/js/ytlogin.js', '/js/discord-activity.js', '/extensions/host.css', '/extensions/rinkaku.html', '/extensions/kakugan.html', '/extensions/espectro.html', '/extensions/osciloscopio.html',
  '/assets/logo.svg', '/assets/ink-stroke.svg', '/assets/ink-splatter.svg', '/assets/favicon-64.png', '/manifest.webmanifest',
  // bundled fonts (the rest are cached on first use): body, tech labels, display
  '/assets/fonts/Inter-Regular.woff2', '/assets/fonts/Inter-SemiBold.woff2', '/assets/fonts/Rajdhani-SemiBold.woff2', '/assets/fonts/Rajdhani-Bold.woff2'];

// what may be stored: the shell list, plus app code / styles / extension pages under it (a module added later still
// works offline). Everything else (installers in /downloads/, shared pages, media…) goes straight to the network.
const SHELL_SET = new Set(SHELL);
const isShell = (p) => SHELL_SET.has(p) || /^\/(js|local|extensions)\/[\w.-]+\.(js|css|html)$/.test(p) || /^\/[\w.-]+\.(css|webmanifest)$/.test(p);
// only complete 200 answers are cached (a 206 is one slice of a file)
const store = (req, r) => { if (r.status === 200 && r.type === 'basic') { const copy = r.clone(); caches.open(CACHE).then((c) => c.put(req, copy)); } return r; };

self.addEventListener('install', (e) => { e.waitUntil(caches.open(CACHE).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting())); });
self.addEventListener('activate', (e) => {
  e.waitUntil(caches.keys().then((ks) => Promise.all(ks.filter((k) => k !== CACHE).map((k) => caches.delete(k)))).then(() => self.clients.claim()));
});
self.addEventListener('fetch', (e) => {
  const u = new URL(e.request.url);
  if (e.request.method !== 'GET' || u.origin !== location.origin || u.pathname.startsWith('/api/') || u.pathname === '/ws') return;
  if (u.pathname.startsWith('/downloads/') || e.request.headers.has('range')) return;
  // fonts, icons and artwork: cache-first (they only change with the SW version, which clears this cache)
  if (u.pathname.startsWith('/assets/')) {
    e.respondWith(caches.match(e.request).then((hit) => hit || fetch(e.request).then((r) => store(e.request, r))));
    return;
  }
  const nav = e.request.mode === 'navigate';
  if (!nav && !isShell(u.pathname)) return;
  // app shell: network-first so deploys show up immediately, revalidated (ETag → 304) instead of re-downloaded;
  // the cache is the offline fallback, and only a page navigation falls back to the app's start page
  const home = /^\/local(\/|$)/.test(u.pathname) ? '/local/' : '/';
  e.respondWith(fetch(e.request, { cache: 'no-cache' }).then((r) => (isShell(u.pathname) ? store(e.request, r) : r))
    .catch(() => caches.match(e.request).then((r) => r || (nav ? caches.match(home) : undefined)).then((r) => r || Response.error())));
});

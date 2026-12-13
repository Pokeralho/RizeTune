// App-shell cache only (audio streams and API calls always go to the network).
const CACHE = 'rt-shell-v33';
const SHELL = ['/', '/tokens.css', '/app.css', '/js/app.js', '/js/core.js', '/js/player.js', '/js/live.js', '/js/views.js', '/js/extras.js', '/js/social.js', '/js/look.js', '/js/grades.js', '/look.css', '/js/qr-scan.js', '/js/qr.js', '/js/share-code.js', '/js/share.js', '/share.css', '/discover.css', '/js/discover.js', '/js/recs.js', '/js/smartshuffle.js', '/js/ja.js', '/js/ja-worker.js', '/local/', '/local/shim.js', '/local/api.js', '/local/library.js', '/local/tags.js', '/local/lrc.js', '/local/match.js', '/local/online.js',
  '/js/extensions.js', '/js/ext-core.js', '/js/abloop.js', '/js/play-math.js', '/js/discord.js', '/js/ytdiag.js', '/js/discord-activity.js', '/extensions/host.css', '/extensions/rinkaku.html', '/extensions/kakugan.html', '/extensions/espectro.html', '/extensions/osciloscopio.html',
  '/assets/logo.svg', '/assets/ink-stroke.svg', '/assets/ink-splatter.svg', '/assets/favicon-64.png', '/manifest.webmanifest',
  // bundled fonts (the rest are cached on first use): body, tech labels, display
  '/assets/fonts/Inter-Regular.woff2', '/assets/fonts/Inter-SemiBold.woff2', '/assets/fonts/Rajdhani-SemiBold.woff2', '/assets/fonts/Rajdhani-Bold.woff2'];

self.addEventListener('install', (e) => { e.waitUntil(caches.open(CACHE).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting())); });
self.addEventListener('activate', (e) => {
  e.waitUntil(caches.keys().then((ks) => Promise.all(ks.filter((k) => k !== CACHE).map((k) => caches.delete(k)))).then(() => self.clients.claim()));
});
self.addEventListener('fetch', (e) => {
  const u = new URL(e.request.url);
  if (e.request.method !== 'GET' || u.origin !== location.origin || u.pathname.startsWith('/api/') || u.pathname === '/ws') return;
  // fonts, icons and artwork: cache-first (they only change with the SW version, which clears this cache)
  if (u.pathname.startsWith('/assets/')) {
    e.respondWith(caches.match(e.request).then((hit) => hit || fetch(e.request).then((r) => {
      if (r.ok) { const copy = r.clone(); caches.open(CACHE).then((c) => c.put(e.request, copy)); }
      return r;
    })));
    return;
  }
  // app shell: network-first so deploys show up immediately, revalidated (ETag → 304) instead of re-downloaded;
  // the cache is the offline fallback
  e.respondWith(fetch(e.request, { cache: 'no-cache' }).then((r) => {
    if (r.ok) { const copy = r.clone(); caches.open(CACHE).then((c) => c.put(e.request, copy)); }
    return r;
  }).catch(() => caches.match(e.request).then((r) => r || caches.match('/'))));
});

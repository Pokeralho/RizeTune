// RizeTune (Android): runs inside an off-screen WebView showing a public open.spotify.com playlist (logged out).
// The page virtualizes its track list, so it is scrolled step by step and every row seen is collected.
// Reports through the `RM` JS interface: RM.progress(key, count, total), RM.done(key, json), RM.fail(key, msg).
(() => {
  if (!/^\/(intl-[a-z-]+\/)?playlist\//.test(location.pathname) || window.__rmRun) return;
  window.__rmRun = true;
  // the app replaces this with a per-read key: frames on the page see the same RM bridge but not this closure
  const K = '__RM_KEY__';
  const R = { progress: (n, t) => window.RM.progress(K, n, t), done: (j) => window.RM.done(K, j), fail: (m) => window.RM.fail(K, m) };
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
  const run = async () => {
    let list = null;
    for (let i = 0; i < 80 && !(list = document.querySelector('[data-testid="playlist-tracklist"]'))?.querySelector('[data-testid="tracklist-row"]'); i++) await sleep(500);
    if (!list) return R.fail('a página do Spotify não carregou a lista (playlist privada?)');
    let sc = list.querySelector('[data-testid="tracklist-row"]');
    while (sc && !(/(auto|scroll)/.test(getComputedStyle(sc).overflowY) && sc.scrollHeight > sc.clientHeight + 50)) sc = sc.parentElement;
    sc = sc || document.scrollingElement;
    const total = +(list.getAttribute('aria-rowcount') || 0) - 1;
    const out = new Map();
    const grab = () => list.querySelectorAll('[data-testid="tracklist-row"]').forEach((r) => {
      const a = r.querySelector('a[href*="/track/"]');
      if (!a) return;
      const idx = +(r.closest('[role="row"]')?.getAttribute('aria-rowindex') ?? 0);
      if (out.has(idx)) return;
      const dur = r.innerText.match(/(\d+):(\d\d)\s*$/);
      const al = r.querySelector('a[href*="/album/"]');
      out.set(idx, {
        idx, id: a.getAttribute('href').split('/track/')[1].split('?')[0], title: a.textContent.trim(),
        artist: [...r.querySelectorAll('a[href*="/artist/"]')].map((x) => x.textContent.trim()).join(', '),
        album: al ? al.textContent.trim() : undefined, durationMs: dur ? (+dur[1] * 60 + +dur[2]) * 1000 : undefined,
      });
    });
    sc.scrollTop = 0; await sleep(700);
    let stall = 0, lastReport = 0;
    // the page can still swap itself out (route change, ad): keep what was read instead of failing
    const gone = () => !list.isConnected;
    while (stall < 8 && !gone()) {
      grab();
      if (out.size - lastReport >= 25) { lastReport = out.size; R.progress(out.size, total); }
      const before = sc.scrollTop;
      sc.scrollTop = before + sc.clientHeight * 0.6;
      await sleep(260);
      if (sc.scrollTop <= before + 1) { stall++; await sleep(350); grab(); } else stall = 0;
    }
    if (total > 0 && out.size < total && !gone()) {
      const h = sc.scrollHeight / (total + 1);
      for (let i = 2; i <= total + 1 && !gone(); i++) if (!out.has(i)) { sc.scrollTop = Math.max(0, (i - 4) * h); await sleep(450); grab(); }
    }
    const name = document.querySelector('[data-testid="playlist-page"] h1')?.textContent?.trim() || document.title.split(' | ')[0].split(' - ')[0];
    const cover = document.querySelector('[data-testid="playlist-image"] img')?.src;
    R.done(JSON.stringify({ name, cover, total, items: [...out.values()].sort((a, b) => a.idx - b.idx).map(({ idx, ...t }) => t) }));
  };
  const go = () => run().catch((e) => R.fail(String((e && e.message) || e)));
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', go); else go();
})();

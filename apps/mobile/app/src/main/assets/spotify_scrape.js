// Runs inside a WebView showing a public open.spotify.com playlist page (logged out).
// The page virtualizes its track list, so we scroll it step by step and collect every row we see.
// Reports through the `RM` JS interface: RM.progress(count, total) and RM.done(json) / RM.fail(msg).
(async () => {
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
  const R = window.RM || { progress() {}, done(j) { window.__rmResult = j; }, fail(m) { window.__rmResult = 'ERR ' + m; } };
  try {
    let list = null;
    for (let i = 0; i < 60 && !(list = document.querySelector('[data-testid="playlist-tracklist"]'))?.querySelector('[data-testid="tracklist-row"]'); i++) await sleep(500);
    if (!list) return R.fail('a página do Spotify não carregou a lista');
    let sc = list.querySelector('[data-testid="tracklist-row"]');
    while (sc && !(/(auto|scroll)/.test(getComputedStyle(sc).overflowY) && sc.scrollHeight > sc.clientHeight + 50)) sc = sc.parentElement;
    sc = sc || document.scrollingElement;
    const total = +(list.getAttribute('aria-rowcount') || 0) - 1; // header row counts
    const out = new Map();
    const grab = () => list.querySelectorAll('[data-testid="tracklist-row"]').forEach((r) => {
      const a = r.querySelector('a[href*="/track/"]');
      if (!a) return;
      const idx = +(r.closest('[role="row"]')?.getAttribute('aria-rowindex') ?? 0);
      if (out.has(idx)) return;
      const dur = r.innerText.match(/(\d+):(\d\d)\s*$/);
      out.set(idx, {
        idx, id: a.getAttribute('href').split('/track/')[1].split('?')[0],
        title: a.textContent.trim(),
        artist: [...r.querySelectorAll('a[href*="/artist/"]')].map((x) => x.textContent.trim()).join(', '),
        durationMs: dur ? (+dur[1] * 60 + +dur[2]) * 1000 : undefined,
      });
    });
    sc.scrollTop = 0; await sleep(700);
    let stall = 0, lastReport = 0;
    while (stall < 8) {
      grab();
      if (out.size - lastReport >= 20) { lastReport = out.size; R.progress(out.size, total); }
      const before = sc.scrollTop;
      sc.scrollTop = before + sc.clientHeight * 0.6;
      await sleep(260);
      if (sc.scrollTop <= before + 1) { stall++; await sleep(350); grab(); } else stall = 0;
    }
    // second pass for rows that were still placeholders when we passed by
    if (total > 0 && out.size < total) {
      const h = sc.scrollHeight / (total + 1);
      for (let i = 2; i <= total + 1; i++) if (!out.has(i)) { sc.scrollTop = Math.max(0, (i - 4) * h); await sleep(450); grab(); }
    }
    const name = document.querySelector('[data-testid="playlist-page"] h1')?.textContent?.trim() || document.title.split(' - ')[0];
    const cover = document.querySelector('[data-testid="playlist-image"] img')?.src;
    R.done(JSON.stringify({ name, cover, total, items: [...out.values()].sort((a, b) => a.idx - b.idx).map(({ idx, ...t }) => t) }));
  } catch (e) { R.fail(String(e && e.message || e)); }
})();

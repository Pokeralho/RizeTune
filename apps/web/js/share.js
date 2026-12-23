// Compartilhar: a song, an album or a playlist as a Código RizeTune, a QR on a share card (PNG), a link and plain
// text; and the way back in: Abrir código (paste, image / .rize file, camera). Format: share-code.js. QR: qr.js.
import { tr, trMsg } from './i18n.js';
import { $, LOCAL, S, api, coverUrl, emit, esc, fmt, hunt, modal, nTracks, post, toast } from './core.js';
import { addToQueue, current, playContext, playWithRadio } from './player.js';
import { encode, capacity, ECC } from './qr.js';
import * as SC from './share-code.js';

export const SHARE_ICON = '<svg viewBox="0 0 24 24"><path d="M12 15V4M8 8l4-4 4 4M6 11H4v9h16v-9h-2"/></svg>';
const QR_ICON = '<svg viewBox="0 0 24 24"><path d="M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h3v3h-3zM18 18h2v2h-2zM14 20h2M20 14v2"/></svg>';
const PC = LOCAL && !!window.__TAURI__?.core && location.hostname === 'tauri.localhost';
const onlineMod = () => (LOCAL ? import('/local/online.js').catch(() => null) : Promise.resolve(null));
/** Where a universal link points (the server / web editions). The PC app has no public address: none. */
const linkBase = () => (PC || !/^https?:$/.test(location.protocol) ? null : `${location.origin}${LOCAL ? '/local/' : '/'}`);
const KIND_LABEL = { track: tr('Faixa'), album: tr('Álbum'), playlist: 'Playlist' };

async function copy(text) {
  try { await navigator.clipboard.writeText(text); return true; } catch { /* no permission / not focused */ }
  const ta = Object.assign(document.createElement('textarea'), { value: text });
  ta.style.cssText = 'position:fixed;left:-999px;opacity:0';
  document.body.append(ta); ta.select();
  let ok = false; try { ok = document.execCommand('copy'); } catch { /* ignore */ }
  ta.remove();
  return ok;
}
const slug = (s) => SC.fold(s).replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '').slice(0, 48) || 'rizetune';
function download(blob, name) {
  const a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = name; a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 4000);
}

// ---------------------------------------------------------------- QR drawing (brand style, standard geometry)
/** The bar mark of the logo (docs/DESIGN.md § 8), in 512-unit coordinates: [x, y1, y2]. */
const MARK = [[56, 230.5, 281.5], [106, 181.7, 330.3], [156, 146.9, 365.1], [206, 126, 211.8], [206, 300.2, 386], [256, 119, 181], [256, 331, 393],
  [306, 126, 211.8], [306, 300.2, 386], [356, 146.9, 365.1], [406, 181.7, 330.3], [456, 230.5, 281.5]];
function drawMark(g, x, y, size, hi, lo) {
  const k = size / 512, grad = g.createLinearGradient(0, y + 106 * k, 0, y + 406 * k);
  grad.addColorStop(0, hi); grad.addColorStop(1, lo);
  g.save(); g.strokeStyle = grad; g.lineWidth = 26 * k; g.lineCap = 'round';
  for (const [bx, y1, y2] of MARK) { g.beginPath(); g.moveTo(x + bx * k, y + y1 * k); g.lineTo(x + bx * k, y + y2 * k); g.stroke(); }
  g.restore();
}
/** Pick ECC: H (with the bar mark in the middle) while that stays small enough; else M, no mark. */
export function qrFor(text) {
  const n = new TextEncoder().encode(text).length;
  if (n <= capacity(13, ECC.H)) return { q: encode(text, { ecc: 'H' }), mark: true };
  return { q: encode(text, { ecc: 'M' }), mark: false };
}
/**
 * Ink modules on a light plate. Finder and alignment patterns stay plain squares (any scanner finds them);
 * data modules join into vertical round-capped bars, like the logo. Quiet zone: 4 modules. Module size is a whole
 * number of pixels so nothing blurs.
 */
export function drawQR(g, { q, mark }, x, y, box, C) {
  const n = q.size + 8, m = Math.floor(box / n), side = m * n, ox = x + Math.floor((box - side) / 2), oy = y + Math.floor((box - side) / 2);
  g.fillStyle = C.light; g.fillRect(ox, oy, side, side);
  const X = ox + 4 * m, Y = oy + 4 * m, N = q.size;
  const al = [];
  if (q.version > 1) {
    const p = alignPos(q.version);
    for (const a of p) for (const b of p) if (!((a === 6 && b === 6) || (a === 6 && b === N - 7) || (a === N - 7 && b === 6))) al.push([a, b]);
  }
  const logo = mark ? (() => { const c = Math.max(5, Math.round(N * 0.22)) | 1; return { s: (N - c) / 2, c }; })() : null;
  const skip = (x0, y0) => (x0 < 8 && y0 < 8) || (x0 >= N - 8 && y0 < 8) || (x0 < 8 && y0 >= N - 8)
    || al.some(([a, b]) => Math.abs(x0 - a) <= 2 && Math.abs(y0 - b) <= 2)
    || (logo && x0 >= logo.s && x0 < logo.s + logo.c && y0 >= logo.s && y0 < logo.s + logo.c);
  g.fillStyle = C.dark;
  const sq = (mx, my, k, on) => { g.fillStyle = on ? C.dark : C.light; g.fillRect(X + mx * m, Y + my * m, k * m, k * m); };
  for (const [fx, fy] of [[0, 0], [N - 7, 0], [0, N - 7]]) { sq(fx, fy, 7, true); sq(fx + 1, fy + 1, 5, false); sq(fx + 2, fy + 2, 3, true); }
  for (const [a, b] of al) { sq(a - 2, b - 2, 5, true); sq(a - 1, b - 1, 3, false); sq(a, b, 1, true); }
  g.fillStyle = C.dark;
  const gap = m >= 4 ? Math.max(1, Math.round(m * 0.1)) : 0, w = m - 2 * gap, r = w / 2;
  for (let cx = 0; cx < N; cx++) {
    for (let cy = 0; cy < N;) {
      if (!q.get(cx, cy) || skip(cx, cy)) { cy++; continue; }
      const s = cy;
      while (cy < N && q.get(cx, cy) && !skip(cx, cy)) cy++;
      const bx = X + cx * m + gap, by = Y + s * m + gap, bh = (cy - s) * m - 2 * gap;
      g.beginPath();
      if (g.roundRect && r >= 1) g.roundRect(bx, by, w, bh, r); else g.rect(bx, by, w, bh);
      g.fill();
    }
  }
  if (logo) {
    const pad = m * 0.6, lx = X + logo.s * m + pad, ly = Y + logo.s * m + pad, ls = logo.c * m - 2 * pad;
    drawMark(g, lx, ly, ls, C.hi, C.lo);
  }
  return { x: ox, y: oy, size: side };
}
function alignPos(v) { // same table as qr.js (kept local so drawQR stays a pure function of the encode result)
  const n = Math.floor(v / 7) + 2, step = Math.floor((v * 8 + n * 3 + 5) / (n * 4 - 4)) * 2, size = v * 4 + 17, out = [6];
  for (let p = size - 7; out.length < n; p -= step) out.splice(1, 0, p);
  return out;
}

// ---------------------------------------------------------------- the share card (1080 × 1350, follows the theme)
function palette() {
  const css = getComputedStyle(document.documentElement), v = (k, d) => css.getPropertyValue(k).trim() || d;
  const C = { page: v('--page', '#0b0a0a'), sheet: v('--sheet', '#131111'), ink: v('--ink', '#ece4d8'), ink2: v('--ink-2', '#a69e93'), ink3: v('--ink-3', '#6f6861'),
    rule: v('--rule', 'rgba(236,228,216,.14)'), accent: v('--kakugan', '#e0142f'), hi: v('--logo-hi', '#ff2a44'), lo: v('--logo-lo', '#9e0c20') };
  const lum = (c) => { const g = document.createElement('canvas').getContext('2d'); g.fillStyle = c; const h = g.fillStyle; if (!/^#/.test(h)) return 0.5; const n = parseInt(h.slice(1), 16); return (0.299 * (n >> 16) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255)) / 255; };
  const pageLight = lum(C.page) > lum(C.ink);
  C.light = pageLight ? C.page : C.ink; C.dark = pageLight ? C.ink : C.page;
  return C;
}
const loadImg = (src) => new Promise((res) => {
  if (!src) return res(null);
  const i = new Image(); i.crossOrigin = 'anonymous'; i.decoding = 'async';
  i.onload = () => res(i); i.onerror = () => res(null); i.src = src;
  setTimeout(() => res(null), 6000);
});
function wrap(g, text, maxW, maxLines) {
  const words = String(text).split(/\s+/).filter(Boolean), lines = [];
  let line = '';
  for (const w of words) {
    const t = line ? `${line} ${w}` : w;
    if (g.measureText(t).width <= maxW || !line) line = t; else { lines.push(line); line = w; }
  }
  if (line) lines.push(line);
  if (lines.length > maxLines) { lines.length = maxLines; lines[maxLines - 1] += '…'; }
  return lines.map((l) => { while (g.measureText(l).width > maxW && l.length > 2) l = l.slice(0, -2) + '…'; return l; });
}
const KANJI = '"Yu Mincho", "Hiragino Mincho ProN", "Noto Serif CJK JP", "Noto Serif JP", "MS Mincho", serif';
/** s = { kind, title, artist, meta, covers: [url…], qr: qrFor() | null, human, bigNo } → canvas */
export async function renderCard(s) {
  await Promise.all(['700 72px Rajdhani', '600 28px Rajdhani', '600 36px Inter', '400 30px Inter'].map((f) => document.fonts?.load(f).catch(() => {})));
  const C = palette(), W = 1080, H = 1350, M = 72;
  const c = document.createElement('canvas'); c.width = W; c.height = H;
  const g = c.getContext('2d');
  const ls = (px) => { if ('letterSpacing' in g) g.letterSpacing = `${px}px`; };
  g.fillStyle = C.page; g.fillRect(0, 0, W, H);
  // screentone over the top of the page, thinning out downwards
  g.save(); g.fillStyle = C.ink;
  for (let y = 0; y < 560; y += 12) { g.globalAlpha = 0.09 * (1 - y / 560); for (let x = (y / 12) % 2 ? 6 : 0; x < W; x += 12) { g.beginPath(); g.arc(x, y, 1.6, 0, 7); g.fill(); } }
  g.restore();
  // header: crimson tick + kicker, wordmark on the right
  g.fillStyle = C.accent; g.fillRect(M, 66, 8, 40);
  g.fillStyle = C.ink2; g.font = '600 30px Rajdhani, sans-serif'; ls(5); g.textBaseline = 'alphabetic';
  g.fillText(tr`CÓDIGO RIZETUNE · ${KIND_LABEL[s.kind].toUpperCase()}`, M + 24, 98); ls(3);
  g.font = '700 46px Rajdhani, sans-serif'; g.textAlign = 'right';
  g.fillStyle = C.accent; g.fillText('TUNE', W - M, 102); const tw = g.measureText('TUNE').width;
  g.fillStyle = C.ink; g.fillText('RIZE', W - M - tw - 4, 102); g.textAlign = 'left'; ls(0);
  g.fillStyle = C.rule; g.fillRect(M, 138, W - 2 * M, 2);
  // cover with a hard offset shadow (print misregistration)
  const cv = { x: M, y: 178, s: 344 };
  g.fillStyle = C.accent; g.fillRect(cv.x + 12, cv.y + 12, cv.s, cv.s);
  const imgs = (await Promise.all((s.covers ?? []).slice(0, 4).map(loadImg))).filter(Boolean);
  g.fillStyle = C.sheet; g.fillRect(cv.x, cv.y, cv.s, cv.s);
  const draw = (img, x, y, sz) => { const k = Math.min(img.width, img.height); g.drawImage(img, (img.width - k) / 2, (img.height - k) / 2, k, k, x, y, sz, sz); };
  if (imgs.length >= 4) imgs.forEach((im, i) => draw(im, cv.x + (i % 2) * cv.s / 2, cv.y + Math.floor(i / 2) * cv.s / 2, cv.s / 2));
  else if (imgs[0]) draw(imgs[0], cv.x, cv.y, cv.s);
  else drawMark(g, cv.x + cv.s * 0.2, cv.y + cv.s * 0.2, cv.s * 0.6, C.hi, C.lo);
  g.strokeStyle = C.ink; g.lineWidth = 3; g.strokeRect(cv.x + 1.5, cv.y + 1.5, cv.s - 3, cv.s - 3);
  // names
  const tx = cv.x + cv.s + 44, tw2 = W - M - tx;
  g.fillStyle = C.accent; g.font = '600 28px Rajdhani, sans-serif'; ls(5); g.fillText(KIND_LABEL[s.kind].toUpperCase(), tx, 214); ls(0);
  g.fillStyle = C.ink; g.font = '700 70px Rajdhani, sans-serif';
  const tl = wrap(g, String(s.title).toUpperCase(), tw2, 3);
  tl.forEach((l, i) => g.fillText(l, tx, 284 + i * 64));
  let y = 284 + (tl.length - 1) * 64 + 58;
  if (s.artist) { g.fillStyle = C.ink; g.font = '600 36px Inter, sans-serif'; for (const l of wrap(g, s.artist, tw2, 2)) { g.fillText(l, tx, y); y += 46; } }
  if (s.meta) { g.fillStyle = C.ink3; g.font = '600 28px Rajdhani, sans-serif'; ls(3); for (const l of wrap(g, s.meta.toUpperCase(), tw2, 2)) { y += 4; g.fillText(l, tx, y); y += 36; } ls(0); }
  g.fillStyle = C.rule; g.fillRect(M, 568, W - 2 * M, 2);
  // the QR on a light plate (or, for a list too long to scan, a note about the .rize file)
  const pl = { x: M, y: 606, s: 600 };
  g.fillStyle = C.accent; g.fillRect(pl.x + 12, pl.y + 12, pl.s, pl.s);
  if (s.qr) {
    g.fillStyle = C.light; g.fillRect(pl.x, pl.y, pl.s, pl.s);
    drawQR(g, s.qr, pl.x, pl.y, pl.s, C);
    g.strokeStyle = C.ink; g.lineWidth = 3; g.strokeRect(pl.x + 1.5, pl.y + 1.5, pl.s - 3, pl.s - 3); // outside the quiet zone
  } else {
    g.fillStyle = C.sheet; g.fillRect(pl.x, pl.y, pl.s, pl.s);
    g.strokeStyle = C.ink; g.lineWidth = 3; g.strokeRect(pl.x + 1.5, pl.y + 1.5, pl.s - 3, pl.s - 3);
    g.fillStyle = C.ink; g.font = '700 54px Rajdhani, sans-serif'; tr('LISTA LONGA\nDEMAIS PARA\nUM QR').split('\n').forEach((l, i) => g.fillText(l, pl.x + 48, pl.y + 120 + i * 56));
    g.fillStyle = C.ink2; g.font = '400 30px Inter, sans-serif'; tr('Peça o arquivo .rize, ou o\ncódigo copiado, para abrir\nno RizeTune.').split('\n').forEach((l, i) => g.fillText(l, pl.x + 48, pl.y + 330 + i * 42));
  }
  // right of the plate: how to open it, the kanji for "share", a hollow numeral
  const rx = pl.x + pl.s + 44;
  g.save(); g.globalAlpha = 0.07; g.fillStyle = C.ink; g.font = `600 200px ${KANJI}`; g.textBaseline = 'top';
  g.fillText('共', W - M - 190, 600); g.fillText('有', W - M - 190, 800); g.restore();
  g.fillStyle = C.ink3; g.font = '600 28px Rajdhani, sans-serif'; ls(5); g.fillText(tr('ABRA NO'), rx, 660); ls(2);
  g.font = '700 58px Rajdhani, sans-serif'; g.fillStyle = C.ink; g.fillText('RIZE', rx, 718);
  g.fillStyle = C.accent; g.fillText('TUNE', rx + g.measureText('RIZE').width + 3, 718); ls(0);
  g.fillStyle = C.ink2; g.font = '600 30px Inter, sans-serif';
  tr('Buscar ›\nAbrir código').split('\n').forEach((l, i) => g.fillText(l, rx, 776 + i * 42));
  if (s.bigNo) {
    g.save(); g.font = '700 132px Rajdhani, sans-serif'; g.lineWidth = 2.5; g.strokeStyle = C.ink; g.textBaseline = 'alphabetic';
    g.strokeText(s.bigNo, rx - 4, pl.y + pl.s - 8, W - M - rx + 4); g.restore();
  }
  // footer: the plain text, for anyone without RizeTune
  g.fillStyle = C.rule; g.fillRect(M, 1250, W - 2 * M, 2);
  g.fillStyle = C.ink2; g.font = '400 28px Inter, sans-serif'; g.fillText(wrap(g, s.human, 760, 1)[0] ?? '', M, 1302);
  g.fillStyle = C.ink3; g.font = `600 32px ${KANJI}`; g.textAlign = 'right'; g.fillText('20区', W - M, 1302); g.textAlign = 'left';
  return c;
}

// ---------------------------------------------------------------- Compartilhar
async function trackExtra(t) {
  if (!(LOCAL && t.online)) return {};
  const w = (await onlineMod())?.wantOf?.(t.id);
  return w ? { yt: w.ytUrl, dz: w.deezerId } : {};
}
const minutes = (tracks) => Math.max(1, Math.round(tracks.reduce((s, t) => s + (t.durationMs || 0), 0) / 60000));

/** Share one track (a DTO from any list, the queue, Now Playing). */
export async function shareTrack(t) {
  if (!t) return;
  const info = SC.trackInfo(t, await trackExtra(t));
  const code = SC.trackCode(info);
  openShare({
    kind: 'track', code, info, name: info.title, title: info.title, artist: info.artist,
    meta: [info.album, info.seconds ? fmt(info.seconds * 1000) : null].filter(Boolean).join(' · '),
    covers: [coverUrl(t.album?.coverHash, 1024)].filter(Boolean), bigNo: info.seconds ? fmt(info.seconds * 1000) : null,
    human: SC.human(info), yt: SC.youtubeLink(info),
  });
}
/** Share an album ({ name, artist, year, coverHash }) or a playlist ({ name, covers: [hash…] }) with its tracks. */
export async function shareList(kind, list, tracks) {
  if (!tracks?.length) { toast(tr('Lista vazia: nada para compartilhar'), 'error'); return; }
  const infos = await Promise.all(tracks.map(async (t) => SC.trackInfo(t, await trackExtra(t))));
  const code = await SC.listCode(kind, { name: list.name, artist: kind === 'album' ? list.artist : null, year: list.year }, infos);
  const hashes = list.coverHash ? [list.coverHash] : [...new Set((list.covers?.length ? list.covers : tracks.map((t) => t.album?.coverHash)).filter(Boolean))];
  openShare({
    kind, code, infos, name: list.name, title: list.name, artist: kind === 'album' ? list.artist : list.owner || '',
    meta: [kind === 'album' && list.year, `${nTracks(tracks.length)}`, `${minutes(tracks)} min`].filter(Boolean).join(' · '),
    covers: (hashes.length >= 4 ? hashes.slice(0, 4) : hashes.slice(0, 1)).map((h) => coverUrl(h, 512)).filter(Boolean),
    bigNo: `#${String(tracks.length).padStart(2, '0')}`,
    human: `${kind === 'album' ? `${list.artist} — ${list.name}` : list.name} (${nTracks(tracks.length)})`,
    file: SC.listFile(kind, { name: list.name, artist: kind === 'album' ? list.artist : null, year: list.year }, infos),
  });
}

function openShare(s) {
  const base = linkBase(), link = base ? SC.linkFor(s.code, base) : null;
  const qrText = link && link.length <= SC.QR_MAX ? link : s.code;
  const qr = qrText.length <= SC.QR_MAX ? qrFor(qrText) : null;
  const canNative = !!navigator.share;
  const linkLabel = link ? tr('Copiar link') : s.kind === 'track' ? tr('Copiar link do YouTube') : null;
  const plain = () => [s.human, link ?? (s.kind === 'track' ? s.yt : null), tr`Código RizeTune: ${s.code}`].filter(Boolean).join('\n');
  let png = null;
  modal(`<p class="modal-kicker rt-tech">${tr`Compartilhar · ${KIND_LABEL[s.kind]}`}</p>
    <h2>${esc(s.title)}</h2>
    <div class="share-grid">
      <figure class="share-card" data-sh-card><span class="share-wait rt-tech" role="status">${tr('Montando o cartão…')}</span></figure>
      <div class="share-side">
        <p class="share-who">${s.artist ? esc(s.artist) : ''}${s.meta ? `<span class="rt-tech">${esc(s.meta)}</span>` : ''}</p>
        <label class="share-code"><span class="rt-tech">${tr('Código RizeTune')}</span>
          <textarea readonly rows="${s.code.length > 160 ? 4 : 3}" spellcheck="false" data-sh-code>${esc(s.code)}</textarea></label>
        <p class="dim small">${tr('Quem tem o RizeTune abre em <b>Buscar › Abrir código</b>: colando o código, escolhendo a imagem ou apontando a câmera para o QR.')}${qr ? '' : ` ${tr('Esta lista é longa demais para um QR: mande o código ou o arquivo .rize.')}`}</p>
        <div class="share-actions">
          <button class="btn-primary" data-sh="code">${tr('Copiar código')}</button>
          ${linkLabel ? `<button class="btn-ghost rt-tech" data-sh="link">${linkLabel}</button>` : ''}
          <button class="btn-ghost rt-tech" data-sh="png">${tr('Salvar imagem')}</button>
          ${s.file ? `<button class="btn-ghost rt-tech" data-sh="file">${tr('Salvar arquivo .rize')}</button>` : ''}
          ${canNative ? `<button class="btn-ghost rt-tech" data-sh="native">${tr('Enviar…')}</button>` : ''}
        </div>
      </div>
    </div>
    <div class="actions"><button class="btn-ghost" data-close>${tr('Fechar')}</button></div>`, {
    wide: true,
    onMount: (el) => {
      el.classList.add('share-modal');
      const card = $('[data-sh-card]', el);
      const ready = renderCard({ ...s, qr }).then((c) => new Promise((res) => c.toBlob(res, 'image/png'))).then((b) => {
        png = b;
        const img = new Image(); img.alt = tr`Cartão de ${KIND_LABEL[s.kind].toLowerCase()}: ${s.human}, com o QR do código RizeTune`;
        img.src = URL.createObjectURL(b); img.dataset.shImg = '';
        card.replaceChildren(img);
        return b;
      }).catch((e) => { card.innerHTML = `<span class="err">${tr`Não deu para montar o cartão: ${esc(trMsg(e.message))}`}</span>`; });
      $('[data-sh-code]', el).addEventListener('focus', (e) => e.target.select());
      el.addEventListener('click', async (e) => {
        const b = e.target.closest('[data-sh]'); if (!b) return;
        const act = b.dataset.sh;
        if (act === 'code') { const ok = await copy(s.code); toast(ok ? tr('Código copiado') : tr('Não deu para copiar: selecione o código e copie'), ok ? '' : 'error'); }
        else if (act === 'link') {
          const ok = await copy(link ?? `${s.human}\n${s.yt}`);
          toast(ok ? (link ? tr('Link copiado') : tr('Nome e link do YouTube copiados')) : tr('Não deu para copiar'), ok ? '' : 'error');
        } else if (act === 'png') { const blob = png ?? (await ready); if (blob) { download(blob, `rizetune-${slug(s.name)}.png`); toast(tr('Imagem salva')); } }
        else if (act === 'file') { download(new Blob([s.file], { type: 'application/json' }), `${slug(s.name)}.rize`); toast(tr('Arquivo .rize salvo')); }
        else if (act === 'native') {
          const blob = png ?? (await ready);
          const files = blob ? [new File([blob], `rizetune-${slug(s.name)}.png`, { type: 'image/png' })] : [];
          const data = { title: s.title, text: plain(), ...(files.length && navigator.canShare?.({ files }) ? { files } : {}) };
          try { await navigator.share(data); } catch (err) { if (err?.name !== 'AbortError') toast(tr('Não deu para enviar daqui: copie o código'), 'error'); }
        }
      });
    },
  });
}

// ---------------------------------------------------------------- Abrir código: resolve to something playable
const SEARCH_Q = (o) => `${o.title}`.replace(/\s*[([](feat|ft|with|com)\.?\s[^)\]]*[)\]]/gi, '').trim();
async function inLibrary(o) {
  for (const q of [SEARCH_Q(o), `${SC.tokens(o.artist)[0] ?? ''} ${SC.tokens(SEARCH_Q(o)).slice(0, 2).join(' ')}`]) {
    const r = await api('/api/search?q=' + encodeURIComponent(q.trim())).catch(() => null);
    const hit = SC.bestMatch(o, (r?.tracks ?? []).filter((t) => !t.online));
    if (hit) return hit;
  }
  return null;
}
/** → { t (DTO, ready), where: 'library' | 'online' } or { later: () => Promise<DTO>, where: 'remote' } or { where: null } */
async function resolveTrack(o) {
  const hit = await inLibrary(o);
  if (hit) return { t: hit, where: 'library' };
  if (LOCAL) {
    const on = await onlineMod();
    if (on?.ONLINE) {
      const yt = o.yt ? `https://www.youtube.com/watch?v=${o.yt}` : undefined;
      const w = { key: o.dz ? `dz:${o.dz}` : o.yt ? `yt:${o.yt}` : `q:${SC.fold(o.artist)}|${SC.fold(o.title)}`, title: o.title, artist: o.artist, album: o.album, durationMs: (o.seconds || 0) * 1000,
        deezerId: o.dz, ytUrl: yt, cover: o.yt ? `https://i.ytimg.com/vi/${o.yt}/hqdefault.jpg` : null, thumb: o.yt ? `https://i.ytimg.com/vi/${o.yt}/mqdefault.jpg` : null };
      return { t: on.dto(w), where: 'online' };
    }
    return { where: null };
  }
  if (!hunt()) return { where: null };
  let dz = o.dz;
  if (!dz && !o.yt) {
    const list = await api('/api/discover?q=' + encodeURIComponent(`${o.artist} ${SEARCH_Q(o)}`)).catch(() => []);
    dz = SC.bestMatch(o, list.map((d) => ({ ...d, artist: d.artist })))?.deezerId ?? null;
  }
  if (!dz && !o.yt) return { where: null };
  let p = null;
  const later = () => (p ??= post('/api/remote', dz ? { deezerId: dz } : { url: `https://www.youtube.com/watch?v=${o.yt}`, title: o.title, artist: o.artist, durationMs: (o.seconds || 0) * 1000 || undefined }));
  return { later, where: 'remote' };
}
const ready = (r) => (r.t ? Promise.resolve(r.t) : r.later ? r.later() : Promise.reject(new Error('não encontrada')));
async function pool(items, n, fn) {
  const out = new Array(items.length); let i = 0;
  await Promise.all(Array.from({ length: Math.min(n, items.length) }, async () => { while (i < items.length) { const k = i++; out[k] = await fn(items[k], k); } }));
  return out;
}

const WHERE = { library: tr('No seu acervo'), online: tr('Toca da internet'), remote: tr('Toca da internet'), null: tr('Não encontrada') };
const coverOfInfo = (o, r) => (r?.t ? coverUrl(r.t.album?.coverHash, 256) : o.yt ? `https://i.ytimg.com/vi/${o.yt}/mqdefault.jpg` : null);
const coverEl = (url) => `<span class="cover cover-sm${url ? '' : ' empty'}"${url ? ` style="background-image:url('${esc(url)}')"` : ''}></span>`;

async function showResult(out, parsed) {
  if (parsed.kind === 'track') {
    const o = parsed.track;
    out.innerHTML = `<p class="rt-tech dim" role="status">${tr`Procurando “${esc(o.title)}”…`}</p>`;
    const r = await resolveTrack(o);
    const where = WHERE[r.where], d = r.where === 'library' ? SC.trackInfo(r.t) : o; // show the library's own names when it matched
    out.innerHTML = `<section class="oc-result">
      <div class="oc-head">${coverEl(coverOfInfo(o, r))}
        <div class="meta"><p class="t1">${esc(d.title)}</p><p class="t2">${esc(d.artist)}${d.album ? ` · ${esc(d.album)}` : ''}${d.seconds ? ` · ${fmt(d.seconds * 1000)}` : ''}</p>
        <p class="oc-where rt-tech${r.where ? '' : ' miss'}">${where}</p></div></div>
      ${r.where ? `<div class="actions"><button class="btn-primary" data-oc="play">${tr('Tocar')}</button><button class="btn-ghost rt-tech" data-oc="queue">${tr('Adicionar à fila')}</button><button class="btn-ghost rt-tech" data-oc="save">${tr('Salvar nas curtidas')}</button></div>`
        : `<p class="dim small">${LOCAL && !PC ? tr('Esta música não está neste aparelho. No app de PC ela toca da internet.') : tr('Não achei esta música por aqui.')}</p>
           <div class="actions"><a class="btn-ghost rt-tech" href="${esc(SC.youtubeLink(o))}" target="_blank" rel="noopener">${tr('Procurar no YouTube')}</a></div>`}
    </section>`;
    out.onclick = async (e) => {
      const b = e.target.closest('[data-oc]'); if (!b) return;
      b.disabled = true;
      try {
        const t = await ready(r);
        if (b.dataset.oc === 'play') { await playWithRadio(t); toast(tr`Tocando “${t.title}”`); }
        else if (b.dataset.oc === 'queue') addToQueue([t]);
        else if (S.likes.has(t.id)) toast(tr('Já está nas curtidas'));
        else { emit('toggle-like', t); toast(tr('Salva nas curtidas')); }
      } catch (err) { toast(tr`Não deu: ${trMsg(err.message)}`, 'error'); } finally { b.disabled = false; }
    };
    return r;
  }
  // album / playlist
  const n = parsed.tracks.length;
  out.innerHTML = `<p class="rt-tech dim" role="status">${n === 1 ? tr('Procurando 1 música…') : tr`Procurando ${n} músicas…`}</p>`;
  const res = await pool(parsed.tracks, 4, (o) => resolveTrack(o));
  const found = res.filter((r) => r.where).length;
  out.innerHTML = `<section class="oc-result">
    <div class="oc-head">${coverEl(coverOfInfo(parsed.tracks[0], res[0]))}
      <div class="meta"><p class="t1">${esc(parsed.name || KIND_LABEL[parsed.kind])}</p><p class="t2">${KIND_LABEL[parsed.kind]}${parsed.artist ? ` · ${esc(parsed.artist)}` : ''}${parsed.year ? ` · ${esc(parsed.year)}` : ''}</p>
      <p class="oc-where rt-tech${found ? '' : ' miss'}">${tr`${found} de ${n} encontradas`}</p></div></div>
    <ol class="oc-list">${parsed.tracks.map((o, i) => `<li class="${res[i].where ? '' : 'miss'}"><span class="t1">${esc(o.title)}</span><span class="t2">${esc(o.artist)}</span><span class="rt-tech">${res[i].where ? (res[i].where === 'library' ? 'acervo' : 'internet') : 'faltando'}</span></li>`).join('')}</ol>
    ${found ? `<div class="actions"><button class="btn-primary" data-oc="play">${tr('Tocar')}</button><button class="btn-ghost rt-tech" data-oc="queue">${tr('Adicionar à fila')}</button><button class="btn-ghost rt-tech" data-oc="save">${tr('Salvar como playlist')}</button></div>` : `<p class="dim small">${tr('Nenhuma destas músicas está por aqui.')}</p>`}
  </section>`;
  const all = async () => (await Promise.all(res.map((r) => (r.where ? ready(r).catch(() => null) : null)))).filter(Boolean);
  out.onclick = async (e) => {
    const b = e.target.closest('[data-oc]'); if (!b) return;
    b.disabled = true;
    try {
      if (b.dataset.oc === 'save') {
        // the server edition keeps only songs already in its library in a playlist
        const ids = (LOCAL ? await all() : res.filter((r) => r.where === 'library').map((r) => r.t)).map((t) => t.id);
        if (!ids.length) { toast(tr('Nenhuma destas músicas está no acervo para salvar'), 'error'); return; }
        const name = parsed.kind === 'album' && parsed.artist ? `${parsed.name} — ${parsed.artist}` : parsed.name || tr('Playlist compartilhada');
        const { id } = await post('/api/playlists', { name: name.slice(0, 100), trackIds: ids });
        S.playlists = await api('/api/playlists').catch(() => S.playlists); emit('playlists');
        toast(ids.length < n ? tr`Playlist salva com ${ids.length} de ${n} músicas` : tr('Playlist salva'));
        location.hash = `#/playlist/${id}`;
        return;
      }
      const ts = await all();
      if (!ts.length) { toast(tr('Nada para tocar'), 'error'); return; }
      if (b.dataset.oc === 'play') { await playContext(ts, 0, tr`Código • ${parsed.name || KIND_LABEL[parsed.kind]}`); toast(ts.length === 1 ? tr('1 música na fila') : tr`${ts.length} músicas na fila`); }
      else addToQueue(ts);
    } catch (err) { toast(tr`Não deu: ${trMsg(err.message)}`, 'error'); } finally { b.disabled = false; }
  };
  return res;
}

// ---------------------------------------------------------------- reading a QR from an image or the camera
let scanMod = null;
const scanner = () => (scanMod ??= import('./qr-scan.js'));
function pixels(src, w, h, max) {
  const k = Math.min(1, max / Math.max(w, h)), cw = Math.max(1, Math.round(w * k)), ch = Math.max(1, Math.round(h * k));
  const c = document.createElement('canvas'); c.width = cw; c.height = ch;
  const g = c.getContext('2d', { willReadFrequently: true });
  g.fillStyle = '#fff'; g.fillRect(0, 0, cw, ch); g.drawImage(src, 0, 0, cw, ch);
  return g.getImageData(0, 0, cw, ch);
}
/** Text of the first QR in an image file / bitmap / canvas, or null. */
export async function readQR(file) {
  const { scan } = await scanner();
  const bmp = file instanceof Blob ? await createImageBitmap(file) : file;
  for (const max of [1600, 900, 2400]) {
    const d = pixels(bmp, bmp.width, bmp.height, max);
    const r = scan(d.data, d.width, d.height);
    if (r) return r.text;
    if (Math.max(bmp.width, bmp.height) <= max) break;
  }
  return null;
}
async function startCamera(box, onText) {
  const video = $('video', box);
  let stream;
  try { stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment', width: { ideal: 1280 } }, audio: false }); }
  catch (e) { box.hidden = true; toast(e?.name === 'NotAllowedError' ? tr('Sem permissão para usar a câmera') : tr('Nenhuma câmera disponível'), 'error'); return () => {}; }
  video.srcObject = stream; box.hidden = false;
  await video.play().catch(() => {});
  let det = null;
  try { if ('BarcodeDetector' in window && (await BarcodeDetector.getSupportedFormats()).includes('qr_code')) det = new BarcodeDetector({ formats: ['qr_code'] }); } catch { det = null; }
  const { scan } = await scanner();
  let on = true;
  const stop = () => { on = false; stream.getTracks().forEach((t) => t.stop()); video.srcObject = null; box.hidden = true; };
  const tick = async () => {
    if (!on) return;
    if (!video.isConnected) return stop(); // the dialog was closed
    let text = null;
    if (video.readyState >= 2 && video.videoWidth) {
      try {
        if (det) text = (await det.detect(video))[0]?.rawValue ?? null;
        else { const d = pixels(video, video.videoWidth, video.videoHeight, 720); text = scan(d.data, d.width, d.height)?.text ?? null; }
      } catch { /* a frame that failed to read */ }
    }
    if (text && SC.looksLikeCode(text)) { stop(); onText(text); return; }
    setTimeout(tick, det ? 150 : 260);
  };
  tick();
  return stop;
}

/** Abrir código: paste / pick an image or a .rize file / camera. `prefill` = a code to open right away. */
export function openCode(prefill = '') {
  const cam = !!navigator.mediaDevices?.getUserMedia;
  modal(`<p class="modal-kicker rt-tech">${tr('Código RizeTune')}</p>
    <h2>${tr('Abrir código')}</h2>
    <p class="dim">${tr('Cole o código ou o link que te mandaram, escolha a imagem com o QR, ou um arquivo .rize.')}</p>
    <form class="form oc-form" data-oc-form>
      <textarea name="code" rows="3" spellcheck="false" autocomplete="off" placeholder="${tr('rize:t:…  ou o link')}">${esc(prefill)}</textarea>
      <div class="oc-drop" data-oc-drop tabindex="-1"><span>${tr('Arraste para cá uma imagem com QR ou um arquivo .rize')}</span>
        <label class="btn-ghost rt-tech file-btn">${tr('Escolher arquivo')}<input type="file" accept="image/*,.rize,application/json,text/plain" data-oc-file hidden></label></div>
      <div class="oc-cam" data-oc-cam hidden><video playsinline muted aria-label="${tr('Câmera')}"></video><i class="oc-frame" aria-hidden="true"></i></div>
      <p class="err" data-oc-err role="alert"></p>
      <div class="actions">
        ${navigator.clipboard?.readText ? `<button type="button" class="btn-ghost rt-tech" data-oc-paste>${tr('Colar')}</button>` : ''}
        ${cam ? `<button type="button" class="btn-ghost rt-tech" data-oc-camera>${tr('Usar câmera')}</button>` : ''}
        <button class="btn-primary">${tr('Abrir')}</button>
      </div>
    </form>
    <div data-oc-out aria-live="polite"></div>`, {
    wide: true,
    onMount: (el) => {
      el.classList.add('oc-modal');
      const form = $('[data-oc-form]', el), ta = form.elements.code, err = $('[data-oc-err]', el), out = $('[data-oc-out]', el);
      let stopCam = null;
      const go = async (text) => {
        err.textContent = '';
        let p;
        try { p = await SC.parseCode(text); } catch (e) { err.textContent = tr`Não deu para ler: ${trMsg(e.message)}.`; return; }
        if (!p) { err.textContent = tr('Isto não parece um código RizeTune.'); return; }
        try { await showResult(out, p); } catch (e) { out.innerHTML = `<p class="err">${esc(trMsg(e.message))}</p>`; }
      };
      form.addEventListener('submit', (e) => { e.preventDefault(); go(ta.value); });
      ta.addEventListener('paste', () => setTimeout(() => { if (SC.looksLikeCode(ta.value)) go(ta.value); }));
      const fromFile = async (f) => {
        if (!f) return;
        err.textContent = ''; out.innerHTML = `<p class="rt-tech dim" role="status">${tr('Lendo o arquivo…')}</p>`;
        try {
          if (/^image\//.test(f.type) || /\.(png|jpe?g|webp|gif|bmp)$/i.test(f.name)) {
            const text = await readQR(f);
            if (!text) { out.innerHTML = ''; err.textContent = tr('Não achei um QR nesta imagem. Tente uma foto mais nítida, com o código inteiro.'); return; }
            ta.value = text; go(text);
          } else { const text = await f.text(); ta.value = text.length > 400 ? `${text.slice(0, 400)}…` : text; go(text); }
        } catch (e) { out.innerHTML = ''; err.textContent = tr`Não deu para abrir o arquivo: ${trMsg(e.message)}`; }
      };
      $('[data-oc-file]', el).addEventListener('change', (e) => fromFile(e.target.files[0]));
      const drop = $('[data-oc-drop]', el);
      drop.addEventListener('dragover', (e) => { e.preventDefault(); e.stopPropagation(); drop.classList.add('over'); });
      drop.addEventListener('dragleave', () => drop.classList.remove('over'));
      drop.addEventListener('drop', (e) => { e.preventDefault(); e.stopPropagation(); drop.classList.remove('over'); fromFile(e.dataTransfer.files[0]); });
      $('[data-oc-paste]', el)?.addEventListener('click', async () => {
        try { const t = await navigator.clipboard.readText(); ta.value = t; if (SC.looksLikeCode(t)) go(t); else err.textContent = tr('A área de transferência não tem um código RizeTune.'); }
        catch { err.textContent = tr('O navegador não deixou colar: use Ctrl+V no campo.'); }
      });
      $('[data-oc-camera]', el)?.addEventListener('click', async (e) => {
        if (stopCam) { stopCam(); stopCam = null; e.target.textContent = tr('Usar câmera'); return; }
        e.target.textContent = tr('Parar câmera');
        stopCam = await startCamera($('[data-oc-cam]', el), (text) => { stopCam = null; e.target.textContent = tr('Usar câmera'); ta.value = text; go(text); });
      });
      if (prefill) go(prefill);
      else clipboardPeek().then((t) => { if (t && SC.looksLikeCode(t) && !ta.value) { ta.value = t.trim(); go(t); } });
    },
  });
}
/** The clipboard, only when this site already has permission to read it (never prompts, never reads silently otherwise). */
async function clipboardPeek() {
  try {
    const p = await navigator.permissions?.query({ name: 'clipboard-read' });
    return p?.state === 'granted' ? await navigator.clipboard.readText() : null;
  } catch { return null; }
}

/** Search box: a pasted code shows this card instead of searching. */
export const codeCard = (v) => `<div class="import-card"><div class="import-head"><span class="rt-tech"><i class="rt-mark"></i> ${tr('Código RizeTune')}</span></div>
  <p class="dim" style="margin:8px 0 0">${tr('Isto é um código de música do RizeTune.')}</p>
  <div class="actions"><button class="btn-primary" data-open-code="${esc(v)}">${tr('Abrir código')}</button></div></div>`;
export const looksLikeCode = SC.looksLikeCode;

// ---------------------------------------------------------------- wiring: Now Playing button, search button, links
document.addEventListener('click', (e) => {
  const b = e.target.closest('[data-act="share"], [data-open-code]');
  if (!b) return;
  if (b.dataset.act === 'share') { const t = current(); if (t) shareTrack(t); else toast(tr('Nada tocando para compartilhar')); }
  else openCode(b.dataset.openCode || '');
});
// <origin>/#/r/t/… — a shared link: open it once the app is ready (after login on the server edition)
function takeLink() {
  const h = location.hash;
  if (!/^#\/r\//.test(h)) return;
  history.replaceState(null, '', '#/search');
  const wait = setInterval(() => { if (S.user && !$('#app').hidden) { clearInterval(wait); openCode(h); } }, 250);
}
takeLink();
addEventListener('hashchange', takeLink);
export { QR_ICON };

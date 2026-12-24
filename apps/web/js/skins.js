// The four styles of the app (Original, Kakugan, Sintonia, Capa): the first-run chooser, the cards of
// Ajustes > Aparência and Kakugan's opening on Início. The looks themselves are in /skins.css.
import { tr } from './i18n.js';
import { $, $$, S, SKIN_NAME, coverAttrs, coverClass, esc, on, skin } from './core.js';
import { P, current, durSec, seekMs } from './player.js';
import { firstPick } from './discover.js';
import { langSeg, setSkin, toneSeg } from './look.js';

const ABOUT = {
  '': tr('Tinta e carmesim, com tudo à mão'),
  kakugan: tr('O título da música em tamanho de cartaz'),
  sintonia: tr('Um rádio com mostrador de estilos'),
  capa: tr('Claro ou escuro, na cor da capa que toca'),
};
// a small still of each style, in its own colours and typeface
const BARS = Array.from({ length: 25 }, (_, i) => { const x = (i - 12) / 12; return Math.max(0.08, (1 - x * x) * (Math.abs(x) < 0.09 ? 0.35 : 1)); });
const STILL = {
  '': `<b>${tr('Início')}</b><span class="pv-row"><i></i><i></i><i></i></span><span class="pv-dock"><i></i></span>`,
  kakugan: `<b>Kaku-<br>gan</b><span class="pv-eye">${BARS.map((h) => `<i style="--h:${h.toFixed(2)}"></i>`).join('')}</span>`,
  sintonia: '<span class="pv-glass"><b>Jazz</b><i class="pv-ticks"></i><i class="pv-needle"></i></span><span class="pv-row"><i></i><i></i><i></i><i></i></span>',
  capa: '<span class="pv-side"><i></i><b>Capa</b></span><span class="pv-grid"><i></i><i></i><i></i></span>',
};
export const skinCards = () => `<div class="skin-cards" role="radiogroup" aria-label="${tr('Estilo')}">${Object.entries(SKIN_NAME).map(([k, name]) =>
  `<button type="button" role="radio" class="skin-card" data-skin-set="${k}" aria-checked="${skin() === k}"><span class="pv pv-${k || 'original'}" aria-hidden="true">${STILL[k]}</span><span class="skin-cap"><b>${name}</b><small>${ABOUT[k]}</small></span></button>`).join('')}</div>`;
const paintCards = () => $$('[data-skin-set]').forEach((b) => b.setAttribute('aria-checked', b.dataset.skinSet === skin()));
on('skin', paintCards);
// arrow keys move the choice, as in any radio group
document.addEventListener('keydown', (e) => {
  const b = e.target.closest?.('[data-skin-set]'), step = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1 }[e.key];
  if (!b || !step) return;
  e.preventDefault();
  const all = $$('[data-skin-set]', b.parentElement), next = all[(all.indexOf(b) + step + all.length) % all.length];
  next.focus(); setSkin(next.dataset.skinSet, next);
});

// ---------------------------------------------------------------- first run
const SEEN = 'rt_skin_ok';
/** Once per device: pick a style before anything else. Every choice shows at once on the page behind. */
export function offerSkins() {
  try { if (localStorage.getItem(SEEN)) return; } catch { return; } // no storage: the choice could not be kept
  if ($('.skin-pick')) return;
  const el = document.createElement('div');
  el.className = 'skin-pick';
  el.innerHTML = `<div class="skin-pick-in" role="dialog" aria-modal="true" aria-labelledby="skinPickT">
    ${langSeg()}
    <h2 id="skinPickT">${tr('Escolha a cara do seu RizeTune')}</h2>
    <p>${tr('Toque para experimentar. Dá para trocar quando quiser em Ajustes.')}</p>
    ${skinCards()}
    ${toneSeg()}
    <button type="button" class="btn-primary" data-skin-done></button></div>`;
  const app = $('#app'), done = $('[data-skin-done]', el);
  const label = () => (done.textContent = tr`Usar ${SKIN_NAME[skin()]}`);
  const off = on('skin', label);
  const close = () => {
    try { localStorage.setItem(SEEN, '1'); } catch { /* asked again next time */ }
    off(); app.inert = false; el.classList.add('closing'); setTimeout(() => el.remove(), 200); $('#view').focus({ preventScroll: true });
  };
  el.addEventListener('click', (e) => {
    const b = e.target.closest('[data-skin-set]');
    if (b) setSkin(b.dataset.skinSet, b); else if (e.target.closest('[data-skin-done]')) close();
  });
  el.addEventListener('keydown', (e) => { if (e.key === 'Escape') close(); });
  label(); app.inert = true; document.body.append(el);
  $('[aria-checked="true"]', el).focus({ preventScroll: true });
}

// ---------------------------------------------------------------- Kakugan: Início opens with the song itself
const N = 81; // the logo's bars, as wide as the page: they open while the song plays and show how far it is
const EYE = Array.from({ length: N }, (_, k) => {
  const x = (k - (N - 1) / 2) / ((N - 1) / 2);
  return Math.max(0.05, (1 - x * x) ** 1.15 * (Math.abs(x) < 0.055 ? 0.34 : 1) * (0.72 + 0.28 * Math.abs(Math.sin(k * 2.3))));
});
const bars = EYE.map((h, k) => `<i style="--h:${h.toFixed(2)};--dl:${Math.abs(k - (N - 1) / 2) * 4}ms"></i>`).join('');
let shown = '';
function paintHero(root = document) {
  const box = $('[data-hero]', root); if (!box) return;
  const cur = current(), t = cur ?? firstPick();
  const key = skin() === 'kakugan' && t ? `${cur ? 'c' : 'p'}${t.id}` : '';
  if (key === shown && box.childElementCount === (key ? 1 : 0)) return;
  shown = key;
  if (!key) { box.innerHTML = ''; return; }
  box.innerHTML = `<section class="hero${t.title.length > 26 ? ' long' : ''}" aria-label="${cur ? tr('Tocando agora') : tr('Sugestão')}">
    <div class="hero-t"><p class="hero-why">${cur ? tr('Tocando agora') : tr('Você ainda não ouviu')}</p>
      <h2>${esc(t.title)}</h2><p class="hero-by">${esc(t.artist.name)}</p>
      <div class="actions">${cur
        ? `<button type="button" class="btn-primary hero-toggle" data-act="toggle"><span class="is-off">${tr('Tocar')}</span><span class="is-on">${tr('Pausar')}</span></button><button type="button" class="btn-ghost" data-act="next">${tr('Pular')}</button><button type="button" class="btn-ghost hero-like" data-act="like" data-like><span class="is-off">${tr('Curtir')}</span><span class="is-on">${tr('Curtida')}</span></button>`
        : `<button type="button" class="btn-primary" data-dsc-play>${tr('Tocar novidades')}</button><button type="button" class="btn-ghost" data-dsc-more>${tr('Trocar sugestões')}</button>`}</div></div>
    <span class="cover${coverClass(t.album.coverHash)}" ${coverAttrs(t.album.coverHash, 512)}></span>
    <div class="eye${cur ? ' seekable' : ''}" aria-hidden="true"><div class="eye-b">${bars}</div><div class="eye-b eye-p">${bars}</div></div></section>`;
  $('.hero-like', box)?.classList.toggle('on', S.likes.has(t.id));
}
export const mountHero = (root) => { shown = ''; paintHero(root); };
for (const ev of ['queue', 'picks', 'skin']) on(ev, () => paintHero());
document.addEventListener('click', (e) => { // the dock's seek bar is the keyboard way to do this
  const eye = e.target.closest?.('.eye.seekable'); if (!eye || !durSec()) return;
  const r = eye.getBoundingClientRect();
  seekMs(Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)) * durSec() * 1000);
});

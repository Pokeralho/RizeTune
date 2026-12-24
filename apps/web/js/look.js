// Ajustes > Aparência: style, theme side, accent, text size, list density, lyrics size and motion.
// Stored in localStorage `rt_look` and applied as attributes on <html> (index.html applies them before first paint).
import { LANGS, lang, setLang, tr } from './i18n.js';
import { $, $$, SIDE_NAME, applySide, emit, isDark, on, paintSide, reveal, setSide, side, skin, toast, tone } from './core.js';
import { skinCards } from './skins.js';

const KEY = 'rt_look';
const ATTRS = ['skin', 'accent', 'text', 'density', 'motion'];
const SIDE_INFO = { ghoul: tr('Escuro'), human: tr('Claro'), ccg: tr('Claro e azul') };
const ACCENTS = [['', tr('Do tema')], ['crimson', tr('Carmesim')], ['steel', tr('Aço')], ['amber', tr('Âmbar')], ['violet', tr('Violeta')], ['green', tr('Verde')]];
const TEXT = [['s', tr('Menor')], ['', 'Normal'], ['l', tr('Maior')], ['xl', tr('Enorme')]];
const DENSITY = [['compact', tr('Compacta')], ['', 'Normal'], ['roomy', tr('Espaçosa')]];

export function getLook() {
  try { return JSON.parse(localStorage.getItem(KEY) || '{}') || {}; } catch { return {}; }
}
export function applyLook(l = getLook()) {
  const d = document.documentElement;
  for (const k of ATTRS) { if (l[k]) d.dataset[k] = l[k]; else delete d.dataset[k]; }
  if (l.lyrics && +l.lyrics !== 1) d.style.setProperty('--lyric-scale', l.lyrics); else d.style.removeProperty('--lyric-scale');
}
export function setLook(patch) {
  const l = { ...getLook(), ...patch };
  for (const k of Object.keys(l)) if (l[k] === '' || l[k] == null) delete l[k];
  try { localStorage.setItem(KEY, JSON.stringify(l)); } catch { /* private mode */ }
  applyLook(l);
  return l;
}

/** Change the style of the whole app ('' = Original). */
export function setSkin(next, from) {
  if (next === skin()) return;
  reveal(() => { setLook({ skin: next }); applySide(); emit('skin', next); }, from);
}

/** Capa, light or dark ('' | 'dark' | 'auto'). */
export function setTone(next, from) {
  if (next === tone()) return;
  reveal(() => { setLook({ tone: next }); applySide(); }, from);
}
/** The quick switch: to the other of the two, whatever the system says. */
export const flipTone = (from) => setTone(isDark() ? '' : 'dark', from);
/** Light | Dark | As the system: shown while Capa is the style (skins.css). */
export const toneSeg = () => `<div class="look-seg look-tone" role="radiogroup" aria-label="${tr('Claro ou escuro')}">${[['', tr('Claro')], ['dark', tr('Escuro')], ['auto', tr('Igual ao sistema')]].map(([v, l]) =>
  `<button type="button" role="radio" class="chip" data-tone-set="${v}" aria-checked="${tone() === v}">${l}</button>`).join('')}</div>`;
document.addEventListener('click', (e) => { const b = e.target.closest?.('[data-tone-set]'); if (b) setTone(b.dataset.toneSet, b); });
on('side', () => $$('[data-tone-set]').forEach((b) => b.setAttribute('aria-checked', b.dataset.toneSet === tone())));

const seg = (name, opts, cur, label) => `<div class="look-seg" role="radiogroup" aria-label="${label}">${opts.map(([v, l]) =>
  `<button type="button" role="radio" class="chip" data-look="${name}" data-v="${v}" aria-checked="${(cur || '') === v}">${l}</button>`).join('')}</div>`;

/** English | Português: for someone who can't read the page yet, so each name is in its own language and the label in both. */
export const langSeg = () => `<div class="look-seg lang-seg" role="radiogroup" aria-label="Idioma / Language">${Object.entries(LANGS).map(([k, name]) =>
  `<button type="button" role="radio" class="chip" data-lang-set="${k}" lang="${k}" aria-checked="${k === lang}">${name}</button>`).join('')}</div>`;
document.addEventListener('click', (e) => { const b = e.target.closest?.('[data-lang-set]'); if (b) setLang(b.dataset.langSet); });
document.addEventListener('keydown', (e) => { // arrow keys move the choice, as in the style cards
  const b = e.target.closest?.('[data-lang-set]');
  if (!b || !/^Arrow/.test(e.key)) return;
  e.preventDefault();
  const next = b.nextElementSibling ?? b.previousElementSibling;
  next.focus(); setLang(next.dataset.langSet);
});

export function appearanceCard() {
  const l = getLook(), s = side();
  return `<section class="panel-card look-card"><h3>${tr('Aparência')}</h3>
    <p class="field-h rt-tech">${tr('Idioma')}</p>
    ${langSeg()}
    <p class="field-h rt-tech">${tr('Estilo')}</p>
    ${skinCards()}
    <p class="field-h rt-tech look-tone">${tr('Tema')}</p>
    ${toneSeg()}
    <p class="field-h rt-tech look-side">${tr('Tema')}</p>
    <div class="side-switch three look-side" role="radiogroup" aria-label="${tr('Tema')}">
      ${Object.keys(SIDE_NAME).map((k) => `<button type="button" role="radio" class="side-opt side-${k}" data-side-set="${k}" aria-pressed="${s === k}" aria-checked="${s === k}"><i class="side-eye" aria-hidden="true"></i><span><b>${SIDE_NAME[k]}</b><small>${SIDE_INFO[k]}</small></span></button>`).join('')}
    </div>
    <p class="field-h rt-tech">${tr('Cor de destaque')}</p>
    <div class="look-swatches" role="radiogroup" aria-label="${tr('Cor de destaque')}">${ACCENTS.map(([v, n]) =>
      `<button type="button" role="radio" class="swatch" data-look="accent" data-v="${v}" data-sw="${v || 'auto'}" aria-checked="${(l.accent || '') === v}" title="${n}"><i aria-hidden="true"></i><span>${n}</span></button>`).join('')}</div>
    <p class="field-h rt-tech">${tr('Tamanho do texto')}</p>
    ${seg('text', TEXT, l.text, tr('Tamanho do texto'))}
    <p class="field-h rt-tech">${tr('Listas de músicas')}</p>
    ${seg('density', DENSITY, l.density, tr('Densidade das listas'))}
    <p class="field-h rt-tech"><label for="lookLyrics">${tr('Tamanho das letras')}</label> <output class="dim" id="lookLyricsOut">${Math.round((+l.lyrics || 1) * 100)}%</output></p>
    <input type="range" id="lookLyrics" class="look-range" min="0.8" max="1.4" step="0.05" value="${+l.lyrics || 1}">
    <label class="check"><input type="checkbox" data-look-motion ${l.motion === 'reduce' ? 'checked' : ''}> <span>${tr('Reduzir animações')}</span></label>
    <div class="actions"><button type="button" class="btn-ghost rt-tech" data-look-reset>${tr('Voltar ao padrão')}</button></div>
  </section>`;
}

/** Wire the card. Changes apply live; nothing needs a save button. */
export function bindAppearance() {
  const card = $('.look-card'); if (!card) return;
  const paint = () => {
    const l = getLook();
    $$('[data-look]', card).forEach((b) => b.setAttribute('aria-checked', (l[b.dataset.look] || '') === b.dataset.v));
    $$('[data-side-set]', card).forEach((b) => b.setAttribute('aria-checked', b.dataset.sideSet === side()));
  };
  card.addEventListener('click', (e) => {
    const sk = e.target.closest('[data-skin-set]');
    if (sk) return void setSkin(sk.dataset.skinSet, sk);
    const b = e.target.closest('[data-look]');
    if (b) { setLook({ [b.dataset.look]: b.dataset.v }); paint(); return; }
    const sd = e.target.closest('[data-side-set]');
    if (sd) { setSide(sd.dataset.sideSet, sd); setTimeout(paint, 300); return; }
    if (e.target.closest('[data-look-reset]')) {
      try { localStorage.removeItem(KEY); } catch { /* ignore */ }
      try { localStorage.setItem('rt_side', 'ghoul'); } catch { /* ignore */ }
      applyLook({}); applySide(); emit('skin', ''); paint();
      const r = $('#lookLyrics', card); r.value = 1; $('#lookLyricsOut', card).textContent = '100%';
      toast(tr('Aparência padrão'));
    }
  });
  const r = $('#lookLyrics', card);
  r.addEventListener('input', () => { setLook({ lyrics: +r.value === 1 ? '' : r.value }); $('#lookLyricsOut', card).textContent = `${Math.round(r.value * 100)}%`; });
  $('[data-look-motion]', card).addEventListener('change', (e) => setLook({ motion: e.target.checked ? 'reduce' : '' }));
  paintSide();
}

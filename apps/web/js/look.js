// Ajustes > Aparência: style, theme side, accent, text size, list density, lyrics size and motion.
// Stored in localStorage `rt_look` and applied as attributes on <html> (index.html applies them before first paint).
import { $, $$, SIDE_NAME, applySide, emit, paintSide, reveal, setSide, side, skin, toast } from './core.js';
import { skinCards } from './skins.js';

const KEY = 'rt_look';
const ATTRS = ['skin', 'accent', 'text', 'density', 'motion'];
const SIDE_INFO = { ghoul: 'Escuro', human: 'Claro', ccg: 'Claro e azul' };
const ACCENTS = [['', 'Do tema'], ['crimson', 'Carmesim'], ['steel', 'Aço'], ['amber', 'Âmbar'], ['violet', 'Violeta'], ['green', 'Verde']];
const TEXT = [['s', 'Menor'], ['', 'Normal'], ['l', 'Maior'], ['xl', 'Enorme']];
const DENSITY = [['compact', 'Compacta'], ['', 'Normal'], ['roomy', 'Espaçosa']];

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

const seg = (name, opts, cur, label) => `<div class="look-seg" role="radiogroup" aria-label="${label}">${opts.map(([v, l]) =>
  `<button type="button" role="radio" class="chip" data-look="${name}" data-v="${v}" aria-checked="${(cur || '') === v}">${l}</button>`).join('')}</div>`;

export function appearanceCard() {
  const l = getLook(), s = side();
  return `<section class="panel-card look-card"><h3>Aparência</h3>
    <p class="field-h rt-tech">Estilo</p>
    ${skinCards()}
    <p class="field-h rt-tech look-side">Tema</p>
    <div class="side-switch three look-side" role="radiogroup" aria-label="Tema">
      ${Object.keys(SIDE_NAME).map((k) => `<button type="button" role="radio" class="side-opt side-${k}" data-side-set="${k}" aria-pressed="${s === k}" aria-checked="${s === k}"><i class="side-eye" aria-hidden="true"></i><span><b>${SIDE_NAME[k]}</b><small>${SIDE_INFO[k]}</small></span></button>`).join('')}
    </div>
    <p class="field-h rt-tech">Cor de destaque</p>
    <div class="look-swatches" role="radiogroup" aria-label="Cor de destaque">${ACCENTS.map(([v, n]) =>
      `<button type="button" role="radio" class="swatch" data-look="accent" data-v="${v}" data-sw="${v || 'auto'}" aria-checked="${(l.accent || '') === v}" title="${n}"><i aria-hidden="true"></i><span>${n}</span></button>`).join('')}</div>
    <p class="field-h rt-tech">Tamanho do texto</p>
    ${seg('text', TEXT, l.text, 'Tamanho do texto')}
    <p class="field-h rt-tech">Listas de músicas</p>
    ${seg('density', DENSITY, l.density, 'Densidade das listas')}
    <p class="field-h rt-tech"><label for="lookLyrics">Tamanho das letras</label> <output class="dim" id="lookLyricsOut">${Math.round((+l.lyrics || 1) * 100)}%</output></p>
    <input type="range" id="lookLyrics" class="look-range" min="0.8" max="1.4" step="0.05" value="${+l.lyrics || 1}">
    <label class="check"><input type="checkbox" data-look-motion ${l.motion === 'reduce' ? 'checked' : ''}> <span>Reduzir animações</span></label>
    <div class="actions"><button type="button" class="btn-ghost rt-tech" data-look-reset>Voltar ao padrão</button></div>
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
      toast('Aparência padrão');
    }
  });
  const r = $('#lookLyrics', card);
  r.addEventListener('input', () => { setLook({ lyrics: +r.value === 1 ? '' : r.value }); $('#lookLyricsOut', card).textContent = `${Math.round(r.value * 100)}%`; });
  $('[data-look-motion]', card).addEventListener('change', (e) => setLook({ motion: e.target.checked ? 'reduce' : '' }));
  paintSide();
}

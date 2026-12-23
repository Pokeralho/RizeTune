// A-B loop controls: the loop button's menu, the typed-times dialog, and the A / B markers on every seek bar.
// The loop itself (timing, the seamless jump back to A, remembering) lives in player.js.
import { tr } from './i18n.js';
import { $, $$, esc, menu, modal, on, toast } from './core.js';
import { ab, abClear, abKeep, abMark, abRemember, abSet, abToggle, audio, current, durSec, onAudio, seekMs } from './player.js';
import { LOOP_MIN_S, clock, frac, parseClock } from './play-math.js';

const mine = () => !!current() && ab.id === current().id;
const range = () => (mine() && ab.a != null && ab.b != null ? `${clock(ab.a)} a ${clock(ab.b)}` : '');

// ---------------------------------------------------------------- the stretch on the seek bars
const MARKS = '<i class="ab-range" aria-hidden="true"></i>'
  + `<span class="ab-mark" data-ab="a" role="slider" tabindex="0" aria-label="${tr('Início do loop (A)')}"><b>A</b></span>`
  + `<span class="ab-mark" data-ab="b" role="slider" tabindex="0" aria-label="${tr('Fim do loop (B)')}"><b>B</b></span>`;
function paint() {
  const has = mine(), dur = durSec();
  const a = has ? ab.a : null, b = has ? ab.b : null, onNow = has && ab.on && a != null && b != null;
  for (const seek of $$('.seek[data-seek]')) {
    const track = $('.seek-track', seek);
    if (!track) continue;
    if (!track.querySelector('.ab-range')) track.insertAdjacentHTML('beforeend', MARKS);
    seek.classList.toggle('ab-has-a', a != null);
    seek.classList.toggle('ab-has-b', b != null);
    seek.classList.toggle('ab-on', onNow);
    track.style.setProperty('--ab-a', frac(a, dur));
    track.style.setProperty('--ab-b', frac(b, dur));
    for (const m of track.querySelectorAll('.ab-mark')) {
      const s = m.dataset.ab === 'a' ? a : b;
      if (s == null) continue;
      m.dataset.t = clock(s, true);
      m.setAttribute('aria-valuemin', '0'); m.setAttribute('aria-valuemax', String(Math.round(dur)));
      m.setAttribute('aria-valuenow', String(Math.round(s * 10) / 10)); m.setAttribute('aria-valuetext', clock(s, true));
    }
  }
  const label = onNow ? tr`Loop A-B ligado, ${range()}` : a != null || b != null ? tr('Loop A-B desligado') : tr('Loop A-B');
  for (const btn of $$('[data-act="ab"]')) {
    btn.classList.toggle('on', onNow);
    btn.classList.toggle('set', !onNow && (a != null || b != null));
    btn.setAttribute('aria-label', label);
    btn.title = `${label} (Shift+L)`;
  }
}
on('ab', paint);
on('track', paint);
onAudio('durationchange', paint);
onAudio('loadedmetadata', paint);
paint();

// dragging a marker moves that end of the stretch (it never reaches the seek handler under it)
const posAt = (track, e) => { const r = track.getBoundingClientRect(); return Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)) * durSec(); };
function commit(which, s) {
  s = Math.round(s * 10) / 10; // tenths: what the dialog and the tooltips show
  const other = which === 'a' ? ab.b : ab.a;
  if (other == null) { abMark(which, s); return; }
  if (!(which === 'a' ? abSet(s, ab.b, { on: ab.on }) : abSet(ab.a, s, { on: ab.on }))) paint();
}
document.addEventListener('pointerdown', (e) => {
  const m = e.target.closest?.('.ab-mark');
  if (!m || !durSec()) return;
  e.stopPropagation(); e.preventDefault();
  const track = m.closest('.seek-track'), seek = track.closest('.seek'), which = m.dataset.ab;
  m.setPointerCapture(e.pointerId);
  seek.classList.add('ab-drag'); m.classList.add('grab');
  let moved = false;
  const move = (ev) => { ev.stopPropagation(); moved = true; const s = posAt(track, ev); track.style.setProperty(`--ab-${which}`, frac(s, durSec())); m.dataset.t = clock(s, true); };
  const end = (ev, ok) => {
    ev.stopPropagation();
    m.removeEventListener('pointermove', move);
    seek.classList.remove('ab-drag'); m.classList.remove('grab');
    if (ok && moved) commit(which, posAt(track, ev)); else paint();
  };
  m.addEventListener('pointermove', move);
  m.addEventListener('pointerup', (ev) => end(ev, true), { once: true });
  m.addEventListener('pointercancel', (ev) => end(ev, false), { once: true });
}, true);
// keyboard on a marker: arrows move it 1 s (Shift: 0.1 s); the player's own arrow keys skip sliders
document.addEventListener('keydown', (e) => {
  const m = e.target.closest?.('.ab-mark');
  if (!m || (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight')) return;
  e.preventDefault();
  const which = m.dataset.ab, s = ab[which];
  if (s == null) return;
  commit(which, Math.max(0, Math.min(durSec(), s + (e.key === 'ArrowRight' ? 1 : -1) * (e.shiftKey ? 0.1 : 1))));
  m.focus();
});

// ---------------------------------------------------------------- the loop button
export function abMenu(anchor) {
  const t = current();
  if (!t) { toast(tr('Toque uma música para marcar um trecho')); return; }
  const has = !!range(), any = mine() && (ab.a != null || ab.b != null), now = clock(audio.currentTime);
  menu(anchor, [
    { label: tr('Marcar início (A)'), hint: now, action: () => abMark('a') },
    { label: tr('Marcar fim (B)'), hint: now, action: () => abMark('b') },
    '-',
    { label: has && ab.on ? tr('Desligar loop') : tr('Ligar loop'), hint: range(), disabled: !has, action: abToggle },
    { label: tr('Digitar os tempos'), action: abDialog },
    abRemember() ? { label: tr('Lembrar este trecho'), hint: has && ab.keep ? tr('Sim') : tr('Não'), disabled: !has, action: () => { abKeep(!ab.keep); toast(ab.keep ? tr('Este trecho volta sempre que a música tocar') : tr('Trecho esquecido nesta música')); } } : null,
    { label: tr('Apagar trecho'), disabled: !any, action: () => { abClear(); toast(tr('Trecho apagado')); } },
  ]);
}

function abDialog() {
  const t = current();
  if (!t) return;
  const dur = durSec(), val = (s) => (mine() && s != null ? clock(s, true) : '');
  const field = (k, label) => `<label class="field"><span class="rt-tech">${label}</span><span class="ab-in">
      <input type="text" id="ab${k}" inputmode="decimal" autocomplete="off" spellcheck="false" placeholder="${k === 'A' ? '1:20' : '1:40'}" value="${val(ab[k.toLowerCase()])}" aria-describedby="abErr">
      <button type="button" class="btn-ghost rt-tech" data-ab-now="${k}">${tr('Agora')}</button></span></label>`;
  modal(`<form class="ab-form" novalidate>
      <p class="modal-kicker rt-tech">${tr('Loop A-B')}</p><h2>${tr('Repetir um trecho')}</h2>
      <p class="dim ab-song">${tr`${esc(t.title)} · ${clock(dur)}. Use minutos e segundos, como 1:20.`}</p>
      <div class="ab-fields">${field('A', tr('Início (A)'))}${field('B', tr('Fim (B)'))}</div>
      <p class="ab-err" id="abErr" role="alert"></p>
      ${abRemember() ? `<label class="check"><input type="checkbox" id="abKeep" ${mine() && ab.keep ? 'checked' : ''}> <span>${tr('Lembrar este trecho nesta música')}</span></label>` : ''}
      <div class="actions"><button type="button" class="btn-ghost" data-close>${tr('Cancelar')}</button><button type="submit" class="btn-primary">${tr('Repetir trecho')}</button></div>
    </form>`, {
    onMount: (el, close) => {
      const form = $('form', el), err = $('#abErr', el);
      form.addEventListener('click', (e) => {
        const b = e.target.closest('[data-ab-now]');
        if (b) { const i = $(`#ab${b.dataset.abNow}`, el); i.value = clock(audio.currentTime, true); i.removeAttribute('aria-invalid'); err.textContent = ''; }
      });
      form.addEventListener('input', () => { err.textContent = ''; $$('[aria-invalid]', el).forEach((i) => i.removeAttribute('aria-invalid')); });
      form.addEventListener('submit', (e) => {
        e.preventDefault();
        const ia = $('#abA', el), ib = $('#abB', el), a = parseClock(ia.value), b = parseClock(ib.value);
        const bad = (input, msg) => { input.setAttribute('aria-invalid', 'true'); input.focus(); err.textContent = msg; };
        if (!Number.isFinite(a)) return bad(ia, tr('Escreva o início em minutos e segundos, por exemplo 1:20'));
        if (!Number.isFinite(b)) return bad(ib, tr('Escreva o fim em minutos e segundos, por exemplo 1:40'));
        if (dur && a >= dur) return bad(ia, tr`A música tem ${clock(dur)}: o início precisa vir antes disso`);
        if (dur && b > dur + 0.5) return bad(ib, tr`A música tem ${clock(dur)}: o fim precisa vir antes disso`);
        if (b <= a) return bad(ib, tr('O fim (B) precisa vir depois do início (A)'));
        if (b - a < LOOP_MIN_S) return bad(ib, tr('O trecho precisa ter pelo menos meio segundo'));
        const L = abSet(a, b);
        if (!L) return bad(ia, tr('Esse trecho não cabe nesta música'));
        const keep = $('#abKeep', el);
        if (keep) abKeep(keep.checked);
        if (audio.currentTime < L.a || audio.currentTime >= L.b) seekMs(L.a * 1000); // hear the stretch right away
        close();
        toast(tr`Repetindo ${clock(L.a)} a ${clock(L.b)} · Shift+L liga e desliga`);
      });
    },
  });
}

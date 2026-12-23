// Per-song grades. One scale (1..6) stored per track, shown in two vocabularies:
// Ghoul / Humano themes use the CCG threat ratings (C .. SSS); the CCG theme uses investigator ranks.
import { tr } from './i18n.js';
import { $$, S, api, emit, esc, menu, on, side, toast } from './core.js';
import { current } from './player.js';

S.grades = new Map();

const GHOUL = [null,
  { short: 'C', name: tr('Nota C'), hint: tr('Passável') },
  { short: 'B', name: tr('Nota B'), hint: tr('Boa') },
  { short: 'A', name: tr('Nota A'), hint: tr('Ótima') },
  { short: 'S', name: tr('Nota S'), hint: tr('Excelente') },
  { short: 'SS', name: tr('Nota SS'), hint: tr('Obra-prima') },
  { short: 'SSS', name: tr('Nota SSS'), hint: tr('Lendária') }];
const CCG = [null,
  { short: 'R3', name: 'Rank 3', hint: tr('Passável') },
  { short: 'R2', name: 'Rank 2', hint: tr('Boa') },
  { short: 'R1', name: 'Rank 1', hint: tr('Ótima') },
  { short: tr('1ª'), name: tr('Primeira Classe'), hint: tr('Excelente') },
  { short: tr('EA'), name: tr('Especial Associado'), hint: tr('Obra-prima') },
  { short: tr('ESP'), name: tr('Classe Especial'), hint: tr('Lendária') }];

export const MAX_GRADE = 6;
export const scale = () => (side() === 'ccg' ? CCG : GHOUL);
export const gradeOf = (id) => S.grades?.get(+id) ?? 0;
export const gradeInfo = (g) => scale()[g] ?? null;
/** Small badge (empty string when ungraded). */
export const gradeBadge = (g, extra = '') => (g ? `<span class="grade g${g}${extra}" title="${esc(gradeInfo(g).name)} · ${gradeInfo(g).hint}">${esc(gradeInfo(g).short)}</span>` : '');
/** The badge in a track row: a button that opens the picker; shows a faint "Nota" until graded. */
export const gradeCell = (t) => `<button type="button" class="grade-cell" data-grade-id="${t.id}" aria-label="${tr`Dar nota a ${esc(t.title)}`}">${gradeBadge(gradeOf(t.id)) || `<span class="grade-add rt-tech">${tr('Nota')}</span>`}</button>`;

export async function refreshGrades() {
  try { S.grades = new Map(Object.entries(await api('/api/grades')).map(([k, v]) => [+k, +v])); }
  catch { S.grades = S.grades ?? new Map(); }
  emit('grades');
}

export async function setGrade(t, g) {
  const before = gradeOf(t.id);
  if (g) S.grades.set(t.id, g); else S.grades.delete(t.id);
  emit('grades');
  try { await api(`/api/grades/${t.id}`, g ? { method: 'PUT', body: JSON.stringify({ grade: g }) } : { method: 'DELETE' }); }
  catch (e) { if (before) S.grades.set(t.id, before); else S.grades.delete(t.id); emit('grades'); toast(e.message, 'error'); return; }
  if (g) toast(`${t.title}: ${gradeInfo(g).name}`);
}

export function gradePicker(anchor, t) {
  const cur = gradeOf(t.id);
  menu(anchor, [
    ...[6, 5, 4, 3, 2, 1].map((g) => ({ label: gradeInfo(g).name, hint: cur === g ? tr('Atual') : gradeInfo(g).hint, icon: gradeBadge(g, ' in-menu'), action: () => setGrade(t, g) })),
    cur ? '-' : null,
    cur ? { label: tr('Tirar a nota'), action: () => setGrade(t, 0) } : null,
  ]);
}

/** Repaint every badge on screen (rows, Now Playing, dock) after a change or a theme switch. */
function paint() {
  $$('[data-grade-id]').forEach((b) => { b.innerHTML = gradeBadge(gradeOf(b.dataset.gradeId)) || `<span class="grade-add rt-tech">${tr('Nota')}</span>`; });
  const t = current();
  $$('[data-grade-cur]').forEach((b) => {
    const g = t ? gradeOf(t.id) : 0;
    b.innerHTML = gradeBadge(g) || `<span class="grade-add rt-tech">${tr('Nota')}</span>`;
    b.classList.toggle('on', !!g);
    b.disabled = !t;
    b.setAttribute('aria-label', g ? tr`Nota: ${gradeInfo(g).name}. Trocar` : tr('Dar nota'));
  });
}
on('grades', paint);
on('track', paint);
on('side', paint);

// Per-song grades. One scale (1..6) stored per track, shown in two vocabularies:
// Ghoul / Humano themes use the CCG threat ratings (C .. SSS); the CCG theme uses investigator ranks.
import { $$, S, api, emit, esc, menu, on, side, toast } from './core.js';
import { current } from './player.js';

S.grades = new Map();

const GHOUL = [null,
  { short: 'C', name: 'Nota C', hint: 'Passável' },
  { short: 'B', name: 'Nota B', hint: 'Boa' },
  { short: 'A', name: 'Nota A', hint: 'Ótima' },
  { short: 'S', name: 'Nota S', hint: 'Excelente' },
  { short: 'SS', name: 'Nota SS', hint: 'Obra-prima' },
  { short: 'SSS', name: 'Nota SSS', hint: 'Lendária' }];
const CCG = [null,
  { short: 'R3', name: 'Rank 3', hint: 'Passável' },
  { short: 'R2', name: 'Rank 2', hint: 'Boa' },
  { short: 'R1', name: 'Rank 1', hint: 'Ótima' },
  { short: '1ª', name: 'Primeira Classe', hint: 'Excelente' },
  { short: 'EA', name: 'Especial Associado', hint: 'Obra-prima' },
  { short: 'ESP', name: 'Classe Especial', hint: 'Lendária' }];

export const MAX_GRADE = 6;
export const scale = () => (side() === 'ccg' ? CCG : GHOUL);
export const gradeOf = (id) => S.grades?.get(+id) ?? 0;
export const gradeInfo = (g) => scale()[g] ?? null;
/** Small badge (empty string when ungraded). */
export const gradeBadge = (g, extra = '') => (g ? `<span class="grade g${g}${extra}" title="${esc(gradeInfo(g).name)} · ${gradeInfo(g).hint}">${esc(gradeInfo(g).short)}</span>` : '');
/** The badge in a track row: a button that opens the picker; shows a faint "Nota" until graded. */
export const gradeCell = (t) => `<button type="button" class="grade-cell" data-grade-id="${t.id}" aria-label="Dar nota a ${esc(t.title)}">${gradeBadge(gradeOf(t.id)) || '<span class="grade-add rt-tech">Nota</span>'}</button>`;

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
    ...[6, 5, 4, 3, 2, 1].map((g) => ({ label: gradeInfo(g).name, hint: cur === g ? 'ATUAL' : gradeInfo(g).hint.toUpperCase(), icon: gradeBadge(g, ' in-menu'), action: () => setGrade(t, g) })),
    cur ? '-' : null,
    cur ? { label: 'Tirar a nota', action: () => setGrade(t, 0) } : null,
  ]);
}

/** Repaint every badge on screen (rows, Now Playing, dock) after a change or a theme switch. */
function paint() {
  $$('[data-grade-id]').forEach((b) => { b.innerHTML = gradeBadge(gradeOf(b.dataset.gradeId)) || '<span class="grade-add rt-tech">Nota</span>'; });
  const t = current();
  $$('[data-grade-cur]').forEach((b) => {
    const g = t ? gradeOf(t.id) : 0;
    b.innerHTML = gradeBadge(g) || '<span class="grade-add rt-tech">Nota</span>';
    b.classList.toggle('on', !!g);
    b.disabled = !t;
    b.setAttribute('aria-label', g ? `Nota: ${gradeInfo(g).name}. Trocar` : 'Dar nota');
  });
}
on('grades', paint);
on('track', paint);
on('side', paint);

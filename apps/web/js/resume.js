// RizeTune Local: the queue goes on from where it stopped. The songs are kept by local/api.js (`/api/local/queue`), the
// place in the song in localStorage, which can still be written while the app closes. Nothing plays by itself.
import { LOCAL, api, on } from './core.js';
import { P, current, isPlaying, positionMs, restoreQueue } from './player.js';
import { stretch } from './play-math.js';

const AT = 'rt_last_at';
let timer = 0, was = '';
function saveQueue() {
  const t = current(); if (!t || P.jam || (t.id < 0 && !t.online)) return; // files opened just to listen can't be found again
  const s = stretch(P.order, P.pos), rows = s.ids.map((i) => P.list[i]).filter((x) => x && (x.id > 0 || x.online)), ids = rows.map((x) => x.id);
  const pos = Math.max(0, rows.indexOf(t)), sig = `${pos}|${ids.join()}`;
  if (sig === was) return;
  was = sig;
  api('/api/local/queue', { method: 'PUT', body: JSON.stringify({ ids, pos, source: P.source }) }).catch(() => { was = ''; });
}
function savePlace() {
  const t = current(); if (!t) return;
  try { localStorage.setItem(AT, JSON.stringify([t.id, positionMs()])); } catch { /* private mode */ }
}
export async function resumeLast() {
  if (!LOCAL) return;
  try {
    const q = await api('/api/local/queue');
    if (q.tracks.length) {
      let at = []; try { at = JSON.parse(localStorage.getItem(AT)) ?? []; } catch { /* from the start */ }
      const t = q.tracks[q.pos], ms = at[0] === t.id ? +at[1] || 0 : 0;
      restoreQueue(q.tracks, { pos: q.pos, ms: t.durationMs && ms > t.durationMs - 5000 ? 0 : ms, source: q.source });
    }
  } catch (e) { console.warn('fila anterior', e); }
  on('queue', () => { clearTimeout(timer); timer = setTimeout(saveQueue, 800); });
  on('state', savePlace); on('seek', savePlace);
  setInterval(() => { if (isPlaying()) savePlace(); }, 5000);
  addEventListener('pagehide', savePlace);
}

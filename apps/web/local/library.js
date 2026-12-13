// Local edition storage + music library. Everything lives in this browser (IndexedDB); nothing is uploaded.
// Two ways to bring music in:
//  • "pasta" (Chrome/Edge/Opera, desktop): the app keeps a read-only link to a folder and reads files in place;
//  • "importar" (Safari, Firefox, iPhone): the files are copied into the browser's own storage.
import { readTags } from './tags.js';

// ---------------------------------------------------------------- tiny IndexedDB wrapper
const DB_NAME = 'rizetune-local';
let dbp;
function db() {
  return dbp ??= new Promise((res, rej) => {
    const r = indexedDB.open(DB_NAME, 1);
    r.onupgradeneeded = () => {
      const d = r.result;
      d.createObjectStore('kv');
      d.createObjectStore('tracks', { keyPath: 'id' });
      d.createObjectStore('covers');
      d.createObjectStore('files');
    };
    r.onsuccess = () => res(r.result); r.onerror = () => rej(r.error);
  });
}
const done = (t) => new Promise((res, rej) => { t.oncomplete = () => res(); t.onerror = t.onabort = () => rej(t.error); });
const req = (r) => new Promise((res, rej) => { r.onsuccess = () => res(r.result); r.onerror = () => rej(r.error); });
export async function get(store, key) { return req((await db()).transaction(store).objectStore(store).get(key)); }
export async function put(store, key, val) { const t = (await db()).transaction(store, 'readwrite'); key === undefined ? t.objectStore(store).put(val) : t.objectStore(store).put(val, key); return done(t); }
export async function del(store, key) { const t = (await db()).transaction(store, 'readwrite'); t.objectStore(store).delete(key); return done(t); }
export async function all(store) { return req((await db()).transaction(store).objectStore(store).getAll()); }
async function allEntries(store) {
  const s = (await db()).transaction(store).objectStore(store);
  const [k, v] = await Promise.all([req(s.getAllKeys()), req(s.getAll())]);
  return k.map((key, i) => [key, v[i]]);
}
export const kv = { get: (k, d) => get('kv', k).then((v) => v ?? d), set: (k, v) => put('kv', k, v) };

// ---------------------------------------------------------------- helpers
export const norm = (s) => String(s ?? '').normalize('NFD').replace(/\p{M}+/gu, '').toLowerCase().trim();
export function hashId(s) { let h = 0x811c9dc5; for (let i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 0x01000193); } return (h >>> 1) || 1; }
// AIFF, WavPack, Monkey's Audio and DSD (and ALAC inside .m4a): the PC app decodes them natively (decode.rs);
// a browser plays only what it can (AIFF is converted here, see playUrl)
const AUDIO = /\.(mp3|flac|m4a|mp4|aac|ogg|oga|opus|wav|webm|aiff?|aifc|wv|ape|dsf|dff)$/i;
const IMAGE = /^(cover|folder|front|album|capa)\.(jpe?g|png|webp)$/i;
const SKIP = /(^|\/)(whatsapp|telegram|recordings?|gravações|notifications?|ringtones?|alarms?)(\/|$)/i;
// PC app (Tauri): folders are picked and read natively (Linux/WebKitGTK has no showDirectoryPicker), songs play
// straight from disk through the app's local proxy; Music/RizeTune holds the songs downloaded from the internet
const DESKTOP = !!window.__TAURI__?.core?.invoke && (location.hostname === 'tauri.localhost' || location.protocol === 'tauri:');
export const supportsFolders = () => DESKTOP || 'showDirectoryPicker' in window;
const invoke = (c, a) => window.__TAURI__.core.invoke(c, a);
const MIME = { mp3: 'audio/mpeg', flac: 'audio/flac', m4a: 'audio/mp4', mp4: 'audio/mp4', aac: 'audio/mp4', ogg: 'audio/ogg', oga: 'audio/ogg', opus: 'audio/ogg', wav: 'audio/wav', webm: 'audio/webm', aif: 'audio/aiff', aiff: 'audio/aiff', aifc: 'audio/aiff', jpg: 'image/jpeg', jpeg: 'image/jpeg', png: 'image/png', webp: 'image/webp' };
const mimeOf = (n) => MIME[n.split('.').pop().toLowerCase()] || '';
/** A File-like view of a file on disk: only the slices the tag reader asks for cross the bridge, never the whole song. */
const diskFile = (abs, name, size, mtime) => ({
  name, size, lastModified: mtime, type: mimeOf(name),
  slice: (a = 0, b = size) => ({ arrayBuffer: async () => { const r = await invoke('read_range', { path: abs, start: Math.max(0, a), end: Math.max(0, Math.min(b, size)) }); return r instanceof ArrayBuffer ? r : new Uint8Array(r).buffer; } }),
});
/** A real File (small things like cover images, or a whole song when it must be decoded). */
const readAbs = async (abs, name, mtime) => {
  const blob = await (await fetch(await invoke('file_url', { path: abs }))).blob();
  return new File([blob], name, { lastModified: mtime, type: mimeOf(name) || blob.type });
};
const IMG = /\.(jpe?g|png|webp)$/i;
const diskEntry = (f) => ({ path: f.path, abs: f.abs, size: f.size, mtime: f.mtime, file: () => (IMG.test(f.path) ? readAbs(f.abs, f.path.split('/').pop(), f.mtime) : Promise.resolve(diskFile(f.abs, f.path.split('/').pop(), f.size, f.mtime))) });

// ---------------------------------------------------------------- state
export const lib = { tracks: [], byId: new Map(), covers: new Map(), sources: [], needsPermission: [], scanning: null };
const listeners = new Set();
export const onChange = (fn) => { listeners.add(fn); return () => listeners.delete(fn); };
const changed = () => listeners.forEach((fn) => { try { fn(); } catch (e) { console.error(e); } });

export async function load() {
  let [tracks, covers, sources] = await Promise.all([all('tracks'), allEntries('covers'), kv.get('sources', [])]);
  if (DESKTOP && !sources.some((s) => s.kind === 'downloads')) { sources = [...sources, { id: 'dl', kind: 'downloads', name: 'Baixadas' }]; await kv.set('sources', sources); }
  for (const u of lib.covers.values()) URL.revokeObjectURL(u);
  lib.covers = new Map(covers.map(([h, blob]) => [h, URL.createObjectURL(blob)]));
  setTracks(tracks);
  lib.sources = sources;
  lib.needsPermission = [];
  for (const s of sources) if (s.kind === 'folder' && (await s.handle.queryPermission?.({ mode: 'read' })) !== 'granted') lib.needsPermission.push(s.id);
}
function setTracks(tracks) {
  lib.tracks = tracks.sort((a, b) => norm(a.artistName).localeCompare(norm(b.artistName)) || norm(a.albumTitle).localeCompare(norm(b.albumTitle)) || (a.discNo ?? 0) - (b.discNo ?? 0) || (a.trackNo ?? 999) - (b.trackNo ?? 999) || norm(a.title).localeCompare(norm(b.title)));
  lib.byId = new Map(tracks.map((t) => [t.id, t]));
}

// ---------------------------------------------------------------- sources
export async function addFolder() {
  if (DESKTOP) {
    const r = await invoke('pick_folder');
    if (!r) return { added: 0, total: lib.tracks.length };
    const sources = await kv.get('sources', []);
    if (!sources.some((s) => s.kind === 'path' && s.dir === r.path)) sources.push({ id: 'p' + Date.now().toString(36), kind: 'path', name: r.name, dir: r.path });
    await kv.set('sources', sources);
    lib.sources = sources;
    return scan();
  }
  const handle = await window.showDirectoryPicker({ id: 'rizetune-music', mode: 'read', startIn: 'music' });
  const sources = await kv.get('sources', []);
  for (const s of sources) if (s.kind === 'folder' && (await s.handle.isSameEntry?.(handle))) return scan();
  sources.push({ id: 'f' + Date.now().toString(36), kind: 'folder', name: handle.name, handle });
  await kv.set('sources', sources);
  lib.sources = sources;
  return scan();
}
/** Safari / Firefox / iPhone: copy the chosen files into this browser's storage. */
export async function importFiles(files) {
  const list = [...files].filter((f) => AUDIO.test(f.name) || /^audio\//.test(f.type));
  const sources = await kv.get('sources', []);
  if (!sources.some((s) => s.id === 'import')) { sources.push({ id: 'import', kind: 'import', name: 'Músicas importadas' }); await kv.set('sources', sources); lib.sources = sources; }
  try { await navigator.storage?.persist?.(); } catch { /* best effort */ }
  const imgs = [...files].filter((f) => IMAGE.test(f.name));
  let n = 0;
  for (const f of list) {
    const path = `import/${f.webkitRelativePath || f.name}`;
    await put('files', path, f);
    n++;
    emitProgress({ phase: 'Copiando', done: n, total: list.length });
  }
  for (const f of imgs) await put('files', `import/${f.webkitRelativePath || f.name}`, f);
  return scan();
}
export async function reconnect(id) {
  const s = lib.sources.find((x) => x.id === id);
  if (!s) return false;
  const ok = (await s.handle.requestPermission({ mode: 'read' })) === 'granted';
  if (ok) lib.needsPermission = lib.needsPermission.filter((x) => x !== id);
  changed();
  return ok;
}
export async function removeSource(id) {
  const gone = (await kv.get('sources', [])).find((s) => s.id === id);
  if (DESKTOP && gone?.kind === 'path') await invoke('folder_forget', { path: gone.dir }).catch(() => {});
  const sources = (await kv.get('sources', [])).filter((s) => s.id !== id);
  await kv.set('sources', sources);
  const d = await db(), t = d.transaction(['tracks', 'files'], 'readwrite');
  for (const tr of lib.tracks) if (tr.src === id) t.objectStore('tracks').delete(tr.id);
  if (id === 'import') t.objectStore('files').clear();
  await done(t);
  await load(); changed();
}

// ---------------------------------------------------------------- scanning
let progressCb = null;
export const onProgress = (fn) => { progressCb = fn; };
const emitProgress = (p) => { lib.scanning = p; progressCb?.(p); };

async function* walkFolder(dir, prefix = '') {
  for await (const [name, h] of dir.entries()) {
    if (name.startsWith('.')) continue;
    if (h.kind === 'directory') { if (!SKIP.test(prefix + name)) yield* walkFolder(h, `${prefix}${name}/`); }
    else yield { path: prefix + name, file: () => h.getFile() };
  }
}
async function listSource(s) {
  const out = [];
  if (s.kind === 'folder') {
    if ((await s.handle.queryPermission({ mode: 'read' })) !== 'granted') return null;
    for await (const e of walkFolder(s.handle)) out.push(e);
  } else if (s.kind === 'downloads') {
    if (!DESKTOP) return null;
    const r = await invoke('dl_list').catch(() => null);
    if (!r) return null;
    for (const f of r.files) out.push(diskEntry({ path: f.name, abs: f.path, size: f.size, mtime: f.mtime }));
  } else if (s.kind === 'path') {
    if (!DESKTOP) return null;
    const r = await invoke('folder_list', { path: s.dir }).catch((e) => { console.warn('folder', s.dir, e); return null; });
    if (!r) return null;
    for (const f of r.files) out.push(diskEntry(f));
  } else {
    for (const [path, blob] of await allEntries('files')) if (path.startsWith('import/')) out.push({ path: path.slice(7), file: async () => blob });
  }
  return out;
}

async function sha1(bytes) { const d = new Uint8Array(await crypto.subtle.digest('SHA-1', bytes)); return [...d].map((x) => x.toString(16).padStart(2, '0')).join(''); }

export async function scan() {
  if (lib.scanning?.running) return lib.scanning.running;
  const run = (async () => {
    const sources = await kv.get('sources', []);
    const old = new Map((await all('tracks')).map((t) => [t.id, t]));
    const keep = new Set(); const fresh = [];
    const coverHashes = new Set((await allEntries('covers')).map(([h]) => h));
    const dlMeta = await kv.get('dlMeta', {});
    for (const s of sources) {
      const entries = await listSource(s);
      if (!entries) { for (const t of old.values()) if (t.src === s.id) keep.add(t.id); continue; } // no permission now: keep what we knew
      const audio = entries.filter((e) => AUDIO.test(e.path) && !SKIP.test(e.path));
      const dirImages = new Map();
      for (const e of entries) if (IMAGE.test(e.path.split('/').pop())) dirImages.set(e.path.slice(0, e.path.lastIndexOf('/') + 1), e);
      let i = 0;
      const work = async (e) => {
        const id = hashId(`${s.id}:${e.path}`);
        const prev = old.get(id);
        if (e.size != null && prev && prev.size === e.size && prev.mtime === e.mtime) { keep.add(id); return; } // unchanged: don't even read it
        const f = await e.file().catch(() => null);
        if (!f) return;
        if (prev && prev.size === f.size && prev.mtime === f.lastModified) { keep.add(id); return; }
        const tg = await readTags(f);
        const dir = e.path.slice(0, e.path.lastIndexOf('/') + 1), folder = dir.split('/').filter(Boolean).pop();
        let base = e.path.split('/').pop().replace(/\.[^.]+$/, '').replace(/^\d{1,3}[\s.\-_]+/, '');
        const ov = s.kind === 'downloads' ? dlMeta[e.path] : null; // clean catalog tags kept at download time
        if (ov) { tg.title = ov.title; tg.artist = ov.artist; tg.albumArtist = ov.artist; tg.album = ov.album || 'Baixadas'; tg.durationMs ??= ov.durationMs; }
        let artist = tg.artist, title = tg.title;
        if (!title) { const m = /^(.+?)\s+-\s+(.+)$/.exec(base); if (m && !artist) { artist = m[1]; title = m[2]; } else title = base; }
        let coverHash = null;
        let pic = tg.picture?.data?.length ? new Blob([tg.picture.data], { type: tg.picture.mime }) : null;
        if (!pic && ov?.cover) pic = ov.cover;
        if (!pic && dirImages.has(dir)) pic = await dirImages.get(dir).file().catch(() => null);
        if (pic) {
          coverHash = await sha1(await pic.slice(0, 256 * 1024).arrayBuffer()) + pic.size.toString(16);
          if (!coverHashes.has(coverHash)) { await put('covers', coverHash, pic); coverHashes.add(coverHash); }
        }
        if (tg.lyrics) await kv.set(`emb:${id}`, tg.lyrics);
        fresh.push({
          id, src: s.id, path: e.path, abs: e.abs ?? null, size: f.size, mtime: f.lastModified, addedAt: prev?.addedAt ?? Date.now(),
          title, artistName: artist || 'Artista desconhecido', albumArtistName: tg.albumArtist || artist || 'Artista desconhecido',
          albumTitle: tg.album || (folder && folder !== s.name ? folder : 'Sem álbum'), year: tg.year ?? null,
          trackNo: tg.trackNo ?? null, discNo: tg.discNo ?? null, genre: tg.genre ?? null, durationMs: tg.durationMs ?? null,
          codec: tg.codec ?? (e.path.split('.').pop() || '').toUpperCase(), lossless: !!tg.lossless, sampleRate: tg.sampleRate ?? null,
          bitDepth: tg.bitDepth ?? null, bitrate: tg.bitrate ?? null, channels: tg.channels ?? null,
          rgTrackDb: tg.rgTrackDb ?? null, rgAlbumDb: tg.rgAlbumDb ?? null, coverHash,
        });
      };
      const queue = [...audio];
      const workers = Array.from({ length: 6 }, async () => { while (queue.length) { const e = queue.shift(); await work(e).catch((err) => console.warn(e.path, err)); i++; if (i % 10 === 0 || i === audio.length) emitProgress({ running: lib.scanning?.running, phase: 'Lendo', done: i, total: audio.length, source: s.name }); } });
      await Promise.all(workers);
    }
    const d = await db(), t = d.transaction('tracks', 'readwrite'), st = t.objectStore('tracks');
    for (const id of old.keys()) if (!keep.has(id) && !fresh.some((x) => x.id === id)) st.delete(id);
    for (const x of fresh) st.put(x);
    await done(t);
    await load();
    return { added: fresh.length, total: lib.tracks.length };
  })();
  emitProgress({ running: run, phase: 'Procurando músicas', done: 0, total: 0 });
  try { return await run; } finally { lib.scanning = null; progressCb?.(null); changed(); }
}

// ---------------------------------------------------------------- playback
const urls = [];
export async function fileOf(t) {
  const s = lib.sources.find((x) => x.id === t.src);
  if (!s) throw new Error('fonte removida');
  if (s.kind === 'downloads' || s.kind === 'path') { if (!t.abs) throw new Error('arquivo não encontrado'); return readAbs(t.abs, t.path.split('/').pop(), t.mtime); }
  if (s.kind === 'import') { const b = await get('files', `import/${t.path}`); if (!b) throw new Error('arquivo não encontrado'); return b; }
  let perm = await s.handle.queryPermission({ mode: 'read' });
  if (perm !== 'granted') perm = await s.handle.requestPermission({ mode: 'read' }).catch(() => 'denied');
  if (perm !== 'granted') throw new Error(`Permita o acesso à pasta “${s.name}” (Ajustes → Suas músicas)`);
  lib.needsPermission = lib.needsPermission.filter((x) => x !== s.id);
  let h = s.handle; const parts = t.path.split('/');
  for (const p of parts.slice(0, -1)) h = await h.getDirectoryHandle(p);
  return (await h.getFileHandle(parts.at(-1))).getFile();
}
// ---------------------------------------------------------------- formats a browser can't play
const PC_ONLY = /\.(wv|ape|dsf|dff)$/i, AIFF = /\.(aiff?|aifc)$/i;
const canPlay = (type) => { try { return !!document.createElement('audio').canPlayType(type); } catch { return false; } };
/** null when this browser plays the track, else why not (WavPack / APE / DSD always; ALAC except in Safari). */
export function unplayableHere(t) {
  if (DESKTOP && t.abs) return null;
  if (PC_ONLY.test(t.path) || (t.codec === 'ALAC' && !canPlay('audio/mp4; codecs="alac"'))) return 'Formato tocável só no app para PC';
  return null;
}
/** AIFF → WAV: same PCM, byte order swapped (Chrome / Firefox / Edge don't read AIFF; Safari does). */
export async function aiffToWav(file) {
  const b = new Uint8Array(await file.arrayBuffer()), dv = new DataView(b.buffer, b.byteOffset, b.byteLength);
  const id = (o) => String.fromCharCode(b[o], b[o + 1], b[o + 2], b[o + 3]);
  if (id(0) !== 'FORM' || !/^AIF[FC]$/.test(id(8))) throw new Error('AIFF inválido');
  let o = 12, ch = 0, bits = 0, rate = 0, comp = 'NONE', data = null;
  while (o + 8 <= b.length) {
    const cid = id(o), len = dv.getUint32(o + 4);
    if (cid === 'COMM') {
      ch = dv.getUint16(o + 8); bits = dv.getUint16(o + 14);
      const e = dv.getUint16(o + 16) & 0x7fff, m = dv.getUint32(o + 18) * 2 ** 32 + dv.getUint32(o + 22);
      rate = Math.round(m * 2 ** (e - 16383 - 63));
      if (id(8) === 'AIFC' && len >= 22) comp = id(o + 26);
    } else if (cid === 'SSND') { const off = dv.getUint32(o + 8); data = b.subarray(o + 16 + off, Math.min(b.length, o + 8 + len)); }
    o += 8 + len + (len & 1);
  }
  const float = /^fl(32|64)$/i.test(comp), little = comp === 'sowt';
  if (!data || !ch || !rate || !(float || little || /^(NONE|none|twos|in24|in32|raw )$/.test(comp))) throw new Error('AIFF comprimido não suportado');
  const bps = Math.ceil(bits / 8), outBps = float ? 4 : bps === 1 ? 1 : bps;
  const frames = Math.floor(data.length / (bps * ch)), len = frames * ch * outBps;
  const out = new Uint8Array(44 + len), w = new DataView(out.buffer);
  const tag = (at, s) => { for (let i = 0; i < 4; i++) out[at + i] = s.charCodeAt(i); };
  tag(0, 'RIFF'); w.setUint32(4, 36 + len, true); tag(8, 'WAVE'); tag(12, 'fmt '); w.setUint32(16, 16, true);
  w.setUint16(20, float ? 3 : 1, true); w.setUint16(22, ch, true); w.setUint32(24, rate, true);
  w.setUint32(28, rate * ch * outBps, true); w.setUint16(32, ch * outBps, true); w.setUint16(34, outBps * 8, true);
  tag(36, 'data'); w.setUint32(40, len, true);
  const n = frames * ch;
  for (let i = 0, src = 0, dst = 44; i < n; i++, src += bps, dst += outBps) {
    if (i % 2_000_000 === 0 && i) await new Promise((r) => setTimeout(r)); // keep the page responsive on big files
    if (float) w.setFloat32(dst, bps === 8 ? dv.getFloat64(data.byteOffset - b.byteOffset + src) : dv.getFloat32(data.byteOffset - b.byteOffset + src), true);
    else if (bps === 1) out[dst] = (data[src] + 128) & 0xff; // AIFF 8-bit is signed, WAV 8-bit unsigned
    else if (little) out.set(data.subarray(src, src + bps), dst);
    else for (let k = 0; k < bps; k++) out[dst + k] = data[src + bps - 1 - k];
  }
  return new Blob([out], { type: 'audio/wav' });
}

export async function playUrl(t) {
  // PC app: play straight from disk (seekable, starts at once, no copy of the song in memory)
  const s = lib.sources.find((x) => x.id === t.src);
  if (DESKTOP && t.abs && (s?.kind === 'path' || s?.kind === 'downloads')) return invoke('file_url', { path: t.abs });
  const why = unplayableHere(t);
  if (why) throw new Error(why);
  let f = await fileOf(t);
  if (AIFF.test(t.path) && !canPlay('audio/aiff') && !canPlay('audio/x-aiff')) f = await aiffToWav(f);
  const u = URL.createObjectURL(f);
  urls.push(u); while (urls.length > 4) URL.revokeObjectURL(urls.shift());
  return u;
}

// ---------------------------------------------------------------- backup
export async function exportBackup() {
  const keys = ['likes', 'grades', 'playlists', 'plays', 'profile'];
  const out = { app: 'rizetune-local', v: 1, at: new Date().toISOString() };
  for (const k of keys) out[k] = await kv.get(k, null);
  // tracks are matched back by artist + title, since ids depend on where the files are
  out.index = Object.fromEntries(lib.tracks.map((t) => [t.id, `${norm(t.artistName)}|${norm(t.title)}`]));
  return new Blob([JSON.stringify(out)], { type: 'application/json' });
}
export async function importBackup(text) {
  const b = JSON.parse(text);
  if (b.app !== 'rizetune-local') throw new Error('arquivo de backup inválido');
  const here = new Map(lib.tracks.map((t) => [`${norm(t.artistName)}|${norm(t.title)}`, t.id]));
  const map = (id) => (b.index?.[id] ? here.get(b.index[id]) : lib.byId.has(id) ? id : undefined);
  if (b.likes) await kv.set('likes', b.likes.map((l) => ({ ...l, id: map(l.id) })).filter((l) => l.id));
  if (b.grades) await kv.set('grades', Object.fromEntries(Object.entries(b.grades).map(([id, v]) => [map(+id) ?? (v.o ? +id : undefined), v]).filter(([id]) => id)));
  if (b.playlists) await kv.set('playlists', b.playlists.map((p) => ({ ...p, entries: p.entries.map((e) => ({ ...e, t: map(e.t) })).filter((e) => e.t) })));
  if (b.plays) await kv.set('plays', b.plays.map((p) => ({ ...p, t: map(p.t) })).filter((p) => p.t));
  if (b.profile) await kv.set('profile', b.profile);
}

// Realtime: WebSocket (ticket auth, reconnect), Connect (devices/remote/handoff), Jam (clock-synced shared session).
import { LOCAL, S, api, emit, on, toast } from './core.js';
import { isTrackId } from './play-math.js';
import { P, audio, onAudio, current, isPlaying, loadExternal, next, pause, play, playContext, positionMs, prev, seekMs, setVolume, toggle } from './player.js';

export const L = {
  ws: null, connected: false, devices: [], self: null,
  offset: 0, rtt: 0,           // server clock = Date.now() + offset
  jam: null, drift: 0,
};
const trackCache = new Map();
export async function getTrack(id) {
  if (!isTrackId(id)) throw new Error('faixa inválida'); // ids come from other devices / Jam members
  if (!trackCache.has(id)) trackCache.set(id, api(`/api/tracks/${id}`).catch((e) => { trackCache.delete(id); throw e; }));
  return trackCache.get(id);
}

const deviceName = () => {
  const ua = navigator.userAgent;
  if (window.__TAURI__ || window.__TAURI_INTERNALS__) return 'RizeTune PC';
  const b = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : 'Navegador';
  const os = /Android/.test(ua) ? 'Android' : /iPhone|iPad/.test(ua) ? 'iOS' : /Windows/.test(ua) ? 'Windows' : /Mac/.test(ua) ? 'macOS' : 'Linux';
  return `${b} • ${os}`;
};
const kind = () => (window.__TAURI__ || window.__TAURI_INTERNALS__ ? 'desktop' : 'web');

let backoff = 1000, stopped = false;
export async function connect() {
  if (LOCAL) return;
  stopped = false;
  if (L.ws && L.ws.readyState <= 1) return;
  let ticket;
  try { ({ ticket } = await api('/api/ws-ticket')); } catch { return retry(); }
  const ws = new WebSocket(`${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws?ticket=${ticket}`);
  L.ws = ws;
  ws.onopen = () => {
    backoff = 1000; L.connected = true;
    send({ type: 'hello', deviceId: S.deviceId, name: deviceName(), kind: kind(), jam: sessionStorage.getItem('rm_jam') || undefined });
    syncClock();
    emit('live');
  };
  ws.onmessage = (e) => { try { handle(JSON.parse(e.data)); } catch (err) { console.error(err); } };
  ws.onclose = () => { L.connected = false; L.ws = null; emit('live'); if (!stopped) retry(); };
}
function retry() { setTimeout(connect, backoff); backoff = Math.min(backoff * 2, 30_000); }
export function disconnect() { stopped = true; L.ws?.close(); }
export function send(m) { if (L.ws?.readyState === 1) L.ws.send(JSON.stringify(m)); }

// NTP-style: 3 pings, keep the lowest-RTT sample
let pings = [];
function syncClock() { pings = []; for (let i = 0; i < 3; i++) setTimeout(() => send({ type: 'ping', t0: Date.now() }), i * 150); }
setInterval(() => { if (L.connected) syncClock(); }, 60_000);
export const serverNow = () => Date.now() + L.offset;

function handle(m) {
  switch (m.type) {
    case 'pong': {
      const t3 = Date.now(), rtt = t3 - m.t0;
      pings.push({ rtt, offset: m.server - (m.t0 + t3) / 2 });
      const best = pings.sort((a, b) => a.rtt - b.rtt)[0];
      L.offset = best.offset; L.rtt = best.rtt;
      break;
    }
    case 'devices': L.devices = m.devices; L.self = m.self; emit('devices'); break;
    case 'device.state': { const d = L.devices.find((x) => x.deviceId === m.deviceId); if (d) { d.state = m.state; emit('devices'); } break; }
    case 'connect.command': runCommand(m.cmd, m.from); break;
    case 'connect.error': toast(m.error, 'error'); break;
    case 'jam.state': onJamState(m.jam); break;
    case 'jam.left': leaveJamLocal(); break;
    case 'jam.error': toast(m.error, 'error'); sessionStorage.removeItem('rm_jam'); if (L.jam) leaveJamLocal(); break;
    case 'ingest.progress': case 'track.ready': case 'ingest.error': emit('ingest', m); break;
    case 'library.updated': emit('library-updated'); break;
    case 'playlist.updated': emit('playlist-updated', m); break;
    case 'import.progress': emit('import-progress', m); break;
    case 'chat.message': case 'chat.updated': case 'chat.typing': case 'chat.read': emit('chat', m); break;
  }
}

// ---------------------------------------------------------------- Connect
let stateT;
function reportState() {
  clearTimeout(stateT);
  stateT = setTimeout(() => {
    const t = current();
    send({ type: 'connect.state', state: t ? { trackId: t.id, title: t.title, artist: t.artist.name, coverHash: t.album.coverHash, playing: isPlaying(), positionMs: positionMs(), durationMs: t.durationMs } : null });
  }, 150);
}
on('state', reportState); on('track', reportState); on('seek', reportState);
setInterval(() => { if (L.connected && isPlaying()) reportState(); }, 10_000);

async function runCommand(cmd, from) {
  switch (cmd.action) {
    case 'toggle': toggle(); break;
    case 'play': play(); break;
    case 'pause': pause(); break;
    case 'next': next(); break;
    case 'prev': prev(); break;
    case 'seek': seekMs(cmd.positionMs); break;
    case 'volume': setVolume(cmd.volume); break;
    case 'load': {
      const tracks = await Promise.all(cmd.trackIds.map(getTrack));
      await loadExternal(tracks[cmd.index ?? 0], { list: tracks, index: cmd.index ?? 0, positionMs: cmd.positionMs ?? 0, play: cmd.play !== false, source: `CONNECT • ${from.name}`.toUpperCase() });
      toast(`Tocando aqui — transferido de ${from.name}`);
      break;
    }
  }
}
export function remote(deviceId, cmd) { send({ type: 'connect.command', target: deviceId, cmd }); }

/** Handoff: send the current queue + position to another device and pause here. */
export function transferTo(deviceId) {
  const t = current();
  if (!t) return toast('Nada tocando para transferir');
  const ids = P.order.slice(P.pos, P.pos + 200).map((i) => P.list[i].id);
  remote(deviceId, { action: 'load', trackIds: ids, index: 0, positionMs: positionMs() + 250, play: true });
  pause();
  toast('Transferido');
}

// ---------------------------------------------------------------- Jam
export function createJam() { send({ type: 'jam.create', trackId: current()?.id, positionMs: positionMs() }); }
export function joinJam(code) { send({ type: 'jam.join', code: String(code).trim() }); }
export function leaveJam() { send({ type: 'jam.leave' }); }

let applying = 0;
async function onJamState(j) {
  const first = !L.jam;
  L.jam = j;
  sessionStorage.setItem('rm_jam', j.code);
  P.jam = { code: j.code, send: (type, data = {}) => send({ type, ...data }) };
  if (first) toast(`ON AIR • Jam ${j.code}`);
  emit('jam', j);
  const seq = ++applying;
  if (!j.trackId) return;
  if (current()?.id !== j.trackId) {
    const t = await getTrack(j.trackId);
    if (seq !== applying) return;
    await loadExternal(t, { positionMs: expectedPos(j), play: j.playing, source: `JAM • ${j.code}` });
  }
  correctDrift(true);
}
const expectedPos = (j) => (j.playing ? j.positionMs + (serverNow() - j.anchor) : j.positionMs);

/** Drift correction: <40 ms ignore · 40–180 ms nudge playbackRate ±2% · >180 ms seek. */
function correctDrift(hard = false) {
  const j = L.jam;
  if (!j || !j.trackId || current()?.id !== j.trackId || audio.readyState < 2) return;
  const exp = expectedPos(j);
  if (exp < 0) { if (!audio.paused) audio.pause(); setTimeout(() => correctDrift(true), -exp); return; }
  if (!j.playing) {
    if (!audio.paused) audio.pause();
    if (Math.abs(positionMs() - exp) > 250) audio.currentTime = exp / 1000;
    L.drift = 0; emit('drift'); return;
  }
  if (audio.paused) { audio.currentTime = exp / 1000; audio.play().catch(() => {}); }
  const diff = positionMs() - exp;
  L.drift = Math.round(diff);
  const base = 1;
  if (hard || Math.abs(diff) > 180) { audio.currentTime = exp / 1000; audio.playbackRate = base; }
  else if (Math.abs(diff) > 40) audio.playbackRate = diff > 0 ? base * 0.98 : base * 1.02;
  else audio.playbackRate = base;
  emit('drift');
}
setInterval(() => correctDrift(false), 500);
onAudio('canplay', () => correctDrift(true));

function leaveJamLocal() {
  L.jam = null; P.jam = null; sessionStorage.removeItem('rm_jam');
  audio.playbackRate = 1;
  emit('jam', null);
  toast('Você saiu do Jam');
}

// play from a list while in Jam → replace the shared track
export function jamPlay(tracks, index) { if (L.jam) send({ type: 'jam.load', trackId: tracks[index].id, positionMs: 0 }); else playContext(tracks, index, ''); }

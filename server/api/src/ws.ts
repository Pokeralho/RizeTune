// Realtime hub: Connect (device list, remote control, handoff), Jam (shared sessions), live ingestion/library events.
import { randomBytes, randomInt } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import websocket from '@fastify/websocket';
import type { WebSocket } from 'ws';
import { requireUser } from './auth.ts';
import { kvDel, kvGet, kvSet, subscribe } from './bus.ts';
import { pool } from './db.ts';

interface Client {
  ws: WebSocket; userId: number; username: string;
  deviceId: string; name: string; kind: string;
  state: Record<string, unknown> | null;
  jam: string | null;
}

export interface JamState {
  code: string; hostId: number;
  members: { userId: number; username: string }[];
  trackId: number | null; playing: boolean; positionMs: number; anchor: number; // position valid at server time `anchor`
  queue: { trackId: number; addedBy: string; key: string }[];
  history: number[];
  lastAction: { by: string; what: string; at: number } | null;
}

const clients = new Set<Client>();
const tickets = new Map<string, { userId: number; username: string; exp: number }>();
const JAM_TTL = 24 * 3600;
const jamKey = (c: string) => `rm:jam:${c}`;

function send(ws: WebSocket, msg: unknown) { if (ws.readyState === 1) ws.send(JSON.stringify(msg)); }
const userClients = (userId: number) => [...clients].filter((c) => c.userId === userId);

function broadcastDevices(userId: number) {
  const list = userClients(userId).map((c) => ({ deviceId: c.deviceId, name: c.name, kind: c.kind, state: c.state }));
  for (const c of userClients(userId)) send(c.ws, { type: 'devices', devices: list, self: c.deviceId });
}

async function jamBroadcast(j: JamState) {
  await kvSet(jamKey(j.code), j, JAM_TTL);
  const listeners = [...clients].filter((c) => c.jam === j.code);
  const online = [...new Set(listeners.map((c) => c.userId))];
  for (const c of listeners) send(c.ws, { type: 'jam.state', jam: { ...j, online }, serverTime: Date.now() });
}

function currentPos(j: JamState) { return j.playing ? j.positionMs + (Date.now() - j.anchor) : j.positionMs; }

// Every jam action is read → change → write of one KV entry with awaits in between, so concurrent actions overwrite
// each other (two enqueues keep one track, a "next" racing an enqueue drops it…). One promise chain per code runs
// them one at a time (single API instance).
const jamLocks = new Map<string, Promise<unknown>>();
function withJamLock<T>(code: string, fn: () => Promise<T>): Promise<T> {
  const run = (jamLocks.get(code) ?? Promise.resolve()).then(fn, fn);
  const tail = run.catch(() => {});
  jamLocks.set(code, tail);
  void tail.then(() => { if (jamLocks.get(code) === tail) jamLocks.delete(code); });
  return run;
}

const MAX_QUEUE = 500;
// codes are 6 digits: cap join attempts per user so they can't be walked
const joinTries = new Map<number, { n: number; reset: number }>();
function joinAllowed(userId: number): boolean {
  const now = Date.now();
  const t = joinTries.get(userId);
  if (!t || t.reset < now) { joinTries.set(userId, { n: 1, reset: now + 60_000 }); return true; }
  return ++t.n <= 10;
}

async function validTrack(v: unknown): Promise<number | null> {
  const id = Number(v);
  if (!Number.isInteger(id) || id <= 0 || id > 2 ** 31 - 1) return null;
  return (await pool.query('SELECT 1 FROM tracks WHERE id = $1', [id])).rowCount ? id : null;
}

export async function jamHandle(c: Client, m: any) {
  if (m.type === 'jam.create') {
    let code = '';
    for (let i = 0; i < 5 && !code; i++) { const k = String(randomInt(100000, 999999)); if (!(await kvGet(jamKey(k)))) code = k; }
    const j: JamState = { code, hostId: c.userId, members: [{ userId: c.userId, username: c.username }], trackId: m.trackId == null ? null : await validTrack(m.trackId),
      playing: false, positionMs: Math.max(0, Number(m.positionMs) || 0), anchor: Date.now(), queue: [], history: [], lastAction: { by: c.username, what: 'abriu a sessão', at: Date.now() } };
    c.jam = code;
    await jamBroadcast(j);
    return;
  }
  const code = m.type === 'jam.join' ? String(m.code ?? '') : c.jam;
  if (!code) return send(c.ws, { type: 'jam.error', error: 'sem sessão' });
  if (m.type === 'jam.join' && !joinAllowed(c.userId)) return send(c.ws, { type: 'jam.error', error: 'muitas tentativas, espere um minuto' });
  // checked before taking the lock: a DB round trip shouldn't hold up the session
  let trackId: number | null = null;
  if (m.type === 'jam.load' || m.type === 'jam.enqueue') {
    trackId = await validTrack(m.trackId);
    if (!trackId) return send(c.ws, { type: 'jam.error', error: 'faixa inválida' });
  }
  return withJamLock(code, () => jamApply(c, m, code, trackId));
}

async function jamApply(c: Client, m: any, code: string, trackId: number | null) {
  const j = await kvGet<JamState>(jamKey(code));
  if (!j) { c.jam = null; return send(c.ws, { type: 'jam.error', error: 'sessão não encontrada ou encerrada' }); }

  const act = (what: string) => { j.lastAction = { by: c.username, what, at: Date.now() }; };
  switch (m.type) {
    case 'jam.join':
      c.jam = code;
      if (!j.members.some((x) => x.userId === c.userId)) j.members.push({ userId: c.userId, username: c.username });
      act('entrou'); break;
    case 'jam.leave':
      c.jam = null;
      if (![...clients].some((x) => x.jam === code)) { await kvDel(jamKey(code)); return send(c.ws, { type: 'jam.left' }); }
      act('saiu'); send(c.ws, { type: 'jam.left' }); break;
    case 'jam.play': j.positionMs = currentPos(j); j.anchor = Date.now(); j.playing = true; act('tocou'); break;
    case 'jam.pause': j.positionMs = currentPos(j); j.anchor = Date.now(); j.playing = false; act('pausou'); break;
    case 'jam.seek': j.positionMs = Math.max(0, Number(m.positionMs) || 0); j.anchor = Date.now(); act('pulou'); break;
    case 'jam.load':
      if (j.trackId) j.history.push(j.trackId);
      j.trackId = trackId; j.positionMs = Math.max(0, Number(m.positionMs) || 0); j.anchor = Date.now() + 400; j.playing = true; act('trocou a faixa'); break;
    case 'jam.enqueue':
      if (j.queue.length >= MAX_QUEUE) return send(c.ws, { type: 'jam.error', error: `a fila já tem ${MAX_QUEUE} faixas` });
      j.queue.push({ trackId: trackId!, addedBy: c.username, key: randomBytes(4).toString('hex') }); act('adicionou à fila'); break;
    case 'jam.dequeue':
      j.queue = j.queue.filter((q) => q.key !== m.key); break;
    case 'jam.next': {
      // Debounce: several clients report "ended" for the same track — only the first advances
      if (m.fromTrackId && m.fromTrackId !== j.trackId) return;
      const nx = j.queue.shift();
      if (j.trackId) j.history.push(j.trackId);
      if (nx) { j.trackId = nx.trackId; j.positionMs = 0; j.anchor = Date.now() + 400; j.playing = true; act('próxima'); }
      else { j.playing = false; j.positionMs = 0; j.anchor = Date.now(); act('fim da fila'); }
      break;
    }
    case 'jam.prev': {
      const pv = j.history.pop();
      if (pv) { if (j.trackId) j.queue.unshift({ trackId: j.trackId, addedBy: c.username, key: randomBytes(4).toString('hex') }); j.trackId = pv; }
      j.positionMs = 0; j.anchor = Date.now() + 300; act('anterior'); break;
    }
    default: return;
  }
  j.history = j.history.slice(-50);
  await jamBroadcast(j);
}

export async function wsRoutes(app: FastifyInstance) {
  await app.register(websocket, { options: { maxPayload: 64 * 1024 } });

  // Single-use, 60 s ticket so the JWT never travels in a WebSocket URL
  app.get('/api/ws-ticket', { preHandler: requireUser }, async (req) => {
    const t = randomBytes(24).toString('base64url');
    const now = Date.now();
    for (const [k, v] of tickets) if (v.exp < now) tickets.delete(k); // tickets never redeemed would pile up forever
    tickets.set(t, { userId: req.user.sub, username: req.user.username, exp: Date.now() + 60_000 });
    return { ticket: t };
  });

  app.get<{ Querystring: { ticket?: string } }>('/ws', { websocket: true }, (socket, req) => {
    const tk = tickets.get(req.query.ticket ?? '');
    tickets.delete(req.query.ticket ?? '');
    if (!tk || tk.exp < Date.now()) { socket.close(4401, 'invalid ticket'); return; }
    const c: Client = { ws: socket, userId: tk.userId, username: tk.username, deviceId: randomBytes(6).toString('hex'), name: 'Dispositivo', kind: 'web', state: null, jam: null };
    clients.add(c);
    let alive = true;
    const hb = setInterval(() => { if (!alive) socket.terminate(); alive = false; socket.ping(); }, 30_000);
    socket.on('pong', () => { alive = true; });

    socket.on('message', async (raw) => {
      let m: any;
      try { m = JSON.parse(raw.toString()); } catch { return; }
      if (!m || typeof m.type !== 'string') return;
      try {
        switch (m.type) {
          case 'hello':
            c.deviceId = String(m.deviceId ?? c.deviceId).slice(0, 64);
            c.name = String(m.name ?? 'Dispositivo').slice(0, 48);
            c.kind = ['web', 'android', 'desktop', 'ios'].includes(m.kind) ? m.kind : 'web';
            // a reconnecting device replaces its stale socket
            for (const o of clients) if (o !== c && o.userId === c.userId && o.deviceId === c.deviceId) { clients.delete(o); o.ws.close(4000, 'replaced'); }
            send(socket, { type: 'welcome', deviceId: c.deviceId, serverTime: Date.now() });
            if (m.jam) await jamHandle(c, { type: 'jam.join', code: m.jam });
            broadcastDevices(c.userId);
            break;
          case 'ping': // NTP-style clock sync: client computes RTT and offset from t0/server/t3
            send(socket, { type: 'pong', t0: m.t0, server: Date.now() });
            break;
          case 'connect.state':
            c.state = { ...(m.state ?? {}), at: Date.now() };
            for (const o of userClients(c.userId)) if (o !== c) send(o.ws, { type: 'device.state', deviceId: c.deviceId, state: c.state });
            break;
          case 'connect.command': {
            const target = userClients(c.userId).find((o) => o.deviceId === m.target);
            if (!target) return send(socket, { type: 'connect.error', error: 'dispositivo offline' });
            send(target.ws, { type: 'connect.command', from: { deviceId: c.deviceId, name: c.name }, cmd: m.cmd });
            break;
          }
          default:
            if (m.type.startsWith('jam.')) await jamHandle(c, m);
        }
      } catch (e) {
        send(socket, { type: 'error', error: (e as Error).message });
      }
    });

    socket.on('close', async () => {
      clearInterval(hb);
      clients.delete(c);
      broadcastDevices(c.userId);
      if (c.jam) {
        const code = c.jam;
        await withJamLock(code, async () => {
          const j = await kvGet<JamState>(jamKey(code));
          if (j) { j.lastAction = { by: c.username, what: 'desconectou', at: Date.now() }; await jamBroadcast(j); }
        }).catch(() => {});
      }
    });
  });

  // Fan-out bus events (worker progress, library changes, playlist edits) to the right sockets
  subscribe((ev) => {
    for (const c of clients) if (ev.userId == null || ev.userId === c.userId) send(c.ws, ev);
  });
}

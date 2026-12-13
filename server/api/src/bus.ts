// Event bus + small KV store. Redis in production (API and worker are separate containers);
// in-memory fallback for local dev (worker runs in-process with RUN_WORKER=true).
import { EventEmitter } from 'node:events';
import { Redis } from 'ioredis';

const CHANNEL = 'rm:events';
export interface BusEvent { type: string; userId?: number | null; [k: string]: unknown }

const local = new EventEmitter();
local.setMaxListeners(0);
const mem = new Map<string, { v: string; exp: number }>();

const url = process.env.REDIS_URL;
const pub = url ? new Redis(url, { lazyConnect: false, maxRetriesPerRequest: 2 }) : null;
let sub: Redis | null = null;

export async function publish(ev: BusEvent): Promise<void> {
  if (pub) await pub.publish(CHANNEL, JSON.stringify(ev));
  else local.emit('ev', ev);
}

export function subscribe(fn: (ev: BusEvent) => void): void {
  if (!url) { local.on('ev', fn); return; }
  if (!sub) {
    sub = new Redis(url);
    sub.subscribe(CHANNEL).catch(() => {});
    sub.on('message', (_ch, msg) => { try { local.emit('ev', JSON.parse(msg)); } catch { /* ignore */ } });
  }
  local.on('ev', fn);
}

export async function kvGet<T>(key: string): Promise<T | null> {
  if (pub) { const v = await pub.get(key); return v ? JSON.parse(v) as T : null; }
  const e = mem.get(key);
  if (!e || e.exp < Date.now()) { mem.delete(key); return null; }
  return JSON.parse(e.v) as T;
}

export async function kvSet(key: string, value: unknown, ttlSec: number): Promise<void> {
  const v = JSON.stringify(value);
  if (pub) await pub.set(key, v, 'EX', ttlSec);
  else mem.set(key, { v, exp: Date.now() + ttlSec * 1000 });
}

export async function kvDel(key: string): Promise<void> {
  if (pub) await pub.del(key); else mem.delete(key);
}

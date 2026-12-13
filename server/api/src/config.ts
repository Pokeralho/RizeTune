import { randomBytes } from 'node:crypto';
import { linkSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';

function req(name: string, fallback?: string): string {
  const v = process.env[name] || fallback;
  if (v === undefined || v === '') throw new Error(`Missing required env var ${name}`);
  return v;
}

const production = process.env.NODE_ENV === 'production';
const assetsDir = resolve(req('ASSETS_DIR', './dev-data/assets'));

/**
 * JWT_SECRET from the environment, or (unset) a random one generated on first boot and kept in
 * ASSETS_DIR/.jwt-secret so it survives restarts and is shared by the api and worker containers.
 * Also outside NODE_ENV=production: a bare-metal `npm start` must never run with a publicly known secret.
 */
function loadJwtSecret(): string {
  const fromEnv = process.env.JWT_SECRET?.trim();
  if (fromEnv) {
    if (production && (fromEnv.length < 32 || /change-?me/i.test(fromEnv))) {
      throw new Error('JWT_SECRET must be a random value of at least 32 characters (e.g. `openssl rand -hex 32`), or left empty to auto-generate');
    }
    return fromEnv;
  }
  const file = join(assetsDir, '.jwt-secret');
  mkdirSync(assetsDir, { recursive: true });
  // write a complete temp file, then hard-link it into place: atomic and exclusive, the first container wins
  const tmp = `${file}.${process.pid}.tmp`;
  writeFileSync(tmp, randomBytes(48).toString('hex'), { mode: 0o600 });
  try { linkSync(tmp, file); } catch (e) { if ((e as NodeJS.ErrnoException).code !== 'EEXIST') throw e; } finally { rmSync(tmp, { force: true }); }
  return readFileSync(file, 'utf8').trim();
}

const jwtSecret = loadJwtSecret();

export const config = {
  host: process.env.HOST ?? '0.0.0.0',
  port: Number(process.env.PORT ?? 3000),
  databaseUrl: req('DATABASE_URL', 'postgres://music:music@localhost:5432/music'),
  pgPoolMax: Number(process.env.PG_POOL_MAX ?? 10),
  /** HDD: master audio library (read-only for the API). */
  libraryDir: resolve(req('LIBRARY_DIR', './dev-data/library')),
  /** SSD: hot cache — covers, waveforms, lyrics. */
  assetsDir,
  /** Optional: serve the web app from the API (dev convenience; Caddy does this in prod). */
  webDir: process.env.WEB_DIR ? resolve(process.env.WEB_DIR) : undefined,
  jwtSecret,
  tokenTtl: process.env.TOKEN_TTL ?? '30d',
  streamUrlTtlSec: Number(process.env.STREAM_URL_TTL_SEC ?? 6 * 3600),
  scanOnStart: process.env.SCAN_ON_START === 'true',
  adminUsername: process.env.ADMIN_USERNAME,
  adminPassword: process.env.ADMIN_PASSWORD,
  /**
   * "Caçar" (web ingestion): find tracks on the web, stream them and save them to the library with yt-dlp.
   * Off by default. Whoever enables it is responsible for complying with the terms of the sources used.
   */
  ingestEnabled: flag('INGEST_ENABLED', false),
  /** Temporary processing area for ingestion (defaults to a "staging" dir next to ASSETS_DIR). */
  stagingDir: process.env.STAGING_DIR ? resolve(process.env.STAGING_DIR) : undefined,
};

function flag(name: string, fallback: boolean): boolean {
  const v = process.env[name]?.trim().toLowerCase();
  if (!v) return fallback;
  return ['1', 'true', 'yes', 'on'].includes(v);
}

export const COVER_SIZES = [128, 512, 1024] as const;

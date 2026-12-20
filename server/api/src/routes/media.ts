import { createReadStream } from 'node:fs';
import { mkdir, readFile, rename, stat } from 'node:fs/promises';
import { dirname, extname, join } from 'node:path';
import { libraryPath } from '../paths.ts';
import { runOk } from '../worker/proc.ts';
import { waveformPath } from '../worker/analyze.ts';
import { readLyrics } from '../worker/lyrics.ts';
import { Readable } from 'node:stream';
import { streamFile } from '../remote.ts';
import { statSync } from 'node:fs';
import { open } from 'node:fs/promises';
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
import { findSource } from '../worker/ingest.ts';
import { INGEST_DISABLED } from '../ingest-gate.ts';
import type { FastifyInstance, FastifyReply, FastifyRequest } from 'fastify';
import { requireUser, signedStreamQuery, verifyStreamSig } from '../auth.ts';
import { config, COVER_SIZES } from '../config.ts';
import { coverDir } from '../covers.ts';
import { pool } from '../db.ts';

const MIME: Record<string, string> = {
  '.flac': 'audio/flac', '.mp3': 'audio/mpeg', '.m4a': 'audio/mp4', '.mp4': 'audio/mp4', '.alac': 'audio/mp4',
  '.aac': 'audio/aac', '.opus': 'audio/ogg; codecs=opus', '.ogg': 'audio/ogg', '.oga': 'audio/ogg',
  '.wav': 'audio/wav', '.aif': 'audio/aiff', '.aiff': 'audio/aiff', '.wv': 'audio/x-wavpack',
  '.ape': 'audio/x-ape', '.dsf': 'audio/x-dsf',
};

/** RFC 7233 single-range parser. Returns null when no/unsupported Range header, 'unsatisfiable' when out of bounds. */
export function parseRange(header: string | undefined, size: number): { start: number; end: number } | null | 'unsatisfiable' {
  if (!header) return null;
  const m = /^bytes=(\d*)-(\d*)$/.exec(header.trim());
  if (!m || (m[1] === '' && m[2] === '')) return null; // multi-range or garbage → serve full body
  let start: number, end: number;
  if (m[1] === '') { // suffix: last N bytes
    const n = Number(m[2]);
    if (n === 0) return 'unsatisfiable';
    start = Math.max(0, size - n);
    end = size - 1;
  } else {
    start = Number(m[1]);
    end = m[2] === '' ? size - 1 : Math.min(Number(m[2]), size - 1);
  }
  if (start >= size || start > end) return 'unsatisfiable';
  return { start, end };
}

/** Transcode once (cached on the SSD) for mobile offline profiles. */
const transcoding = new Map<string, Promise<string>>();
async function transcoded(id: number, src: string, profile: 'opus160' | 'opus256'): Promise<string> {
  const out = join(config.assetsDir, 'transcodes', `${id}-${profile}.opus`);
  try { const [a, b] = await Promise.all([stat(out), stat(src)]); if (a.mtimeMs >= b.mtimeMs) return out; } catch { /* build */ }
  const key = `${id}-${profile}`;
  let p = transcoding.get(key);
  if (!p) {
    p = (async () => {
      await mkdir(dirname(out), { recursive: true });
      const tmp = `${out}.tmp`;
      await runOk('ffmpeg', ['-hide_banner', '-y', '-i', src, '-map', '0:a', '-c:a', 'libopus', '-b:a', profile === 'opus160' ? '160k' : '256k',
        '-vbr', 'on', '-map_metadata', '0', '-f', 'ogg', tmp], { timeoutMs: 10 * 60_000 });
      await rename(tmp, out);
      return out;
    })().finally(() => transcoding.delete(key));
    transcoding.set(key, p);
  }
  return p;
}

/** Streaming-only track: served progressively from a transient temp download (never stored in the library). */
async function proxyRemote(id: number, req: FastifyRequest, reply: FastifyReply): Promise<FastifyReply> {
  if (!config.ingestEnabled) return reply.code(403).send(INGEST_DISABLED); // streaming from the web is part of "Caçar"
  let s;
  try { s = await streamFile(id, findSource); } catch (e) { return reply.code(502).send({ error: `fonte indisponível: ${(e as Error).message}` }); }
  // wait until the first bytes exist
  const t0 = Date.now();
  const size = () => { try { return statSync(s.path).size; } catch { return 0; } };
  while (size() < 16 * 1024 && !s.done && Date.now() - t0 < 60_000) await sleep(150);
  if (s.error || (s.done && size() === 0)) return reply.code(502).send({ error: `fonte indisponível: ${s.error ?? 'vazio'}` });
  reply.header('Accept-Ranges', 'bytes').header('Content-Type', s.type).header('Cache-Control', 'private, no-store');

  const header = req.headers.range;
  const m = /^bytes=(\d*)-(\d*)$/.exec(String(header ?? '').trim());
  // "last N bytes" needs the final size: wait for the download like a far seek would. While the size is unknown a
  // suffix or reversed range can't be honoured, so the growing body is served whole (RFC 7233 allows ignoring Range).
  const suffix = !!m && m[1] === '' && m[2] !== '';
  const reversed = !!m && m[1] !== '' && m[2] !== '' && Number(m[2]) < Number(m[1]);
  const start = m && m[1] && !reversed ? Number(m[1]) : 0;
  // a seek past what has arrived waits for the download to catch up (or finish)
  while (!s.done && (suffix || size() <= start) && Date.now() - t0 < 120_000) await sleep(200);
  if (s.done) {
    const total = size();
    const range = parseRange(header, total);
    if (range === 'unsatisfiable') return reply.code(416).header('Content-Range', `bytes */${total}`).send();
    if (!range) return reply.code(200).header('Content-Length', total).send(createReadStream(s.path));
    return reply.code(206).header('Content-Length', range.end - range.start + 1).header('Content-Range', `bytes ${range.start}-${range.end}/${total}`)
      .send(createReadStream(s.path, { start: range.start, end: range.end }));
  }
  // still downloading: stream the growing file until yt-dlp finishes (length unknown → no Content-Length)
  reply.code(start ? 206 : 200);
  if (start) reply.header('Content-Range', `bytes ${start}-*/*`);
  let pos = start, closed = false;
  req.raw.on('close', () => { closed = true; });
  const body = new Readable({
    // Readable ignores the promise returned by read(): a rejection here (temp file swept, disk error) would be an
    // unhandled rejection and take the whole process down, so failures end this response instead.
    async read() {
      try {
        while (!closed) {
          const cur = size();
          if (cur > pos) {
            const fh = await open(s.path, 'r');
            try {
              const len = Math.min(cur - pos, 256 * 1024);
              const buf = Buffer.alloc(len);
              const { bytesRead } = await fh.read(buf, 0, len, pos);
              pos += bytesRead;
              this.push(buf.subarray(0, bytesRead));
            } finally { await fh.close(); }
            return;
          }
          if (s.done) { this.push(null); return; }
          await sleep(120);
        }
        this.push(null);
      } catch (e) {
        this.destroy(e as Error);
      }
    },
  });
  return reply.send(body);
}


async function streamTrack(req: FastifyRequest<{ Params: { id: number }; Querystring: Record<string, string> }>, reply: FastifyReply) {
  const id = req.params.id;
  if (req.query.sig) {
    if (verifyStreamSig(id, req.query) === null) return reply.code(401).send({ error: 'invalid or expired signature' });
  } else {
    await requireUser(req, reply);
    if (reply.sent) return;
  }

  const { rows } = await pool.query<{ path: string; title: string; sha256: string | null; remote: boolean }>('SELECT path, title, sha256, remote FROM tracks WHERE id = $1 AND NOT missing', [id]);
  if (!rows.length) return reply.code(404).send({ error: 'not found' });
  if (rows[0]!.remote) return proxyRemote(id, req, reply);

  let abs: string;
  try { abs = libraryPath(rows[0]!.path); await stat(abs); } catch { return reply.code(404).send({ error: 'file missing on disk' }); }
  const profile = req.query.profile;
  if (profile === 'opus160' || profile === 'opus256') {
    try { abs = await transcoded(id, abs, profile); } catch (e) {
      req.log.error(e, 'transcode failed');
      return reply.code(500).send({ error: 'transcode failed' }); // ffmpeg's message carries file paths
    }
  } else if (rows[0]!.sha256) {
    reply.header('X-Content-SHA256', rows[0]!.sha256);
  }
  if (req.query.download) {
    reply.header('Content-Disposition', `attachment; filename*=UTF-8''${encodeURIComponent(rows[0]!.title + extname(abs))}`);
  }
  let st;
  try { st = await stat(abs); } catch { return reply.code(404).send({ error: 'file missing on disk' }); }

  const size = st.size;
  const etag = `"${size.toString(16)}-${Math.round(st.mtimeMs).toString(16)}"`;
  reply.header('Accept-Ranges', 'bytes')
    .header('Content-Type', MIME[extname(abs).toLowerCase()] ?? 'application/octet-stream')
    .header('ETag', etag)
    .header('Last-Modified', st.mtime.toUTCString())
    .header('Cache-Control', 'private, max-age=86400');

  if (req.headers['if-none-match'] === etag) return reply.code(304).send();

  // If-Range: only honour Range when the validator still matches
  const ifRange = req.headers['if-range'];
  const range = ifRange && ifRange !== etag ? null : parseRange(req.headers.range, size);

  if (range === 'unsatisfiable') {
    return reply.code(416).header('Content-Range', `bytes */${size}`).send();
  }
  if (range) {
    reply.code(206)
      .header('Content-Range', `bytes ${range.start}-${range.end}/${size}`)
      .header('Content-Length', range.end - range.start + 1);
    if (req.method === 'HEAD') return reply.send();
    return reply.send(createReadStream(abs, { start: range.start, end: range.end, highWaterMark: 256 * 1024 }));
  }
  reply.code(200).header('Content-Length', size);
  if (req.method === 'HEAD') return reply.send();
  return reply.send(createReadStream(abs, { highWaterMark: 256 * 1024 }));
}

const idParam = { type: 'object', required: ['id'], properties: { id: { type: 'integer' } } } as const;

export async function mediaRoutes(app: FastifyInstance) {
  app.route({ method: ['GET', 'HEAD'], url: '/api/tracks/:id/stream', schema: { params: idParam }, handler: streamTrack });

  // Short-lived signed URL for <audio src> / native players that can't send headers.
  app.get<{ Params: { id: number } }>('/api/tracks/:id/stream-url', { schema: { params: idParam }, preHandler: requireUser },
    async (req, reply) => {
      const { rowCount } = await pool.query('SELECT 1 FROM tracks WHERE id = $1 AND NOT missing', [req.params.id]);
      if (!rowCount) return reply.code(404).send({ error: 'not found' });
      return { url: `/api/tracks/${req.params.id}/stream?${signedStreamQuery(req.params.id, req.user.sub)}`, expiresInSec: config.streamUrlTtlSec };
    });

  app.get<{ Params: { id: number } }>('/api/tracks/:id/waveform', { schema: { params: idParam }, preHandler: requireUser }, async (req, reply) => {
    try {
      return reply.header('Cache-Control', 'private, max-age=86400').type('application/json').send(await readFile(waveformPath(req.params.id)));
    } catch { return reply.code(404).send({ error: 'waveform not ready' }); }
  });

  app.get<{ Params: { id: number } }>('/api/tracks/:id/lyrics', { schema: { params: idParam }, preHandler: requireUser }, async (req, reply) => {
    const { rows } = await pool.query<{ lyrics_status: string | null }>('SELECT lyrics_status FROM tracks WHERE id = $1', [req.params.id]);
    if (!rows.length) return reply.code(404).send({ error: 'not found' });
    const status = rows[0]!.lyrics_status;
    const l = await readLyrics(req.params.id, status).catch(() => null);
    return l ?? { synced: false, lines: [], status: status ?? 'pending' };
  });

  // Covers are content-addressed (sha1) → immutable, cacheable forever, unguessable without catalog access.
  app.get<{ Params: { hash: string; size: string } }>('/api/covers/:hash/:size', {
    schema: {
      params: {
        type: 'object', required: ['hash', 'size'],
        properties: { hash: { type: 'string', pattern: '^[a-f0-9]{40}$' }, size: { type: 'string', enum: COVER_SIZES.map(String) } },
      },
    },
  }, async (req, reply) => {
    try {
      const buf = await readFile(join(coverDir(req.params.hash), `${req.params.size}.webp`));
      return reply.header('Content-Type', 'image/webp').header('Cache-Control', 'public, max-age=31536000, immutable').send(buf);
    } catch {
      return reply.code(404).send({ error: 'not found' });
    }
  });
}

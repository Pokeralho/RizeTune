// Upload your own audio files (MP3/FLAC/M4A/Opus/…) into the server library.
import { createWriteStream } from 'node:fs';
import { copyFile, mkdir, rm, stat } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { extname, join, relative, sep } from 'node:path';
import { randomUUID } from 'node:crypto';
import { pipeline } from 'node:stream/promises';
import type { FastifyInstance } from 'fastify';
import multipart from '@fastify/multipart';
import { parseFile } from 'music-metadata';
import { requireUser } from '../auth.ts';
import { config } from '../config.ts';
import { pool } from '../db.ts';
import { publish } from '../bus.ts';
import { safeName } from '../paths.ts';
import { AUDIO_EXT, indexFile } from '../scanner.ts';
import { findExisting } from '../worker/ingest.ts';
import { TRACK_SELECT, trackDto } from './catalog.ts';

export async function uploadRoutes(app: FastifyInstance) {
  await app.register(multipart, { limits: { fileSize: 400 * 1024 * 1024, files: 200 } });
  app.addHook('preHandler', requireUser);

  app.post('/api/upload', async (req, reply) => {
    const results: { file: string; trackId?: number; existing?: boolean; error?: string }[] = [];
    let playlistId: number | null = null;
    for await (const part of req.parts()) {
      if (part.type === 'field') { if (part.fieldname === 'playlistId') { const n = Number(part.value); playlistId = Number.isSafeInteger(n) && n > 0 && n < 2 ** 31 ? n : null; } continue; }
      const name = part.filename || 'audio';
      const ext = extname(name).toLowerCase();
      if (!AUDIO_EXT.has(ext)) { part.file.resume(); results.push({ file: name, error: 'formato não suportado' }); continue; }
      const tmp = join(tmpdir(), `rm-up-${randomUUID()}${ext}`);
      try {
        await pipeline(part.file, createWriteStream(tmp));
        if (part.file.truncated) throw new Error('arquivo grande demais (máx. 400 MB)');
        const { common: c } = await parseFile(tmp, { duration: false, skipCovers: true });
        const base = name.slice(0, -ext.length);
        const m = /^(?:\d{1,3}[\s.-]+)?(.+?)\s+-\s+(.+)$/.exec(base); // "Artist - Title" when the file has no tags
        const title = (c.title || (m ? m[2]! : base)).trim();
        const artist = (c.albumartist || c.artist || (m ? m[1]! : 'Desconhecido')).trim();
        const album = (c.album || 'Uploads').trim();
        // dedupe only on real tags: a tag-less "Intro.mp3" would match some other user's "Intro" by "Desconhecido"
        const tagged = !!c.title?.trim() && !!(c.artist || c.albumartist)?.trim();
        const existing = tagged ? await findExisting({ isrc: c.isrc?.[0] ?? null, title, artist: (c.artist || artist).trim() }) : null;
        if (existing) { results.push({ file: name, trackId: existing, existing: true }); continue; }
        const dir = join(config.libraryDir, safeName(artist), safeName(album));
        await mkdir(dir, { recursive: true });
        let dest = join(dir, safeName(base) + ext);
        try { await stat(dest); dest = join(dir, `${safeName(base)} [${randomUUID().slice(0, 6)}]${ext}`); } catch { /* free */ }
        await copyFile(tmp, dest); // tmp (container) → HDD library
        const st = await stat(dest);
        const rel = relative(config.libraryDir, dest).split(sep).join('/');
        const id = await indexFile(dest, rel, st.size, st.mtimeMs);
        await pool.query(`UPDATE tracks SET added_by = $2, source_url = 'upload' WHERE id = $1`, [id, req.user.sub]);
        results.push({ file: name, trackId: id });
      } catch (e) {
        results.push({ file: name, error: (e as Error).message });
      } finally {
        await rm(tmp, { force: true }).catch(() => {});
      }
    }
    const ids = results.filter((r) => r.trackId).map((r) => r.trackId!);
    if (playlistId && ids.length) {
      const own = await pool.query('SELECT 1 FROM playlists WHERE id = $1 AND (owner_id = $2 OR collaborative)', [playlistId, req.user.sub]);
      if (own.rowCount) {
        await pool.query(`INSERT INTO playlist_tracks(playlist_id, track_id, position, added_by)
          SELECT $1, tid, coalesce((SELECT max(position) FROM playlist_tracks WHERE playlist_id = $1), 0) + ord, $2
          FROM unnest($3::int[]) WITH ORDINALITY AS x(tid, ord)`, [playlistId, req.user.sub, ids]);
        await publish({ type: 'playlist.updated', userId: null, playlistId });
      }
    }
    if (ids.length) await publish({ type: 'library.updated', userId: null });
    const tracks = ids.length ? (await pool.query(`${TRACK_SELECT} WHERE t.id = ANY($1::int[])`, [ids])).rows.map(trackDto) : [];
    return reply.send({ results, tracks });
  });

  // "Minhas músicas": everything this user uploaded
  app.get('/api/uploads', async (req) =>
    (await pool.query(`${TRACK_SELECT} WHERE t.added_by = $1 AND t.source_url = 'upload' AND NOT t.missing ORDER BY t.created_at DESC`, [req.user.sub])).rows.map(trackDto));
}

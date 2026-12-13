// Media worker loop: ingestion jobs (Postgres SKIP LOCKED queue) + background analysis/lyrics backfill.
import { pool } from '../db.ts';
import { publish } from '../bus.ts';
import { analyzeTrack } from './analyze.ts';
import { fetchLyrics } from './lyrics.ts';
import { failJob, type Job, processJob } from './ingest.ts';
import { run } from './proc.ts';
import { config } from '../config.ts';

const log = (m: string) => console.log(JSON.stringify({ level: 30, time: Date.now(), worker: true, msg: m }));

async function hasBinary(cmd: string): Promise<boolean> {
  try { return (await run(cmd, ['--version'], { timeoutMs: 10_000 })).code === 0; } catch { return false; }
}

async function claimJob(): Promise<Job | null> {
  const { rows } = await pool.query<Job>(
    `UPDATE ingest_jobs SET status = 'running', updated_at = now()
     WHERE id = (SELECT id FROM ingest_jobs WHERE status = 'queued' ORDER BY id FOR UPDATE SKIP LOCKED LIMIT 1)
     RETURNING id, user_id, kind, payload, track_id, import_id, position`);
  return rows[0] ?? null;
}

let stopping = false;

async function jobLoop(canIngest: boolean) {
  while (!stopping) {
    const job = canIngest ? await claimJob().catch(() => null) : null;
    if (!job) { await new Promise((r) => setTimeout(r, 2000)); continue; }
    log(`job ${job.id} (${job.kind}) start`);
    try { const id = await processJob(job); log(`job ${job.id} done → track ${id}`); }
    catch (e) {
      log(`job ${job.id} failed: ${(e as Error).message}`);
      // a DB/Redis hiccup while recording the failure must not end this loop for good
      await failJob(job, e).catch((e2) => log(`job ${job.id}: could not record failure: ${(e2 as Error).message}`));
    }
  }
}

async function backfillLoop(canAnalyze: boolean) {
  while (!stopping) {
    try { await backfillOnce(canAnalyze); }
    catch (e) { log(`backfill: ${(e as Error).message}`); await new Promise((r) => setTimeout(r, 15_000)); } // DB/Redis down: retry later
  }
}

async function backfillOnce(canAnalyze: boolean) {
  let did = 0;
  if (canAnalyze) {
    const a = await pool.query<{ id: number }>(`SELECT id FROM tracks WHERE analyzed_at IS NULL AND NOT missing AND NOT remote ORDER BY id LIMIT 5`);
    for (const { id } of a.rows) {
      try { await analyzeTrack(id); did++; } catch (e) { log(`analyze ${id}: ${(e as Error).message}`); }
    }
  }
  const l = await pool.query<{ id: number }>(`SELECT id FROM tracks WHERE lyrics_status IS NULL AND NOT missing ORDER BY id LIMIT 5`);
  for (const { id } of l.rows) {
    try { await fetchLyrics(id); did++; await new Promise((r) => setTimeout(r, 400)); } // be polite to LRCLIB
    catch (e) { log(`lyrics ${id}: ${(e as Error).message}`); await new Promise((r) => setTimeout(r, 5000)); break; }
  }
  if (did) await publish({ type: 'library.updated', userId: null });
  await new Promise((r) => setTimeout(r, did ? 200 : 15_000));
}

export async function startWorker() {
  const ffmpeg = await hasBinary('ffmpeg') || (await run('ffmpeg', ['-version']).catch(() => ({ code: 1 }))).code === 0;
  const conc = Math.max(1, Number(process.env.WORKER_CONCURRENCY ?? 6));
  void backfillLoop(ffmpeg);
  if (!config.ingestEnabled) {   // "Caçar" off (default): only local analysis + lyrics, never yt-dlp
    log(`worker up: ffmpeg=${ffmpeg} ingestion=disabled (INGEST_ENABLED=false)`);
    return;
  }
  const ytdlp = await hasBinary('yt-dlp');
  log(`worker up: ffmpeg=${ffmpeg} yt-dlp=${ytdlp} concurrency=${conc}`);
  // Jobs left "running" by a crash go back to the queue
  await pool.query(`UPDATE ingest_jobs SET status = 'queued' WHERE status = 'running'`);
  // every streaming-only track gets saved to the server automatically (backfill for older ones)
  await pool.query(`INSERT INTO ingest_jobs (user_id, kind, payload, track_id)
    SELECT t.added_by, 'override', jsonb_build_object('trackId', t.id, 'auto', true), t.id FROM tracks t
    WHERE t.remote AND NOT t.missing AND NOT EXISTS (SELECT 1 FROM ingest_jobs j WHERE j.kind = 'override' AND j.track_id = t.id AND j.status IN ('queued','running'))
    ORDER BY t.id`);
  for (let i = 0; i < conc; i++) void jobLoop(ffmpeg && ytdlp); // playlist imports download several tracks at once
}

export function stopWorker() { stopping = true; }

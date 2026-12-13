// Audio analysis: EBU R128 loudness (ReplayGain), waveform peaks (Waveseek), energy, BPM, SHA-256.
import { createHash } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { mkdir, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { config } from '../config.ts';
import { pool } from '../db.ts';
import { libraryPath } from '../paths.ts';
import { run } from './proc.ts';

const SR = 11025;
export const WAVEFORM_BINS = 1000;

export function waveformPath(trackId: number) {
  return join(config.assetsDir, 'waveforms', `${trackId}.json`);
}

function sha256File(path: string): Promise<string> {
  return new Promise((res, rej) => {
    const h = createHash('sha256');
    createReadStream(path).on('data', (d) => h.update(d)).on('end', () => res(h.digest('hex'))).on('error', rej);
  });
}

function estimateBpm(samples: Int16Array): number | null {
  const hop = 256, fps = SR / hop;
  const n = Math.floor(samples.length / hop);
  if (n < fps * 8) return null; // need ≥ 8 s
  const env = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    let s = 0;
    for (let j = i * hop, e = j + hop; j < e; j++) s += samples[j]! * samples[j]!;
    env[i] = Math.sqrt(s / hop);
  }
  // onset strength = positive flux of log energy
  const onset = new Float32Array(n);
  for (let i = 1; i < n; i++) onset[i] = Math.max(0, Math.log1p(env[i]!) - Math.log1p(env[i - 1]!));
  const minLag = Math.round(fps * 60 / 200), maxLag = Math.round(fps * 60 / 60);
  let best = 0, bestLag = 0;
  for (let lag = minLag; lag <= maxLag; lag++) {
    let s = 0;
    for (let i = lag; i < n; i++) s += onset[i]! * onset[i - lag]!;
    s /= (n - lag);
    // mild prior towards 90–140 BPM
    const bpm = 60 * fps / lag;
    const w = Math.exp(-0.5 * Math.pow(Math.log2(bpm / 120) / 0.9, 2));
    if (s * w > best) { best = s * w; bestLag = lag; }
  }
  if (!bestLag) return null;
  let bpm = 60 * fps / bestLag;
  while (bpm < 70) bpm *= 2;
  while (bpm > 180) bpm /= 2;
  return Math.round(bpm * 10) / 10;
}

export async function analyzeTrack(trackId: number): Promise<void> {
  const { rows } = await pool.query<{ path: string; replaygain_track_db: number | null }>(
    'SELECT path, replaygain_track_db FROM tracks WHERE id = $1', [trackId]);
  if (!rows.length) return;
  const abs = libraryPath(rows[0]!.path);

  const r = await run('ffmpeg', ['-hide_banner', '-nostats', '-i', abs, '-vn',
    '-filter:a', `ebur128=framelog=quiet,aformat=channel_layouts=mono,aresample=${SR}`,
    '-f', 's16le', '-acodec', 'pcm_s16le', 'pipe:1'], { timeoutMs: 5 * 60_000 });
  if (r.code !== 0 || r.stdout.length < 2) {
    await pool.query('UPDATE tracks SET analyzed_at = now() WHERE id = $1', [trackId]); // don't retry forever
    throw new Error(`ffmpeg decode failed: ${r.stderr.split('\n').slice(-2).join(' ')}`);
  }
  const buf = r.stdout;
  const samples = new Int16Array(buf.buffer, buf.byteOffset, Math.floor(buf.length / 2));

  // Waveform: max |amplitude| per bin, normalised, gamma for visual balance
  const bins = Math.min(WAVEFORM_BINS, samples.length);
  const per = samples.length / bins;
  const peaks = new Array<number>(bins);
  let maxPeak = 1, sumSq = 0;
  for (let b = 0; b < bins; b++) {
    let m = 0;
    for (let i = Math.floor(b * per), e = Math.floor((b + 1) * per); i < e; i++) { const v = Math.abs(samples[i]!); if (v > m) m = v; }
    peaks[b] = m; if (m > maxPeak) maxPeak = m;
  }
  for (let i = 0; i < samples.length; i++) sumSq += samples[i]! * samples[i]!;
  const rms = Math.sqrt(sumSq / samples.length) / 32768;
  const energy = Math.min(1, rms / 0.25);
  const wf = peaks.map((p) => Math.round(Math.pow(p / maxPeak, 0.7) * 100) / 100);
  await mkdir(join(config.assetsDir, 'waveforms'), { recursive: true });
  await writeFile(waveformPath(trackId), JSON.stringify({ v: 1, bins, peaks: wf }));

  const m = /I:\s+(-?[\d.]+)\s+LUFS/.exec(r.stderr.slice(r.stderr.lastIndexOf('Summary')));
  const lufs = m ? Number(m[1]) : null;
  const rgDb = lufs !== null && isFinite(lufs) ? Math.round((-18 - lufs) * 100) / 100 : null;

  await pool.query(
    `UPDATE tracks SET has_waveform = true, energy = $2, bpm = $3, sha256 = $4,
       replaygain_track_db = COALESCE(replaygain_track_db, $5), analyzed_at = now() WHERE id = $1`,
    [trackId, Math.round(energy * 1000) / 1000, estimateBpm(samples), await sha256File(abs), rgDb]);
}

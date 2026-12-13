import { spawn } from 'node:child_process';

export interface RunResult { code: number; stdout: Buffer; stderr: string }

/** Spawn without a shell (args are never interpolated into a command line). */
export function run(cmd: string, args: string[], opts: { onStderr?: (line: string) => void; onStdout?: (line: string) => void; timeoutMs?: number } = {}): Promise<RunResult> {
  return new Promise((resolve, reject) => {
    const p = spawn(cmd, args, { stdio: ['ignore', 'pipe', 'pipe'] });
    const out: Buffer[] = [];
    let err = '';
    let outLine = '';
    p.stdout.on('data', (d: Buffer) => {
      out.push(d);
      if (opts.onStdout) {
        outLine += d.toString();
        const parts = outLine.split(/\r?\n|\r/); outLine = parts.pop()!;
        parts.forEach(opts.onStdout);
      }
    });
    p.stderr.on('data', (d: Buffer) => {
      const s = d.toString();
      err += s;
      if (err.length > 200_000) err = err.slice(-100_000);
      if (opts.onStderr) s.split(/\r?\n|\r/).forEach((l) => l && opts.onStderr!(l));
    });
    const t = opts.timeoutMs ? setTimeout(() => p.kill('SIGKILL'), opts.timeoutMs) : null;
    p.on('error', reject);
    p.on('close', (code) => { if (t) clearTimeout(t); resolve({ code: code ?? -1, stdout: Buffer.concat(out), stderr: err }); });
  });
}

export async function runOk(cmd: string, args: string[], opts: Parameters<typeof run>[2] = {}): Promise<RunResult> {
  const r = await run(cmd, args, opts);
  if (r.code !== 0) throw new Error(`${cmd} exited ${r.code}: ${r.stderr.trim().split('\n').slice(-3).join(' | ')}`);
  return r;
}

export const UA = 'RizeTune/1.0 (self-hosted personal music server)';

export async function fetchJson<T>(url: string, timeoutMs = 10_000): Promise<T> {
  const r = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'application/json' }, signal: AbortSignal.timeout(timeoutMs) });
  if (!r.ok) throw Object.assign(new Error(`HTTP ${r.status} for ${new URL(url).host}`), { status: r.status });
  return r.json() as Promise<T>;
}

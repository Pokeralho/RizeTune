import { migrate, pool } from '../db.ts';
import { startWorker, stopWorker } from './index.ts';

// one failed promise somewhere must not take down every running job
process.on('unhandledRejection', (e) => console.error('[worker] unhandled rejection:', e));

await migrate();
await startWorker();

for (const sig of ['SIGINT', 'SIGTERM'] as const) {
  process.once(sig, async () => { stopWorker(); await pool.end().catch(() => {}); process.exit(0); });
}

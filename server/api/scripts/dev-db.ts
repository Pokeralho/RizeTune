// Local dev only: an embedded Postgres (PGlite/WASM) speaking the wire protocol on 127.0.0.1:5433,
// so the API runs on Windows/macOS without Docker. Production uses real Postgres 16 in Docker.
import { PGlite } from '@electric-sql/pglite';
import { pg_trgm } from '@electric-sql/pglite/contrib/pg_trgm';
import { PGLiteSocketServer } from '@electric-sql/pglite-socket';

const port = Number(process.env.DEV_DB_PORT ?? 5433);
const db = await PGlite.create({ dataDir: process.env.DEV_DB_DIR ?? './dev-data/pgdata', extensions: { pg_trgm } });
const server = new PGLiteSocketServer({ db, port, host: '127.0.0.1' });
await server.start();
console.log(`dev postgres (pglite) listening on postgres://postgres@127.0.0.1:${port}/postgres  — use PG_POOL_MAX=1`);

// A client killed mid-connection (e.g. restarting the API) must not take the dev DB down.
process.on('uncaughtException', (e: NodeJS.ErrnoException) => {
  if (e.code === 'ECONNRESET' || e.code === 'EPIPE') return console.warn(`dev-db: client dropped (${e.code})`);
  console.error(e); process.exit(1);
});

process.on('SIGINT', async () => {
  await server.stop();
  await db.close();
  process.exit(0);
});

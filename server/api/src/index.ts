import { randomBytes } from 'node:crypto';
import { buildApp } from './app.ts';
import { createUser } from './auth.ts';
import { config } from './config.ts';
import { migrate, pool } from './db.ts';
import { scanLibrary } from './scanner.ts';

const app = await buildApp();

await migrate((m) => app.log.info(m));

// First boot: create the admin if there are no users yet (ADMIN_USERNAME / ADMIN_PASSWORD; a random password is
// generated and printed once when ADMIN_PASSWORD is empty — change it in Ajustes after the first login).
const { rows } = await pool.query<{ n: number }>('SELECT count(*)::int AS n FROM users');
if (rows[0]!.n === 0) {
  const username = config.adminUsername || 'admin';
  const password = config.adminPassword || randomBytes(12).toString('base64url');
  await createUser(username, password, true);
  if (config.adminPassword) app.log.info(`bootstrap admin user "${username}" created`);
  else console.log(`\n=== RizeTune: first boot ===\nadmin user: ${username}\npassword:   ${password}\n(shown only once; change it in Ajustes after logging in)\n`);
}

await app.listen({ host: config.host, port: config.port });

if (process.env.RUN_WORKER === 'true') {
  const { startWorker } = await import('./worker/index.ts');
  await startWorker();
}

if (config.scanOnStart) {
  scanLibrary((m) => app.log.info(m)).catch((e) => app.log.error(e, 'startup scan failed'));
}

for (const sig of ['SIGINT', 'SIGTERM'] as const) {
  process.once(sig, async () => {
    await app.close();
    await pool.end();
    process.exit(0);
  });
}

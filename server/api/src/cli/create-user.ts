// Usage: node src/cli/create-user.ts <username> [--admin]   (password read from RIZETUNE_PASSWORD env or prompted)
import { createInterface } from 'node:readline/promises';
import { createUser } from '../auth.ts';
import { migrate, pool } from '../db.ts';

const [username, ...flags] = process.argv.slice(2);
if (!username) {
  console.error('usage: create-user <username> [--admin]');
  process.exit(2);
}
let password = process.env.RIZETUNE_PASSWORD ?? process.env.RM_PASSWORD;
if (!password) {
  const rl = createInterface({ input: process.stdin, output: process.stdout });
  password = await rl.question(`password for ${username}: `);
  rl.close();
}
await migrate(() => {});
// --allow-short: owner-requested short passwords (CLI only; the web/app still enforce 8+)
const id = await createUser(username, password, flags.includes('--admin'), flags.includes('--allow-short') ? 1 : 8);
console.log(`created user ${username} (id=${id})${flags.includes('--admin') ? ' [admin]' : ''}`);
await pool.end();

import { migrate, pool } from '../db.ts';
import { scanLibrary } from '../scanner.ts';

await migrate();
const s = await scanLibrary();
for (const e of s.errors.slice(0, 20)) console.error(`  ! ${e.path}: ${e.error}`);
await pool.end();
process.exit(s.errors.length ? 1 : 0);

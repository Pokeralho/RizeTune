// Every web module parses as a module and only imports files that exist: a name declared twice or a file left out of
// the app shell blanks the whole page, and nothing else in the suite loads the DOM modules.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const web = resolve(dirname(fileURLToPath(import.meta.url)), '../../apps/web');
const files = ['js', 'local'].flatMap((d) => readdirSync(join(web, d)).filter((f) => f.endsWith('.js')).map((f) => join(web, d, f)));
for (const f of files) {
  test(`módulo ${f.slice(web.length + 1).replace('\\', '/')}`, () => {
    const src = readFileSync(f, 'utf8');
    const r = spawnSync(process.execPath, ['--input-type=module', '--check', '-'], { input: src, encoding: 'utf8' });
    assert.equal(r.status, 0, r.stderr);
    for (const [, spec] of src.matchAll(/(?:from|import)\s*\(?\s*'([./][^']+\.js)'/g)) {
      assert.ok(existsSync(spec.startsWith('/') ? join(web, spec) : resolve(dirname(f), spec)), spec);
    }
  });
}
test('service worker: tudo na lista da casca existe', () => {
  const list = /const SHELL = \[([\s\S]*?)\];/.exec(readFileSync(join(web, 'sw.js'), 'utf8'))[1];
  for (const [, p] of list.matchAll(/^[^/\n]*?|'(\/[^']+)'/g)) {
    if (!p || p === '/tokens.css' || p.endsWith('/')) continue; // tokens.css is copied in from packages/design-tokens
    assert.ok(existsSync(join(web, p)), p);
  }
});

// Rasterize the logo for web, desktop (Tauri) and Android. Uses sharp from server/api.
//   node infra/brand/render.mjs
import { createRequire } from 'node:module';
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const sharp = createRequire(path.join(root, 'server/api/package.json'))('sharp');
const src = (f) => readFileSync(path.join(root, 'packages/brand', f));
const png = async (svgFile, size, out, { pad = 0, bg = null } = {}) => {
  let img = sharp(src(svgFile), { density: Math.max(72, (size / 512) * 72 * 4) }).resize(size - pad * 2, size - pad * 2);
  if (pad) img = img.extend({ top: pad, bottom: pad, left: pad, right: pad, background: bg ?? { r: 0, g: 0, b: 0, alpha: 0 } });
  if (bg) img = sharp(await img.png().toBuffer()).flatten({ background: bg });
  writeFileSync(path.join(root, out), await img.png({ compressionLevel: 9 }).toBuffer());
  console.log('wrote', out);
};

// web
await png('icon.svg', 64, 'apps/web/assets/favicon-64.png');
await png('icon.svg', 192, 'apps/web/assets/icon-192.png');
await png('logo.svg', 180, 'apps/web/assets/apple-touch-icon.png');
await png('mark.svg', 512, 'apps/web/assets/icon-512-maskable.png', { pad: 64, bg: '#0b0a0a' }); // inside the maskable safe zone
// brand sources
await png('icon.svg', 1024, 'packages/brand/icon-1024.png');
await png('icon.svg', 256, 'packages/brand/icon-256.png');
await png('mark.svg', 1024, 'packages/brand/mark-1024.png');
// Android adaptive icon foreground: the mark inside the 66% safe zone of a 432 px layer
for (const app of ['apps/mobile', 'apps/mobile-local']) await png('mark.svg', 432, `${app}/app/src/main/res/drawable-nodpi/ic_launcher_fg.png`, { pad: 80 });

// Windows installer (NSIS) artwork for both desktop editions: the welcome/finish sidebar (164x314) and the page
// header (150x57), as 24-bit uncompressed BMPs, the only format NSIS loads. Drawn at 4x and downsampled.
//   node infra/brand/installer-art.mjs [--preview <dir>]     (--preview also writes PNG copies to look at)
// Uses sharp from server/api (as render.mjs does) and the bundled Rajdhani font, so the wordmark matches the app.
import { createRequire } from 'node:module';
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const sharp = createRequire(path.join(root, 'server/api/package.json'))('sharp');
const OUT = 'apps/desktop/src-tauri/installer';
const FONT = path.join(root, 'packages/brand/fonts/Rajdhani-Bold.ttf');
const FONT_SEMI = path.join(root, 'packages/brand/fonts/Rajdhani-SemiBold.ttf');
const INK = '#0b0a0a', TEXT = '#ece4d8', RED = '#f03a4c', MUTED = '#8a8279', DEEP = '#5c0915'; // design tokens
const S = 4; // supersampling factor
const pi = process.argv.indexOf('--preview');
const preview = pi > 0 ? path.resolve(process.argv[pi + 1]) : null;

// the mark's bars (packages/brand/mark.svg, written by logo.py) span x 43..469, y 106..406 of its 512 box
const markSvg = readFileSync(path.join(root, 'packages/brand/mark.svg'), 'utf8');
const markBody = markSvg.slice(markSvg.indexOf('<defs>'), markSvg.lastIndexOf('</svg>'));
const MARK = { x: 43, y: 106, w: 426, h: 300 };
const mark = (cx, cy, w) => {                     // the mark scaled to width w, centered on (cx, cy)
  const k = w / MARK.w;
  return `<g transform="translate(${cx - (MARK.x + MARK.w / 2) * k} ${cy - (MARK.y + MARK.h / 2) * k}) scale(${k})">${markBody}</g>`;
};

/** Pango text with the app's display font, trimmed to its ink; sizes in final pixels. Returns { input, width, height } at 4x. */
async function text(parts, size, font = FONT, spacing = 0.06) {
  const px = size * S;
  const ls = Math.round(spacing * px * 1024);
  const markup = parts.map(([t, c]) => `<span foreground="${c}" letter_spacing="${ls}">${t}</span>`).join('');
  const img = sharp({ text: { text: markup, font: `Rajdhani ${px}px`, fontfile: font, rgba: true, dpi: 72 } });
  const { data: input, info } = await sharp(await img.png().toBuffer()).trim({ threshold: 1 }).png().toBuffer({ resolveWithObject: true });
  return { input, width: info.width, height: info.height };
}

/** 24-bit bottom-up BI_RGB bitmap (BITMAPINFOHEADER) from packed RGB. */
function bmp(rgb, w, h) {
  const stride = (w * 3 + 3) & ~3, size = 54 + stride * h, b = Buffer.alloc(size);
  b.write('BM', 0, 'ascii'); b.writeUInt32LE(size, 2); b.writeUInt32LE(54, 10);
  b.writeUInt32LE(40, 14); b.writeInt32LE(w, 18); b.writeInt32LE(h, 22); b.writeUInt16LE(1, 26); b.writeUInt16LE(24, 28);
  b.writeUInt32LE(0, 30); b.writeUInt32LE(stride * h, 34); b.writeInt32LE(2835, 38); b.writeInt32LE(2835, 42);
  for (let y = 0; y < h; y++) {
    const row = 54 + (h - 1 - y) * stride;
    for (let x = 0; x < w; x++) {
      const s = (y * w + x) * 3, d = row + x * 3;
      b[d] = rgb[s + 2]; b[d + 1] = rgb[s + 1]; b[d + 2] = rgb[s];
    }
  }
  return b;
}

async function write(name, w, h, svg, texts) {
  const big = await sharp(Buffer.from(svg)).composite(texts).png().toBuffer();
  const img = sharp(big).resize(w, h, { kernel: 'lanczos3' }).flatten({ background: INK }).removeAlpha();
  const { data, info } = await img.raw().toBuffer({ resolveWithObject: true });
  if (info.channels !== 3) throw new Error(`${name}: expected RGB, got ${info.channels} channels`);
  writeFileSync(path.join(root, OUT, `${name}.bmp`), bmp(data, w, h));
  console.log('wrote', `${OUT}/${name}.bmp`);
  if (preview) await sharp(data, { raw: { width: w, height: h, channels: 3 } }).png().toFile(path.join(preview, `${name}.png`));
}

const at = (t, left, top) => ({ input: t.input, left: Math.round(left), top: Math.round(top) });

/** Welcome / finish page sidebar: the mark over a faint red glow, the wordmark (and edition) under it, a short red rule. */
async function sidebar(name, edition) {
  const W = 164 * S, H = 314 * S, cx = W / 2, cy = 116 * S;
  const word = await text([['RIZE', TEXT], ['TUNE', RED]], 25);
  const ed = edition && await text([[edition, MUTED]], 12, FONT_SEMI, 0.4);
  let y = 182 * S;
  const texts = [at(word, cx - word.width / 2, y)];
  y += word.height;
  if (ed) { y += 9 * S; texts.push(at(ed, cx - ed.width / 2, y)); y += ed.height; }
  y += 13 * S;
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${W}" height="${H}">
    <defs><radialGradient id="glow" cx="${cx}" cy="${cy}" r="${120 * S}" gradientUnits="userSpaceOnUse">
      <stop offset="0" stop-color="${DEEP}" stop-opacity="0.55"/><stop offset="1" stop-color="${DEEP}" stop-opacity="0"/></radialGradient></defs>
    <rect width="${W}" height="${H}" fill="${INK}"/><rect width="${W}" height="${H}" fill="url(#glow)"/>
    ${mark(cx, cy, 104 * S)}
    <rect x="${cx - 12 * S}" y="${y}" width="${24 * S}" height="${1.5 * S}" fill="${RED}" opacity="0.8"/>
  </svg>`;
  await write(name, 164, 314, svg, texts);
}

/** Page header (MUI draws it at the left of the header band): the mark, then the wordmark (and edition) on ink. */
async function header(name, edition) {
  const W = 150 * S, H = 57 * S, cy = H / 2, left = 57 * S, gap = 5 * S;
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${W}" height="${H}">
    <rect width="${W}" height="${H}" fill="${INK}"/>${mark(30 * S, cy, 38 * S)}</svg>`;
  const word = await text([['RIZE', TEXT], ['TUNE', RED]], 17);
  if (!edition) return write(name, 150, 57, svg, [at(word, left, cy - word.height / 2)]);
  const ed = await text([[edition, MUTED]], 11, FONT_SEMI, 0.3); // DESIGN.md: no text under 11 px
  const top = cy - (word.height + gap + ed.height) / 2;
  await write(name, 150, 57, svg, [at(word, left, top), at(ed, left, top + word.height + gap)]);
}

mkdirSync(path.join(root, OUT), { recursive: true });
if (preview) mkdirSync(preview, { recursive: true });
await sidebar('sidebar', null);
await header('header', null);
await sidebar('sidebar-local', 'LOCAL');
await header('header-local', 'LOCAL');

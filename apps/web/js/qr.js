// QR Code (ISO/IEC 18004) encoder and bit-matrix decoder, written for RizeTune. Pure functions, no DOM:
// unit-tested in node (infra/tests/share.test.mjs). Byte mode on the way out (UTF-8); byte, numeric, alphanumeric
// and ECI on the way in. Versions 1–40, error correction L / M / Q / H, all 8 masks with the standard penalty.
// Image detection (finding a code in a photo or a PNG) lives in qr-scan.js.

export const ECC = { L: 0, M: 1, Q: 2, H: 3 };
const FORMAT_ECC = [1, 0, 3, 2]; // the 2 bits that name each level inside the format information
// per version (index 0 unused): error-correction codewords per block, and number of blocks
const EC_PER_BLOCK = [
  [-1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30],
  [-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28],
  [-1, 13, 22, 18, 26, 18, 24, 18, 22, 20, 24, 28, 26, 24, 20, 30, 24, 28, 28, 26, 30, 28, 30, 30, 30, 30, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30],
  [-1, 17, 28, 22, 16, 22, 28, 26, 26, 24, 28, 24, 28, 22, 24, 24, 30, 28, 28, 26, 28, 30, 24, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30],
];
const BLOCKS = [
  [-1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25],
  [-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49],
  [-1, 1, 1, 2, 2, 4, 4, 6, 6, 8, 8, 8, 10, 12, 16, 12, 17, 16, 18, 21, 20, 23, 23, 25, 27, 29, 34, 34, 35, 38, 40, 43, 45, 48, 51, 53, 56, 59, 62, 65, 68],
  [-1, 1, 1, 2, 4, 4, 4, 5, 6, 8, 8, 11, 11, 16, 16, 18, 16, 19, 21, 25, 25, 25, 34, 30, 32, 35, 37, 40, 42, 45, 48, 51, 54, 57, 60, 63, 66, 70, 74, 77, 81],
];

/** Modules left for data + error correction once the function patterns are drawn. */
function rawModules(v) {
  let n = (16 * v + 128) * v + 64;
  if (v >= 2) { const a = Math.floor(v / 7) + 2; n -= (25 * a - 10) * a - 55; if (v >= 7) n -= 36; }
  return n;
}
const rawCodewords = (v) => Math.floor(rawModules(v) / 8);
export const dataCodewords = (v, e) => rawCodewords(v) - EC_PER_BLOCK[e][v] * BLOCKS[e][v];
const countBits = (v) => (v < 10 ? 8 : 16); // byte mode
/** Longest UTF-8 byte string that fits a version / level in byte mode. */
export const capacity = (v, e) => Math.floor((dataCodewords(v, e) * 8 - 4 - countBits(v)) / 8);

// ---------------------------------------------------------------- GF(256), polynomial 0x11D
const EXP = new Uint8Array(512), LOG = new Uint8Array(256);
for (let i = 0, x = 1; i < 255; i++) { EXP[i] = x; LOG[x] = i; x <<= 1; if (x & 0x100) x ^= 0x11d; }
for (let i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
const mul = (a, b) => (a && b ? EXP[LOG[a] + LOG[b]] : 0);
const div = (a, b) => (a ? EXP[(LOG[a] + 255 - LOG[b]) % 255] : 0);

const divisors = new Map();
function divisor(n) { // generator polynomial (x − α⁰)…(x − αⁿ⁻¹), highest degree first, leading 1 dropped
  if (divisors.has(n)) return divisors.get(n);
  const r = new Uint8Array(n); r[n - 1] = 1;
  for (let i = 0, root = 1; i < n; i++) {
    for (let j = 0; j < n; j++) { r[j] = mul(r[j], root); if (j + 1 < n) r[j] ^= r[j + 1]; }
    root = mul(root, 2);
  }
  divisors.set(n, r);
  return r;
}
function remainder(data, n) {
  const d = divisor(n), r = new Uint8Array(n);
  for (const b of data) {
    const f = b ^ r[0];
    r.copyWithin(0, 1); r[n - 1] = 0;
    for (let i = 0; i < n; i++) r[i] ^= mul(d[i], f);
  }
  return r;
}

/** data followed by its n Reed–Solomon check bytes (as stored in one QR block). */
export const rsEncode = (data, n) => Uint8Array.from([...data, ...remainder(data, n)]);

// ---------------------------------------------------------------- matrix layout (shared by the encoder and the decoder)
export function alignmentPositions(v) {
  if (v === 1) return [];
  const n = Math.floor(v / 7) + 2, step = Math.floor((v * 8 + n * 3 + 5) / (n * 4 - 4)) * 2, size = v * 4 + 17;
  const out = [6];
  for (let p = size - 7; out.length < n; p -= step) out.splice(1, 0, p);
  return out;
}
const MASKS = [
  (x, y) => (x + y) % 2 === 0, (x, y) => y % 2 === 0, (x) => x % 3 === 0, (x, y) => (x + y) % 3 === 0,
  (x, y) => (Math.floor(x / 3) + Math.floor(y / 2)) % 2 === 0, (x, y) => ((x * y) % 2) + ((x * y) % 3) === 0,
  (x, y) => (((x * y) % 2) + ((x * y) % 3)) % 2 === 0, (x, y) => (((x + y) % 2) + ((x * y) % 3)) % 2 === 0,
];
function formatBits(e, mask) {
  const data = (FORMAT_ECC[e] << 3) | mask;
  let r = data;
  for (let i = 0; i < 10; i++) r = (r << 1) ^ ((r >>> 9) * 0x537);
  return ((data << 10) | r) ^ 0x5412;
}
function versionBits(v) {
  let r = v;
  for (let i = 0; i < 12; i++) r = (r << 1) ^ ((r >>> 11) * 0x1f25);
  return (v << 12) | r;
}
const bit = (x, i) => ((x >>> i) & 1) !== 0;

class Grid {
  constructor(v) { this.v = v; this.size = v * 4 + 17; this.m = new Uint8Array(this.size ** 2); this.fn = new Uint8Array(this.size ** 2); }
  get(x, y) { return this.m[y * this.size + x] === 1; }
  set(x, y, on) { this.m[y * this.size + x] = on ? 1 : 0; }
  setFn(x, y, on) { this.set(x, y, on); this.fn[y * this.size + x] = 1; }
  isFn(x, y) { return this.fn[y * this.size + x] === 1; }
  functionPatterns() {
    const s = this.size;
    for (let i = 0; i < s; i++) { this.setFn(6, i, i % 2 === 0); this.setFn(i, 6, i % 2 === 0); }
    for (const [cx, cy] of [[3, 3], [s - 4, 3], [3, s - 4]]) {
      for (let dy = -4; dy <= 4; dy++) for (let dx = -4; dx <= 4; dx++) {
        const d = Math.max(Math.abs(dx), Math.abs(dy)), x = cx + dx, y = cy + dy;
        if (x >= 0 && x < s && y >= 0 && y < s) this.setFn(x, y, d !== 2 && d !== 4);
      }
    }
    const al = alignmentPositions(this.v), n = al.length;
    for (let i = 0; i < n; i++) for (let j = 0; j < n; j++) {
      if ((i === 0 && j === 0) || (i === 0 && j === n - 1) || (i === n - 1 && j === 0)) continue;
      for (let dy = -2; dy <= 2; dy++) for (let dx = -2; dx <= 2; dx++) this.setFn(al[i] + dx, al[j] + dy, Math.max(Math.abs(dx), Math.abs(dy)) !== 1);
    }
    this.format(0); // reserve the format areas (real bits are drawn after the mask is chosen)
    if (this.v >= 7) {
      const b = versionBits(this.v);
      for (let i = 0; i < 18; i++) { const a = s - 11 + (i % 3), c = Math.floor(i / 3); this.setFn(a, c, bit(b, i)); this.setFn(c, a, bit(b, i)); }
    }
  }
  format(bits) {
    const s = this.size;
    for (let i = 0; i <= 5; i++) this.setFn(8, i, bit(bits, i));
    this.setFn(8, 7, bit(bits, 6)); this.setFn(8, 8, bit(bits, 7)); this.setFn(7, 8, bit(bits, 8));
    for (let i = 9; i < 15; i++) this.setFn(14 - i, 8, bit(bits, i));
    for (let i = 0; i < 8; i++) this.setFn(s - 1 - i, 8, bit(bits, i));
    for (let i = 8; i < 15; i++) this.setFn(8, s - 15 + i, bit(bits, i));
    this.setFn(8, s - 8, true); // the dark module
  }
  /** The data modules in placement order (two-column zigzag from the bottom right). */
  *dataCells() {
    const s = this.size;
    for (let right = s - 1; right >= 1; right -= 2) {
      if (right === 6) right = 5;
      for (let vert = 0; vert < s; vert++) for (let j = 0; j < 2; j++) {
        const x = right - j, up = ((right + 1) & 2) === 0, y = up ? s - 1 - vert : vert;
        if (!this.isFn(x, y)) yield [x, y];
      }
    }
  }
  applyMask(k) { const f = MASKS[k]; for (const [x, y] of this.dataCells()) if (f(x, y)) this.m[y * this.size + x] ^= 1; }
  penalty() {
    const s = this.size, m = this.m;
    let p = 0, dark = 0;
    const line = (get) => { // runs of 5+ and finder-like 1:1:3:1:1 patterns with 4 light modules on one side
      let run = 0, prev = -1;
      const row = new Uint8Array(s);
      for (let i = 0; i < s; i++) { const c = get(i); row[i] = c; if (c === prev) { run++; if (run === 5) p += 3; else if (run > 5) p++; } else { run = 1; prev = c; } }
      for (let i = 0; i + 7 <= s; i++) {
        if (!(row[i] && !row[i + 1] && row[i + 2] && row[i + 3] && row[i + 4] && !row[i + 5] && row[i + 6])) continue;
        const lightRun = (a, b) => { for (let k = a; k < b; k++) if (k >= 0 && k < s && row[k]) return false; return true; };
        if (lightRun(i - 4, i) || lightRun(i + 7, i + 11)) p += 40;
      }
    };
    for (let y = 0; y < s; y++) line((x) => m[y * s + x]);
    for (let x = 0; x < s; x++) line((y) => m[y * s + x]);
    for (let y = 0; y < s - 1; y++) for (let x = 0; x < s - 1; x++) {
      const c = m[y * s + x];
      if (c === m[y * s + x + 1] && c === m[(y + 1) * s + x] && c === m[(y + 1) * s + x + 1]) p += 3;
    }
    for (let i = 0; i < m.length; i++) dark += m[i];
    const total = s * s;
    return p + (Math.ceil(Math.abs(dark * 20 - total * 10) / total) - 1) * 10;
  }
}

/** Block structure of a version / level: [data length per block…] in interleaving order. */
function blockLayout(v, e) {
  const n = BLOCKS[e][v], ec = EC_PER_BLOCK[e][v], raw = rawCodewords(v);
  const short = n - (raw % n), shortLen = Math.floor(raw / n);
  return { n, ec, short, shortData: shortLen - ec };
}

/**
 * Encode text (UTF-8, byte mode) or bytes. Picks the smallest version that fits at the asked level.
 * opts: { ecc: 'L'|'M'|'Q'|'H', minVersion, maxVersion, mask (0–7, default: lowest penalty) }
 * → { version, ecc, mask, size, modules: Uint8Array (1 = dark, row-major), get(x, y) }
 */
export function encode(input, { ecc = 'M', minVersion = 1, maxVersion = 40, mask = -1 } = {}) {
  const bytes = typeof input === 'string' ? new TextEncoder().encode(input) : Uint8Array.from(input);
  const e = ECC[ecc];
  if (e === undefined) throw new RangeError('nível de correção inválido');
  let v = Math.max(1, minVersion);
  while (bytes.length > capacity(v, e)) { if (++v > Math.min(40, maxVersion)) throw new RangeError('texto longo demais para um QR'); }
  // bit stream: mode 0100, length, bytes, terminator, padding
  const cap = dataCodewords(v, e) * 8, bits = [];
  const push = (val, len) => { for (let i = len - 1; i >= 0; i--) bits.push((val >>> i) & 1); };
  push(4, 4); push(bytes.length, countBits(v));
  for (const b of bytes) push(b, 8);
  push(0, Math.min(4, cap - bits.length));
  push(0, (8 - (bits.length % 8)) % 8);
  for (let pad = 0xec; bits.length < cap; pad ^= 0xec ^ 0x11) push(pad, 8);
  const data = new Uint8Array(cap / 8);
  for (let i = 0; i < bits.length; i++) data[i >>> 3] |= bits[i] << (7 - (i & 7));
  // error correction, interleaved
  const L = blockLayout(v, e), blocks = [];
  for (let i = 0, k = 0; i < L.n; i++) {
    const len = L.shortData + (i < L.short ? 0 : 1), d = data.subarray(k, k + len);
    k += len;
    blocks.push({ d, ec: remainder(d, L.ec) });
  }
  const out = [];
  for (let i = 0; i <= L.shortData; i++) for (const b of blocks) if (i < b.d.length) out.push(b.d[i]);
  for (let i = 0; i < L.ec; i++) for (const b of blocks) out.push(b.ec[i]);
  // draw, then pick the mask
  const g = new Grid(v);
  g.functionPatterns();
  let i = 0;
  for (const [x, y] of g.dataCells()) { g.set(x, y, i < out.length * 8 && bit(out[i >>> 3], 7 - (i & 7))); i++; }
  let best = mask;
  if (best < 0) {
    let low = Infinity;
    for (let k = 0; k < 8; k++) {
      g.applyMask(k); g.format(formatBits(e, k));
      const p = g.penalty();
      if (p < low) { low = p; best = k; }
      g.applyMask(k);
    }
  }
  g.applyMask(best); g.format(formatBits(e, best));
  const size = g.size, modules = g.m;
  return { version: v, ecc: Object.keys(ECC)[e], mask: best, size, modules, get: (x, y) => x >= 0 && y >= 0 && x < size && y < size && modules[y * size + x] === 1 };
}

/** Is this module part of a finder pattern, its separator, or the timing / alignment / format / version areas? */
export function isFunctionModule(version, x, y) {
  const g = fnGrid(version);
  return g.isFn(x, y);
}
const fnGrids = new Map();
function fnGrid(v) { if (!fnGrids.has(v)) { const g = new Grid(v); g.functionPatterns(); fnGrids.set(v, g); } return fnGrids.get(v); }

// ---------------------------------------------------------------- decoding a sampled matrix
const FORMATS = []; // every valid 15-bit format word → [eccIndex, mask]
for (let e = 0; e < 4; e++) for (let k = 0; k < 8; k++) FORMATS.push([formatBits(e, k), e, k]);
const popcount = (x) => { let n = 0; while (x) { n += x & 1; x >>>= 1; } return n; };

/** Nearest valid version word (versions 7–40) to the two version blocks; null when too damaged. */
export function readVersion(get, size) {
  if (size < 45) return null;
  let a = 0, b = 0;
  for (let i = 17; i >= 0; i--) {
    const p = size - 11 + (i % 3), q = Math.floor(i / 3);
    a = (a << 1) | (get(p, q) ? 1 : 0); b = (b << 1) | (get(q, p) ? 1 : 0);
  }
  let best = null, bestD = 4;
  for (let v = 7; v <= 40; v++) {
    const w = versionBits(v), d = Math.min(popcount(w ^ a), popcount(w ^ b));
    if (d < bestD) { bestD = d; best = v; }
  }
  return best;
}
function readFormat(get, size) {
  let a = 0, b = 0;
  const A = [], B = [];
  for (let i = 0; i <= 5; i++) A.push([8, i]);
  A.push([8, 7], [8, 8], [7, 8]);
  for (let i = 9; i < 15; i++) A.push([14 - i, 8]);
  for (let i = 0; i < 8; i++) B.push([size - 1 - i, 8]);
  for (let i = 8; i < 15; i++) B.push([8, size - 15 + i]);
  A.forEach(([x, y], i) => { if (get(x, y)) a |= 1 << i; });
  B.forEach(([x, y], i) => { if (get(x, y)) b |= 1 << i; });
  let best = null, bestD = 4;
  for (const [w, e, k] of FORMATS) {
    const d = Math.min(popcount(w ^ a), popcount(w ^ b));
    if (d < bestD) { bestD = d; best = { e, mask: k }; }
  }
  return best;
}

/** Reed–Solomon (Berlekamp–Massey + Chien + Forney). Corrects `block` in place; false when it can't. */
export function rsCorrect(block, ecLen) {
  const n = block.length, S = new Uint8Array(ecLen);
  let clean = true;
  for (let j = 0; j < ecLen; j++) {
    const a = EXP[j];
    let s = 0;
    for (let i = 0; i < n; i++) s = mul(s, a) ^ block[i];
    S[j] = s; if (s) clean = false;
  }
  if (clean) return true;
  // Berlekamp–Massey → error locator Λ (lowest degree first)
  let C = [1], B = [1], Ldeg = 0, m = 1, b = 1;
  for (let k = 0; k < ecLen; k++) {
    let d = S[k];
    for (let i = 1; i <= Ldeg; i++) d ^= mul(C[i] ?? 0, S[k - i]);
    if (d === 0) { m++; continue; }
    const coef = div(d, b), T = C.slice(), need = B.length + m;
    while (C.length < need) C.push(0);
    for (let i = 0; i < B.length; i++) C[i + m] ^= mul(coef, B[i]);
    if (2 * Ldeg <= k) { Ldeg = k + 1 - Ldeg; B = T; b = d; m = 1; } else m++;
  }
  C = C.slice(0, Ldeg + 1);
  if (Ldeg * 2 > ecLen) return false;
  // Chien search: byte i sits at power p = n − 1 − i; it is wrong when Λ(α^−p) = 0
  const evalAt = (poly, x) => { let r = 0; for (let i = poly.length - 1; i >= 0; i--) r = mul(r, x) ^ poly[i]; return r; };
  const where = [];
  for (let i = 0; i < n; i++) { const p = n - 1 - i; if (evalAt(C, EXP[(255 - (p % 255)) % 255]) === 0) where.push(i); }
  if (where.length !== Ldeg) return false;
  // Ω = S·Λ mod x^ecLen ; Λ' = formal derivative
  const Om = new Uint8Array(ecLen);
  for (let i = 0; i < ecLen; i++) for (let j = 0; j <= i && j < C.length; j++) Om[i] ^= mul(C[j], S[i - j]);
  const D = []; for (let i = 1; i < C.length; i += 2) { D[i - 1] = C[i]; D[i] = 0; }
  for (const i of where) {
    const p = n - 1 - i, X = EXP[p % 255], Xinv = EXP[(255 - (p % 255)) % 255];
    const den = evalAt(D, Xinv);
    if (!den) return false;
    block[i] ^= mul(X, div(evalAt(Om, Xinv), den));
  }
  for (let j = 0; j < ecLen; j++) { let s = 0; for (let i = 0; i < n; i++) s = mul(s, EXP[j]) ^ block[i]; if (s) return false; }
  return true;
}

const ALNUM = '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:';
/** Parse the data bit stream into bytes (UTF-8 for byte mode; numeric / alphanumeric as ASCII). */
function parseSegments(data, v) {
  let pos = 0;
  const total = data.length * 8, out = [];
  const read = (len) => { if (pos + len > total) throw new Error('fim inesperado'); let x = 0; for (let i = 0; i < len; i++, pos++) x = (x << 1) | ((data[pos >>> 3] >>> (7 - (pos & 7))) & 1); return x; };
  const big = v < 10 ? 0 : v < 27 ? 1 : 2;
  while (total - pos >= 4) {
    const mode = read(4);
    if (mode === 0) break;
    if (mode === 4) { let n = read([8, 16, 16][big]); while (n--) out.push(read(8)); }
    else if (mode === 1) {
      let n = read([10, 12, 14][big]);
      while (n >= 3) { const x = read(10); out.push(...String(x).padStart(3, '0').split('').map((c) => c.charCodeAt(0))); n -= 3; }
      if (n === 2) out.push(...String(read(7)).padStart(2, '0').split('').map((c) => c.charCodeAt(0)));
      else if (n === 1) out.push(String(read(4)).charCodeAt(0));
    } else if (mode === 2) {
      let n = read([9, 11, 13][big]);
      while (n >= 2) { const x = read(11); out.push(ALNUM.charCodeAt(Math.floor(x / 45)), ALNUM.charCodeAt(x % 45)); n -= 2; }
      if (n === 1) out.push(ALNUM.charCodeAt(read(6)));
    } else if (mode === 7) { const f = read(8); if ((f & 0xc0) === 0x80) read(8); else if ((f & 0xe0) === 0xc0) read(16); }
    else if (mode === 3 || mode === 5) read(mode === 3 ? 16 : 0); // structured append header / FNC1: skip
    else throw new Error('modo não suportado');
  }
  return Uint8Array.from(out);
}
export function bytesToText(bytes) {
  try { return new TextDecoder('utf-8', { fatal: true }).decode(bytes); }
  catch { return String.fromCharCode(...bytes); } // ISO-8859-1, the QR default
}

/**
 * Decode a sampled module matrix. get(x, y) → dark?  Returns { text, bytes, version, ecc, mask } or null.
 */
export function decodeMatrix(get, size) {
  const v = (size - 17) / 4;
  if (!Number.isInteger(v) || v < 1 || v > 40) return null;
  const f = readFormat(get, size);
  if (!f) return null;
  const g = fnGrid(v), mk = MASKS[f.mask];
  const raw = new Uint8Array(rawCodewords(v));
  let i = 0;
  for (const [x, y] of g.dataCells()) {
    if (i >= raw.length * 8) break;
    if (get(x, y) !== mk(x, y)) raw[i >>> 3] |= 1 << (7 - (i & 7));
    i++;
  }
  const L = blockLayout(v, f.e), blocks = [];
  for (let b = 0; b < L.n; b++) blocks.push(new Uint8Array(L.shortData + (b < L.short ? 0 : 1) + L.ec));
  let k = 0;
  for (let p = 0; p <= L.shortData; p++) for (const bl of blocks) if (p < bl.length - L.ec) bl[p] = raw[k++];
  for (let p = 0; p < L.ec; p++) for (const bl of blocks) bl[bl.length - L.ec + p] = raw[k++];
  const data = [];
  for (const bl of blocks) { if (!rsCorrect(bl, L.ec)) return null; data.push(...bl.subarray(0, bl.length - L.ec)); }
  try {
    const bytes = parseSegments(Uint8Array.from(data), v);
    return { text: bytesToText(bytes), bytes, version: v, ecc: Object.keys(ECC)[f.e], mask: f.mask };
  } catch { return null; }
}

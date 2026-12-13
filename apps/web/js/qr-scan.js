// Find and read a QR code in an image (a PNG the user picked, a camera frame). Pure: takes RGBA pixels, no DOM.
// Steps: luminance → binarize (local blocks, then a global threshold as a second try) → finder patterns
// (1:1:3:1:1 runs, cross-checked) → the best right-angled triple → alignment pattern → perspective sampling →
// qr.js decodeMatrix. Built for screens, prints and phone photos of either; inverted codes are tried too.
import { decodeMatrix, readVersion } from './qr.js';

// ---------------------------------------------------------------- binarization
function luminance(rgba, w, h) {
  const L = new Uint8Array(w * h);
  for (let i = 0, j = 0; i < L.length; i++, j += 4) {
    const a = rgba[j + 3] / 255; // transparent pixels read as white paper
    L[i] = Math.round((0.299 * rgba[j] + 0.587 * rgba[j + 1] + 0.114 * rgba[j + 2]) * a + 255 * (1 - a));
  }
  return L;
}
/** Local thresholds on 8 × 8 blocks, averaged over 5 × 5 neighbourhoods (uneven light, phone photos). */
function binarizeLocal(L, w, h) {
  const B = 8, bw = Math.ceil(w / B), bh = Math.ceil(h / B), avg = new Float32Array(bw * bh);
  for (let by = 0; by < bh; by++) for (let bx = 0; bx < bw; bx++) {
    let sum = 0, n = 0, min = 255, max = 0;
    for (let y = by * B; y < Math.min(h, by * B + B); y++) for (let x = bx * B; x < Math.min(w, bx * B + B); x++) {
      const v = L[y * w + x]; sum += v; n++; if (v < min) min = v; if (v > max) max = v;
    }
    let a = sum / n;
    if (max - min <= 24) { // flat block: assume background unless a neighbour says it is inside something dark
      a = min / 2;
      if (by > 0 && bx > 0) { const nb = (avg[(by - 1) * bw + bx] + 2 * avg[by * bw + bx - 1] + avg[(by - 1) * bw + bx - 1]) / 4; if (min < nb) a = nb; }
    }
    avg[by * bw + bx] = a;
  }
  const out = new Uint8Array(w * h);
  for (let by = 0; by < bh; by++) for (let bx = 0; bx < bw; bx++) {
    let s = 0, n = 0;
    for (let dy = -2; dy <= 2; dy++) for (let dx = -2; dx <= 2; dx++) {
      const x = Math.min(bw - 1, Math.max(0, bx + dx)), y = Math.min(bh - 1, Math.max(0, by + dy)); s += avg[y * bw + x]; n++;
    }
    const t = s / n;
    for (let y = by * B; y < Math.min(h, by * B + B); y++) for (let x = bx * B; x < Math.min(w, bx * B + B); x++) out[y * w + x] = L[y * w + x] <= t ? 1 : 0;
  }
  return out;
}
/** One threshold for the whole image (Otsu): clean screenshots and exported cards. */
function binarizeGlobal(L) {
  const hist = new Float64Array(256);
  for (const v of L) hist[v]++;
  let sum = 0; for (let i = 0; i < 256; i++) sum += i * hist[i];
  let wB = 0, sB = 0, best = 0, t = 127;
  for (let i = 0; i < 256; i++) {
    wB += hist[i]; if (!wB) continue;
    const wF = L.length - wB; if (!wF) break;
    sB += i * hist[i];
    const between = wB * wF * (sB / wB - (sum - sB) / wF) ** 2;
    if (between > best) { best = between; t = i; }
  }
  const out = new Uint8Array(L.length);
  for (let i = 0; i < L.length; i++) out[i] = L[i] <= t ? 1 : 0;
  return out;
}

// ---------------------------------------------------------------- finder patterns
const ratioOk = (s) => {
  const total = s[0] + s[1] + s[2] + s[3] + s[4];
  if (total < 7 || s.some((x) => x === 0)) return false;
  const m = total / 7, v = m / 2;
  return Math.abs(m - s[0]) < v && Math.abs(m - s[1]) < v && Math.abs(3 * m - s[2]) < 3 * v && Math.abs(m - s[3]) < v && Math.abs(m - s[4]) < v;
};
function crossCheck(img, w, h, cx, cy, dx, dy, maxCount, origTotal) {
  cx = Math.floor(cx); cy = Math.floor(cy);
  const at = (k) => { const x = cx + dx * k, y = cy + dy * k; return x >= 0 && y >= 0 && x < w && y < h ? img[y * w + x] : -1; };
  const s = [0, 0, 0, 0, 0];
  let k = 0;
  while (at(k) === 1) { s[2]++; k--; }
  if (at(k) === -1) return null;
  while (at(k) === 0 && s[1] <= maxCount) { s[1]++; k--; }
  if (at(k) === -1 || s[1] > maxCount) return null;
  while (at(k) === 1 && s[0] <= maxCount) { s[0]++; k--; }
  if (s[0] > maxCount) return null;
  k = 1;
  while (at(k) === 1) { s[2]++; k++; }
  if (at(k) === -1) return null;
  while (at(k) === 0 && s[3] < maxCount) { s[3]++; k++; }
  if (at(k) === -1 || s[3] >= maxCount) return null;
  while (at(k) === 1 && s[4] < maxCount) { s[4]++; k++; }
  if (s[4] >= maxCount) return null;
  const total = s.reduce((a, b) => a + b, 0);
  if (5 * Math.abs(total - origTotal) >= 2 * origTotal || !ratioOk(s)) return null;
  const c = k - s[4] - s[3] - s[2] / 2; // run centre, in pixels from the start (continuous coordinates)
  return { at: (dx ? cx : cy) + c, total };
}
function findFinders(img, w, h) {
  const found = [];
  const add = (x, y, size) => {
    for (const f of found) if (Math.abs(f.x - x) <= f.size && Math.abs(f.y - y) <= f.size && Math.abs(f.size - size) <= Math.max(1, f.size * 0.5)) {
      const n = f.n + 1; f.x = (f.x * f.n + x) / n; f.y = (f.y * f.n + y) / n; f.size = (f.size * f.n + size) / n; f.n = n; return;
    }
    found.push({ x, y, size, n: 1 });
  };
  const step = h > 1200 ? 2 : 1;
  for (let y = 0; y < h; y += step) {
    const s = [0, 0, 0, 0, 0];
    let st = 0;
    for (let x = 0; x <= w; x++) {
      const p = x < w ? img[y * w + x] : 0;
      if (p === 1) { if (st % 2 === 1) st++; s[st]++; continue; }
      if (st % 2 === 0) {
        if (st === 4) {
          if (ratioOk(s)) {
            const total = s[0] + s[1] + s[2] + s[3] + s[4], cx = x - s[4] - s[3] - s[2] / 2;
            const v = crossCheck(img, w, h, cx, y + 0.5, 0, 1, s[2], total);
            if (v) {
              const cy = v.at, hz = crossCheck(img, w, h, cx, cy, 1, 0, s[2], total);
              if (hz) add(hz.at, cy, (v.total + hz.total) / 14);
            }
            s[0] = s[2]; s[1] = s[3]; s[2] = s[4]; s[3] = 1; s[4] = 0; st = 3;
          } else { s[0] = s[2]; s[1] = s[3]; s[2] = s[4]; s[3] = 1; s[4] = 0; st = 3; }
        } else { st++; s[st]++; }
      } else s[st]++;
    }
  }
  return found;
}
const dist = (a, b) => Math.hypot(a.x - b.x, a.y - b.y);
/** The triples most likely to be one code's three finders, best first, as [topLeft, topRight, bottomLeft]. */
function triples(found) {
  const c = found.filter((f) => f.n >= 2).sort((a, b) => b.n - a.n).slice(0, 12);
  const out = [];
  for (let i = 0; i < c.length; i++) for (let j = i + 1; j < c.length; j++) for (let k = j + 1; k < c.length; k++) {
    const p = [c[i], c[j], c[k]], sizes = p.map((f) => f.size), ms = (sizes[0] + sizes[1] + sizes[2]) / 3;
    if (Math.max(...sizes) / Math.min(...sizes) > 1.6) continue;
    const d = [dist(p[1], p[2]), dist(p[0], p[2]), dist(p[0], p[1])]; // side opposite each point
    const tl = d.indexOf(Math.max(...d)), [a, b] = [0, 1, 2].filter((x) => x !== tl);
    const legs = [d[a], d[b]], hyp = d[tl];
    if (Math.min(...legs) < ms * 8) continue; // finders can't be closer than in a version 1 code
    const iso = Math.abs(legs[0] - legs[1]) / Math.max(...legs), right = Math.abs(hyp - Math.hypot(legs[0], legs[1])) / hyp;
    if (iso > 0.5 || right > 0.15) continue;
    let [A, B, C] = [p[a], p[tl], p[b]];
    if ((C.x - B.x) * (A.y - B.y) - (C.y - B.y) * (A.x - B.x) < 0) [A, C] = [C, A];
    const sizeVar = (Math.max(...sizes) - Math.min(...sizes)) / ms;
    // the runs were measured along rows and columns: a code turned by θ shows its finders 1 / cos θ wider
    const th = Math.atan2(C.y - B.y, C.x - B.x), fold = Math.max(Math.abs(Math.cos(th)), Math.abs(Math.sin(th)));
    out.push({ tl: B, tr: C, bl: A, ms: ms * fold, cost: iso + right * 2 + sizeVar });
  }
  return out.sort((x, y) => x.cost - y.cost).slice(0, 4);
}

// ---------------------------------------------------------------- perspective
function squareToQuad(x0, y0, x1, y1, x2, y2, x3, y3) { // (0,0) (1,0) (1,1) (0,1) → the four points
  const dx3 = x0 - x1 + x2 - x3, dy3 = y0 - y1 + y2 - y3;
  if (Math.abs(dx3) < 1e-9 && Math.abs(dy3) < 1e-9) return [[x1 - x0, x2 - x1, x0], [y1 - y0, y2 - y1, y0], [0, 0, 1]];
  const dx1 = x1 - x2, dx2 = x3 - x2, dy1 = y1 - y2, dy2 = y3 - y2, den = dx1 * dy2 - dx2 * dy1;
  const g = (dx3 * dy2 - dx2 * dy3) / den, hh = (dx1 * dy3 - dx3 * dy1) / den;
  return [[x1 - x0 + g * x1, x3 - x0 + hh * x3, x0], [y1 - y0 + g * y1, y3 - y0 + hh * y3, y0], [g, hh, 1]];
}
const mmul = (A, B) => A.map((r) => [0, 1, 2].map((j) => r[0] * B[0][j] + r[1] * B[1][j] + r[2] * B[2][j]));
function inv3(m) {
  const [[a, b, c], [d, e, f], [g, h, i]] = m;
  return [[e * i - f * h, c * h - b * i, b * f - c * e], [f * g - d * i, a * i - c * g, c * d - a * f], [d * h - e * g, b * g - a * h, a * e - b * d]];
}
/** Homography taking module coordinates to image pixels, from four matching point pairs. */
function homography(src, dst) {
  const S = squareToQuad(...src.flat()), D = squareToQuad(...dst.flat());
  const M = mmul(D, inv3(S));
  return (x, y) => { const z = M[2][0] * x + M[2][1] * y + M[2][2]; return [(M[0][0] * x + M[0][1] * y + M[0][2]) / z, (M[1][0] * x + M[1][1] * y + M[1][2]) / z]; };
}

/** Best alignment-pattern centre near (ex, ey); u / v are one module along the code's x / y axes. */
function findAlignment(img, w, h, ex, ey, u, v, radius) {
  const px = (x, y) => { const X = Math.floor(x), Y = Math.floor(y); return X >= 0 && Y >= 0 && X < w && Y < h ? img[Y * w + X] : 0; };
  let best = null, bestScore = 0;
  for (let j = -radius; j <= radius; j += 0.25) for (let i = -radius; i <= radius; i += 0.25) {
    const cx = ex + u[0] * i + v[0] * j, cy = ey + u[1] * i + v[1] * j;
    let score = 0;
    for (let b = -2; b <= 2; b++) for (let a = -2; a <= 2; a++) {
      const want = Math.max(Math.abs(a), Math.abs(b)) !== 1 ? 1 : 0;
      if (px(cx + u[0] * a + v[0] * b, cy + u[1] * a + v[1] * b) === want) score++;
    }
    const near = score - Math.hypot(i, j) * 0.01;
    if (near > bestScore) { bestScore = near; best = { x: cx, y: cy, score }; }
  }
  return best && best.score >= 23 ? best : null;
}

function sample(img, w, h, map, dim) {
  const m = new Uint8Array(dim * dim);
  for (let y = 0; y < dim; y++) for (let x = 0; x < dim; x++) {
    const [px, py] = map(x + 0.5, y + 0.5), X = Math.floor(px), Y = Math.floor(py);
    m[y * dim + x] = X >= 0 && Y >= 0 && X < w && Y < h ? img[Y * w + X] : 0;
  }
  return m;
}

function tryTriple(img, w, h, t) {
  const { tl, tr, bl } = t;
  const est = Math.round((dist(tl, tr) + dist(tl, bl)) / 2 / t.ms) + 7;
  const dims = [];
  const base = est % 4 === 1 ? est : est % 4 === 0 ? est + 1 : est % 4 === 2 ? est - 1 : est + 2;
  for (const d of [base, base - 4, base + 4, base - 8, base + 8, base - 12, base + 12]) if (d >= 21 && d <= 177 && !dims.includes(d)) dims.push(d);
  const seen = new Set();
  for (let di = 0; di < dims.length; di++) {
    const dim = dims[di];
    if (seen.has(dim)) continue;
    seen.add(dim);
    const n = dim - 7; // modules between finder centres
    const u = [(tr.x - tl.x) / n, (tr.y - tl.y) / n], v = [(bl.x - tl.x) / n, (bl.y - tl.y) / n];
    const brx = tr.x + bl.x - tl.x, bry = tr.y + bl.y - tl.y; // where the 4th finder would be
    const maps = [];
    if (dim > 21) {
      const k = (n - 3) / n, ex = tl.x + (brx - tl.x) * k, ey = tl.y + (bry - tl.y) * k;
      for (const r of [4, 8, 16]) {
        if (r > 4 && r > n / 4) break;
        const al = findAlignment(img, w, h, ex, ey, u, v, r);
        if (al) { maps.push(homography([[3.5, 3.5], [dim - 3.5, 3.5], [dim - 6.5, dim - 6.5], [3.5, dim - 3.5]], [[tl.x, tl.y], [tr.x, tr.y], [al.x, al.y], [bl.x, bl.y]])); break; }
      }
    }
    maps.push(homography([[3.5, 3.5], [dim - 3.5, 3.5], [dim - 3.5, dim - 3.5], [3.5, dim - 3.5]], [[tl.x, tl.y], [tr.x, tr.y], [brx, bry], [bl.x, bl.y]]));
    for (const map of maps) {
      const m = sample(img, w, h, map, dim);
      const get = (x, y) => m[y * dim + x] === 1;
      const r = decodeMatrix(get, dim) ?? decodeMatrix((x, y) => get(y, x), dim); // mirrored codes too
      if (r) return { ...r, points: { topLeft: tl, topRight: tr, bottomLeft: bl } };
      // the version blocks say how big the code really is (from version 7 up)
      const ver = dim >= 45 ? readVersion(get, dim) : null;
      if (ver && 17 + ver * 4 !== dim && !seen.has(17 + ver * 4)) dims.splice(di + 1, 0, 17 + ver * 4);
    }
  }
  return null;
}

/**
 * Look for a QR code in RGBA pixels (ImageData.data). → { text, bytes, version, ecc, points } or null.
 */
export function scan(rgba, width, height) {
  const L = luminance(rgba, width, height);
  for (const bin of [binarizeLocal, binarizeGlobal]) {
    const img = bin(L, width, height);
    for (const inverted of [false, true]) {
      if (inverted) for (let i = 0; i < img.length; i++) img[i] ^= 1;
      for (const t of triples(findFinders(img, width, height))) {
        const r = tryTriple(img, width, height, t);
        if (r) return r;
      }
    }
  }
  return null;
}

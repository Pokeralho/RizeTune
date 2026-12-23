// Extensions: the pure, DOM-free half (manifest parsing, permission checks, message validation, the sandbox document).
// Unit tests: infra/tests/extensions.test.mjs (`node --test "infra/tests/*.test.mjs"`). The browser half lives in extensions.js.

export const API_VERSION = 1;
export const MAX_FILE_BYTES = 2 * 1024 * 1024;
export const TYPES = ['visualizer', 'panel'];
/** Every permission an extension can ask for. Reading the song, the lyrics line and the audio needs none. */
export const PERMISSIONS = {
  'player.control': 'Pode controlar o player (tocar, pausar, pular e avançar a música)',
};
export const COMMANDS = ['play', 'pause', 'toggle', 'next', 'prev', 'seek'];
export const TYPE_LABEL = { visualizer: 'Visualizador', panel: 'Painel' };

/** Policy written as the first element of every extension document. No network of any kind, no frames, no workers,
 *  no forms; inline script and style only; images and fonts only from data: / blob: made inside the extension. */
export const CSP = [
  "default-src 'none'", "script-src 'unsafe-inline'", "style-src 'unsafe-inline'", 'img-src data: blob:', 'font-src data:',
  "media-src 'none'", "connect-src 'none'", "frame-src 'none'", "child-src 'none'", "worker-src 'none'", "object-src 'none'",
  "manifest-src 'none'", "form-action 'none'", "base-uri 'none'",
].join('; ');

const ID_RE = /^[a-z0-9](?:[a-z0-9-]{0,38}[a-z0-9])?$/;
const VERSION_RE = /^\d{1,4}\.\d{1,4}\.\d{1,4}$/;
const CTRL_RE = /[\u0000-\u001f\u007f-\u009f​-‏‪-‮⁦-⁩]/g; // control + bidi overrides

const ENTITIES = { amp: '&', quot: '"', apos: "'", lt: '<', gt: '>', '#39': "'", '#34': '"' };
const decode = (s) => s.replace(/&(amp|quot|apos|lt|gt|#39|#34);/g, (_, k) => ENTITIES[k]);
const clean = (v, max) => (typeof v === 'string' ? v.replace(CTRL_RE, '').replace(/\s+/g, ' ').trim().slice(0, max) : '');

/** Find `<meta name="rizetune-extension" content='{…}'>` (attributes in any order, either quote) and validate it. */
export function parseManifest(html) {
  if (typeof html !== 'string' || !html.length) return { ok: false, errors: ['Arquivo vazio.'] };
  if (html.length > MAX_FILE_BYTES) return { ok: false, errors: ['Arquivo grande demais (máximo 2 MB).'] };
  for (const [tag] of html.matchAll(/<meta\b[^>]*>/gi)) {
    const attrs = {};
    for (const m of tag.matchAll(/([a-z-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')/gi)) attrs[m[1].toLowerCase()] = m[2] ?? m[3];
    if (attrs.name !== 'rizetune-extension') continue;
    let obj;
    try { obj = JSON.parse(decode(attrs.content ?? '')); } catch { return { ok: false, errors: ['A descrição da extensão (meta rizetune-extension) não é um JSON válido.'] }; }
    return validateManifest(obj);
  }
  return { ok: false, errors: ['Não é uma extensão do RizeTune: falta <meta name="rizetune-extension">.'] };
}

/** Normalize a manifest object. Unknown permissions are an error (never silently dropped). */
export function validateManifest(obj) {
  const errors = [];
  if (!obj || typeof obj !== 'object' || Array.isArray(obj)) return { ok: false, errors: ['Manifesto inválido.'] };
  const id = typeof obj.id === 'string' ? obj.id.trim().toLowerCase() : '';
  if (!ID_RE.test(id)) errors.push('id: use de 1 a 40 letras minúsculas, números e hífens.');
  const name = clean(obj.name, 40);
  if (!name) errors.push('name: obrigatório.');
  const version = typeof obj.version === 'string' ? obj.version.trim() : '';
  if (!VERSION_RE.test(version)) errors.push('version: use o formato 1.0.0.');
  if (!TYPES.includes(obj.type)) errors.push('type: "visualizer" ou "panel".');
  const author = clean(obj.author, 60);
  if (!author) errors.push('author: obrigatório.');
  const perms = obj.permissions ?? [];
  if (!Array.isArray(perms)) errors.push('permissions: precisa ser uma lista.');
  else for (const p of perms) if (!Object.hasOwn(PERMISSIONS, p)) errors.push(`permissions: "${clean(String(p), 40)}" não existe.`);
  const api = obj.api ?? 1;
  if (!Number.isInteger(api) || api < 1 || api > API_VERSION) errors.push(`api: esta versão do RizeTune entende a API ${API_VERSION}.`);
  if (errors.length) return { ok: false, errors };
  return { ok: true, errors, manifest: { id, name, version, type: obj.type, author, description: clean(obj.description, 200), permissions: [...new Set(perms)], api } };
}

export function compareVersions(a, b) {
  const x = a.split('.').map(Number), y = b.split('.').map(Number);
  for (let i = 0; i < 3; i++) if (x[i] !== y[i]) return x[i] < y[i] ? -1 : 1;
  return 0;
}

/** What installing this manifest would do: new | update | same | downgrade | builtin (a built-in id can't be replaced). */
export function installPlan(manifest, installed, builtinIds = []) {
  if (builtinIds.includes(manifest.id)) return 'builtin';
  if (!installed) return 'new';
  const c = compareVersions(manifest.version, installed.version);
  return c > 0 ? 'update' : c === 0 ? 'same' : 'downgrade';
}

/** Plain-language lines for the install confirmation. */
export function describeAccess(manifest) {
  return {
    can: ['Ver a música que está tocando, a letra e o som ao vivo', ...manifest.permissions.map((p) => PERMISSIONS[p])],
    cannot: ['Abrir seus arquivos', 'Usar a internet', 'Ler os dados do app (biblioteca, contas, ajustes)'],
  };
}

/** A permission counts only when the manifest declared it AND the user granted it at install. */
export const hasPermission = (ext, perm) => !!ext && (ext.manifest?.permissions ?? []).includes(perm) && (ext.granted ?? []).includes(perm);

/** Validate an extension → host message. Returns a clean copy, or null (dropped). Never trusts the sender. */
export function sanitizeIncoming(m) {
  if (!m || typeof m !== 'object' || typeof m.type !== 'string') return null;
  switch (m.type) {
    case 'ready': return { type: 'ready' };
    case 'resize': {
      const h = Number(m.height);
      return Number.isFinite(h) ? { type: 'resize', height: Math.round(Math.min(4000, Math.max(48, h))) } : null;
    }
    case 'log': return { type: 'log', text: clean(String(m.text ?? ''), 300) };
    case 'command': {
      if (!COMMANDS.includes(m.command)) return { type: 'command', command: null };
      if (m.command !== 'seek') return { type: 'command', command: m.command };
      const ms = Number(m.positionMs);
      return { type: 'command', command: Number.isFinite(ms) && ms >= 0 ? 'seek' : null, positionMs: Number.isFinite(ms) ? Math.round(Math.max(0, ms)) : 0 };
    }
    default: return null;
  }
}

/** Decide on a command: { ok } or { ok: false, reason: 'invalid' | 'permission' | 'disabled' | 'rate' }. */
export function checkCommand(ext, msg, limiter, now) {
  if (!ext?.enabled) return { ok: false, reason: 'disabled' };
  if (!msg || msg.type !== 'command' || !msg.command) return { ok: false, reason: 'invalid' };
  if (!hasPermission(ext, 'player.control')) return { ok: false, reason: 'permission' };
  if (limiter && !limiter.take(now)) return { ok: false, reason: 'rate' };
  return { ok: true };
}

/** Sliding-window rate limiter (time is passed in, so it is testable). */
export function rateLimiter(max, windowMs) {
  const hits = [];
  return { take(now) { while (hits.length && now - hits[0] >= windowMs) hits.shift(); if (hits.length >= max) return false; hits.push(now); return true; } };
}

/** The extension document: our policy and client first, then the extension's own HTML (its <html>/<head> merge in). */
export function buildSrcdoc(html, client = CLIENT_JS) {
  return '<!doctype html><html><head>'
    + `<meta http-equiv="Content-Security-Policy" content="${CSP}">`
    + '<meta http-equiv="x-dns-prefetch-control" content="off">'
    + `<script>${client}</script>`
    + String(html).replace(/^﻿/, '').replace(/^\s*<!doctype[^>]*>/i, '');
}

/** Turn colors into #rrggbb (extensions get plain hex; the host normalizes CSS colors with a canvas first). */
export function toHex(c) {
  if (typeof c !== 'string') return null;
  let m = /^#([0-9a-f]{3})$/i.exec(c.trim());
  if (m) return '#' + [...m[1]].map((x) => x + x).join('').toLowerCase();
  m = /^#([0-9a-f]{6})([0-9a-f]{2})?$/i.exec(c.trim());
  if (m) return '#' + m[1].toLowerCase();
  m = /^rgba?\(\s*(\d+)[\s,]+(\d+)[\s,]+(\d+)/i.exec(c.trim());
  if (m) return '#' + [m[1], m[2], m[3]].map((x) => Math.min(255, +x).toString(16).padStart(2, '0')).join('');
  return null;
}
/** Relative luminance (WCAG) of a #rrggbb color. */
export function luminance(hex) {
  const v = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255).map((x) => (x <= 0.03928 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4));
  return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2];
}

/** Log-spaced bands from a byte spectrum (0–255 → 0–1). Shared by the client helper and the tests. */
export function bands(freq, n, { min = 30, max = 16000, sampleRate = 48000 } = {}) {
  const out = new Float32Array(n), bins = freq.length, hz = sampleRate / 2 / bins;
  const lo = Math.log(min), hi = Math.log(Math.min(max, sampleRate / 2));
  for (let i = 0; i < n; i++) {
    const a = Math.max(1, Math.floor(Math.exp(lo + (hi - lo) * i / n) / hz));
    const b = Math.max(a + 1, Math.min(bins, Math.floor(Math.exp(lo + (hi - lo) * (i + 1) / n) / hz)));
    let s = 0; for (let j = a; j < b; j++) s = Math.max(s, freq[j]);
    out[i] = s / 255;
  }
  return out;
}

/** The client helper, injected into every extension before its own code: `window.RizeTune`.
 *  It only talks to its parent window, ignores messages from anywhere else (sibling extensions included). */
export const CLIENT_JS = `(() => {
'use strict';
const host = window.parent;
// WebRTC is outside the reach of connect-src: remove it before any extension code runs.
for (const k of ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel', 'RTCRtpSender', 'RTCRtpReceiver', 'RTCIceCandidate', 'RTCSessionDescription']) {
  try { Object.defineProperty(window, k, { value: undefined, writable: false, configurable: false }); } catch (e) {}
}
const subs = new Map();
const S = { api: 0, theme: null, reducedMotion: false, track: null, state: { playing: false, positionMs: 0, durationMs: 0, volume: 1, visible: true }, lyric: '', at: 0, sampleRate: 48000, rhythm: null, lang: 'pt-BR' };
const send = (m) => host.postMessage(m, '*');
const emit = (type, data) => { for (const k of [type, '*']) for (const fn of subs.get(k) || []) { try { fn(data, type); } catch (e) { console.error(e); } } };
addEventListener('message', (e) => {
  if (e.source !== host) return;
  const m = e.data;
  if (!m || typeof m.type !== 'string') return;
  switch (m.type) {
    case 'hello': S.api = m.api; S.theme = m.theme; S.reducedMotion = !!m.reducedMotion; S.lang = m.lang || S.lang; send({ type: 'ready' }); break;
    case 'theme': S.theme = m.theme; S.reducedMotion = !!m.reducedMotion; break;
    case 'track': S.track = m.track; break;
    case 'state': S.state = m.state; S.at = performance.now(); break;
    case 'lyric': S.lyric = m.text || ''; break;
    case 'audio': S.sampleRate = m.sampleRate || S.sampleRate; S.rhythm = m.rhythm || null; break;
  }
  emit(m.type, m.type === 'lyric' ? S.lyric : m.type === 'state' ? S.state : m.type === 'track' ? S.track : m.type === 'theme' ? S.theme : m);
});
const bands = ${bands.toString()};
window.RizeTune = Object.freeze({
  on(type, fn) { (subs.get(type) || subs.set(type, new Set()).get(type)).add(fn); return () => subs.get(type).delete(fn); },
  command(command, positionMs) { send({ type: 'command', command, positionMs }); },
  resize(height) { send({ type: 'resize', height }); },
  log(...a) { send({ type: 'log', text: a.map(String).join(' ') }); },
  get track() { return S.track; }, get state() { return S.state; }, get theme() { return S.theme; },
  get lyric() { return S.lyric; }, get reducedMotion() { return S.reducedMotion; }, get sampleRate() { return S.sampleRate; },
  /** What the song is doing at the moment it is heard: hits, beat, tempo, bands (docs/EXTENSIONS.md). Null before the first sound. */
  get rhythm() { return S.rhythm; }, get lang() { return S.lang; },
  /** Current position, moved forward locally between state messages. */
  position() { const s = S.state; return s.playing ? Math.min(s.durationMs || Infinity, s.positionMs + performance.now() - S.at) : s.positionMs; },
  bands(freq, n, opts) { return bands(freq, n, Object.assign({ sampleRate: S.sampleRate }, opts)); },
  rgba(hex, a) { const n = parseInt(String(hex).slice(1), 16); return 'rgba(' + (n >> 16 & 255) + ',' + (n >> 8 & 255) + ',' + (n & 255) + ',' + a + ')'; },
});
})();`;

// Synthetic tests for the extensions core (manifest, permissions, message validation, sandbox document): `node --test "infra/tests/*.test.mjs"`
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import {
  API_VERSION, CLIENT_JS, CSP, MAX_FILE_BYTES, bands, buildSrcdoc, checkCommand, compareVersions, describeAccess, hasPermission,
  installPlan, luminance, parseManifest, rateLimiter, sanitizeIncoming, toHex, validateManifest,
} from '../../apps/web/js/ext-core.js';

const web = new URL('../../apps/web/', import.meta.url);
const meta = (obj, q = "'") => `<!doctype html><html><head><meta charset="utf-8"><meta name="rizetune-extension" content=${q}${typeof obj === 'string' ? obj : JSON.stringify(obj)}${q}></head><body></body></html>`;
const base = { id: 'meu-viz', name: 'Meu viz', version: '1.2.3', type: 'visualizer', author: 'Fulano', description: 'Um teste', permissions: [] };

// ------------------------------------------------------------------ manifest
test('a valid manifest parses and is normalized', () => {
  const r = parseManifest(meta(base));
  assert.equal(r.ok, true);
  assert.deepEqual(r.manifest, { ...base, api: 1 });
});

test('attribute order and double quotes with entities both work', () => {
  const json = JSON.stringify(base).replace(/"/g, '&quot;');
  const r = parseManifest(`<head><meta content="${json}" name="rizetune-extension"></head>`);
  assert.equal(r.ok, true);
  assert.equal(r.manifest.name, 'Meu viz');
});

test('missing meta, empty file, bad JSON and oversized files are refused', () => {
  assert.equal(parseManifest('<html><body>oi</body></html>').ok, false);
  assert.equal(parseManifest('').ok, false);
  assert.equal(parseManifest(meta('{nope')).ok, false);
  assert.equal(parseManifest(meta(base) + ' '.repeat(MAX_FILE_BYTES)).ok, false);
});

test('ids, versions, types and authors are validated', () => {
  for (const id of ['', 'has space', '-lead', 'trail-', 'x'.repeat(41), '../etc', 'é']) assert.equal(validateManifest({ ...base, id }).ok, false, id);
  for (const id of ['a', 'viz-2', 'k'.repeat(40)]) assert.equal(validateManifest({ ...base, id }).ok, true, id);
  assert.equal(validateManifest({ ...base, id: 'Meu-Viz' }).manifest.id, 'meu-viz');
  assert.equal(validateManifest({ ...base, version: '1.0' }).ok, false);
  assert.equal(validateManifest({ ...base, type: 'theme' }).ok, false);
  assert.equal(validateManifest({ ...base, author: '  ' }).ok, false);
  assert.equal(validateManifest({ ...base, api: API_VERSION + 1 }).ok, false);
  assert.equal(validateManifest(null).ok, false);
  assert.equal(validateManifest([]).ok, false);
});

test('unknown permissions are an error, never silently dropped', () => {
  const r = validateManifest({ ...base, permissions: ['player.control', 'fs.read'] });
  assert.equal(r.ok, false);
  assert.match(r.errors.join(' '), /fs\.read/);
  assert.deepEqual(validateManifest({ ...base, permissions: ['player.control', 'player.control'] }).manifest.permissions, ['player.control']);
});

test('names lose control and bidi characters and are length-capped', () => {
  const r = validateManifest({ ...base, name: 'Ok‮\u0007 nome '.padEnd(80, 'x') });
  assert.equal(r.ok, true);
  assert.ok(!/[‮\u0007]/.test(r.manifest.name));
  assert.equal(r.manifest.name.length, 40);
});

test('the built-in visualizers ship valid manifests and need no permission', () => {
  for (const n of ['rinkaku', 'kakugan', 'espectro', 'osciloscopio']) {
    const r = parseManifest(fs.readFileSync(new URL(`extensions/${n}.html`, web), 'utf8'));
    assert.equal(r.ok, true, `${n}: ${r.errors}`);
    assert.equal(r.manifest.id, n);
    assert.equal(r.manifest.type, 'visualizer');
    assert.deepEqual(r.manifest.permissions, []);
  }
  assert.equal(parseManifest(fs.readFileSync(new URL('ext-probe.html', import.meta.url), 'utf8')).ok, true);
});

// ------------------------------------------------------------------ install + permissions
test('install plans: new, update, same, downgrade, and built-in ids are protected', () => {
  const m = validateManifest(base).manifest;
  assert.equal(installPlan(m, null, ['espectro']), 'new');
  assert.equal(installPlan(m, { version: '1.2.2' }), 'update');
  assert.equal(installPlan(m, { version: '1.2.3' }), 'same');
  assert.equal(installPlan(m, { version: '1.10.0' }), 'downgrade');
  assert.equal(installPlan({ ...m, id: 'espectro' }, null, ['espectro']), 'builtin');
  assert.equal(compareVersions('1.10.0', '1.9.9'), 1);
});

test('a permission needs both the manifest declaration and the user grant', () => {
  const declared = { manifest: { permissions: ['player.control'] }, granted: [] };
  assert.equal(hasPermission(declared, 'player.control'), false);
  assert.equal(hasPermission({ ...declared, granted: ['player.control'] }, 'player.control'), true);
  assert.equal(hasPermission({ manifest: { permissions: [] }, granted: ['player.control'] }, 'player.control'), false); // grant without declaration
  assert.equal(hasPermission(null, 'player.control'), false);
});

test('the install dialog says plainly what the extension can and cannot do', () => {
  const a = describeAccess(validateManifest({ ...base, permissions: ['player.control'] }).manifest);
  assert.equal(a.can.length, 2);
  assert.match(a.can[1], /controlar o player/);
  assert.match(a.cannot.join(' '), /internet/);
});

// ------------------------------------------------------------------ messages
test('incoming messages are whitelisted and cleaned', () => {
  for (const bad of [null, 1, 'ready', [], {}, { type: 1 }, { type: 'hello' }, { type: 'eval', code: 'x' }, { type: '__proto__' }]) assert.equal(sanitizeIncoming(bad), null);
  assert.deepEqual(sanitizeIncoming({ type: 'ready', extra: 1 }), { type: 'ready' });
  assert.deepEqual(sanitizeIncoming({ type: 'resize', height: 99999 }), { type: 'resize', height: 4000 });
  assert.deepEqual(sanitizeIncoming({ type: 'resize', height: -5 }), { type: 'resize', height: 48 });
  assert.equal(sanitizeIncoming({ type: 'resize', height: 'x' }), null);
  assert.equal(sanitizeIncoming({ type: 'log', text: 'a'.repeat(1000) }).text.length, 300);
  assert.deepEqual(sanitizeIncoming({ type: 'command', command: 'next' }), { type: 'command', command: 'next' });
  assert.deepEqual(sanitizeIncoming({ type: 'command', command: 'delete' }), { type: 'command', command: null });
  assert.deepEqual(sanitizeIncoming({ type: 'command', command: 'seek', positionMs: 1234.7 }), { type: 'command', command: 'seek', positionMs: 1235 });
  assert.equal(sanitizeIncoming({ type: 'command', command: 'seek', positionMs: 'soon' }).command, null);
  assert.equal(sanitizeIncoming({ type: 'command', command: 'seek', positionMs: -1 }).command, null);
});

test('commands are refused without permission, when disabled, when invalid and when flooding', () => {
  const ext = (perm, granted, enabled = true) => ({ enabled, manifest: { permissions: perm ? ['player.control'] : [] }, granted: granted ? ['player.control'] : [] });
  const cmd = sanitizeIncoming({ type: 'command', command: 'pause' });
  assert.deepEqual(checkCommand(ext(false, false), cmd), { ok: false, reason: 'permission' });
  assert.deepEqual(checkCommand(ext(true, false), cmd), { ok: false, reason: 'permission' });
  assert.deepEqual(checkCommand(ext(true, true, false), cmd), { ok: false, reason: 'disabled' });
  assert.deepEqual(checkCommand(ext(true, true), sanitizeIncoming({ type: 'command', command: 'rm' })), { ok: false, reason: 'invalid' });
  const lim = rateLimiter(4, 1000), e = ext(true, true);
  const got = [0, 10, 20, 30, 40].map((t) => checkCommand(e, cmd, lim, t).ok);
  assert.deepEqual(got, [true, true, true, true, false]);
  assert.equal(checkCommand(e, cmd, lim, 1001).ok, true); // the window slides
});

// ------------------------------------------------------------------ the sandbox document
test('the policy blocks every network path and allows only inline code', () => {
  for (const d of ["default-src 'none'", "connect-src 'none'", "frame-src 'none'", "worker-src 'none'", "form-action 'none'", "base-uri 'none'", "media-src 'none'", 'img-src data: blob:'])
    assert.ok(CSP.includes(d), d);
  assert.ok(!/unsafe-eval|https?:|\*/.test(CSP));
});

test('the CSP meta is the first thing in <head>, before the client and the extension', () => {
  const doc = buildSrcdoc('﻿<!DOCTYPE html><html><head><script>evil()</script></head><body>x</body></html>');
  const head = doc.slice(doc.indexOf('<head>') + 6);
  assert.ok(head.startsWith('<meta http-equiv="Content-Security-Policy"'));
  assert.ok(doc.indexOf('window.RizeTune') < doc.indexOf('evil()'));
  assert.equal((doc.match(/<!doctype/gi) || []).length, 1);
  assert.ok(!CLIENT_JS.includes('</script'));
});

test('the client helper is valid JavaScript and only listens to its parent', () => {
  new vm.Script(CLIENT_JS); // throws on a syntax error
  // run it in a fake window: messages from anything but the parent are ignored
  const listeners = [], sent = [];
  const parent = { postMessage: (m) => sent.push(m) };
  const win = { parent, addEventListener: (t, fn) => listeners.push(fn), performance: { now: () => 0 }, console };
  win.window = win;
  vm.runInNewContext(CLIENT_JS, win);
  const RT = win.RizeTune;
  let tracks = 0; RT.on('track', () => tracks++);
  listeners[0]({ source: {}, data: { type: 'track', track: { title: 'fake' } } });
  assert.equal(tracks, 0);
  listeners[0]({ source: parent, data: { type: 'hello', api: 1, theme: { bg: '#000000' } } });
  assert.equal(JSON.stringify(sent.at(-1)), '{"type":"ready"}');
  listeners[0]({ source: parent, data: { type: 'track', track: { title: 'real' } } });
  assert.equal(tracks, 1);
  assert.equal(RT.track.title, 'real');
  assert.equal(RT.rhythm, null); // before the first sound
  listeners[0]({ source: parent, data: { type: 'audio', freq: new Uint8Array(4), wave: new Uint8Array(4), sampleRate: 48000, rhythm: { kick: 0.5, kicks: 3 } } });
  assert.equal(RT.rhythm.kicks, 3);
  assert.equal(RT.lang, 'pt-BR'); // a host that does not say it
  listeners[0]({ source: parent, data: { type: 'hello', api: 1, theme: {}, lang: 'en' } });
  assert.equal(RT.lang, 'en');
  assert.equal(win.RTCPeerConnection, undefined);
  assert.throws(() => { 'use strict'; RT.on = null; }); // frozen
});

// ------------------------------------------------------------------ helpers
test('colours become #rrggbb and luminance separates dark from light themes', () => {
  assert.equal(toHex('#E01'), '#ee0011');
  assert.equal(toHex('#e0142fcc'), '#e0142f');
  assert.equal(toHex('rgb(11, 10, 10)'), '#0b0a0a');
  assert.equal(toHex('rgba(236 228 216 / 0.5)'), '#ece4d8');
  assert.equal(toHex('papayawhip'), null);
  assert.ok(luminance('#0b0a0a') < 0.1 && luminance('#ebe3d6') > 0.6);
});

test('log bands: right length, 0..1, lows come from the low bins', () => {
  const f = new Uint8Array(1024); f[3] = 255; // ~70 Hz at 48 kHz
  const b = bands(f, 32, { sampleRate: 48000 });
  assert.equal(b.length, 32);
  assert.ok([...b].every((v) => v >= 0 && v <= 1));
  assert.equal(b.indexOf(1), b.findIndex((v) => v > 0));
  assert.ok(b.indexOf(1) < 8);
});

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { diagText, verdict } from '../../apps/web/js/ytdiag.js';

const BOT = 'Sign in to confirm you’re not a bot';
test('diagnóstico da internet: uma frase que diz o que fazer', () => {
  assert.equal(verdict({ ytdlp: null })[1], 'bad');
  assert.match(verdict({ ytdlp: '2026.12.06', engine: 'none', tries: [] })[0], /motor JavaScript/);
  assert.match(verdict({ ytdlp: '1', engine: 'quickjs', tries: [1, 2, 3].map((n) => ({ n, ok: false, error: BOT })) })[0], /VPN/);
  assert.deepEqual(verdict({ ytdlp: '1', engine: 'node', tries: [{ n: 1, ok: true }] }), ['O servidor de áudio está funcionando neste PC.', 'ok']);
  assert.match(verdict({ ytdlp: '1', engine: 'node', tries: [{ n: 1, ok: false, error: BOT }, { n: 2, ok: true }] })[0], /forma de acesso 2/);
  assert.match(verdict({ ytdlp: '1', engine: 'node', tries: [], lastError: BOT })[0], /bloqueou/);
});
test('diagnóstico copiado tem tudo para pedir ajuda', () => {
  const t = diagText({ ytdlp: '2026.12.06', engine: 'quickjs', quickjs: true, node: null, deno: null, lastError: BOT, lastErrorAgo: 120,
    tries: [{ n: 1, clients: 'padrão', ok: false, error: BOT, ms: 2100 }] });
  assert.match(t, /yt-dlp: 2026\.12\.06/);
  assert.match(t, /QuickJS: sim/);
  assert.match(t, /há 2 min/);
  assert.match(t, /Teste 1 \(padrão\): falhou/);
});
test('bloqueio sugere entrar com a conta do Google; com conta, sugere a rede', () => {
  const all = [1, 2, 3].map((n) => ({ n, ok: false, error: BOT }));
  assert.match(verdict({ ytdlp: '1', engine: 'node', tries: all, loggedIn: false })[0], /Entre com sua conta/);
  assert.match(verdict({ ytdlp: '1', engine: 'node', tries: all, loggedIn: true })[0], /mesmo com sua conta/);
  assert.match(verdict({ ytdlp: '1', engine: 'node', tries: [], lastError: BOT })[0], /Entrar com sua conta/);
  assert.match(diagText({ ytdlp: '1', engine: 'node', loggedIn: true, tries: [] }), /Conta do Google: conectada/);
});
test('bloqueio reconhecido mesmo quando os outros modos falham com outro erro', () => {
  const NOFMT = 'Requested format is not available';
  const tries = [BOT, NOFMT, NOFMT].map((error, i) => ({ n: i + 1, ok: false, error }));
  assert.match(verdict({ ytdlp: '1', engine: 'node', tries, loggedIn: false })[0], /Entre com sua conta/);
  // the test video passes, the songs were refused minutes ago
  const mixed = { ytdlp: '1', engine: 'node', tries: [{ n: 1, ok: true }], lastError: BOT, lastErrorAgo: 300 };
  assert.match(verdict(mixed)[0], /Entre com sua conta/);
  assert.equal(verdict({ ...mixed, loggedIn: true })[1], 'ok');
  assert.equal(verdict({ ...mixed, lastErrorAgo: 7200 })[1], 'ok');
});

test('a session YouTube ended asks for a new sign-in, not for another network', () => {
  const d = { ytdlp: '2026.12.12', engine: 'node', loggedIn: false, ended: true, lastError: 'Sign in to confirm you’re not a bot', lastErrorAgo: 5,
    tries: [{ n: 1, clients: 'sua conta do Google', ok: false, error: 'Sign in to confirm you’re not a bot', ms: 2000 }] };
  assert.match(verdict(d)[0], /Entre de novo/);
  assert.match(verdict({ ...d, tries: [] })[0], /Entre de novo/);
  assert.equal(verdict({ ...d, tries: [], lastError: null })[1], 'ok'); // the songs play without it: nothing to do
  assert.match(diagText(d), /sessão encerrada/);
  assert.match(verdict({ ...d, ended: false, loggedIn: true })[0], /mesmo com sua conta/);
});

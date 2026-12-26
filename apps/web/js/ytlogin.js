// RizeTune Local for PC: says up front that songs from the internet need the user's Google (YouTube) account, instead of
// leaving it to be found in Ajustes after nothing plays. A welcome dialog the first time, a notice on Início / Buscar /
// playlists until an account is connected, and the same dialog when YouTube refuses a song. Files on the PC never need it.
import { tr } from './i18n.js';
import { $, LOCAL, emit, modal, on, toast } from './core.js';
import { P, current, load, onAudio } from './player.js';

const T = window.__TAURI__;
const DESKTOP = LOCAL && !!T?.core?.invoke && (location.hostname === 'tauri.localhost' || location.protocol === 'tauri:');
const ASKED = 'rt_ytlogin_asked', PLAYED = 'rt_yt_played'; // PLAYED: when a song from the internet last played without an account
const playsAnyway = () => Date.now() - (+localStorage.getItem(PLAYED) || 0) < 864e5;
let logged = null, ended = false, closeModal = null, blockedSong = null;
const status = async () => { try { const s = await T.core.invoke('yt_login_status'); logged = !!s.loggedIn; ended = !!s.ended; } catch { logged = null; } return logged; };

async function open() {
  try { await T.core.invoke('yt_login_open'); toast(tr('Entre na janela do Google que abriu')); } catch (e) { toast(String(e?.message ?? e), 'error'); }
}

function ask(refused) {
  if (closeModal || document.querySelector('.modal-wrap')) return;
  localStorage.setItem(ASKED, '1');
  const close = modal(`<p class="modal-kicker rt-tech">${refused ? tr('O servidor de áudio recusou a música') : tr('Antes de começar')}</p>
    <h2>${ended ? tr('Entre de novo com o Google') : tr('Entre com o Google')}</h2>
    <p>${ended ? tr('O servidor de áudio encerrou a sessão da sua conta neste app. Entre de novo para as músicas da internet voltarem a tocar.') : tr('Para tocar músicas da internet, o RizeTune precisa da sua conta do Google. Sem ela, o servidor de áudio costuma bloquear as músicas ou demorar para liberar.')}</p>
    <p class="dim small">${tr('O login é na página do próprio Google, numa janela separada: o RizeTune não vê sua senha. Se preferir, use uma conta secundária, porque o servidor de áudio pode pedir confirmações nela.')}</p>
    <p class="dim small">${tr('O histórico de vídeos e as curtidas da sua conta também servem para as sugestões do Início. Essa lista fica só neste PC, e dá para desligar em Ajustes.')}</p>
    <p class="dim small">${tr('Músicas em arquivos do seu PC tocam sem conta.')}</p>
    <div class="actions"><button class="btn-ghost" data-close>${tr('Agora não')}</button><button class="btn-primary" data-ytlogin-go>${tr('Entrar com o Google')}</button></div>`, {
    onMount: (el) => $('[data-ytlogin-go]', el).addEventListener('click', open),
  });
  const wrap = document.querySelector('.modal-wrap:last-of-type');
  closeModal = close;
  new MutationObserver((_, ob) => { if (!wrap.isConnected) { ob.disconnect(); if (closeModal === close) closeModal = null; } }).observe(document.body, { childList: true });
}

/** The notice under the page title, while no account is connected and the internet's songs don't play without one. */
export async function mountLoginNotice(root) {
  if (!DESKTOP || (logged ?? (await status())) !== false || playsAnyway()) return;
  const head = $('.chapter, .album-hero', root);
  if (!head || $('.ytlogin-notice', root)) return;
  head.insertAdjacentHTML('afterend', `<section class="ytlogin-notice" role="note"><p>${ended ? `<b>${tr('O servidor de áudio encerrou a sessão da sua conta.')}</b> ${tr('Entre de novo para ouvir músicas da internet.')}` : `<b>${tr('Entre com o Google para ouvir músicas da internet.')}</b> ${tr('Sem a conta, o servidor de áudio costuma bloquear.')}`}</p>
    <button class="btn-primary" data-ytlogin-go>${tr('Entrar com o Google')}</button></section>`);
  $('.ytlogin-notice [data-ytlogin-go]', root).addEventListener('click', open);
}

if (DESKTOP) {
  status().then((ok) => { if (ok === false && !localStorage.getItem(ASKED)) setTimeout(() => { if (logged === false) ask(false); }, 1200); });
  onAudio('playing', () => {
    if (logged !== false || !current()?.online) return;
    localStorage.setItem(PLAYED, Date.now()); document.querySelectorAll('.ytlogin-notice').forEach((n) => n.remove());
  });
  on('yt-blocked', async () => { localStorage.removeItem(PLAYED); blockedSong = P.list[P.order[P.pos]] ?? null; if ((await status()) === false) ask(true); });
  addEventListener('rm-yt-session', async () => { // YouTube refused the account while its history was being read
    const v = $('#view .view-inner'); if ((await status()) === false && ended && v) mountLoginNotice(v); });
  T.event?.listen('yt-login', async (ev) => {
    const was = logged;
    if (!(await status()) || !ev.payload?.ok || (was === true && ev.payload.closed)) return; // closed = the window going away after a sign-in
    closeModal?.();
    document.querySelectorAll('.ytlogin-notice').forEach((n) => n.remove());
    (await import('/local/online.js').catch(() => null))?.unblock?.();
    toast(tr('Conta do Google conectada. Pode dar play'));
    // the song YouTube had refused is still the current one: play it now
    if (blockedSong && P.list[P.order[P.pos]] === blockedSong) load({ fresh: true });
    blockedSong = null;
    emit('queue');
    emit('library-updated'); // Início can now start from their YouTube
  });
  // signed out in Ajustes: the notice comes back on the next page
  document.addEventListener('click', (e) => { if (e.target.closest('[data-ytdiag-logout]')) logged = null; });
}

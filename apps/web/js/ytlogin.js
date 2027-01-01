// RizeTune Local for PC: the optional Google (YouTube) account. Songs play with or without it, and go on playing when
// YouTube ends its session, so nothing here asks for it while they do: an offer the first time, and a dialog plus a notice
// on Início / Buscar / playlists only after YouTube refused a song, until one plays again.
import { tr } from './i18n.js';
import { $, LOCAL, emit, modal, on, toast } from './core.js';
import { P, audio, current, load, onAudio } from './player.js';

const T = window.__TAURI__;
const DESKTOP = LOCAL && !!T?.core?.invoke && (location.hostname === 'tauri.localhost' || location.protocol === 'tauri:');
const ASKED = 'rt_ytlogin_asked', REFUSED = 'rt_yt_refused'; // REFUSED: when YouTube refused a song, and none has played since
const refusedLately = () => Date.now() - (+localStorage.getItem(REFUSED) || 0) < 864e5;
let logged = null, ended = false, closeModal = null, blockedSong = null;
const status = async () => { try { const s = await T.core.invoke('yt_login_status'); logged = !!s.loggedIn; ended = !!s.ended; } catch { logged = null; } return logged; };

async function open() {
  try { await T.core.invoke('yt_login_open'); toast(tr('Entre na janela do Google que abriu')); } catch (e) { toast(String(e?.message ?? e), 'error'); }
}

function ask(refused) {
  if (closeModal || document.querySelector('.modal-wrap')) return;
  localStorage.setItem(ASKED, '1');
  const close = modal(`<p class="modal-kicker rt-tech">${refused ? tr('O servidor de áudio recusou a música') : tr('Antes de começar')}</p>
    <h2>${refused && ended ? tr('Entre de novo com o Google') : tr('Entre com o Google')}</h2>
    <p>${refused && ended ? tr('O servidor de áudio está recusando as músicas nesta internet, e a sessão da sua conta terminou. Entrar de novo costuma resolver.') : refused ? tr('O servidor de áudio está recusando as músicas nesta internet. Entrar com a sua conta costuma resolver.') : tr('Entrar com o Google é opcional. Ajuda quando o servidor de áudio bloqueia a sua internet, e traz o que você ouve e curte na sua conta para as sugestões do Início.')}</p>
    <p class="dim small">${tr('O login é na página do próprio Google, numa janela separada: o RizeTune não vê sua senha. Se preferir, use uma conta secundária, porque o servidor de áudio pode pedir confirmações nela.')}</p>
    <p class="dim small">${tr('O que vem da sua conta fica só neste PC, e dá para desligar em Ajustes.')}</p>
    <div class="actions"><button class="btn-ghost" data-close>${tr('Agora não')}</button><button class="btn-primary" data-ytlogin-go>${tr('Entrar com o Google')}</button></div>`, {
    onMount: (el) => $('[data-ytlogin-go]', el).addEventListener('click', open),
  });
  const wrap = document.querySelector('.modal-wrap:last-of-type');
  closeModal = close;
  new MutationObserver((_, ob) => { if (!wrap.isConnected) { ob.disconnect(); if (closeModal === close) closeModal = null; } }).observe(document.body, { childList: true });
}

/** The notice under the page title, while no account is connected and the internet's songs are being refused. */
export async function mountLoginNotice(root) {
  if (!DESKTOP || (logged ?? (await status())) !== false || !refusedLately()) return;
  const head = $('.chapter, .album-hero', root);
  if (!head || $('.ytlogin-notice', root)) return;
  head.insertAdjacentHTML('afterend', `<section class="ytlogin-notice" role="note"><p><b>${tr('O servidor de áudio está recusando as músicas nesta internet.')}</b> ${ended ? tr('A sessão da sua conta terminou: entrar de novo costuma resolver.') : tr('Entrar com a sua conta costuma resolver.')}</p>
    <button class="btn-primary" data-ytlogin-go>${tr('Entrar com o Google')}</button></section>`);
  $('.ytlogin-notice [data-ytlogin-go]', root).addEventListener('click', open);
}

if (DESKTOP) {
  status().then((ok) => { if (ok === false && !localStorage.getItem(ASKED)) setTimeout(() => { if (logged === false) ask(false); }, 1200); });
  onAudio('playing', () => {
    if (!current()?.online || audio.embed) return; // the official player says nothing about the network
    localStorage.removeItem(REFUSED); document.querySelectorAll('.ytlogin-notice').forEach((n) => n.remove());
  });
  on('yt-blocked', async () => { localStorage.setItem(REFUSED, Date.now()); blockedSong = P.list[P.order[P.pos]] ?? null; if ((await status()) === false) ask(true); });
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

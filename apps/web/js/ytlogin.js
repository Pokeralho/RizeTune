// RizeTune Local for PC: says up front that songs from the internet need the user's Google (YouTube) account, instead of
// leaving it to be found in Ajustes after nothing plays. A welcome dialog the first time, a notice on Início / Buscar /
// playlists until an account is connected, and the same dialog when YouTube refuses a song. Files on the PC never need it.
import { $, LOCAL, emit, modal, on, toast } from './core.js';
import { P, load } from './player.js';

const T = window.__TAURI__;
const DESKTOP = LOCAL && !!T?.core?.invoke && (location.hostname === 'tauri.localhost' || location.protocol === 'tauri:');
const ASKED = 'rt_ytlogin_asked';
let logged = null, closeModal = null, blockedSong = null;
const status = async () => { try { logged = !!(await T.core.invoke('yt_login_status')).loggedIn; } catch { logged = null; } return logged; };

async function open() {
  try { await T.core.invoke('yt_login_open'); toast('Entre na janela do Google que abriu'); } catch (e) { toast(String(e?.message ?? e), 'error'); }
}

function ask(refused) {
  if (closeModal || document.querySelector('.modal-wrap')) return;
  localStorage.setItem(ASKED, '1');
  const close = modal(`<p class="modal-kicker rt-tech">${refused ? 'O YouTube recusou a música' : 'Antes de começar'}</p>
    <h2>Entre com o Google</h2>
    <p>Para tocar músicas da internet, o RizeTune precisa da sua conta do Google (YouTube). Sem ela, o YouTube costuma bloquear as músicas ou demorar para liberar.</p>
    <p class="dim small">O login é na página do próprio Google, numa janela separada: o RizeTune não vê sua senha. Se preferir, use uma conta secundária, porque o YouTube pode pedir confirmações nela.</p>
    <p class="dim small">O que você ouve e curte no YouTube também serve para as sugestões do Início. Essa lista fica só neste PC, e dá para desligar em Ajustes.</p>
    <p class="dim small">Músicas em arquivos do seu PC tocam sem conta.</p>
    <div class="actions"><button class="btn-ghost" data-close>Agora não</button><button class="btn-primary" data-ytlogin-go>Entrar com o Google</button></div>`, {
    onMount: (el) => $('[data-ytlogin-go]', el).addEventListener('click', open),
  });
  const wrap = document.querySelector('.modal-wrap:last-of-type');
  closeModal = close;
  new MutationObserver((_, ob) => { if (!wrap.isConnected) { ob.disconnect(); if (closeModal === close) closeModal = null; } }).observe(document.body, { childList: true });
}

/** The notice under the page title, while no account is connected. */
export async function mountLoginNotice(root) {
  if (!DESKTOP || (logged ?? (await status())) !== false) return;
  const head = $('.chapter, .album-hero', root);
  if (!head || $('.ytlogin-notice', root)) return;
  head.insertAdjacentHTML('afterend', `<section class="ytlogin-notice" role="note"><p><b>Entre com o Google para ouvir músicas da internet.</b> Sem a conta, o YouTube costuma bloquear.</p>
    <button class="btn-primary" data-ytlogin-go>Entrar com o Google</button></section>`);
  $('.ytlogin-notice [data-ytlogin-go]', root).addEventListener('click', open);
}

if (DESKTOP) {
  status().then((ok) => { if (ok === false && !localStorage.getItem(ASKED)) setTimeout(() => { if (logged === false) ask(false); }, 1200); });
  on('yt-blocked', () => { blockedSong = P.list[P.order[P.pos]] ?? null; if (logged === false) ask(true); });
  T.event?.listen('yt-login', async (ev) => {
    const was = logged;
    if (!(await status()) || was === true || !ev.payload?.ok) return;
    closeModal?.();
    document.querySelectorAll('.ytlogin-notice').forEach((n) => n.remove());
    (await import('/local/online.js').catch(() => null))?.unblock?.();
    toast('Conta do Google conectada. Pode dar play');
    // the song YouTube had refused is still the current one: play it now
    if (blockedSong && P.list[P.order[P.pos]] === blockedSong) load({ fresh: true });
    blockedSong = null;
    emit('queue');
    emit('library-updated'); // Início can now start from their YouTube
  });
  // signed out in Ajustes: the notice comes back on the next page
  document.addEventListener('click', (e) => { if (e.target.closest('[data-ytdiag-logout]')) logged = null; });
}

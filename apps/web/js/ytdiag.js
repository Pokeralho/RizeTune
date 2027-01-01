// Ajustes → Diagnóstico do YouTube (RizeTune Local for PC only). Shows which engines this PC has and the last error
// yt-dlp gave, and can run a real test of each YouTube access mode — so "o YouTube está bloqueando" can be told apart
// from a missing engine or a broken install. Nothing is sent anywhere except the test request to YouTube itself.
import { tr, trMsg } from './i18n.js';

const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
const $ = (sel, root = document) => root.querySelector(sel);
const toast = (...a) => import('./core.js').then((m) => m.toast(...a)); // lazy: keeps this module importable by the tests

const DESKTOP = typeof window !== 'undefined' && !!window.__TAURI__?.core?.invoke && (location.hostname === 'tauri.localhost' || location.protocol === 'tauri:');
const call = (cmd, args) => window.__TAURI__.core.invoke(cmd, args);

const ENGINE = { deno: 'Deno', node: 'Node.js', quickjs: tr('QuickJS (instalado pelo app)'), none: tr('nenhum') };
const ago = (s) => (s < 60 ? tr('agora há pouco') : s < 3600 ? tr`há ${Math.round(s / 60)} min` : tr`há ${Math.round(s / 3600)} h`);
const blocked = (e) => /not a bot|sign in to confirm/i.test(e || '');

export function ytDiagCard() {
  if (!DESKTOP) return '';
  return `<section class="panel-card ytdiag-card"><h3>${tr('Diagnóstico da internet')}</h3>
    <p class="dim small">${tr('Se as músicas da internet não tocam, isto mostra o motivo.')}</p>
    <dl class="ytdiag-rows" data-ytdiag-rows aria-live="polite"><dt>${tr('Situação')}</dt><dd>${tr('Verificando…')}</dd></dl>
    <div class="ytdiag-test" data-ytdiag-test hidden></div>
    <div class="ytdiag-login" data-ytdiag-login hidden></div>
    <div class="actions"><button class="btn-ghost rt-tech" data-ytdiag-run>${tr('Testar agora')}</button>
      <button class="btn-ghost rt-tech" data-ytdiag-copy>${tr('Copiar diagnóstico')}</button></div></section>`;
}

/** The plain-text version for "Copiar diagnóstico" (what to paste into a chat when asking for help). */
export function diagText(d) {
  const lines = [
    tr('RizeTune Local — diagnóstico da internet'),
    `yt-dlp: ${d.ytdlp || tr('não instalado')}`,
    tr`Motor JavaScript em uso: ${ENGINE[d.engine] || d.engine}`,
    `Deno: ${d.deno || tr('não')} · Node: ${d.node || tr('não')} · QuickJS: ${d.quickjs ? tr('sim') : tr('não')}`,
    tr`Último erro: ${d.lastError ? `${trMsg(d.lastError)} (${ago(d.lastErrorAgo)})` : tr('nenhum')}`,
    tr`Conta do Google: ${d.ended ? tr('sessão encerrada') : d.loggedIn ? tr('conectada') : tr('não conectada')}`,
  ];
  for (const t of d.tries || []) lines.push(tr`Teste ${t.n} (${trMsg(t.clients)}): ${t.ok ? tr('funcionou') : tr`falhou — ${trMsg(t.error)}`} [${(t.ms / 1000).toFixed(1)} s]`);
  return lines.join('\n');
}

const ENDED = tr('O servidor de áudio está recusando as músicas nesta internet, e a sessão da sua conta terminou. Entre de novo com o Google (botão abaixo).');
/** One sentence a lay user can act on. */
export function verdict(d) {
  if (!d.ytdlp) return [tr('O motor de áudio ainda não foi baixado. Confira a internet e abra o app de novo.'), 'bad'];
  const t = d.tries || [];
  if (t.length) {
    const ok = t.find((x) => x.ok);
    // the test video can pass while songs are refused: YouTube challenges some videos and not others
    if (ok?.n === 1 && !d.loggedIn && blocked(d.lastError) && d.lastErrorAgo < 3600) return [tr('O teste passou, mas o servidor de áudio bloqueou músicas nesta rede há pouco. Entre com sua conta do Google (botão abaixo) ou tente outra internet.'), 'warn'];
    if (ok) return [ok.n === 1 ? tr('O servidor de áudio está funcionando neste PC.') : tr`O servidor de áudio funcionou na forma de acesso ${ok.n}. O app já usa essa forma sozinho quando a primeira falha.`, 'ok'];
    if (t.some((x) => blocked(x.error))) { // the other forms of access often fail with something else ("format not available")
      if (d.ended) return [ENDED, 'bad'];
      return d.loggedIn
        ? [tr('O servidor de áudio está bloqueando esta rede, mesmo com sua conta. Desligue a VPN ou tente outra internet (outro Wi-Fi, cabo, dados do celular).'), 'bad']
        : [tr('O servidor de áudio está recusando esta internet. Sem conta, as músicas tocam pelo player oficial quando o dono do vídeo deixa, e os downloads esperam na fila. Entrar com o Google (botão abaixo), desligar a VPN ou trocar de internet costuma resolver.'), 'bad'];
    }
    return [tr('O servidor de áudio não respondeu. Veja o erro abaixo e copie o diagnóstico para pedir ajuda.'), 'bad'];
  }
  if (d.engine === 'none') return [tr('Falta o motor JavaScript. Toque em “Testar agora” para o app instalá-lo.'), 'warn'];
  if (blocked(d.lastError)) return d.ended ? [ENDED, 'warn'] : [d.loggedIn ? tr('O servidor de áudio bloqueou esta rede há pouco. O app já tenta com sua conta; use o teste para conferir.') : tr('O servidor de áudio recusou esta internet há pouco. Enquanto isso as músicas tocam pelo player oficial e os downloads esperam na fila. Entrar com sua conta do Google costuma resolver (botão abaixo).'), 'warn'];
  return [tr('Tudo pronto. Use o teste se alguma música não tocar.'), 'ok'];
}

function paint(card, d) {
  const [text, kind] = verdict(d);
  const rows = [
    [tr('Situação'), `<b class="ytdiag-${kind}">${esc(text)}</b>`],
    [tr('Motor de áudio'), esc(d.ytdlp ? `yt-dlp ${d.ytdlp}` : tr('não instalado'))],
    [tr('Motor JavaScript'), esc(ENGINE[d.engine] || d.engine)],
    [tr('Último erro'), d.lastError ? `${esc(trMsg(d.lastError))} <span class="dim">(${ago(d.lastErrorAgo)})</span>` : tr('nenhum')],
    [tr('Conta do Google'), d.ended ? tr('A sessão terminou; as músicas continuam tocando sem ela') : d.loggedIn ? `<b class="ytdiag-ok">${tr('Conectada')}</b>` : tr('Não conectada')],
    ...(d.rest ? [[tr('Próxima tentativa'), tr`em ${Math.ceil(d.rest / 60)} min; o app espera para não piorar o bloqueio. “Testar agora” não espera.`]] : []),
  ];
  $('[data-ytdiag-rows]', card).innerHTML = rows.map(([k, v]) => `<dt>${k}</dt><dd>${v}</dd>`).join('');
  const box = $('[data-ytdiag-test]', card);
  box.hidden = !d.tries?.length;
  box.innerHTML = (d.tries || []).map((t) => `<p class="small"><span class="ytdiag-${t.ok ? 'ok' : 'bad'}">${t.ok ? '✓' : '✕'}</span>
    ${tr`Forma de acesso ${t.n}`} <span class="dim">(${esc(trMsg(t.clients))}, ${(t.ms / 1000).toFixed(1)} s)</span>${t.ok ? '' : `<br><span class="dim">${esc(trMsg(t.error))}</span>`}</p>`).join('');
  const login = $('[data-ytdiag-login]', card);
  login.hidden = false;
  login.innerHTML = d.loggedIn
    ? `<p class="small">${tr('As músicas da internet tocam sem conta; a sua entra só quando o servidor de áudio recusa, e o app renova a sessão sozinho. Sua senha nunca passa pelo RizeTune.')}</p>
       <label class="check"><input type="checkbox" data-ytdiag-taste${localStorage.getItem('rt_yt_taste') === '0' ? '' : ' checked'}> ${tr('Usar os vídeos que ouço e curto na minha conta nas sugestões do Início')}</label>
       <p class="dim small">${tr('A lista fica só neste PC. Os nomes dos artistas são consultados no catálogo do Deezer para achar parecidos.')}</p>
       <div class="actions"><button class="btn-ghost rt-tech" data-ytdiag-logout>${tr('Sair da conta do Google')}</button></div>`
    : `<p class="small"><b>${tr('Opcional.')}</b> ${tr('Ajuda quando o servidor de áudio recusa as músicas na sua internet, e traz o que você ouve e curte para as sugestões do Início. A página de login é a do próprio Google, numa janela separada; o RizeTune não vê sua senha.')}</p>
       <p class="dim small">${tr('Se preferir, use uma conta secundária: o servidor de áudio pode pedir confirmações na conta se ela for muito usada.')}</p>
       <div class="actions"><button class="btn-primary rt-tech" data-ytdiag-login-open>${tr('Entrar com o Google')}</button></div>`;
}

export function bindYtDiag() {
  const card = $('.ytdiag-card'); if (!card) return;
  let last = null;
  call('yt_diag', { test: false }).then((d) => { last = d; paint(card, d); }).catch((e) => { $('[data-ytdiag-rows]', card).innerHTML = `<dt>${tr('Situação')}</dt><dd>${esc(trMsg(e))}</dd>`; });
  const run = $('[data-ytdiag-run]', card);
  run.addEventListener('click', async () => {
    run.disabled = true; run.textContent = tr('Testando… (até 1 min)');
    try { last = await call('yt_diag', { test: true }); paint(card, last); }
    catch (e) { toast(String(e), 'error'); }
    finally { run.disabled = false; run.textContent = tr('Testar agora'); }
  });
  const refresh = () => call('yt_diag', { test: false }).then((d) => { last = { ...d, tries: last?.tries || [] }; paint(card, last); }).catch(() => {});
  card.addEventListener('click', async (e) => {
    if (e.target.closest('[data-ytdiag-login-open]')) {
      try { await call('yt_login_open'); toast(tr('Entre na janela do Google que abriu')); } catch (err) { toast(String(err), 'error'); }
    } else if (e.target.closest('[data-ytdiag-logout]')) {
      if (!confirm(tr('Sair da conta do Google no RizeTune?'))) return;
      try { await call('yt_logout'); (await import('/local/online.js')).forgetYtTaste(); toast(tr('Você saiu da conta do Google')); refresh(); } catch (err) { toast(String(err), 'error'); }
    }
  });
  card.addEventListener('change', async (e) => {
    if (!e.target.matches('[data-ytdiag-taste]')) return;
    localStorage.setItem('rt_yt_taste', e.target.checked ? '1' : '0');
    if (!e.target.checked) (await import('/local/online.js')).forgetYtTaste();
    toast(e.target.checked ? tr('Sugestões também a partir da sua conta') : tr('Sua conta não entra mais nas sugestões'));
  });
  window.__TAURI__.event?.listen('yt-login', (ev) => {
    if (!card.isConnected) return;
    if (ev.payload?.ok && !ev.payload?.closed) toast(tr('Conta do Google conectada'));
    refresh();
  }).then((off) => { const t = setInterval(() => { if (!card.isConnected) { off(); clearInterval(t); } }, 5000); });
  $('[data-ytdiag-copy]', card).addEventListener('click', async () => {
    if (!last) return;
    try { await navigator.clipboard.writeText(diagText(last)); toast(tr('Diagnóstico copiado')); } catch { toast(tr('Não deu para copiar'), 'error'); }
  });
}

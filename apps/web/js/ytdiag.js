// Ajustes → Diagnóstico do YouTube (RizeTune Local for PC only). Shows which engines this PC has and the last error
// yt-dlp gave, and can run a real test of each YouTube access mode — so "o YouTube está bloqueando" can be told apart
// from a missing engine or a broken install. Nothing is sent anywhere except the test request to YouTube itself.
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
const $ = (sel, root = document) => root.querySelector(sel);
const toast = (...a) => import('./core.js').then((m) => m.toast(...a)); // lazy: keeps this module importable by the tests

const DESKTOP = typeof window !== 'undefined' && !!window.__TAURI__?.core?.invoke && (location.hostname === 'tauri.localhost' || location.protocol === 'tauri:');
const call = (cmd, args) => window.__TAURI__.core.invoke(cmd, args);

const ENGINE = { deno: 'Deno', node: 'Node.js', quickjs: 'QuickJS (instalado pelo app)', none: 'nenhum' };
const ago = (s) => (s < 60 ? 'agora há pouco' : s < 3600 ? `há ${Math.round(s / 60)} min` : `há ${Math.round(s / 3600)} h`);
const blocked = (e) => /not a bot|sign in to confirm/i.test(e || '');

export function ytDiagCard() {
  if (!DESKTOP) return '';
  return `<section class="panel-card ytdiag-card"><h3>Diagnóstico do YouTube</h3>
    <p class="dim small">Se as músicas da internet não tocam, isto mostra o motivo.</p>
    <dl class="ytdiag-rows" data-ytdiag-rows aria-live="polite"><dt>Situação</dt><dd>Verificando…</dd></dl>
    <div class="ytdiag-test" data-ytdiag-test hidden></div>
    <div class="ytdiag-login" data-ytdiag-login hidden></div>
    <div class="actions"><button class="btn-ghost rt-tech" data-ytdiag-run>Testar o YouTube agora</button>
      <button class="btn-ghost rt-tech" data-ytdiag-copy>Copiar diagnóstico</button></div></section>`;
}

/** The plain-text version for "Copiar diagnóstico" (what to paste into a chat when asking for help). */
export function diagText(d) {
  const lines = [
    'RizeTune Local — diagnóstico do YouTube',
    `yt-dlp: ${d.ytdlp || 'não instalado'}`,
    `Motor JavaScript em uso: ${ENGINE[d.engine] || d.engine}`,
    `Deno: ${d.deno || 'não'} · Node: ${d.node || 'não'} · QuickJS: ${d.quickjs ? 'sim' : 'não'}`,
    `Último erro: ${d.lastError ? `${d.lastError} (${ago(d.lastErrorAgo)})` : 'nenhum'}`,
    `Conta do YouTube: ${d.ended ? 'sessão encerrada pelo YouTube' : d.loggedIn ? 'conectada' : 'não conectada'}`,
  ];
  for (const t of d.tries || []) lines.push(`Teste ${t.n} (${t.clients}): ${t.ok ? 'funcionou' : `falhou — ${t.error}`} [${(t.ms / 1000).toFixed(1)} s]`);
  return lines.join('\n');
}

const ENDED = 'O YouTube encerrou a sessão da sua conta. Entre de novo com o Google (botão abaixo).';
/** One sentence a lay user can act on. */
export function verdict(d) {
  if (!d.ytdlp) return ['O motor do YouTube ainda não foi baixado. Confira a internet e abra o app de novo.', 'bad'];
  const t = d.tries || [];
  if (t.length) {
    const ok = t.find((x) => x.ok);
    // the test video can pass while songs are refused: YouTube challenges some videos and not others
    if (ok?.n === 1 && !d.loggedIn && blocked(d.lastError) && d.lastErrorAgo < 3600) return ['O teste passou, mas o YouTube bloqueou músicas nesta rede há pouco. Entre com sua conta do YouTube (botão abaixo) ou tente outra internet.', 'warn'];
    if (ok) return [ok.n === 1 ? 'O YouTube está funcionando neste PC.' : `O YouTube funcionou na forma de acesso ${ok.n}. O app já usa essa forma sozinho quando a primeira falha.`, 'ok'];
    if (t.some((x) => blocked(x.error))) { // the other forms of access often fail with something else ("format not available")
      if (d.ended) return [ENDED, 'bad'];
      return d.loggedIn
        ? ['O YouTube está bloqueando esta rede, mesmo com sua conta. Desligue a VPN ou tente outra internet (outro Wi-Fi, cabo, dados do celular).', 'bad']
        : ['O YouTube está bloqueando esta rede. Entre com sua conta do YouTube (botão abaixo); se não resolver, desligue a VPN ou tente outra internet.', 'bad'];
    }
    return ['O YouTube não respondeu. Veja o erro abaixo e copie o diagnóstico para pedir ajuda.', 'bad'];
  }
  if (d.engine === 'none') return ['Falta o motor JavaScript. Toque em “Testar o YouTube agora” para o app instalá-lo.', 'warn'];
  if (d.ended) return [ENDED, 'bad'];
  if (blocked(d.lastError)) return [d.loggedIn ? 'O YouTube bloqueou esta rede há pouco. O app já tenta com sua conta; use o teste para conferir.' : 'O YouTube bloqueou esta rede há pouco. Entrar com sua conta do YouTube costuma resolver (botão abaixo).', 'warn'];
  return ['Tudo pronto. Use o teste se alguma música não tocar.', 'ok'];
}

function paint(card, d) {
  const [text, kind] = verdict(d);
  const rows = [
    ['Situação', `<b class="ytdiag-${kind}">${esc(text)}</b>`],
    ['Motor do YouTube', esc(d.ytdlp ? `yt-dlp ${d.ytdlp}` : 'não instalado')],
    ['Motor JavaScript', esc(ENGINE[d.engine] || d.engine)],
    ['Último erro', d.lastError ? `${esc(d.lastError)} <span class="dim">(${ago(d.lastErrorAgo)})</span>` : 'nenhum'],
    ['Conta do YouTube', d.ended ? '<b class="ytdiag-bad">Sessão encerrada pelo YouTube</b>' : d.loggedIn ? '<b class="ytdiag-ok">Conectada</b>' : 'Não conectada'],
  ];
  $('[data-ytdiag-rows]', card).innerHTML = rows.map(([k, v]) => `<dt>${k}</dt><dd>${v}</dd>`).join('');
  const box = $('[data-ytdiag-test]', card);
  box.hidden = !d.tries?.length;
  box.innerHTML = (d.tries || []).map((t) => `<p class="small"><span class="ytdiag-${t.ok ? 'ok' : 'bad'}">${t.ok ? '✓' : '✕'}</span>
    Forma de acesso ${t.n} <span class="dim">(${esc(t.clients)}, ${(t.ms / 1000).toFixed(1)} s)</span>${t.ok ? '' : `<br><span class="dim">${esc(t.error)}</span>`}</p>`).join('');
  const login = $('[data-ytdiag-login]', card);
  login.hidden = false;
  login.innerHTML = d.loggedIn
    ? `<p class="small">As músicas da internet tocam com a sua conta do YouTube. Sua senha nunca passa pelo RizeTune.</p>
       <label class="check"><input type="checkbox" data-ytdiag-taste${localStorage.getItem('rt_yt_taste') === '0' ? '' : ' checked'}> Usar o que ouço e curto no YouTube nas sugestões do Início</label>
       <p class="dim small">A lista fica só neste PC. Os nomes dos artistas são consultados no catálogo do Deezer para achar parecidos.</p>
       <div class="actions"><button class="btn-ghost rt-tech" data-ytdiag-logout>Sair da conta do YouTube</button></div>`
    : `<p class="small"><b>Necessário para ouvir músicas da internet.</b> Sem uma conta do Google, o YouTube costuma recusar as músicas. A página de login é a do próprio Google, numa janela separada; o RizeTune não vê sua senha.</p>
       <p class="dim small">Se preferir, use uma conta secundária: o YouTube pode pedir confirmações na conta se ela for muito usada.</p>
       <div class="actions"><button class="btn-primary rt-tech" data-ytdiag-login-open>Entrar com o Google</button></div>`;
}

export function bindYtDiag() {
  const card = $('.ytdiag-card'); if (!card) return;
  let last = null;
  call('yt_diag', { test: false }).then((d) => { last = d; paint(card, d); }).catch((e) => { $('[data-ytdiag-rows]', card).innerHTML = `<dt>Situação</dt><dd>${esc(String(e))}</dd>`; });
  const run = $('[data-ytdiag-run]', card);
  run.addEventListener('click', async () => {
    run.disabled = true; run.textContent = 'Testando… (até 1 min)';
    try { last = await call('yt_diag', { test: true }); paint(card, last); }
    catch (e) { toast(String(e), 'error'); }
    finally { run.disabled = false; run.textContent = 'Testar o YouTube agora'; }
  });
  const refresh = () => call('yt_diag', { test: false }).then((d) => { last = { ...d, tries: last?.tries || [] }; paint(card, last); }).catch(() => {});
  card.addEventListener('click', async (e) => {
    if (e.target.closest('[data-ytdiag-login-open]')) {
      try { await call('yt_login_open'); toast('Entre na janela do Google que abriu'); } catch (err) { toast(String(err), 'error'); }
    } else if (e.target.closest('[data-ytdiag-logout]')) {
      if (!confirm('Sair da conta do YouTube no RizeTune? Os bloqueios do YouTube podem voltar.')) return;
      try { await call('yt_logout'); (await import('/local/online.js')).forgetYtTaste(); toast('Você saiu da conta do YouTube'); refresh(); } catch (err) { toast(String(err), 'error'); }
    }
  });
  card.addEventListener('change', async (e) => {
    if (!e.target.matches('[data-ytdiag-taste]')) return;
    localStorage.setItem('rt_yt_taste', e.target.checked ? '1' : '0');
    if (!e.target.checked) (await import('/local/online.js')).forgetYtTaste();
    toast(e.target.checked ? 'Sugestões também a partir do seu YouTube' : 'Seu YouTube não entra mais nas sugestões');
  });
  window.__TAURI__.event?.listen('yt-login', (ev) => {
    if (!card.isConnected) return;
    if (ev.payload?.ok && !ev.payload?.closed) toast('Conta do YouTube conectada');
    refresh();
  }).then((off) => { const t = setInterval(() => { if (!card.isConnected) { off(); clearInterval(t); } }, 5000); });
  $('[data-ytdiag-copy]', card).addEventListener('click', async () => {
    if (!last) return;
    try { await navigator.clipboard.writeText(diagText(last)); toast('Diagnóstico copiado'); } catch { toast('Não deu para copiar', 'error'); }
  });
}

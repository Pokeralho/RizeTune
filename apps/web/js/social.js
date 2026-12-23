// Amigos (invites + gestures) and Conversa (chat) for the web/PC.
import { lang, tr } from './i18n.js';
import { $, $$, S, api, chapter, coverAttrs, coverClass, emit, esc, fmt, modal, nTracks, on, post, toast } from './core.js';
import { playContext } from './player.js';

const LETTERS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split('');
const peerName = (p) => p?.displayName || p?.username || '—';
const avatar = (p, size = 40) => {
  const st = `width:${size}px;height:${size}px;font-size:${Math.round(size / 2.4)}px`;
  return p?.avatarHash
    ? `<span class="avatar" style="${st};background-image:url('/api/avatars/${p.avatarHash}')"></span>`
    : `<span class="avatar" style="${st}">${esc(peerName(p).slice(0, 1).toUpperCase())}</span>`;
};

// ---------------------------------------------------------------- invite message (same text as the app)
/** Names go inside WhatsApp formatting: drop the markers (* _ ~ `), control chars and line breaks so nothing breaks the layout. */
const clean = (s) => String(s ?? '').replace(/[*_~`>\p{Cc}\u200B-\u200F\u2028-\u202E]/gu, ' ').replace(/\s+/g, ' ').trim().slice(0, 40);
/** Same text as the Android app (People.kt): WhatsApp bold/monospace, links on their own line so they stay tappable. */
export function inviteMessage(name, username, password) {
  const base = location.origin;
  const me = clean(S.user?.displayName || S.user?.username || tr('Alguém'));
  return [
    tr('*RizeTune* · convite'),
    '',
    tr`Oi, ${clean(name)}! *${me}* te chamou pra ouvir junto na RizeTune.`,
    '',
    tr('*Celular (Android)*'),
    `${base}/downloads/rizetune.apk`,
    '',
    tr('*Computador* · Windows e Linux'),
    'https://github.com/Pokeralho/RizeTune/releases/latest',
    '',
    tr('*Seu acesso*'),
    `${tr('Usuário')}: \`\`\`${clean(username)}\`\`\``,
    `${tr('Senha')}: \`\`\`${String(password).replace(/[^\p{L}\p{N}-]/gu, '')}\`\`\``,
    '',
    tr('_Depois de entrar, troque a senha em Ajustes._'),
  ].join('\n');
}

function credentialsModal(inv) {
  const text = inviteMessage(inv.displayName, inv.username, inv.password);
  let el; const close = modal(`
    <p class="modal-kicker rt-tech">${inv.reset ? tr('Nova senha') : tr('Convite pronto')}</p>
    <h2 class="invite-name">${esc(inv.displayName)}</h2>
    <dl class="creds rt-tech"><dt>${tr('Usuário')}</dt><dd>${esc(inv.username)}</dd><dt>${tr('Senha')}</dt><dd>${esc(inv.password)}</dd></dl>
    <p class="dim small">${tr('A senha só aparece agora. Mande pelo WhatsApp e pronto — dá pra gerar outra depois se perder.')}</p>
    <div class="invite-actions">
      <a class="btn-primary" target="_blank" rel="noopener" href="https://wa.me/?text=${encodeURIComponent(text)}">${tr('Enviar no WhatsApp')}</a>
      <button class="btn-ghost" data-copy>${tr('Copiar convite')}</button>
      <button class="btn-ghost" data-close>${tr('Pronto')}</button>
    </div>`, { onMount: (m) => (el = m) });
  $('[data-copy]', el).onclick = async () => { try { await navigator.clipboard.writeText(text); toast(tr('Convite copiado')); } catch { toast(tr('Não deu pra copiar'), 'error'); } };
  $('[data-close]', el).onclick = close;
}

// ---------------------------------------------------------------- Amigos view
export async function peopleView() {
  const [peers, invites, profile] = await Promise.all([api('/api/chat/peers'), api('/api/invites'), api('/api/me/profile')]);
  const inv = new Map(invites.map((i) => [i.id, i]));
  const gestures = profile.prefs?.gestures ?? {};
  const keyFor = (id) => Object.entries(gestures).find(([, v]) => v === id)?.[0];
  const people = peers.filter((p) => p.username !== 'admin');
  return `
    ${chapter({ title: tr('Amigos'), kicker: tr('Sua turma'), sub: tr('Chame alguém para a rádio e guarde um gesto para cada amigo.') })}
    <form class="invite-card" id="inviteForm" autocomplete="off">
      <div><h2>${tr('Chamar alguém')}</h2><p class="dim small">${tr('Crie a conta e mande tudo numa mensagem só: o app, o usuário e a senha.')}</p></div>
      <div class="invite-row">
        <input class="input" id="inviteName" maxlength="40" placeholder="${tr('Nome')}" aria-label="${tr('Nome de quem você quer chamar')}" required>
        <button class="btn-primary" type="submit">${tr('Criar convite')}</button>
      </div>
    </form>
    <div class="section-h"><h2>${tr('Pessoas')}</h2></div>
    <p class="dim small" style="margin:-6px 0 14px">${tr('No celular, desenhe a letra com <b>dois dedos</b> em qualquer tela e a música que está tocando vai direto pra essa pessoa.')}</p>
    <ul class="people">
      ${people.map((p) => {
        const i = inv.get(p.id), g = keyFor(p.id);
        const status = !i ? `@${esc(p.username)}` : i.joined ? `@${esc(p.username)} • ${tr('convidado por você')}` : `@${esc(p.username)} • ${tr('ainda não entrou')}`;
        return `<li class="person">
          ${avatar(p, 44)}
          <span class="meta"><span class="t1">${esc(peerName(p))}</span><span class="t2${i && !i.joined ? ' pending' : ''}">${status}</span></span>
          ${i ? `<button class="btn-ghost rt-tech tiny-btn" data-reset="${p.id}">${tr('Nova senha')}</button>` : ''}
          <a class="btn-ghost tiny-btn" href="#/chat/u${p.id}">${tr('Conversar')}</a>
          <button class="gesture-slot${g ? ' on' : ''}" data-gesture="${p.id}" data-name="${esc(peerName(p))}" title="${g ? tr`Gesto: ${g}` : tr('Escolher gesto')}">${g ? esc(g.length === 1 ? g : '•') : '+'}</button>
        </li>`;
      }).join('') || `<li class="empty-state dim">${tr('Ninguém por aqui ainda — chame alguém aí em cima')}</li>`}
    </ul>`;
}

export function setupPeople(rerender) {
  $('#inviteForm')?.addEventListener('submit', async (e) => {
    e.preventDefault();
    const name = $('#inviteName').value.trim(); if (!name) return;
    const btn = e.submitter; btn.disabled = true;
    try { const r = await post('/api/invites', { name }); credentialsModal(r); rerender(); }
    catch (err) { toast(err.message, 'error'); } finally { btn.disabled = false; }
  });
  $('#view .view-inner').addEventListener('click', async (e) => {
    const r = e.target.closest('[data-reset]');
    if (r) { try { credentialsModal({ ...(await post(`/api/invites/${r.dataset.reset}/reset`)), reset: true }); } catch (err) { toast(err.message, 'error'); } return; }
    const g = e.target.closest('[data-gesture]');
    if (g) gesturePicker(+g.dataset.gesture, g.dataset.name, rerender);
  });
}

async function gesturePicker(userId, name, rerender) {
  const profile = await api('/api/me/profile');
  const gestures = { ...(profile.prefs?.gestures ?? {}) };
  const shapes = { ...(profile.prefs?.gestureShapes ?? {}) };
  const peers = await api('/api/chat/peers');
  const owner = (k) => { const id = gestures[k]; return id && id !== userId ? peerName(peers.find((p) => p.id === id)) : null; };
  const current = Object.entries(gestures).find(([, v]) => v === userId)?.[0];
  let el; const close = modal(`
    <p class="modal-kicker rt-tech">${tr('Gesto')}</p><h2>${tr`Pra ${esc(name)}`}</h2>
    <p class="dim small">${tr('Escolha uma letra — no celular é só desenhá-la com dois dedos.')}</p>
    <div class="letter-grid">${LETTERS.map((k) => `<button class="letter${current === k ? ' on' : ''}${owner(k) ? ' taken' : ''}" data-k="${k}"><b>${k}</b>${owner(k) ? `<small>${esc(owner(k).slice(0, 6))}</small>` : ''}</button>`).join('')}</div>
    <div class="invite-actions">${current ? `<button class="btn-ghost" data-rm>${tr('Remover gesto')}</button>` : ''}<button class="btn-ghost" data-close>${tr('Fechar')}</button></div>`, { onMount: (m) => (el = m) });
  const save = async (key) => {
    for (const [k, v] of Object.entries(gestures)) if (v === userId) delete gestures[k];
    if (key) gestures[key] = userId;
    for (const k of Object.keys(shapes)) if (!(k in gestures)) delete shapes[k];
    try { await post('/api/me/profile', { prefs: { gestures, gestureShapes: shapes } }, 'PATCH'); toast(key ? `${key} → ${name}` : tr('Gesto removido')); close(); rerender(); }
    catch (err) { toast(err.message, 'error'); }
  };
  $$('[data-k]', el).forEach((b) => (b.onclick = () => save(b.dataset.k)));
  $('[data-rm]', el)?.addEventListener('click', () => save(null));
  $('[data-close]', el).onclick = close;
}

// ---------------------------------------------------------------- Conversa (chat)
const C = { convs: [], peers: [], open: null, msgs: [], typingAt: 0, more: true };

function preview(m) {
  if (!m) return tr('Diga oi');
  if (m.deleted) return tr('mensagem apagada');
  const what = ({ text: m.body, image: tr('Foto'), video: tr('Vídeo'), audio: tr('Áudio'), sticker: tr('Figurinha'), track: `♪ ${m.track?.title ?? tr('Música')}`, playlist: `☰ ${m.playlist?.name ?? 'Playlist'}` }[m.kind] ?? '');
  return m.mine ? tr`Você: ${what}` : what;
}
const time = (iso) => new Date(iso).toLocaleTimeString(lang, { hour: '2-digit', minute: '2-digit' });

function bubble(m) {
  let inner = '';
  if (m.deleted) inner = `<i class="dim">${tr('mensagem apagada')}</i>`;
  else if (m.viewOnce) inner = `<span class="once">① ${m.mine ? tr('Visualização única') : m.opened ? tr('Aberta') : tr('Abra no celular')}</span>`;
  else switch (m.kind) {
    case 'text': inner = esc(m.body).replace(/(https?:\/\/[^\s<]+)/g, '<a href="$1" target="_blank" rel="noopener">$1</a>'); break;
    case 'image': inner = `<img src="${m.media?.url}" alt="" loading="lazy" ${m.media?.w ? `width="${m.media.w}" height="${m.media.h}"` : ''}>`; break;
    case 'sticker': inner = `<img class="sticker" src="${m.media?.url}" alt="${tr('figurinha')}" loading="lazy">`; break;
    case 'video': inner = `<video src="${m.media?.url}" poster="${m.media?.posterUrl ?? ''}" controls preload="none"></video>`; break;
    case 'audio': inner = `<audio src="${m.media?.url}" controls preload="none"></audio>`; break;
    case 'track': inner = m.track ? `<button class="share-card" data-play-track="${m.id}"><span class="cover cover-sm${coverClass(m.track.album.coverHash)}" ${coverAttrs(m.track.album.coverHash, 128)}></span><span class="meta"><span class="t1">${esc(m.track.title)}</span><span class="t2">${esc(m.track.artist.name)} • ${fmt(m.track.durationMs)}</span></span><span class="play-dot">▶</span></button>` : `<i class="dim">${tr('música removida')}</i>`; break;
    case 'playlist': inner = m.playlist ? `<a class="share-card" href="#/playlist/${m.playlist.id}"><span class="cover cover-sm"></span><span class="meta"><span class="t1">${esc(m.playlist.name)}</span><span class="t2">${nTracks(m.playlist.trackCount)}</span></span></a>` : `<i class="dim">${tr('playlist removida')}</i>`; break;
  }
  if (m.body && m.kind !== 'text' && !m.deleted) inner += `<p class="caption">${esc(m.body)}</p>`;
  const bare = ['sticker'].includes(m.kind);
  return `<li class="msg${m.mine ? ' mine' : ''}${bare ? ' bare' : ''}" data-mid="${m.id}"><div class="bub">${inner}<span class="stamp rt-tech">${time(m.createdAt)}</span></div></li>`;
}

function renderMsgs(stick = true) {
  const box = $('#msgs'); if (!box) return;
  const nearBottom = box.scrollHeight - box.scrollTop - box.clientHeight < 120;
  box.innerHTML = C.msgs.length ? [...C.msgs].reverse().map(bubble).join('') : `<li class="empty-state dim">${tr('Mandem mensagens, músicas, playlists…')}</li>`;
  if (stick && (nearBottom || !box.dataset.ready)) box.scrollTop = box.scrollHeight;
  box.dataset.ready = '1';
}

function renderConvList() {
  const l = $('#convList'); if (!l) return;
  const startable = C.peers.filter((p) => p.username !== 'admin' && !C.convs.some((c) => c.peers.some((x) => x.id === p.id)));
  l.innerHTML = C.convs.map((c) => `<li><a class="conv${c.id === C.open ? ' on' : ''}" href="#/chat/${c.id}">${avatar(c.peers[0], 42)}
      <span class="meta"><span class="t1">${esc(c.peers.map(peerName).join(', ') || tr('Conversa'))}</span><span class="t2">${esc(preview(c.last))}</span></span>
      ${c.unread ? `<span class="badge">${c.unread}</span>` : ''}</a></li>`).join('')
    + (startable.length ? `<li class="conv-h rt-tech dim">${tr('Começar conversa')}</li>` + startable.map((p) => `<li><a class="conv" href="#/chat/u${p.id}">${avatar(p, 36)}<span class="meta"><span class="t1">${esc(peerName(p))}</span></span></a></li>`).join('') : '');
}

export async function chatView(arg) {
  [C.convs, C.peers] = await Promise.all([api('/api/chat/conversations'), api('/api/chat/peers')]);
  if (arg?.startsWith('u')) { const { id } = await post(`/api/chat/with/${+arg.slice(1)}`); history.replaceState(null, '', `#/chat/${id}`); arg = String(id); C.convs = await api('/api/chat/conversations'); }
  const narrow = matchMedia('(max-width: 860px)').matches;
  C.open = arg && arg !== 'list' ? +arg : narrow ? null : C.convs[0]?.id ?? null;
  C.msgs = C.open ? await api(`/api/chat/conversations/${C.open}/messages?limit=60`) : [];
  C.more = C.msgs.length >= 60;
  const conv = C.convs.find((c) => c.id === C.open);
  return `
    <div class="chat">
      <aside class="chat-side">
        <div class="chat-side-h"><h1 class="ch-mini">${tr('Conversa')}</h1><a class="btn-ghost tiny-btn" href="#/people">${tr('+ Chamar')}</a></div>
        <ul id="convList" class="conv-list"></ul>
      </aside>
      <section class="chat-main">
        ${conv ? `
        <header class="chat-h"><a class="ctl chat-back" href="#/chat/list" aria-label="${tr('Conversas')}"><svg viewBox="0 0 24 24"><path d="M15 6l-6 6 6 6"/></svg></a>${avatar(conv.peers[0], 40)}<span class="meta"><span class="t1">${esc(conv.peers.map(peerName).join(', '))}</span><span class="t2 rt-tech" id="typing">${tr('Mande a música que está tocando ↓')}</span></span></header>
        <ol id="msgs" class="msgs"></ol>
        <form id="composer" class="composer" autocomplete="off">
          <button type="button" class="ctl" data-send-now title="${tr('Mandar a música que está tocando')}"><svg viewBox="0 0 24 24"><path d="M9 18V6l10-2v12"/><circle cx="6.5" cy="18" r="2.5"/><circle cx="16.5" cy="16" r="2.5"/></svg></button>
          <input id="msgInput" class="input" maxlength="4000" placeholder="${tr('Mensagem')}">
          <button class="ctl send" type="submit" aria-label="${tr('Enviar')}"><svg viewBox="0 0 24 24"><path d="M4 12 20 4l-4 16-4-7z"/><path d="m12 13 8-9"/></svg></button>
        </form>` : `<div class="empty-state dim" style="margin:auto">${tr('Escolha uma conversa — ou chame alguém em <a href="#/people">Amigos</a>')}</div>`}
      </section>
    </div>`;
}

let typingSent = 0;
export function setupChat() {
  renderConvList(); renderMsgs();
  if (C.open) post(`/api/chat/conversations/${C.open}/read`, { lastId: C.msgs[0]?.id ?? 0 }).then(() => refreshConvs()).catch(() => {});
  $('#composer')?.addEventListener('submit', async (e) => {
    e.preventDefault();
    const input = $('#msgInput'), body = input.value.trim(); if (!body) return;
    input.value = '';
    try { const m = await post(`/api/chat/conversations/${C.open}/messages`, { kind: 'text', body }); upsert(m); }
    catch (err) { input.value = body; toast(err.message, 'error'); }
  });
  $('#msgInput')?.addEventListener('input', () => { if (Date.now() - typingSent > 3000) { typingSent = Date.now(); post(`/api/chat/conversations/${C.open}/typing`).catch(() => {}); } });
  $('#msgInput')?.focus();
  $('[data-send-now]')?.addEventListener('click', async () => {
    const t = (await import('./player.js')).current();
    if (!t) return toast(tr('Nada tocando agora'));
    try { const r = await post('/api/chat/share', { trackId: t.id, conversationId: C.open }); upsert(r.message); toast(`♪ ${t.title} → ${r.to || tr('enviado')}`); } catch (err) { toast(err.message, 'error'); }
  });
  $('#msgs')?.addEventListener('click', (e) => {
    const b = e.target.closest('[data-play-track]'); if (!b) return;
    const m = C.msgs.find((x) => x.id === +b.dataset.playTrack);
    if (m?.track) playContext([m.track], 0, tr`Conversa • ${m.sender || ''}`);
  });
  $('#msgs')?.addEventListener('scroll', async (e) => {
    const box = e.target;
    if (box.scrollTop > 80 || !C.more || box.dataset.loading) return;
    box.dataset.loading = '1';
    const older = await api(`/api/chat/conversations/${C.open}/messages?limit=60&before=${C.msgs.at(-1).id}`).catch(() => []);
    C.more = older.length >= 60; C.msgs.push(...older);
    const h = box.scrollHeight; renderMsgs(false); box.scrollTop = box.scrollHeight - h; delete box.dataset.loading;
  });
}

function upsert(m) {
  if (m.conversationId !== C.open) return;
  const i = C.msgs.findIndex((x) => x.id === m.id);
  if (i >= 0) C.msgs[i] = m; else C.msgs.unshift(m);
  renderMsgs();
}
async function refreshConvs() { C.convs = await api('/api/chat/conversations').catch(() => C.convs); renderConvList(); emit('chat-unread', C.convs.reduce((n, c) => n + c.unread, 0)); }

// realtime: messages, typing, unread badge
on('chat', (ev) => {
  const viewing = location.hash.startsWith('#/chat') && document.visibilityState === 'visible';
  if (ev.type === 'chat.message' || ev.type === 'chat.updated') {
    if (viewing && ev.message.conversationId === C.open) { upsert(ev.message); if (!ev.message.mine) post(`/api/chat/conversations/${C.open}/read`, { lastId: ev.message.id }).catch(() => {}); }
    else if (ev.type === 'chat.message' && !ev.message.mine) toast(`${ev.message.sender}: ${preview(ev.message)}`);
    refreshConvs();
  } else if (ev.type === 'chat.typing' && viewing && ev.conversationId === C.open) {
    const el = $('#typing'); if (!el) return;
    el.textContent = tr('Digitando…'); el.classList.add('live');
    clearTimeout(C.typingT); C.typingT = setTimeout(() => { el.textContent = tr('Mande a música que está tocando ↓'); el.classList.remove('live'); }, 4000);
  }
});
on('chat-unread', (n) => $$('[data-chat-badge]').forEach((b) => { b.textContent = n || ''; b.hidden = !n; }));
export async function initChatBadge() { if (S.token) refreshConvs().catch(() => {}); }

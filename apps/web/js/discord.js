// Discord Rich Presence (PC app only): "Ouvindo RizeTune — <música> por <artista>" in the user's Discord profile.
// The app talks to the Discord client running on this PC (src-tauri/src/discord.rs); nothing goes through a server.
// Settings live in localStorage `rt_discord`: { on, hidePaused, clientId }. Setup guide: docs/DISCORD.md
import { tr, trMsg } from './i18n.js';
import { $, esc, on, toast } from './core.js';
import { current, durSec, dsp, isPlaying, onAudio, positionMs } from './player.js';
import { buildActivity, sameActivity, trackInfo } from './discord-activity.js';

const invoke = window.__TAURI__?.core?.invoke;
export const DESKTOP = typeof invoke === 'function';
const KEY = 'rt_discord';

export function getDiscord() {
  try { return { on: true, hidePaused: false, clientId: '', ...JSON.parse(localStorage.getItem(KEY) || '{}') }; } catch { return { on: true, hidePaused: false, clientId: '' }; }
}
function saveDiscord(patch) {
  const c = { ...getDiscord(), ...patch };
  try { localStorage.setItem(KEY, JSON.stringify(c)); } catch { /* private mode */ }
  return c;
}

let status = null, last, timer = 0;
const call = (cmd, args) => invoke(cmd, args);

async function configure() {
  const c = getDiscord();
  try { status = await call('discord_config', { enabled: !!c.on, clientId: c.clientId || null }); }
  catch (e) { status = null; throw e; }
  last = undefined; push();
  return status;
}

function push() {
  clearTimeout(timer); timer = 0;
  const c = getDiscord();
  const t = current();
  let a = null;
  if (c.on && t) {
    const info = trackInfo(t);
    if (info) {
      const len = durSec() * 1000;
      if (len > 0) info.durationMs = Math.round(len);
      a = buildActivity(info, { playing: isPlaying(), positionMs: positionMs(), rate: dsp.rate || 1 }, { hidePaused: c.hidePaused });
    }
  }
  if (last !== undefined && sameActivity(a, last)) return;
  last = a;
  call('discord_set', { activity: a }).catch(() => {}); // the app throttles and retries on its own
}
// many events arrive together (track + state + seek): one update after they settle
const soon = () => { clearTimeout(timer); timer = setTimeout(push, 250); };

if (DESKTOP) {
  on('track', soon); on('state', soon); on('seek', soon); on('dsp', soon);
  onAudio('seeked', soon); onAudio('playing', soon); onAudio('ratechange', soon); onAudio('durationchange', soon);
  configure().catch(() => {}); // an older app without these commands: the card says so
}

// ---------------------------------------------------------------- Ajustes > Discord
const STATUS = (s) => {
  if (!s) return [tr('Indisponível nesta versão do app. Atualize o RizeTune para PC.'), 'off'];
  if (!s.configured) return [tr('ID não configurado'), 'off'];
  if (!s.enabled) return [tr('Desligado'), 'off'];
  if (s.connected) return [s.error === 'activity' ? tr`Conectado. O Discord recusou a atividade: ${trMsg(s.message)}` : tr('Conectado'), 'on'];
  if (s.error === 'rejected') return [s.message ? tr`O Discord recusou o ID (${trMsg(s.message)}). Confira o ID e salve de novo.` : tr('O Discord recusou o ID. Confira o ID e salve de novo.'), 'bad'];
  return [tr('Discord fechado. Conecta sozinho quando ele abrir.'), 'off'];
};

export function discordCard() {
  if (!DESKTOP) return '';
  const c = getDiscord();
  return `<section class="panel-card discord-card"><h3>Discord</h3>
    <p class="discord-status rt-tech" data-discord-status role="status" aria-live="polite"><i aria-hidden="true"></i><span>${tr('Verificando')}</span></p>
    <label class="check"><input type="checkbox" data-discord-on ${c.on ? 'checked' : ''}> <span>${tr('Mostrar no Discord o que estou ouvindo')}</span></label>
    <label class="check"><input type="checkbox" data-discord-paused ${c.hidePaused ? 'checked' : ''}> <span>${tr('Esconder quando pausado')}</span></label>
    <form class="form discord-id" data-discord-form>
      <label class="field-h rt-tech" for="discordId">${tr('ID do aplicativo do Discord')}</label>
      <div class="discord-id-row"><input id="discordId" name="appid" inputmode="numeric" autocomplete="off" spellcheck="false" pattern="[0-9]{15,25}" maxlength="25" placeholder="${tr('Ex.: 1234567890123456789')}" value="${esc(c.clientId)}">
      <button class="btn-ghost rt-tech">${tr('Salvar')}</button></div>
    </form>
    <div class="dim small discord-help" data-discord-help hidden>
      <p>${tr('Para aparecer no Discord, o RizeTune precisa de um ID de aplicativo (é grátis e leva um minuto):')}</p>
      <ol><li>${tr('Abra discord.com/developers/applications e clique em New Application. Dê o nome RizeTune.')}</li>
        <li>${tr('Copie o Application ID e cole aqui.')}</li>
        <li>${tr('Em Rich Presence › Art Assets, envie o logo do RizeTune com o nome <b>rizetune</b>.')}</li></ol>
      <p>${tr('O Discord precisa estar aberto neste PC.')}</p>
    </div>
    <p class="dim small">${tr('Só o nome da música, artista, álbum e capas públicas aparecem. Nada passa por servidor: o app fala direto com o Discord deste PC.')}</p>
  </section>`;
}

export function bindDiscord() {
  const card = $('.discord-card'); if (!card) return;
  const paint = (s) => {
    const [text, kind] = STATUS(s);
    const el = $('[data-discord-status]', card);
    el.dataset.state = kind; $('span', el).textContent = text;
    $('[data-discord-help]', card).hidden = !!s?.configured;
  };
  const refresh = () => (status !== null ? call('discord_status') : configure()).then((s) => { status = s; paint(s); }).catch(() => paint(null));
  refresh();
  const poll = setInterval(() => { if (!card.isConnected) clearInterval(poll); else refresh(); }, 2500);
  const apply = () => configure().then((s) => { paint(s); return true; }).catch((e) => { toast(String(e?.message ?? e), 'error'); paint(status); return false; });
  $('[data-discord-on]', card).addEventListener('change', (e) => { saveDiscord({ on: e.target.checked }); apply(); });
  $('[data-discord-paused]', card).addEventListener('change', (e) => { saveDiscord({ hidePaused: e.target.checked }); last = undefined; push(); });
  $('[data-discord-form]', card).addEventListener('submit', (e) => {
    e.preventDefault();
    const id = e.currentTarget.elements.appid.value.trim();
    if (id && !/^\d{15,25}$/.test(id)) { toast(tr('O ID do aplicativo tem só números (17 a 20 dígitos)'), 'error'); return; }
    saveDiscord({ clientId: id });
    apply().then((ok) => ok && toast(id ? tr('ID salvo') : tr('ID removido')));
  });
}

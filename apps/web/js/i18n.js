// Language of the app. The code is written in Portuguese and the other languages are dictionaries keyed by that text
// (/js/lang/). Everything the user reads goes through tr; a missing key shows the Portuguese text.
import EN, { MESSAGES } from './lang/en.js';

export const LANGS = { en: 'English', 'pt-BR': 'Português (Brasil)' };
const KEY = 'rt_lang';

function initial() {
  try {
    const asked = new URLSearchParams(location.search).get('lang'); // the PC app's first screen, where the language was picked
    if (LANGS[asked]) localStorage.setItem(KEY, asked);
    const saved = localStorage.getItem(KEY);
    if (LANGS[saved]) return saved;
    // rm_device is written by core.js after this module: when it is already there, this device used the app when it only
    // spoke Portuguese, and it stays that way until the user picks. A new device starts in the system's language.
    const l = localStorage.getItem('rm_device') || /^pt\b/i.test(navigator.language || '') ? 'pt-BR' : 'en';
    localStorage.setItem(KEY, l);
    return l;
  } catch { return 'pt-BR'; } // no storage (tests, private mode)
}
/** 'en' or 'pt-BR': also the locale for dates and numbers. */
export const lang = initial();
/** Texts are read all over the app, some only once: the page opens again in the new language. */
export function setLang(next) {
  if (!LANGS[next] || next === lang) return;
  try { localStorage.setItem(KEY, next); } catch { return; }
  const u = new URL(location.href); u.searchParams.delete('lang'); // it would win over the new choice
  if (u.href === location.href) location.reload(); else location.replace(u);
}

const fill = (s, v) => (v.length ? s.replace(/\{(\d+)\}/g, (m, i) => (i < v.length ? String(v[i]) : m)) : s);
/** The key of a template: tr`Usar ${name}` → "Usar {0}". */
export const keyOf = (parts) => parts.reduce((a, p, i) => `${a}{${i - 1}}${p}`);
export function translate(dict, s, v) {
  const key = typeof s === 'string' ? s : keyOf(s);
  return fill(dict?.[key] ?? key, v);
}
const dict = lang === 'en' ? EN : null;
/** tr('Início') or tr`Usar ${name}`. */
export const tr = (s, ...v) => translate(dict, s, v);
/** The same word with another meaning: trc('escola', 'Nota') reads the key "escola::Nota". */
export const trc = (ctx, s) => dict?.[`${ctx}::${s}`] ?? s;

const esc = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
let patterns;
export function translateMsg(messages, msg) {
  const s = String(msg ?? '');
  if (messages[s]) return messages[s];
  patterns ??= Object.entries(messages).filter(([k]) => k.includes('{0}'))
    .map(([k, to]) => [new RegExp(`^${k.split(/\{\d+\}/).map(esc).join('([\\s\\S]*?)')}$`), to, k.endsWith(': {0}')]);
  for (const [re, to, nested] of patterns) { // "source unavailable: {0}": what follows the colon is a message too
    const m = re.exec(s); if (m) return fill(to, nested ? [translateMsg(messages, m[1])] : m.slice(1));
  }
  return s;
}
/** A message that came as text from the server or the PC app. */
export const trMsg = (msg) => (dict ? translateMsg(MESSAGES, msg) : String(msg ?? ''));

/** Translate the texts written in index.html, once, before anything of the user is on the page. */
export function localize(root) {
  const walk = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
  for (let n = walk.nextNode(); n; n = walk.nextNode()) {
    const s = n.data.trim();
    if (s && dict[s] && !/^(SCRIPT|STYLE)$/.test(n.parentElement?.tagName)) n.data = n.data.replace(s, () => dict[s]);
  }
  for (const a of ['aria-label', 'title', 'placeholder', 'alt'])
    root.querySelectorAll(`[${a}]`).forEach((el) => { const to = dict[el.getAttribute(a)]; if (to) el.setAttribute(a, to); });
}
if (typeof document !== 'undefined' && document.documentElement) {
  document.documentElement.lang = lang;
  if (dict && document.body) localize(document.body);
}

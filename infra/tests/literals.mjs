// The string and template literals of a JS source, for i18n.test.mjs. A small lexer: it only has to tell strings,
// templates, comments and regular expressions apart, in this repo's own code.
const REGEX_AFTER = /(^|[=(,:;!&|?{}[+\-*%~^<>]|\b(return|typeof|case|in|of|do|else|void|delete|await))$/;

/** → [{ parts, line, quoted, wrap, ctx, before }]: parts = the static text (a plain string has one); quoted = '…' or "…"; wrap = 'tr', 'trc' or ''. */
export function literals(src) {
  const out = [];
  let i = 0, line = 1, code = ''; // code = the last bit of real code before the cursor, spaces squeezed
  const push = (c) => { code = (code + c).slice(-60); };
  const step = () => { if (src[i] === '\n') line++; return src[i++]; };
  const escaped = () => { // after a backslash
    const c = step();
    if (c === 'n') return '\n';
    if (c === 't') return '\t';
    if (c === 'x') { const h = src.slice(i, i + 2); i += 2; return String.fromCharCode(parseInt(h, 16)); }
    if (c === 'u') {
      const m = /^(?:\{([\da-f]+)\}|([\da-f]{4}))/i.exec(src.slice(i, i + 10));
      if (!m) return '';
      i += m[0].length; return String.fromCodePoint(parseInt(m[1] ?? m[2], 16));
    }
    return c === '\n' ? '' : c;
  };
  function template() {
    const before = code.trimEnd(), lit = { parts: [''], line, wrap: /(^|[^\w.$])tr$/.test(before) ? 'tr' : '', before };
    out.push(lit);
    while (i < src.length) {
      const c = step();
      if (c === '`') break;
      if (c === '\\') lit.parts[lit.parts.length - 1] += escaped();
      else if (c === '$' && src[i] === '{') { i++; code = '('; run('}'); lit.parts.push(''); } else lit.parts[lit.parts.length - 1] += c;
    }
    code = 'x';
  }
  function string(q) {
    const before = code.trimEnd(), ctx = /(?:^|[^\w.$])trc\('([^']*)',$/.exec(before)?.[1];
    const lit = { parts: [''], line, quoted: true, wrap: ctx != null ? 'trc' : /(^|[^\w.$])tr\($/.test(before) ? 'tr' : '', ctx, before };
    while (i < src.length) { const c = step(); if (c === q) break; lit.parts[0] += c === '\\' ? escaped() : c; }
    out.push(lit);
    push(/trc\($/.test(before) ? `'${lit.parts[0]}'` : 'x');
  }
  function run(end) {
    let depth = 0;
    while (i < src.length) {
      const c = step();
      if (c === end && !depth) return;
      if (c === '/' && src[i] === '/') { while (i < src.length && src[i] !== '\n') i++; } else if (c === '/' && src[i] === '*') { step(); while (i < src.length && !(src[i] === '*' && src[i + 1] === '/')) step(); i += 2; } else if (c === '/' && REGEX_AFTER.test(code.trimEnd())) {
        for (let set = false; i < src.length;) { const r = step(); if (r === '\\') step(); else if (r === '[') set = true; else if (r === ']') set = false; else if (r === '/' && !set) break; }
        push('x');
      } else if (c === '`') template();
      else if (c === '"' || c === "'") string(c);
      else { if (c === '{') depth++; else if (c === '}') depth--; push(/\s/.test(c) ? ' ' : c); }
    }
  }
  run('');
  return out;
}

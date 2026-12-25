// Kagune visualizer: tentacles that grow from behind the cover and carry every hit to their tips. kagune-body.js moves them
// with the rhythm (rhythm.js), kagune-glsl.js has the shaders. Without WebGL 2 the flat drawing of kagune2d.js takes over.
import { calm } from './core.js';
import { ARMS, Body, DISC, SEG } from './kagune-body.js';
import * as G from './kagune-glsl.js';
import { startFlat, stopFlat } from './kagune2d.js';

const ROUND = 20, CELLS = 420, DEPTH = 3.1; // points around a tentacle, cells adrift, distance of the camera

/**
 * Draws one state of the body. `null` when this browser has no WebGL 2. The graphics driver takes most of a second to
 * prepare the shaders the first time: `ready()` says when it is done, without making the page wait; then `finish()` gives the painter.
 */
export function painter(canvas) {
  const gl = canvas.getContext('webgl2', { alpha: true, premultipliedAlpha: true, antialias: false, depth: false, powerPreference: 'high-performance' });
  if (!gl) return null;
  const half = gl.getExtension('EXT_color_buffer_float') || gl.getExtension('EXT_color_buffer_half_float');
  const make = (vs, fs) => {
    const p = gl.createProgram();
    for (const [type, src] of [[gl.VERTEX_SHADER, vs], [gl.FRAGMENT_SHADER, fs]]) { const s = gl.createShader(type); gl.shaderSource(s, G.HEAD + src); gl.compileShader(s); gl.attachShader(p, s); p[type] = s; }
    gl.linkProgram(p); return p;
  };
  const progs = [[G.FULL_VS, G.BACK_FS], [G.ARM_VS, G.ARM_FS], [G.CELL_VS, G.CELL_FS], [G.FULL_VS, G.TRAIL_FS], [G.FULL_VS, G.DOWN_FS], [G.FULL_VS, G.UP_FS], [G.FULL_VS, G.FINAL_FS]].map((x) => make(...x)); // all at once: the driver works on them side by side
  const later = gl.getExtension('KHR_parallel_shader_compile');
  const done = []; // reading a finished one back still takes a moment: one per call
  const sent = gl.fenceSync(gl.SYNC_GPU_COMMANDS_COMPLETE, 0); gl.flush(); // until the driver got here, any question about the shaders would wait for it
  return { ready: () => {
    if (!later || gl.isContextLost()) return true;
    if (!done.length && gl.getSyncParameter(sent, gl.SYNC_STATUS) !== gl.SIGNALED) return false;
    const p = progs[done.length]; if (p && gl.getProgramParameter(p, later.COMPLETION_STATUS_KHR)) done.push(check(gl, p));
    return done.length === progs.length;
  }, finish: () => build(gl, half, progs.map((p, i) => done[i] ?? check(gl, p))) };
}
function check(gl, p) {
  if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getShaderInfoLog(p[gl.VERTEX_SHADER]) || gl.getShaderInfoLog(p[gl.FRAGMENT_SHADER]) || gl.getProgramInfoLog(p));
  const u = {}; for (let i = 0, n = gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS); i < n; i++) { const k = gl.getActiveUniform(p, i).name; u[k.replace('[0]', '')] = gl.getUniformLocation(p, k); }
  return { p, u };
}
function build(gl, half, [back, arm, cell, trail, down, up, final]) {
  const uv = new Float32Array((SEG + 1) * (ROUND + 1) * 2), idx = new Uint16Array(SEG * ROUND * 6);
  for (let k = 0, i = 0; k <= SEG; k++) for (let j = 0; j <= ROUND; j++) { uv[i++] = k; uv[i++] = j / ROUND; }
  for (let k = 0, i = 0; k < SEG; k++) for (let j = 0; j < ROUND; j++) { const a = k * (ROUND + 1) + j, b = a + ROUND + 1; idx.set([a, b, a + 1, a + 1, b, b + 1], i); i += 6; }
  const mesh = gl.createVertexArray(), none = gl.createVertexArray();
  gl.bindVertexArray(mesh);
  gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer()); gl.bufferData(gl.ARRAY_BUFFER, uv, gl.STATIC_DRAW); gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
  gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, gl.createBuffer()); gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, idx, gl.STATIC_DRAW);

  const [inner, type] = half ? [gl.RGBA16F, gl.HALF_FLOAT] : [gl.RGBA8, gl.UNSIGNED_BYTE];
  const target = (w, h) => {
    const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t); gl.texImage2D(gl.TEXTURE_2D, 0, inner, w, h, 0, gl.RGBA, type, null);
    for (const [k, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, k, v);
    const f = gl.createFramebuffer(); gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t, 0); gl.clearColor(0, 0, 0, 0); gl.clear(gl.COLOR_BUFFER_BIT);
    return { t, f, w, h, free() { gl.deleteTexture(t); gl.deleteFramebuffer(f); } };
  };
  let W = 0, H = 0, scene, ms, trails, downs, ups;
  const free = () => { if (!scene) return; for (const x of [scene, ...trails, ...downs, ...ups]) x.free(); gl.deleteFramebuffer(ms.f); gl.deleteRenderbuffer(ms.c); gl.deleteRenderbuffer(ms.d); };
  const size = (w, h) => {
    if (w === W && h === H) return;
    free(); W = w; H = h; scene = target(w, h);
    const samples = Math.min(4, gl.getInternalformatParameter(gl.RENDERBUFFER, inner, gl.SAMPLES)[0] ?? 0), store = (fmt) => { const b = gl.createRenderbuffer(); gl.bindRenderbuffer(gl.RENDERBUFFER, b); gl.renderbufferStorageMultisample(gl.RENDERBUFFER, samples, fmt, w, h); return b; };
    ms = { f: gl.createFramebuffer(), c: store(inner), d: store(gl.DEPTH_COMPONENT24) };
    gl.bindFramebuffer(gl.FRAMEBUFFER, ms.f); gl.framebufferRenderbuffer(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.RENDERBUFFER, ms.c); gl.framebufferRenderbuffer(gl.FRAMEBUFFER, gl.DEPTH_ATTACHMENT, gl.RENDERBUFFER, ms.d);
    const at = (d) => target(Math.max(2, Math.round(w / d)), Math.max(2, Math.round(h / d)));
    trails = [at(3), at(3)]; downs = [6, 12, 24, 48].map(at); ups = [3, 6, 12, 24].map(at);
  };
  const pass = (prog, to, tex, old) => {
    gl.bindFramebuffer(gl.FRAMEBUFFER, to?.f ?? null); gl.viewport(0, 0, to?.w ?? W, to?.h ?? H); gl.useProgram(prog.p);
    gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, tex.t); gl.uniform1i(prog.u.uTex, 0);
    if (old) { gl.activeTexture(gl.TEXTURE1); gl.bindTexture(gl.TEXTURE_2D, old.t); gl.uniform1i(prog.u.uOld, 1); }
    if (prog.u.uStep) gl.uniform2f(prog.u.uStep, 1 / tex.w, 1 / tex.h);
  };
  const waves = new Float32Array(24);

  /** s: { body, r (rhythm), time, dt, progress, cover: 0 | -1, mood: [r, g, b] }, w × h in real pixels. Returns the radius of the disc (1 = half the short side). */
  const draw = (s, w, h) => {
    size(w, h);
    const { body, r } = s, m = Math.min(w, h), hx = w / m, hy = h / m, { zoom, disc } = body;
    const sway = Math.sin(body.clock * Math.PI / 4) * 0.012, common = ({ u }) => {
      gl.uniform1f(u.uTime, s.time % 3600); gl.uniform1f(u.uKick, r.kick); gl.uniform1f(u.uHat, r.hat); gl.uniform1f(u.uLevel, r.level); gl.uniform1f(u.uDrop, r.drop); gl.uniform1f(u.uFlow, body.flow);
      gl.uniform2f(u.uHalf, hx, hy); gl.uniform4f(u.uView, DEPTH / hx * zoom, DEPTH / hy * zoom, DEPTH, sway);
    };
    body.waves.forEach((v, i) => { waves[i * 4] = v.at; waves[i * 4 + 1] = v.at > 1.4 ? 0 : v.s * (v.snare ? 0.55 : 1) * Math.min(1, v.age / 0.04); });
    // ---- the scene: smoke, tentacles, cells
    gl.bindFramebuffer(gl.FRAMEBUFFER, ms.f); gl.viewport(0, 0, w, h); gl.disable(gl.BLEND); gl.depthMask(true); gl.clear(gl.DEPTH_BUFFER_BIT);
    gl.disable(gl.DEPTH_TEST); gl.bindVertexArray(none); gl.useProgram(back.p); common(back); gl.uniform3fv(back.u.uMood, s.mood ?? [0.4, 0.05, 0.08]); gl.drawArrays(gl.TRIANGLES, 0, 3);
    gl.enable(gl.DEPTH_TEST); gl.depthFunc(gl.LESS); gl.bindVertexArray(mesh); gl.useProgram(arm.p); common(arm); gl.uniform4fv(arm.u.uWave, waves); gl.uniform2f(arm.u.uRes, w, h); gl.uniform1f(arm.u.uDisc, disc);
    ARMS.forEach((a, i) => { gl.uniform4fv(arm.u.uP, body.p[i]); gl.uniform4fv(arm.u.uN, body.n[i]); gl.uniform1f(arm.u.uBack, a.z < -0.3 ? 1 : 0); gl.uniform1f(arm.u.uSeed, i * 7.3); gl.drawElements(gl.TRIANGLES, idx.length, gl.UNSIGNED_SHORT, 0); });
    gl.depthMask(false); gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE); gl.bindVertexArray(none); gl.useProgram(cell.p); common(cell); gl.uniform1f(cell.u.uPx, m / 2); gl.drawArrays(gl.POINTS, 0, CELLS);
    gl.disable(gl.BLEND); gl.disable(gl.DEPTH_TEST);
    gl.bindFramebuffer(gl.READ_FRAMEBUFFER, ms.f); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, scene.f); gl.blitFramebuffer(0, 0, w, h, 0, 0, w, h, gl.COLOR_BUFFER_BIT, gl.NEAREST);
    // ---- the light around it
    trails.reverse(); pass(trail, trails[0], scene, trails[1]); gl.uniform1f(trail.u.uKeep, Math.exp(-s.dt * 7)); gl.drawArrays(gl.TRIANGLES, 0, 3);
    downs.forEach((to, i) => { pass(down, to, i ? downs[i - 1] : trails[0]); gl.drawArrays(gl.TRIANGLES, 0, 3); });
    for (let i = 3; i >= 0; i--) { pass(up, ups[i], i === 3 ? downs[3] : ups[i + 1], i ? downs[i - 1] : trails[0]); gl.uniform1f(up.u.uKeep, 0.72); gl.drawArrays(gl.TRIANGLES, 0, 3); }
    // ---- the picture
    pass(final, null, scene, ups[0]); common(final);
    gl.uniform1f(final.u.uDisc, disc); gl.uniform1f(final.u.uCover, s.cover); gl.uniform1f(final.u.uProg, s.progress); gl.uniform2f(final.u.uShock, disc + body.shock * 2.4, body.ring);
    gl.drawArrays(gl.TRIANGLES, 0, 3);
    return disc;
  };
  return { draw, gl, free: () => { free(); } };
}

let raf = 0, stopIt = null;
const gpus = new WeakMap(); // a canvas keeps its context for life: the painter too
const get = (canvas) => { if (!gpus.has(canvas)) { let g; try { g = painter(canvas); } catch (e) { console.warn('kagune', e); g = null; } gpus.set(canvas, g); } return gpus.get(canvas); };
let scale = 1;              // how much of the resolution this machine keeps up with: found once, kept while the page is open

/** `rhythm()` gives the rhythm of this moment (null before the first play), `info()` the song: { title, artist, cover, pos, dur, playing }. */
export function startKagune(canvas, rhythm, info) {
  stopKagune();
  let gpu = get(canvas);
  if (gpu?.finish) {
    let ok = true; try { ok = gpu.ready(); } catch { /* finish() says what is wrong */ }
    if (!ok) { // the first time: look again every frame, the page stays alive meanwhile
      const again = requestAnimationFrame(() => startKagune(canvas, rhythm, info)); stopIt = () => cancelAnimationFrame(again); return;
    }
    try { gpu = gpu.finish(); } catch (e) { console.warn('kagune', e); gpu = null; }
    gpus.set(canvas, gpu);
  }
  if (!gpu) { // a canvas that failed with WebGL may refuse a 2D context: draw on another
    const flat = canvas.nextElementSibling?.matches?.('.kagune-flat') ? canvas.nextElementSibling : Object.assign(document.createElement('canvas'), { className: 'milkdrop kagune-flat' });
    canvas.after(flat); startFlat(flat, rhythm, info); stopIt = () => { stopFlat(); flat.remove(); };
    return;
  }
  const still = calm(), body = new Body(), card = document.createElement('div'), pic = new Image(), gaps = [];
  pic.className = 'kagune-art'; pic.alt = ''; pic.hidden = true; canvas.before(pic); // the cover, seen through the open middle of the picture
  card.className = 'kagune-card'; card.setAttribute('aria-hidden', 'true'); card.innerHTML = '<b></b><span></span>'; canvas.after(card);
  let last = 0, shown = '', art = false, posed = false, rest = null, box = 0;
  const frame = (now) => {
    const dt = Math.min(0.05, Math.max(0.001, (now - (last || now - 16)) / 1000)), gap = now - last; last = now;
    const w = canvas.clientWidth, h = canvas.clientHeight; if (!w || !h) return;
    const t = info(), key = `${t.title}\n${t.artist}\n${t.cover}`;
    if (key !== shown) {
      shown = key; card.firstChild.textContent = t.title ?? ''; card.lastChild.textContent = t.artist ?? '';
      art = false; pic.hidden = true;
      if (t.cover) { pic.onload = () => { if (shown === key) { art = true; pic.hidden = false; if (still) requestAnimationFrame(frame); } }; pic.src = t.cover; }
    }
    // the picture gets smaller on a machine that can't keep up, before the motion does: too slow, or not in step with the screen
    if (!still && gap > 0 && gap < 200 && gaps.push(gap) === 120) {
      const g = gaps.splice(0).slice(12).sort((a, b) => a - b), beat = g[g.length >> 3], late = g.filter((x) => x > beat * 1.6).length / g.length;
      if ((g[g.length >> 1] > 21 || late > 0.15) && scale > 0.45) scale *= 0.8;
    }
    const dpr = Math.min(devicePixelRatio || 1, 2, Math.sqrt(2_300_000 / (w * h))) * scale, W = Math.round(w * dpr), H = Math.round(h * dpr);
    if (canvas.width !== W || canvas.height !== H) { canvas.width = W; canvas.height = H; }
    const r = (!still && rhythm?.()) || (rest ??= { bands: new Float32Array(48).fill(still ? 0.4 : 0), level: still ? 0.35 : 0, energy: still ? 0.35 : 0, bass: 0, kick: 0, snare: 0, hat: 0, drop: 0, kicks: 0, snares: 0, drops: 0, beats: 0, bar: 0, bpm: 0, locked: false, clock: 0 });
    if (!still) body.step(r, dt, w / h); else if (!posed) { posed = true; for (let i = 0; i < 40; i++) body.step(r, 0.05, w / h); }
    const disc = gpu.draw({ body, r, time: now / 1000, dt, progress: t.dur > 0 ? Math.min(1, t.pos / t.dur) : 0, cover: art ? 0 : -1 }, W, H);
    const side = Math.ceil(DISC * 1.2 * Math.min(w, h)); if (side !== box) { box = side; pic.style.width = pic.style.height = `${side}px`; }
    pic.style.transform = `scale(${((disc * Math.min(w, h) + 2) / side).toFixed(4)})`; // only the compositor works for this
  };
  const loop = (now) => { raf = requestAnimationFrame(loop); frame(now); };
  const timer = still ? setInterval(() => frame(performance.now()), 1000) : 0; // reduced motion: a still picture, refreshed for the song and its progress
  const seen = () => { cancelAnimationFrame(raf); raf = 0; if (!document.hidden && !still) { last = 0; raf = requestAnimationFrame(loop); } };
  document.addEventListener('visibilitychange', seen);
  if (still) requestAnimationFrame(frame); else seen();
  stopIt = () => { cancelAnimationFrame(raf); raf = 0; clearInterval(timer); document.removeEventListener('visibilitychange', seen); card.remove(); pic.onload = null; pic.remove(); };
}
export function stopKagune() { stopIt?.(); stopIt = null; }

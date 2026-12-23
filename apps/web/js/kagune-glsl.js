// The shaders of the kagune (GLSL ES 3.00: WebGL 2 here, OpenGL ES 3 on Android, where ui/KaguneGlsl.kt holds the same
// text; infra/tests/kagune.test.mjs compares them).
export const HEAD = `#version 300 es
precision highp float;
precision highp int;
const float PI = 3.14159265;
float hash(vec2 p) { vec3 q = fract(vec3(p.xyx) * 0.1031); q += dot(q, q.yzx + 33.33); return fract((q.x + q.y) * q.z); }
float noise(vec2 p) {
  vec2 i = floor(p), f = fract(p); f = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash(i), hash(i + vec2(1, 0)), f.x), mix(hash(i + vec2(0, 1)), hash(i + vec2(1, 1)), f.x), f.y);
}
float fbm(vec2 p) { float s = 0.0, a = 0.5; for (int i = 0; i < 4; i++) { s += a * noise(p); p = mat2(1.6, 1.2, -1.2, 1.6) * p + 7.1; a *= 0.5; } return s; }
`;

/** One triangle over the whole screen. */
export const FULL_VS = `out vec2 vUV;
void main() { vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)); vUV = p; gl_Position = vec4(p * 2.0 - 1.0, 0.9999, 1.0); }
`;

/** Behind everything: ink with a slow red smoke that the kicks light from the middle. */
export const BACK_FS = `in vec2 vUV; out vec4 o;
uniform vec2 uHalf; uniform float uTime, uKick, uLevel, uDrop, uFlow; uniform vec3 uMood;
void main() {
  vec2 p = (vUV * 2.0 - 1.0) * uHalf; float r = length(p);
  vec2 q = p * 1.15 - normalize(p + 1e-4) * uFlow * 0.35;
  float w = fbm(q + vec2(uTime * 0.03, -uTime * 0.02)), s = fbm(q * 1.4 + w * 2.6 + vec2(-uTime * 0.02, uTime * 0.035));
  s = smoothstep(0.38, 0.95, s);
  float lit = exp(-r * r * 0.9);
  vec3 c = vec3(0.010, 0.007, 0.009) + uMood * 0.05 * exp(-r * 0.8);
  c += vec3(0.26, 0.008, 0.026) * s * (0.02 + 0.50 * lit * (0.20 + 0.6 * uLevel + 0.8 * uKick + uDrop));
  c += vec3(0.42, 0.015, 0.045) * lit * lit * lit * (0.05 + 0.24 * uKick + 0.35 * uDrop);
  o = vec4(c, 0.0);
}
`;

export const ARM_VS = `layout(location = 0) in vec2 aUV;
uniform vec4 uP[57]; uniform vec4 uN[57]; uniform vec4 uView;
out vec3 vPos, vNor, vTan; out vec3 vUV;
void main() {
  int k = int(aUV.x + 0.5); vec4 p = uP[k], n = uN[k];
  vec3 t = normalize(uP[min(k + 1, 56)].xyz - uP[max(k - 1, 0)].xyz), b = normalize(cross(t, n.xyz)), m = cross(b, t);
  float a = aUV.y * 2.0 * PI;
  vec3 dir = cos(a) * m * 0.80 + sin(a) * b;
  vec3 pos = p.xyz + dir * p.w;
  vPos = pos; vNor = normalize(cos(a) * m / 0.80 + sin(a) * b); vTan = t; vUV = vec3(float(k) / 56.0, aUV.y, n.w);
  float w = uView.z - pos.z;
  gl_Position = vec4(pos.xy * uView.xy, w * (0.5 - pos.z * 0.2), w);
}
`;

/** Wet scaled hide: overlapping scales that point to the tip, veins that carry the hits, light from above and red from behind. */
export const ARM_FS = `in vec3 vPos, vNor, vTan; in vec3 vUV; out vec4 o;
uniform vec4 uWave[6]; uniform vec4 uView; uniform float uTime, uKick, uHat, uLevel, uDrop, uBack, uSeed, uDisc; uniform vec2 uHalf, uRes;
// height of the scale on top at p and how close its edge is (rows of scales, each row half a scale aside, tips over the next row)
vec2 scale(vec2 p) {
  for (int j = 1; j >= 0; j--) {
    float row = floor(p.y) - float(j); vec2 q = vec2(p.x + 0.5 * mod(row, 2.0), p.y - row);
    q.x = fract(q.x) - 0.5; float y = q.y / 1.72;
    float w = 0.60 * sqrt(max(0.0, 1.0 - pow(y, 2.4))) - abs(q.x);
    if (w > 0.0) return vec2(0.35 + 0.65 * y + 0.35 * sqrt(w), w);
  }
  return vec2(0.0);
}
void main() {
  if (vPos.z < 0.0 && length((gl_FragCoord.xy / uRes * 2.0 - 1.0) * uHalf) < uDisc) discard; // behind the cover
  vec3 N = normalize(vNor), T = normalize(vTan), B = normalize(cross(N, T)), V = normalize(vec3(0, 0, uView.z) - vPos);
  float u = vUV.x, fade = smoothstep(1.0, 0.72, u);
  vec2 s = vec2(vUV.y * 9.0, vUV.z * 1.55);
  vec2 h = scale(s); float e = 0.05;
  float hx = scale(s + vec2(e, 0)).x - h.x, hy = scale(s + vec2(0, e)).x - h.x;
  N = normalize(N - (B * clamp(hx / e, -3.0, 3.0) * 0.34 + T * clamp(hy / e, -3.0, 3.0) * 0.26) * fade);
  float groove = mix(1.0, smoothstep(0.0, 0.16, h.y), fade);
  // light that travels with every hit
  float run = 0.0;
  for (int i = 0; i < 6; i++) { float d = (u - uWave[i].x) / 0.055; run += uWave[i].y * exp(-d * d) * (d > 0.0 ? 1.0 : 1.0 / (1.0 + d * d * 0.5)); }
  vec2 vq = vec2(sin(vUV.y * 2.0 * PI), cos(vUV.y * 2.0 * PI)) * 1.3 + vec2(vUV.z * 0.32, uSeed);
  float vein = pow(1.0 - abs(2.0 * fbm(vq + fbm(vq * 1.7) * 0.9) - 1.0), 9.0);
  // hide: nearly black at the root, blood towards the tip, bone-pale at the very end
  float hue = noise(floor(s) * 0.7 + uSeed) * 0.5 + 0.5 * h.x;
  vec3 hide = mix(vec3(0.050, 0.004, 0.010), vec3(0.46, 0.012, 0.042), smoothstep(0.0, 0.62, u) * 0.75 + 0.25 * hue);
  hide = mix(hide, vec3(0.95, 0.30, 0.24), smoothstep(0.80, 1.0, u) * 0.8);
  vec3 L1 = normalize(vec3(-0.45, 0.85, 0.75)), L2 = normalize(-vec3(vPos.xy, 0.0) + vec3(0, 0, 0.25));
  float d1 = max(0.0, dot(N, L1)), d2 = max(0.0, dot(N, L2)), nv = max(0.0, dot(N, V)), rim = pow(1.0 - nv, 3.0);
  float gl = 34.0 + 60.0 * hue;
  float s1 = pow(max(0.0, dot(N, normalize(L1 + V))), gl), s2 = pow(max(0.0, dot(N, normalize(L2 + V))), 22.0);
  vec3 c = hide * (0.10 + 1.15 * d1 + 0.55 * d2 * (0.5 + uLevel + uKick)) * mix(0.30, 1.0, groove);
  c += vec3(1.0, 0.86, 0.80) * s1 * (0.10 + 0.75 * hue * hue + 0.6 * uHat * hue) * groove + vec3(1.0, 0.10, 0.14) * s2 * 0.45;
  c += vec3(1.0, 0.045, 0.09) * rim * (0.22 + 0.35 * uLevel + 0.25 * uKick + uDrop * 0.4);
  // what glows from inside: the veins and the gaps between the scales, brightest where a hit passes
  float core = vein * (0.5 + 0.5 * groove) + (1.0 - groove) * 0.55;
  c += vec3(1.0, 0.045, 0.075) * core * (0.10 + 0.35 * uLevel + 1.15 * run + 0.5 * uDrop);
  c += vec3(1.0, 0.09, 0.09) * run * run * 0.10 + vec3(1.0, 0.62, 0.50) * vein * run * run * 0.9;
  c *= smoothstep(0.24, 0.62, length(vPos.xy) + max(0.0, vPos.z) * 2.0) * mix(1.0, 0.42, uBack) * smoothstep(-1.5, 0.1, vPos.z);
  o = vec4(c, 1.0);
}
`;

/** Cells adrift around the body: they leave with the kicks and shine with the hats. */
export const CELL_VS = `uniform vec4 uView; uniform vec2 uHalf; uniform float uFlow, uTime, uHat, uPx;
out vec2 vA;
void main() {
  float i = float(gl_VertexID), h1 = hash(vec2(i, 1.7)), h2 = hash(vec2(i, 5.3)), h3 = hash(vec2(i, 9.1)), h4 = hash(vec2(i, 13.7));
  float k = fract(h1 + uFlow * (0.10 + 0.22 * h2)), far = length(uHalf) * 1.1, r = mix(0.25, far, pow(k, 1.25));
  float a = h3 * 2.0 * PI + 0.35 * sin(uTime * (0.1 + 0.2 * h2) + h4 * 6.0) + k * 0.7 * (h2 > 0.5 ? 1.0 : -1.0);
  vec3 p = vec3(cos(a) * r, sin(a) * r, mix(-1.1, 1.15, h4));
  float w = uView.z - p.z, big = pow(h2, 7.0);
  gl_Position = vec4(p.xy * uView.xy, w * (0.5 - p.z * 0.2), w);
  gl_PointSize = max(1.5, (0.008 + 0.050 * big) * uPx * uView.z / w);
  if (p.z < 0.0 && length(p.xy) * uView.z / w < 0.36) gl_Position = vec4(9.0, 9.0, 9.0, 1.0); // behind the cover
  vA = vec2(smoothstep(0.0, 0.12, k) * smoothstep(1.0, 0.7, k) * mix(0.9, 0.30, big) * min(0.62, 0.30 + 0.45 * h3 + 0.8 * uHat * h4), big);
}
`;
export const CELL_FS = `in vec2 vA; out vec4 o;
void main() {
  float d = length(gl_PointCoord * 2.0 - 1.0); if (d > 1.0) discard;
  float body = smoothstep(1.0, 0.72, d) * mix(1.0, 0.45 + 0.55 * smoothstep(0.15, 0.75, d), step(0.02, vA.y));
  o = vec4(mix(vec3(1.0, 0.24, 0.20), vec3(0.62, 0.020, 0.055), step(0.02, vA.y)) * body * vA.x, 0.0);
}
`;

/** The light that stays: what is bright now over what was, drifting outwards. */
export const TRAIL_FS = `in vec2 vUV; out vec4 o; uniform sampler2D uTex, uOld; uniform float uKeep;
void main() {
  vec3 c = texture(uTex, vUV).rgb; c *= smoothstep(0.55, 1.35, max(c.r, max(c.g, c.b)));
  vec3 old = texture(uOld, (vUV - 0.5) * 0.988 + 0.5).rgb * uKeep;
  o = vec4(max(c, old - 0.002), 1.0);
}
`;
export const DOWN_FS = `in vec2 vUV; out vec4 o; uniform sampler2D uTex; uniform vec2 uStep;
void main() {
  o = texture(uTex, vUV) * 0.5 + 0.125 * (texture(uTex, vUV + uStep) + texture(uTex, vUV - uStep) + texture(uTex, vUV + vec2(uStep.x, -uStep.y)) + texture(uTex, vUV + vec2(-uStep.x, uStep.y)));
}
`;
export const UP_FS = `in vec2 vUV; out vec4 o; uniform sampler2D uTex, uOld; uniform vec2 uStep; uniform float uKeep;
void main() {
  vec4 s = texture(uTex, vUV) * 0.25;
  s += 0.125 * (texture(uTex, vUV + vec2(uStep.x, 0)) + texture(uTex, vUV - vec2(uStep.x, 0)) + texture(uTex, vUV + vec2(0, uStep.y)) + texture(uTex, vUV - vec2(0, uStep.y)));
  s += 0.0625 * (texture(uTex, vUV + uStep) + texture(uTex, vUV - uStep) + texture(uTex, vUV + vec2(uStep.x, -uStep.y)) + texture(uTex, vUV + vec2(-uStep.x, uStep.y)));
  o = s * uKeep + texture(uOld, vUV);
}
`;

/** Everything together. The cover sits where nothing is in front of it: uCover 1 = a texture, 0 = left open (the page shows
 *  it behind the canvas), -1 = there is none, an eye takes its place. */
export const FINAL_FS = `in vec2 vUV; out vec4 o;
uniform sampler2D uTex, uOld, uArt; uniform vec2 uHalf, uShock; uniform float uDisc, uCover, uProg, uKick, uSnare, uLevel, uTime, uDrop;
vec3 tone(vec3 x) { return clamp(x * (2.51 * x + 0.03) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0); }
vec3 eye(vec2 p) {
  float r = length(p), a = atan(p.y, p.x), pupil = 0.26 + 0.12 * uKick;
  float fib = fbm(vec2(a * 9.0, r * 2.2 - uTime * 0.05)) * 0.7 + 0.3 * noise(vec2(a * 34.0, r * 5.0));
  vec3 c = mix(vec3(0.95, 0.05, 0.09), vec3(0.16, 0.0, 0.02), smoothstep(pupil, 0.78, r)) * (0.35 + 1.1 * fib);
  c *= smoothstep(pupil, pupil + 0.05, r) * smoothstep(0.80, 0.70, r);
  return c + vec3(1.0, 0.08, 0.12) * exp(-pow((r - pupil) / 0.05, 2.0)) * (0.35 + uLevel) + vec3(0.9) * smoothstep(0.10, 0.05, length(p - vec2(-0.26, 0.34)));
}
void main() {
  vec2 p = (vUV * 2.0 - 1.0) * uHalf; float r = length(p);
  // a ring of pressure bends the picture as it leaves the cover
  float ring = (r - uShock.x) / 0.16; vec2 uv = vUV - normalize(p + 1e-4) / uHalf * exp(-ring * ring) * ring * uShock.y * 0.055;
  vec2 ab = (vUV - 0.5) * (0.0015 + 0.0065 * uKick * uKick + 0.010 * uDrop);
  vec4 sc = texture(uTex, uv);
  vec3 c = vec3(texture(uTex, uv + ab).r, sc.g, texture(uTex, uv - ab).b);
  vec3 glow = texture(uOld, uv).rgb;
  float px = 1.5 / 540.0, in_ = smoothstep(uDisc + px, uDisc - px, r) * (1.0 - sc.a);
  vec3 art = vec3(0.0);
  if (uCover > 0.5) art = pow(texture(uArt, vec2(p.x, -p.y) / uDisc * 0.5 + 0.5).rgb, vec3(2.2)) * 0.9; else if (uCover < -0.5) art = eye(p / uDisc);
  // the edge of the disc: a thin ring that lights up with the kick, and how far the song is
  float edge = exp(-pow((r - uDisc) / 0.006, 2.0)), halo = exp(-max(0.0, r - uDisc) * 16.0) * step(uDisc, r);
  float at = fract(atan(p.x, p.y) / (2.0 * PI) + 1.0), track = exp(-pow((r - uDisc - 0.030) / 0.0045, 2.0));
  float front = 1.0 - sc.a;
  c = mix(c, art, in_);
  c += front * (vec3(1.0, 0.72, 0.66) * edge * (0.30 + 0.9 * uKick) + vec3(1.0, 0.05, 0.09) * halo * (0.10 + 0.55 * uKick + 0.15 * uLevel));
  c += front * track * (at < uProg ? vec3(1.0, 0.10, 0.13) * 1.3 : vec3(0.16, 0.13, 0.12));
  c += glow * (0.30 + 0.16 * uKick) * mix(1.0, 0.30, in_);
  c *= 1.0 - 0.42 * smoothstep(0.55, 1.35, length((vUV - 0.5) * vec2(1.5, 1.35)));
  c = pow(tone(c * 1.12), vec3(1.0 / 2.2));
  c += (hash(vUV * 913.0 + fract(uTime)) - 0.5) * 0.022;
  // open where the page shows the cover: only the light is added there
  float open = uCover > -0.5 && uCover < 0.5 ? in_ : 0.0;
  o = vec4(max(c, 0.0) * mix(1.0, 0.8, open), 1.0 - open);
}
`;

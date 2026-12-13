// RizeTune motion + colour tokens — "20区 · Ink & Kakugan" (Framer Motion / Motion One compatible). Spec: docs/DESIGN.md.
// Rules: motion is a cut, not a float — short, linear-ish, clip-path wipes and hard steps; no springs, no blur, no glow.
// Animate transform/opacity/clip-path only; pause everything when hidden; respect reduced motion (durations → 0).
export const rizeMotion = {
  cut: { duration: 0.14, ease: [0.2, 0.8, 0.2, 1] },   // buttons, chips, cards stepping up-left (translate -3px)
  wipe: { duration: 0.18, ease: [0.2, 0.8, 0.2, 1] },  // view enter (clip-path inset from the left), modals, toasts, Now Playing
  side: { duration: 0.24, ease: [0.2, 0.8, 0.2, 1] },  // Ghoul ↔ Humano iris transition
  sheet: { duration: 0.2, ease: [0.2, 0.8, 0.2, 1] },  // queue drawer
  iris: { duration: 0.16, ease: [0.2, 0.8, 0.2, 1] },  // play button: iris .82 (paused) → 1 (playing)
  ambient: { duration: 0.4, ease: 'linear' },           // cover-colour tint of the Now Playing screentone
} as const;

/** Both sides. Ghoul is the default; Humano is the paper version. `ink` is always the Ghoul set (dock, Now Playing, mini). */
export const rizeSides = {
  ghoul: {
    page: '#0b0a0a', sheet: '#131111', sheet2: '#1c1919',
    ink: '#ece4d8', ink2: '#a69e93', ink3: '#8a8279',
    rule: 'rgba(236,228,216,.14)', rule2: 'rgba(236,228,216,.26)',
    kakugan: '#e0142f', kakuganInk: '#f03a4c', kakuganBtn: '#b8102a', kakuganDeep: '#5c0915', onKakugan: '#ece4d8',
    ok: '#7fd18b', warn: '#e0a43a',
  },
  human: {
    page: '#ebe3d6', sheet: '#e1d8c9', sheet2: '#d6ccbb',
    ink: '#0b0a0a', ink2: '#4a4540', ink3: '#615a52',
    rule: 'rgba(11,10,10,.16)', rule2: 'rgba(11,10,10,.32)',
    kakugan: '#c20e27', kakuganInk: '#a80c22', kakuganBtn: '#c20e27', kakuganDeep: '#f3c9cd', onKakugan: '#ece4d8',
    ok: '#2f7a3b', warn: '#9a6512',
  },
} as const;
export type RizeSide = keyof typeof rizeSides;

/** @deprecated kept for older imports; equals the Ghoul side. */
export const rizeColors = rizeSides.ghoul;

export const rizeFonts = {
  display: 'Rajdhani', tech: 'Rajdhani', body: 'Inter',
  kanji: '"Yu Mincho", "YuMincho", "Hiragino Mincho ProN", "Noto Serif CJK JP", "Noto Serif JP", "MS Mincho", serif',
} as const;

/** CCG rate stamp for Rize Recap, from minutes listened in the period. */
export const rizeRate = (minutes: number) =>
  minutes >= 8000 ? 'SSS' : minutes >= 3000 ? 'SS' : minutes >= 1000 ? 'S' : minutes >= 300 ? 'A' : minutes >= 60 ? 'B' : 'C';

/** Synced lyrics: active line in full ink, its neighbours a touch brighter than the rest (no blur, no scale). */
export const lyricDepth = (distance: number) =>
  distance === 0 ? { opacity: 1 } : Math.abs(distance) === 1 ? { opacity: 0.42 } : { opacity: 0.3 };

/** Mini-player live wave smoothing: fast attack, soft decay. */
export const smoothWave = (prev: number, next: number) => prev + (next - prev) * (next > prev ? 0.35 : 0.12);

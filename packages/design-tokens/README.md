**English** · [Português (Brasil)](README.pt-BR.md)

# @rizetune/design-tokens — *20区 · Ink & Kakugan*

Full spec: [docs/DESIGN.md](../../docs/DESIGN.md).

| File | Purpose |
| :--- | :--- |
| `tokens.css` | Source of truth (plain CSS): `@font-face` (Rajdhani + Inter), both sides (`data-side="ghoul"` default / `"human"`), `.ink-scope`, typography, spacing, motion, the `.rt-tone`, `.rt-mark`, `.rt-tech`, `.rt-kanji` and `.rt-wordmark` primitives. Served at `/tokens.css`. |
| `tailwind.css` | Tailwind v4 theme (`@theme inline`) pointing at the live variables, so the side also applies in Tailwind. |
| `motion.ts` | Cut durations and curves, both sides' colours in TS, fonts, the Recap RATE stamp, lyric depth, mini-player wave smoothing. |
| `assets/` | Legacy Android icons (the Compose theme lives in the Android app). |

## The two sides

`<html data-side="ghoul">` (default) or `data-side="human"`; the choice is stored in `localStorage.rt_side` and applied before the first paint.
The dock, Now Playing and the mini player use `.ink-scope` and are always ink (Ghoul) on both sides.

| Token | Ghoul | Human | Use |
| :--- | :--- | :--- | :--- |
| `--page` / `--sheet` / `--sheet-2` | `#0b0a0a` / `#131111` / `#1c1919` | `#ebe3d6` / `#e1d8c9` / `#d6ccbb` | Background, panels, hover |
| `--ink` / `--ink-2` / `--ink-3` | `#ece4d8` / `#a69e93` / `#8a8279` | `#0b0a0a` / `#4a4540` / `#615a52` | Text, secondary, labels (all ≥ 4.5:1 on `--page`) |
| `--rule` / `--rule-2` | ink at 14 % / 26 % | ink at 16 % / 32 % | Hairlines, borders, zipper teeth |
| `--kakugan` | `#e0142f` | `#c20e27` | What is alive: playing track, progress, focus, iris |
| `--kakugan-ink` | `#f03a4c` | `#a80c22` | Crimson for small text (4.5:1 contrast) |
| `--kakugan-btn` | `#b8102a` | `#c20e27` | Crimson background with bone text on top |
| `--kakugan-deep` | `#5c0915` | `#f3c9cd` | Selection, active chips |

Shape: `--r` (6 px, controls and covers) and `--r-lg` (12 px, cards and dialogs); `--pop-shadow` only for what floats. No glass, no gradient text, no glow.
The other styles (Kakugan, Sintonia, Capa) override these variables in `apps/web/skins.css`.

Fonts (OFL, bundled in `packages/brand/fonts/` and copied to `apps/web/assets/fonts/`): **Rajdhani** (titles, labels,
timecodes) and **Inter** (body). Kanji uses the system Mincho (`--font-kanji`), always `aria-hidden`.

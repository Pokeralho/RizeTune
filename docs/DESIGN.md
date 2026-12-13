**English** · [Português (Brasil)](DESIGN.pt-BR.md)

# RizeTune design system: "20区 · Ink & Kakugan"

RizeTune looks like a Tokyo Ghoul tankōbon you can play: ink-black pages, bone paper, one crimson that only appears
where something is *alive*. It rejects the usual neon/glass music-app look (no gradients on text, no glows, no glass,
no rounded pill UI, no cyan/magenta). Every motif below comes from the series' visual world and is used as a
**system**, not as stickers. No character art, logos or screenshots from the anime or manga: only typography, ink,
screentone, numbers and color.

The interface is in Portuguese. UI names are quoted as they appear, with an English gloss where it helps.

## 1. Duality: sides of the same page

| Theme | When | Feel |
| :--- | :--- | :--- |
| **Ghoul** (default) | `data-side="ghoul"` | Ink page, bone text, crimson kakugan |
| **Humano** (human) | `data-side="human"` | Bone paper page, ink text, darker crimson |
| **CCG** | `data-side="ccg"` | The investigators' lab: clinical white page, steel ink, quinque-blue accent |

The switch lives in **Ajustes > Aparência > Tema** (Settings > Appearance > Theme) and in the theme button at the foot
of the Índice column; the choice is stored as `rt_side`. The dock, Now Playing and the mini player stay ink on Ghoul
and Humano (the mask never changes); on CCG they become a dark steel case. Switching sides runs a 240 ms "eye opens"
transition: a crimson iris scales from the toggle and the page inverts behind it (instant with reduced motion).

## 2. Color

| Token | Ghoul | Humano | CCG | Use |
| :--- | :--- | :--- | :--- | :--- |
| `--page` | `#0b0a0a` | `#ebe3d6` | `#eef1f4` | App background |
| `--sheet` | `#131111` | `#e1d8c9` | `#e2e7ec` | Panels, cards, inputs |
| `--sheet-2` | `#1c1919` | `#d6ccbb` | `#d4dbe2` | Hover rows, raised |
| `--ink` | `#ece4d8` | `#0b0a0a` | `#0d1117` | Primary text and 2 px panel borders ("ink") |
| `--ink-2` | `#a69e93` | `#4a4540` | `#3c4652` | Secondary text |
| `--ink-3` | `#8a8279` | `#615a52` | `#56616d` | Muted, captions (tuned for 4.5:1 contrast) |
| `--rule` | `rgba(236,228,216,.14)` | `rgba(11,10,10,.16)` | `rgba(13,17,23,.14)` | Hairlines, row separators |
| `--kakugan` | `#e0142f` | `#c20e27` | `#1f5fc4` | **The only accent**: play, progress, active nav, current track, focus, liked |
| `--kakugan-deep` | `#5c0915` | `#f3c9cd` | `#cfdcf2` | Fills behind the accent (pressed chips, selection) |
| `--ok` / `--warn` | `#7fd18b` / `#e0a43a` | `#2f7a3b` / `#9a6512` | `#24733a` / `#8f5d0c` | Status only, never decoration |

Text on the accent uses `--on-kakugan` (bone `#ece4d8`; `#f4f7fa` on CCG). Selection: `--kakugan-deep` background.
**Ajustes > Aparência > Cor de destaque** (accent color) can swap the side's own accent for crimson, steel, amber,
violet or green; each has an ink-page and a paper-page set that keeps 4.5:1 for text. There is still one accent at a
time and no other hues in the UI chrome; album art is the only full color on screen. The bone/paper tone is
deliberate (manga paper), not a "warm premium" default. Source: `packages/design-tokens/tokens.css`.

## 3. Type

| Role | Font | Spec |
| :--- | :--- | :--- |
| Chapter titles / display | **Rajdhani Bold** | UPPERCASE, line-height .86, tracking -0.01em, 56–120 px; numerals in chapter marks |
| Labels, timecodes, tags, buttons | **Rajdhani SemiBold** | UPPERCASE, +0.12em, 11–13 px, tabular numerals |
| Body, lists, lyrics | **Inter** | 400/600, 14–16 px |
| Kanji ornaments | system Mincho: `"Yu Mincho","YuMincho","Hiragino Mincho ProN","Noto Serif CJK JP","Noto Serif JP","MS Mincho",serif` | Decorative only (`aria-hidden`), vertical (`writing-mode: vertical-rl`) |

Outfit and JetBrains Mono are not used. Lyrics: Inter 700, active line in `--ink`, others at 30 %.

## 4. Motifs (the system)

1. **Chapter marks.** Every view opens like a manga chapter: a hollow numeral (`#01`, text-stroke 1.5 px `--ink`,
   transparent fill), the title in Rajdhani Bold 72–96 px, a one-line subtitle, and the view's kanji set vertically
   at the right edge, 3 % opacity at 40 vh tall. Views: 01 Início (Home) 区 · 02 Buscar (Search) 探 ·
   03 Biblioteca (Library) 蔵 · 04 Conversa (Chat) 話 · 05 Amigos (Friends) 友 · 06 Anteiku 喫 (Rize Recap 録 shares
   06) · 07 Ajustes (Settings) 設. Album and playlist pages use their track count as the numeral.
2. **Panels.** Cards are manga panels: 0 radius, 1.5 px `--ink` border at 22 % opacity, 10–12 px gutters.
   Hover/focus: the panel steps up-left 3 px and casts a **hard offset shadow** `4px 4px 0 var(--kakugan)` (print
   misregistration, not a blur). Captions sit under the image like panel narration: title in Inter 600, artist in
   Rajdhani uppercase.
3. **Screentone.** Halftone dots (`radial-gradient(var(--ink) .7px, transparent .9px) 0 0 / 5px 5px` at 6–10 %
   opacity) mark hero areas, chapter headers, empty states and the Now Playing background. Never behind body text.
4. **Ink stroke.** One reusable brush-stroke SVG mask (`--stroke`) underlines the active nav item and section titles,
   painted in crimson. One ink-splatter shape (`--splatter`) sits behind the Now Playing cover.
5. **The zipper.** Every seek bar is Kaneki's mask zipper: the track is a row of teeth (2 px wide every 6 px,
   `--rule`), played teeth turn crimson, and the head is a zipper pull (8 × 16 px tab with a 3 px hole). Waveseek
   keeps its waveform but renders it in tooth-like vertical bars.
6. **Kakugan iris.** The play button is an eye: a crimson disc with an ink pupil ring. Paused = closed (iris scaled
   to .82, the pupil shows ▶); playing = iris open with the pause glyph. Current track rows get an 8 px iris dot
   instead of equalizer bars.
7. **1000 − 7.** Loading states count down in Rajdhani: `1000 · 993 · 986 · …` (one step every 90 ms), replacing
   spinners.
8. **Empty states** are a single large Mincho kanji (空, 96 px, `--ink-3`), a one-line explanation and one action.
9. **CCG file.** Rize Recap renders as an investigation report: "RELATÓRIO CCG · ARQUIVO Nº …" (CCG report · file
   no. …), stats in a ledger, and a rotated crimson rubber stamp **RATE** (C, B, A, S, SS, SSS by minutes listened:
   <60, <300, <1000, <3000, <8000, ≥8000). The PNG export uses the same layout.
10. **Ward numbering.** Lists are ledgers: an `Nº 001` index column, hairline `--rule` separators, no rounded hover
    pills. Hover = `--sheet-2` row + a 2 px crimson tick on the left.

## 5. Shape, depth, motion

- Radius **0** everywhere except the iris (circle) and avatars (circle). Primary buttons have one 8 px clipped corner
  (`clip-path` notch, like a CCG ID tag).
- Depth comes from ink borders and hard offset shadows only. No `box-shadow` blur, no `backdrop-filter`.
- Motion is a cut that glides: every clip-path wipe is paired with a fade and 4–16 px of travel, on `--ease-out`
  (`cubic-bezier(.23,1,.32,1)`); drawers (Now Playing) use `--ease-drawer`. Entries take 170–280 ms, exits
  110–170 ms, and menus scale from their trigger. Pages change through a View Transition on `#view` only; the theme
  switch is a circular reveal from the pressed button. Both fall back to an instant swap if no frame arrives within
  300 ms (`transition()` in `core.js`). **Ajustes > Aparência > Reduzir animações** (reduce motion) mirrors the OS
  setting. Press = `translate(1px,1px)` and the offset shadow shrinks to 2 px. No looping ambient animation except
  the playing iris and the Kagune visualizer. `prefers-reduced-motion` removes wipes and transforms.

## 6. Layout

- **Desktop:** a 76 px **spine** (logo at the top; nav = stacked 26 px Mincho kanji with a tiny Rajdhani label;
  active = crimson kanji + crimson ink stroke) + a 216 px **目次 Índice** (index) column (playlists as a table of
  contents with dotted leaders and Nº) that collapses below 1200 px + the page + the queue panel ("Próximas",
  up next, in ledger style).
- **Dock:** always ink, full width, 88 px: cover square with a 1 px crimson frame, title/artist, iris play between
  prev/next, zipper seek, and tools as square 36 px icon buttons.
- **Mobile:** bottom tab bar = kanji + label; the dock collapses to a strip with the zipper along its top edge.
- **Now Playing:** ink page, screentone gradient tinted by the cover color (`--dyn-1` at 18 %), a giant faded vertical
  `喰種` behind, the cover as a panel with a crimson offset shadow over the ink splatter, title in Rajdhani 64 px
  uppercase.
- **Login:** split page. Left: vertical `喰種` in Mincho + the stacked "RIZE / TUNE" chapter title on screentone.
  Right: the form on `--sheet` with a notched primary button.

## 7. Names (Tokyo Ghoul nods)

| Feature | Name in the UI |
| :--- | :--- |
| On-demand recap (cards + PNG) | **Rize Recap** (CCG report) |
| Social hub (Jam, Connect, Recap) | **Anteiku**, the café where everyone meets |
| Procedural visualizer | **Kagune** (crimson/bone tendrils) |
| Warm EQ preset | **Anteiku Warm** |
| Optional web ingestion | **Caçar** (hunt): optional yt-dlp web ingestion, off by default |
| Theme sides | **Ghoul / Humano / CCG** |

## 8. Logo

`packages/brand/logo.svg` is the **kakugan de barras** (kakugan made of bars): nine round-capped equalizer bars whose
heights trace a kakugan's almond; the three middle bars are cut around an empty pupil. No literal eye is drawn: the
lines alone suggest it. One vertical crimson gradient (`#ff2a44` to `#9e0c20`), never bone or white. `icon.svg` is the
rounded ink tile, `logo.svg` the full-bleed ink square, `mark.svg` the bars alone. In the app the gradient stops read
`--logo-hi` / `--logo-lo`, so a theme can recolor it.

Source of truth: `infra/brand/logo.py` (SVG) and `infra/brand/render.mjs` (PNG for web, desktop and Android).
Windows installer art (NSIS welcome/finish sidebar 164×314 and page header 150×57, 24-bit BMP, one pair per edition:
mark, wordmark, and `LOCAL` for the Local edition) comes from `infra/brand/installer-art.mjs` into
`apps/desktop/src-tauri/installer/`.

Wordmark: `RIZE` in `--ink` + `TUNE` in `--kakugan`, Rajdhani Bold, +0.06em.

## 9. Unslop rules (applied with heydamir/unslop, CC BY 4.0)

The Tokyo Ghoul world stays (crimson, ink, Rajdhani display, kanji, chapter eyebrows); inside it:

- **Spacing** on a 4 px grid (2, 6 and 10 only inside small controls).
- **Uppercase is for display and signature labels only**: chapter eyebrows, big titles, buttons. Content metadata
  (artist, album, "added by", ledger notes, nav labels) is sentence case, Inter 500 12 px, tracking 0. No text
  under 11 px.
- **One bright element per screen.** Repeated per-row tags (quality) are quiet text, not boxes.
- **Motion:** ease-out curves only (`--ease-cut` `cubic-bezier(0.22, 1, 0.36, 1)` in the tokens, plus `--ease-out`
  and `--ease-drawer` above); only live state loops (the now-playing row dot).
- **Copy:** no emoji, no sparkles (✦), no exclamation marks; empty states say what to do next.
- **Fonts ship as Latin-subset WOFF2** (web) / subset TTF (Android); other scripts fall back to system fonts.

**English** · [Português (Brasil)](DESIGN.pt-BR.md)

# RizeTune design system

The app has four styles. **Original** ("20区 · Ink & Kakugan") is the default and the subject of most of this page;
[section 10](#10-the-other-styles) covers Kakugan, Sintonia and Capa.

RizeTune looks like a Tokyo Ghoul tankōbon you can play: ink-black pages, bone paper, one crimson that only appears
where something is *alive*. It rejects the usual neon/glass music-app look (no gradients on text, no glows, no glass,
no pill-shaped UI, no cyan/magenta). Every motif below comes from the series' visual world and is used as a
**system**, not as stickers. No character art, logos or screenshots from the anime or manga: only typography, ink,
screentone, numbers and color.

The interface is in English and Brazilian Portuguese. UI names are quoted in Portuguese, the source language, with an English gloss where it helps.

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
| `--ink` | `#ece4d8` | `#0b0a0a` | `#0d1117` | Primary text ("ink") |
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
| Page titles / display | **Rajdhani Bold** | Sentence case, line-height .92, tracking -0.015em |
| Labels, timecodes, tags, buttons | **Rajdhani SemiBold** | Sentence case, +0.01em, 13–14 px, tabular numerals |
| Body, lists, lyrics | **Inter** | 400/600, 14–16 px |
| Kanji ornaments | system Mincho: `"Yu Mincho","YuMincho","Hiragino Mincho ProN","Noto Serif CJK JP","Noto Serif JP","MS Mincho",serif` | Decorative only (`aria-hidden`), vertical (`writing-mode: vertical-rl`) |

Outfit and JetBrains Mono are not used. Lyrics: Inter 700, active line in `--ink`, others at 30 %.

## 4. Motifs (the system)

1. **Page header.** An optional quiet line of context, the title and a one-line subtitle. No numerals or kanji.
2. **Covers first.** Cards have no border: a cover with `--r` corners, the title in Inter 600 and the artist below.
   Hover fills the card with `--sheet`.
3. **Screentone.** Halftone dots at 6–10 % opacity mark hero areas, missing covers and the Now Playing background.
   Never behind body text.
4. **The zipper.** Every seek bar is Kaneki's mask zipper: a row of teeth, the played ones crimson, with a zipper pull
   as the head. Waveseek keeps its waveform but renders it in tooth-like vertical bars.
5. **Kakugan iris.** The play button is an eye: a crimson disc with an ink pupil ring. Paused = closed (scaled to .82,
   the pupil shows ▶); playing = open with the pause glyph. The current track's row gets an 8 px iris dot.
6. **The logo's bars.** Empty states show them in `--ink-3`, with a one-line explanation and one action.
7. **1000 − 7.** Loading states count down in Rajdhani: `1000 · 993 · 986 · …` (one step every 90 ms).
8. **CCG file.** Rize Recap renders as an investigation report with a rotated crimson stamp **RATE** (C, B, A, S, SS,
   SSS by minutes listened: <60, <300, <1000, <3000, <8000, ≥8000). The PNG export uses the same layout.
9. **Lists** have a quiet index column. Hover = `--sheet-2` row + a 2 px crimson tick on the left.

## 5. Shape, depth, motion

- Radius: `--r` (6 px) for controls and covers, `--r-lg` (12 px) for cards, dialogs and menus; the iris and avatars are
  circles.
- Depth comes from the surface colours and hairlines. Only what floats (menus, dialogs, drawers) has a soft shadow,
  `--pop-shadow`. No `backdrop-filter`.
- Motion is a cut that glides: every clip-path wipe is paired with a fade and 4–16 px of travel, on `--ease-out`
  (`cubic-bezier(.23,1,.32,1)`); drawers (Now Playing) use `--ease-drawer`. Entries take 170–280 ms, exits
  110–170 ms, and menus scale from their trigger. Pages change through a View Transition on `#view` only; the theme
  switch is a circular reveal from the pressed button. Both fall back to an instant swap if no frame arrives within
  300 ms (`transition()` in `core.js`). **Ajustes > Aparência > Reduzir animações** (reduce motion) mirrors the OS
  setting. Press = a scale to .97–.98. No looping ambient animation except
  the playing iris and the Kagune visualizer. `prefers-reduced-motion` removes wipes and transforms.

## 6. Layout

- **Desktop:** a 76 px **spine** (logo, then icon + label) + a 216 px column with the playlists + the page + the queue
  panel ("Próximas", up next).
- **Dock:** always ink, full width, 88 px: cover, title/artist, iris play between previous/next, zipper seek, tools.
- **Mobile:** bottom tab bar = icon + label; the dock collapses to a strip with the zipper along its top edge.
- **Now Playing:** ink page, screentone tinted by the cover color (`--dyn-1` at 18 %), a giant faded vertical `喰種`
  behind (Original only), the cover and the title side by side.
- **Login:** split page: the app's name on screentone at the left, the form on `--sheet` at the right.

## 7. Names (Tokyo Ghoul nods)

| Feature | Name in the UI |
| :--- | :--- |
| On-demand recap (cards + PNG) | **Rize Recap** (CCG report) |
| Social hub (Jam, Connect, Recap) | **Anteiku**, the café where everyone meets |
| Procedural visualizer | **Kagune** (3D scaled tendrils around the cover, moved by the beat); **Verse** (the line being sung is the window the spectrum is seen through) |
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

The Tokyo Ghoul world stays (crimson, ink, Rajdhani display); inside it:

- **Spacing** on a 4 px grid (2, 6 and 10 only inside small controls).
- **Sentence case everywhere**, artist and song names as written. Only the wordmark, codec names and the exported
  images (Recap, share cards) use capitals. No text under 11 px.
- **One bright element per screen.** Repeated per-row tags (quality) are quiet text, not boxes.
- **Motion:** ease-out curves only (`--ease-cut` `cubic-bezier(0.22, 1, 0.36, 1)` in the tokens, plus `--ease-out`
  and `--ease-drawer` above); only live state loops (the now-playing row dot).
- **Copy:** no emoji, no sparkles (✦), no exclamation marks; empty states say what to do next.
- **Fonts ship as Latin-subset WOFF2** (web) / subset TTF (Android); other scripts fall back to system fonts.

## 10. The other styles

The app asks for a style the first time it opens; **Ajustes > Aparência > Estilo** changes it later. The choice is
`data-skin` on `<html>` (no attribute = Original), kept in `rt_look.skin`. `apps/web/skins.css` holds the three looks and
`apps/web/js/skins.js` the chooser and Kakugan's opening. On phones each style brings its colours, type and Início; the
navigation stays the same.

| Style | Idea | Palette | Display type |
| :--- | :--- | :--- | :--- |
| **Kakugan** | The song title as a poster; the logo's bars, as wide as the page, open while it plays and show how far it is | The side's (Ghoul, Humano, CCG) | Sofia Sans Extra Condensed 900 |
| **Sintonia** | A radio: music styles are stations on a lit dial and the needle shows the one playing | Petrol `#0a2624`, mint `#d3ecd6`, orange `#ff6a2b` | Barlow Condensed |
| **Capa** | White page, or near-black in its dark mode; the player fills the left side in the colour of the cover that is playing | White, black and `--cap` | Archivo, wide |

- `--cap`, `--on-cap` and `--cap-ink` come from `coverPaint()` (`js/play-math.js`), which keeps 4.5:1 for any cover.
- Capa is light, dark or follows the system (`rt_look.tone` on the web, `rt_tone` on Android). In the dark, the player uses
  `--cap-dim` and the accent is `--cap-lit`.
- The sides apply to Original and Kakugan. A chosen accent colour applies to every style; Capa's player keeps the cover's
  colour.
- `infra/tests/skins.test.mjs` checks the contrast of the palettes and of the cover colours.

**Android.** Both apps share the same files: `ui/theme/Skins.kt` (palettes, type and corners of each style, and
`coverPaint()` in Kotlin) and `ui/Skins.kt` (the chooser, Kakugan's poster, Sintonia's dial, Capa's covers). The choice is
in **Ajustes > Personalizar > Estilo**, kept in `rt_skin`. In Kakugan and Sintonia, Início opens with the song or the dial;
in Capa, the dock and Now Playing take the colour of the cover. `SkinTest.kt` checks the contrast.

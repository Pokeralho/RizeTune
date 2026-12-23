**English** · [Português (Brasil)](EXTENSIONS.pt-BR.md)

# RizeTune extensions

Extensions are **visualizers** (they draw in place of the cover art, in Now Playing) and **panels** (they open in a
drawer on the right). They work in the web player, in RizeTune Local and in the desktop app; the Android apps do not
run extensions. Each extension is **a single `.html` file**.

They run isolated. An extension **can**:

- see the song that is playing (title, artist, album, duration and the cover as a small image),
- see the player state (playing or paused, position, volume) and the lyrics line being sung right now,
- receive the live sound (spectrum and waveform, about 60 times per second),
- draw whatever it wants inside its own frame,
- send a few commands to the player, **only** if it asks for the `player.control` permission and the person allows it
  at install time.

An extension **cannot**: open files, use the internet (no request of any kind), read or write app data (library,
accounts, settings, IndexedDB, localStorage, cookies), talk to the desktop app (Tauri), open windows, pop-ups or
alerts, or run `eval`, workers or frames.

## How it works inside

- Each extension runs in an `<iframe sandbox="allow-scripts">` **without** `allow-same-origin`: the origin is opaque
  (`null`), so the browser denies access to the app, to storage and to cookies.
- The HTML goes in through `srcdoc`. Before anything from the extension, the app writes this policy (CSP) into the
  `<head>`:

  ```text
  default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: blob:; font-src data:;
  media-src 'none'; connect-src 'none'; frame-src 'none'; child-src 'none'; worker-src 'none'; object-src 'none';
  manifest-src 'none'; form-action 'none'; base-uri 'none'
  ```

  In other words: only script and style written in the file itself, and images and fonts only as `data:`/`blob:`.
- Right after it comes the `window.RizeTune` client (the app injects it; you do not need to paste anything). It also
  removes WebRTC (`RTCPeerConnection`), which the CSP does not cover.
- All communication goes through `postMessage`. The app only accepts messages whose `event.source` is the extension's
  frame, validates every field and ignores the rest. The client only accepts messages from the app
  (`window.parent`), never from another extension.
- If an extension's frame navigates to another address, the app removes the frame immediately and **turns off** the
  extension.
- Installed extensions stay **on this device** (IndexedDB `rizetune-ext`; which ones are on and the chosen visualizer
  are kept in localStorage `rt_ext`). The ones that ship with the app live in `apps/web/extensions/` and are always
  available (they can be turned off).

## The file

```html
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="rizetune-extension" content='{"id":"my-visual","name":"My visual","version":"1.0.0","type":"visualizer","author":"Your name","description":"Simple bars.","permissions":[]}'>
<style>html, body { margin: 0; height: 100%; overflow: hidden; } canvas { display: block; width: 100%; height: 100%; }</style>
</head>
<body>
<canvas id="c"></canvas>
<script>
const R = window.RizeTune;
const cv = document.getElementById('c'), g = cv.getContext('2d');
let theme = { bg: '#0b0a0a', fg: '#ece4d8', accent: '#e0142f' };

function fit() {
  const dpr = Math.min(devicePixelRatio || 1, 2);
  cv.width = innerWidth * dpr; cv.height = innerHeight * dpr;
  g.setTransform(dpr, 0, 0, dpr, 0, 0);
}
addEventListener('resize', fit); fit();
R.on('hello', () => { theme = R.theme; });
R.on('theme', (t) => { theme = t; });

R.on('audio', ({ freq }) => {
  const w = innerWidth, h = innerHeight, bars = R.bands(freq, 32); // 32 bands, from 0 to 1
  g.fillStyle = theme.bg; g.fillRect(0, 0, w, h);
  bars.forEach((v, i) => {
    g.fillStyle = v > 0.7 ? theme.accent : theme.fg;
    g.fillRect(i * w / 32 + 2, h - v * h, w / 32 - 4, v * h);
  });
});
</script>
</body>
</html>
```

Install it in **Settings → Extensions → Install extension** and pick it in
Now Playing: hover over the cover and use the button in the corner (or tap it on a phone).

### Manifest (`<meta name="rizetune-extension">`)

The `content` is JSON (use single quotes around the attribute). Fields:

| Field | Required | Rule |
| --- | --- | --- |
| `id` | yes | 1 to 40 characters: `a-z`, `0-9` and `-` (cannot start or end with `-`). Cannot be the id of a built-in extension. |
| `name` | yes | up to 40 characters |
| `version` | yes | `1.0.0` (major.minor.patch) |
| `type` | yes | `"visualizer"` or `"panel"` |
| `author` | yes | up to 60 characters |
| `description` | no | up to 200 characters, shown on the install screen |
| `permissions` | no | list; today only `"player.control"` exists. An unknown permission blocks the install. |
| `api` | no | API version used (today `1`) |

Installing a file with the same `id` as an installed extension replaces it: a higher version updates, the same version
reinstalls and a lower version rolls back (the install screen warns about it).

### Permissions

| Permission | What it unlocks | How the person sees it |
| --- | --- | --- |
| (none) | read the song, state, lyrics, sound and theme | "Ver a música que está tocando, a letra e o som ao vivo" (see the song playing, the lyrics and the live sound) |
| `player.control` | commands `play`, `pause`, `toggle`, `next`, `prev`, `seek` | "Pode controlar o player" (can control the player), with a checkbox to allow it or not |

A command only goes through if the permission is **in the manifest and allowed at install time**. Otherwise the app
answers `denied`. The person can reinstall the file to change their choice.

## Client API (`window.RizeTune`)

| Member | Description |
| --- | --- |
| `on(type, fn)` | listens for a message (`'hello'`, `'track'`, `'state'`, `'lyric'`, `'audio'`, `'theme'`, `'denied'` or `'*'`). Returns a function that cancels it. |
| `track` | last song received, or `null` |
| `state` | last state: `{ playing, positionMs, durationMs, volume, visible }` |
| `position()` | current position in ms, moving forward by itself between state messages |
| `lyric` | lyrics line being sung right now (`''` if there are no synced lyrics) |
| `theme` | theme colors (see below) |
| `reducedMotion` | `true` if the system or the app asks for less motion |
| `sampleRate` | audio sample rate (for example 48000) |
| `rhythm` | what the song is doing **at the moment it is heard** (see [The rhythm](#the-rhythm)), or `null` before the first sound |
| `lang` | language of the app: `'en'` or `'pt-BR'` |
| `bands(freq, n, { min, max })` | `n` logarithmic bands (Float32Array from 0 to 1) from `freq`; default 30 Hz to 16 kHz |
| `rgba('#rrggbb', a)` | color with transparency, for the canvas |
| `command(name, positionMs?)` | asks the player for a command (needs `player.control`) |
| `resize(height)` | panels: asks for a height in px (48 to 4000); the drawer scrolls if it is taller than the screen |
| `log(...values)` | writes to the app console as `[extensão id] ...` (up to 10 lines per second, 300 characters) |

## The rhythm

Do not look for beats in `freq` yourself: `RizeTune.rhythm` (also `m.rhythm` in the `audio` message) already has them,
measured from the sound and released when the speakers play it, Bluetooth delay included.

| Field | Description |
| --- | --- |
| `kick`, `snare`, `hat` | 0 to 1: jumps when the drum hits, then falls |
| `kicks`, `snares`, `hats` | how many so far: compare with the last value to act once per hit |
| `beats`, `phase`, `bar` | beats so far, the way to the next one (0 to 1) and the position in the bar (0 to 3) |
| `bpm`, `locked` | tempo, and whether it is certain. While `locked` is `false`, use the hits, not the beats |
| `drop`, `drops` | 0 to 1 when the bass comes back after a quiet part |
| `level`, `energy` | loudness now, and over the last seconds |
| `bass`, `mid`, `high` | the three registers, 0 to 1, adjusted to the song's own loudness |
| `bands` | 48 bands from low to high (Float32Array from 0 to 1), adjusted the same way |

```js
let kicks = 0;
R.on('audio', ({ rhythm }) => {
  if (!rhythm) return;
  if (rhythm.kicks !== kicks) { kicks = rhythm.kicks; flash(rhythm.kick); } // once per kick
  if (rhythm.locked) turn(rhythm.beats + rhythm.phase); // moves with the tempo
});
```

## Messages

You will usually only use the client above. For reference, messages are objects with a `type`:

**From the app to the extension**

| `type` | Fields | When |
| --- | --- | --- |
| `hello` | `api`, `kind` (`visualizer`/`panel`), `theme`, `reducedMotion`, `lang` | when the frame loads; the client answers `ready` by itself |
| `track` | `track: { title, artist, album, durationMs, cover }` or `track: null` | when ready, on every song change and when the cover is ready. `cover` is a 256 px `data:image/jpeg` or `null`. |
| `state` | `state: { playing, positionMs, durationMs, volume, visible }` | on play, pause, seek, volume change, window hide, and every 1 s while playing |
| `lyric` | `text` | on every new line of synced lyrics |
| `audio` | `freq` (Uint8Array, 1024 linear bins from 0 to 255), `wave` (Uint8Array, 2048 samples, 128 = silence), `sampleRate`, `rhythm` | up to 60 times per second, **only** while playing and while the frame is visible. The buffers are transferred, not copied. |
| `theme` | `theme`, `reducedMotion` | when the theme or the motion preference changes |
| `denied` | `command`, `reason` (`permission`, `disabled`, `invalid`, `rate`) | when a command is refused |

`theme` carries only `#rrggbb` colors: `bg`, `surface`, `surface2`, `fg`, `muted`, `faint`, `accent`, `accentInk`,
`accentDeep`, `onAccent`, `mood` (two colors taken from the cover) and `dark` (`true` if the background is dark). Use
these colors instead of hard-coding your own: that way the extension follows the Ghoul, Humano and CCG themes, the
chosen accent color and any new theme.

**From the extension to the app**

| `type` | Fields |
| --- | --- |
| `ready` | (the client sends it by itself after `hello`) |
| `command` | `command`: `play`, `pause`, `toggle`, `next`, `prev` or `seek`; `positionMs` for `seek` |
| `resize` | `height` (px) |
| `log` | `text` |

Any other `type`, or a field in the wrong format, is dropped.

## Limits

- Files up to 2 MB. Everything must be inside the file (images and fonts as `data:`).
- No network: `fetch`, XHR, WebSocket, `EventSource`, `sendBeacon`, remote images, remote `import()` and remote fonts
  fail. System fonts work.
- No storage: `localStorage`, `sessionStorage`, IndexedDB, Cache and cookies throw errors. Keep state in memory.
- No `eval`/`new Function`, workers, iframes, pop-ups, `alert`/`confirm`, forms or downloads.
- Up to 400 messages per second, 4 commands per second and 10 log lines per second. Anything beyond that is dropped.
- Navigating the frame to another address turns the extension off.

## Good practices

- Draw with `devicePixelRatio` (capped at 2) and resize on the `resize` event.
- Stop `requestAnimationFrame` when the sound stops (`state.playing === false` and nothing else moving): no audio, no
  frames. The built-in visualizers do this.
- Respect `reducedMotion`: less movement, no trails, no flashing.
- RizeTune look ([DESIGN.md](DESIGN.md)): no emoji, no exclamation marks, sentence case, 4 px grid.
- Complete examples in `apps/web/extensions/`: `espectro.html` (bars), `osciloscopio.html` (waveform),
  `kakugan.html` (an eye that pulses on the beat) and `rinkaku.html` (tendrils that grow with the bass).

## Security tests

- Pure logic (manifest, permissions, messages, isolated document): `node --test "infra/tests/*.test.mjs"`
  (`infra/tests/extensions.test.mjs`).
- Browser probe: install `infra/tests/ext-probe.html` as an extension and open the panel. It tries to read the app
  and storage, use the network in several ways, find Tauri and send a command without permission, and shows
  PASS/FAIL for each attempt. To prove that no request gets out, first run `node infra/tests/canary.mjs`: it listens
  on `127.0.0.1:8799` (the probe's target) and logs any access. Run the probe in the desktop app too.

### Remaining risks

- **Self-navigation of the frame.** No browser lets you forbid a sandboxed iframe from navigating itself (for example
  `location.href = 'https://…?song=…'`). The app notices and turns the extension off, but the request may already
  have left, carrying what the extension knew (song, lyrics). That is why you should only install extensions from
  people you trust.
- **DNS prefetch.** The document turns prefetch off (`x-dns-prefetch-control: off`), but that depends on the browser.

## Desktop app (Tauri)

The Tauri configuration (`apps/desktop/src-tauri/tauri.conf.json`) uses `"csp": null`, so `srcdoc` iframes work
without any change. Each extension's CSP comes from its own document. The Tauri bridge is meant for the main frame;
even if some of it showed up in an extension frame, the opaque origin and the CSP (`connect-src 'none'` blocks the
`ipc://` channel) get in the way. The probe checks `__TAURI__`, `__TAURI_INTERNALS__`, `ipc` and `chrome.webview`
inside the frame: run it once on every build of the desktop app.

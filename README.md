**English** · [Português (Brasil)](README.pt-BR.md)

# RizeTune

A self-hosted music player for you and your friends: stream your own library from your own server, listen together in real time, and keep your files on your own machines.

[![License: GPL-3.0](https://img.shields.io/github/license/Pokeralho/RizeTune)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/Pokeralho/RizeTune)](https://github.com/Pokeralho/RizeTune/releases/latest)
[![CI](https://img.shields.io/github/actions/workflow/status/Pokeralho/RizeTune/ci.yml?branch=main&label=CI)](https://github.com/Pokeralho/RizeTune/actions/workflows/ci.yml)

## What it is

RizeTune is a free, open-source alternative to streaming services, built around music you already own. It is made of:

- a **server** (Docker Compose) that scans your music folder and streams it, with a web app you can install as a PWA;
- a **desktop app** for Windows and Linux and a native **Android app** that connect to that server;
- **Local** editions of the desktop and Android apps that play the music already on the device, with no server. A Google account is optional in both.

There are no ads and no third-party account. The look is an ink-and-crimson theme inspired by *Tokyo Ghoul* ("20区 · Ink & Kakugan", see [docs/DESIGN.md](docs/DESIGN.md)). The apps speak English and Brazilian Portuguese: pick one on the first screen, or later in Settings.

## Features

- **Your library, streamed.** FLAC, MP3, M4A/AAC, ALAC, Opus, Ogg, WAV, AIFF, WavPack, APE and DSF. Incremental library scanner, uploads from the browser, HTTP Range streaming and on-demand Opus 160/256 kbps transcoding.
- **Jam.** Listen together in real time, with clock-synced playback and a shared queue.
- **Connect.** Control playback from another device and move the current song between phone, PC and web.
- **Anteiku.** The social hub: Jam, Connect and Recap, plus profiles, friends, invites and chat.
- **Rize Recap.** Your listening recap (week, month, year or all time) as cards you can export as PNG.
- **Blends, Smart Radio and Smart Shuffle.** A playlist that mixes two people's taste, endless radio from a seed song, and a taste-weighted shuffle, all computed from your own library.
- **Discovery (Desktop Local).** Endless songs you don't have yet, from artists close to what you play in the app and on your YouTube account, or from a style you pick. The list read from YouTube stays on the PC and can be turned off in Settings.
- **Synced lyrics** (LRC and word-by-word Enhanced LRC, tap a line to jump) from [LRCLIB](https://lrclib.net), with romaji for Japanese lyrics. The local editions also find songs whose title came from a video upload, fall back to the video's own captions when nobody published the lyrics, and let you search and pick the lyrics by hand. When a music video has its own intro or scenes, its captions put the lyrics back in time. The local editions also listen for the singer, on the device, and move the lyrics to where each line really starts.
- **Four styles.** Original, Kakugan, Sintonia and Capa, chosen the first time the app opens and changed any time in Settings.
- **Waveseek.** A seek bar drawn from the track's real waveform.
- **Visualizers that follow the beat.** Kicks, snares, hi-hats, tempo and drops are heard in the song as it plays. **Kagune** is a 3D creature around the cover and **Verse** fills the screen with the line being sung, the spectrum running inside the letters, both on every platform; the other styles can show the current line too. MilkDrop (butterchurn), Kakugan and Rinkaku on web and desktop; spectrum, vinyl and warp on Android.
- **Sound.** 10-band EQ with presets (including "Anteiku Warm"), preamp, ReplayGain, gapless playback and crossfade on web and desktop; system equalizer, ReplayGain and Skip Silence on Android.
- **Extensions.** Sandboxed visualizers and side panels, each a single `.html` file ([docs/EXTENSIONS.md](docs/EXTENSIONS.md)).
- **Sharing.** Share a song, album or playlist as a RizeTune code, a link or a QR share card.
- **Offline on Android.** Download songs and playlists, verified with SHA-256 (lyrics and waveform included).
- **Desktop extras.** System tray, background playback, Mini Player (with window opacity on Windows), Discord Rich Presence ([docs/DISCORD.md](docs/DISCORD.md)) and signed auto-updates.
- **Hunt** (optional, off by default). Search for a song on the web, play it right away and save it to the library with yt-dlp. See [docs/SELF-HOSTING.md](docs/SELF-HOSTING.md) and the [legal note](#legal-note).

## Editions

| Edition | What it is | Needs a server? |
| :--- | :--- | :--- |
| **Server + Web/PWA** | Node/TypeScript API and worker, Postgres 16, Redis 7 and Caddy via Docker Compose. The server also serves the web app, which can be installed as a PWA. | It is the server |
| **Desktop** (Windows, Linux) | Tauri 2 app that opens your server, with Mini Player, tray and Discord Rich Presence. | Yes |
| **Desktop Local** (Windows, Linux) | Offline player: the interface ships inside the app and plays the music folders on the PC. It can also search, play and download songs from the internet. When YouTube refuses your network, songs play through its official player, behind the app's own controls and with its own ads, where the video's owner allows it, and downloads wait and are tried again. Signing in with Google is optional: it helps in that case, and brings your YouTube history and likes to the Home suggestions. | No |
| **Android** | Native app (Kotlin, Jetpack Compose, Media3) connected to your server, with offline downloads. Android 8.0 or later. | Yes |
| **Android Local** | Plays the music on the phone, with no server. It can also search, play and download songs from the internet. When YouTube refuses your network, songs play through its official player (visible, with its own ads, only with the app on the screen) where the video's owner allows it, and downloads wait and are tried again. Signing in with Google is optional: it brings the music and podcasts from your YouTube history, likes and playlists to Home. Has artist pages, podcasts to listen to or watch, gestures you draw yourself, and can play when headphones connect. Android 8.0 or later. | No |

Every server also serves a browser version of the Local edition at `/local/`, which plays music from the device you open it on.

The Local editions keep likes, playlists and history on the device and compute Smart Radio and Rize Recap there. Social features (Jam, Connect, Blends, chat) need a server.

### Which file to download

All files are on the [latest release](https://github.com/Pokeralho/RizeTune/releases/latest) page. `<version>` is the release number, for example `0.1.0`.

| Edition | Windows | Linux | Android |
| :--- | :--- | :--- | :--- |
| Desktop | `RizeTune_<version>_x64-setup.exe` | `RizeTune_<version>_amd64.AppImage` or `RizeTune_<version>_amd64.deb` | |
| Desktop Local | `RizeTune-Local_<version>_x64-setup.exe` | `RizeTune-Local_<version>_amd64.AppImage` or `RizeTune-Local_<version>_amd64.deb` | |
| Android | | | `rizetune.apk` |
| Android Local | | | `rizetune-local.apk` |

The server is not a download: run it from this repository or from the Docker image `ghcr.io/pokeralho/rizetune` (see below).

`latest.json`, `latest-local.json`, `android.json` and `android-local.json` are the update feeds the apps read; you do not need them. The Windows installer installs for the current user and does not ask for administrator rights. The apps update themselves from signed releases.

## Quick start

### Use the apps

1. Download the file for your edition from the [latest release](https://github.com/Pokeralho/RizeTune/releases/latest).
2. The **Local** editions work right away with the music on the device.
3. The **Desktop** and **Android** apps ask for your server address on first start.

### Host a server

Requirements: Linux (or any machine with Docker), Docker Engine with Docker Compose v2, about 1 GB of free RAM.

```bash
git clone https://github.com/Pokeralho/RizeTune.git && cd RizeTune
./install.sh
```

The installer creates `.env` with random secrets, asks for your music folder and address, starts everything and prints the admin password. Without the installer:

```bash
cp .env.example .env      # set LIBRARY_ROOT (music folder) and POSTGRES_PASSWORD
docker compose up -d
docker compose logs api | grep -A3 "first boot"   # admin username and password
```

Open `http://SERVER-IP:8080`, sign in as admin and invite your friends (Amigos → Criar convite). To use the published image instead of building it, set `RIZETUNE_IMAGE=ghcr.io/pokeralho/rizetune:latest` in `.env`.

Custom domain with automatic HTTPS, backups, updates, Tailscale and every variable: **[docs/SELF-HOSTING.md](docs/SELF-HOSTING.md)**.

## Build from source

Prerequisites, depending on what you build: Docker; Node.js 22.18 or later (CI uses Node 24); Python 3; Rust stable with the [Tauri 2 prerequisites](https://tauri.app/start/prerequisites/); JDK 17 with the Android SDK. The desktop app also needs CMake and libclang (LLVM; `LIBCLANG_PATH` says where it is when it isn't installed).

### Server

With Docker, from the repository root:

```bash
cp .env.example .env
docker compose up -d --build
```

Without Docker (Windows, macOS or Linux), with an embedded Postgres (PGlite) for development:

```bash
cd server/api
npm ci
npm run dev-db            # Postgres on 127.0.0.1:5433; leave it running
# in another terminal, in server/api:
WEB_DIR=../../apps/web DATABASE_URL=postgres://postgres@127.0.0.1:5433/postgres PG_POOL_MAX=1 \
  RUN_WORKER=true npm run dev
```

The API and the web app are then at http://127.0.0.1:3000. `RUN_WORKER=true` runs the worker in the same process.

### Web

The web app in `apps/web` is plain ES modules with no build step; the server serves it as is. After editing `apps/web/index.html`, regenerate the Local page:

```bash
python infra/build-local-web.py
```

### Desktop

```bash
cd apps/desktop
npm ci
npx tauri build                              # Windows: NSIS installer
npx tauri build --bundles appimage,deb       # Linux: AppImage and .deb
```

Linux build dependencies:

```bash
sudo apt-get install libwebkit2gtk-4.1-dev libayatana-appindicator3-dev librsvg2-dev patchelf libxdo-dev libssl-dev libclang-dev cmake \
  gstreamer1.0-plugins-base gstreamer1.0-plugins-good gstreamer1.0-plugins-bad gstreamer1.0-libav
```

The GStreamer plugins are bundled into the AppImage, so M4A, AAC and Opus play on any distribution.

### Desktop Local

Assemble the bundled web app, then build with the Local configuration:

```bash
python infra/build-desktop-local.py
cd apps/desktop
RM_LOCAL=1 npx tauri build --config src-tauri/tauri.local.conf.json
```

In PowerShell: `$env:RM_LOCAL="1"; npx tauri build --config src-tauri/tauri.local.conf.json`. On Linux, add `--bundles appimage,deb`.

### Android

```bash
cd apps/mobile
./gradlew :app:assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`. To sign with your own key, set `RIZETUNE_KEYSTORE`, `RIZETUNE_KEYSTORE_PASSWORD`, `RIZETUNE_KEY_ALIAS` and `RIZETUNE_KEY_PASSWORD` as environment variables or in `~/.gradle/gradle.properties`. Without them, the release build is signed with the debug key.

### Android Local

```bash
cd apps/mobile-local
./gradlew :app:assembleRelease
```

The Local app has its own package name (`com.rizetune.local`) and installs side by side with the server edition. More in [apps/mobile-local/README.md](apps/mobile-local/README.md).

## Project layout

| Path | Contents |
| :--- | :--- |
| `server/api` | API and worker (Node.js running TypeScript directly, Fastify, Postgres, Redis). SQL migrations in `src/migrations` |
| `apps/web` | Web app and PWA (plain ES modules). `apps/web/local` is the browser Local edition |
| `apps/desktop` | Tauri 2 desktop app (Rust). `launcher/` is the "connect to a server" screen |
| `apps/mobile`, `apps/mobile-local` | Android apps (Kotlin, Jetpack Compose, Media3) |
| `packages/design-tokens`, `packages/brand` | Design tokens, logo and fonts |
| `infra` | Caddyfile, database backup script, Local edition build scripts, brand assets and tests |
| `docs` | Documentation |
| `docker-compose.yml`, `.env.example`, `install.sh` | Self-hosting |

## Documentation

- [Self-hosting](docs/SELF-HOSTING.md): installation, variables, domain and HTTPS, backups, updates, troubleshooting
- [Extensions](docs/EXTENSIONS.md): writing visualizers and panels
- [Discord](docs/DISCORD.md): showing what you are listening to on Discord
- [Design system](docs/DESIGN.md): colours, type, motifs and feature names
- [Third-party components](docs/THIRD_PARTY.md): bundled code and data, with their licenses

## Contributing

Issues and pull requests are welcome, in English or Portuguese. Read [CONTRIBUTING.md](.github/CONTRIBUTING.md) first. What changed in each version is in the [release notes](https://github.com/Pokeralho/RizeTune/releases).

## Security

Do not open a public issue for a vulnerability. Report it privately through [GitHub Security Advisories](https://github.com/Pokeralho/RizeTune/security/advisories/new). See [SECURITY.md](.github/SECURITY.md).

## License

RizeTune is free software under the [GNU General Public License v3.0](LICENSE) or later. You may use, study, modify and redistribute it; modified versions you distribute must keep the same license and publish their source code.

## Credits

- **Rajdhani**, **Inter**, **Archivo**, **Barlow Condensed** and **Sofia Sans Extra Condensed** fonts, under the SIL Open Font License 1.1 (`packages/brand/fonts/OFL-*.txt`).
- [butterchurn](https://github.com/jberg/butterchurn) (MilkDrop in the browser) and the community MilkDrop presets.
- [LRCLIB](https://lrclib.net) for synced lyrics.
- [kuromoji.js](https://github.com/takuyaa/kuromoji.js) (Apache-2.0) and the IPADIC dictionary, for romaji in Japanese lyrics.
- [yt-dlp](https://github.com/yt-dlp/yt-dlp) and [FFmpeg](https://ffmpeg.org) in the worker; [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) in Android Local.
- [Tauri](https://tauri.app), [Fastify](https://fastify.dev), [Media3/ExoPlayer](https://developer.android.com/media/media3), [Caddy](https://caddyserver.com).
- Metadata and covers from the public Deezer catalog.

Full list with licenses: [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md).

## Legal note

The name is a fan tribute to Rize from *Tokyo Ghoul*. RizeTune is not affiliated with, sponsored or endorsed by the rights holders of *Tokyo Ghoul*, and it ships no third-party art, logos or images.

RizeTune does not host, index or distribute music. You are responsible for the content you play, upload or download with it, including through the optional Hunt feature and the internet search of the Local editions, and for complying with the terms of the services involved and the copyright law of your country.

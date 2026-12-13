**English** · [Português (Brasil)](CHANGELOG.pt-BR.md)

# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.1.0] - 2026-12-13

First public release.

### Added

#### Server

- Docker Compose stack: Node/TypeScript API and worker, Postgres 16, Redis 7 and Caddy with automatic HTTPS. One-shot `install.sh` that generates the secrets, and a multi-arch image (`linux/amd64`, `linux/arm64`) at `ghcr.io/pokeralho/rizetune`.
- Incremental library scanner for FLAC, MP3, M4A/AAC, ALAC, Opus, Ogg, WAV, AIFF, WavPack, APE and DSF, with embedded and folder covers. Uploads from the browser.
- HTTP Range streaming over signed URLs and on-demand Opus 160/256 kbps transcoding.
- Background analysis (ReplayGain, Waveseek waveforms, BPM) and synced lyrics from LRCLIB.
- Accounts with invites, and a command-line tool to create users.
- Jam (clock-synced listening sessions with a shared queue) and Connect (remote control and handoff between devices) over WebSocket.
- Anteiku social hub with profiles, friends and chat; Rize Recap (week, month, year, all time); Blends; Smart Radio; Smart Shuffle; personal recommendations on the home page.
- Likes, history, collaborative playlists and per-song grades.
- Optional Caçar web ingestion (off by default): search the web, play right away, save to the library, similar-songs radio and Spotify / YouTube playlist import.
- Database backup script (`infra/backup-postgres.sh`).

#### Web / PWA

- Installable web app served by the server.
- Synced lyrics (LRC and word-by-word Enhanced LRC) with romaji for Japanese, Waveseek seek bar, MilkDrop and Kagune visualizers.
- 10-band EQ with presets, preamp, ReplayGain, gapless playback, crossfade and A-B loop.
- Sandboxed extensions (visualizers and panels in a single `.html` file).
- Sharing as RizeTune codes, links and QR share cards.
- Browser Local edition at `/local/`, which plays music from the device with no account.

#### Desktop (Windows, Linux)

- Tauri 2 app that connects to a RizeTune server.
- Windows installer (per user, no administrator rights, Portuguese and English) and Linux AppImage and `.deb`.
- System tray, background playback, Mini Player with window opacity on Windows, Discord Rich Presence and signed auto-updates.

#### Desktop Local (Windows, Linux)

- Offline player with the interface bundled in the app, reading the music folders on the PC.
- Formats the webview cannot play decoded inside the app: ALAC, AIFF, WavPack, Monkey's Audio and DSD (DSF / DFF).
- Internet search, instant playback and downloads through yt-dlp, which the app downloads on first use.
- Playlist import from Spotify, Deezer, Apple Music and YouTube links.
- Likes, playlists, history, Smart Radio and Rize Recap kept and computed on the device.

#### Android

- Native app (Kotlin, Jetpack Compose, Media3) for Android 8.0 or later, connected to a RizeTune server.
- Jam, Connect and chat.
- Offline downloads of songs and playlists, verified with SHA-256, with lyrics and waveforms.
- System equalizer with presets, preamp, ReplayGain and Skip Silence; Kagune, spectrum, vinyl and warp visualizers.
- In-app updates through the server.

#### Android Local

- Plays the music on the phone (MediaStore), with no login and no server. Installs side by side with the server edition.
- Optional synced lyrics from LRCLIB.
- Internet search (Deezer catalog and YouTube Music through NewPipe Extractor): play right away or save to `Music/RizeTune`.
- Backup and restore of likes, playlists and history as JSON.
- In-app updates from GitHub Releases.

[Unreleased]: https://github.com/Pokeralho/RizeTune/compare/v0.1.0...HEAD
[0.1.0]: https://github.com/Pokeralho/RizeTune/releases/tag/v0.1.0

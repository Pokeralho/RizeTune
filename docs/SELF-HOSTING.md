**English** · [Português (Brasil)](SELF-HOSTING.pt-BR.md)

# Self-hosting RizeTune

The complete server guide: requirements, installation, variables, domain and HTTPS, backups, updates and tips.
The server is a Docker Compose stack (`docker-compose.yml` at the root of the repository):

| Service | Role |
| :--- | :--- |
| `caddy` | Front door: serves the web interface (`apps/web`), proxies `/api` and `/ws`, automatic HTTPS |
| `api` | Node/TypeScript API (Fastify): login, catalog, streaming, Jam/Connect (WebSocket) |
| `worker` | Background jobs: analysis (ReplayGain, Waveseek, BPM), lyrics (LRCLIB) and, when enabled, Caçar |
| `postgres` | Database (Postgres 16) |
| `redis` | Realtime state and pub/sub between api and worker (Redis 7) |
| `init` | Runs once at startup: fixes the permissions of the data folders |

## Requirements

- Linux x86_64 or ARM64 (a Raspberry Pi 4/5 works), or any system with Docker.
- Docker Engine 24+ with Docker Compose v2 (`docker compose version`).
- About 1 GB of free RAM; disk space for the library plus about 5 % of it for the cache (covers, waveforms,
  transcodes).
- Recommended: data (`DATA_DIR`) on an SSD; the library can live on a hard drive.

## Installation

```bash
git clone https://github.com/Pokeralho/RizeTune.git && cd RizeTune
./install.sh
```

`install.sh` creates `.env` (random passwords for Postgres, the JWT secret and the admin), asks for the music folder
and the address, runs `docker compose up -d --build` and prints the address and the admin password. Running it again
is safe: an existing `.env` is kept. Without questions: `MUSIC_DIR=/srv/music SITE_ADDRESS=:80 ./install.sh --yes`.

Manual:

```bash
cp .env.example .env
nano .env                 # LIBRARY_ROOT, POSTGRES_PASSWORD (openssl rand -hex 24), SITE_ADDRESS/HTTP_PORT
docker compose up -d
docker compose logs api | grep -A3 "first boot"
```

With `ADMIN_PASSWORD` empty, the server generates a random password on first start and prints it **once** in the log.
Change it in **Ajustes** (Settings) after the first login. The interface is in Portuguese; this guide quotes its labels
as they appear. New users: **Amigos → Criar convite** (Friends → Create invite), or from the command line:

```bash
docker compose exec api node src/cli/create-user.ts maria          # asks for the password
docker compose exec api node src/cli/create-user.ts joao --admin
docker compose exec -e RIZETUNE_PASSWORD='password-with-8+' api node src/cli/create-user.ts ana   # no prompt (scripts)
```

### Prebuilt image (no compiling)

By default the server image is built from the checkout. To use the one published on the GitHub Container Registry,
set this in `.env`:

```bash
RIZETUNE_IMAGE=ghcr.io/pokeralho/rizetune:latest     # or a version: ghcr.io/pokeralho/rizetune:0.1.0
```

and run `docker compose pull && docker compose up -d --no-build`. Each release publishes the tags `<version>`
(`0.1.0`), `<major>.<minor>` (`0.1`) and `latest` (stable releases only), for linux/amd64 and linux/arm64. The web
interface still comes from the checkout (`apps/web`), so keep the repository on the same version as the image
(`git checkout v0.1.0`).

## Environment variables

They all live in the `.env` file at the root (read by Docker Compose). The default values are in `.env.example`.

### Docker Compose

| Variable | Default | Description |
| :--- | :--- | :--- |
| `SITE_ADDRESS` | `:80` | Address Caddy answers on. `:80` = plain HTTP; a domain (`music.example.com`) = automatic HTTPS |
| `HTTP_PORT` | `8080` | HTTP port published on the host |
| `HTTPS_PORT` | `8443` | HTTPS port published on the host (use 443 with a domain) |
| `LIBRARY_ROOT` | `./music` | Music library folder on the host |
| `DATA_DIR` | `./data` | Database, cache, certificates (subfolders `postgres`, `redis`, `assets`, `staging`, `caddy`) |
| `BACKUP_ROOT` | `./data/backups` | Destination of `infra/backup-postgres.sh` |
| `BACKUP_MIRROR_ROOT` | empty | Optional copy of the backups on another disk |
| `KEEP_DAYS` | `14` | Days of backups kept |
| `POSTGRES_PASSWORD` | `rizetune` | Database password. Change it before the first start (the database is never exposed outside Docker) |
| `RIZETUNE_IMAGE` | `rizetune-server:local` | Image for api and worker (see "Prebuilt image") |
| `RELEASES_URL` | GitHub Releases | Where `/downloads/*` redirects when the file is not in `apps/web/downloads` |

### Server (api and worker)

Read in `server/api/src/config.ts` and by the worker. Compose already sets the path and connection variables; the
others come from `.env`. The defaults below are the ones Compose applies.

| Variable | Default | Description |
| :--- | :--- | :--- |
| `JWT_SECRET` | generated | Secret for login tokens. Empty = generated on first start and kept in `DATA_DIR/assets/.jwt-secret`. If you set it, use 32+ random characters (shorter values are rejected) |
| `ADMIN_USERNAME` | `admin` | Admin user created when the database has no users |
| `ADMIN_PASSWORD` | empty | That admin's password; empty = random, printed once in the log |
| `INGEST_ENABLED` | `false` | Turns on **Caçar** (see below) |
| `SPOTIFY_CLIENT_ID` / `SPOTIFY_CLIENT_SECRET` | empty | Spotify playlist import through the official API (with Caçar on; without them the public embed is used) |
| `SCAN_ON_START` | `true` | Scans the library on every start (incremental: only new or changed files) |
| `WORKER_CONCURRENCY` | `2` | Simultaneous Caçar downloads |
| `TOKEN_TTL` | `30d` | Login lifetime |
| `STREAM_URL_TTL_SEC` | `21600` | Lifetime of signed streaming URLs |
| `LOG_LEVEL` | `info` | `debug`, `info`, `warn`, `error` |
| `DATABASE_URL` | set by Compose | Postgres connection |
| `REDIS_URL` | set by Compose | Redis connection (without Redis: single-instance mode, in memory) |
| `LIBRARY_DIR` / `ASSETS_DIR` / `STAGING_DIR` | `/library`, `/assets`, `/staging` | Paths inside the container |
| `PG_POOL_MAX` | `10` | Connections in the Postgres pool |
| `HOST` / `PORT` | `0.0.0.0` / `3000` | Where the API listens inside the container (do not change with Compose: Caddy and the healthcheck use port 3000) |
| `WEB_DIR` | empty | Development only: the API serves the web interface without Caddy |
| `RUN_WORKER` | empty | Development only: `true` runs the worker inside the API process |

Outside Compose (for example `npm start` directly on the machine), the code has different defaults for two of them:
`SCAN_ON_START` stays off unless it is `true`, and `WORKER_CONCURRENCY` is `6`.

## Music library

Any layout works; `Artist/Album/01 Track.flac` gives the best results. Formats: FLAC, MP3, M4A/AAC, ALAC, Opus, Ogg,
WAV, AIFF, WavPack, APE, DSF. The scanner reads tags and embedded covers, and also cover images in the album folder
(`cover`, `folder`, `front`, `album` or `albumart`, as `.jpg`, `.jpeg`, `.png` or `.webp`).

- New files: scanned on every start, or with the scan button in **Ajustes** (admin).
- For playback the folder can be read-only. To **upload files from the browser** or use Caçar, it must be writable by
  the container user (uid 1000): `sudo chown -R 1000:1000 /path/to/music`, or set the permissions your own way. An
  empty library folder that Docker creates on first start is handed to uid 1000 automatically by the `init` service.

## Domain and HTTPS

1. Point the DNS (A/AAAA record) of `music.example.com` at the server's public IP.
2. Open ports 80 and 443 on the firewall/router.
3. In `.env`: `SITE_ADDRESS=music.example.com`, `HTTP_PORT=80`, `HTTPS_PORT=443`.
4. `docker compose up -d`. Caddy obtains and renews the Let's Encrypt certificate by itself.

If ports 80/443 on the host are already taken by another proxy (nginx, Traefik and so on), keep `SITE_ADDRESS=:80`,
use a free port in `HTTP_PORT` and forward the domain from your proxy to `http://127.0.0.1:HTTP_PORT` (with WebSocket
support on `/ws` and no buffering on `/api`).

**Cloudflare:** the Cloudflare proxy works, but the free plan limits uploads to 100 MB per request.

### Tip: Tailscale

To use it only between you and your friends, without opening ports: install [Tailscale](https://tailscale.com) on the
server and on the devices and use `http://SERVER-NAME:8080` (WireGuard already encrypts the traffic). For HTTPS with a
valid certificate inside your Tailscale network, enable HTTPS in the Tailscale admin console, use
`SITE_ADDRESS=server.YOUR-NAME.ts.net` and `HTTPS_PORT=443`. To share with people who do not use Tailscale, see
Tailscale Funnel.

## Caçar (web ingestion, optional)

**Caçar** (Portuguese for "hunt") searches for songs in the Deezer catalog and on YouTube/SoundCloud/Bandcamp, plays
them right away and saves the audio to the library (yt-dlp + FFmpeg, with clean metadata and cover). It also enables
the radio of similar songs from the web and the import of Spotify/YouTube playlists. **It ships disabled.**

```bash
# .env
INGEST_ENABLED=true
```

`docker compose up -d` applies it. The server image already includes yt-dlp (build with `--build-arg WITH_YTDLP=false`
for an image without it).

> **Responsibility.** Downloading content from third-party sites may violate those sites' terms of service and the
> copyright law of your country. By enabling Caçar, **you** are responsible for using it only with content you have
> the right to download. The RizeTune project does not host, index or distribute music.

With Caçar off, the matching routes answer `403` with `"code": "INGEST_DISABLED"` and `GET /api/server-info` reports
`features.ingest: false`, so the apps hide the feature. yt-dlp goes stale quickly: update the image
(`docker compose build --pull`) when searches start to fail.

## Apps

- **Web/PWA**: open the server address; in Chrome/Edge/Safari, use "Install app" or "Add to Home Screen".
- **Desktop / Android**: download from [Releases](https://github.com/Pokeralho/RizeTune/releases) and enter the
  server address on first start.

Files in each release (`<v>` is the version, for example `0.1.0`):

| App | File |
| :--- | :--- |
| Desktop, Windows | `RizeTune_<v>_x64-setup.exe` |
| Desktop, Linux | `RizeTune_<v>_amd64.AppImage` or `RizeTune_<v>_amd64.deb` |
| Desktop Local (no server) | `RizeTune-Local_<v>_x64-setup.exe`, `RizeTune-Local_<v>_amd64.AppImage`, `RizeTune-Local_<v>_amd64.deb` |
| Android | `rizetune.apk` |
| Android Local (no server) | `rizetune-local.apk` |
| Server image | `ghcr.io/pokeralho/rizetune:<v>` |

- **App updates**: the desktop app reads its update manifest (`latest.json`, or `latest-local.json` for the Local
  edition) from GitHub Releases. The Android app also reads `android.json` from GitHub Releases, and downloads the new
  APK through your server at `/downloads/rizetune.apk`. Caddy serves that file from `apps/web/downloads/` when it
  exists there and otherwise redirects to the latest release (`RELEASES_URL`). To hand a different APK to the phones
  on your server, put `rizetune.apk` in `apps/web/downloads/` (local files win). Android Local downloads straight from
  GitHub.

## Backups

What matters: the database (users, playlists, likes, history, Recap) and `.env`. The cache in `DATA_DIR/assets` can be
regenerated; the library is yours (back it up however you like).

```bash
./infra/backup-postgres.sh                 # dump to BACKUP_ROOT/postgres + a copy of .env
crontab -e                                 # daily at 04:15:
15 4 * * *  /path/to/RizeTune/infra/backup-postgres.sh >> /path/to/RizeTune/data/backup.log 2>&1
```

Restore:

```bash
docker compose stop api worker
docker compose exec -T postgres pg_restore -U music -d music --clean --if-exists < data/backups/postgres/rizetune-YYYYMMDD-HHMMSS.dump
docker compose start api worker
```

`BACKUP_MIRROR_ROOT` copies each dump to a second disk. Dumps and `.env` copies older than `KEEP_DAYS` are deleted.

## Updating

```bash
git pull
docker compose up -d --build
```

Database migrations run by themselves when the API starts. Take a backup before updating across major versions. With
the published image: `git pull && docker compose pull && docker compose up -d --no-build`.

## Troubleshooting

- `docker compose ps` and `docker compose logs -f api worker caddy`.
- **"permission denied" on /assets**: the `init` service fixes the data folders at startup; if the library is not
  writable, uploads and Caçar fail (see "Music library").
- **Forgot the admin password**: if you used `install.sh` and never changed it, it is still in `.env` as
  `ADMIN_PASSWORD`. Otherwise create another admin with
  `docker compose exec api node src/cli/create-user.ts other-admin --admin` and sign in with it. The app has no way to
  reset another admin's password, so carry on with the new account.
- **Docker network conflicts with the LAN** (or "all predefined address pools have been fully subnetted"): create a
  `docker-compose.override.yml` that pins the subnet:

  ```yaml
  networks:
    default:
      ipam:
        config:
          - subnet: 172.30.0.0/24
  ```

- **Songs do not show up**: check `LIBRARY_ROOT` in `.env` (a path on the host) and run the scan in **Ajustes**.

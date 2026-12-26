# AGENTS.md: notes for AI coding assistants

RizeTune is a self-hosted music player (GPL-3.0-or-later): a Node/TypeScript server with a web app/PWA, Tauri 2
desktop apps and native Android apps. Human docs: [README.md](README.md) (English) and
[README.pt-BR.md](README.pt-BR.md). The app interface is in Brazilian Portuguese; code, comments and docs are in
English with a pt-BR copy of each user-facing document.

## Layout

| Path | What it is | Check it with |
| --- | --- | --- |
| `server/api/` | API + worker (Node 24, TypeScript run directly by `node`, Fastify, Postgres 16, Redis 7) | `npm ci && npx tsc --noEmit && npm test` |
| `server/api/Dockerfile` | the image published as `ghcr.io/pokeralho/rizetune` | `docker build -t rizetune-server:ci server/api` |
| `apps/web/` | web app / PWA, plain JS served by the server; `apps/web/local/` is the Local edition | `node --check apps/web/js/*.js apps/web/local/*.js` and `node --test "infra/tests/*.test.mjs"` |
| `apps/desktop/src-tauri/` | desktop app (Rust, Tauri 2); `RM_LOCAL=1` builds the Local edition | `cargo check --locked` (with and without `RM_LOCAL=1`) |
| `apps/mobile/`, `apps/mobile-local/` | Android apps (Kotlin, Jetpack Compose, Media3) | `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` |
| `docker-compose.yml`, `infra/caddy/`, `.env.example`, `install.sh` | self-hosting stack | `cp .env.example .env && docker compose config --quiet`, `bash -n install.sh` |
| `docs/` | self-hosting, extensions, Discord, design | |

CI (`.github/workflows/ci.yml`) runs all of the checks above on every pull request; keep it green.

## Releases

Pushing a `v*` tag runs `.github/workflows/release.yml`: it signs the desktop and Android builds, pushes the server
image to ghcr.io and creates one GitHub release. Never print, log or commit the signing secrets
(`TAURI_SIGNING_PRIVATE_KEY*`, `RIZETUNE_KEYSTORE_*`, `RIZETUNE_KEY_*`), and keep third-party actions pinned to a
commit SHA in that workflow.

## Rules

- Never commit `.env`, keystores (`*.jks`, `*.keystore`), Tauri signing keys or real user data (`.gitignore` already ignores `.env*` and keystores).
- Database changes go in a new file under `server/api/src/migrations/`; never edit a migration that was released.
- Keep the self-hosting docs (`docs/SELF-HOSTING.md` and `.pt-BR.md`) in step with `docker-compose.yml` and `.env.example`.
- The optional "Caçar" web ingestion (yt-dlp) stays off by default (`INGEST_ENABLED=false`).
- Security reports: see [.github/SECURITY.md](.github/SECURITY.md); do not discuss vulnerabilities in public issues.

## Related projects

Part of the DarkHub ecosystem: <https://darkhub.ink>. Other public repositories by the same author:
[darkhub-suite](https://github.com/Pokeralho/darkhub-suite), [kalkan-rs](https://github.com/Pokeralho/kalkan-rs),
[darkhub-vault-extension](https://github.com/Pokeralho/darkhub-vault-extension).

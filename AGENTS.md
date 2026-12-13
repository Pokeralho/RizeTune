# RizeTune: notes for coding agents

Self-hosted music platform (GPL-3.0-or-later). Server: Node/TypeScript API + worker in `server/api` (Node runs the `.ts`
sources directly, no build step), Postgres 16, Redis 7 and Caddy via the root `docker-compose.yml` (+ `.env`,
`infra/caddy/Caddyfile`). Web/PWA in `apps/web` (plain ES modules). Desktop: Tauri 2 in `apps/desktop`, two editions:
thin client (loads a self-hosted server URL) and Local (`RM_LOCAL=1` + `src-tauri/tauri.local.conf.json`, bundles the
web UI assembled by `infra/build-desktop-local.py`). Android: `apps/mobile` (server) and `apps/mobile-local` (Local).
Design system and feature names (Rize Recap, Anteiku, Kagune, Caçar): `docs/DESIGN.md`. Self-hosting: `docs/SELF-HOSTING.md`.
Contribution workflow: `CONTRIBUTING.md`.

## Rules

- UI copy is Brazilian Portuguese (pt-BR) and short; follow `docs/DESIGN.md` ("20区 · Ink & Kakugan").
- No third-party art. Never commit secrets, keystores or the Tauri updater private key.
- The web source tree never carries `?v=` cache-busters; every module must have exactly one URL.
- After editing `apps/web/index.html`, run `python infra/build-local-web.py` and commit `apps/web/local/`.
- Schema changes: add a new numbered file in `server/api/src/migrations`; never edit an applied one.
- "Caçar" (yt-dlp web ingestion) is optional and off by default (`INGEST_ENABLED`); new ingestion routes must be
  listed in `server/api/src/ingest-gate.ts`.
- Documentation is bilingual: `X.md` (English, the default) and `X.pt-BR.md` (Brazilian Portuguese) in the same
  folder, each starting with a language switcher line. Keep both in sync.
- Tests use synthetic data only (generated fixtures, in-memory database); never a real library or a personal device.
- Before finishing: `cd server/api && npx tsc --noEmit && npm test`; `node --check` the web JS you touched;
  `node --test infra/tests` for web helpers; `cargo check` in `apps/desktop/src-tauri` for desktop changes.
- Do not run `connectedAndroidTest` on a personal phone: it uninstalls the installed app (and its data).

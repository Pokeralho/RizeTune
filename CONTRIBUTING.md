**English** · [Português (Brasil)](CONTRIBUTING.pt-BR.md)

# Contributing to RizeTune

Thanks for your interest. Issues and pull requests are welcome, in English or Portuguese. Please follow the [Code of Conduct](CODE_OF_CONDUCT.md).

## Before you start

- **Bugs:** open an issue with the bug report form. Include the versions (server and app), your system, steps to reproduce and logs (`docker compose logs api worker`; on the Linux desktop app, start it from a terminal with `RM_DEBUG=1`).
- **Large features:** open an issue to discuss the idea before writing a lot of code.
- **Security issues:** do **not** open a public issue. See [SECURITY.md](SECURITY.md).

## Project layout

| Path | Contents |
| :--- | :--- |
| `server/api` | API and worker (Node.js 22.18+ running TypeScript directly, Fastify, Postgres, Redis). SQL migrations in `src/migrations` |
| `apps/web` | Web app and PWA (plain ES modules, no build step). `apps/web/local` is the browser Local edition |
| `apps/desktop` | Tauri 2 desktop app (Rust). `launcher/` is the "connect to a server" screen; the Local edition bundles `apps/web` |
| `apps/mobile`, `apps/mobile-local` | Android apps (Kotlin, Jetpack Compose, Media3) |
| `packages/design-tokens`, `packages/brand` | Design tokens, logo and fonts (OFL) |
| `infra` | Caddyfile, backup script, Local edition build scripts, brand assets and tests |
| `docs` | Self-hosting guide, extensions, Discord, design system and third-party components |

## Development environment

Server without Docker (Windows, macOS or Linux):

```bash
cd server/api
npm ci
npm run dev-db                         # embedded Postgres (PGlite) on 127.0.0.1:5433; leave it running
# in another terminal, in server/api:
WEB_DIR=../../apps/web DATABASE_URL=postgres://postgres@127.0.0.1:5433/postgres PG_POOL_MAX=1 \
  LIBRARY_DIR=/path/to/test-music RUN_WORKER=true npm run dev
```

Open http://127.0.0.1:3000. On the first start the admin password is printed in the terminal. Variables can also go in `server/api/.env` (not tracked by git). To test the Android app against this server, run `adb reverse tcp:3000 tcp:3000` and sign in with the server `http://localhost:3000`.

Full stack with Docker:

```bash
cp .env.example .env
docker compose up -d --build
```

Desktop: `cd apps/desktop && npm ci && npx tauri dev`, then enter your development server in the connect screen. For the Local edition and release builds, see [Build from source](README.md#build-from-source) in the README.

Android: `cd apps/mobile && ./gradlew :app:assembleDebug` (JDK 17). Debug builds use the `.qa` package suffix and install next to the release app. Do not run `connectedAndroidTest` on a phone you use every day: it uninstalls the installed app and its data.

## Before opening a pull request

CI (`.github/workflows/ci.yml`) runs the same checks you can run locally:

```bash
cd server/api && npx tsc --noEmit && npm test              # server types and API tests
for f in apps/web/js/*.js apps/web/local/*.js; do node --check "$f"; done
node --test infra/tests                                     # web, Local edition and desktop helper unit tests
cd apps/desktop/src-tauri && cargo check                    # desktop (also with RM_LOCAL=1 for the Local edition)
cd apps/mobile && ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug   # Android (and apps/mobile-local)
```

Run each line from the repository root.

- Changed `apps/web/index.html`? Run `python infra/build-local-web.py` and commit `apps/web/local/` too.
- Changed the database schema? Add a new numbered migration in `server/api/src/migrations`. Never edit one that has already been applied.
- Added a route that searches, streams or downloads from third-party sites? List it in `server/api/src/ingest-gate.ts`, so it stays off while Caçar is disabled.
- Web source files never carry `?v=` cache-busters: every module must have exactly one URL.
- Interface text is Brazilian Portuguese and short. For visuals, follow [docs/DESIGN.md](docs/DESIGN.md).
- No third-party art, logos or images (including from *Tokyo Ghoul*).
- Never commit secrets, keystores or signing keys.
- Keep commits small and descriptive. [Conventional Commits](https://www.conventionalcommits.org) style is welcome: `feat(web): …`, `fix(server): …`.
- Add user-visible changes to the `Unreleased` section of [CHANGELOG.md](CHANGELOG.md) and [CHANGELOG.pt-BR.md](CHANGELOG.pt-BR.md).
- Documentation exists in English (`X.md`) and Brazilian Portuguese (`X.pt-BR.md`). If you change one, update the other, or say in the pull request that it still needs a translation.

## Releases

For maintainers: optionally update the version in `apps/desktop/src-tauri/tauri.conf.json`, `Cargo.toml` and `package.json` (the workflow uses the tag's version either way), move the `Unreleased` changelog entries under the new version, then create and push a `vX.Y.Z` tag. The `.github/workflows/release.yml` workflow builds and signs every app and publishes the release. The required repository secrets are listed at the top of that file.

## License

By contributing, you agree that your contribution is licensed under the [GPL-3.0-or-later](LICENSE), the same license as the project.

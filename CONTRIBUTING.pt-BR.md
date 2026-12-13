[English](CONTRIBUTING.md) · **Português (Brasil)**

# Contribuindo com o RizeTune

Obrigado pelo interesse. Issues e pull requests são bem-vindos, em português ou inglês. Siga o [Código de Conduta](CODE_OF_CONDUCT.pt-BR.md).

## Antes de começar

- **Bugs:** abra uma issue com o formulário de bug. Informe as versões (servidor e app), o sistema, os passos para reproduzir e os logs (`docker compose logs api worker`; no app desktop para Linux, abra o app pelo terminal com `RM_DEBUG=1`).
- **Funcionalidades grandes:** abra uma issue para conversar sobre a ideia antes de escrever muito código.
- **Falhas de segurança:** **não** abra uma issue pública. Veja o [SECURITY.pt-BR.md](SECURITY.pt-BR.md).

## Estrutura do projeto

| Caminho | Conteúdo |
| :--- | :--- |
| `server/api` | API e worker (Node.js 22.18+ rodando TypeScript direto, Fastify, Postgres, Redis). Migrações SQL em `src/migrations` |
| `apps/web` | App web e PWA (ES modules puros, sem etapa de build). `apps/web/local` é a edição Local para o navegador |
| `apps/desktop` | App desktop em Tauri 2 (Rust). `launcher/` é a tela "conectar a um servidor"; a edição Local embute o `apps/web` |
| `apps/mobile`, `apps/mobile-local` | Apps Android (Kotlin, Jetpack Compose, Media3) |
| `packages/design-tokens`, `packages/brand` | Tokens de design, logo e fontes (OFL) |
| `infra` | Caddyfile, script de backup, scripts de build da edição Local, arte da marca e testes |
| `docs` | Guia de hospedagem, extensões, Discord, design system e componentes de terceiros |

## Ambiente de desenvolvimento

Servidor sem Docker (Windows, macOS ou Linux):

```bash
cd server/api
npm ci
npm run dev-db                         # Postgres embutido (PGlite) em 127.0.0.1:5433; deixe rodando
# em outro terminal, em server/api:
WEB_DIR=../../apps/web DATABASE_URL=postgres://postgres@127.0.0.1:5433/postgres PG_POOL_MAX=1 \
  LIBRARY_DIR=/caminho/para/musicas-de-teste RUN_WORKER=true npm run dev
```

Abra http://127.0.0.1:3000. No primeiro start a senha do admin aparece no terminal. As variáveis também podem ir num `server/api/.env` (não versionado). Para testar o app Android contra esse servidor, rode `adb reverse tcp:3000 tcp:3000` e entre com o servidor `http://localhost:3000`.

Stack completa com Docker:

```bash
cp .env.example .env
docker compose up -d --build
```

Desktop: `cd apps/desktop && npm ci && npx tauri dev` e informe o seu servidor de desenvolvimento na tela de conexão. Para a edição Local e os builds de release, veja [Compilar a partir do código](README.pt-BR.md#compilar-a-partir-do-código) no README.

Android: `cd apps/mobile && ./gradlew :app:assembleDebug` (JDK 17). Os builds de debug usam o sufixo de pacote `.qa` e são instalados ao lado do app de release. Não rode `connectedAndroidTest` num celular que você usa no dia a dia: ele desinstala o app instalado e os dados dele.

## Antes de abrir o pull request

O CI (`.github/workflows/ci.yml`) roda as mesmas verificações que você pode rodar localmente:

```bash
cd server/api && npx tsc --noEmit && npm test              # tipos e testes da API do servidor
for f in apps/web/js/*.js apps/web/local/*.js; do node --check "$f"; done
node --test infra/tests                                     # testes unitários da web, da edição Local e do desktop
cd apps/desktop/src-tauri && cargo check                    # desktop (também com RM_LOCAL=1 para a edição Local)
cd apps/mobile && ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug   # Android (e apps/mobile-local)
```

Rode cada linha a partir da raiz do repositório.

- Mudou o `apps/web/index.html`? Rode `python infra/build-local-web.py` e inclua o `apps/web/local/` no commit.
- Mudou o esquema do banco? Crie uma nova migração numerada em `server/api/src/migrations`. Nunca edite uma que já foi aplicada.
- Criou uma rota que busca, transmite ou baixa de sites de terceiros? Inclua-a em `server/api/src/ingest-gate.ts`, para que ela fique desligada enquanto o Caçar estiver desativado.
- Os arquivos da web nunca levam cache-busters `?v=`: cada módulo tem exatamente uma URL.
- Os textos da interface são em português do Brasil e curtos. Para o visual, siga o [docs/DESIGN.pt-BR.md](docs/DESIGN.pt-BR.md).
- Sem arte, logos ou imagens de terceiros (incluindo de *Tokyo Ghoul*).
- Nunca faça commit de segredos, keystores ou chaves de assinatura.
- Commits pequenos e descritivos. O estilo [Conventional Commits](https://www.conventionalcommits.org) é bem-vindo: `feat(web): …`, `fix(server): …`.
- Registre as mudanças visíveis para o usuário na seção `Unreleased` do [CHANGELOG.md](CHANGELOG.md) e do [CHANGELOG.pt-BR.md](CHANGELOG.pt-BR.md).
- A documentação existe em inglês (`X.md`) e em português do Brasil (`X.pt-BR.md`). Se mudar uma, atualize a outra, ou avise no pull request que ainda falta a tradução.

## Releases

Para mantenedores: se quiser, atualize a versão em `apps/desktop/src-tauri/tauri.conf.json`, `Cargo.toml` e `package.json` (o workflow usa a versão da tag de qualquer forma), mova as entradas `Unreleased` do changelog para a nova versão, crie a tag `vX.Y.Z` e faça push dela. O workflow `.github/workflows/release.yml` compila e assina todos os apps e publica o release. Os segredos necessários do repositório estão listados no topo desse arquivo.

## Licença

Ao contribuir, você concorda que a sua contribuição é licenciada sob a [GPL-3.0-or-later](LICENSE), a mesma licença do projeto.

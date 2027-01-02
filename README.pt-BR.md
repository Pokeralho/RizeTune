[English](README.md) · **Português (Brasil)**

# RizeTune

Um player de música self-hosted para você e seus amigos: transmita a sua própria biblioteca a partir do seu servidor, ouça junto em tempo real e mantenha os seus arquivos nas suas máquinas.

[![Licença: GPL-3.0](https://img.shields.io/github/license/Pokeralho/RizeTune)](LICENSE)
[![Último release](https://img.shields.io/github/v/release/Pokeralho/RizeTune)](https://github.com/Pokeralho/RizeTune/releases/latest)
[![CI](https://img.shields.io/github/actions/workflow/status/Pokeralho/RizeTune/ci.yml?branch=main&label=CI)](https://github.com/Pokeralho/RizeTune/actions/workflows/ci.yml)

## O que é

O RizeTune é uma alternativa livre e de código aberto aos serviços de streaming, feita para a música que você já tem. Ele é formado por:

- um **servidor** (Docker Compose) que lê a sua pasta de música e a transmite, com um app web que pode ser instalado como PWA;
- um **app desktop** para Windows e Linux e um **app Android** nativo que se conectam a esse servidor;
- edições **Local** dos apps desktop e Android, que tocam a música que já está no aparelho, sem servidor. A conta do Google é opcional nas duas.

Sem anúncios e sem conta em serviço de terceiros. O visual é um tema de tinta e carmesim inspirado em *Tokyo Ghoul* ("20区 · Ink & Kakugan", veja [docs/DESIGN.pt-BR.md](docs/DESIGN.pt-BR.md)). Os apps falam inglês e português do Brasil: escolha na primeira tela ou depois, em Ajustes.

## Recursos

- **A sua biblioteca, transmitida.** FLAC, MP3, M4A/AAC, ALAC, Opus, Ogg, WAV, AIFF, WavPack, APE e DSF. Scanner incremental da biblioteca, envio de arquivos pelo navegador, streaming HTTP com Range e transcode Opus 160/256 kbps sob demanda.
- **Jam.** Ouça junto em tempo real, com reprodução sincronizada pelo relógio e fila compartilhada.
- **Connect.** Controle a reprodução de outro aparelho e passe a música tocando entre celular, PC e web.
- **Anteiku.** O ponto de encontro: Jam, Connect e Recap, além de perfis, amigos, convites e conversa.
- **Rize Recap.** A sua retrospectiva (semana, mês, ano ou desde sempre) em cards exportáveis como PNG.
- **Blends, Smart Radio e Smart Shuffle.** Uma playlist que mistura o gosto de duas pessoas, uma rádio infinita a partir de uma música e um embaralhamento guiado pelo seu gosto, tudo calculado sobre a sua própria biblioteca.
- **Descoberta (Desktop Local).** Músicas sem fim que você ainda não tem, de artistas próximos do que você ouve no app e na sua conta do YouTube, ou de um estilo que você escolher. A lista lida do YouTube fica só no PC e pode ser desligada em Ajustes.
- **Letras sincronizadas** (LRC e Enhanced LRC palavra por palavra, toque num verso para pular) via [LRCLIB](https://lrclib.net), com romaji nas letras em japonês. As edições locais também acham músicas cujo título veio de um vídeo, usam a legenda do próprio vídeo quando ninguém publicou a letra, e deixam procurar e escolher a letra à mão. Quando o clipe tem introdução ou cenas próprias, as legendas dele recolocam a letra no tempo certo. As edições locais também ouvem a voz, no próprio aparelho, e levam a letra para onde cada verso começa de verdade.
- **Quatro estilos.** Original, Kakugan, Sintonia e Capa, escolhidos na primeira vez que o app abre e trocados quando quiser em Ajustes.
- **Waveseek.** Uma barra de progresso desenhada com a forma de onda real da faixa.
- **Visualizers que seguem a batida.** Bumbo, caixa, chimbal, andamento e drops são ouvidos na música enquanto ela toca. O **Kagune** é uma criatura 3D em volta da capa, e o **Verso** enche a tela com o verso cantado, com o espectro correndo dentro das letras; os dois existem em todas as plataformas, e os outros estilos também podem mostrar o verso atual. MilkDrop (butterchurn), Kakugan e Rinkaku na web e no desktop; Espectro, Vinil e Warp no Android.
- **Som.** EQ de 10 bandas com presets (incluindo "Anteiku Warm"), preamp, ReplayGain, reprodução sem pausas e crossfade na web e no desktop; equalizador do sistema, ReplayGain e Skip Silence no Android.
- **Extensões.** Visualizers e painéis laterais isolados, cada um num único arquivo `.html` ([docs/EXTENSIONS.pt-BR.md](docs/EXTENSIONS.pt-BR.md)).
- **Compartilhar.** Compartilhe uma música, um álbum ou uma playlist como código RizeTune, link ou card com QR.
- **Offline no Android.** Baixe músicas e playlists, com verificação SHA-256 (letras e waveform inclusas).
- **Extras do desktop.** Bandeja do sistema, reprodução em segundo plano, Mini Player (com opacidade da janela no Windows), Discord Rich Presence ([docs/DISCORD.pt-BR.md](docs/DISCORD.pt-BR.md)) e atualização automática assinada.
- **Caçar** (opcional, desligado por padrão). Procure uma música na web, ouça na hora e salve na biblioteca com o yt-dlp. Veja [docs/SELF-HOSTING.pt-BR.md](docs/SELF-HOSTING.pt-BR.md) e o [aviso legal](#aviso-legal).

## Edições

| Edição | O que é | Precisa de servidor? |
| :--- | :--- | :--- |
| **Servidor + Web/PWA** | API e worker em Node/TypeScript, Postgres 16, Redis 7 e Caddy via Docker Compose. O servidor também serve o app web, que pode ser instalado como PWA. | É o servidor |
| **Desktop** (Windows, Linux) | App Tauri 2 que abre o seu servidor, com Mini Player, bandeja e Discord Rich Presence. | Sim |
| **Desktop Local** (Windows, Linux) | Player offline: a interface vem dentro do app e toca as pastas de música do PC. Também busca, toca e baixa músicas da internet. Quando o YouTube recusa a sua rede, a música toca pelo player oficial dele, atrás dos controles do próprio app e com os anúncios dele, se o dono do vídeo deixar, e os downloads esperam e são tentados de novo. Entrar com o Google é opcional: ajuda nesse caso e leva o seu histórico e as suas curtidas do YouTube para as sugestões do Início. | Não |
| **Android** | App nativo (Kotlin, Jetpack Compose, Media3) conectado ao seu servidor, com downloads offline. Android 8.0 ou mais recente. | Sim |
| **Android Local** | Toca as músicas do celular, sem servidor. Também busca, toca e baixa músicas da internet. Quando o YouTube recusa a sua rede, a música toca pelo player oficial dele (visível, com os anúncios dele, só com o app na tela) se o dono do vídeo deixar, e os downloads esperam e são tentados de novo. Entrar com o Google é opcional: traz para o Início as músicas e os podcasts do seu histórico, das suas curtidas e das suas playlists do YouTube. Tem páginas de artista, podcasts para ouvir ou assistir, gestos que você mesmo desenha, e pode tocar ao conectar o fone. Android 8.0 ou mais recente. | Não |

Todo servidor também oferece uma versão da edição Local para o navegador em `/local/`, que toca a música do aparelho em que ela é aberta.

As edições Local guardam curtidas, playlists e histórico no aparelho e calculam Smart Radio e Rize Recap nele mesmo. Os recursos sociais (Jam, Connect, Blends, conversa) precisam de um servidor.

### Qual arquivo baixar

Todos os arquivos estão na página do [último release](https://github.com/Pokeralho/RizeTune/releases/latest). `<versão>` é o número do release, por exemplo `0.1.0`.

| Edição | Windows | Linux | Android |
| :--- | :--- | :--- | :--- |
| Desktop | `RizeTune_<versão>_x64-setup.exe` | `RizeTune_<versão>_amd64.AppImage` ou `RizeTune_<versão>_amd64.deb` | |
| Desktop Local | `RizeTune-Local_<versão>_x64-setup.exe` | `RizeTune-Local_<versão>_amd64.AppImage` ou `RizeTune-Local_<versão>_amd64.deb` | |
| Android | | | `rizetune.apk` |
| Android Local | | | `rizetune-local.apk` |

O servidor não é um download: rode-o a partir deste repositório ou da imagem Docker `ghcr.io/pokeralho/rizetune` (veja abaixo).

`latest.json`, `latest-local.json`, `android.json` e `android-local.json` são os feeds de atualização que os apps leem; você não precisa deles. O instalador do Windows instala para o usuário atual e não pede permissão de administrador. Os apps se atualizam sozinhos a partir dos releases assinados.

## Começo rápido

### Usar os apps

1. Baixe o arquivo da sua edição no [último release](https://github.com/Pokeralho/RizeTune/releases/latest).
2. As edições **Local** funcionam na hora com a música do aparelho.
3. Os apps **Desktop** e **Android** pedem o endereço do seu servidor no primeiro start.

### Hospedar um servidor

Requisitos: Linux (ou qualquer máquina com Docker), Docker Engine com Docker Compose v2, cerca de 1 GB de RAM livre.

```bash
git clone https://github.com/Pokeralho/RizeTune.git && cd RizeTune
./install.sh
```

O instalador cria o `.env` com segredos aleatórios, pergunta a pasta de música e o endereço, sobe tudo e mostra a senha do admin. Sem o instalador:

```bash
cp .env.example .env      # defina LIBRARY_ROOT (pasta de música) e POSTGRES_PASSWORD
docker compose up -d
docker compose logs api | grep -A3 "first boot"   # usuário e senha do admin
```

Abra `http://IP-DO-SERVIDOR:8080`, entre como admin e convide os amigos (Amigos → Criar convite). Para usar a imagem publicada em vez de compilar, defina `RIZETUNE_IMAGE=ghcr.io/pokeralho/rizetune:latest` no `.env`.

Domínio próprio com HTTPS automático, backups, atualização, Tailscale e todas as variáveis: **[docs/SELF-HOSTING.pt-BR.md](docs/SELF-HOSTING.pt-BR.md)**.

## Compilar a partir do código

Pré-requisitos, conforme o que você for compilar: Docker; Node.js 22.18 ou mais recente (o CI usa o Node 24); Python 3; Rust stable com os [pré-requisitos do Tauri 2](https://tauri.app/start/prerequisites/); JDK 17 com o Android SDK. O app desktop também precisa do CMake e da libclang (LLVM; `LIBCLANG_PATH` diz onde ela está quando não está instalada).

### Servidor

Com Docker, na raiz do repositório:

```bash
cp .env.example .env
docker compose up -d --build
```

Sem Docker (Windows, macOS ou Linux), com um Postgres embutido (PGlite) para desenvolvimento:

```bash
cd server/api
npm ci
npm run dev-db            # Postgres em 127.0.0.1:5433; deixe rodando
# em outro terminal, em server/api:
WEB_DIR=../../apps/web DATABASE_URL=postgres://postgres@127.0.0.1:5433/postgres PG_POOL_MAX=1 \
  RUN_WORKER=true npm run dev
```

A API e o app web ficam em http://127.0.0.1:3000. `RUN_WORKER=true` roda o worker no mesmo processo.

### Web

O app web em `apps/web` é feito de ES modules puros, sem etapa de build; o servidor o entrega como está. Depois de editar `apps/web/index.html`, gere de novo a página Local:

```bash
python infra/build-local-web.py
```

### Desktop

```bash
cd apps/desktop
npm ci
npx tauri build                              # Windows: instalador NSIS
npx tauri build --bundles appimage,deb       # Linux: AppImage e .deb
```

Dependências de build no Linux:

```bash
sudo apt-get install libwebkit2gtk-4.1-dev libayatana-appindicator3-dev librsvg2-dev patchelf libxdo-dev libssl-dev libclang-dev cmake \
  gstreamer1.0-plugins-base gstreamer1.0-plugins-good gstreamer1.0-plugins-bad gstreamer1.0-libav
```

Os plugins do GStreamer vão dentro do AppImage, para que M4A, AAC e Opus toquem em qualquer distribuição.

### Desktop Local

Monte o app web embutido e depois compile com a configuração Local:

```bash
python infra/build-desktop-local.py
cd apps/desktop
RM_LOCAL=1 npx tauri build --config src-tauri/tauri.local.conf.json
```

No PowerShell: `$env:RM_LOCAL="1"; npx tauri build --config src-tauri/tauri.local.conf.json`. No Linux, acrescente `--bundles appimage,deb`.

### Android

```bash
cd apps/mobile
./gradlew :app:assembleRelease
```

O APK sai em `app/build/outputs/apk/release/app-release.apk`. Para assinar com a sua própria chave, defina `RIZETUNE_KEYSTORE`, `RIZETUNE_KEYSTORE_PASSWORD`, `RIZETUNE_KEY_ALIAS` e `RIZETUNE_KEY_PASSWORD` como variáveis de ambiente ou em `~/.gradle/gradle.properties`. Sem elas, o build de release é assinado com a chave de debug.

### Android Local

```bash
cd apps/mobile-local
./gradlew :app:assembleRelease
```

O app Local tem o próprio nome de pacote (`com.rizetune.local`) e é instalado ao lado da edição do servidor. Mais em [apps/mobile-local/README.md](apps/mobile-local/README.md).

## Estrutura do projeto

| Caminho | Conteúdo |
| :--- | :--- |
| `server/api` | API e worker (Node.js rodando TypeScript direto, Fastify, Postgres, Redis). Migrações SQL em `src/migrations` |
| `apps/web` | App web e PWA (ES modules puros). `apps/web/local` é a edição Local para o navegador |
| `apps/desktop` | App desktop em Tauri 2 (Rust). `launcher/` é a tela "conectar a um servidor" |
| `apps/mobile`, `apps/mobile-local` | Apps Android (Kotlin, Jetpack Compose, Media3) |
| `packages/design-tokens`, `packages/brand` | Tokens de design, logo e fontes |
| `infra` | Caddyfile, script de backup do banco, scripts de build da edição Local, arte da marca e testes |
| `docs` | Documentação |
| `docker-compose.yml`, `.env.example`, `install.sh` | Self-hosting |

## Documentação

- [Self-hosting](docs/SELF-HOSTING.pt-BR.md): instalação, variáveis, domínio e HTTPS, backups, atualização, solução de problemas
- [Extensões](docs/EXTENSIONS.pt-BR.md): como escrever visualizers e painéis
- [Discord](docs/DISCORD.pt-BR.md): mostrar no Discord o que você está ouvindo
- [Design system](docs/DESIGN.pt-BR.md): cores, tipografia, motivos e nomes dos recursos
- [Componentes de terceiros](docs/THIRD_PARTY.pt-BR.md): código e dados incluídos, com as licenças

## Contribuindo

Issues e pull requests são bem-vindos, em português ou inglês. Leia antes o [CONTRIBUTING.pt-BR.md](.github/CONTRIBUTING.pt-BR.md). O que mudou em cada versão está nas [notas das releases](https://github.com/Pokeralho/RizeTune/releases).

## Segurança

Não abra uma issue pública para uma vulnerabilidade. Reporte em particular pelo [GitHub Security Advisories](https://github.com/Pokeralho/RizeTune/security/advisories/new). Veja o [SECURITY.pt-BR.md](.github/SECURITY.pt-BR.md).

## Licença

O RizeTune é software livre sob a [GNU General Public License v3.0](LICENSE) ou posterior. Você pode usar, estudar, modificar e redistribuir; versões modificadas que você distribuir precisam manter a mesma licença e publicar o código-fonte.

## Créditos

- Fontes **Rajdhani**, **Inter**, **Archivo**, **Barlow Condensed** e **Sofia Sans Extra Condensed**, sob a SIL Open Font License 1.1 (`packages/brand/fonts/OFL-*.txt`).
- [butterchurn](https://github.com/jberg/butterchurn) (MilkDrop no navegador) e os presets MilkDrop da comunidade.
- [LRCLIB](https://lrclib.net) pelas letras sincronizadas.
- [kuromoji.js](https://github.com/takuyaa/kuromoji.js) (Apache-2.0) e o dicionário IPADIC, para o romaji das letras em japonês.
- [yt-dlp](https://github.com/yt-dlp/yt-dlp) e [FFmpeg](https://ffmpeg.org) no worker; [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) no Android Local.
- [Tauri](https://tauri.app), [Fastify](https://fastify.dev), [Media3/ExoPlayer](https://developer.android.com/media/media3), [Caddy](https://caddyserver.com).
- Metadados e capas do catálogo público do Deezer.

Lista completa com as licenças: [docs/THIRD_PARTY.pt-BR.md](docs/THIRD_PARTY.pt-BR.md).

## Aviso legal

O nome é uma homenagem de fã à Rize, de *Tokyo Ghoul*. O RizeTune não é afiliado, patrocinado nem endossado pelos detentores dos direitos de *Tokyo Ghoul*, e não inclui arte, logos nem imagens de terceiros.

O RizeTune não hospeda, indexa nem distribui música. Você é responsável pelo conteúdo que toca, envia ou baixa com ele, inclusive pelo recurso opcional Caçar e pela busca na internet das edições Local, e por respeitar os termos dos serviços envolvidos e a lei de direitos autorais do seu país.

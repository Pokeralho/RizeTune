[English](CHANGELOG.md) · **Português (Brasil)**

# Changelog

Todas as mudanças relevantes deste projeto ficam registradas neste arquivo.

O formato segue o [Keep a Changelog](https://keepachangelog.com/pt-BR/1.1.0/), e este projeto adota o [Versionamento Semântico](https://semver.org/lang/pt-BR/spec/v2.0.0.html).

## [Unreleased]

## [0.1.0] - 2026-12-13

Primeiro release público.

### Adicionado

#### Servidor

- Stack Docker Compose: API e worker em Node/TypeScript, Postgres 16, Redis 7 e Caddy com HTTPS automático. Instalador `install.sh` que gera os segredos, e imagem multi-arquitetura (`linux/amd64`, `linux/arm64`) em `ghcr.io/pokeralho/rizetune`.
- Scanner incremental da biblioteca para FLAC, MP3, M4A/AAC, ALAC, Opus, Ogg, WAV, AIFF, WavPack, APE e DSF, com capas embutidas e da pasta. Envio de arquivos pelo navegador.
- Streaming HTTP com Range por URLs assinadas e transcode Opus 160/256 kbps sob demanda.
- Análise em segundo plano (ReplayGain, waveforms do Waveseek, BPM) e letras sincronizadas do LRCLIB.
- Contas com convites e uma ferramenta de linha de comando para criar usuários.
- Jam (sessões de escuta sincronizadas pelo relógio, com fila compartilhada) e Connect (controle remoto e transferência entre aparelhos) via WebSocket.
- Ponto de encontro Anteiku com perfis, amigos e conversa; Rize Recap (semana, mês, ano, desde sempre); Blends; Smart Radio; Smart Shuffle; recomendações pessoais na página inicial.
- Curtidas, histórico, playlists colaborativas e notas por música.
- Ingestão da web Caçar, opcional (desligada por padrão): busca na web, toca na hora, salva na biblioteca, rádio de músicas parecidas e importação de playlists do Spotify / YouTube.
- Script de backup do banco (`infra/backup-postgres.sh`).

#### Web / PWA

- App web instalável, servido pelo servidor.
- Letras sincronizadas (LRC e Enhanced LRC palavra por palavra) com romaji para japonês, barra Waveseek, visualizers MilkDrop e Kagune.
- EQ de 10 bandas com presets, preamp, ReplayGain, reprodução sem pausas, crossfade e loop A-B.
- Extensões isoladas (visualizers e painéis num único arquivo `.html`).
- Compartilhamento por códigos RizeTune, links e cards com QR.
- Edição Local para o navegador em `/local/`, que toca a música do aparelho sem conta.

#### Desktop (Windows, Linux)

- App Tauri 2 que se conecta a um servidor RizeTune.
- Instalador para Windows (por usuário, sem permissão de administrador, em português e inglês) e AppImage e `.deb` para Linux.
- Bandeja do sistema, reprodução em segundo plano, Mini Player com opacidade da janela no Windows, Discord Rich Presence e atualização automática assinada.

#### Desktop Local (Windows, Linux)

- Player offline com a interface embutida no app, lendo as pastas de música do PC.
- Formatos que o webview não toca, decodificados dentro do app: ALAC, AIFF, WavPack, Monkey's Audio e DSD (DSF / DFF).
- Busca na internet, reprodução imediata e downloads pelo yt-dlp, que o app baixa no primeiro uso.
- Importação de playlists por links do Spotify, Deezer, Apple Music e YouTube.
- Curtidas, playlists, histórico, Smart Radio e Rize Recap guardados e calculados no aparelho.

#### Android

- App nativo (Kotlin, Jetpack Compose, Media3) para Android 8.0 ou mais recente, conectado a um servidor RizeTune.
- Jam, Connect e conversa.
- Downloads offline de músicas e playlists, com verificação SHA-256, letras e waveforms.
- Equalizador do sistema com presets, preamp, ReplayGain e Skip Silence; visualizers Kagune, Espectro, Vinil e Warp.
- Atualizações dentro do app pelo servidor.

#### Android Local

- Toca as músicas do celular (MediaStore), sem login e sem servidor. Instala ao lado da edição do servidor.
- Letras sincronizadas opcionais do LRCLIB.
- Busca na internet (catálogo do Deezer e YouTube Music pelo NewPipe Extractor): toque na hora ou salve em `Música/RizeTune`.
- Backup e restauração de curtidas, playlists e histórico em JSON.
- Atualizações dentro do app pelo GitHub Releases.

[Unreleased]: https://github.com/Pokeralho/RizeTune/compare/v0.1.0...HEAD
[0.1.0]: https://github.com/Pokeralho/RizeTune/releases/tag/v0.1.0

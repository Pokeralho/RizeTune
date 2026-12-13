[English](SELF-HOSTING.md) · **Português (Brasil)**

# Hospedando o RizeTune

Guia completo do servidor: requisitos, instalação, variáveis, domínio e HTTPS, backups, atualização e dicas.
O servidor é um conjunto Docker Compose (`docker-compose.yml` na raiz do repositório):

| Serviço | Função |
| :--- | :--- |
| `caddy` | Porta de entrada: serve a interface web (`apps/web`), faz proxy de `/api` e `/ws`, HTTPS automático |
| `api` | API Node/TypeScript (Fastify): login, catálogo, streaming, Jam/Connect (WebSocket) |
| `worker` | Tarefas em segundo plano: análise (ReplayGain, Waveseek, BPM), letras (LRCLIB) e, se ativado, Caçar |
| `postgres` | Banco de dados (Postgres 16) |
| `redis` | Estado em tempo real e pub/sub entre api e worker (Redis 7) |
| `init` | Roda uma vez no start: ajusta as permissões das pastas de dados |

## Requisitos

- Linux x86_64 ou ARM64 (um Raspberry Pi 4/5 serve), ou qualquer sistema com Docker.
- Docker Engine 24+ com Docker Compose v2 (`docker compose version`).
- Cerca de 1 GB de RAM livre; disco para a biblioteca mais uns 5 % dela para o cache (capas, waveforms, transcodes).
- Recomendado: dados (`DATA_DIR`) num SSD; a biblioteca pode ficar num HD.

## Instalação

```bash
git clone https://github.com/Pokeralho/RizeTune.git && cd RizeTune
./install.sh
```

O `install.sh` cria o `.env` (senhas aleatórias para o Postgres, o segredo do JWT e o admin), pergunta a pasta de
música e o endereço, roda `docker compose up -d --build` e mostra o endereço e a senha do admin. Rodar de novo é
seguro: um `.env` existente é mantido. Sem perguntas: `MUSIC_DIR=/srv/musica SITE_ADDRESS=:80 ./install.sh --yes`.

Manual:

```bash
cp .env.example .env
nano .env                 # LIBRARY_ROOT, POSTGRES_PASSWORD (openssl rand -hex 24), SITE_ADDRESS/HTTP_PORT
docker compose up -d
docker compose logs api | grep -A3 "first boot"
```

Com `ADMIN_PASSWORD` vazio, o servidor gera uma senha aleatória no primeiro start e a mostra **uma vez** no log.
Troque-a em **Ajustes** depois do primeiro login. Novos usuários: **Amigos → Criar convite**, ou pela linha de comando:

```bash
docker compose exec api node src/cli/create-user.ts maria          # pede a senha
docker compose exec api node src/cli/create-user.ts joao --admin
docker compose exec -e RIZETUNE_PASSWORD='senha-com-8+' api node src/cli/create-user.ts ana   # sem pergunta (scripts)
```

### Imagem pronta (sem compilar)

Por padrão a imagem do servidor é construída a partir do checkout. Para usar a publicada no GitHub Container Registry,
defina no `.env`:

```bash
RIZETUNE_IMAGE=ghcr.io/pokeralho/rizetune:latest     # ou uma versão: ghcr.io/pokeralho/rizetune:0.1.0
```

e rode `docker compose pull && docker compose up -d --no-build`. Cada release publica as tags `<versão>` (`0.1.0`),
`<maior>.<menor>` (`0.1`) e `latest` (só versões estáveis), para linux/amd64 e linux/arm64. A interface web continua
vindo do checkout (`apps/web`), então mantenha o repositório na mesma versão da imagem (`git checkout v0.1.0`).

## Variáveis de ambiente

Todas ficam no `.env` da raiz (lido pelo Docker Compose). Os valores padrão estão em `.env.example`.

### Docker Compose

| Variável | Padrão | Descrição |
| :--- | :--- | :--- |
| `SITE_ADDRESS` | `:80` | Endereço que o Caddy atende. `:80` = HTTP simples; um domínio (`music.example.com`) = HTTPS automático |
| `HTTP_PORT` | `8080` | Porta HTTP publicada no host |
| `HTTPS_PORT` | `8443` | Porta HTTPS publicada no host (use 443 com domínio) |
| `LIBRARY_ROOT` | `./music` | Pasta da biblioteca de música no host |
| `DATA_DIR` | `./data` | Banco, cache, certificados (subpastas `postgres`, `redis`, `assets`, `staging`, `caddy`) |
| `BACKUP_ROOT` | `./data/backups` | Destino de `infra/backup-postgres.sh` |
| `BACKUP_MIRROR_ROOT` | vazio | Cópia opcional dos backups em outro disco |
| `KEEP_DAYS` | `14` | Dias de backups mantidos |
| `POSTGRES_PASSWORD` | `rizetune` | Senha do banco. Troque antes do primeiro start (o banco nunca é exposto fora do Docker) |
| `RIZETUNE_IMAGE` | `rizetune-server:local` | Imagem do api e do worker (veja "Imagem pronta") |
| `RELEASES_URL` | GitHub Releases | Para onde `/downloads/*` redireciona quando o arquivo não está em `apps/web/downloads` |

### Servidor (api e worker)

Lidas em `server/api/src/config.ts` e no worker. O Compose já define as de caminho e conexão; as demais vêm do `.env`.
Os padrões abaixo são os que o Compose aplica.

| Variável | Padrão | Descrição |
| :--- | :--- | :--- |
| `JWT_SECRET` | gerado | Segredo dos tokens de login. Vazio = gerado no primeiro start e guardado em `DATA_DIR/assets/.jwt-secret`. Se definir, use 32+ caracteres aleatórios (valores menores são recusados) |
| `ADMIN_USERNAME` | `admin` | Usuário admin criado quando o banco não tem usuários |
| `ADMIN_PASSWORD` | vazio | Senha desse admin; vazio = aleatória, mostrada uma vez no log |
| `INGEST_ENABLED` | `false` | Liga o **Caçar** (veja abaixo) |
| `SPOTIFY_CLIENT_ID` / `SPOTIFY_CLIENT_SECRET` | vazio | Importação de playlists do Spotify pela API oficial (com o Caçar ligado; sem elas, usa o embed público) |
| `SCAN_ON_START` | `true` | Escaneia a biblioteca a cada start (incremental: só arquivos novos ou alterados) |
| `WORKER_CONCURRENCY` | `2` | Downloads simultâneos do Caçar |
| `TOKEN_TTL` | `30d` | Validade do login |
| `STREAM_URL_TTL_SEC` | `21600` | Validade das URLs de streaming assinadas |
| `LOG_LEVEL` | `info` | `debug`, `info`, `warn`, `error` |
| `DATABASE_URL` | definido pelo Compose | Conexão Postgres |
| `REDIS_URL` | definido pelo Compose | Conexão Redis (sem Redis: modo de instância única, em memória) |
| `LIBRARY_DIR` / `ASSETS_DIR` / `STAGING_DIR` | `/library`, `/assets`, `/staging` | Caminhos dentro do container |
| `PG_POOL_MAX` | `10` | Conexões no pool do Postgres |
| `HOST` / `PORT` | `0.0.0.0` / `3000` | Onde a API escuta dentro do container (não mude com o Compose: o Caddy e o healthcheck usam a porta 3000) |
| `WEB_DIR` | vazio | Só para desenvolvimento: a API serve a interface web sem o Caddy |
| `RUN_WORKER` | vazio | Só para desenvolvimento: `true` roda o worker dentro do processo da API |

Fora do Compose (por exemplo `npm start` direto na máquina), o código tem outros padrões para duas delas:
`SCAN_ON_START` fica desligado a menos que seja `true`, e `WORKER_CONCURRENCY` é `6`.

## Biblioteca de música

Qualquer estrutura funciona; `Artista/Álbum/01 Faixa.flac` dá os melhores resultados. Formatos: FLAC, MP3, M4A/AAC,
ALAC, Opus, Ogg, WAV, AIFF, WavPack, APE, DSF. O scanner lê as tags e as capas embutidas, e também imagens de capa na
pasta do álbum (`cover`, `folder`, `front`, `album` ou `albumart`, em `.jpg`, `.jpeg`, `.png` ou `.webp`).

- Arquivos novos: escaneados a cada start, ou pelo botão de scan em **Ajustes** (admin).
- Para tocar, a pasta pode ser somente leitura. Para **enviar arquivos pelo navegador** ou usar o Caçar, ela precisa
  aceitar escrita do usuário do container (uid 1000): `sudo chown -R 1000:1000 /caminho/da/musica`, ou ajuste as
  permissões do seu jeito. Uma pasta de biblioteca vazia que o Docker cria no primeiro start é entregue ao uid 1000
  automaticamente pelo serviço `init`.

## Domínio e HTTPS

1. Aponte o DNS (registro A/AAAA) de `music.example.com` para o IP público do servidor.
2. Libere as portas 80 e 443 no firewall/roteador.
3. No `.env`: `SITE_ADDRESS=music.example.com`, `HTTP_PORT=80`, `HTTPS_PORT=443`.
4. `docker compose up -d`. O Caddy obtém e renova o certificado Let's Encrypt sozinho.

Se as portas 80/443 do host já estão ocupadas por outro proxy (nginx, Traefik etc.), mantenha `SITE_ADDRESS=:80`, use
uma porta livre em `HTTP_PORT` e encaminhe o domínio do seu proxy para `http://127.0.0.1:HTTP_PORT` (com suporte a
WebSocket em `/ws` e sem buffer em `/api`).

**Cloudflare:** o proxy da Cloudflare funciona, mas o plano gratuito limita uploads a 100 MB por requisição.

### Dica: Tailscale

Para usar só entre você e seus amigos, sem abrir portas: instale o [Tailscale](https://tailscale.com) no servidor e
nos aparelhos e use `http://NOME-DO-SERVIDOR:8080` (o WireGuard já criptografa o tráfego). Para HTTPS com certificado
válido dentro da sua rede Tailscale, ative o HTTPS no painel do Tailscale, use `SITE_ADDRESS=servidor.SEU-NOME.ts.net`
e `HTTPS_PORT=443`. Para compartilhar com quem não usa Tailscale, veja o Tailscale Funnel.

## Caçar (ingestão da web, opcional)

O **Caçar** procura músicas no catálogo do Deezer e no YouTube/SoundCloud/Bandcamp, toca na hora e salva o áudio na
biblioteca (yt-dlp + FFmpeg, com metadados e capa limpos). Também habilita a rádio de músicas parecidas da web e a
importação de playlists do Spotify/YouTube. **Vem desligado.**

```bash
# .env
INGEST_ENABLED=true
```

`docker compose up -d` aplica. A imagem do servidor já inclui o yt-dlp (construa com `--build-arg WITH_YTDLP=false`
para uma imagem sem ele).

> **Responsabilidade.** Baixar conteúdo de sites de terceiros pode violar os termos de uso desses sites e as leis de
> direitos autorais do seu país. Ao ativar o Caçar, **você** é responsável por usá-lo apenas com conteúdo que tem o
> direito de baixar. O projeto RizeTune não hospeda, indexa nem distribui música.

Com o Caçar desligado, as rotas correspondentes respondem `403` com `"code": "INGEST_DISABLED"` e
`GET /api/server-info` informa `features.ingest: false`, para os apps esconderem a função. O yt-dlp desatualiza
rápido: atualize a imagem (`docker compose build --pull`) quando as buscas começarem a falhar.

## Apps

- **Web/PWA**: abra o endereço do servidor; no Chrome/Edge/Safari, use "Instalar app" ou "Adicionar à tela inicial".
- **Desktop / Android**: baixe nos [Releases](https://github.com/Pokeralho/RizeTune/releases) e informe o endereço do
  servidor no primeiro start.

Arquivos de cada release (`<v>` é a versão, por exemplo `0.1.0`):

| App | Arquivo |
| :--- | :--- |
| Desktop, Windows | `RizeTune_<v>_x64-setup.exe` |
| Desktop, Linux | `RizeTune_<v>_amd64.AppImage` ou `RizeTune_<v>_amd64.deb` |
| Desktop Local (sem servidor) | `RizeTune-Local_<v>_x64-setup.exe`, `RizeTune-Local_<v>_amd64.AppImage`, `RizeTune-Local_<v>_amd64.deb` |
| Android | `rizetune.apk` |
| Android Local (sem servidor) | `rizetune-local.apk` |
| Imagem do servidor | `ghcr.io/pokeralho/rizetune:<v>` |

- **Atualizações dos apps**: o app desktop lê o manifesto de atualização (`latest.json`, ou `latest-local.json` na
  edição Local) nos Releases do GitHub. O app Android também lê o `android.json` nos Releases do GitHub e baixa o APK
  novo pelo seu servidor, em `/downloads/rizetune.apk`. O Caddy serve esse arquivo de `apps/web/downloads/` quando ele
  existe ali e, se não existir, redireciona para o último release (`RELEASES_URL`). Para entregar outro APK aos
  celulares do seu servidor, coloque `rizetune.apk` em `apps/web/downloads/` (arquivos locais têm prioridade). O
  Android Local baixa direto do GitHub.

## Backups

O que importa: o banco (usuários, playlists, curtidas, histórico, Recap) e o `.env`. O cache em `DATA_DIR/assets` é
regenerável; a biblioteca é sua (faça backup dela como preferir).

```bash
./infra/backup-postgres.sh                 # dump em BACKUP_ROOT/postgres + cópia do .env
crontab -e                                 # diário às 04:15:
15 4 * * *  /caminho/RizeTune/infra/backup-postgres.sh >> /caminho/RizeTune/data/backup.log 2>&1
```

Restaurar:

```bash
docker compose stop api worker
docker compose exec -T postgres pg_restore -U music -d music --clean --if-exists < data/backups/postgres/rizetune-AAAAMMDD-HHMMSS.dump
docker compose start api worker
```

`BACKUP_MIRROR_ROOT` copia cada dump para um segundo disco. Dumps e cópias do `.env` mais antigos que `KEEP_DAYS` são
apagados.

## Atualizando

```bash
git pull
docker compose up -d --build
```

As migrações do banco rodam sozinhas no start da API. Faça um backup antes de atualizar entre versões maiores. Com a
imagem publicada: `git pull && docker compose pull && docker compose up -d --no-build`.

## Solução de problemas

- `docker compose ps` e `docker compose logs -f api worker caddy`.
- **"permission denied" em /assets**: o serviço `init` corrige as pastas de dados no start; se a biblioteca não aceita
  escrita, envios e Caçar falham (veja "Biblioteca de música").
- **Esqueci a senha do admin**: se você usou o `install.sh` e nunca a trocou, ela continua no `.env` como
  `ADMIN_PASSWORD`. Se não, crie outro admin com
  `docker compose exec api node src/cli/create-user.ts outro-admin --admin` e entre com ele. O app não tem como
  redefinir a senha de outro admin, então siga com a conta nova.
- **Rede do Docker conflita com a LAN** (ou "all predefined address pools have been fully subnetted"): crie um
  `docker-compose.override.yml` fixando a sub-rede:

  ```yaml
  networks:
    default:
      ipam:
        config:
          - subnet: 172.30.0.0/24
  ```

- **Músicas não aparecem**: confira `LIBRARY_ROOT` no `.env` (caminho no host) e rode o scan em **Ajustes**.

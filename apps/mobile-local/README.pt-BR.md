[English](README.md) · **Português (Brasil)**

# RizeTune — Edição Local (Android)

Fork do app Android (`apps/mobile`) **sem servidor**: o acervo é a música que já está no celular (MediaStore).
No celular aparece como **RizeTune**; instala ao lado do app do servidor (`applicationId = com.rizetune.local`).

- `data/Api.kt` mantém a mesma interface usada pela UI, mas responde tudo localmente: catálogo via MediaStore,
  curtidas/playlists/histórico em JSON no armazenamento privado do app, Smart Radio / Smart Shuffle / Rize Recap calculados no aparelho.
- **Conta do Google (opcional).** `ui/YtLogin.kt` abre a página de login do próprio Google; o app nunca vê a senha. A sessão fica no
  armazenamento privado do navegador interno, no celular, e só é enviada a `www.youtube.com`, para ler o histórico, as curtidas e as
  playlists da conta (`data/YouTubeAccount.kt`) para o Início. Ela não é usada para tocar músicas. Sair da conta em Ajustes apaga a sessão.
- Músicas cujos arquivos não dizem um álbum de verdade ("Download", "Músicas") aparecem como faixas avulsas, pelo título ou pelo artista,
  em vez de álbuns falsos.
- Letras: LRCLIB direto do celular (opcional, desligável em Ajustes) com cache local. Uma pequena rede neural no celular
  (`data/Hear.kt`, `data/Ear.kt`, `assets/voice.bin`) acha onde a voz começa cada verso e leva a letra para lá; sem certeza, a letra
  fica como veio. A próxima música é preparada enquanto a atual toca. As músicas da internet são baixadas mais uma vez para isso
  (cerca de 3 a 4 MB cada), por isso ele espera uma conexão sem limite de dados.
- **Frequência** busca no acervo e na internet direto do celular: catálogo Deezer (metadados/capas) + áudio do YouTube Music via
  [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0). ▶ ouve na hora sem salvar; ⇩ salva em `Música/RizeTune`
  (metadados limpos guardados em `downloads.json` do app, já que o arquivo do YouTube vem sem tags).
- Quando o YouTube recusa a rede ("confirme que você não é um robô"), o app não tenta passar pela verificação. Ele para de pedir áudio por
  15 minutos, e pelo dobro a cada nova recusa, até 2 horas (`data/Blocked.kt`; trocar de rede recomeça na hora). Enquanto isso a música
  toca no player oficial do YouTube (`playback/OfficialDeck.kt`, `ui/OfficialVideo.kt`, `assets/official.html`), do jeito que o YouTube
  pede: visível, com pelo menos 200 × 200, sem nada na frente e só com o app na tela. Por isso equalizador, visualizers e loop A-B não
  valem nele, e alguns vídeos não tocam porque o dono não deixa. Os downloads recusados ficam em `waiting-downloads.json` e são tentados
  de novo sozinhos, também com o app fechado (`data/WaitingDownloads.kt`); o relógio no lugar do ⇩ tira a música da fila.
- Áudios do WhatsApp (notas de voz/áudios recebidos) ficam ocultos — desligável em Ajustes.
- Auto-update: lê só `https://github.com/Pokeralho/RizeTune/releases/latest/download/android-local.json` (arquivo estático no GitHub Releases).
- Removidos: login, Conversa/chat, Jam, Connect, Blends, envio de arquivos.
- Importar playlist sem servidor (`data/Links.kt`): cole ou compartilhe o link de uma playlist / álbum do Spotify, Deezer, Apple Music ou YouTube. As músicas que já estão no celular apontam para o arquivo; as outras tocam pela internet e ⇩ guarda no celular. Playlists do Spotify com mais de 100 músicas são lidas inteiras por uma WebView fora da tela (`data/SpotifyReader.kt`).
- Gestos (`ui/GestureLogic.kt`, `ui/Gestures.kt`): desenhe com dois dedos em qualquer tela. O L curte/descurte a música que está
  tocando (no app normal ele envia para a conversa); Ajustes > Gestos cria novos desenhos, escolhe a função de cada um e troca os toques
  e arrastos da capa e do mini player. Os traços são comparados pela forma e pelo sentido, de qualquer tamanho.
- Páginas de artista e de álbum (`ui/Web.kt`, `data/WebArtists.kt`): primeiro o que está no celular, depois as músicas populares, os álbuns e
  os artistas parecidos do catálogo público do Deezer, tocados pela internet.
- Vídeo (`ui/Watch.kt`, `ui/WatchControls.kt`, `playback/Picture.kt`): podcasts e músicas que vêm de um vídeo podem ser assistidos, com
  capítulos, legendas, velocidade e qualidade. A tela cheia tem bloqueio, modo de preencher, toque duplo para pular, segurar para 2×, e
  brilho e volume deslizando o dedo. Fechar o player deixa um mini player; sair do app deixa uma janela flutuante. A imagem só é baixada
  enquanto está na tela (até 720p, ou 480p nos dados móveis, se você não escolher outra). Ajustes > Vídeo desliga o mini player, a
  janela ou todo o vídeo.
- Podcasts (`ui/Podcasts.kt`): os arquivos que o Android marca como podcast e os episódios longos da conta têm prateleira e aba próprias,
  ficam fora das músicas e continuam de onde pararam. As playlists da conta que não parecem de música ficam fora do Início (`listKind`
  em `data/YouTubePages.kt`); Ajustes pode mostrá-las.
- Tocar ao conectar o fone (`playback/Headset.kt`), desligado por padrão: com fio enquanto o app está vivo (o Android encerra o serviço
  cerca de 10 minutos depois de pausar); por Bluetooth também com o app fechado, o que pede a permissão "dispositivos próximos" no
  Android 12+. A fila fica em `last-queue.json` (`playback/SavedQueue.kt`) e também volta com o botão de tocar do fone.
- Backup/restauração de curtidas, playlists e histórico em JSON (Ajustes).
- Rádio da busca: tocar uma música pela Frequência emenda músicas parecidas (o "Mix" do YouTube daquela música, resolvido no celular;
  sem internet cai no Smart Radio do acervo). Playlists do YouTube aparecem numa seção própria da busca e tocam na hora.
- Mesma camada visual/sonora do app do servidor: batida sincronizada com o que sai do alto-falante (`SyncedSink` + `Spectrum`),
  visualizers Kagune / Espectro / Vinil / Warp, letras com temas (Aa), verso quebrado preenchendo linha a linha,
  "• • •" nos instrumentais e botão AO VIVO, modo paisagem, mini player com swipe/flick e atalhos pro visualizer
  (toque duplo na capa, botão na barra, segurar o mini player). Visual "20区 · Ink & Kakugan" ([docs/DESIGN.pt-BR.md](../../docs/DESIGN.pt-BR.md)): lados Ghoul/Humano (Ajustes), Rajdhani em caixa alta nos títulos e rótulos, Inter no texto.

```powershell
cd apps/mobile-local; $env:JAVA_HOME="<pasta do JDK 17>"; ./gradlew.bat :app:assembleRelease
```
APK: `app/build/outputs/apk/release/app-release.apk`. Sem as variáveis `RIZETUNE_KEYSTORE*` (veja `app/build.gradle.kts`) o build usa a chave de debug.
As versões publicadas saem do GitHub Actions (`.github/workflows/release.yml`) como `rizetune-local.apk`.

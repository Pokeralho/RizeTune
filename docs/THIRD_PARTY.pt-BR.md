[English](THIRD_PARTY.md) · **Português (Brasil)**

# Componentes de terceiros

Código e dados de terceiros incluídos no repositório, com as licenças originais ao lado dos arquivos.

| Componente | Onde | Licença |
| --- | --- | --- |
| [kuromoji.js](https://github.com/takuyaa/kuromoji.js) 0.1.2 (Takuya Asano), build para navegador | `apps/web/assets/vendor/kuromoji/kuromoji.js` | Apache-2.0 (`LICENSE-2.0.txt`) |
| Dicionário mecab-ipadic-2.7.0-20070801 (NAIST; parte das entradas vem do ICOT Free Software), no formato do kuromoji | `apps/web/assets/vendor/kuromoji/dict/*.dat.gz` | Licença do IPADIC / ICOT, sem garantia (`NOTICE.md`) |
| Fontes Inter e Rajdhani | `apps/web/assets/fonts/`, `packages/brand/fonts/`, `apps/desktop/launcher/fonts/`, `apps/mobile*/app/src/main/res/font/` | SIL Open Font License 1.1 (`OFL-*.txt`) |
| Fontes Archivo, Barlow Condensed e Sofia Sans Extra Condensed | `apps/web/assets/fonts/`, `packages/brand/fonts/` | SIL Open Font License 1.1 (`OFL-*.txt`) |

O kuromoji lê as letras em japonês para mostrar o romaji. Ele roda num worker (`apps/web/js/ja-worker.js`) e só é
baixado (cerca de 18 MB, uma vez; depois fica no cache do app) quando a música tocando tem letra em japonês.
Os arquivos são os do pacote npm `kuromoji@0.1.2`, sem alterações.

As cópias das fontes Inter e Rajdhani nos apps Android e no launcher do PC são as mesmas de `packages/brand/fonts/`,
que guarda as licenças OFL ao lado delas.

## Bibliotecas Rust do app para PC (formatos de alta qualidade)

O RizeTune Local para PC decodifica sozinho os formatos que o WebView não toca (`apps/desktop/src-tauri/src/decode.rs`).
Elas entram no executável como dependências do Cargo; todas são compatíveis com a GPL-3.0:

| Componente | Para quê | Licença |
| --- | --- | --- |
| [Symphonia](https://github.com/pdeljanov/Symphonia) 0.6 (`symphonia`, `symphonia-core`, `-common`, `-metadata`, `-format-riff`, `-format-isomp4`, `-codec-alac`, `-codec-pcm`) | ALAC (Apple Lossless) e AIFF / AIFC | MPL-2.0 |
| [wavicle](https://github.com/merely-made/woodshed/tree/main/crates/wavicle) 0.2 (só o decodificador) | WavPack (.wv), sem perdas | MPL-2.0 (partes derivadas do WavPack de referência, BSD-3-Clause; aviso no pacote) |
| [ape-decoder](https://github.com/OMBS-IO/ape-decoder) 0.3 | Monkey's Audio (.ape) | MIT OR Apache-2.0 |
| `extended`, `lazy_static`, `md-5`, `num-complex`, `regex-lite` (dependências das acima) | | MIT / MIT OR Apache-2.0 |

O DSD (.dsf / .dff) é convertido para PCM por código próprio (filtro FIR em `decode.rs`). Nos testes (que não vão
para o app), o `oxideav-ape` 0.0.5 (MIT) gera arquivos .ape e o codificador do `wavicle` gera arquivos .wv sintéticos.

## Programas baixados pelo app para PC (não vêm no instalador)

O RizeTune Local para PC baixa estes programas oficiais na primeira vez que precisa deles, para a pasta de dados do app
(`bin/`), e os mantém atualizados. Eles rodam como processos separados:

| Componente | Para quê | Licença |
| --- | --- | --- |
| [yt-dlp](https://github.com/yt-dlp/yt-dlp) (build oficial) | buscar e tocar músicas do YouTube | Unlicense |
| [QuickJS-NG](https://github.com/quickjs-ng/quickjs) `qjs` (build oficial, cerca de 2 MB) | motor JavaScript que o yt-dlp usa para responder aos desafios do YouTube | MIT |

O app também traz compilado o [whisper.cpp](https://github.com/ggml-org/whisper.cpp) (MIT, pelo
[whisper-rs](https://codeberg.org/tazz4843/whisper-rs), Unlicense), para ouvir as palavras de uma música e acertar o tempo da
letra (`apps/desktop/src-tauri/src/listen.rs`). Fica desligado até o usuário ativar; só então o modelo, `ggml-small-q5_1.bin`
(OpenAI Whisper small, MIT, 190 MB), é baixado do Hugging Face para a pasta de dados do app (`models/`). O som nunca sai do
computador.

Se o PC já tiver Deno ou Node.js 22+, o yt-dlp usa um deles no lugar do QuickJS.

## Outras dependências

| Componente | Onde | Licença |
| --- | --- | --- |
| [butterchurn](https://github.com/jberg/butterchurn) e [butterchurn-presets](https://github.com/jberg/butterchurn-presets) | visualizador Milkdrop; carregados da jsDelivr só quando o usuário abre esse modo (`apps/web/js/player.js`) | MIT |
| [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) | app Android Local (busca e streaming do YouTube), dependência do Gradle | GPL-3.0 |
| AndroidX, Jetpack Compose, Media3 (ExoPlayer), Coil | apps Android, dependências do Gradle | Apache-2.0 |

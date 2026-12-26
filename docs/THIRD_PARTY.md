**English** · [Português (Brasil)](THIRD_PARTY.pt-BR.md)

# Third-party components

Third-party code and data included in the repository, with the original licenses next to the files.

| Component | Where | License |
| --- | --- | --- |
| [kuromoji.js](https://github.com/takuyaa/kuromoji.js) 0.1.2 (Takuya Asano), browser build | `apps/web/assets/vendor/kuromoji/kuromoji.js` | Apache-2.0 (`LICENSE-2.0.txt`) |
| mecab-ipadic-2.7.0-20070801 dictionary (NAIST; some entries come from ICOT Free Software), in kuromoji's format | `apps/web/assets/vendor/kuromoji/dict/*.dat.gz` | IPADIC / ICOT license, no warranty (`NOTICE.md`) |
| Inter and Rajdhani fonts | `apps/web/assets/fonts/`, `packages/brand/fonts/`, `apps/desktop/launcher/fonts/`, `apps/mobile*/app/src/main/res/font/` | SIL Open Font License 1.1 (`OFL-*.txt`) |
| Archivo, Barlow Condensed and Sofia Sans Extra Condensed fonts | `apps/web/assets/fonts/`, `packages/brand/fonts/` | SIL Open Font License 1.1 (`OFL-*.txt`) |

kuromoji reads Japanese lyrics to show their romaji. It runs in a worker (`apps/web/js/ja-worker.js`) and is only
downloaded (about 18 MB, once; after that it stays in the app cache) when the song playing has Japanese lyrics.
The files are the ones from the npm package `kuromoji@0.1.2`, unmodified.

The copies of the Inter and Rajdhani fonts in the Android apps and in the desktop launcher are the same as in
`packages/brand/fonts/`, which keeps the OFL licenses next to them.

## Rust libraries in the desktop app (high-quality formats)

RizeTune Local for desktop decodes by itself the formats the WebView cannot play
(`apps/desktop/src-tauri/src/decode.rs`). These libraries are compiled into the executable as Cargo dependencies; all
of them are compatible with GPL-3.0:

| Component | Purpose | License |
| --- | --- | --- |
| [Symphonia](https://github.com/pdeljanov/Symphonia) 0.6 (`symphonia`, `symphonia-core`, `-common`, `-metadata`, `-format-riff`, `-format-isomp4`, `-codec-alac`, `-codec-pcm`) | ALAC (Apple Lossless) and AIFF / AIFC | MPL-2.0 |
| [wavicle](https://github.com/merely-made/woodshed/tree/main/crates/wavicle) 0.2 (decoder only) | WavPack (.wv), lossless | MPL-2.0 (parts derived from the reference WavPack, BSD-3-Clause; notice in the package) |
| [ape-decoder](https://github.com/OMBS-IO/ape-decoder) 0.3 | Monkey's Audio (.ape) | MIT OR Apache-2.0 |
| `extended`, `lazy_static`, `md-5`, `num-complex`, `regex-lite` (dependencies of the above) | | MIT / MIT OR Apache-2.0 |

DSD (.dsf / .dff) is converted to PCM by the project's own code (an FIR filter in `decode.rs`). In the tests (which do
not ship in the app), `oxideav-ape` 0.0.5 (MIT) generates .ape files and the `wavicle` encoder generates synthetic .wv
files.

## Programs downloaded by the desktop app (not in the installer)

RizeTune Local for desktop downloads these official programs the first time it needs them, into the app's data
folder (`bin/`), and keeps them up to date. They run as separate processes:

| Component | Purpose | License |
| --- | --- | --- |
| [yt-dlp](https://github.com/yt-dlp/yt-dlp) (official build) | search and play songs from YouTube | Unlicense |
| [QuickJS-NG](https://github.com/quickjs-ng/quickjs) `qjs` (official build, about 2 MB) | JavaScript engine yt-dlp uses to answer YouTube's challenges | MIT |

It also has [whisper.cpp](https://github.com/ggml-org/whisper.cpp) compiled in (MIT, through
[whisper-rs](https://codeberg.org/tazz4843/whisper-rs), Unlicense), to hear the words of a song and put its lyrics in time
(`apps/desktop/src-tauri/src/listen.rs`). It is off until the user turns it on; only then its model, `ggml-small-q5_1.bin`
(OpenAI Whisper small, MIT, 190 MB), is downloaded from Hugging Face into the app's data folder (`models/`). The sound never
leaves the computer.

If the computer already has Deno or Node.js 22+, yt-dlp uses one of them instead of QuickJS.

## Other dependencies

| Component | Where | License |
| --- | --- | --- |
| [butterchurn](https://github.com/jberg/butterchurn) and [butterchurn-presets](https://github.com/jberg/butterchurn-presets) | Milkdrop visualizer; loaded from jsDelivr only when the user opens that mode (`apps/web/js/player.js`) | MIT |
| [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) | Android Local app (YouTube search and streaming), Gradle dependency | GPL-3.0 |
| AndroidX, Jetpack Compose, Media3 (ExoPlayer), Coil | Android apps, Gradle dependencies | Apache-2.0 |

[English](EXTENSIONS.md) · **Português (Brasil)**

# Extensões do RizeTune

Extensões são **visualizadores** (desenham no lugar da capa, no Now Playing) e **painéis** (abrem numa gaveta à
direita). Funcionam no player web, no RizeTune Local e no app para PC; os apps Android não rodam extensões. Cada
extensão é **um único arquivo `.html`**.

Elas rodam isoladas. Uma extensão **pode**:

- ver a música que está tocando (título, artista, álbum, duração e a capa como imagem pequena),
- ver o estado do player (tocando ou pausado, posição, volume) e a linha da letra cantada agora,
- receber o som ao vivo (espectro e forma de onda, cerca de 60 vezes por segundo),
- desenhar o que quiser dentro do próprio quadro,
- mandar alguns comandos ao player, **só** se pedir a permissão `player.control` e a pessoa permitir na instalação.

Uma extensão **não pode**: abrir arquivos, usar a internet (nenhum tipo de requisição), ler ou gravar dados do app
(biblioteca, contas, ajustes, IndexedDB, localStorage, cookies), falar com o app para PC (Tauri), abrir janelas,
pop-ups ou alertas, nem rodar `eval`, workers ou frames.

## Como funciona por dentro

- Cada extensão roda num `<iframe sandbox="allow-scripts">` **sem** `allow-same-origin`: a origem é opaca
  (`null`), então o navegador nega acesso ao app, ao armazenamento e aos cookies.
- O HTML entra por `srcdoc`. Antes de qualquer coisa da extensão, o app escreve no `<head>` esta política (CSP):

  ```text
  default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: blob:; font-src data:;
  media-src 'none'; connect-src 'none'; frame-src 'none'; child-src 'none'; worker-src 'none'; object-src 'none';
  manifest-src 'none'; form-action 'none'; base-uri 'none'
  ```

  Ou seja: só script e estilo escritos no próprio arquivo, e imagens e fontes só como `data:`/`blob:`.
- Logo depois vem o cliente `window.RizeTune` (o app injeta; você não precisa colar nada). Ele também remove o
  WebRTC (`RTCPeerConnection`), que a CSP não cobre.
- Toda conversa é por `postMessage`. O app só aceita mensagens cujo `event.source` é o quadro da extensão, valida
  cada campo e ignora o resto. O cliente só aceita mensagens do app (`window.parent`), nunca de outra extensão.
- Se o quadro de uma extensão navegar para outro endereço, o app remove o quadro na hora e **desliga** a extensão.
- Extensões instaladas ficam **neste aparelho** (IndexedDB `rizetune-ext`; quais estão ligadas e o visualizador
  escolhido ficam no localStorage `rt_ext`). As que vêm com o app ficam em `apps/web/extensions/` e estão sempre
  disponíveis (dá para desligar).

## O arquivo

```html
<!doctype html>
<html lang="pt-BR">
<head>
<meta charset="utf-8">
<meta name="rizetune-extension" content='{"id":"meu-visual","name":"Meu visual","version":"1.0.0","type":"visualizer","author":"Seu nome","description":"Barras simples.","permissions":[]}'>
<style>html, body { margin: 0; height: 100%; overflow: hidden; } canvas { display: block; width: 100%; height: 100%; }</style>
</head>
<body>
<canvas id="c"></canvas>
<script>
const R = window.RizeTune;
const cv = document.getElementById('c'), g = cv.getContext('2d');
let theme = { bg: '#0b0a0a', fg: '#ece4d8', accent: '#e0142f' };

function fit() {
  const dpr = Math.min(devicePixelRatio || 1, 2);
  cv.width = innerWidth * dpr; cv.height = innerHeight * dpr;
  g.setTransform(dpr, 0, 0, dpr, 0, 0);
}
addEventListener('resize', fit); fit();
R.on('hello', () => { theme = R.theme; });
R.on('theme', (t) => { theme = t; });

R.on('audio', ({ freq }) => {
  const w = innerWidth, h = innerHeight, bars = R.bands(freq, 32); // 32 faixas, de 0 a 1
  g.fillStyle = theme.bg; g.fillRect(0, 0, w, h);
  bars.forEach((v, i) => {
    g.fillStyle = v > 0.7 ? theme.accent : theme.fg;
    g.fillRect(i * w / 32 + 2, h - v * h, w / 32 - 4, v * h);
  });
});
</script>
</body>
</html>
```

Instale em **Ajustes → Extensões → Instalar extensão** e escolha no Now Playing: passe o mouse sobre a capa e use o
botão no canto (ou toque nele no celular).

### Manifesto (`<meta name="rizetune-extension">`)

O `content` é um JSON (use aspas simples no atributo). Campos:

| Campo | Obrigatório | Regra |
| --- | --- | --- |
| `id` | sim | 1 a 40 caracteres: `a-z`, `0-9` e `-` (não começa nem termina com `-`). Não pode ser o de uma extensão do app. |
| `name` | sim | até 40 caracteres |
| `version` | sim | `1.0.0` (maior.menor.correção) |
| `type` | sim | `"visualizer"` ou `"panel"` |
| `author` | sim | até 60 caracteres |
| `description` | não | até 200 caracteres, aparece na tela de instalação |
| `permissions` | não | lista; hoje só existe `"player.control"`. Permissão desconhecida impede a instalação. |
| `api` | não | versão da API usada (hoje `1`) |

Instalar um arquivo com o mesmo `id` de uma extensão instalada substitui a anterior: uma versão maior atualiza, a
mesma versão reinstala e uma versão menor volta a versão (a tela de instalação avisa).

### Permissões

| Permissão | O que libera | Como aparece para a pessoa |
| --- | --- | --- |
| (nenhuma) | ler música, estado, letra, som e tema | "Ver a música que está tocando, a letra e o som ao vivo" |
| `player.control` | comandos `play`, `pause`, `toggle`, `next`, `prev`, `seek` | "Pode controlar o player", com uma caixa para permitir ou não |

O comando só passa se a permissão estiver **no manifesto e permitida na instalação**. Sem isso, o app responde
`denied`. A pessoa pode reinstalar o arquivo para mudar a escolha.

## API do cliente (`window.RizeTune`)

| Membro | Descrição |
| --- | --- |
| `on(tipo, fn)` | escuta uma mensagem (`'hello'`, `'track'`, `'state'`, `'lyric'`, `'audio'`, `'theme'`, `'denied'` ou `'*'`). Devolve uma função que cancela. |
| `track` | última música recebida, ou `null` |
| `state` | último estado: `{ playing, positionMs, durationMs, volume, visible }` |
| `position()` | posição atual em ms, andando sozinha entre as mensagens de estado |
| `lyric` | linha da letra cantada agora (`''` se não houver letra sincronizada) |
| `theme` | cores do tema (veja abaixo) |
| `reducedMotion` | `true` se o sistema ou o app pedem menos movimento |
| `sampleRate` | taxa de amostragem do áudio (ex.: 48000) |
| `rhythm` | o que a música está fazendo **no momento em que é ouvida** (veja [O ritmo](#o-ritmo)), ou `null` antes do primeiro som |
| `lang` | idioma do app: `'en'` ou `'pt-BR'` |
| `bands(freq, n, { min, max })` | `n` faixas logarítmicas (Float32Array de 0 a 1) a partir de `freq`; padrão de 30 Hz a 16 kHz |
| `rgba('#rrggbb', a)` | cor com transparência, para o canvas |
| `command(nome, positionMs?)` | pede um comando ao player (precisa de `player.control`) |
| `resize(altura)` | painéis: pede uma altura em px (48 a 4000); a gaveta rola se passar da tela |
| `log(...valores)` | escreve no console do app como `[extensão id] ...` (até 10 linhas por segundo, 300 caracteres) |

## O ritmo

Não procure batidas em `freq` por conta própria: `RizeTune.rhythm` (também `m.rhythm` na mensagem `audio`) já traz
tudo, medido no som e entregue na hora em que a caixa toca, com o atraso do Bluetooth descontado.

| Campo | Descrição |
| --- | --- |
| `kick`, `snare`, `hat` | 0 a 1: bumbo, caixa e chimbal. Sobe na pancada e depois cai |
| `kicks`, `snares`, `hats` | quantos já foram: compare com o último valor para agir uma vez por pancada |
| `beats`, `phase`, `bar` | batidas até aqui, o caminho até a próxima (0 a 1) e a posição no compasso (0 a 3) |
| `bpm`, `locked` | andamento, e se ele é certo. Enquanto `locked` for `false`, use as pancadas, não as batidas |
| `drop`, `drops` | 0 a 1 quando o grave volta depois de um trecho calmo |
| `level`, `energy` | volume agora e nos últimos segundos |
| `bass`, `mid`, `high` | os três registros, de 0 a 1, ajustados ao volume da própria música |
| `bands` | 48 faixas do grave ao agudo (Float32Array de 0 a 1), com o mesmo ajuste |

```js
let kicks = 0;
R.on('audio', ({ rhythm }) => {
  if (!rhythm) return;
  if (rhythm.kicks !== kicks) { kicks = rhythm.kicks; piscar(rhythm.kick); } // uma vez por bumbo
  if (rhythm.locked) girar(rhythm.beats + rhythm.phase); // anda com o tempo da música
});
```

## Mensagens

Normalmente você usa só o cliente acima. Para referência, as mensagens são objetos com `type`:

**Do app para a extensão**

| `type` | Campos | Quando |
| --- | --- | --- |
| `hello` | `api`, `kind` (`visualizer`/`panel`), `theme`, `reducedMotion`, `lang` | quando o quadro carrega; o cliente responde `ready` sozinho |
| `track` | `track: { title, artist, album, durationMs, cover }` ou `track: null` | ao ficar pronto, a cada troca de música e quando a capa fica pronta. `cover` é um `data:image/jpeg` de 256 px ou `null`. |
| `state` | `state: { playing, positionMs, durationMs, volume, visible }` | ao tocar, pausar, buscar, mudar o volume, esconder a janela e a cada 1 s tocando |
| `lyric` | `text` | a cada nova linha da letra sincronizada |
| `audio` | `freq` (Uint8Array, 1024 faixas lineares de 0 a 255), `wave` (Uint8Array, 2048 amostras, 128 = silêncio), `sampleRate`, `rhythm` | até 60 vezes por segundo, **só** enquanto toca e o quadro está visível. Os buffers são transferidos, não copiados. |
| `theme` | `theme`, `reducedMotion` | quando o tema ou a preferência de movimento muda |
| `denied` | `command`, `reason` (`permission`, `disabled`, `invalid`, `rate`) | quando um comando é recusado |

`theme` traz só cores `#rrggbb`: `bg`, `surface`, `surface2`, `fg`, `muted`, `faint`, `accent`, `accentInk`,
`accentDeep`, `onAccent`, `mood` (duas cores tiradas da capa) e `dark` (`true` se o fundo é escuro). Use essas cores
em vez de fixar as suas: assim a extensão segue os temas Ghoul, Humano e CCG, a cor de destaque escolhida e qualquer
tema novo.

**Da extensão para o app**

| `type` | Campos |
| --- | --- |
| `ready` | (o cliente envia sozinho depois do `hello`) |
| `command` | `command`: `play`, `pause`, `toggle`, `next`, `prev` ou `seek`; `positionMs` para `seek` |
| `resize` | `height` (px) |
| `log` | `text` |

Qualquer outro `type`, ou campo fora do formato, é descartado.

## Limites

- Arquivo de até 2 MB. Tudo precisa estar dentro dele (imagens e fontes como `data:`).
- Nenhuma rede: `fetch`, XHR, WebSocket, `EventSource`, `sendBeacon`, imagens remotas, `import()` remoto e fontes
  remotas falham. Fontes do sistema funcionam.
- Sem armazenamento: `localStorage`, `sessionStorage`, IndexedDB, Cache e cookies dão erro. Guarde o estado na memória.
- Sem `eval`/`new Function`, workers, iframes, pop-ups, `alert`/`confirm`, formulários e downloads.
- Até 400 mensagens por segundo, 4 comandos por segundo e 10 linhas de log por segundo. O excesso é descartado.
- Navegar o quadro para outro endereço desliga a extensão.

## Boas práticas

- Desenhe com `devicePixelRatio` (limitado a 2) e redimensione no evento `resize`.
- Pare o `requestAnimationFrame` quando o som acabar (`state.playing === false` e nada mais se mexendo): sem áudio,
  nada de quadros. Os visualizadores do app fazem isso.
- Respeite `reducedMotion`: menos deslocamento, sem rastro, sem piscadas.
- Visual do RizeTune ([DESIGN.pt-BR.md](DESIGN.pt-BR.md)): sem emoji, sem pontos de exclamação, frases em caixa
  normal, grade de 4 px.
- Exemplos completos em `apps/web/extensions/`: `espectro.html` (barras), `osciloscopio.html` (forma de onda),
  `kakugan.html` (olho que pulsa na batida) e `rinkaku.html` (tentáculos que crescem com o grave).

## Testes de segurança

- Lógica pura (manifesto, permissões, mensagens, documento isolado): `node --test "infra/tests/*.test.mjs"`
  (`infra/tests/extensions.test.mjs`).
- Sonda no navegador: instale `infra/tests/ext-probe.html` como extensão e abra o painel. Ela tenta ler o app e o
  armazenamento, usar a rede de vários jeitos, achar o Tauri e mandar um comando sem permissão, e mostra PASS/FAIL de
  cada tentativa. Para provar que nenhuma requisição sai, rode antes `node infra/tests/canary.mjs`: ele escuta em
  `127.0.0.1:8799` (o alvo da sonda) e registra qualquer acesso. Rode a sonda também no app para PC.

### Riscos que sobram

- **Navegação do próprio quadro.** Nenhum navegador permite proibir um iframe isolado de navegar a si mesmo (por
  exemplo `location.href = 'https://…?musica=…'`). O app percebe e desliga a extensão, mas o pedido pode já ter
  saído levando o que ela sabia (música, letra). Por isso, só instale extensões de quem você confia.
- **DNS prefetch.** O documento desliga o prefetch (`x-dns-prefetch-control: off`), mas isso depende do navegador.

## App para PC (Tauri)

A configuração do Tauri (`apps/desktop/src-tauri/tauri.conf.json`) usa `"csp": null`, então os iframes `srcdoc`
funcionam sem mudar nada. A CSP de cada extensão vem do próprio documento. A ponte do Tauri é pensada para o quadro
principal; mesmo que algo dela aparecesse num quadro de extensão, a origem opaca e a CSP (`connect-src 'none'`
bloqueia o canal `ipc://`) atrapalham o uso. A sonda verifica `__TAURI__`, `__TAURI_INTERNALS__`, `ipc` e
`chrome.webview` dentro do quadro: rode-a uma vez em cada build do app para PC.

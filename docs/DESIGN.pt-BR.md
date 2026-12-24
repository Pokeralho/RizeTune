[English](DESIGN.md) · **Português (Brasil)**

# Design system do RizeTune

O app tem quatro estilos. O **Original** ("20区 · Ink & Kakugan") é o padrão e o assunto da maior parte desta página; a
[seção 10](#10-os-outros-estilos) trata do Kakugan, da Sintonia e do Capa.

O RizeTune parece um tankōbon de Tokyo Ghoul que dá para tocar: páginas preto-nanquim, papel cor de osso e um único
carmesim que só aparece onde algo está *vivo*. Ele recusa o visual neon/vidro comum em apps de música (nada de
gradiente em texto, brilho, vidro, interface em formato de pílula ou ciano/magenta). Cada motivo abaixo vem do
mundo visual da série e é usado como **sistema**, não como adesivo. Nada de arte de personagens, logos ou capturas do
anime ou do mangá: só tipografia, nanquim, retícula, números e cor.

## 1. Dualidade: lados da mesma página

| Tema | Quando | Sensação |
| :--- | :--- | :--- |
| **Ghoul** (padrão) | `data-side="ghoul"` | Página de nanquim, texto cor de osso, kakugan carmesim |
| **Humano** | `data-side="human"` | Página de papel cor de osso, texto em nanquim, carmesim mais escuro |
| **CCG** | `data-side="ccg"` | O laboratório dos investigadores: página branca clínica, tinta cor de aço, destaque azul de quinque |

A troca fica em **Ajustes > Aparência > Tema** e no botão de tema no pé da coluna Índice; a escolha é guardada em
`rt_side`. O dock, o Now Playing e o mini player continuam em nanquim no Ghoul e no Humano (a máscara nunca muda); no
CCG viram um estojo de aço escuro. Trocar de lado roda uma transição de 240 ms, "o olho abre": uma íris carmesim
cresce a partir do botão e a página se inverte por trás dela (instantânea com movimento reduzido).

## 2. Cor

| Token | Ghoul | Humano | CCG | Uso |
| :--- | :--- | :--- | :--- | :--- |
| `--page` | `#0b0a0a` | `#ebe3d6` | `#eef1f4` | Fundo do app |
| `--sheet` | `#131111` | `#e1d8c9` | `#e2e7ec` | Painéis, cards, campos |
| `--sheet-2` | `#1c1919` | `#d6ccbb` | `#d4dbe2` | Linhas em hover, elevado |
| `--ink` | `#ece4d8` | `#0b0a0a` | `#0d1117` | Texto principal ("nanquim") |
| `--ink-2` | `#a69e93` | `#4a4540` | `#3c4652` | Texto secundário |
| `--ink-3` | `#8a8279` | `#615a52` | `#56616d` | Apagado, legendas (ajustado para contraste de 4,5:1) |
| `--rule` | `rgba(236,228,216,.14)` | `rgba(11,10,10,.16)` | `rgba(13,17,23,.14)` | Fios finos, separadores de linha |
| `--kakugan` | `#e0142f` | `#c20e27` | `#1f5fc4` | **O único destaque**: play, progresso, navegação ativa, música atual, foco, curtidas |
| `--kakugan-deep` | `#5c0915` | `#f3c9cd` | `#cfdcf2` | Preenchimentos atrás do destaque (chips pressionados, seleção) |
| `--ok` / `--warn` | `#7fd18b` / `#e0a43a` | `#2f7a3b` / `#9a6512` | `#24733a` / `#8f5d0c` | Só para status, nunca decoração |

O texto sobre o destaque usa `--on-kakugan` (osso `#ece4d8`; `#f4f7fa` no CCG). Seleção: fundo `--kakugan-deep`.
Em **Ajustes > Aparência > Cor de destaque** dá para trocar o destaque do lado por carmesim, aço, âmbar, violeta ou
verde; cada um tem um conjunto para página de nanquim e outro para página de papel, mantendo 4,5:1 no texto. Continua
existindo um destaque por vez e nenhum outro matiz no chrome da interface; a arte do álbum é a única cor plena na
tela. O tom de osso/papel é proposital (papel de mangá), não um padrão "premium quente". Fonte:
`packages/design-tokens/tokens.css`.

## 3. Tipografia

| Papel | Fonte | Especificação |
| :--- | :--- | :--- |
| Títulos de tela / display | **Rajdhani Bold** | Caixa normal, entrelinha .92, espaçamento -0.015em |
| Rótulos, tempos, tags, botões | **Rajdhani SemiBold** | Caixa normal, +0.01em, 13–14 px, numerais tabulares |
| Corpo, listas, letras | **Inter** | 400/600, 14–16 px |
| Ornamentos em kanji | Mincho do sistema: `"Yu Mincho","YuMincho","Hiragino Mincho ProN","Noto Serif CJK JP","Noto Serif JP","MS Mincho",serif` | Só decorativos (`aria-hidden`), na vertical (`writing-mode: vertical-rl`) |

Outfit e JetBrains Mono não são usadas. Letras: Inter 700, linha ativa em `--ink`, as outras a 30 %.

## 4. Motivos (o sistema)

1. **Cabeçalho da tela.** Uma linha discreta de contexto (opcional), o título e um subtítulo de uma linha. Sem numerais
   nem kanji.
2. **Capas primeiro.** Os cards não têm borda: a capa com cantos `--r`, o título em Inter 600 e o artista embaixo. O
   hover preenche o card com `--sheet`.
3. **Retícula.** Pontos de meio-tom a 6–10 % de opacidade marcam áreas de destaque, capas ausentes e o fundo do Now
   Playing. Nunca atrás de texto corrido.
4. **O zíper.** Toda barra de busca é o zíper da máscara do Kaneki: uma fileira de dentes, os já tocados em carmesim, com
   um puxador como cabeça. O Waveseek mantém a forma de onda, mas a desenha em barras verticais como dentes.
5. **Íris kakugan.** O botão de play é um olho: um disco carmesim com um anel de pupila em nanquim. Pausado = fechado
   (escala .82, a pupila mostra ▶); tocando = aberto com o símbolo de pausa. A linha da música atual ganha um ponto de
   íris de 8 px.
6. **As barras do logo.** Estados vazios as mostram em `--ink-3`, com uma explicação de uma linha e uma ação.
7. **1000 − 7.** Estados de carregamento contam para trás em Rajdhani: `1000 · 993 · 986 · …` (um passo a cada 90 ms).
8. **Arquivo da CCG.** O Rize Recap aparece como um relatório de investigação com um carimbo carmesim girado **RATE** (C,
   B, A, S, SS, SSS conforme os minutos ouvidos: <60, <300, <1000, <3000, <8000, ≥8000). A exportação em PNG usa o mesmo
   layout.
9. **Listas** têm uma coluna de índice discreta. Hover = linha em `--sheet-2` + um traço carmesim de 2 px à esquerda.

## 5. Forma, profundidade, movimento

- Raio: `--r` (6 px) em controles e capas, `--r-lg` (12 px) em cards, diálogos e menus; a íris e os avatares são
  círculos.
- A profundidade vem das cores de superfície e de fios finos. Só o que flutua (menus, diálogos, gavetas) tem sombra
  suave, `--pop-shadow`. Nada de `backdrop-filter`.
- O movimento é um corte que desliza: toda revelação com clip-path vem junto com um fade e 4–16 px de deslocamento,
  em `--ease-out` (`cubic-bezier(.23,1,.32,1)`); gavetas (Now Playing) usam `--ease-drawer`. Entradas levam
  170–280 ms, saídas 110–170 ms, e menus crescem a partir de quem os abriu. As páginas trocam por uma View Transition
  só no `#view`; a troca de tema é uma revelação circular a partir do botão pressionado. As duas voltam para uma
  troca instantânea se nenhum quadro chegar em 300 ms (`transition()` em `core.js`).
  **Ajustes > Aparência > Reduzir animações** espelha a configuração do sistema. Pressionar = escala para .97–.98.
  Nenhuma animação ambiente em loop, exceto a íris tocando e o visualizador
  Kagune. `prefers-reduced-motion` remove as revelações e as transformações.

## 6. Layout

- **Desktop:** uma **lombada** de 76 px (logo, depois ícone + rótulo) + uma coluna de 216 px com as playlists + a página
  + o painel da fila ("Próximas").
- **Dock:** sempre em nanquim, largura total, 88 px: capa, título/artista, play de íris entre anterior/próxima, zíper de
  busca e ferramentas.
- **Celular:** barra de abas inferior = ícone + rótulo; o dock vira uma faixa com o zíper na borda de cima.
- **Now Playing:** página de nanquim, retícula tingida pela cor da capa (`--dyn-1` a 18 %), um `喰種` vertical gigante e
  apagado ao fundo (só no Original), a capa e o título lado a lado.
- **Login:** página dividida: o nome do app sobre retícula à esquerda, o formulário sobre `--sheet` à direita.

## 7. Nomes (referências a Tokyo Ghoul)

| Função | Nome na interface |
| :--- | :--- |
| Retrospectiva sob demanda (cards + PNG) | **Rize Recap** (relatório da CCG) |
| Central social (Jam, Connect, Recap) | **Anteiku**, o café onde todo mundo se encontra |
| Visualizador procedural | **Kagune** (tentáculos 3D de escamas em volta da capa, movidos pela batida); **Verso** (o verso cantado é a janela por onde se vê o espectro) |
| Preset de EQ quente | **Anteiku Warm** |
| Ingestão opcional da web | **Caçar** (yt-dlp, desligado por padrão) |
| Lados do tema | **Ghoul / Humano / CCG** |

## 8. Logo

`packages/brand/logo.svg` é o **kakugan de barras**: nove barras de equalizador com pontas arredondadas cujas alturas
desenham a amêndoa de um kakugan; as três barras do meio são cortadas em volta de uma pupila vazia. Nenhum olho
literal é desenhado: as linhas sozinhas o sugerem. Um único gradiente vertical carmesim (`#ff2a44` a `#9e0c20`),
nunca osso nem branco. `icon.svg` é o bloco de nanquim arredondado, `logo.svg` o quadrado de nanquim sangrado,
`mark.svg` só as barras. No app, as paradas do gradiente leem `--logo-hi` / `--logo-lo`, para que um tema possa
recolori-lo.

Fonte da verdade: `infra/brand/logo.py` (SVG) e `infra/brand/render.mjs` (PNG para web, desktop e Android). A arte do
instalador do Windows (barra lateral de boas-vindas/fim do NSIS 164×314 e cabeçalho de página 150×57, BMP de 24 bits,
um par por edição: marca, wordmark e `LOCAL` na edição Local) sai de `infra/brand/installer-art.mjs` para
`apps/desktop/src-tauri/installer/`.

Wordmark: `RIZE` em `--ink` + `TUNE` em `--kakugan`, Rajdhani Bold, +0.06em.

## 9. Regras unslop (aplicadas com heydamir/unslop, CC BY 4.0)

O mundo de Tokyo Ghoul fica (carmesim, nanquim, display em Rajdhani); dentro dele:

- **Espaçamento** numa grade de 4 px (2, 6 e 10 só dentro de controles pequenos).
- **Caixa normal em tudo**, nomes de artistas e músicas como são escritos. Só o wordmark, os nomes de codec e as imagens
  exportadas (Recap, cartões de compartilhamento) usam maiúsculas. Nenhum texto abaixo de 11 px.
- **Um elemento brilhante por tela.** Tags repetidas por linha (qualidade) são texto discreto, não caixas.
- **Movimento:** só curvas ease-out (`--ease-cut` `cubic-bezier(0.22, 1, 0.36, 1)` nos tokens, mais `--ease-out` e
  `--ease-drawer` acima); só o estado ao vivo fica em loop (o ponto da linha que está tocando).
- **Texto:** sem emoji, sem brilhinhos (✦), sem pontos de exclamação; estados vazios dizem o que fazer em seguida.
- **As fontes vão como WOFF2 com subconjunto latino** (web) / TTF com subconjunto (Android); outras escritas usam as
  fontes do sistema.

## 10. Os outros estilos

O app pede um estilo na primeira vez que abre; **Ajustes > Aparência > Estilo** troca depois. A escolha é `data-skin` no
`<html>` (sem atributo = Original), guardada em `rt_look.skin`. `apps/web/skins.css` tem os três visuais e
`apps/web/js/skins.js` a tela de escolha e a abertura do Kakugan. No celular, cada estilo traz suas cores, sua tipografia
e seu Início; a navegação continua a mesma.

| Estilo | Ideia | Paleta | Fonte display |
| :--- | :--- | :--- | :--- |
| **Kakugan** | O título da música como cartaz; as barras do logo, da largura da página, abrem enquanto ela toca e mostram o andamento | A do lado (Ghoul, Humano, CCG) | Sofia Sans Extra Condensed 900 |
| **Sintonia** | Um rádio: os estilos musicais são estações num mostrador aceso e a agulha mostra o que está tocando | Petróleo `#0a2624`, menta `#d3ecd6`, laranja `#ff6a2b` | Barlow Condensed |
| **Capa** | Página branca, ou quase preta no modo escuro; o player ocupa o lado esquerdo na cor da capa que está tocando | Branco, preto e `--cap` | Archivo, larga |

- `--cap`, `--on-cap` e `--cap-ink` vêm de `coverPaint()` (`js/play-math.js`), que mantém 4,5:1 em qualquer capa.
- O Capa é claro, escuro ou segue o sistema (`rt_look.tone` na web, `rt_tone` no Android). No escuro, o player usa
  `--cap-dim` e o destaque é `--cap-lit`.
- Os lados valem no Original e no Kakugan. Uma cor de destaque escolhida vale em todos os estilos; o player do Capa
  continua na cor da capa.
- `infra/tests/skins.test.mjs` confere o contraste das paletas e das cores de capa.

**Android.** Os dois apps usam os mesmos arquivos: `ui/theme/Skins.kt` (paletas, tipografia e cantos de cada estilo, e o
`coverPaint()` em Kotlin) e `ui/Skins.kt` (a tela de escolha, o cartaz do Kakugan, o mostrador do Sintonia, as capas do
Capa). A escolha fica em **Ajustes > Personalizar > Estilo**, guardada em `rt_skin`. No Kakugan e no Sintonia, o Início abre
com a música ou com o mostrador; no Capa, a barra de baixo e o Tocando agora ficam da cor da capa. `SkinTest.kt` confere o
contraste.

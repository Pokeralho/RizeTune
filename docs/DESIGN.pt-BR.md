[English](DESIGN.md) · **Português (Brasil)**

# Design system do RizeTune: "20区 · Ink & Kakugan"

O RizeTune parece um tankōbon de Tokyo Ghoul que dá para tocar: páginas preto-nanquim, papel cor de osso e um único
carmesim que só aparece onde algo está *vivo*. Ele recusa o visual neon/vidro comum em apps de música (nada de
gradiente em texto, brilho, vidro, interface em pílulas arredondadas ou ciano/magenta). Cada motivo abaixo vem do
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
| `--ink` | `#ece4d8` | `#0b0a0a` | `#0d1117` | Texto principal e bordas de 2 px dos painéis ("nanquim") |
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
| Títulos de capítulo / display | **Rajdhani Bold** | CAIXA-ALTA, entrelinha .86, espaçamento -0.01em, 56–120 px; numerais nas marcas de capítulo |
| Rótulos, tempos, tags, botões | **Rajdhani SemiBold** | CAIXA-ALTA, +0.12em, 11–13 px, numerais tabulares |
| Corpo, listas, letras | **Inter** | 400/600, 14–16 px |
| Ornamentos em kanji | Mincho do sistema: `"Yu Mincho","YuMincho","Hiragino Mincho ProN","Noto Serif CJK JP","Noto Serif JP","MS Mincho",serif` | Só decorativos (`aria-hidden`), na vertical (`writing-mode: vertical-rl`) |

Outfit e JetBrains Mono não são usadas. Letras: Inter 700, linha ativa em `--ink`, as outras a 30 %.

## 4. Motivos (o sistema)

1. **Marcas de capítulo.** Toda tela abre como um capítulo de mangá: um numeral vazado (`#01`, contorno de 1,5 px em
   `--ink`, preenchimento transparente), o título em Rajdhani Bold 72–96 px, um subtítulo de uma linha e o kanji da
   tela na vertical, na borda direita, a 3 % de opacidade e 40 vh de altura. Telas: 01 Início 区 · 02 Buscar 探 ·
   03 Biblioteca 蔵 · 04 Conversa 話 · 05 Amigos 友 · 06 Anteiku 喫 (o Rize Recap 録 também usa o 06) ·
   07 Ajustes 設. Páginas de álbum e playlist usam o número de faixas como numeral.
2. **Painéis.** Cards são quadros de mangá: raio 0, borda de 1,5 px em `--ink` a 22 % de opacidade, calhas de
   10–12 px. Hover/foco: o painel sobe 3 px para a esquerda e projeta uma **sombra deslocada dura**
   `4px 4px 0 var(--kakugan)` (erro de registro de impressão, não desfoque). As legendas ficam sob a imagem como a
   narração de um quadro: título em Inter 600, artista em Rajdhani caixa-alta.
3. **Retícula.** Pontos de meio-tom (`radial-gradient(var(--ink) .7px, transparent .9px) 0 0 / 5px 5px` a 6–10 % de
   opacidade) marcam áreas de destaque, cabeçalhos de capítulo, estados vazios e o fundo do Now Playing. Nunca atrás
   de texto corrido.
4. **Pincelada.** Uma máscara SVG de pincelada reutilizável (`--stroke`) sublinha o item ativo da navegação e os
   títulos de seção, pintada em carmesim. Uma mancha de nanquim (`--splatter`) fica atrás da capa no Now Playing.
5. **O zíper.** Toda barra de busca é o zíper da máscara do Kaneki: o trilho é uma fileira de dentes (2 px de largura
   a cada 6 px, em `--rule`), os dentes já tocados ficam carmesim e a cabeça é um puxador de zíper (aba de 8 × 16 px
   com um furo de 3 px). O Waveseek mantém a forma de onda, mas a desenha em barras verticais como dentes.
6. **Íris kakugan.** O botão de play é um olho: um disco carmesim com um anel de pupila em nanquim. Pausado = fechado
   (íris em escala .82, a pupila mostra ▶); tocando = íris aberta com o símbolo de pausa. A linha da música atual
   ganha um ponto de íris de 8 px no lugar das barras de equalizador.
7. **1000 − 7.** Estados de carregamento contam para trás em Rajdhani: `1000 · 993 · 986 · …` (um passo a cada
   90 ms), no lugar dos spinners.
8. **Estados vazios** são um único kanji Mincho grande (空, 96 px, `--ink-3`), uma explicação de uma linha e uma ação.
9. **Arquivo da CCG.** O Rize Recap aparece como um relatório de investigação: "RELATÓRIO CCG · ARQUIVO Nº …",
   números num livro-razão e um carimbo carmesim girado **RATE** (C, B, A, S, SS, SSS conforme os minutos ouvidos:
   <60, <300, <1000, <3000, <8000, ≥8000). A exportação em PNG usa o mesmo layout.
10. **Numeração de distrito.** Listas são livros-razão: coluna de índice `Nº 001`, separadores finos em `--rule`, sem
    pílulas arredondadas no hover. Hover = linha em `--sheet-2` + um traço carmesim de 2 px à esquerda.

## 5. Forma, profundidade, movimento

- Raio **0** em tudo, exceto a íris (círculo) e os avatares (círculo). Botões primários têm um canto cortado de 8 px
  (entalhe com `clip-path`, como um crachá da CCG).
- A profundidade vem só de bordas de nanquim e sombras deslocadas duras. Nada de `box-shadow` com desfoque, nada de
  `backdrop-filter`.
- O movimento é um corte que desliza: toda revelação com clip-path vem junto com um fade e 4–16 px de deslocamento,
  em `--ease-out` (`cubic-bezier(.23,1,.32,1)`); gavetas (Now Playing) usam `--ease-drawer`. Entradas levam
  170–280 ms, saídas 110–170 ms, e menus crescem a partir de quem os abriu. As páginas trocam por uma View Transition
  só no `#view`; a troca de tema é uma revelação circular a partir do botão pressionado. As duas voltam para uma
  troca instantânea se nenhum quadro chegar em 300 ms (`transition()` em `core.js`).
  **Ajustes > Aparência > Reduzir animações** espelha a configuração do sistema. Pressionar = `translate(1px,1px)` e
  a sombra deslocada encolhe para 2 px. Nenhuma animação ambiente em loop, exceto a íris tocando e o visualizador
  Kagune. `prefers-reduced-motion` remove as revelações e as transformações.

## 6. Layout

- **Desktop:** uma **lombada** de 76 px (logo no topo; navegação = kanji Mincho de 26 px empilhados com um rótulo
  pequeno em Rajdhani; ativo = kanji carmesim + pincelada carmesim) + uma coluna **目次 Índice** de 216 px (playlists
  como um sumário, com pontilhado e Nº) que se recolhe abaixo de 1200 px + a página + o painel da fila ("Próximas",
  em estilo livro-razão).
- **Dock:** sempre em nanquim, largura total, 88 px: capa quadrada com moldura carmesim de 1 px, título/artista,
  play de íris entre anterior/próxima, zíper de busca e ferramentas como botões de ícone quadrados de 36 px.
- **Celular:** barra de abas inferior = kanji + rótulo; o dock vira uma faixa com o zíper na borda de cima.
- **Now Playing:** página de nanquim, gradiente de retícula tingido pela cor da capa (`--dyn-1` a 18 %), um `喰種`
  vertical gigante e apagado ao fundo, a capa como um painel com sombra deslocada carmesim sobre a mancha de nanquim,
  título em Rajdhani 64 px caixa-alta.
- **Login:** página dividida. Esquerda: `喰種` vertical em Mincho + o título de capítulo "RIZE / TUNE" empilhado
  sobre retícula. Direita: o formulário sobre `--sheet` com um botão primário com entalhe.

## 7. Nomes (referências a Tokyo Ghoul)

| Função | Nome na interface |
| :--- | :--- |
| Retrospectiva sob demanda (cards + PNG) | **Rize Recap** (relatório da CCG) |
| Central social (Jam, Connect, Recap) | **Anteiku**, o café onde todo mundo se encontra |
| Visualizador procedural | **Kagune** (tentáculos carmesim/osso) |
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

O mundo de Tokyo Ghoul fica (carmesim, nanquim, display em Rajdhani, kanji, sobretítulos de capítulo); dentro dele:

- **Espaçamento** numa grade de 4 px (2, 6 e 10 só dentro de controles pequenos).
- **Caixa-alta só para display e rótulos de assinatura**: sobretítulos de capítulo, títulos grandes, botões.
  Metadados de conteúdo (artista, álbum, "adicionada por", notas do livro-razão, rótulos da navegação) ficam em caixa
  normal, Inter 500 12 px, espaçamento 0. Nenhum texto abaixo de 11 px.
- **Um elemento brilhante por tela.** Tags repetidas por linha (qualidade) são texto discreto, não caixas.
- **Movimento:** só curvas ease-out (`--ease-cut` `cubic-bezier(0.22, 1, 0.36, 1)` nos tokens, mais `--ease-out` e
  `--ease-drawer` acima); só o estado ao vivo fica em loop (o ponto da linha que está tocando).
- **Texto:** sem emoji, sem brilhinhos (✦), sem pontos de exclamação; estados vazios dizem o que fazer em seguida.
- **As fontes vão como WOFF2 com subconjunto latino** (web) / TTF com subconjunto (Android); outras escritas usam as
  fontes do sistema.

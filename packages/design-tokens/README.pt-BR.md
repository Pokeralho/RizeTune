[English](README.md) · **Português (Brasil)**

# @rizetune/design-tokens — *20区 · Ink & Kakugan*

Spec completa: [docs/DESIGN.pt-BR.md](../../docs/DESIGN.pt-BR.md).

| Arquivo | Uso |
| :--- | :--- |
| `tokens.css` | Fonte de verdade (CSS puro): `@font-face` (Rajdhani + Inter), os dois lados (`data-side="ghoul"` padrão / `"human"`), `.ink-scope`, tipografia, espaçamento, motion, primitivas `.rt-tone`, `.rt-mark`, `.rt-tech`, `.rt-kanji`, `.rt-wordmark`. Servido em `/tokens.css`. |
| `tailwind.css` | Tema Tailwind v4 (`@theme inline`) apontando para as variáveis vivas, então o lado também vale no Tailwind. |
| `motion.ts` | Durações/curvas de corte, as cores dos dois lados em TS, fontes, carimbo de RATE do Recap, profundidade das letras, suavização da onda do mini player. |
| `assets/` | Ícones legados para Android (o tema Compose vive no app Android). |

## Os dois lados

`<html data-side="ghoul">` (padrão) ou `data-side="human"`; a escolha fica em `localStorage.rt_side` e é aplicada antes da primeira pintura.
Dock, Now Playing e mini player usam `.ink-scope` e são sempre tinta (Ghoul), nos dois lados.

| Token | Ghoul | Humano | Uso |
| :--- | :--- | :--- | :--- |
| `--page` / `--sheet` / `--sheet-2` | `#0b0a0a` / `#131111` / `#1c1919` | `#ebe3d6` / `#e1d8c9` / `#d6ccbb` | Fundo, painéis, hover |
| `--ink` / `--ink-2` / `--ink-3` | `#ece4d8` / `#a69e93` / `#8a8279` | `#0b0a0a` / `#4a4540` / `#615a52` | Texto, secundário, rótulos (todos ≥ 4.5:1 sobre `--page`) |
| `--rule` / `--rule-2` | tinta a 14 % / 26 % | tinta a 16 % / 32 % | Filetes, bordas, dentes do zíper |
| `--kakugan` | `#e0142f` | `#c20e27` | O que está vivo: faixa tocando, progresso, foco, íris |
| `--kakugan-ink` | `#f03a4c` | `#a80c22` | Carmesim para texto pequeno (contraste 4.5:1) |
| `--kakugan-btn` | `#b8102a` | `#c20e27` | Fundo carmesim com texto osso por cima |
| `--kakugan-deep` | `#5c0915` | `#f3c9cd` | Sombras de painel, seleção, chips ativos |

Forma: `--r` (6 px, controles e capas) e `--r-lg` (12 px, cards e diálogos); `--pop-shadow` só no que flutua. Sem vidro, sem texto em gradiente, sem brilho.
Os outros estilos (Kakugan, Sintonia, Capa) trocam essas variáveis em `apps/web/skins.css`.

Fontes (OFL, embutidas — `packages/brand/fonts/`, copiadas para `apps/web/assets/fonts/`): **Rajdhani** (títulos, rótulos, timecodes) e **Inter** (corpo). Kanji usa a Mincho do sistema (`--font-kanji`), sempre `aria-hidden`.

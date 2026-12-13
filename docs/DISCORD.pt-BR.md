[English](DISCORD.md) · **Português (Brasil)**

# Discord: mostrar o que você está ouvindo

O RizeTune para PC mostra a música atual no seu perfil do Discord ("Ouvindo RizeTune"), com título, artista,
álbum, capa e a barra de tempo. O app fala direto com o Discord aberto no mesmo PC (pelo canal local do Discord,
sem SDK e sem servidor). Funciona nas duas edições do app para PC (com servidor e Local), não no navegador.

## Configurar (uma vez, leva um minuto)

O Discord exige um "aplicativo" registrado para mostrar a atividade. É grátis e não pede nada além da sua conta.

1. Abra <https://discord.com/developers/applications> e entre com a sua conta do Discord.
2. Clique em **New Application**, dê o nome **RizeTune** e confirme. O nome aparece como "Ouvindo RizeTune".
3. Na página **General Information**, copie o **Application ID** (só números).
4. Em **Rich Presence › Art Assets**, clique em **Add Image(s)**, envie o logo `packages/brand/icon-1024.png`
   deste repositório e dê a ele o nome **`rizetune`** (exatamente assim). Pode levar alguns minutos para valer.
5. No RizeTune, abra **Ajustes › Discord**, cole o ID em **ID do aplicativo do Discord** e clique em **Salvar**.

Pronto: com o Discord aberto, o status muda para **Conectado** e a música aparece no seu perfil.

## Opções

- **Mostrar no Discord o que estou ouvindo**: liga ou desliga tudo.
- **Esconder quando pausado**: sem isso, a música pausada aparece como "Pausado", sem a barra de tempo.

## O que é enviado

Só para o Discord deste PC: nome da música, artista, álbum, a duração e, nas músicas da internet, a capa pública
(Deezer / YouTube) e um botão "Ouvir no YouTube". Nunca caminhos de arquivos, o endereço do seu servidor ou
capas da sua biblioteca. Em músicas locais aparece o logo do RizeTune no lugar da capa.

## Problemas

- **Discord fechado**: abra o Discord no PC (o app de desktop, não a versão do navegador). O RizeTune conecta
  sozinho em até um minuto.
- **O Discord recusou o ID**: confira se copiou o Application ID (não a Public Key) e salve de novo.
- **Não aparece no perfil**: em Discord › Configurações › Privacidade de atividade, ligue
  "Compartilhar minha atividade".
- **O logo não aparece**: o asset precisa se chamar exatamente `rizetune`.

## Para quem publica uma versão do app

Preencha `DEFAULT_CLIENT_ID` em `apps/desktop/src-tauri/src/discord.rs` com o ID do aplicativo oficial. Assim
ninguém mais precisa fazer o passo a passo: com o campo vazio em Ajustes, o app usa esse ID.

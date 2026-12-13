[English](SECURITY.md) · **Português (Brasil)**

# Política de segurança

## Versões suportadas

Só a versão mais recente (o último release e a branch `main`) recebe correções de segurança.

## Como reportar uma vulnerabilidade

**Não abra uma issue pública.** Use o reporte privado do GitHub:
[Security → Report a vulnerability](https://github.com/Pokeralho/RizeTune/security/advisories/new).

Se possível, inclua o componente afetado (servidor, web, desktop, Android), a versão, os passos para reproduzir ou uma prova de conceito, e o impacto que você enxerga. Respondemos em até 7 dias e combinamos com você a data de divulgação depois que a correção estiver publicada. Se você quiser, agradecemos nos créditos do release.

## Escopo e modelo de ameaça

O RizeTune foi pensado para um grupo pequeno de pessoas que se conhecem (você e seus amigos). Interessa especialmente:

- acesso sem login, escalada de usuário comum para admin ou leitura de dados de outro usuário;
- leitura de arquivos fora da biblioteca (path traversal) ou execução de comandos no servidor;
- falhas nas URLs de streaming assinadas, nos tokens JWT ou nos convites;
- XSS na interface web (que roda dentro dos apps desktop, com acesso a comandos nativos do Tauri);
- uma extensão que escape do isolamento (veja [docs/EXTENSIONS.pt-BR.md](../docs/EXTENSIONS.pt-BR.md));
- comprometimento da atualização automática (assinatura do updater do desktop, SHA-256 dos APKs).

Fora do escopo: problemas que exigem acesso de admin ao servidor ou ao host, negação de serviço por volume e o uso do recurso opcional Caçar contra os termos de sites de terceiros.

## Boas práticas para quem hospeda

- Use senhas aleatórias no `.env` (o `install.sh` gera) e mantenha o arquivo com permissão `600`.
- Prefira HTTPS (domínio com Let's Encrypt, ou Tailscale) se o servidor for acessível fora da sua rede.
- Mantenha o servidor atualizado (`git pull && docker compose up -d --build`) e faça backups do banco.

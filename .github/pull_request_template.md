## Summary (Resumo)

<!-- What does this change and why? Link the related issue, e.g. "Closes #123". -->
<!-- O que esta mudança faz e por quê? Cite a issue relacionada, por exemplo "Closes #123". -->

## Editions affected (Edições afetadas)

- [ ] Server + Web/PWA (Servidor + Web/PWA)
- [ ] Desktop
- [ ] Desktop Local
- [ ] Android
- [ ] Android Local

## How it was tested (Como foi testado)

<!-- Commands you ran and what you checked by hand. (Comandos que você rodou e o que conferiu manualmente.) -->

## Checklist

- [ ] The checks in CONTRIBUTING.md pass locally (server typecheck and tests, `node --check` and `node --test infra/tests` for the web, `cargo check` for desktop, Gradle for Android). (As verificações do CONTRIBUTING.md passam localmente.)
- [ ] If `apps/web/index.html` changed, I ran `python infra/build-local-web.py` and committed `apps/web/local/`. (Se mudou o `apps/web/index.html`, rodei o script e incluí o `apps/web/local/`.)
- [ ] Schema changes use a new numbered migration; no applied migration was edited. (Mudanças de esquema usam uma nova migração numerada; nenhuma migração aplicada foi editada.)
- [ ] No secrets, keystores or third-party art. (Sem segredos, keystores ou arte de terceiros.)
- [ ] User-visible changes are in the `Unreleased` section of both changelogs. (Mudanças visíveis estão na seção `Unreleased` dos dois changelogs.)
- [ ] Docs updated in English and Portuguese, or the PR says a translation is missing. (Documentação atualizada em inglês e português, ou o PR avisa que falta a tradução.)

## Screenshots (Capturas de tela)

<!-- For UI changes. (Para mudanças na interface.) -->

**English** · [Português (Brasil)](SECURITY.pt-BR.md)

# Security policy

## Supported versions

Only the latest version (the most recent release and the `main` branch) receives security fixes.

## Reporting a vulnerability

**Do not open a public issue.** Use GitHub's private reporting:
[Security → Report a vulnerability](https://github.com/Pokeralho/RizeTune/security/advisories/new).

If you can, include the affected component (server, web, desktop, Android), the version, steps to reproduce or a proof of concept, and the impact you see. We reply within 7 days and agree on a disclosure date with you once the fix is published. If you wish, we credit you in the release notes.

## Scope and threat model

RizeTune is designed for a small group of people who know each other (you and your friends). We are especially interested in:

- access without signing in, privilege escalation from a regular user to admin, or reading another user's data;
- reading files outside the library (path traversal) or running commands on the server;
- flaws in the signed streaming URLs, the JWT tokens or the invites;
- XSS in the web interface (which runs inside the desktop apps, with access to native Tauri commands);
- an extension escaping its sandbox (see [docs/EXTENSIONS.md](../docs/EXTENSIONS.md));
- compromise of the auto-update (desktop updater signature, SHA-256 of the APKs).

Out of scope: issues that require admin access to the server or the host, volume-based denial of service, and use of the optional Caçar feature against the terms of third-party sites.

## Good practices for self-hosters

- Use random passwords in `.env` (`install.sh` generates them) and keep the file at permission `600`.
- Prefer HTTPS (a domain with Let's Encrypt, or Tailscale) if the server is reachable from outside your network.
- Keep the server updated (`git pull && docker compose up -d --build`) and back up the database.

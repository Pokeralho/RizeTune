#!/usr/bin/env bash
# RizeTune one-shot installer: creates .env with random secrets, asks for your music folder and address,
# then starts the stack with Docker Compose. Safe to re-run: an existing .env is kept.
#
#   ./install.sh                      interactive
#   MUSIC_DIR=/srv/music SITE_ADDRESS=music.example.com ./install.sh --yes     non-interactive
set -euo pipefail
cd "$(dirname "$0")"

YES=false
for a in "$@"; do
  case "$a" in
    -y|--yes) YES=true ;;
    -h|--help) sed -n '2,7p' "$0"; exit 0 ;;
    *) echo "unknown option: $a" >&2; exit 2 ;;
  esac
done

say() { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
die() { printf '\033[1;31mxx\033[0m %s\n' "$*" >&2; exit 1; }
ask() { # ask VAR "question" "default"
  local __v="$1" q="$2" def="$3" ans=""
  if [ "$YES" = true ] || [ ! -t 0 ]; then ans="$def"; else read -r -p "$q [$def]: " ans || true; ans="${ans:-$def}"; fi
  printf -v "$__v" '%s' "$ans"
}
rand() { # rand BYTES -> hex
  if command -v openssl >/dev/null 2>&1; then openssl rand -hex "$1"; else head -c "$1" /dev/urandom | od -An -tx1 | tr -d ' \n'; fi
}
set_env() { # set_env KEY VALUE (in .env, replacing or appending)
  local k="$1" v="$2" tmp
  tmp="$(mktemp)"
  awk -v k="$k" -v v="$v" 'BEGIN { done = 0 } $0 ~ "^" k "=" { print k "=" v; done = 1; next } { print } END { if (!done) print k "=" v }' .env > "$tmp"
  cat "$tmp" > .env && rm -f "$tmp"
}

command -v docker >/dev/null 2>&1 || die "Docker is not installed: https://docs.docker.com/engine/install/"
docker compose version >/dev/null 2>&1 || die "Docker Compose v2 is required (the 'docker compose' command)"

if [ -f .env ]; then
  say "Keeping the existing .env (delete it to start over)"
  set -a; source ./.env; set +a
else
  say "Creating .env"
  cp .env.example .env
  chmod 600 .env

  ask MUSIC_DIR "Music folder (will be created if missing)" "${MUSIC_DIR:-./music}"
  ask SITE "Public domain for automatic HTTPS (leave ':80' for plain HTTP on the LAN / Tailscale)" "${SITE_ADDRESS:-:80}"
  if [ "$SITE" = ":80" ]; then
    ask PORT "HTTP port" "${HTTP_PORT:-8080}"
    set_env HTTP_PORT "$PORT"
  else
    say "Domain mode: Caddy will listen on ports 80 and 443 (point the domain's DNS at this machine first)"
    set_env HTTP_PORT 80
    set_env HTTPS_PORT 443
  fi
  set_env SITE_ADDRESS "$SITE"
  set_env LIBRARY_ROOT "$MUSIC_DIR"

  ADMIN_PW="$(rand 9)"
  set_env POSTGRES_PASSWORD "$(rand 24)"
  set_env JWT_SECRET "$(rand 32)"
  set_env ADMIN_USERNAME "${ADMIN_USERNAME:-admin}"
  set_env ADMIN_PASSWORD "$ADMIN_PW"
  set -a; source ./.env; set +a
fi

mkdir -p "${LIBRARY_ROOT:-./music}" "${DATA_DIR:-./data}"

say "Building and starting RizeTune (the first build takes a few minutes)"
docker compose up -d --build

PORT_SHOWN="${HTTP_PORT:-8080}"
if [ "${SITE_ADDRESS:-:80}" = ":80" ]; then
  IP="$(hostname -I 2>/dev/null | awk '{print $1}')"
  URL="http://${IP:-localhost}:${PORT_SHOWN}"
else
  URL="https://${SITE_ADDRESS}"
fi

echo
say "RizeTune is starting at: $URL"
if [ -n "${ADMIN_PASSWORD:-}" ]; then
  echo "    user:     ${ADMIN_USERNAME:-admin}"
  echo "    password: ${ADMIN_PASSWORD}   (also stored in .env as ADMIN_PASSWORD; change it in Ajustes)"
else
  echo "    admin password: docker compose logs api | grep -A3 'first boot'"
fi
echo "    music:    ${LIBRARY_ROOT:-./music}  (scanned on start; rescan any time from Ajustes as admin)"
echo "    logs:     docker compose logs -f api worker"

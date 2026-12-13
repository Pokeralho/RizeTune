#!/usr/bin/env bash
# Dump the RizeTune database (and a copy of .env) to BACKUP_ROOT, keeping KEEP_DAYS of history.
# Run from anywhere; schedule it with cron, e.g. daily at 04:15:
#   15 4 * * *  /path/to/RizeTune/infra/backup-postgres.sh >> /path/to/RizeTune/data/backup.log 2>&1
# Restore: see docs/SELF-HOSTING.md ("Backups").
set -euo pipefail
umask 077   # dumps contain password hashes
cd "$(dirname "$0")/.."
[ -f .env ] && { set -a; source ./.env; set +a; }
DEST="${BACKUP_ROOT:-./data/backups}/postgres"
KEEP_DAYS="${KEEP_DAYS:-14}"
mkdir -p "$DEST"
FILE="$DEST/rizetune-$(date +%Y%m%d-%H%M%S).dump"
docker compose exec -T postgres pg_dump -U music -d music -Fc > "$FILE.tmp"
mv "$FILE.tmp" "$FILE"
[ -f .env ] && cp ./.env "$DEST/env-$(date +%Y%m%d).bak" && chmod 600 "$DEST"/env-*.bak
find "$DEST" -type f -mtime +"$KEEP_DAYS" -delete
echo "$(date -Is) backup ok: $FILE ($(du -h "$FILE" | cut -f1))"

# Optional mirror on a different physical disk (protects against the primary disk dying)
if [ -n "${BACKUP_MIRROR_ROOT:-}" ]; then
  MIRROR="$BACKUP_MIRROR_ROOT/postgres"
  mkdir -p "$MIRROR"
  cp -p "$FILE" "$MIRROR/" && cp -p "$DEST"/env-*.bak "$MIRROR/" 2>/dev/null || true
  chmod 600 "$MIRROR"/env-*.bak 2>/dev/null || true
  find "$MIRROR" -type f -mtime +"$KEEP_DAYS" -delete
  echo "$(date -Is) mirror ok: $MIRROR"
fi

#!/usr/bin/env bash
# Nightly database dump (cron, see server-setup.sh). Keeps 7 days. The review queue is in the database, so it is included.
set -euo pipefail
cd "$(dirname "$0")"
umask 077
mkdir -p backups

file="backups/prreviewer-$(date -u +%Y%m%dT%H%M%SZ).sql.gz"
trap 'rm -f "$file.part"' EXIT
# pipefail: a failed pg_dump must not leave a small, valid-looking file behind.
docker compose exec -T postgres pg_dump -U prreviewer prreviewer | gzip > "$file.part"
mv "$file.part" "$file"
# Only reached when today's dump worked, so a broken backup never deletes the last good ones.
find backups -name 'prreviewer-*.sql.gz' -mtime +7 -delete
echo "$(date -u +%FT%TZ) $file $(stat -c %s "$file") bytes"

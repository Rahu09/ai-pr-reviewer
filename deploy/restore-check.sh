#!/usr/bin/env bash
# Rehearses a restore: loads a dump into a scratch database next to the live one, compares row counts, drops it again.
# The live database is only read. A real restore is in docs/deployment.md §11.
#   bash restore-check.sh [backups/prreviewer-....sql.gz]     default: the newest dump
set -euo pipefail
cd "$(dirname "$0")"

scratch=restore_check
file="${1:-$(find backups -name 'prreviewer-*.sql.gz' | sort | tail -1)}"
[[ -f "$file" ]] || { echo "no dump found: '$file'" >&2; exit 2; }
sql() { docker compose exec -T postgres psql -X -v ON_ERROR_STOP=1 -U prreviewer -qAt "$@"; }

trap 'sql -d postgres -c "DROP DATABASE IF EXISTS $scratch" < /dev/null' EXIT
sql -d postgres -c "DROP DATABASE IF EXISTS $scratch" < /dev/null
sql -d postgres -c "CREATE DATABASE $scratch" < /dev/null
gunzip -c "$file" | sql -d "$scratch" > /dev/null

echo "restored $file"
printf '%-28s %10s %10s\n' table restored live
tables="$(sql -d prreviewer -c "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1" < /dev/null)"
for table in $tables; do
	query="SELECT count(*) FROM $table"
	printf '%-28s %10s %10s\n' "$table" "$(sql -d "$scratch" -c "$query" < /dev/null)" "$(sql -d prreviewer -c "$query" < /dev/null)"
done
echo "Newer rows can exist only in the live database; a table with fewer live rows needs a look."

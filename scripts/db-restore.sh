#!/usr/bin/env bash
# Restore a control-plane backup made by scripts/db-backup.sh, then verify it (PLT-09):
#   1. the dump matches its SHA-256 checksum;
#   2. the target database is empty (a restore never overwrites data);
#   3. after pg_restore, the Flyway schema version and every table's row count equal the backup manifest.
# Start the application against the restored database afterwards: Flyway validates the migration checksums and
# Hibernate validates the schema, so a successful start is the final check.
#
#   DATABASE_URL=postgresql://user@host:5432/emptydb scripts/db-restore.sh backups/asaa-cloud-<stamp>.dump
#   COMPOSE_PROJECT=asaa-cloud [TARGET_DB=name] scripts/db-restore.sh backups/asaa-cloud-<stamp>.dump
# In Compose mode TARGET_DB (default asaacloud) is created if it does not exist.
set -euo pipefail

DUMP="${1:?usage: db-restore.sh DUMP_FILE}"
MANIFEST="${DUMP%.dump}.manifest"
DB_USER="${DB_USER:-asaa}"
fail() { echo "FAIL: $*" >&2; exit 1; }

[ -f "$DUMP" ] || fail "no such file: $DUMP"
[ -f "$DUMP.sha256" ] || fail "missing checksum file $DUMP.sha256"
[ -f "$MANIFEST" ] || fail "missing manifest $MANIFEST"
( cd "$(dirname "$DUMP")" && sha256sum --check --quiet "$(basename "$DUMP").sha256" ) || fail "checksum mismatch: $DUMP"
echo "checksum OK"

if [ -n "${DATABASE_URL:-}" ]; then
  restore() { pg_restore --no-owner --no-privileges --exit-on-error -d "$DATABASE_URL" < "$DUMP"; }
  sql() { psql -v ON_ERROR_STOP=1 -Atq "$DATABASE_URL" -c "$1"; }
else
  PROJECT="${COMPOSE_PROJECT:-asaa-cloud}"
  TARGET_DB="${TARGET_DB:-asaacloud}"
  exec_pg() { docker compose -p "$PROJECT" exec -T postgres "$@"; }
  if [ "$(exec_pg psql -Atq -U "$DB_USER" -d postgres -c "SELECT count(*) FROM pg_database WHERE datname = '$TARGET_DB'")" = "0" ]; then
    exec_pg createdb -U "$DB_USER" "$TARGET_DB"
  fi
  restore() { exec_pg pg_restore --no-owner --no-privileges --exit-on-error -U "$DB_USER" -d "$TARGET_DB" < "$DUMP"; }
  sql() { exec_pg psql -v ON_ERROR_STOP=1 -Atq -U "$DB_USER" -d "$TARGET_DB" -c "$1"; }
fi

tables="$(sql "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'")"
[ "$tables" = "0" ] || fail "target database is not empty ($tables tables in public); refusing to restore over data"

restore
echo "pg_restore OK"

actual="$(mktemp)"
trap 'rm -f "$actual"' EXIT
{
  echo "schema_version=$(sql "SELECT max(version::int) FROM flyway_schema_history WHERE success")"
  sql "SELECT format('rows.%s=%s', table_name,
         (xpath('/row/c/text()', query_to_xml(format('SELECT count(*) AS c FROM public.%I', table_name), false, true, '')))[1]::text)
       FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE' ORDER BY table_name"
} > "$actual"
diff -u "$MANIFEST" "$actual" || fail "restored database differs from the backup manifest"
echo "manifest OK: $(head -1 "$actual"), $(grep -c '^rows\.' "$actual") tables with identical row counts"

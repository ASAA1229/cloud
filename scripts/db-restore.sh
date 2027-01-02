#!/usr/bin/env bash
# Restore a control-plane backup made by scripts/db-backup.sh, then verify it (PLT-09):
#   1. the dump matches its SHA-256 checksum;
#   2. an encrypted dump (.gpg) decrypts completely with BACKUP_KEY_FILE, before anything is restored: a wrong key or a
#      changed file stops here;
#   3. the target database is empty (a restore never overwrites data);
#   4. after pg_restore, the Flyway schema version and every table's row count equal the backup manifest;
#   5. every audit hash chain is intact (dumps from schema version 10 or later).
# Start the application against the restored database afterwards: Flyway validates the migration checksums and
# Hibernate validates the schema, so a successful start is the final check.
#
#   BACKUP_KEY_FILE=key DATABASE_URL=postgresql://user@host:5432/emptydb scripts/db-restore.sh backups/asaa-cloud-<stamp>.dump.gpg
#   BACKUP_KEY_FILE=key COMPOSE_PROJECT=asaa-cloud [TARGET_DB=name] scripts/db-restore.sh backups/asaa-cloud-<stamp>.dump.gpg
# In Compose mode TARGET_DB (default asaacloud) is created if it does not exist.
set -euo pipefail

DUMP="${1:?usage: db-restore.sh DUMP_FILE}"
PLAIN_NAME="${DUMP%.gpg}"
MANIFEST="${PLAIN_NAME%.dump}.manifest"
DB_USER="${DB_USER:-asaa}"
fail() { echo "FAIL: $*" >&2; exit 1; }
# shellcheck source=scripts/backup-crypt.sh
. "$(dirname "${BASH_SOURCE[0]}")/backup-crypt.sh"

[ -f "$DUMP" ] || fail "no such file: $DUMP"
[ -f "$DUMP.sha256" ] || fail "missing checksum file $DUMP.sha256"
[ -f "$MANIFEST" ] || fail "missing manifest $MANIFEST"
( cd "$(dirname "$DUMP")" && sha256sum --check --quiet "$(basename "$DUMP").sha256" ) || fail "checksum mismatch: $DUMP"
echo "checksum OK"

if [ "$PLAIN_NAME" != "$DUMP" ]; then
  [ -n "${BACKUP_KEY_FILE:-}" ] || fail "$DUMP is encrypted; set BACKUP_KEY_FILE to the key it was made with"
  backup_key_check || exit 1
  # Read once only to check it, and again to restore, so the decrypted dump never touches the disk.
  backup_decrypt "$DUMP" > /dev/null || fail "cannot decrypt $DUMP: wrong key, or the file was changed"
  echo "decryption OK"
  read_dump() { backup_decrypt "$DUMP"; }
else
  read_dump() { cat "$DUMP"; }
fi

if [ -n "${DATABASE_URL:-}" ]; then
  restore() { read_dump | pg_restore --no-owner --no-privileges --exit-on-error -d "$DATABASE_URL"; }
  sql() { psql -v ON_ERROR_STOP=1 -Atq "$DATABASE_URL" -c "$1"; }
else
  PROJECT="${COMPOSE_PROJECT:-asaa-cloud}"
  TARGET_DB="${TARGET_DB:-asaacloud}"
  exec_pg() { docker compose -p "$PROJECT" exec -T postgres "$@"; }
  if [ "$(exec_pg psql -Atq -U "$DB_USER" -d postgres -c "SELECT count(*) FROM pg_database WHERE datname = '$TARGET_DB'")" = "0" ]; then
    exec_pg createdb -U "$DB_USER" "$TARGET_DB"
  fi
  restore() { read_dump | exec_pg pg_restore --no-owner --no-privileges --exit-on-error -U "$DB_USER" -d "$TARGET_DB"; }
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

if [ "$(sql "SELECT to_regclass('public.audit_chain') IS NOT NULL")" = "t" ]; then
  broken="$(sql "SELECT format('%s: %s at position %s', chain, v.problem, v.broken_seq)
    FROM (SELECT chain_id AS chain FROM audit_chain UNION SELECT audit_chain_id(organization_id) FROM audit_event) c,
         audit_chain_verify(c.chain) v WHERE v.problem IS NOT NULL")"
  [ -z "$broken" ] || fail "the data was restored, but its audit log had been altered before the backup: $broken"
  echo "audit chains OK"
fi

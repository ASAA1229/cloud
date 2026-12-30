#!/usr/bin/env bash
# Control-plane database backup (PLT-09). Writes an encrypted PostgreSQL custom-format dump, a SHA-256 checksum and a
# manifest (schema version and per-table row counts), so a restore can be verified rather than assumed.
#
# Two modes, no client tools needed in the second:
#   DATABASE_URL=postgresql://user@host:5432/db scripts/db-backup.sh [OUT_DIR]   (uses local pg_dump/psql)
#   COMPOSE_PROJECT=asaa-cloud scripts/db-backup.sh [OUT_DIR]                    (runs them in the Compose postgres service)
# Password: PGPASSWORD (or a ~/.pgpass entry) for DATABASE_URL; the Compose service needs none inside the container.
#
# Encryption (scripts/backup-crypt.sh): BACKUP_KEY_FILE=path/to/key is required and the result is <stamp>.dump.gpg. The
# dump is encrypted while it is read, so it never touches the disk in the clear. BACKUP_UNENCRYPTED=yes writes a plain
# <stamp>.dump instead, for throwaway data only. The manifest is not encrypted: it holds table names and row counts.
# Never commit a backup or a key.
# Counts in the manifest are read right after the dump; they match the dump only when nothing writes meanwhile
# (true for the restore drill; on a live system use them as a sanity check, not a proof).
set -euo pipefail

OUT_DIR="${1:-backups}"
DB_NAME="${DB_NAME:-asaacloud}"
DB_USER="${DB_USER:-asaa}"
mkdir -p "$OUT_DIR"
umask 077

# shellcheck source=scripts/backup-crypt.sh
. "$(dirname "${BASH_SOURCE[0]}")/backup-crypt.sh"
if [ -n "${BACKUP_KEY_FILE:-}" ]; then
  backup_key_check || exit 1
  protect() { backup_encrypt; }
  suffix=".gpg"
elif [ "${BACKUP_UNENCRYPTED:-}" = "yes" ]; then
  echo "WARNING: BACKUP_UNENCRYPTED=yes, anyone who gets this file can read the whole database" >&2
  protect() { cat; }
  suffix=""
else
  echo "FAIL: set BACKUP_KEY_FILE to a key file (openssl rand -hex 32 > backup.key); see docs/BACKUP-AND-RESTORE.md" >&2
  exit 1
fi

if [ -n "${DATABASE_URL:-}" ]; then
  dump() { pg_dump --format=custom --no-owner --no-privileges "$DATABASE_URL"; }
  sql() { psql -v ON_ERROR_STOP=1 -Atq "$DATABASE_URL" -c "$1"; }
else
  PROJECT="${COMPOSE_PROJECT:-asaa-cloud}"
  dump() { docker compose -p "$PROJECT" exec -T postgres pg_dump --format=custom --no-owner --no-privileges -U "$DB_USER" -d "$DB_NAME"; }
  sql() { docker compose -p "$PROJECT" exec -T postgres psql -v ON_ERROR_STOP=1 -Atq -U "$DB_USER" -d "$DB_NAME" -c "$1"; }
fi

stamp="$(date -u +%Y%m%dT%H%M%SZ)"
base="$OUT_DIR/asaa-cloud-$stamp"
file="$base.dump$suffix"
# A failed dump must not leave something behind that looks like a backup.
dump | protect > "$file.partial" || { rm -f "$file.partial"; echo "FAIL: the dump or its encryption failed" >&2; exit 1; }
[ -s "$file.partial" ] || { rm -f "$file.partial"; echo "FAIL: empty dump" >&2; exit 1; }
mv "$file.partial" "$file"
( cd "$OUT_DIR" && sha256sum "$(basename "$file")" > "$(basename "$file").sha256" )

# Manifest: latest successful Flyway version and exact row counts of every table in the public schema.
{
  echo "schema_version=$(sql "SELECT max(version::int) FROM flyway_schema_history WHERE success")"
  sql "SELECT format('rows.%s=%s', table_name,
         (xpath('/row/c/text()', query_to_xml(format('SELECT count(*) AS c FROM public.%I', table_name), false, true, '')))[1]::text)
       FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE' ORDER BY table_name"
} > "$base.manifest"

echo "backup: $file ($(wc -c < "$file") bytes)"
echo "checksum: $file.sha256"
echo "manifest: $base.manifest ($(grep -c '^rows\.' "$base.manifest") tables, $(head -1 "$base.manifest"))"

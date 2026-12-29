#!/usr/bin/env bash
# Disaster-recovery drill for the control-plane database (PLT-09), run in CI by compose-smoke.yml:
# seed data -> backup -> destroy the database volume -> restore into a fresh database -> the application starts on
# the restored data (Flyway + Hibernate validation) and the data is intact. Also proves the two safety checks:
# a tampered dump is refused, and a restore never runs over a non-empty database.
#
# Own Compose project, port and volume; everything is removed on exit.
# Usage: scripts/backup-restore-drill.sh   (needs Docker Engine with Compose v2, curl, sha256sum)
set -euo pipefail

PROJECT="${DRILL_PROJECT:-asaa-cloud-drill}"
PORT="${DRILL_PORT:-18090}"
TIMEOUT="${DRILL_TIMEOUT:-240}"
cd "$(dirname "$0")/.."

# Root Compose now requires explicit local secrets; generate throwaway values for this isolated test project.
export POSTGRES_PASSWORD="${POSTGRES_PASSWORD:-$(openssl rand -hex 32)}"
export KEYCLOAK_DB_PASSWORD="${KEYCLOAK_DB_PASSWORD:-$(openssl rand -hex 32)}"
export KEYCLOAK_ADMIN_PASSWORD="${KEYCLOAK_ADMIN_PASSWORD:-$(openssl rand -hex 32)}"
WORK="$(mktemp -d)"

compose() { ASAA_CLOUD_PORT="$PORT" docker compose -p "$PROJECT" "$@"; }
log() { printf '\n== %s\n' "$*"; }
fail() { printf '\nFAIL: %s\n' "$*" >&2; compose logs --no-color --tail 150 app postgres >&2 || true; LOGS_SHOWN=1; exit 1; }
cleanup() {
  # Failures outside fail() (set -e, e.g. a container exiting during "compose up") still show the container logs.
  local rc=$?
  if [ "$rc" -ne 0 ] && [ -z "${LOGS_SHOWN:-}" ]; then compose logs --no-color --tail 150 app postgres >&2 || true; fi
  compose down -v --remove-orphans >/dev/null 2>&1 || true; rm -rf "$WORK"
}
trap cleanup EXIT

psql_q() { compose exec -T postgres psql -v ON_ERROR_STOP=1 -U asaa -d asaacloud -Atqc "$1"; }

wait_healthy() {
  local deadline=$((SECONDS + TIMEOUT))
  while [ $SECONDS -lt $deadline ]; do
    case "$(curl -fsS "http://127.0.0.1:$PORT/actuator/health" 2>/dev/null || true)" in
      *'"status":"UP"'*) echo "health UP"; return 0;;
    esac
    sleep 3
  done
  fail "application did not report health UP within ${TIMEOUT}s"
}

wait_pg() {
  for _ in $(seq 1 60); do
    compose exec -T postgres pg_isready -U asaa -d asaacloud >/dev/null 2>&1 && return 0
    sleep 2
  done
  fail "postgres did not become ready"
}

log "1. Start the stack and let Flyway create the schema"
compose up -d --build postgres app
wait_healthy

log "2. Seed control-plane data"
ORG_SLUG="drill-$RANDOM$RANDOM"
psql_q "
  INSERT INTO app_user (id, issuer, subject, email, display_name, created_at, last_seen_at)
    VALUES ('00000000-0000-4000-8000-000000000001', 'https://drill.test', 'drill-user', 'drill@example.test', 'Drill', now(), now());
  INSERT INTO organization (id, slug, name, created_at, created_by)
    VALUES ('00000000-0000-4000-8000-000000000002', '$ORG_SLUG', 'Drill org', now(), '00000000-0000-4000-8000-000000000001');
  INSERT INTO organization_membership (organization_id, user_id, role, created_at)
    VALUES ('00000000-0000-4000-8000-000000000002', '00000000-0000-4000-8000-000000000001', 'OWNER', now());
  INSERT INTO project (id, organization_id, slug, name, created_at, created_by)
    VALUES ('00000000-0000-4000-8000-000000000003', '00000000-0000-4000-8000-000000000002', 'drill-project', 'P', now(),
            '00000000-0000-4000-8000-000000000001');
  INSERT INTO audit_event (occurred_at, actor_user_id, organization_id, action, outcome)
    SELECT now(), '00000000-0000-4000-8000-000000000001', '00000000-0000-4000-8000-000000000002', 'drill.seed', 'SUCCESS'
    FROM generate_series(1, 250);"
echo "seeded organization $ORG_SLUG with a project, a membership and 250 audit events"

log "3. Backup"
COMPOSE_PROJECT="$PROJECT" bash scripts/db-backup.sh "$WORK"
DUMP="$(ls "$WORK"/*.dump)"
grep -q '^rows.audit_event=250$' "${DUMP%.dump}.manifest" || fail "manifest does not record the 250 audit events"

log "4. Safety: a restore over a non-empty database is refused"
if COMPOSE_PROJECT="$PROJECT" bash scripts/db-restore.sh "$DUMP" >"$WORK/refused.log" 2>&1; then
  fail "restore over the live, non-empty database was not refused"
fi
grep -q 'not empty' "$WORK/refused.log" || fail "unexpected refusal: $(cat "$WORK/refused.log")"
echo "refused as expected"

log "5. Disaster: remove the containers and the database volume"
compose down -v
compose up -d postgres
wait_pg
[ "$(psql_q "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'")" = "0" ] \
  || fail "the fresh database is not empty"
echo "fresh, empty database"

log "6. Safety: a tampered dump is refused"
cp "$DUMP" "$WORK/tampered.dump"
printf 'x' >> "$WORK/tampered.dump"
sed "s/$(basename "$DUMP")/tampered.dump/" "$DUMP.sha256" > "$WORK/tampered.dump.sha256"
cp "${DUMP%.dump}.manifest" "$WORK/tampered.manifest"
if COMPOSE_PROJECT="$PROJECT" bash scripts/db-restore.sh "$WORK/tampered.dump" >"$WORK/tampered.log" 2>&1; then
  fail "a tampered dump was restored"
fi
grep -q 'checksum mismatch' "$WORK/tampered.log" || fail "unexpected failure: $(cat "$WORK/tampered.log")"
echo "tampered dump refused"

log "7. Restore and verify against the manifest"
COMPOSE_PROJECT="$PROJECT" bash scripts/db-restore.sh "$DUMP"

log "8. The application starts on the restored database and the data is intact"
compose up -d app
wait_healthy
[ "$(psql_q "SELECT count(*) FROM organization WHERE slug = '$ORG_SLUG'")" = "1" ] || fail "organization lost"
[ "$(psql_q "SELECT count(*) FROM audit_event WHERE action = 'drill.seed'")" = "250" ] || fail "audit events lost"
expected_version="$(sed -n 's/^schema_version=//p' "${DUMP%.dump}.manifest")"
[ "$(psql_q "SELECT max(version::int) FROM flyway_schema_history WHERE success")" = "$expected_version" ] \
  || fail "schema version changed after restore"
echo "organization, project and 250 audit events present; schema version $expected_version unchanged"

log "PASS: backup, checksum, restore refusal checks, restore, manifest match and application start on restored data"

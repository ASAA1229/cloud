#!/usr/bin/env bash
# Stage 0 validation of the Docker Compose stack (ROADMAP.md):
#   startup, health, restart, persistence, and safe port binding (localhost by default, LAN only on opt-in).
#
# Runs under its own Compose project name and host port, so it never touches a developer's normal
# stack or its data volume. Everything it creates is removed on exit (including its own volume).
#
# Usage: scripts/compose-smoke.sh            (needs Docker Engine with Compose v2, curl)
# Env:   SMOKE_PROJECT (default asaa-cloud-smoke), SMOKE_PORT (default 18080), SMOKE_TIMEOUT seconds (default 240)
set -euo pipefail

PROJECT="${SMOKE_PROJECT:-asaa-cloud-smoke}"
PORT="${SMOKE_PORT:-18080}"
TIMEOUT="${SMOKE_TIMEOUT:-240}"
MARKER="stage0-$(date +%s)-$RANDOM"
cd "$(dirname "$0")/.."

# Compose now requires explicit local secrets. Give this isolated smoke stack throwaway values when
# the caller has not supplied them; never print or persist these values.
export POSTGRES_PASSWORD="${POSTGRES_PASSWORD:-$(openssl rand -hex 32)}"
export KEYCLOAK_DB_PASSWORD="${KEYCLOAK_DB_PASSWORD:-$(openssl rand -hex 32)}"
export KEYCLOAK_ADMIN_PASSWORD="${KEYCLOAK_ADMIN_PASSWORD:-$(openssl rand -hex 32)}"

compose() { docker compose -p "$PROJECT" "$@"; }
log() { printf '\n== %s\n' "$*"; }
fail() { printf '\nFAIL: %s\n' "$*" >&2; compose logs --no-color --tail 200 >&2 || true; LOGS_SHOWN=1; exit 1; }

cleanup() {
  # A command that fails under "set -e" (for example a container that exits during "compose up") skips fail():
  # show the container logs anyway, so the root cause is in the CI log.
  local rc=$?
  if [ "$rc" -ne 0 ] && [ -z "${LOGS_SHOWN:-}" ]; then compose logs --no-color --tail 200 >&2 || true; fi
  log "Cleanup: removing smoke project containers, network and volume"
  ASAA_CLOUD_PORT="$PORT" compose down -v --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

up() { # $1 = bind address ("" = compose default)
  if [ -n "${1:-}" ]; then
    ASAA_CLOUD_BIND_ADDRESS="$1" ASAA_CLOUD_PORT="$PORT" compose up -d "${@:2}"
  else
    env -u ASAA_CLOUD_BIND_ADDRESS ASAA_CLOUD_PORT="$PORT" docker compose -p "$PROJECT" up -d "${@:2}"
  fi
}

wait_healthy() {
  local deadline=$((SECONDS + TIMEOUT)) body
  while [ $SECONDS -lt $deadline ]; do
    body="$(curl -fsS "http://127.0.0.1:$PORT/actuator/health" 2>/dev/null || true)"
    case "$body" in *'"status":"UP"'*) echo "health UP after ${SECONDS}s"; return 0;; esac
    sleep 3
  done
  fail "application did not report health UP within ${TIMEOUT}s"
}

expect_status() { # $1 = path, $2 = expected HTTP status
  local got
  got="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$PORT$1")"
  [ "$got" = "$2" ] || fail "GET $1 returned $got, expected $2"
  echo "GET $1 -> $got"
}

published() { ASAA_CLOUD_PORT="$PORT" compose port app 8080; }

psql_q() { compose exec -T postgres psql -v ON_ERROR_STOP=1 -U asaa -d asaacloud -Atc "$1"; }

lan_ip() { # first non-loopback IPv4 of this host, empty if none
  { hostname -I 2>/dev/null || true; } | tr ' ' '\n' | grep -E '^[0-9]+\.' | grep -v '^127\.' | head -1
}

log "1. Startup (build + up, default binding)"
up "" --build
wait_healthy
expect_status /actuator/health 200
expect_status /api/v1/platform/overview 200
expect_status / 200
# Deny by default: without a token, non-public endpoints answer 401 (and /actuator/env is not exposed at all).
expect_status /actuator/env 401
expect_status /api/v1/me 401

log "2. Safe default binding: published only on localhost"
binding="$(published)"; echo "app 8080 published on $binding"
[ "$binding" = "127.0.0.1:$PORT" ] || fail "default binding is $binding, expected 127.0.0.1:$PORT"
ip="$(lan_ip)"
if [ -n "$ip" ]; then
  if curl -s -m 5 -o /dev/null "http://$ip:$PORT/actuator/health"; then
    fail "app is reachable on non-loopback address $ip with the default binding"
  fi
  echo "not reachable on $ip:$PORT (expected)"
else
  echo "no non-loopback IPv4 found; skipped reachability check"
fi

log "3. Persistence: write a marker, recreate the stack without removing the volume, read it back"
psql_q "CREATE SCHEMA IF NOT EXISTS smoke; CREATE TABLE IF NOT EXISTS smoke.persistence(marker text primary key); INSERT INTO smoke.persistence VALUES ('$MARKER');" >/dev/null
ASAA_CLOUD_PORT="$PORT" compose down
up ""
wait_healthy
[ "$(psql_q "SELECT count(*) FROM smoke.persistence WHERE marker = '$MARKER'")" = "1" ] || fail "marker row lost after down/up"
echo "marker $MARKER survived down/up"

log "4. Restart: restart the app container and the database"
ASAA_CLOUD_PORT="$PORT" compose restart app
wait_healthy
ASAA_CLOUD_PORT="$PORT" compose restart postgres
sleep 5
wait_healthy
expect_status /api/v1/platform/overview 200
[ "$(psql_q "SELECT count(*) FROM smoke.persistence WHERE marker = '$MARKER'")" = "1" ] || fail "marker row lost after restart"
echo "app and database restarted; data intact"

log "5. Opt-in LAN binding (ASAA_CLOUD_BIND_ADDRESS=0.0.0.0), then back to localhost"
up "0.0.0.0"
wait_healthy
binding="$(published)"; echo "app 8080 published on $binding"
[ "$binding" = "0.0.0.0:$PORT" ] || fail "opt-in binding is $binding, expected 0.0.0.0:$PORT"
if [ -n "$ip" ]; then
  curl -fsS -m 5 -o /dev/null "http://$ip:$PORT/actuator/health" || fail "app not reachable on $ip:$PORT with LAN binding"
  echo "reachable on $ip:$PORT with opt-in binding"
fi
up ""
wait_healthy
binding="$(published)"
[ "$binding" = "127.0.0.1:$PORT" ] || fail "binding did not return to localhost (got $binding)"
echo "binding restored to $binding"

log "PASS: startup, health, restart, persistence and binding checks"

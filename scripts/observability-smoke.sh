#!/usr/bin/env bash
# OBS-03 validation of the Compose observability profile:
#   promtool validates the Prometheus config and alert rules; the stack starts; Prometheus scrapes the app with the
#   scrape token (target up, application metrics present, rules loaded); the app refuses metrics without the token;
#   Grafana starts with provisioned data source and dashboard and refuses anonymous access.
#
# Runs under its own Compose project name and ports and removes everything it created (including volumes) on exit.
# Usage: scripts/observability-smoke.sh      (needs Docker Engine with Compose v2, curl, python3)
set -euo pipefail

PROJECT="${SMOKE_PROJECT:-asaa-cloud-obs-smoke}"
APP_PORT="${SMOKE_PORT:-18180}"
PROM_PORT="${SMOKE_PROMETHEUS_PORT:-19090}"
GRAFANA_PORT="${SMOKE_GRAFANA_PORT:-13001}"
TIMEOUT="${SMOKE_TIMEOUT:-300}"
cd "$(dirname "$0")/.."

# Root Compose now requires explicit local secrets; generate throwaway values for this isolated test project.
export POSTGRES_PASSWORD="${POSTGRES_PASSWORD:-$(openssl rand -hex 32)}"
export KEYCLOAK_DB_PASSWORD="${KEYCLOAK_DB_PASSWORD:-$(openssl rand -hex 32)}"
export KEYCLOAK_ADMIN_PASSWORD="${KEYCLOAK_ADMIN_PASSWORD:-$(openssl rand -hex 32)}"

PROM_IMAGE="$(sed -n 's/^ *image: \(prom\/prometheus:.*\)$/\1/p' docker-compose.yml)"
# Random per run; never printed.
ASAA_METRICS_SCRAPE_TOKEN="$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"
ASAA_GRAFANA_ADMIN_PASSWORD="$(head -c 18 /dev/urandom | od -An -tx1 | tr -d ' \n')"
export ASAA_METRICS_SCRAPE_TOKEN ASAA_GRAFANA_ADMIN_PASSWORD
export ASAA_CLOUD_PORT="$APP_PORT" ASAA_PROMETHEUS_PORT="$PROM_PORT" ASAA_GRAFANA_PORT="$GRAFANA_PORT"

compose() { docker compose -p "$PROJECT" --profile observability "$@"; }
log() { printf '\n== %s\n' "$*"; }
fail() { printf '\nFAIL: %s\n' "$*" >&2; compose logs --no-color --tail 150 >&2 || true; LOGS_SHOWN=1; exit 1; }
cleanup() {
  # Failures outside fail() (set -e, e.g. a container exiting during "compose up") still show the container logs.
  local rc=$?
  if [ "$rc" -ne 0 ] && [ -z "${LOGS_SHOWN:-}" ]; then compose logs --no-color --tail 150 >&2 || true; fi
  log "Cleanup: removing the smoke project's containers, network and volumes"
  compose down -v --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

# wait_for <description> <command...>: retries the command until it succeeds or TIMEOUT passes.
wait_for() {
  local what="$1"; shift
  local deadline=$((SECONDS + TIMEOUT))
  until "$@" >/dev/null 2>&1; do
    [ "$SECONDS" -lt "$deadline" ] || fail "timed out waiting for $what"
    sleep 3
  done
  echo "ok: $what"
}

log "promtool: config and alert rules ($PROM_IMAGE)"
docker run --rm -v "$PWD/ops/prometheus:/cfg:ro" --entrypoint /bin/promtool "$PROM_IMAGE" check rules /cfg/alerts.yml
# The config references the token file and rule path used inside the container; check it with both in place.
docker run --rm -v "$PWD/ops/prometheus:/etc/prometheus:ro" --entrypoint /bin/sh "$PROM_IMAGE" \
  -c 'printf x > /tmp/asaa-scrape-token && /bin/promtool check config /etc/prometheus/prometheus.yml'

log "Start app, Prometheus and Grafana"
compose up -d --build app prometheus grafana

wait_for "app health" curl -fsS "http://127.0.0.1:$APP_PORT/actuator/health"
code="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$APP_PORT/actuator/prometheus")"
[ "$code" = "401" ] || fail "metrics without the scrape token answered $code (expected 401)"
echo "ok: metrics refused without the scrape token (401)"

prom_up() {
  curl -fsS "http://127.0.0.1:$PROM_PORT/api/v1/query" --data-urlencode 'query=up{job="asaa-cloud"}' \
    | python3 -c 'import json,sys; r=json.load(sys.stdin)["data"]["result"]; sys.exit(0 if r and r[0]["value"][1]=="1" else 1)'
}
wait_for "Prometheus ready" curl -fsS "http://127.0.0.1:$PROM_PORT/-/ready"
wait_for "Prometheus scrapes the app with the token (up == 1)" prom_up

has_series() {
  curl -fsS "http://127.0.0.1:$PROM_PORT/api/v1/query" --data-urlencode "query=$1" \
    | python3 -c 'import json,sys; sys.exit(0 if json.load(sys.stdin)["data"]["result"] else 1)'
}
wait_for "application metric asaa_provisioning_operations_active" has_series 'asaa_provisioning_operations_active{job="asaa-cloud"}'
wait_for "HTTP latency histogram" has_series 'http_server_requests_seconds_bucket{job="asaa-cloud"}'
curl -fsS "http://127.0.0.1:$PROM_PORT/api/v1/rules" | grep -q '"AsaaCloudDown"' || fail "alert rules not loaded"
echo "ok: alert rules loaded"

wait_for "Grafana health" curl -fsS "http://127.0.0.1:$GRAFANA_PORT/api/health"
code="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$GRAFANA_PORT/api/search")"
[ "$code" = "401" ] || fail "Grafana answered $code to an anonymous request (expected 401)"
echo "ok: Grafana refuses anonymous access"
auth=(-u "admin:$ASAA_GRAFANA_ADMIN_PASSWORD")
dashboard() { curl -fsS "${auth[@]}" "http://127.0.0.1:$GRAFANA_PORT/api/dashboards/uid/asaa-cloud-overview"; }
wait_for "provisioned dashboard" dashboard
curl -fsS "${auth[@]}" "http://127.0.0.1:$GRAFANA_PORT/api/datasources/uid/prometheus/health" | grep -q '"OK"' \
  || fail "Grafana cannot query Prometheus"
echo "ok: Grafana data source queries Prometheus"

log "PASS: observability profile (Prometheus scrape with token, metrics, rules, Grafana dashboard)"

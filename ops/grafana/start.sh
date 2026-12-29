#!/bin/sh
# Entrypoint of the Compose Grafana service (OBS-03): refuses to start with a missing or weak admin password, so the
# image's default admin/admin login can never be used.
set -eu
password="${GF_SECURITY_ADMIN_PASSWORD:-}"
if [ "${#password}" -lt 12 ]; then
  echo "ASAA_GRAFANA_ADMIN_PASSWORD must be set (12+ characters)" >&2
  exit 1
fi
unset password
exec /run.sh

#!/bin/sh
# Entrypoint of the Compose Prometheus service (OBS-03). Writes the app's metrics scrape token from the environment to
# a private file that prometheus.yml reads, so the token is never stored in the repository, the config or the image.
set -eu
token="${ASAA_METRICS_SCRAPE_TOKEN:-}"
if [ "${#token}" -lt 32 ]; then
  echo "ASAA_METRICS_SCRAPE_TOKEN must be set (32+ characters, the same value the app uses)" >&2
  exit 1
fi
umask 077
printf '%s' "$token" > /tmp/asaa-scrape-token
unset ASAA_METRICS_SCRAPE_TOKEN token
exec /bin/prometheus \
  --config.file=/etc/prometheus/prometheus.yml \
  --storage.tsdb.path=/prometheus \
  --storage.tsdb.retention.time=15d

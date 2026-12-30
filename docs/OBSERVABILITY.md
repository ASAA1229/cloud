# Observability: metrics and dashboards (OBS-03)

## What the app exposes

`GET /actuator/prometheus` returns Prometheus metrics. It answers **only** to `Authorization: Bearer <ASAA_METRICS_SCRAPE_TOKEN>`
(32+ characters, compared in constant time; `MetricsSecurity`). User tokens and API keys do not open it. Without a configured
token it returns 401, so metrics are never public by accident.

Besides Spring Boot's HTTP, JVM and connection-pool metrics (all tagged `application="asaa-cloud"`):

| Metric | Tags | Meaning |
|---|---|---|
| `asaa_provisioning_operations_active` | `state` (pending, running) | Operations waiting for or held by a worker |
| `asaa_provisioning_operations_finished_total` | `kind`, `outcome` | Operations that reached SUCCEEDED / FAILED / CANCELLED |
| `asaa_provisioning_operation_duration_seconds` | `kind`, `outcome` | Queue-to-final-state time (histogram) |
| `asaa_provisioning_operation_retries_total` | `kind` | Failed provider attempts scheduled again |
| `asaa_auth_api_key_attempts_total` | `outcome` (accepted, rejected) | API key authentications |

Labels never carry organization, user or resource ids. Counters inside a transaction are recorded only after it commits.
Provisioning numbers come from the local simulator unless a real provider is connected.

## Local stack

```sh
export ASAA_METRICS_SCRAPE_TOKEN="$(openssl rand -hex 32)"
export ASAA_GRAFANA_ADMIN_PASSWORD="<12+ characters>"
docker compose --profile observability up -d --build
```

- Prometheus: http://127.0.0.1:9090 (scrapes the app every 15 s; alert rules in `ops/prometheus/alerts.yml`)
- Grafana: http://127.0.0.1:3001 (user `admin`; dashboard "ASAA Cloud overview", provisioned from `ops/grafana/`)

Both bind to localhost only. Grafana refuses to start with an empty or short admin password, and anonymous access is off.
Without the profile, `docker compose up` starts the same services as before.

Alert rules are evaluated, but nothing sends them anywhere yet (no Alertmanager or notification channel: OBS-05).

## Verification

- `MetricsIT`: endpoint closed without the token, wrong token, or an API key; the token opens metrics but not the API;
  the counters move after API key use and a finished operation; no tenant ids appear in labels.
- `CloudApplicationIT`: metrics closed when no token is configured. `MetricsSecurityTest`: a short token stops startup.
- CI `observability-smoke` (`scripts/observability-smoke.sh`): runs promtool on the config and rules, starts the profile,
  checks that Prometheus scrapes the app with the token (`up == 1`, application series present, rules loaded), and
  checks that Grafana's data source and dashboard are provisioned and that anonymous requests get 401.

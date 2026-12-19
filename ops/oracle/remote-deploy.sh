#!/usr/bin/env bash
# VM side of deploy.ps1 / deploy.sh; runs on the Oracle VM from the copied kit directory as the operator user:
#   bash remote-deploy.sh --ip <public-ip> [--email <acme-email>] [--with-cloud] [--skip-bootstrap]
# Bootstraps the VM, installs the edge compose file, renders and validates the Caddyfile, then starts or reloads Caddy.
set -euo pipefail
KIT="$(cd "$(dirname "$0")" && pwd)"
EDGE_DIR="/opt/asaa/edge"

ip="" skip_bootstrap=0 render_args=()
while [ $# -gt 0 ]; do
  case "$1" in
    --ip) ip="${2:-}"; render_args+=(--ip "$ip"); shift 2 ;;
    --email) render_args+=(--email "${2:-}"); shift 2 ;;
    --with-cloud) render_args+=(--with-cloud); shift ;;
    --skip-bootstrap) skip_bootstrap=1; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
[ -n "$ip" ] || { echo "--ip is required" >&2; exit 2; }
log() { printf '\n== %s\n' "$*"; }

if [ "$skip_bootstrap" = 0 ]; then
  sudo bash "$KIT/bootstrap.sh" "$(id -un)"
fi
[ -d "$EDGE_DIR/caddy" ] || { echo "$EDGE_DIR missing: run without --skip-bootstrap first" >&2; exit 1; }

log "Edge compose file and Caddyfile"
install -m 0644 "$KIT/compose.yaml" "$EDGE_DIR/compose.yaml"
bash "$KIT/render-caddyfile.sh" "${render_args[@]}" >"$EDGE_DIR/caddy/Caddyfile.new"
image="$(sed -n 's/^ *image: *\(caddy:[^ ]*\) *$/\1/p' "$EDGE_DIR/compose.yaml")"
# Validate before swapping, so a bad render never replaces a working config.
sudo docker run --rm -v "$EDGE_DIR/caddy:/etc/caddy:ro" "$image" \
  caddy validate --config /etc/caddy/Caddyfile.new --adapter caddyfile
mv "$EDGE_DIR/caddy/Caddyfile.new" "$EDGE_DIR/caddy/Caddyfile"

log "Start Caddy"
cd "$EDGE_DIR"
sudo docker compose pull -q
sudo docker compose up -d
# up -d leaves a running container alone; reload picks up a changed Caddyfile without dropping connections.
reloaded=0
for _ in $(seq 1 20); do
  if sudo docker compose exec -T caddy caddy reload --config /etc/caddy/Caddyfile --adapter caddyfile 2>/dev/null; then
    reloaded=1; break
  fi
  sleep 2
done
sudo docker compose ps
[ "$reloaded" = 1 ] || { echo "Caddy did not accept the config; see: sudo docker compose -f $EDGE_DIR/compose.yaml logs caddy" >&2; exit 1; }
log "PASS: edge deployed on the VM"
